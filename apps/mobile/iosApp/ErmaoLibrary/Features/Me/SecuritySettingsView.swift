import SwiftUI

struct SecuritySettingsView: View {
    private enum Tab: Hashable {
        case account
        case password
    }

    @ObservedObject var viewModel: SettingsViewModel

    @State private var tab: Tab = .account
    @State private var account: String
    @State private var accountCurrentPassword = ""
    @State private var currentPassword = ""
    @State private var newPassword = ""
    @State private var confirmation = ""

    init(viewModel: SettingsViewModel) {
        self.viewModel = viewModel
        _account = State(initialValue: viewModel.snapshot.account.account)
    }

    var body: some View {
        SettingsScreen("settings.security.title") {
            Section {
                SettingsTabPicker("settings.security.title", selection: $tab) {
                    Text("settings.security.account.tab").tag(Tab.account)
                    Text("settings.security.password.tab").tag(Tab.password)
                }
                .disabled(viewModel.isBusy)
                .listRowBackground(Color.clear)
            }

            switch tab {
            case .account:
                accountForm
            case .password:
                passwordForm
            }


        }
        .settingsAlert(viewModel: viewModel)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                SettingsToolbarAction(
                    currentSaveTitle,
                    working: currentSaveIsWorking,
                    disabled: currentSaveIsDisabled,
                    action: saveCurrentTab
                )
            }
        }
    }

    @ViewBuilder
    private var accountForm: some View {
        Section {
            SettingsTextInputRow("me.account") {
                TextField("me.account", text: $account)
                    .labelsHidden()
                    .textContentType(.username)
                    .keyboardType(.default)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .accessibilityHint(Text("settings.security.account.hint"))
            }
            SettingsTextInputRow("settings.security.currentPassword") {
                SecureField("settings.security.currentPassword", text: $accountCurrentPassword)
                    .labelsHidden()
                    .textContentType(.password)
                    .submitLabel(.done)
                    .onSubmit {
                        guard !accountSaveIsDisabled else { return }
                        saveAccount()
                    }
            }
        } header: {
            SettingsSectionHeader("settings.security.account.section")
        } footer: {
            VStack(alignment: .leading, spacing: .spaceHalf) {
                Text("settings.security.account.footer")
                if account != viewModel.snapshot.account.account && !account.isEmpty && !accountIsValid {
                    validationMessage("settings.security.account.invalid")
                }
                if accountCurrentPassword.count > SettingsInputValidation.maximumPasswordLength {
                    validationMessage("settings.security.currentPassword.maximum")
                }
            }
        }
    }

    @ViewBuilder
    private var passwordForm: some View {
        Section {
            SettingsTextInputRow("settings.security.currentPassword") {
                SecureField("settings.security.currentPassword", text: $currentPassword)
                    .labelsHidden()
                    .textContentType(.password)
            }
            SettingsTextInputRow("settings.security.newPassword") {
                SecureField("settings.security.newPassword", text: $newPassword)
                    .labelsHidden()
                    .textContentType(.newPassword)
            }
            SettingsTextInputRow("settings.security.confirmPassword") {
                SecureField("settings.security.confirmPassword", text: $confirmation)
                    .labelsHidden()
                    .textContentType(.newPassword)
                    .submitLabel(.done)
                    .onSubmit {
                        guard !passwordSaveIsDisabled else { return }
                        changePassword()
                    }
            }
        } header: {
            SettingsSectionHeader("settings.security.password.section")
        } footer: {
            VStack(alignment: .leading, spacing: .spaceHalf) {
                Text("settings.security.password.footer")
                if currentPassword.count > SettingsInputValidation.maximumPasswordLength {
                    validationMessage("settings.security.currentPassword.maximum")
                }
                if !newPassword.isEmpty && newPassword.count < SettingsInputValidation.minimumPasswordLength {
                    validationMessage("settings.security.newPassword.minimum")
                } else if newPassword.count > SettingsInputValidation.maximumPasswordLength {
                    validationMessage("settings.security.newPassword.maximum")
                }
                if !confirmation.isEmpty && newPassword != confirmation {
                    validationMessage("settings.security.password.mismatch")
                }
            }
        }
    }

    private var currentSaveTitle: LocalizedStringKey {
        switch tab {
        case .account:
            "settings.security.account.save"
        case .password:
            "settings.security.changePassword.action"
        }
    }

    private var currentSaveIsWorking: Bool {
        switch tab {
        case .account:
            viewModel.isWorking(.savingAccount)
        case .password:
            viewModel.isWorking(.changingPassword)
        }
    }

    private var currentSaveIsDisabled: Bool {
        if viewModel.isBusy { return true }
        return switch tab {
        case .account:
            accountSaveIsDisabled
        case .password:
            passwordSaveIsDisabled
        }
    }

    private var accountIsValid: Bool {
        SettingsInputValidation.isValidAccount(account)
    }

    private var accountSaveIsDisabled: Bool {
        let normalizedAccount = account.trimmingCharacters(in: .whitespacesAndNewlines)
        return !accountIsValid ||
            !SettingsInputValidation.isValidCurrentPassword(accountCurrentPassword) ||
            normalizedAccount == viewModel.snapshot.account.account
    }

    private var passwordSaveIsDisabled: Bool {
        !SettingsInputValidation.isValidCurrentPassword(currentPassword) ||
            !SettingsInputValidation.isValidNewPassword(newPassword) ||
            confirmation.isEmpty ||
            newPassword != confirmation
    }

    private func saveCurrentTab() {
        switch tab {
        case .account:
            saveAccount()
        case .password:
            changePassword()
        }
    }

    private func saveAccount() {
        Task {
            if await viewModel.saveAccount(account, currentPassword: accountCurrentPassword) {
                account = viewModel.snapshot.account.account
                accountCurrentPassword = ""
            }
        }
    }

    private func changePassword() {
        Task {
            if await viewModel.changePassword(
                currentPassword: currentPassword,
                newPassword: newPassword,
                confirmation: confirmation
            ) {
                currentPassword = ""
                newPassword = ""
                confirmation = ""
            }
        }
    }

    private func validationMessage(_ key: LocalizedStringKey) -> some View {
        Text(key)
            .foregroundStyle(.red)
    }
}
