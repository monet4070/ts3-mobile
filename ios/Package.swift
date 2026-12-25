// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "Ts3MobileiOS",
    platforms: [
        .iOS(.v16),
        .macOS(.v13),
    ],
    products: [
        .library(name: "Ts3CoreBindings", targets: ["Ts3CoreBindings"]),
        .library(name: "Ts3AudioKit", targets: ["Ts3AudioKit"]),
        .library(name: "Ts3SessionKit", targets: ["Ts3SessionKit"]),
        .library(name: "Ts3MobileAppCore", targets: ["Ts3MobileAppCore"]),
    ],
    targets: [
        .binaryTarget(
            name: "Ts3CoreFFI",
            path: ".build-artifacts/Ts3CoreFFI.xcframework"
        ),
        .binaryTarget(
            name: "COpus",
            path: ".build-artifacts/Opus.xcframework"
        ),
        .target(
            name: "Ts3CoreBindings",
            dependencies: ["Ts3CoreFFI"],
            path: "Sources/Ts3CoreBindings"
        ),
        .target(
            name: "Ts3AudioKit",
            dependencies: ["COpus"],
            path: "Sources/Ts3AudioKit"
        ),
        .target(
            name: "Ts3SessionKit",
            dependencies: ["Ts3CoreBindings", "Ts3AudioKit"],
            path: "Sources/Ts3SessionKit"
        ),
        .target(
            name: "Ts3MobileAppCore",
            dependencies: ["Ts3CoreBindings", "Ts3AudioKit", "Ts3SessionKit"],
            path: "Sources/Ts3MobileAppCore"
        ),
        .testTarget(
            name: "Ts3AudioKitTests",
            dependencies: ["Ts3AudioKit"],
            path: "Tests/Ts3AudioKitTests"
        ),
        .testTarget(
            name: "Ts3SessionKitTests",
            dependencies: ["Ts3SessionKit", "Ts3CoreBindings", "Ts3AudioKit"],
            path: "Tests/Ts3SessionKitTests"
        ),
        .testTarget(
            name: "Ts3MobileAppCoreTests",
            dependencies: ["Ts3MobileAppCore", "Ts3SessionKit", "Ts3CoreBindings", "Ts3AudioKit"],
            path: "Tests/Ts3MobileAppCoreTests"
        ),
    ],
    swiftLanguageModes: [.v6]
)
