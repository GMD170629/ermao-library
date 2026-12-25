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
        .navigationTitle(copy[.sendToKindle])
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if case let .loaded(initial) = state, let kindle {
                ToolbarItem(placement: .confirmationAction) {
                    AdministrativeToolbarAction(
                        title: copy[.saveKindle],
                        working: store.operationInFlight == "save-kindle",
                        disabled: store.operationInFlight != nil || kindle == initial ||
                            !AdministrativeInputValidation.isValidOptionalEmail(kindle.recipient),
                        action: { saveKindle(kindle) }
                    )
                }
            }
        }
        .task { await load() }
        .onDisappear { store.cancelPendingRequests() }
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
    @State private var testSucceeded = false
    @Environment(\.administrativeCopy) private var copy

    var body: some View {
        AdministrativeStateView(state: state, retry: { Task { await load() } }) { _ in
            smtpForm.disabled(store.operationInFlight != nil)
        }
        .appGroupedCanvas()
        .navigationTitle(copy[.outgoingMail])
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if case let .loaded(initial) = state, let smtp {
                ToolbarItem(placement: .confirmationAction) {
                    AdministrativeToolbarAction(
                        title: copy[.saveSMTP],
                        working: store.operationInFlight == "save-smtp",
                        disabled: store.operationInFlight != nil || smtp == initial || !isValidSMTP(smtp),
                        action: { saveSMTP(smtp) }
                    )
                }
            }
        }
        .task { await load() }
        .onDisappear { store.cancelPendingRequests() }
        .onChange(of: smtp) { _, _ in testSucceeded = false }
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
