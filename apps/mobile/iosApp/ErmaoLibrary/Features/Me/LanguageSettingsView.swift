import SwiftUI

struct LanguageSettingsView: View {
    @ObservedObject var viewModel: SettingsViewModel

    @Environment(\.appTheme) private var theme
    @Environment(\.dismiss) private var dismiss
    @State private var pendingLocale: SettingsLocale?

    var body: some View {
        CompactActionSheet(title: Text("settings.language.title"), parent: Text("tab.me")) {
            PanelGroup {
                ForEach(SettingsLocale.allCases) { locale in
                    if locale != SettingsLocale.allCases.first { Divider() }
                    HStack {
                        AppSelectionRow(Text(LocalizedStringKey(locale.titleKey)), systemImage: "globe",
                                        selected: viewModel.snapshot.locale == locale) {
                            guard locale != viewModel.snapshot.locale else { dismiss(); return }
                            pendingLocale = locale
                            Task {
                                let updated = await viewModel.updateLocale(locale)
                                pendingLocale = nil
                                if updated { dismiss() }
                            }
                        }
                        if pendingLocale == locale && viewModel.isWorking(.updatingLocale) {
                            ProgressView().accessibilityLabel(Text("common.loading"))
                        }
                    }
                    .padding(.vertical, .spaceHalf)
                    .disabled(viewModel.isBusy)
                }
            }
            Text("settings.language.footer").appTextStyle(.label).foregroundStyle(theme.textSecondary)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .settingsAlert(viewModel: viewModel)
    }
}
