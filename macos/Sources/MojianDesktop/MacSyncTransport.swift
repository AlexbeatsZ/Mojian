import Foundation
import CryptoKit
import Security
import MojianCore

enum MacSyncMode: String, Codable, Sendable {
    case pendingActivation, twoWay
}

struct MacSyncConfiguration: Codable, Sendable {
    var endpoint: String
    var token: String
    var enabled: Bool
    var addresses: [String] = []
    var certificatePins: [String: String] = [:]
    var workspaceId: String
    var mode: MacSyncMode = .pendingActivation

    static func fileURL(root: URL) -> URL {
        FileManager.default.homeDirectoryForCurrentUser
            .appendingPathComponent("Library/Application Support/Mojian/readonly-sync")
            .appendingPathComponent(MacSyncFiles.digest(Data(root.standardizedFileURL.resolvingSymlinksInPath().path.utf8)) + ".json")
    }
    static func load(root: URL) throws -> Self? {
        let url = fileURL(root: root)
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        return try JSONDecoder().decode(Self.self, from: Data(contentsOf: url))
    }
    func save(root: URL) throws { try MacSyncFiles.write(self, to: Self.fileURL(root: root)) }
    func routes() throws -> [URL] {
        guard !token.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              !token.contains("\r"), !token.contains("\n"),
              MacSyncFiles.validID(workspaceId) else {
            throw MojianError.invalid("同步配置无效")
        }
        return try (addresses.isEmpty ? [endpoint] : addresses).map { address in
            guard let url = URL(string: address), let host = url.host,
                  url.scheme == "https" || (url.scheme == "http" && ["localhost", "127.0.0.1", "::1"].contains(host)),
                  url.user == nil, url.password == nil, url.query == nil, url.fragment == nil,
                  url.path.hasSuffix("/mojian-sync/v1") || url.path.hasSuffix("/mojian-sync/v1/") else {
                throw MojianError.invalid("同步地址必须是 HTTPS Mojian 服务")
            }
            return url.absoluteString.hasSuffix("/") ? url : URL(string: url.absoluteString + "/")!
        }
    }
}

extension MacSyncConfiguration {
    private enum CodingKeys: String, CodingKey {
        case endpoint, token, enabled, addresses, certificatePins, workspaceId, mode
    }
    init(from decoder: Decoder) throws {
        let values = try decoder.container(keyedBy: CodingKeys.self)
        endpoint = try values.decode(String.self, forKey: .endpoint)
        token = try values.decode(String.self, forKey: .token)
        enabled = try values.decode(Bool.self, forKey: .enabled)
        addresses = try values.decodeIfPresent([String].self, forKey: .addresses) ?? []
        certificatePins = try values.decodeIfPresent([String: String].self, forKey: .certificatePins) ?? [:]
        workspaceId = try values.decode(String.self, forKey: .workspaceId)
        mode = try values.decodeIfPresent(MacSyncMode.self, forKey: .mode) ?? .pendingActivation
    }
}

struct MacSyncEntry: Codable, Equatable, Sendable {
    var hash: String?
    var version: Int64
    /// Folder items (file-sync-core 0.4.0) have no hash.
    var directory: Bool? = nil
    /// What the item is: a blob hash, ``MacSyncFiles/directory`` or nil for a tombstone.
    var identity: String? { directory == true ? MacSyncFiles.directory : hash }

    private enum CodingKeys: String, CodingKey { case hash, version, directory }

    init(hash: String?, version: Int64, directory: Bool? = nil) {
        self.hash = hash
        self.version = version
        self.directory = directory
    }

    init(from decoder: Decoder) throws {
        let fields = try decoder.container(keyedBy: CodingKeys.self)
        // Old checkpoints omitted nil hashes. The live service supplies explicit null.
        if decoder.userInfo[.requireWireHash] != nil && !fields.contains(.hash) {
            throw DecodingError.keyNotFound(CodingKeys.hash, .init(codingPath: decoder.codingPath, debugDescription: "Missing wire hash"))
        }
        hash = try fields.decodeIfPresent(String.self, forKey: .hash)
        version = try fields.decode(Int64.self, forKey: .version)
        directory = try fields.decodeIfPresent(Bool.self, forKey: .directory)
    }

    func encode(to encoder: Encoder) throws {
        var fields = encoder.container(keyedBy: CodingKeys.self)
        try fields.encode(hash, forKey: .hash)
        try fields.encode(version, forKey: .version)
        try fields.encodeIfPresent(directory, forKey: .directory)
    }
}

