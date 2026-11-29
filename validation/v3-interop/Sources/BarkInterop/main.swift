import Foundation
import CryptoSwift
let data = try Data(contentsOf: URL(fileURLWithPath: CommandLine.arguments[1]))
let cases = try JSONSerialization.jsonObject(with: data) as! [[String: String]]
for item in cases {
    let iv = item["iv"]!
    precondition(iv.count == 12)
    let aes = try AES(key: Array(item["key"]!.utf8), blockMode: GCM(iv: Array(iv.utf8), mode: .combined), padding: .noPadding)
    let decoded = try aes.decrypt(Array(Data(base64Encoded: item["ciphertext"]!)!))
    precondition(String(bytes: decoded, encoding: .utf8) == item["plaintext"]!)
    var corrupt = Array(Data(base64Encoded: item["ciphertext"]!)!)
    corrupt[0] ^= 1
    do { _ = try aes.decrypt(corrupt); fatalError("Tampering was accepted") } catch { }
}
print("CryptoSwift 1.8.4 successfully decrypted and authenticated \(cases.count) Android-format payloads")
