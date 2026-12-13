import SwiftUI
import UIKit

struct SetupRequiredView: View {
    @ObservedObject var store: SessionStore
    @Environment(\.appTheme) private var theme

    @State private var name = ""
    @State private var account = ""
    @State private var password = ""
    @State private var confirmPassword = ""
    @FocusState private var focusedField: Field?

    private enum Field {
        case name
        case account
        case password
        case confirmation
    }

    var body: some View {
        NavigationStack {
            Form {
                if let profile = store.snapshot.profile {
                    Section {
                        ServerIdentityView(profile: profile)
                    }
                }

                Section("setup.account.section") {
                    TextField("setup.name.placeholder", text: $name)
                        .textContentType(.name)
                        .focused($focusedField, equals: .name)
                        .submitLabel(.next)
                        .onSubmit { focusedField = .account }
                    fieldError("name")

                    TextField("settings.security.account.hint", text: $account)
                        .textContentType(.username)
                        .keyboardType(.default)
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .focused($focusedField, equals: .account)
                        .submitLabel(.next)
                        .onSubmit { focusedField = .password }
                    if !account.isEmpty && !SettingsInputValidation.isValidAccount(account) {
                        validationLabel("settings.security.account.invalid")
                    } else {
                        fieldError("account")
                    }

                    SecureField("setup.password.placeholder", text: $password)
                        .textContentType(.newPassword)
                        .focused($focusedField, equals: .password)
                        .submitLabel(.next)
                        .onSubmit { focusedField = .confirmation }
                    if !password.isEmpty && password.unicodeScalars.count < SettingsInputValidation.minimumPasswordLength {
                        validationLabel("setup.password.minimum")
                    } else {
                        fieldError("password")
                    }

                    SecureField("setup.confirmPassword.placeholder", text: $confirmPassword)
                        .textContentType(.newPassword)
                        .focused($focusedField, equals: .confirmation)
                        .submitLabel(.go)
                        .onSubmit(submitIfValid)
                    if !confirmPassword.isEmpty && password != confirmPassword {
                        validationLabel("setup.confirmPassword.mismatch")
                    }
                }

                Section {
                    PrimaryActionButton(
                        "setup.submit.action",
                        isWorking: store.snapshot.phase == .settingUp,
                        isDisabled: !isFormValid,
                        action: submitIfValid
                    )
                    .listRowInsets(EdgeInsets())
                    .listRowBackground(Color.clear)

                    Button("server.switch.action") {
                        clearPasswords()
                        store.chooseAnotherServer()
                    }
                    .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                } footer: {
                    Text("setup.scope.footer")
                }
            }
            .scrollContentBackground(.hidden)
            .background(theme.canvas)
            .navigationTitle("setup.required.navigationTitle")
            .navigationBarTitleDisplayMode(.inline)
            .disabled(store.snapshot.phase == .settingUp)
        }
    }

    @ViewBuilder
    private func fieldError(_ field: String) -> some View {
        if store.fieldViolation(for: field) != nil {
            validationLabel("setup.field.invalid")
        }
    }

    private func validationLabel(_ key: String) -> some View {
        Label(LocalizedStringKey(key), systemImage: "exclamationmark.circle.fill")
            .font(.caption)
            .foregroundStyle(.red)
            .onAppear {
                UIAccessibility.post(
                    notification: .announcement,
                    argument: NSLocalizedString(key, comment: "")
                )
            }
    }

    private var isFormValid: Bool {
        !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty &&
            SettingsInputValidation.isValidAccount(account) &&
            password.unicodeScalars.count >= SettingsInputValidation.minimumPasswordLength &&
            password == confirmPassword &&
            store.snapshot.phase != .settingUp
    }

    private func submitIfValid() {
        guard isFormValid else { return }
        focusedField = nil
        store.setup(
            name: name,
            account: account,
            password: password,
            locale: Locale.preferredLanguages.first?.hasPrefix("zh") == true ? "zh-CN" : "en-US"
        )
    }

    private func clearPasswords() {
        password = ""
        confirmPassword = ""
    }
}
