// swift-tools-version: 5.10

import PackageDescription

let package = Package(
    name: "ErmaoArchiveCore",
    platforms: [.iOS(.v16)],
    products: [
        .library(name: "ErmaoArchiveCore", targets: ["ErmaoArchiveCore"]),
    ],
    targets: [
        // Xcode builds the implementation from this same source tree. This
        // module publishes the C declarations, never a stale binary snapshot.
        .systemLibrary(name: "ErmaoArchiveCore", path: "include"),
    ]
)
