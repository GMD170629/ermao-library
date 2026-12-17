import SwiftUI
import UIKit

struct LoginView: View {
    @ObservedObject var store: SessionStore
    var canCancel = false

    @Environment(\.appTheme) private var theme
    @Environment(\.openURL) private var openURL

    @Environment(\.pixelLength) private var pixel
    @State private var passwordVisible = false
    @FocusState private var focusedField: Field?
    @State private var isShowingServerSwitcher = false
    @State private var presentedAlert: PresentedAlert?

    private enum Field {
        case server
        case account
        case password
    }

    private enum PresentedAlert: String, Identifiable {
        case deleteServer
        case unavailable
        case incompatible
        case insecureTLS

        var id: String { rawValue }
    }

    private var isAuthenticating: Bool {
        store.isPerformingOperation ||
            store.snapshot.phase == .checkingServer ||
            store.snapshot.phase == .authenticating
    }

    private var hasInvalidCredentials: Bool {
        (store.snapshot.phase == .loginFailed && store.snapshot.reasonCode == "UNAUTHORIZED") ||
            store.snapshot.reasonCode == "INVALID_CREDENTIALS" ||
            store.operationErrorCode == "UNAUTHORIZED" ||
            store.operationErrorCode == "INVALID_CREDENTIALS"
    }

    @State private var fnosEntry: String?
    @State private var scanning = false
    @State private var scanResult: (text: String, addressOnly: Bool)?

    private var gateway: String? {
        store.mobile.gateway ?? store.selectedLoginProfile?.fnosBaseURL
    }

    var body: some View {
        NavigationStack {
            GeometryReader { viewport in
                let height = viewport.size.height
                let compact = height < CGFloat(GeneratedDesignTokens.Spacing.space8) * 9
                ScrollView {
                    VStack(spacing: 0) {
                        toolbar
                            .disabled(isAuthenticating || store.mobile.checking)
                        AppBrandMark(size: compact ? .space6 : CGFloat(GeneratedDesignTokens.Spacing.space8) + .space2)
                            .padding(.top, compact ? .space1 : min(.space6, height * 0.05))
                        Text("mobile_brand")
                            .appTextStyle(.title)
                            .accessibilityAddTraits(.isHeader)
                            .padding(.top, .space1Half)
                            .padding(.bottom, compact ? .space3 : .space5)
                        if store.mobile.checking {
                            LoginProgress(code: store.mobile.code, cancel: store.cancelMobileLogin)
                        } else {
                            fields.disabled(isAuthenticating)
                            feedback
                            PrimaryActionButton(
                                "auth.login.action", systemImage: "arrow.right",
                                isWorking: isAuthenticating, isDisabled: !isFormValid, action: loginIfValid
                            )
                            .accessibilityIdentifier("login-submit")
                            .padding(.top, .space3)
                            Spacer(minLength: .space4)
                            LoginShortcuts(
                                isFnosEntry: fnosEntry != nil, onScan: openScanner,
                                onAlternate: chooseAlternate
                            )
                            .disabled(isAuthenticating)
                            .padding(.bottom, compact ? .space2 : .space6)
                        }
                    }
                    .padding(.horizontal, .space3)
                    .frame(maxWidth: CGFloat(GeneratedDesignTokens.Spacing.space8) * 8, minHeight: height, alignment: .top)
                    .frame(maxWidth: .infinity)
                }
                .scrollDismissesKeyboard(.interactively)
            }
            .toolbar(.hidden, for: .navigationBar)
            .foregroundStyle(theme.textPrimary)
            .background(
                LinearGradient(
                    colors: [theme.accentSoft, theme.canvas, theme.canvas, theme.canvas],
                    startPoint: .top, endPoint: .bottom
                ).ignoresSafeArea()
            )
        }
        .sheet(isPresented: $isShowingServerSwitcher) {
            ServerSwitcherSheet(store: store, isPresented: $isShowingServerSwitcher)
        }
        .fullScreenCover(isPresented: $scanning, onDismiss: submitScan) {
            InvitationScanner { text, addressOnly in
                scanResult = (text, addressOnly)
                scanning = false
            }
        }
        .alert(item: $presentedAlert, content: makeAlert)
        .onAppear { presentAlert(for: store.snapshot.phase) }
        .onChange(of: store.snapshot.phase) { _, phase in presentAlert(for: phase) }
        .onChange(of: store.serverBaseURL) { _, _ in passwordVisible = false }
        .onChange(of: store.mobile.gateway) { _, selection in
            if selection != nil { fnosEntry = nil }
        }
        .onChange(of: fnosEntry != nil) { _, isFnos in
            passwordVisible = false
            focusedField = isFnos ? .server : nil
        }
    }

