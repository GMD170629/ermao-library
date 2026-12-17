import Combine
@preconcurrency import ErmaoShared
import SwiftUI
import WebKit

struct FnosWebLogin: View {
    let address: String
    let complete: (GatewayWebSession) -> Void
    let cancel: () -> Void
    @Environment(\.appTheme) private var theme
    @Environment(\.scenePhase) private var scenePhase
    @State private var progress = 0.0
    @StateObject private var browser = FnosBrowser()

    var body: some View {
        NavigationStack {
            VStack(spacing: .space1) {
                if let message = browser.message {
                    Text(message)
                        .appTextStyle(.caption)
                        .multilineTextAlignment(.center)
                }
                BrowserView(web: browser.web)
                    .onReceive(browser.web.publisher(for: \.estimatedProgress)) { progress = $0 }
                    .overlay(alignment: .top) {
                        if progress < 1 && browser.message == nil {
                            ProgressView(value: progress).tint(theme.actionAccent)
                        }
                    }
            }
            .background(theme.canvas)
            .toolbarBackground(theme.canvas, for: .navigationBar)
            .toolbarBackground(.visible, for: .navigationBar)
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .principal) {
                    HStack(spacing: .space1) {
                        AppBrandMark(size: .space4)
                        VStack(alignment: .leading, spacing: 0) {
                            Text("mobile_fnos_title").appTextStyle(.label)
                            Text(verbatim: browser.origin)
                                .appTextStyle(.caption)
                                .foregroundStyle(theme.textSecondary)
                                .lineLimit(1)
                                .truncationMode(.middle)
                        }
                    }
                }
                ToolbarItem(placement: .cancellationAction) {
                    Button(action: cancel) { Image(systemName: "xmark") }
                        .accessibilityLabel(Text("common.cancel"))
                }
                ToolbarItemGroup(placement: .confirmationAction) {
                    Menu {
                        Button("mobile_fnos_done") { browser.finish(address, complete: complete) }
                            .disabled(browser.completing)
                        Button("mobile_fnos_reload") { browser.open(address) }
                        Button(LocalizedStringKey(browser.desktop ? "mobile_fnos_phone" : "mobile_fnos_desktop")) {
                            browser.desktop.toggle()
                            browser.open(address)
                        }
                    } label: {
                        Image(systemName: "ellipsis.circle")
                    }
                    .accessibilityLabel(Text("mobile_fnos_browser"))
                }
            }
            .onAppear { browser.open(address) }
            .task(id: scenePhase) {
                if scenePhase == .active { await browser.waitForLogin(address, complete: complete) }
            }
            .onDisappear { browser.close() }
        }
    }
}

private struct BrowserView: UIViewRepresentable {
    let web: WKWebView

    func makeUIView(context: Context) -> WKWebView { web }
    func updateUIView(_ uiView: WKWebView, context: Context) {}
}

@MainActor
private final class FnosBrowser: NSObject, ObservableObject, WKNavigationDelegate {
    @Published var origin = ""
    @Published var desktop = false
    @Published var message: LocalizedStringKey?
    @Published var completing = false
    let web: WKWebView
    private var closed = false

    override init() {
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = .nonPersistent()
        web = WKWebView(frame: .zero, configuration: configuration)
        super.init()
        web.navigationDelegate = self
    }

    func open(_ address: String) {
        guard var parts = URLComponents(string: address), parts.scheme == "https", parts.host != nil else {
            message = "mobile_fnos_https"
            return
        }
        closed = false
        parts.path = ""
        guard let root = parts.url else { return }
        origin = root.absoluteString
        web.navigationDelegate = self
        message = nil
        web.load(URLRequest(url: root.appendingPathComponent("login")))
    }

    func webView(
        _ webView: WKWebView,
        decidePolicyFor navigationAction: WKNavigationAction,
        preferences: WKWebpagePreferences,
        decisionHandler: @escaping @MainActor (WKNavigationActionPolicy, WKWebpagePreferences) -> Void
    ) {
        let secure = navigationAction.request.url?.scheme == "https"
        if navigationAction.targetFrame?.isMainFrame == true {
            preferences.preferredContentMode = desktop ? .desktop : .mobile
            if !secure { message = "mobile_fnos_https" }
        }
        decisionHandler(secure ? .allow : .cancel, preferences)
    }

    func webView(_ webView: WKWebView, didCommit navigation: WKNavigation!) {
        guard let url = webView.url, var parts = URLComponents(url: url, resolvingAgainstBaseURL: false) else { return }
        parts.path = ""
        parts.query = nil
        parts.fragment = nil
        parts.user = nil
        parts.password = nil
        origin = parts.string ?? ""
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        if (error as NSError).code != NSURLErrorCancelled { message = "mobile_fnos_load_failed" }
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        if (error as NSError).code != NSURLErrorCancelled { message = "mobile_fnos_load_failed" }
    }

    func waitForLogin(_ address: String, complete: (GatewayWebSession) -> Void) async {
        let check = FnosWebLoginCheck(address: address)
        do {
            while !closed && !completing && !Task.isCancelled {
                try await Task.sleep(for: .milliseconds(750))
                guard let header = await selectedCookies(address), !Task.isCancelled, !closed else { continue }
                let verified = try await check.verify(header: header)
                guard verified.boolValue, await selectedCookies(address) == header,
                      !Task.isCancelled, !closed, !completing else { continue }
                completing = true
                complete(GatewayWebSession(address: address, header: header))
            }
        } catch {
            if !Task.isCancelled && !closed { message = "mobile_fnos_load_failed" }
        }
    }

    private func selectedCookies(_ address: String) async -> String? {
        guard let url = URL(string: address + "/api/health"),
              let host = url.host?.lowercased(), url.scheme == "https" else { return nil }
        let cookies: [HTTPCookie] = await withCheckedContinuation { continuation in
            web.configuration.websiteDataStore.httpCookieStore.getAllCookies { cookies in
                continuation.resume(returning: cookies)
            }
        }
        let matching = cookies.filter { cookie in
            let domain = cookie.domain.lowercased()
            let onSite = domain == host || (domain.hasPrefix(".") &&
                (host == String(domain.dropFirst()) || host.hasSuffix(domain)))
            let prefix = cookie.path.hasSuffix("/") ? cookie.path : cookie.path + "/"
            return onSite && (url.path == cookie.path || url.path.hasPrefix(prefix))
                && (cookie.expiresDate ?? .distantFuture) > Date() && !cookie.name.hasPrefix("shuku_")
        }
        guard !matching.isEmpty else { return nil }
        return HTTPCookie.requestHeaderFields(with: matching)["Cookie"]
    }

    func finish(_ address: String, complete: @escaping (GatewayWebSession) -> Void) {
        guard !completing else { return }
        Task { @MainActor in
            let header = await selectedCookies(address)
            guard !closed, !completing else { return }
            guard let header else {
                message = "mobile_fnos_sign_in"
                return
            }
            completing = true
            complete(GatewayWebSession(address: address, header: header))
        }
    }

    func close() {
        closed = true
        web.navigationDelegate = nil
        web.stopLoading()
    }
}
