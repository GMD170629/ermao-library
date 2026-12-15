import SwiftUI
import UIKit

struct LoginView: View {
    @ObservedObject var store: SessionStore
    var canCancel = false

    @Environment(\.appTheme) private var theme
    @Environment(\.openURL) private var openURL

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

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(spacing: .space3) {
                    AppBrandMark(size: 88)
                    VStack(spacing: .space1) {
                        Text("auth.login.welcome")
                            .appTextStyle(.display)
                            .multilineTextAlignment(.center)
                        Text("auth.login.entry.subtitle")
                            .appTextStyle(.body)
                            .foregroundStyle(theme.textSecondary)
                            .multilineTextAlignment(.center)
                    }

                    VStack(alignment: .leading, spacing: .space3) {
                        VStack(alignment: .leading, spacing: .space1) {
                            Text("server.url.label")
                                .appTextStyle(.label)
                                .foregroundStyle(theme.textSecondary)
                            TextField("server.url.placeholder", text: $store.serverBaseURL)
                                .textContentType(.URL)
                                .keyboardType(.URL)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .focused($focusedField, equals: .server)
                                .submitLabel(.next)
                                .onSubmit { focusedField = .account }
                                .padding(.vertical, .space1)
                                .accessibilityHint(Text("auth.server.hint"))
                                .onChange(of: store.serverBaseURL) { _ in
                                    store.reconcileSelectedLoginProfileWithAddress()
                                }
                            Divider()
                            if (!store.serverBaseURL.isEmpty && !isServerAddressValid) || hasInvalidServerAddress {
                                fieldError("server.url.invalid")
                            }
                        }
                        VStack(alignment: .leading, spacing: .space1) {
                            Text("auth.account.label")
                                .appTextStyle(.label)
                                .foregroundStyle(theme.textSecondary)
                            TextField("auth.account.placeholder", text: $store.account)
                                .textContentType(.username)
                                .keyboardType(.default)
                                .textInputAutocapitalization(.never)
                                .autocorrectionDisabled()
                                .focused($focusedField, equals: .account)
                                .submitLabel(.next)
                                .onSubmit { focusedField = .password }
                                .padding(.vertical, .space1)
                            Divider()
                        }
                        VStack(alignment: .leading, spacing: .space1) {
                            Text("auth.password.label")
                                .appTextStyle(.label)
                                .foregroundStyle(theme.textSecondary)
                            SecureField("auth.password.placeholder", text: $store.password)
                                .textContentType(.password)
                                .focused($focusedField, equals: .password)
                                .submitLabel(.go)
                                .onSubmit(loginIfValid)
                                .padding(.vertical, .space1)
                            Divider()
                            if hasInvalidCredentials {
                                fieldError("auth.invalidCredentials")
                            } else if store.snapshot.phase == .accountDisabled {
                                fieldError("auth.accountDisabled.message")
                            } else if store.snapshot.phase == .loginFailed {
                                fieldError("common.requestFailed")
                            }
                        }
                    }
                    .padding(.space3)
                    .background(
                        theme.surfaceRaised,
                        in: RoundedRectangle(
                            cornerRadius: CGFloat(GeneratedDesignTokens.Radii.task),
                            style: .continuous
                        )
                    )

                    PrimaryActionButton(
                        "auth.login.action",
                        isWorking: isAuthenticating,
                        isDisabled: !isFormValid,
                        action: loginIfValid
                    )

                    if store.snapshot.phase == .serverConnectionFailed, !hasInvalidServerAddress,
                       let url = URL(string: UIApplication.openSettingsURLString) {
                        VStack(spacing: .spaceHalf) {
                            Text("auth.network.hint")
                                .appTextStyle(.label)
                                .foregroundStyle(theme.textSecondary)
                                .multilineTextAlignment(.center)
                            Button { openURL(url) } label: {
                                Label("auth.network.settings", systemImage: "gearshape")
                                    .frame(minHeight: .iosMinimumTouchTarget)
                            }
                            .foregroundStyle(theme.actionAccent)
                            .accessibilityIdentifier("auth.network.settings")
                        }
                    }

                    if !store.otherServerLoginSummaries.isEmpty || store.selectedLoginProfile != nil {
                        HStack(spacing: .space1) {
                            if !store.otherServerLoginSummaries.isEmpty {
                                Button {
                                    isShowingServerSwitcher = true
                                } label: {
                                    Label("server.switch.action", systemImage: "arrow.triangle.2.circlepath")
                                        .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                                        .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .foregroundStyle(theme.actionAccent)
                                .accessibilityHint(Text("server.switch.hint"))
                            }

                            if store.selectedLoginProfile != nil {
                                Button(role: .destructive) {
                                    presentedAlert = .deleteServer
                                } label: {
                                    Label("server.delete.current.action", systemImage: "trash")
                                        .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                                        .contentShape(Rectangle())
                                }
                                .buttonStyle(.plain)
                                .foregroundStyle(theme.danger)
                                .accessibilityHint(Text("server.delete.current.hint"))
                            }
                        }
                        .appTextStyle(.label)
                    }

                    Spacer(minLength: .space3)
                    Label("auth.privateDeployment", systemImage: "lock")
                        .appTextStyle(.caption)
                        .foregroundStyle(theme.textTertiary)
                        .multilineTextAlignment(.center)
                }
                .frame(maxWidth: 520)
                .padding(.horizontal, .space3)
                .padding(.vertical, .space3)
                .frame(maxWidth: .infinity)
            }
            .navigationTitle("auth.login.navigationTitle")
            .navigationBarTitleDisplayMode(.inline)
            .disabled(isAuthenticating)
            .toolbar {
                if canCancel {
                    ToolbarItem(placement: .cancellationAction) {
                        Button("common.cancel") { store.cancelServerSelection() }
                    }
                }
            }
            .appCanvas()
        }
        .sheet(isPresented: $isShowingServerSwitcher) {
            ServerSwitcherSheet(store: store, isPresented: $isShowingServerSwitcher)
        }
        .alert(item: $presentedAlert, content: makeAlert)
        .onAppear { presentAlert(for: store.snapshot.phase) }
        .onChange(of: store.snapshot.phase) { presentAlert(for: $0) }
    }

    private var isFormValid: Bool {
        isServerAddressValid &&
            !store.account.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            !store.password.isEmpty
    }

    private var isServerAddressValid: Bool {
        guard
            let components = URLComponents(
                string: store.serverBaseURL.trimmingCharacters(in: .whitespacesAndNewlines)
            ),
            let scheme = components.scheme?.lowercased(),
            scheme == "https" || scheme == "http",
            components.host?.isEmpty == false
        else { return false }
        return true
    }

    private var hasInvalidServerAddress: Bool {
        store.snapshot.reasonCode == "INVALID_ADDRESS" ||
            store.operationErrorCode == "INVALID_SERVER_ADDRESS"
    }

    private func loginIfValid() {
        guard isFormValid, !isAuthenticating else { return }
        focusedField = nil
        store.loginToCurrentServer()
    }

    private func fieldError(_ key: LocalizedStringKey) -> some View {
        Label(key, systemImage: "exclamationmark.circle.fill")
            .appTextStyle(.caption)
            .foregroundStyle(.red)
            .accessibilityElement(children: .combine)
    }

    private func presentAlert(for phase: SessionPhase) {
        switch phase {
        case .serverConnectionFailed:
            presentedAlert = hasInvalidServerAddress ? nil : .unavailable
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
            List(store.otherServerLoginSummaries) { summary in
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