private extension CodingUserInfoKey {
    static let requireWireHash = CodingUserInfoKey(rawValue: "requireWireHash")!
}
struct MacSyncManifest: Codable, Equatable, Sendable {
    var workspaceId: String
    var revision: Int64
    var files: [String: MacSyncEntry]
    /// A top-level tombstone has no type on the wire. Retired v2 file paths are not folder history.
    var representsEmptyLibrary: Bool {
        files.contains {
            !$0.key.hasPrefix(".") && !$0.key.contains("/") && !MacSyncFiles.legacyPath($0.key) && $0.value.identity == nil
        } && !files.contains { !$0.key.hasPrefix(".") && $0.value.identity != nil }
    }
    /// `checkpoint`: a manifest this device stored earlier; it may predate the folder library, so it need not hold folders.
    func validate(expectedWorkspace: String, previous: Self?, checkpoint: Bool = false,
                  previousReceiptOnly: Bool = false, partialCheckpoint: Bool = false) throws {
        guard workspaceId == expectedWorkspace, previous == nil || previous?.workspaceId == workspaceId else {
            throw MojianError.invalid("同步服务器的笔记库身份不符，已停止同步")
        }
        guard revision >= 0, revision <= 9_007_199_254_740_991,
              previous == nil || revision >= previous!.revision else {
            throw MojianError.invalid("同步服务器版本回退，已停止同步")
        }
        // Case-insensitive uniqueness holds only among live items: a case-only rename leaves the old spelling as a tombstone.
        var live = [String: Bool]()
        for (path, entry) in files {
            guard MacSyncFiles.validPath(path), entry.version > 0, entry.version <= revision,
                  entry.directory == nil || (entry.directory == true && entry.hash == nil),
                  entry.hash == nil || (MacSyncFiles.validHash(entry.hash!) && MacSyncFiles.isLibraryFile(path)),
                  entry.identity == nil || !MacSyncFiles.legacyPath(path),
                  entry.directory != true || !MacSyncFiles.ignored(path) && MacSyncFiles.failure(path, directory: true) == nil else {
                throw MojianError.invalid("同步清单含无效路径或版本")
            }
            if entry.identity != nil && !partialCheckpoint {
                guard live.updateValue(entry.directory == true, forKey: MacSyncFiles.folded(path)) == nil else {
                    throw MojianError.invalid("同步清单含同名项目")
                }
            }
        }
        if partialCheckpoint { return }
        for path in live.keys {
            var parts = path.split(separator: "/")
            parts.removeLast()
            while !parts.isEmpty {
                guard live[parts.joined(separator: "/")] != false else { throw MojianError.invalid("同步文件与文件夹冲突") }
                parts.removeLast()
            }
        }
        if let previous {
            for (path, old) in previous.files {
                guard let entry = files[path], entry.version >= old.version,
                      entry.version != old.version || entry.identity == old.identity else {
                    throw MojianError.invalid("同步清单丢失或改写已有版本")
                }
            }
            guard previousReceiptOnly || revision != previous.revision || files == previous.files else {
                throw MojianError.invalid("同步清单在同一版本发生变化")
            }
        }
        let hasTopFolder = files.contains { $0.value.directory == true && !$0.key.contains("/") && !$0.key.hasPrefix(".") }
        let confirmedEmpty = (checkpoint || previous != nil) && representsEmptyLibrary
        guard hasTopFolder || confirmedEmpty else {
            throw MojianError.invalid("同步清单缺少文件夹或有效的空库记录")
        }
    }
}

protocol MacSyncTransport: Sendable {
    func manifest() async throws -> MacSyncManifest
    /// The returned file belongs to the caller; implementations must never load a blob into RAM.
    func download(_ hash: String) async throws -> URL
    func upload(_ hash: String, file: URL) async throws
    func commit(_ operation: MacSyncOperation) async throws -> MacSyncReceipt
}

struct MacSyncOperation: Codable, Sendable {
    var workspaceId: String
    var deviceId: String
    var operationId: String
    var changes: [Change]

    struct Change: Codable, Sendable {
        var path: String
        var expectedVersion: Int64
        var hash: String?
        var directory: Bool? = nil
        var identity: String? { directory == true ? MacSyncFiles.directory : hash }

        private enum CodingKeys: String, CodingKey { case path, expectedVersion, hash, directory }
        func encode(to encoder: Encoder) throws {
            var values = encoder.container(keyedBy: CodingKeys.self)
            try values.encode(path, forKey: .path)
            try values.encode(expectedVersion, forKey: .expectedVersion)
            // The wire requires explicit null for a directory or a tombstone.
            try values.encode(hash, forKey: .hash)
            try values.encodeIfPresent(directory, forKey: .directory)
        }
    }
}

