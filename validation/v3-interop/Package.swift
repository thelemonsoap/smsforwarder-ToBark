// swift-tools-version:5.6
import PackageDescription
let package = Package(name: "BarkInterop", dependencies: [.package(url: "https://github.com/krzyzanowskim/CryptoSwift.git", exact: "1.8.4")], targets: [.executableTarget(name: "BarkInterop", dependencies: [.product(name: "CryptoSwift", package: "CryptoSwift")])])
