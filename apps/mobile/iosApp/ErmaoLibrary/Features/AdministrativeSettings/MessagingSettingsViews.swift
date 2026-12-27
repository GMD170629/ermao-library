import SwiftUI

struct KindleSettingsView: View {
    @ObservedObject var store: AdministrativeSettingsStore
    @State private var state: AdministrativeLoadState<KindleSettings> = .idle
    @State private var kindle: KindleSettings?
    @Environment(\.administrativeCopy) private var copy

    var body: some View {
        AdministrativeStateView(state: state, retry: { Task { await load() } }) { _ in
            kindleForm.disabled(store.operationInFlight != nil)
        }
        .appGroupedCanvas()
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if case let .loaded(initial) = state, let kindle {
                AdministrativeBottomAction(
                    title: copy[.saveKindle],
                    working: store.operationInFlight == "save-kindle",
                    disabled: store.operationInFlight != nil || kindle == initial ||
                        !AdministrativeInputValidation.isValidOptionalEmail(kindle.recipient),
                    action: { saveKindle(kindle) }
                )
            }
        }
        .appActionSheet(Text(verbatim: copy[.sendToKindle]), parent: Text("tab.me"))
        .presentationDetents([.large])
        .task { await load() }
        .onDisappear { store.cancelPendingRequests() }
    }

    private var kindleForm: some View {
        Group {
            if let binding = Binding($kindle) {
                AppForm {
                    Section {
                        SettingsTextInputRow(verbatim: copy[.kindleRecipient], systemImage: "paperplane") {
                            TextField(LocalizedStringKey(copy[.kindleRecipient]), text: binding.recipient, prompt: Text(verbatim: "…@kindle.com"))
                                .keyboardType(.emailAddress).textInputAutocapitalization(.never).autocorrectionDisabled()
                        }
                    }
                    Section {
                        SettingsValueRow(
                            verbatim: "SMTP",
                            value: binding.wrappedValue.smtpConfigured ? copy[.enabled] : copy[.disabled], systemImage: "server.rack"
                        )
                        if !binding.wrappedValue.senderEmail.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            SettingsValueRow(
                                LocalizedStringKey(copy[.senderEmail]),
                                value: binding.wrappedValue.senderEmail, systemImage: "envelope"
                            )
                        }
                    }
                }
                .administrativeNotice(store: store)
            } else {
                SettingsLoadingState(title: LocalizedStringKey(copy[.loading]))
            }
        }
    }

    private func load() async {
        state = .loading
        let loaded = await store.load(scope: "email-kindle") { try await store.client.loadKindleSettings() }
        if case let .loaded(value) = loaded { kindle = value }
        state = loaded
    }

    private func saveKindle(_ value: KindleSettings) {
        guard store.operationInFlight == nil, AdministrativeInputValidation.isValidOptionalEmail(value.recipient) else { return }
        Task {
            let result = await store.performValue(id: "save-kindle") { try await store.client.saveKindle(value) }
            if case let .success(updated) = result {
                kindle = updated
                state = .loaded(updated)
                store.updateKindleSummary(updated)
            }
        }
    }
}

struct SMTPSettingsView: View {
    @ObservedObject var store: AdministrativeSettingsStore
    @State private var state: AdministrativeLoadState<SMTPSettings> = .idle
    @State private var smtp: SMTPSettings?
    private enum Field: Hashable { case host, port, senderEmail, username, senderName, attachment, password }
    @FocusState private var focusedField: Field?
    @State private var restoreField: Field?
    @State private var testSucceeded = false
    @Environment(\.administrativeCopy) private var copy

    var body: some View {
        AdministrativeStateView(state: state, retry: { Task { await load() } }) { _ in
            smtpForm.disabled(store.operationInFlight != nil)
        }
        .appGroupedCanvas()
        .safeAreaInset(edge: .bottom, spacing: 0) {
            if case let .loaded(initial) = state, let smtp {
                AdministrativeBottomAction(
                    title: copy[.saveSMTP],
                    working: store.operationInFlight == "save-smtp",
                    disabled: store.operationInFlight != nil || smtp == initial || !isValidSMTP(smtp),
                    action: { saveSMTP(smtp) }
                )
            }
        }
        .appActionSheet(Text(verbatim: copy[.outgoingMail]), parent: Text("tab.me"))
        .presentationDetents([.large])
        .task { await load() }
        .onDisappear { store.cancelPendingRequests() }
        .onChange(of: smtp) { _, _ in testSucceeded = false }
    }