struct MacSyncReceipt: Codable, Sendable {
    var workspaceId: String
    var operationId: String
    var revision: Int64
    var files: [String: MacSyncEntry]
}

enum MacSyncTransportError: LocalizedError {
    case service(Int)
    case versionConflict([String])

    var errorDescription: String? {
        switch self {
        case .service(401), .service(403): return "同步服务拒绝访问，请检查凭据"
        case .service(let status): return "同步服务返回 HTTP \(status)"
        case .versionConflict: return "其他设备已更新此批笔记"
        }
    }
    var canTryAnotherRoute: Bool {
        if case .service(let status) = self { return status == 404 || (500..<600).contains(status) }
        return false
    }
}

final class MacSyncHTTP: NSObject, MacSyncTransport, URLSessionDelegate, URLSessionTaskDelegate, @unchecked Sendable {
    private let base: URL
    private let token: String
    private let pin: String?
    private lazy var session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 15
        config.timeoutIntervalForResource = 900
        config.urlCache = nil
        return URLSession(configuration: config, delegate: self, delegateQueue: nil)
    }()
    init(base: URL, configuration: MacSyncConfiguration) {
        self.base = base; token = configuration.token
        let address = base.absoluteString
        pin = (configuration.certificatePins[address] ?? configuration.certificatePins[String(address.dropLast())])?
            .lowercased().replacingOccurrences(of: ":", with: "")
    }
    func close() { session.invalidateAndCancel() }
    private func request(_ path: String, probe: Bool = false) -> URLRequest {
        var request = URLRequest(url: base.appendingPathComponent(path))
        request.setValue("Bearer " + token, forHTTPHeaderField: "Authorization")
        request.setValue("identity", forHTTPHeaderField: "Accept-Encoding")
        request.timeoutInterval = probe ? 8 : 60
        return request
    }
    private func status(_ response: URLResponse) throws -> Int {
        guard let response = response as? HTTPURLResponse, response.url?.host == base.host,
              response.url?.port == base.port, response.url?.scheme == base.scheme else {
            throw MojianError.invalid("同步响应地址无效")
        }
        return response.statusCode
    }
    private func validate(_ response: URLResponse) throws {
        let result = try status(response)
        guard result == 200 else { throw MacSyncTransportError.service(result) }
    }
    private func decodeWire<Value: Decodable>(_ type: Value.Type, from url: URL) throws -> Value {
        let decoder = JSONDecoder()
        decoder.userInfo[.requireWireHash] = true
        return try decoder.decode(type, from: Data(contentsOf: url))
    }
    private static let retryDelaysNs: [UInt64] = [1_000_000_000, 2_000_000_000, 4_000_000_000, 8_000_000_000]
    private static let chunkThresholdBytes: UInt64 = 8 * 1024 * 1024
    private static let chunkSizeBytes = 8 * 1024 * 1024

    private func withBusyRetry<T>(_ operation: () async throws -> T) async throws -> T {
        var attempt = 0
        while true {
            do {
                return try await operation()
            } catch MacSyncTransportError.service(503) where attempt < Self.retryDelaysNs.count {
                let delay = Self.retryDelaysNs[attempt]
                attempt += 1
                try await Task.sleep(nanoseconds: delay)
            }
        }
    }

    func manifest() async throws -> MacSyncManifest {
        try await withBusyRetry {
            // Download even the manifest to disk, enforcing the size limit before JSON allocation.
            let (url, response) = try await session.download(for: request("manifest", probe: true))
            defer { try? FileManager.default.removeItem(at: url) }
            try validate(response)
            guard try MacSyncStamp(url).size <= 16 * 1024 * 1024 else { throw MojianError.invalid("同步清单过大") }
            return try decodeWire(MacSyncManifest.self, from: url)
        }
    }
    func download(_ hash: String) async throws -> URL {
        try await withBusyRetry {
            let (url, response) = try await session.download(for: request("blobs/" + hash))
            do {
                try validate(response)
                guard try MacSyncStamp(url).size <= 1_073_741_824 else { throw MojianError.invalid("同步文件过大") }
                return url
            } catch { try? FileManager.default.removeItem(at: url); throw error }
        }
    }
    func upload(_ hash: String, file: URL) async throws {
        let size = try MacSyncStamp(file).size
        if size > Self.chunkThresholdBytes {
            do {
                try await uploadChunked(hash, file: file, size: size)
                return
            } catch MacSyncTransportError.service(404) {
                // Fall back to single-shot blob upload on older servers without /uploads.
            }
        }
        try await withBusyRetry {
            var req = request("blobs/" + hash)
            req.httpMethod = "PUT"
            req.timeoutInterval = 120
            req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
            let (data, response) = try await session.upload(for: req, fromFile: file)
            try validate(response)
            struct UploadReceipt: Decodable { var hash: String }
            guard try JSONDecoder().decode(UploadReceipt.self, from: data).hash == hash else {
                throw MojianError.invalid("同步服务返回了不同的文件校验值")
            }
        }
    }
    private func uploadChunked(_ hash: String, file: URL, size: UInt64) async throws {
        struct UploadStatus: Decodable { var complete: Bool?; var offset: UInt64?; var hash: String? }
        var offset: UInt64 = 0
        let statusResult: UploadStatus = try await withBusyRetry {
            var req = request("uploads/" + hash)
            req.httpMethod = "GET"
            let (data, response) = try await session.data(for: req)
            let code = try status(response)
            guard code == 200 else { throw MacSyncTransportError.service(code) }
            return try JSONDecoder().decode(UploadStatus.self, from: data)
        }
        if statusResult.complete == true { return }
        offset = min(size, statusResult.offset ?? 0)
        let handle = try FileHandle(forReadingFrom: file)
        defer { try? handle.close() }
        while offset < size {
            try Task.checkCancellation()
            try handle.seek(toOffset: offset)
            let chunkLen = Int(min(UInt64(Self.chunkSizeBytes), size - offset))
            guard let chunk = try handle.read(upToCount: chunkLen), !chunk.isEmpty else {
                throw MojianError.invalid("分片读取失败")
            }
            let currentOffset = offset
            let receipt: UploadStatus = try await withBusyRetry {
                var req = request("uploads/" + hash)
                req.httpMethod = "PATCH"
                req.timeoutInterval = 120
                req.setValue("application/octet-stream", forHTTPHeaderField: "Content-Type")
                req.setValue("\(currentOffset)", forHTTPHeaderField: "Upload-Offset")
                req.setValue("\(size)", forHTTPHeaderField: "Upload-Length")
                let (data, response) = try await session.upload(for: req, from: chunk)
                let code = try status(response)
                guard code == 200 || code == 201 else { throw MacSyncTransportError.service(code) }
                return try JSONDecoder().decode(UploadStatus.self, from: data)
            }
            if receipt.complete == true { return }
            offset = receipt.offset ?? (currentOffset + UInt64(chunk.count))
        }
    }
    func commit(_ operation: MacSyncOperation) async throws -> MacSyncReceipt {
        let body = try JSONEncoder().encode(operation)
        return try await withBusyRetry {
            var req = request("commit")
            req.httpMethod = "POST"
            req.timeoutInterval = 120
            req.setValue("application/json", forHTTPHeaderField: "Content-Type")
            req.httpBody = body
            let (url, response) = try await session.download(for: req)
            defer { try? FileManager.default.removeItem(at: url) }
            let code = try status(response)
            guard try MacSyncStamp(url).size <= 16 * 1024 * 1024 else { throw MojianError.invalid("同步收据过大") }
            if code == 409 {
                struct Rejection: Decodable { var error: String; var conflicts: [String]? }
                let rejection = try JSONDecoder().decode(Rejection.self, from: Data(contentsOf: url))
                if rejection.error == "version_conflict", let conflicts = rejection.conflicts, !conflicts.isEmpty {
                    throw MacSyncTransportError.versionConflict(conflicts)
                }
            }
            try validate(response)
            return try decodeWire(MacSyncReceipt.self, from: url)
        }
    }
    func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                    newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
        completionHandler(nil)
    }
    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust, let pin else {
            completionHandler(.performDefaultHandling, nil); return
        }
        guard challenge.protectionSpace.host == base.host,
              let trust = challenge.protectionSpace.serverTrust,
              let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate], let leaf = chain.first,
              MacSyncFiles.digest(SecCertificateCopyData(leaf) as Data) == pin else {
            completionHandler(.cancelAuthenticationChallenge, nil); return
        }
        // Validate certificate validity period and hostname/IP SAN against the pinned leaf certificate.
        let policy = SecPolicyCreateSSL(true, base.host as CFString?)
        SecTrustSetPolicies(trust, policy)
        SecTrustSetAnchorCertificates(trust, [leaf] as CFArray)
        SecTrustSetAnchorCertificatesOnly(trust, true)
        var trustError: CFError?
        guard SecTrustEvaluateWithError(trust, &trustError) else {
            completionHandler(.cancelAuthenticationChallenge, nil); return
        }
        completionHandler(.useCredential, URLCredential(trust: trust))
    }
}
