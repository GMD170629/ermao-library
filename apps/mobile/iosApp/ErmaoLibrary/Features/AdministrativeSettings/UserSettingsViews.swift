import SwiftUI
import UIKit

struct UsersSettingsView: View {
    enum Filter: Hashable { case all, enabled, disabled }
    @ObservedObject var store: AdministrativeSettingsStore
    @State private var state: AdministrativeLoadState<UserPage> = .idle
    @MainActor
    final class Search: ObservableObject {
        @Published var text = ""
        @Published var filter: Filter = .all
    }
    @StateObject private var search: Search
    @State private var userToDelete: AdministrativeUser?
    @State private var loadTask: Task<Void, Never>?
    @Environment(\.administrativeCopy) private var copy
    @Environment(\.appTheme) private var theme
    @Environment(\.administrativeNavigate) private var navigate
    @Environment(\.isCurrentSettingsLayer) private var active

    init(store: AdministrativeSettingsStore, search: Search? = nil) {
        self.store = store
        _search = StateObject(wrappedValue: search ?? Search())
    }

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: .space1) {
                PanelSearchField(prompt: Text(verbatim: copy[.search]), text: $search.text, submit: load)
                Button { navigate(.userEditor(userID: nil)) } label: {
                    Label(copy[.newUser], systemImage: "plus")
                        .labelStyle(.iconOnly)
                        .font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
                        .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
                        .contentShape(Rectangle())
                }
                .accessibilityIdentifier("settings.users.new")
            }
            .padding(.horizontal, .space2).padding(.top, .space1)
            PanelSegments(palette: theme) {
                filterTab(.all, copy[.all], "person.2").accessibilityIdentifier("settings.users.filter.all")
                filterTab(.enabled, copy[.enabled], "checkmark.circle").accessibilityIdentifier("settings.users.filter.enabled")
                filterTab(.disabled, copy[.disabled], "minus.circle").accessibilityIdentifier("settings.users.filter.disabled")
            }
            .padding(.horizontal, .space2).padding(.top, .spaceHalf)
            AppGroupedList {
                if case let .loaded(page) = state {
                    ForEach(page.users) { user in
                        SettingsNavigationRow(
                            verbatim: user.displayName,
                            status: "\(user.account) · \(user.role == .administrator ? copy[.administrator] : copy[.member]) · \(user.enabled ? copy[.enabled] : copy[.disabled])",
                            systemImage: "person.crop.circle"
                        ) { navigate(.userEditor(userID: user.id)) }
                            .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                                Button(copy[.delete], role: .destructive) { userToDelete = user }
                                    .disabled(store.operationInFlight != nil)
                                Button(user.enabled ? copy[.disableAccount] : copy[.enableAccount]) { toggle(user) }
                                    .tint(.orange)
                                    .disabled(store.operationInFlight != nil)
                            }
                    }
                    if page.pageCount > 1 {
                        HStack { Spacer(); Text("\(page.page) / \(page.pageCount) · \(page.total)").foregroundStyle(theme.textSecondary); Spacer() }
                    }
                }
            }
            .disabled(loadTask != nil || store.operationInFlight != nil)
            .overlay { listStatus }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .appGroupedCanvas()
        .onChange(of: search.filter) { _, _ in load() }
        .onChange(of: store.userRevision) { _, _ in load() }
        .administrativeNotice(store: store)
        .environment(\.isCurrentSettingsLayer, active && userToDelete == nil)
        .sheet(item: $userToDelete) { user in
            UserDeletionSheet(store: store, user: user, onDeleted: load)
        }
        .appActionSheet(Text(verbatim: copy[.usersTitle]), parent: Text("tab.me"))
        .presentationDetents([.large])
        .onAppear { if case .idle = state { load() } }
        .onDisappear {
            guard active, userToDelete == nil else { return }
            loadTask?.cancel()
            loadTask = nil
            store.cancelPendingRequests()
        }
    }

    private func filterTab(_ value: Filter, _ title: String, _ symbol: String) -> some View {
        PanelTab(title: LocalizedStringKey(title), symbol: symbol, selected: search.filter == value,
                 palette: theme) { search.filter = value }
    }

    @ViewBuilder
    private var listStatus: some View {
        if loadTask != nil {
            ProgressView(copy[.loading])
                .padding(.space2)
                .background(.regularMaterial, in: RoundedRectangle(cornerRadius: .space1))
        } else {
            switch state {
            case let .loaded(page) where page.users.isEmpty:
                AdministrativeEmptyView(title: copy[.noResults], systemImage: "person.2")
            case let .failed(failure):
                AdministrativeEmptyView(title: copy.failureMessage(failure), systemImage: "exclamationmark.triangle", actionTitle: copy[.retry], action: load)
            default:
                EmptyView()
            }
        }
    }

    private func enabledFilter() -> Bool? { switch search.filter { case .all: nil; case .enabled: true; case .disabled: false } }
    private func load() {
        loadTask?.cancel()
        // Keep the mounted list and its last rows while the next filter loads.
        if case .loaded = state {} else { state = .loading }
        let query = search.text
        let enabled = enabledFilter()
        loadTask = Task { @MainActor in
            let result = await store.load(scope: "users") { try await store.client.loadUsers(query: query, enabled: enabled, page: 1) }
            // A cancelled request must not clear a newer request's result or loading indicator.
            guard !Task.isCancelled else { return }
            loadTask = nil
            switch result {
            case .idle: break
            default: state = result
            }
        }
    }
    private func toggle(_ user: AdministrativeUser) {
        guard loadTask == nil, store.operationInFlight == nil else { return }
        Task {
            let result = await store.performValue(id: "toggle-user-\(user.id)") { try await store.client.setUserEnabled(id: user.id, enabled: !user.enabled) }
            if case .success = result { load() }
        }
    }

}

