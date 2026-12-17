@preconcurrency import ErmaoShared
import SwiftUI
import AVFoundation
import PhotosUI
import Vision
import VisionKit

struct InvitationScanner: View {
    let scanned: (String, Bool) -> Void
    @Environment(\.dismiss) private var dismiss
    @Environment(\.appTheme) private var theme
    @State private var cameraReady = false
    @State private var cameraRequested = false
    @State private var photo: PhotosPickerItem?
    @State private var showPhotos = false
    @State private var notice: LocalizedStringKey?
    @State private var addressOnly = false
    @State private var completed = false

    var body: some View {
        NavigationStack {
            VStack(spacing: 0) {
                if cameraReady && !completed && !showPhotos && photo == nil {
                    QRScanner { value in
                        guard let value else {
                            notice = "mobile_camera_unavailable"
                            cameraReady = false
                            return true
                        }
                        return accept(value)
                    }
                    .accessibilityIdentifier("login-camera")
                } else {
                    Spacer()
                    if notice == nil { ProgressView() }
                    Spacer()
                }
                if let notice {
                    Text(notice)
                        .appTextStyle(.callout)
                        .foregroundStyle(theme.textSecondary)
                        .padding(.space2)
                }
                HStack(spacing: .space2) {
                    Toggle("mobile_pair_only", isOn: $addressOnly)
                        .fixedSize(horizontal: false, vertical: true)
                        .frame(maxWidth: .infinity, alignment: .leading)
                    Button { showPhotos = true } label: {
                        Label("mobile_pair_photos", systemImage: "photo")
                            .frame(minHeight: .iosMinimumTouchTarget)
                    }
                    .accessibilityIdentifier("login-photo")
                }
                .appTextStyle(.label)
                .padding(.horizontal, .space3)
                .padding(.vertical, .space1)
            }
            .navigationTitle("mobile_scan")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: {
                        Image(systemName: "chevron.backward")
                    }
                    .accessibilityLabel(Text("common.cancel"))
                }
                ToolbarItem(placement: .primaryAction) {
                    PasteButton(payloadType: String.self) { values in
                        if let value = values.first { accept(value) }
                    }
                    .labelStyle(.iconOnly)
                    .accessibilityLabel(Text("mobile_pair_paste"))
                    .disabled(showPhotos || photo != nil || completed)
                }
            }
            .appCanvas()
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
                guard let data = try await item.loadTransferable(type: Data.self),
                      let decoded = try await Self.readQR(data) else {
                    if !Task.isCancelled {
                        notice = "mobile_pair_photo_unavailable"
                        photo = nil
                    }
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
        scanned(value, addressOnly)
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
            isHighlightingEnabled: true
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
