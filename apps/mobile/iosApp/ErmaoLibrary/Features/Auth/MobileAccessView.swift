import SwiftUI
import UIKit

struct LoginShortcuts: View {
    let onScan: () -> Void
    @Environment(\.appTheme) private var theme

    var body: some View {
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
        .buttonStyle(.plain)
        .appTextStyle(.button)
        .foregroundStyle(theme.textPrimary)
    }
}

struct LoginProgress: View {
    let awaitingApproval: Bool
    let cancel: () -> Void

    var body: some View {
        VStack(spacing: .space3) {
            if awaitingApproval {
                ProgressView()
                Text("mobile_pair_wait")
                    .appTextStyle(.headline)
                    .accessibilityIdentifier("login-pair-wait")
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
                   store.mobile.notice == "FNOS_LOGIN_REQUIRED" {
                    Button("mobile_fnos_verify") { store.signInWithFnos(address) }
                }
                Button("mobile_alert_ok", role: .cancel) { store.dismissMobileNotice() }
            }
    }
}

func mobileMessage(_ notice: String?) -> LocalizedStringKey {
    switch notice {
    case "FNOS_LOGIN_REQUIRED": "mobile_fnos_renew"
    case "FNOS_BINDING_REQUIRED": "mobile_fnos_unbound"
    case "FNOS_ALREADY_BOUND": "mobile_fnos_conflict"
    case "FNOS_IDENTITY_REQUIRED", "FNOS_IDENTITY_UNAVAILABLE": "mobile_fnos_unavailable"
    case "FNOS_GATEWAY_NOT_FOUND", "FNOS_UPSTREAM_UNAVAILABLE", "FNOS_CONNECTION_FAILED": "mobile_fnos_missing"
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
    case "CONNECTION_FAILED": "mobile_connection_failed"
    case "UNSUPPORTED_PROTOCOL_VERSION", "UNSUPPORTED_READER_SCHEMA", "UNSUPPORTED_LIBRARY_SCHEMA": "mobile_version_error"
    case "CLIENT_UPDATE_REQUIRED": "mobile_client_update_required"
    case "FEATURE_UNAVAILABLE": "mobile_feature_unavailable"
    case "ACCESS_DENIED": "mobile_access_denied"
    case "RATE_LIMITED": "mobile_rate_limited"
    case "SESSION_CHECK_FAILED": "mobile_session_check_failed"
    case "STORAGE_FAILURE": "mobile_storage_failure"
    case "SERVER_ALREADY_SAVED": "mobile_server_already_saved"
    case "FNOS_INVALID_PROOF": "mobile_fnos_invalid_proof"
    case "TLS_FAILURE": "mobile_tls_failure"
    case "LOGIN_FAILED": "mobile_login_failed"
    case "FNOS_LOGIN_FAILED": "mobile_fnos_login_failed"
    case "LOGIN_SERVER_CHANGED": "mobile_login_server_changed"
    case "PAIR_FAILED": "mobile_pair_failed"
    case "PAIR_SESSION_FAILED": "mobile_pair_session_failed"
    default: "mobile_try_again"
    }
}
