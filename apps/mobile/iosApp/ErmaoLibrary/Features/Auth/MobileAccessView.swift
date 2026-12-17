import SwiftUI
import UIKit

struct LoginShortcuts: View {
    let isFnosEntry: Bool
    let onScan: () -> Void
    let onAlternate: () -> Void
    @Environment(\.appTheme) private var theme

    var body: some View {
        HStack(spacing: 0) {
            Button(action: onScan) {
                Label {
                    Text("mobile_scan")
                } icon: {
                    Image(systemName: "qrcode.viewfinder").foregroundStyle(theme.actionAccent)
                }
                .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                .contentShape(Rectangle())
            }
            .accessibilityIdentifier("login-scan")
            Divider().frame(height: .space3)
            Button(action: onAlternate) {
                Label {
                    Text(LocalizedStringKey(isFnosEntry ? "mobile_account" : "mobile_fnos"))
                } icon: {
                    Image(systemName: isFnosEntry ? "person" : "cloud").foregroundStyle(theme.actionAccent)
                }
                .frame(maxWidth: .infinity, minHeight: .iosMinimumTouchTarget)
                .contentShape(Rectangle())
            }
            .accessibilityIdentifier(isFnosEntry ? "login-account" : "login-fnos")
        }
        .buttonStyle(.plain)
        .appTextStyle(.button)
        .foregroundStyle(theme.textPrimary)
    }
}

struct LoginProgress: View {
    let code: String?
    let cancel: () -> Void

    var body: some View {
        VStack(spacing: .space3) {
            if let code {
                Text("mobile_pair_wait").appTextStyle(.headline)
                Text(verbatim: code)
                    .appTextStyle(.display)
                    .monospacedDigit()
                    .accessibilityIdentifier("login-pair-code")
                    .accessibilityLabel(Text(verbatim: code.map(String.init).joined(separator: " ")))
            } else {
                ProgressView().accessibilityLabel(Text("mobile_pair_device"))
            }
            Button("common.cancel", role: .cancel, action: cancel)
                .frame(minHeight: .iosMinimumTouchTarget)
        }
        .padding(.vertical, .space3)
    }
}

struct MobileAccessPresenter: ViewModifier {
    @ObservedObject var store: SessionStore

    func body(content: Content) -> some View {
        content
            .fullScreenCover(isPresented: Binding(
                get: { store.mobile.webAddress != nil },
                set: { if !$0 && store.mobile.webAddress != nil { store.cancelMobileLogin() } }
            )) {
                if let address = store.mobile.webAddress {
                    FnosWebLogin(address: address, complete: store.finishFnosWebLogin, cancel: store.cancelMobileLogin)
                        .interactiveDismissDisabled()
                }
            }
            .alert("mobile_fnos_bind", isPresented: Binding(
                get: { store.mobile.offer != nil }, set: { _ in }
            ), presenting: store.mobile.offer) { offer in
                Button("mobile_fnos_bind") { store.answerBinding(offer, confirm: true) }
                Button("common.cancel", role: .cancel) { store.answerBinding(offer, confirm: false) }
            } message: { offer in
                Text(verbatim: String.localizedStringWithFormat(
                    String(localized: "mobile_fnos_confirm"), offer.username, offer.account
                ))
            }
            .alert(mobileMessage(store.mobile.notice), isPresented: Binding(
                get: { store.mobile.notice != nil && store.snapshot.phase == .authenticated && !store.isSelectingServer },
                set: { _ in }
            )) {
                if let address = store.mobile.gateway,
                   ["FNOS_WEB_LOGIN", "FNOS_LOGIN_REQUIRED"].contains(store.mobile.notice ?? "") {
                    Button("mobile_fnos_verify") { store.signInWithFnos(address) }
                }
                Button("mobile_alert_ok", role: .cancel) { store.dismissMobileNotice() }
            }
    }
}

func mobileMessage(_ notice: String?) -> LocalizedStringKey {
    switch notice {
    case "FNOS_LOGIN_REQUIRED", "FNOS_WEB_LOGIN": "mobile_fnos_renew"
    case "FNOS_BINDING_REQUIRED": "mobile_fnos_unbound"
    case "FNOS_ALREADY_BOUND": "mobile_fnos_conflict"
    case "FNOS_IDENTITY_REQUIRED", "FNOS_INVALID_PROOF", "FNOS_IDENTITY_UNAVAILABLE": "mobile_fnos_unavailable"
    case "FNOS_GATEWAY_NOT_FOUND": "mobile_fnos_missing"
    case "FNOS_UPSTREAM_UNAVAILABLE": "mobile_fnos_offline"
    case "FNOS_NETWORK_UNAVAILABLE": "mobile_fnos_network"
    case "FNOS_TLS_FAILURE": "mobile_fnos_tls"
    case "FNOS_HTTPS": "mobile_fnos_https"
    case "FNOS_USER_CHANGED", "LOGIN_USER_CHANGED": "mobile_identity_changed"
    case "PAIR_EXPIRED", "PAIR_CLOSED": "mobile_pair_expired"
    case "PAIR_CANCELLED": "mobile_pair_cancelled"
    case "PAIR_INVALID": "mobile_pair_invalid"
    case "PAIR_REJECTED": "mobile_pair_rejected"
    case "PAIR_WRONG_SERVER": "mobile_pair_wrong_server"
    case "INVALID_SERVER_ADDRESS": "mobile_invalid_address"
    case "ACCOUNT_DISABLED": "auth.accountDisabled.message"
    case "SERVER_NOT_INITIALIZED": "mobile_uninitialized"
    default:
        if notice?.contains("PROTOCOL") == true || notice?.contains("SCHEMA") == true {
            "mobile_version_error"
        } else {
            "mobile_try_again"
        }
    }
}