struct UserEditorView: View {
    @ObservedObject var store: AdministrativeSettingsStore
    let userID: String?
    @State private var state: AdministrativeLoadState<UserEditorSnapshot> = .idle
    @State private var draft = UserDraft.empty
    @State private var initialDraft = UserDraft.empty
    @State private var resetPasswordShown = false
    @State private var newPassword = ""
    @State private var userToDelete: AdministrativeUser?
    private enum Field: Hashable { case name, account, password }
    @FocusState private var focusedField: Field?
    @State private var restoreField: Field?
    @State private var discardShown = false
    @State private var exitAfterConfirmation = false
    @State private var operationTask: Task<Void, Never>?
    @State private var reload = 0
    @Environment(\.dismiss) private var dismiss
    @Environment(\.administrativeCopy) private var copy

    private var hasChanges: Bool { draft != initialDraft }
    private var working: Bool { store.operationInFlight != nil || operationTask != nil }

    var body: some View {
        AdministrativeStateView(state: state, retry: { reload += 1 }) { snapshot in
            AppForm {
                Section {
                    SettingsTextInputRow(verbatim: copy[.userName], systemImage: "person") {
                        TextField(LocalizedStringKey(copy[.userName]), text: $draft.displayName, prompt: Text("common.required"))
                            .focused($focusedField, equals: .name)
                            .textContentType(.name)
                            .accessibilityIdentifier("settings.user.name")
                    }
                    SettingsTextInputRow(verbatim: copy[.account], systemImage: "at") {
                        TextField(LocalizedStringKey(copy[.account]), text: $draft.account, prompt: Text("common.required"))
                            .focused($focusedField, equals: .account)
                            .keyboardType(.default).textContentType(.username)
                            .textInputAutocapitalization(.never).autocorrectionDisabled()
                    }
                    if userID == nil {
                        SettingsTextInputRow(verbatim: copy[.initialPassword], systemImage: "key") {
                            SecureField(LocalizedStringKey(copy[.initialPassword]), text: $draft.initialPassword, prompt: Text("common.required"))
                            .focused($focusedField, equals: .password)
                                .textContentType(.newPassword)
                        }
                    }
                } footer: {
                    if userID == nil { Text(copy[.initialPasswordHint]) }
                }
                Section {
                    SettingsChoiceRow(title: copy[.interfaceLanguage], systemImage: "globe",
                                      options: AdministrativeSettingsLocale.allCases, selection: $draft.locale,
                                      label: { $0 == .zhCN ? "简体中文" : "English" },
                                      onOpen: pauseFocus, onReturn: resumeFocus)
                    SettingsChoiceRow(title: copy[.role], systemImage: "person.badge.key",
                                      options: UserRole.allCases, selection: $draft.role,
                                      label: { $0 == .member ? copy[.member] : copy[.administrator] },
                                      onOpen: pauseFocus, onReturn: resumeFocus)
                    if userID != nil {
                        SettingsChoiceRow(title: copy[.accountStatus], systemImage: "person.crop.circle",
                                          options: [true, false], selection: $draft.enabled,
                                          label: { $0 ? copy[.userStatusActive] : copy[.userStatusDisabled] },
                                          onOpen: pauseFocus, onReturn: resumeFocus)
                    }
                    if let created = snapshot.user?.createdAt {
                        SettingsValueRow(verbatim: copy[.createdAt], value: created.administrativeFormatted(locale: copy.locale), systemImage: "calendar")
                    }
                }
                if draft.role == .administrator {
                    Section { Text(copy[.adminPermissionsHint]).appTextStyle(.label) }
                } else {
                    Section {
                        SettingsToggleRow(LocalizedStringKey(copy[.manageSystemPermission]), systemImage: "gearshape", isOn: $draft.canManageSystem)
                    } header: {
                        SettingsSectionHeader(verbatim: copy[.managementPermissions])
                    } footer: {
                        Text(copy[.managementPermissionsHint])
                    }
                    Section {
                        SettingsToggleRow(LocalizedStringKey(copy[.manualImports]), systemImage: "square.and.arrow.down", isOn: $draft.canViewManualImports)
                    } header: {
                        SettingsSectionHeader(verbatim: copy[.libraryPermissions])
                    } footer: {
                        Text(copy[.manualImportsHint])
                    }
                    Section {
                        ForEach(snapshot.scopes) { scope in
                            SettingsToggleRow(verbatim: scope.displayName, subtitle: scope.serverPath, systemImage: "books.vertical", isOn: Binding(
                                get: { draft.libraryIDs.contains(scope.id) },
                                set: { if $0 { draft.libraryIDs.insert(scope.id) } else { draft.libraryIDs.remove(scope.id) } }
                            ))
                        }
                    } footer: {
                        Text(copy[.emptyPermissionsHint])
                    }
                }
                if let user = snapshot.user {
                    Section {
                        SettingsActionRow(verbatim: copy[.resetPassword], systemImage: "key") {
                            pauseFocus()
                            newPassword = ""
                            resetPasswordShown = true
                        }
                        SettingsActionRow(verbatim: copy[.deleteUser], systemImage: "trash", role: .destructive) {
                            pauseFocus()
                            userToDelete = user
                        }
                    }
                }
            }
            .disabled(working)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .top)
        .appGroupedCanvas()
        .safeAreaInset(edge: .bottom, spacing: 0) {
            AdministrativeBottomAction(title: copy[.save], working: working,
                disabled: working || !hasChanges || !draft.shared.isValidForSave(creating: userID == nil, originalAccount: initialDraft.account) || !loaded,
                action: save)
        }
        .administrativeNotice(store: store)
        .environment(\.isCurrentSettingsLayer, !resetPasswordShown && userToDelete == nil)
        .interactiveDismissDisabled(hasChanges || working)
        .background(PanelDismissGuard(blocked: hasChanges || working, onAttempt: requestClose))
        .sheet(isPresented: $discardShown, onDismiss: finishConfirmation) {
            AppConfirmationSheet(title: Text(verbatim: copy[.discardUserChanges]),
                                 confirm: Text(verbatim: copy[.discardChanges])) { exitAfterConfirmation = true }
        }
        .sheet(isPresented: $resetPasswordShown, onDismiss: resumeFocus) { resetPasswordSheet }
        .sheet(item: $userToDelete, onDismiss: finishConfirmation) { user in
            UserDeletionSheet(store: store, user: user) {
                store.userListChanged()
                exitAfterConfirmation = true
            }
        }
        .appActionSheet(Text(verbatim: userID == nil ? copy[.newUser] : copy[.editUser]),
                        parent: Text(verbatim: copy[.usersTitle]), onClose: requestClose)
        .presentationDetents([.large])
        .task(id: reload) { if !loaded { await load() } }
        .onDisappear { operationTask?.cancel() }
    }