    private var toolbar: some View {
        HStack(spacing: 0) {
            if canCancel {
                Button { store.cancelServerSelection() } label: {
                    Image(systemName: "chevron.backward")
                        .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(Text("common.cancel"))
                .accessibilityIdentifier("login-entry-close")
            }
            Spacer(minLength: 0)
            if gateway != nil || store.selectedLoginProfile != nil {
                Menu {
                    if let gateway {
                        Button { fnosEntry = "" } label: {
                            Label("mobile_fnos_other", systemImage: "arrow.left.arrow.right")
                        }
                        .accessibilityIdentifier("login-other-fnos")
                        Button { store.forgetFnos(gateway) } label: {
                            Label("mobile_fnos_forget", systemImage: "rectangle.portrait.and.arrow.right")
                        }
                    }
                    if store.selectedLoginProfile != nil {
                        Button(role: .destructive) { presentedAlert = .deleteServer } label: {
                            Label("server.delete.current.action", systemImage: "trash")
                        }
                        .accessibilityHint(Text("server.delete.current.hint"))
                        .accessibilityIdentifier("login-delete-server")
                    }
                } label: {
                    Image(systemName: "gearshape")
                        .appTextStyle(.sectionTitle)
                        .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
                        .contentShape(Rectangle())
                }
                .accessibilityLabel(Text("mobile_manage_servers"))
                .accessibilityIdentifier("login-servers")
            }
        }
        .frame(minHeight: .space6)
        .padding(.top, .space1)
        .foregroundStyle(theme.textPrimary)
    }

    private func openScanner() {
        focusedField = nil
        store.dismissMobileNotice()
        scanning = true
    }

    private func submitScan() {
        guard let result = scanResult else { return }
        scanResult = nil
        fnosEntry = nil
        store.scanInvitation(result.text, device: UIDevice.current.model, addressOnly: result.addressOnly)
    }

    private func chooseAlternate() {
        focusedField = nil
        if fnosEntry != nil {
            fnosEntry = nil
            store.dismissMobileNotice()
        } else if let gateway {
            store.signInWithFnos(gateway)
        } else {
            store.dismissMobileNotice()
            fnosEntry = ""
        }
    }

    private var address: Binding<String> {
        Binding(
            get: { fnosEntry ?? store.serverBaseURL },
            set: { value in
                if fnosEntry != nil {
                    fnosEntry = value
                } else {
                    store.updateLoginAddress(value)
                }
            }
        )
    }

    private var fields: some View {
        VStack(alignment: .leading, spacing: 0) {
            addressField
            if fnosEntry != nil {
                Text("mobile_fnos_hint")
                    .appTextStyle(.caption)
                    .foregroundStyle(theme.textSecondary)
                    .padding(.leading, .space1)
                    .padding(.top, .space1)
            }
            if fnosEntry == nil {
                if hasInvalidServerAddress { fieldError("mobile_invalid_address") }
                field(.account, icon: "person") {
                    TextField("auth.account.placeholder", text: $store.account)
                        .textContentType(.username)
                        .focused($focusedField, equals: .account)
                        .submitLabel(.next)
                        .onSubmit { focusedField = .password }
                        .accessibilityLabel(Text("auth.account.label"))
                        .accessibilityIdentifier("login-username")
                }
                .padding(.top, .space3)
                passwordField.padding(.top, .space1Half)
                if hasInvalidCredentials {
                    fieldError("auth.invalidCredentials")
                } else if store.snapshot.phase == .loginFailed && store.mobile.notice == nil {
                    fieldError("common.requestFailed")
                }
            }
        }
        .textInputAutocapitalization(.never)
        .autocorrectionDisabled()
        .appTextStyle(.body)
    }

    private func field<Content: View>(_ id: Field, icon: String, @ViewBuilder content: () -> Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: CGFloat(GeneratedDesignTokens.Radii.panel), style: .continuous)
        return HStack(spacing: .space1Half) {
            Image(systemName: icon)
                .appTextStyle(.sectionTitle)
                .foregroundStyle(focusedField == id ? theme.actionAccent : theme.textTertiary)
                .frame(width: .space3)
                .accessibilityHidden(true)
            content()
        }
        .padding(.leading, .space2)
        .padding(.trailing, .spaceHalf)
        .frame(minHeight: .space6 + .space1)
        .background(theme.surfaceRaised, in: shape)
        .overlay {
            shape.strokeBorder(
                focusedField == id ? theme.actionAccent : theme.divider,
                lineWidth: focusedField == id ? pixel * 4 : pixel * 2
            ).allowsHitTesting(false)
        }
    }