    private var smtpForm: some View {
        Group {
            if let binding = Binding($smtp) {
                AppForm {
                    Section {
                        SettingsTextInputRow(verbatim: copy[.smtpHost], systemImage: "server.rack") {
                            TextField(LocalizedStringKey(copy[.smtpHost]), text: binding.host, prompt: Text(verbatim: "smtp.example.com"))
                                .textInputAutocapitalization(.never).autocorrectionDisabled()
                                .focused($focusedField, equals: .host)
                        }
                        SettingsTextInputRow(verbatim: copy[.smtpPort], systemImage: "number") {
                            TextField(LocalizedStringKey(copy[.smtpPort]), value: binding.port, format: .number)
                                .keyboardType(.numberPad)
                                .focused($focusedField, equals: .port)
                        }
                        SettingsChoiceRow(title: copy[.smtpEncryption], systemImage: "lock.shield",
                                          options: SMTPEncryption.allCases, selection: binding.encryption,
                                          label: encryptionTitle, onOpen: {
                            restoreField = focusedField
                            focusedField = nil
                        }, onReturn: {
                            focusedField = restoreField
                            restoreField = nil
                        })
                        SettingsTextInputRow(verbatim: copy[.senderEmail], systemImage: "envelope") {
                            TextField(LocalizedStringKey(copy[.senderEmail]), text: binding.senderEmail, prompt: Text(verbatim: "name@example.com"))
                                .keyboardType(.emailAddress).textInputAutocapitalization(.never).autocorrectionDisabled()
                                .focused($focusedField, equals: .senderEmail)
                        }
                        SettingsTextInputRow(verbatim: copy[.username], systemImage: "person") {
                            TextField(LocalizedStringKey(copy[.username]), text: binding.username, prompt: Text("settings.field.optional"))
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .focused($focusedField, equals: .username)
                        }
                        SettingsTextInputRow(verbatim: copy[.senderName], systemImage: "person.text.rectangle") {
                            TextField(LocalizedStringKey(copy[.senderName]), text: binding.senderName, prompt: Text("settings.field.optional"))
                                .focused($focusedField, equals: .senderName)
                        }
                        SettingsTextInputRow(verbatim: copy[.maximumAttachment], systemImage: "paperclip") {
                            TextField(LocalizedStringKey(copy[.maximumAttachment]), value: binding.maximumAttachmentMegabytes, format: .number)
                                .keyboardType(.decimalPad)
                                .focused($focusedField, equals: .attachment)
                        }
                        SettingsTextInputRow(verbatim: copy[.password], systemImage: "key") {
                            SecureField(
                                LocalizedStringKey(copy[.password]),
                                text: binding.replacementPassword,
                                prompt: binding.wrappedValue.hasPassword ? Text(verbatim: copy[.passwordConfigured]) : Text("settings.field.optional")
                            )
                                .focused($focusedField, equals: .password)
                        }
                    } footer: {
                        Text("management.attachmentHint")
                    }
                    Section {
                        SettingsActionRow(
                            LocalizedStringKey(testSucceeded ? copy[.smtpTestSucceeded] : copy[.sendTestEmail]), systemImage: "paperplane"
                        ) { testSMTP() }
                        .disabled(smtpTestIsDisabled)
                    }
                }
                .administrativeNotice(store: store)
            } else {
                SettingsLoadingState(title: LocalizedStringKey(copy[.loading]))
            }
        }
    }

    private var smtpTestIsDisabled: Bool {
        guard let smtp else { return true }
        return store.operationInFlight != nil || !isValidSMTP(smtp)
    }

    private func load() async {
        state = .loading
        let loaded = await store.load(scope: "smtp") { try await store.client.loadSMTPSettings() }
        if case let .loaded(value) = loaded { smtp = value }
        state = loaded
    }

    private func saveSMTP(_ value: SMTPSettings) {
        guard store.operationInFlight == nil, isValidSMTP(value) else { return }
        Task {
            let result = await store.performValue(id: "save-smtp") { try await store.client.saveSMTP(value) }
            if case let .success(updated) = result {
                smtp = updated
                state = .loaded(updated)
            }
        }
    }

    private func testSMTP() {
        guard let smtp, isValidSMTP(smtp), store.operationInFlight == nil else { return }
        Task {
            let ok = await store.perform(id: "test-smtp", success: .smtpTestSucceeded) { try await store.client.sendSMTPTest(smtp) }
            if ok { testSucceeded = true }
        }
    }
    private func isValidSMTP(_ value: SMTPSettings) -> Bool {
        guard AdministrativeInputValidation.isValidSMTPHost(value.host),
              AdministrativeInputValidation.isValidSMTPPort(value.port),
              AdministrativeInputValidation.isValidEmail(value.senderEmail) else { return false }
        guard let maximumAttachment = value.maximumAttachmentMegabytes else { return true }
        return AdministrativeInputValidation.isValidAttachmentMegabytes(maximumAttachment)
    }

    private func encryptionTitle(_ value: SMTPEncryption) -> String {
        switch value {
        case .none: copy[.noEncryption]
        case .startTLS: "STARTTLS"
        case .tls: "TLS"
        }
    }
}

