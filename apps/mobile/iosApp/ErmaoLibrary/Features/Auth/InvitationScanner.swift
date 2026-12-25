@preconcurrency import ErmaoShared
import SwiftUI
import AVFoundation
import PhotosUI
import Vision
import VisionKit

struct InvitationScanner: View {
    let scanned: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    @State private var cameraReady = false
    @State private var cameraRequested = false
    @State private var photo: PhotosPickerItem?
    @State private var showPhotos = false
    @State private var notice: LocalizedStringKey?
    @State private var completed = false

    var body: some View {
        ZStack {
            Color.black.ignoresSafeArea()
            if cameraReady && !completed && !showPhotos && photo == nil {
                QRScanner { value in
                    guard let value else {
                        notice = "mobile_camera_unavailable"
                        cameraReady = false
                        return true
                    }
                    return accept(value)
                }
                .ignoresSafeArea()
                .accessibilityIdentifier("login-camera")
            } else if notice == nil {
                ProgressView().tint(.white)
            }

            VStack(spacing: .space2) {
                Button { dismiss() } label: {
                    Image(systemName: "chevron.backward")
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                        .background(.black.opacity(0.45), in: Circle())
                }
                .accessibilityLabel(Text("common.back"))
                .accessibilityIdentifier("login-camera-back")
                .frame(maxWidth: .infinity, alignment: .leading)
                Spacer()
                if let notice {
                    Text(notice)
                        .appTextStyle(.callout)
                        .multilineTextAlignment(.center)
                        .padding(.space1)
                        .background(.black.opacity(0.65), in: Capsule())
                }
                Button {
                    if cameraReady { notice = nil }
                    showPhotos = true
                } label: {
                    Image(systemName: "photo")
                        .frame(width: .iosMinimumTouchTarget, height: .iosMinimumTouchTarget)
                        .background(.black.opacity(0.45), in: Circle())
                }
                .accessibilityLabel(Text("mobile_pair_photos"))
                .accessibilityIdentifier("login-photo")
                .disabled(showPhotos || photo != nil || completed)
                .frame(maxWidth: .infinity, alignment: .trailing)
            }
            .buttonStyle(.plain)
            .foregroundStyle(.white)
            .padding(.space2)
        }
        .task {
            guard !cameraRequested else { return }
            cameraRequested = true
            guard DataScannerViewController.isSupported else {
                notice = "mobile_camera_unavailable"
                return
            }
            let granted = await AVCaptureDevice.requestAccess(for: .video)
            guard !Task.isCancelled else { return }
            if granted && DataScannerViewController.isAvailable {
                cameraReady = true
            } else {
                notice = granted ? "mobile_camera_unavailable" : "mobile_camera_denied"
            }
        }
        .photosPicker(isPresented: $showPhotos, selection: $photo, matching: .images)
        .task(id: photo) {
            guard let item = photo else { return }
            do {
                guard let data = try await item.loadTransferable(type: Data.self) else {
                    guard !Task.isCancelled else { return }
                    notice = "mobile_pair_photo_unavailable"
                    photo = nil
                    return
                }
                guard let decoded = try await Self.readQR(data) else {
                    guard !Task.isCancelled else { return }
                    notice = "mobile_pair_no_code"
                    photo = nil
                    return
                }
                guard !Task.isCancelled else { return }
                if !accept(decoded) { photo = nil }
            } catch {
                guard !Task.isCancelled else { return }
                notice = "mobile_pair_photo_unavailable"
                photo = nil
            }
        }
    }

    @discardableResult
    private func accept(_ value: String) -> Bool {
        guard !completed else { return true }
        guard ErmaoShared.MobileSignInKt.isMobileInvitation(text: value) else {
            notice = "mobile_pair_invalid"
            return false
        }
        completed = true
        scanned(value)
        return true
    }

    nonisolated private static func readQR(_ data: Data) async throws -> String? {
        try Task.checkCancellation()
        let request = VNDetectBarcodesRequest()
        request.symbologies = [.qr]
        try VNImageRequestHandler(data: data).perform([request])
        return request.results?.compactMap(\.payloadStringValue).first
    }
}

private struct QRScanner: UIViewControllerRepresentable {
    let handle: (String?) -> Bool

    func makeCoordinator() -> Coordinator { Coordinator(handle) }

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let scanner = DataScannerViewController(
            recognizedDataTypes: [.barcode(symbologies: [.qr])],
            recognizesMultipleItems: false,
            isGuidanceEnabled: false,
            isHighlightingEnabled: false
        )
        scanner.delegate = context.coordinator
        return scanner
    }

    func updateUIViewController(_ scanner: DataScannerViewController, context: Context) {
        guard !scanner.isScanning, context.coordinator.handle != nil else { return }
        do {
            try scanner.startScanning()
        } catch {
            Task { @MainActor [weak scanner, weak coordinator = context.coordinator] in
                if let scanner { coordinator?.finish(scanner, value: nil) }
            }
        }
    }

    static func dismantleUIViewController(_ scanner: DataScannerViewController, coordinator: Coordinator) {
        coordinator.handle = nil
        scanner.stopScanning()
        scanner.delegate = nil
    }

    @MainActor
    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        var handle: ((String?) -> Bool)?
        init(_ handle: @escaping (String?) -> Bool) { self.handle = handle }

        func dataScanner(
            _ dataScanner: DataScannerViewController,
            didAdd addedItems: [RecognizedItem],
            allItems: [RecognizedItem]
        ) {
            for case .barcode(let barcode) in addedItems {
                if let payload = barcode.payloadStringValue {
                    finish(dataScanner, value: payload)
                    return
                }
            }
        }

        func dataScanner(
            _ dataScanner: DataScannerViewController,
            becameUnavailableWithError error: DataScannerViewController.ScanningUnavailable
        ) {
            finish(dataScanner, value: nil)
        }

        func finish(_ scanner: DataScannerViewController, value: String?) {
            guard let handle, handle(value) else { return }
            self.handle = nil
            scanner.stopScanning()
        }
    }
}
