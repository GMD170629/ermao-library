import SwiftUI

struct EmailKindleSettingsView: View {
    enum Tab: Hashable { case kindle, smtp }
    @ObservedObject var store: AdministrativeSettingsStore
    @State private var state: AdministrativeLoadState<EmailKindleSnapshot> = .idle
    @State private var tab: Tab = .kindle
    @State private var kindle: KindleSettings?
    @State private var smtp: SMTPSettings?
    @State private var initialKindle: KindleSettings?
    @State private var initialSMTP: SMTPSettings?
    @State private var testSucceeded = false

    @Environment(\.administrativeCopy) private var copy

    var body: some View {
        VStack(spacing: 0) {
            if snapshot?.canManageSMTP == true {
                SettingsTabPicker(verbatim: copy[.emailKindle], selection: $tab) {
                    Text(copy[.kindleTab]).tag(Tab.kindle)
                    Text(copy[.smtpTab]).tag(Tab.smtp)
                }
                .disabled(store.operationInFlight != nil)
            }

            AdministrativeStateView(state: state, retry: load) { _ in
                if tab == .kindle { kindleForm } else { smtpForm }
            }
            .disabled(store.operationInFlight != nil)
        }
        .appGroupedCanvas()
        .navigationTitle(copy[.emailKindle])
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if currentSettingsAreLoaded {
                ToolbarItem(placement: .confirmationAction) {
                    AdministrativeToolbarAction(
                        title: currentSaveTitle,
                        working: currentSaveIsWorking,
                        disabled: currentSaveIsDisabled,
                        action: saveCurrentTab
                    )
                }
            }
        }
        .task { await loadAsync() }
        .onDisappear { store.cancelPendingRequests() }
        .onChange(of: tab) { _, _ in testSucceeded = false }
        .onChange(of: smtp) { _, _ in testSucceeded = false }
    }

    private var snapshot: EmailKindleSnapshot? {
        guard case let .loaded(value) = state else { return nil }; return value
    }

    private var kindleForm: some View {
        Group {
            if let binding = Binding($kindle) {
                AppForm {
                    Section {
                        SettingsTextInputRow(LocalizedStringKey(copy[.kindleRecipient])) {
                            TextField(LocalizedStringKey(copy[.kindleRecipient]), text: binding.recipient, prompt: Text(verbatim: "…@kindle.com"))
                                .keyboardType(.emailAddress).textInputAutocapitalization(.never).autocorrectionDisabled()
                        }
                    }
                    Section {
                        SettingsValueRow(
                            verbatim: "SMTP",
                            value: binding.wrappedValue.smtpConfigured ? copy[.enabled] : copy[.disabled]
                        )
                        if !binding.wrappedValue.senderEmail.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            SettingsValueRow(
                                LocalizedStringKey(copy[.senderEmail]),
                                value: binding.wrappedValue.senderEmail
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

    private var smtpForm: some View {
        Group {
            if let binding = Binding($smtp) {
                AppForm {
                    Section {
                        SettingsTextInputRow(LocalizedStringKey(copy[.smtpHost])) {
                            TextField(LocalizedStringKey(copy[.smtpHost]), text: binding.host, prompt: Text(verbatim: "smtp.example.com"))
                                .textInputAutocapitalization(.never).autocorrectionDisabled()
                        }
                        SettingsTextInputRow(LocalizedStringKey(copy[.smtpPort])) {
                            TextField(LocalizedStringKey(copy[.smtpPort]), value: binding.port, format: .number)
                                .keyboardType(.numberPad)
                        }
                        SettingsFieldRow(LocalizedStringKey(copy[.smtpEncryption])) {
                            Picker(LocalizedStringKey(copy[.smtpEncryption]), selection: binding.encryption) {
                                ForEach(SMTPEncryption.allCases, id: \.self) { value in
                                    Text(encryptionTitle(value)).tag(value)
                                }
                            }
                            .labelsHidden()
                        }
                        SettingsTextInputRow(LocalizedStringKey(copy[.senderEmail])) {
                            TextField(LocalizedStringKey(copy[.senderEmail]), text: binding.senderEmail, prompt: Text(verbatim: "name@example.com"))
                                .keyboardType(.emailAddress).textInputAutocapitalization(.never).autocorrectionDisabled()
                        }
                        SettingsTextInputRow(LocalizedStringKey(copy[.username])) {
                            TextField(LocalizedStringKey(copy[.username]), text: binding.username, prompt: Text("settings.field.optional"))
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                        }
                        SettingsTextInputRow(LocalizedStringKey(copy[.senderName])) {
                            TextField(LocalizedStringKey(copy[.senderName]), text: binding.senderName, prompt: Text("settings.field.optional"))
                        }
                        SettingsTextInputRow(LocalizedStringKey(copy[.maximumAttachment])) {
                            TextField(LocalizedStringKey(copy[.maximumAttachment]), value: binding.maximumAttachmentMegabytes, format: .number)
                                .keyboardType(.decimalPad)
                        }
                        SettingsTextInputRow(LocalizedStringKey(copy[.password])) {
                            SecureField(
                                LocalizedStringKey(copy[.password]),
                                text: binding.replacementPassword,
                                prompt: binding.wrappedValue.hasPassword ? Text(verbatim: copy[.passwordConfigured]) : Text("settings.field.optional")
                            )
                        }
                    } footer: {
                        Text("management.attachmentHint")
                    }
                    Section {
                        SettingsActionRow(
                            LocalizedStringKey(testSucceeded ? copy[.smtpTestSucceeded] : copy[.sendTestEmail])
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

    private var currentSettingsAreLoaded: Bool {
        switch tab {
        case .kindle: kindle != nil
        case .smtp: smtp != nil
        }
    }
    private var currentSaveTitle: String {
        tab == .kindle ? copy[.saveKindle] : copy[.saveSMTP]
    }
    private var currentSaveIsWorking: Bool {
        store.operationInFlight == (tab == .kindle ? "save-kindle" : "save-smtp")
    }
    private var currentSaveIsDisabled: Bool {
        if store.operationInFlight != nil { return true }
        switch tab {
        case .kindle:
            guard let kindle, let initialKindle else { return true }
            return !isValidKindleEmail(kindle.recipient) || kindle == initialKindle
        case .smtp:
            guard let smtp, let initialSMTP else { return true }
            return !isValidSMTP(smtp) || smtp == initialSMTP
        }
    }
    private var smtpTestIsDisabled: Bool {
        guard let smtp else { return true }
        return store.operationInFlight != nil || !isValidSMTP(smtp)
    }
    private func saveCurrentTab() {
        switch tab {
        case .kindle:
            if let kindle { saveKindle(kindle) }
        case .smtp:
            if let smtp { saveSMTP(smtp) }
        }
    }
    private func load() { Task { await loadAsync() } }
    private func loadAsync() async {
        state = .loading
        let loaded = await store.load(scope: "email-kindle") { try await store.client.loadEmailAndKindle() }
        state = loaded
        if case let .loaded(value) = loaded {
            kindle = value.kindle
            smtp = value.smtp
            initialKindle = value.kindle
            initialSMTP = value.smtp
        }
    }
    private func saveKindle(_ value: KindleSettings) {
        guard store.operationInFlight == nil, isValidKindleEmail(value.recipient) else { return }
        Task {
            let result = await store.performValue(id: "save-kindle") { try await store.client.saveKindle(value) }
            if case let .success(updated) = result {
                kindle = updated
                initialKindle = updated
            }
        }
    }
    private func saveSMTP(_ value: SMTPSettings) {
        guard store.operationInFlight == nil, isValidSMTP(value) else { return }
        Task {
            let result = await store.performValue(id: "save-smtp") { try await store.client.saveSMTP(value) }
            if case let .success(updated) = result {
                smtp = updated
                initialSMTP = updated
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
    private func isValidKindleEmail(_ rawValue: String) -> Bool {
        AdministrativeInputValidation.isValidOptionalEmail(rawValue)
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
            Picker(copy[.kindleQueueTitle], selection: $filter) {
                Text(copy[.all]).tag(Filter.all); Text(copy[.sending]).tag(Filter.sending); Text(copy[.failed]).tag(Filter.failed)
            }
            .appSegmentBar()
            AdministrativeStateView(state: state, retry: load) { tasks in
                AppGroupedList { ForEach(filtered(tasks)) { task in taskRow(task) } }
                    .overlay { if filtered(tasks).isEmpty { AdministrativeEmptyView(title: copy[.empty], systemImage: "paperplane") } }
            }
            .disabled(store.operationInFlight != nil)
        }
        .appGroupedCanvas()
        .navigationTitle(copy[.kindleQueueTitle])
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .topBarTrailing) {
                Button(action: load) {
                    Label(copy[.refresh], systemImage: "arrow.clockwise")
                        .labelStyle(.iconOnly)
                        .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
                }
                .tint(nil)
                .disabled(store.operationInFlight != nil)
            }
        }
        .confirmationDialog(copy[.deleteKindleTitle], isPresented: Binding(get: { taskToDelete != nil }, set: { if !$0 { taskToDelete = nil } }), titleVisibility: .visible) {
            if let taskToDelete { Button(copy[.delete], role: .destructive) { delete(taskToDelete) }.disabled(store.operationInFlight != nil) }
            Button(copy[.cancel], role: .cancel) { taskToDelete = nil }
        } message: { Text(copy[.deleteKindleMessage]) }
        .task { await loadAsync() }
        .onDisappear { store.cancelPendingRequests() }
        .administrativeNotice(store: store)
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
            Image(systemName: image).frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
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
