import Photos
import SwiftUI
import UIKit
import UniformTypeIdentifiers

/// The rendered card or the original image, captured when the reader taps an action.
struct IosReaderImageExport: Identifiable, Sendable {
    let id = UUID()
    let data: Data
    let type: UTType
    private var filename: String { "Ermao." + (type.preferredFilenameExtension ?? "image") }

    init(_ data: Data, type: UTType = .png) {
        self.data = data
        self.type = type
    }

    func saveToPhotos() async -> String? {
        guard !Task.isCancelled else { return nil }
        var status = PHPhotoLibrary.authorizationStatus(for: .addOnly)
        if status == .notDetermined {
            status = await PHPhotoLibrary.requestAuthorization(for: .addOnly)
        }
        guard !Task.isCancelled else { return nil }
        guard status == .authorized || status == .limited else {
            return String(localized: "reader.photos.denied")
        }
        do {
            try await PHPhotoLibrary.shared().performChanges {
                let options = PHAssetResourceCreationOptions()
                options.originalFilename = filename
                PHAssetCreationRequest.forAsset().addResource(with: .photo, data: data, options: options)
            }
            return Task.isCancelled ? nil : String(localized: "reader.photos.saved")
        } catch {
            return Task.isCancelled ? nil : String(localized: "reader.photos.failed")
        }
    }

    func itemProvider() -> NSItemProvider {
        let provider = NSItemProvider()
        provider.suggestedName = filename
        provider.registerDataRepresentation(forTypeIdentifier: type.identifier, visibility: .all) { [data] complete in
            complete(data, nil)
            return nil
        }
        return provider
    }
}

struct ReaderActivityShare: UIViewControllerRepresentable {
    let image: IosReaderImageExport

    func makeUIViewController(context: Context) -> UIActivityViewController {
        let configuration = UIActivityItemsConfiguration(itemProviders: [image.itemProvider()])
        if let url = URL(string: "weixin://"), UIApplication.shared.canOpenURL(url) {
            let activity = ReaderWeChatActivity(image: image, url: url)
            configuration.applicationActivitiesProvider = { [activity] in [activity] }
        }
        return UIActivityViewController(activityItemsConfiguration: configuration)
    }

    func updateUIViewController(_ controller: UIActivityViewController, context: Context) {}
}

/// iOS owns the list of enabled share extensions. Offer an explicit paste action
/// even if the user has hidden the WeChat extension. Opening the sheet copies nothing.
private final class ReaderWeChatActivity: UIActivity {
    private let image: IosReaderImageExport
    private let url: URL

    init(image: IosReaderImageExport, url: URL) {
        self.image = image
        self.url = url
        super.init()
    }

    override var activityType: UIActivity.ActivityType? { .init("com.ermao.library.copyImageToWeChat") }
    override var activityTitle: String? { String(localized: "reader.photos.wechat") }
    override var activityImage: UIImage? { UIImage(systemName: "message") }
    override func canPerform(withActivityItems activityItems: [Any]) -> Bool {
        // Only registered when the image is ready and WeChat is available.
        true
    }

    override func perform() {
        performSelector(onMainThread: #selector(openWeChat), with: nil, waitUntilDone: false)
    }

    @MainActor @objc private func openWeChat() {
        UIPasteboard.general.setItems([[image.type.identifier: image.data]], options: [
            .localOnly: true, .expirationDate: Date().addingTimeInterval(300)
        ])
        UIApplication.shared.open(url, options: [:]) { opened in
            self.activityDidFinish(opened)
        }
    }
}