struct KindleQueueView: View {
    var cover: (String?, String) -> AnyView = { _, _ in AnyView(Image(systemName: "book.closed").foregroundStyle(.secondary)) }
    enum Filter: Hashable { case all, sending, failed }
    @ObservedObject var store: AdministrativeSettingsStore
    @State private var state: AdministrativeLoadState<[KindleSendTask]> = .idle
    @State private var filter: Filter = .all
    @State private var taskToDelete: KindleSendTask?
    @Environment(\.administrativeCopy) private var copy
    @Environment(\.appTheme) private var theme

    var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: .space1) {
                PanelSegments(palette: theme) {
                    filterTab(.all, copy[.all], "tray")
                    filterTab(.sending, copy[.sending], "paperplane")
                    filterTab(.failed, copy[.failed], "exclamationmark.circle")
                }
                Button(action: load) {
                    Label(copy[.refresh], systemImage: "arrow.clockwise")
                        .labelStyle(.iconOnly)
                        .font(.system(size: CGFloat(PanelMetrics.settingIconSize)))
                        .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
                }
                .disabled(store.operationInFlight != nil)
            }
            .padding(.horizontal, .space2).padding(.top, .space1)
            AdministrativeStateView(state: state, retry: load) { tasks in
                AppGroupedList { ForEach(filtered(tasks)) { task in taskRow(task) } }
                    .overlay { if filtered(tasks).isEmpty { AdministrativeEmptyView(title: copy[.empty], systemImage: "paperplane") } }
            }
            .disabled(store.operationInFlight != nil)
        }
        .appGroupedCanvas()
        .sheet(item: $taskToDelete) { task in
            AppConfirmationSheet(title: Text(verbatim: copy[.deleteKindleTitle]),
                                 message: Text(verbatim: copy[.deleteKindleMessage]),
                                 confirm: Text(verbatim: copy[.delete])) { delete(task) }
        }
        .appActionSheet(Text(verbatim: copy[.kindleQueueTitle]), parent: Text("tab.me"))
        .presentationDetents([.large])
        .task { await loadAsync() }
        .onDisappear { store.cancelPendingRequests() }
        .administrativeNotice(store: store)
    }

    private func filterTab(_ value: Filter, _ title: String, _ symbol: String) -> some View {
        PanelTab(title: LocalizedStringKey(title), symbol: symbol, selected: filter == value,
                 palette: theme) { filter = value }
    }

    private func taskRow(_ task: KindleSendTask) -> some View {
        ContentListRow(title: task.title, cover: { cover(task.coverPath, task.title) }, actions: {
            if task.canCancel { queueAction(copy[.cancel], image: "xmark") { cancel(task) } }
            if task.canRetry { queueAction(copy[.retry], image: "arrow.clockwise") { retry(task) } }
            if task.canDelete { queueAction(copy[.delete], image: "trash") { taskToDelete = task } }
        }, description: {
            if task.status == .failed, let error = task.errorCode, !error.isEmpty {
                Text(error).foregroundStyle(.red).lineLimit(1).truncationMode(.tail)
            } else if let progress = task.progress, task.status == .sending {
                ProgressView(value: progress).tint(theme.actionAccent)
            }
        })
        .accessibilityIdentifier("kindle.task.\(task.id)")
    }

    private func queueAction(_ label: String, image: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: image).font(.system(size: CGFloat(PanelMetrics.settingIconSize))).frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
        }
        .buttonStyle(.borderless).foregroundStyle(theme.textPrimary)
        .accessibilityLabel(Text(label)).disabled(store.operationInFlight != nil)
    }

    private func filtered(_ tasks: [KindleSendTask]) -> [KindleSendTask] {
        switch filter { case .all: tasks; case .sending: tasks.filter { $0.status == .sending || $0.status == .queued }; case .failed: tasks.filter { $0.status == .failed } }
    }
    private func load() { Task { await loadAsync() } }
    private func loadAsync() async {
        state = .loading
        state = await store.load(scope: "kindle-queue") { try await store.client.loadKindleTasks(status: nil) }
    }
    private func cancel(_ task: KindleSendTask) { mutate("cancel-kindle-\(task.id)") { try await store.client.cancelKindleTask(id: task.id) } }
    private func retry(_ task: KindleSendTask) { mutate("retry-kindle-\(task.id)") { try await store.client.retryKindleTask(id: task.id) } }
    private func delete(_ task: KindleSendTask) { taskToDelete = nil; mutate("delete-kindle-\(task.id)") { try await store.client.deleteKindleTask(id: task.id) } }
    private func mutate(_ id: String, operation: @escaping @Sendable () async throws -> Void) {
        guard store.operationInFlight == nil else { return }
        Task { if await store.perform(id: id, operation: operation) { await loadAsync() } }
    }
}