    private var addressField: some View {
        let isFnos = fnosEntry != nil
        let label = LocalizedStringKey(isFnos ? "mobile_fnos_id" : "mobile_address")
        return field(.server, icon: isFnos ? "cloud" : "server.rack") {
            TextField(label, text: address)
                .keyboardType(.URL)
                .textContentType(.URL)
                .focused($focusedField, equals: .server)
                .submitLabel(isFnos ? .go : .next)
                .onSubmit {
                    if isFnos { loginIfValid() } else { focusedField = .account }
                }
                .accessibilityLabel(Text(label))
                .accessibilityIdentifier(isFnos ? "login-fnos-id" : "login-server-address")
            if !store.serverLoginSummaries.isEmpty {
                Button {
                    focusedField = nil
                    fnosEntry = nil
                    isShowingServerSwitcher = true
                } label: {
                    Image(systemName: "clock.arrow.circlepath")
                        .appTextStyle(.sectionTitle)
                        .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityLabel(Text("server.switch.action"))
                .accessibilityHint(Text("server.switch.hint"))
                .accessibilityIdentifier("login-switch-server")
            }
        }
    }

    private var passwordField: some View {
        field(.password, icon: "lock") {
            Group {
                if passwordVisible {
                    TextField("auth.password.placeholder", text: $store.password)
                } else {
                    SecureField("auth.password.placeholder", text: $store.password)
                }
            }
            .textContentType(.password)
            .focused($focusedField, equals: .password)
            .submitLabel(.go)
            .onSubmit(loginIfValid)
            .accessibilityLabel(Text("auth.password.label"))
            .accessibilityIdentifier("login-password")
            Button {
                let wasFocused = focusedField == .password
                passwordVisible.toggle()
                if wasFocused { focusedField = .password }
            } label: {
                Image(systemName: passwordVisible ? "eye.slash" : "eye")
                    .appTextStyle(.sectionTitle)
                    .frame(minWidth: .iosMinimumTouchTarget, minHeight: .iosMinimumTouchTarget)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .accessibilityLabel(passwordVisible ? Text("mobile_hide_password") : Text("mobile_show_password"))
        }
    }

    @ViewBuilder
    private var feedback: some View {
        if let notice = store.mobile.notice {
            Text(mobileMessage(notice))
                .appTextStyle(.callout)
                .foregroundStyle(notice == "FNOS_BINDING_REQUIRED" ? theme.textSecondary : theme.danger)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.top, .space1Half)
        } else if store.snapshot.phase == .accountDisabled {
            fieldError("auth.accountDisabled.message")
        } else if store.snapshot.phase == .serverConnectionFailed, !hasInvalidServerAddress,
                  store.snapshot.reasonCode?.hasPrefix("FNOS_") != true,
                  let url = URL(string: UIApplication.openSettingsURLString) {
            Button { openURL(url) } label: {
                Label("auth.network.settings", systemImage: "gearshape")
                    .frame(minHeight: .iosMinimumTouchTarget)
            }
            .foregroundStyle(theme.actionAccent)
            .accessibilityIdentifier("auth.network.settings")
        }
    }

    private var isFormValid: Bool {
        if let fnosEntry { return !fnosEntry.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty }
        return store.loginDestination != nil &&
            !store.account.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            !store.password.isEmpty
    }

    private var hasInvalidServerAddress: Bool {
        store.snapshot.reasonCode == "INVALID_ADDRESS" ||
            store.operationErrorCode == "INVALID_SERVER_ADDRESS"
    }

    private func loginIfValid() {
        guard isFormValid, !isAuthenticating else { return }
        focusedField = nil
        if let fnosEntry {
            store.signInWithFnos(fnosEntry.trimmingCharacters(in: .whitespacesAndNewlines))
        } else {
            store.loginToCurrentServer()
        }
    }

    private func fieldError(_ key: LocalizedStringKey) -> some View {
        Label(key, systemImage: "exclamationmark.circle.fill")
            .appTextStyle(.caption)
            .foregroundStyle(theme.danger)
            .padding(.top, .space1)
            .accessibilityElement(children: .combine)
    }

    private func presentAlert(for phase: SessionPhase) {
        guard !store.mobile.checking, store.mobile.notice == nil, store.mobile.webAddress == nil else {
            presentedAlert = nil
            return
        }
        switch phase {
        case .serverConnectionFailed:
            let gateway = store.snapshot.reasonCode?.hasPrefix("FNOS_") == true
            presentedAlert = hasInvalidServerAddress || gateway ? nil : .unavailable
        case .incompatibleServer: presentedAlert = .incompatible
        case .tlsRisk: presentedAlert = .insecureTLS
        case .loginFailed:
            presentedAlert = nil
            if hasInvalidCredentials {
                UIAccessibility.post(
                    notification: .announcement,
                    argument: String(localized: "auth.invalidCredentials")
                )
            }
        default:
            if presentedAlert != .deleteServer { presentedAlert = nil }
        }
    }

    private func makeAlert(_ alert: PresentedAlert) -> Alert {
        switch alert {
        case .deleteServer:
            return Alert(
                title: Text("server.delete.current.confirm.title"),
                message: Text(deleteConfirmationMessage),
                primaryButton: .destructive(Text("server.delete.confirm.action")) {
                    store.deleteSelectedLoginServer()
                },
                secondaryButton: .cancel()
            )
        case .unavailable:
            return Alert(
                title: Text("server.unavailable.title"),
                message: Text("server.unavailable.message"),
                primaryButton: .default(Text("server.retry.action"), action: loginIfValid),
                secondaryButton: .cancel()
            )
        case .incompatible:
            let copy = ServerCompatibilityCopy.resolve(reasonCode: store.snapshot.reasonCode)
            return Alert(
                title: Text(LocalizedStringKey(copy.titleKey)),
                message: Text(LocalizedStringKey(copy.messageKey)),
                dismissButton: .cancel()
            )
        case .insecureTLS:
            return Alert(
                title: Text("server.tls.risk.title"),
                message: Text("server.tls.risk.message"),
                primaryButton: .destructive(Text("server.tls.accept.action")) {
                    store.loginToCurrentServer(acceptingInsecureTLS: true)
                },
                secondaryButton: .cancel()
            )
        }
    }

    private var deleteConfirmationMessage: String {
        String(
            format: String(localized: "server.delete.current.confirm.message.format"),
            locale: .current,
            store.selectedLoginProfile?.displayName ?? store.serverBaseURL
        )
    }
}

private struct ServerSwitcherSheet: View {
    @ObservedObject var store: SessionStore
    @Binding var isPresented: Bool

    @Environment(\.appTheme) private var theme

    var body: some View {
        NavigationStack {
            List(store.serverLoginSummaries) { summary in
                Button {
                    store.selectServerForLogin(profileID: summary.id)
                    isPresented = false
                    UIAccessibility.post(
                        notification: .announcement,
                        argument: String(
                            format: String(localized: "server.switch.selected.format"),
                            locale: .current,
                            summary.displayName
                        )
                    )
                } label: {
                    VStack(alignment: .leading, spacing: .spaceHalf) {
                        Text(summary.displayName)
                            .appTextStyle(.headline)
                            .foregroundStyle(theme.textPrimary)
                        Text(summary.accountOrAddress)
                            .appTextStyle(.caption)
                            .foregroundStyle(theme.textSecondary)
                            .lineLimit(2)
                    }
                    .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget, alignment: .leading)
                }
                .accessibilityHint(Text("server.switch.item.hint"))
            }
            .scrollContentBackground(.hidden)
            .background(theme.canvas)
            .navigationTitle("server.switch.sheet.title")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("common.done") { isPresented = false }
                }
            }
        }
        .presentationDetents([.medium, .large])
        .presentationDragIndicator(.visible)
    }
}