    private func pauseFocus() {
        restoreField = focusedField
        focusedField = nil
    }

    private func resumeFocus() {
        focusedField = restoreField
        restoreField = nil
    }

    private func requestClose() {
        guard !working else { return }
        if hasChanges {
            pauseFocus()
            discardShown = true
        } else { dismiss() }
    }

    private func finishConfirmation() {
        if exitAfterConfirmation { dismiss() } else { resumeFocus() }
    }

    private var loaded: Bool { if case .loaded = state { true } else { false } }
    private var resetPasswordSheet: some View {
        AppForm {
            Section {
                SettingsTextInputRow(verbatim: copy[.newPassword], systemImage: "key") {
                    SecureField(LocalizedStringKey(copy[.newPassword]), text: $newPassword).textContentType(.newPassword)
                }
            } footer: {
                Text(copy[.resetSessionsHint]).appTextStyle(.label)
            }
        }
        .disabled(working)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            AdministrativeBottomAction(title: copy[.resetAndRequireLogin], working: working,
                disabled: working || !AdministrativeInputValidation.isValidPassword(newPassword), action: resetPassword)
        }
        .administrativeNotice(store: store)
        .appActionSheet(Text(verbatim: copy[.resetPassword])) { if !working { resetPasswordShown = false } }
        .presentationDetents([.medium, .large])
        .interactiveDismissDisabled(working)
        .onDisappear { newPassword = "" }
    }

    private func load() async {
        state = .loading
        let result = await store.load(scope: "user-editor") { try await store.client.loadUserEditor(id: userID) }
        guard !Task.isCancelled else { return }
        state = result
        if case let .loaded(snapshot) = result {
            if let user = snapshot.user {
                draft = UserDraft(displayName: user.displayName, account: user.account, role: user.role, enabled: user.enabled,
                    canManageSystem: user.canManageSystem, locale: user.locale, initialPassword: "",
                    canViewManualImports: user.canViewManualImports, libraryIDs: user.libraryIDs)
            } else { draft = .empty }
            initialDraft = draft
        }
    }
    private func save() {
        guard loaded, !working, hasChanges, draft.shared.isValidForSave(creating: userID == nil, originalAccount: initialDraft.account) else { return }
        let input = draft
        operationTask = Task { @MainActor in
            defer { operationTask = nil }
            let result = await store.performValue(id: "save-user") {
                if let userID { return try await store.client.updateUser(id: userID, draft: input) }
                return try await store.client.createUser(input)
            }
            if case .success = result, !Task.isCancelled {
                draft.initialPassword = ""
                initialDraft = draft
                store.userListChanged()
                dismiss()
            }
        }
    }
    private func resetPassword() {
        guard let userID, !working, AdministrativeInputValidation.isValidPassword(newPassword) else { return }
        let password = newPassword
        operationTask = Task { @MainActor in
            defer { operationTask = nil }
            if await store.perform(id: "reset-password", operation: { try await store.client.resetUserPassword(id: userID, newPassword: password) }), !Task.isCancelled {
                newPassword = ""; resetPasswordShown = false
            }
        }
    }
}

