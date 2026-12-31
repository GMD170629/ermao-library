import Foundation
import UIKit
import UserNotifications

/// A single deployment-scoped task can survive suspension and system relaunch.
final class UpdateSession: NSObject, URLSessionDownloadDelegate {
    static let identifier = "com.ermao.library.application-update"
    static let notification = "application-update-ready"
    private static let jobKey = "update.backgroundJob"

    static var job: IpaJob? {
        get {
            guard let data = UserDefaults.standard.data(forKey: jobKey) else { return nil }
            return try? JSONDecoder().decode(IpaJob.self, from: data)
        }
        set {
            UserDefaults.standard.set(newValue.flatMap { try? JSONEncoder().encode($0) }, forKey: jobKey)
        }
    }

    static func origin(host: String, port: Int) -> String {
        UpdateArchives.digest("\(host.lowercased()):\(port)")
    }

    static func create() -> URLSession {
        let config = URLSessionConfiguration.background(withIdentifier: identifier)
        config.sessionSendsLaunchEvents = true
        config.isDiscretionary = false
        config.httpShouldSetCookies = false
        config.httpCookieStorage = nil
        config.urlCache = nil
        return URLSession(configuration: config, delegate: UpdateSession(), delegateQueue: .main)
    }

    func urlSession(
        _ session: URLSession, didReceive challenge: URLAuthenticationChallenge
    ) async -> (URLSession.AuthChallengeDisposition, URLCredential?) {
        let space = challenge.protectionSpace
        if space.authenticationMethod == NSURLAuthenticationMethodServerTrust,
           let trust = space.serverTrust,
           Self.job?.insecureOrigin == Self.origin(host: space.host, port: space.port) {
            return (.useCredential, URLCredential(trust: trust))
        }
        return (.performDefaultHandling, nil)
    }

    func urlSession(
        _ session: URLSession, downloadTask: URLSessionDownloadTask,
        didWriteData bytesWritten: Int64, totalBytesWritten: Int64, totalBytesExpectedToWrite: Int64
    ) {
        guard let id = downloadTask.taskDescription else { return }
        MainActor.assumeIsolated {
            AppUpdateStore.shared.progress(id: id, received: totalBytesWritten)
        }
    }

    func urlSession(
        _ session: URLSession, downloadTask: URLSessionDownloadTask, didFinishDownloadingTo location: URL
    ) {
        guard let id = downloadTask.taskDescription, let uuid = UUID(uuidString: id) else { return }
        let response = downloadTask.response as? HTTPURLResponse
        let payload: URL?
        if response?.statusCode == 200 || response?.statusCode == 206 {
            payload = try? UpdateArchives.takeDownload(location, id: uuid)
        } else {
            payload = nil
        }
        MainActor.assumeIsolated {
            AppUpdateStore.shared.delivered(id: id, payload: payload)
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        guard let error = error as NSError?, let id = task.taskDescription else { return }
        let resume = error.userInfo[NSURLSessionDownloadTaskResumeData] as? Data
        let interrupted = error.domain == NSURLErrorDomain && [
            NSURLErrorTimedOut, NSURLErrorNetworkConnectionLost, NSURLErrorCannotConnectToHost,
            NSURLErrorCannotFindHost, NSURLErrorNotConnectedToInternet,
        ].contains(error.code)
        MainActor.assumeIsolated {
            AppUpdateStore.shared.interrupted(id: id, resume: resume, retry: interrupted)
        }
    }

    func urlSessionDidFinishEvents(forBackgroundURLSession session: URLSession) {
        MainActor.assumeIsolated { AppUpdateStore.shared.finishBackgroundEvents() }
    }
}

@MainActor
final class UpdateAppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    func application(
        _ application: UIApplication, didFinishLaunchingWithOptions options: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        return true
    }

    func application(
        _ application: UIApplication, handleEventsForBackgroundURLSession identifier: String,
        completionHandler: @escaping () -> Void
    ) {
        guard identifier == UpdateSession.identifier else { completionHandler(); return }
        AppUpdateStore.shared.reconnect(completion: completionHandler)
    }

    nonisolated func userNotificationCenter(
        _ center: UNUserNotificationCenter, didReceive response: UNNotificationResponse
    ) async {
        guard response.notification.request.identifier == UpdateSession.notification else { return }
        await MainActor.run { AppUpdateStore.shared.openFromNotification = true }
    }
}