private struct UserDeletionSheet: View {
    @ObservedObject var store: AdministrativeSettingsStore
    let user: AdministrativeUser
    let onDeleted: () -> Void
    @State private var confirmation = ""
    @State private var operationTask: Task<Void, Never>?
    @Environment(\.dismiss) private var dismiss
    @Environment(\.administrativeCopy) private var copy

    var body: some View {
        AppForm {
            Section {
                Text(copy[.permanentDeleteHint]).appTextStyle(.label)
                Text(verbatim: user.account).appTextStyle(.callout)
                TextField(copy[.deleteAccountConfirmation], text: $confirmation)
                    .keyboardType(.default).textInputAutocapitalization(.never).autocorrectionDisabled()
                    .appTextStyle(.callout).frame(minHeight: .iosMinimumTouchTarget)
            }
        }
        .disabled(working)
        .safeAreaInset(edge: .bottom, spacing: 0) {
            AdministrativeBottomAction(title: copy[.deleteUser], destructive: true, working: working,
                disabled: working || !AdministrativeInputValidation.validDeletion(account: user.account, confirmation: confirmation),
                action: delete)
        }
        .administrativeNotice(store: store)
        .appActionSheet(Text(verbatim: copy[.deleteUserTitle])) { if !working { dismiss() } }
        .presentationDetents([.medium, .large])
        .interactiveDismissDisabled(working)
        .onDisappear { operationTask?.cancel() }
    }
    private var working: Bool { store.operationInFlight != nil || operationTask != nil }
    private func delete() {
        guard !working, AdministrativeInputValidation.validDeletion(account: user.account, confirmation: confirmation) else { return }
        let input = confirmation
        operationTask = Task { @MainActor in
            defer { operationTask = nil }
            if await store.perform(id: "delete-user-\(user.id)", operation: { try await store.client.deleteUser(id: user.id, confirmation: input) }), !Task.isCancelled {
                dismiss(); onDeleted()
            }
        }
    }
}
