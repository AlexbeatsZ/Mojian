import Foundation
import MojianCore

/// Structural 3-way merge for Mojian JSON documents (`.mojian` v3 pages and `.mojian-folder.json` descriptors),
/// matching `shared/fixtures/json-merge.json` and Windows `NativeSyncMerge` / Android `NativeSyncMerge`.
enum MacSyncMerge {
    enum Outcome: Equatable {
        case remote
        case local
        case merged(JSON)
        case conflict
    }

    private static let volatileKeys: Set<String> = ["revision", "updatedAt"]
    private static let monotonicKeys: Set<String> = [
        "sheetCount", "a4PageCount",
        "infiniteWidth", "infiniteHeight",
        "boundlessDocumentWidth", "boundlessDocumentHeight"
    ]
    private static let strokeHistoricalDefaults: [String: Double] = [
        "stabilityPercent": 50.0,
        "strokeUnitLengthCm": 0.0
    ]

    static func merge(base: JSON, local: JSON, remote: JSON) -> Outcome {
        if equivalent(local, remote) { return .remote }
        if equivalent(local, base, ignoreVolatile: true) { return .remote }
        if equivalent(remote, base, ignoreVolatile: true) { return .local }
        guard let merged = mergeValue(base: base, local: local, remote: remote, key: nil, inStroke: false) else {
            return .conflict
        }
        if equivalent(merged, remote, ignoreVolatile: true) { return .remote }
        if equivalent(merged, local, ignoreVolatile: true) { return .local }
        return .merged(merged)
    }

    /// Merges two canonical v3 JSON files (`.mojian` or `.mojian-folder.json`).
    static func mergeFile(base baseData: Data, local localData: Data, remote remoteData: Data, path: String) -> (outcome: Outcome, data: Data?) {
        guard let base = try? JSON.read(baseData),
              let local = try? JSON.read(localData),
              let remote = try? JSON.read(remoteData) else {
            return (.conflict, nil)
        }
        let outcome = merge(base: base, local: local, remote: remote)
        switch outcome {
        case .remote, .local, .conflict:
            return (outcome, nil)
        case .merged(let json):
            if path.hasSuffix(FolderNames.pageExtension), json["version"].number() == 3 {
                let id = json["id"].string
                let sortKey = json["sortKey"].string
                guard !id.isEmpty, !sortKey.isEmpty,
                      case .object = json["content"],
                      let contentData = try? json["content"].data(),
                      let composed = try? PageFileFormat.compose(id: id, sortKey: sortKey, page: json["page"], content: contentData) else {
                    return (.conflict, nil)
                }
                return (.merged(json), composed)
            }
            guard let bytes = try? json.data() else { return (.conflict, nil) }
            return (.merged(json), bytes)
        }
    }

    private static func mergeValue(base: JSON?, local: JSON?, remote: JSON?, key: String?, inStroke: Bool) -> JSON? {
        if equivalentOpt(local, remote, inStroke: inStroke) { return remote }
        if equivalentOpt(local, base, inStroke: inStroke) { return remote }
        if equivalentOpt(remote, base, inStroke: inStroke) { return local }

        if let key, volatileKeys.contains(key) {
            return mergeVolatile(key: key, base: base, local: local, remote: remote)
        }
        if let key, monotonicKeys.contains(key),
           case .number(let l)? = local, case .number(let r)? = remote {
            return .number(max(l, r))
        }
        if case .object(let lObj)? = local, case .object(let rObj)? = remote {
            let bObj: [String: JSON]
            if case .object(let obj)? = base { bObj = obj } else { bObj = [:] }
            return mergeObject(base: bObj, local: lObj, remote: rObj, isStroke: inStroke)
        }
        if case .array(let lArr)? = local, case .array(let rArr)? = remote {
            let bArr: [JSON]
            if case .array(let arr)? = base { bArr = arr } else { bArr = [] }
            return mergeArray(base: bArr, local: lArr, remote: rArr, key: key)
        }
        return nil
    }

    private static func mergeVolatile(key: String, base: JSON?, local: JSON?, remote: JSON?) -> JSON? {
        if key == "revision" {
            let l = local?.number() ?? 0
            let r = remote?.number() ?? 0
            let b = base?.number() ?? 0
            return .number(max(max(l, r), b) + 1)
        }
        if key == "updatedAt" {
            let lStr = local?.string ?? ""
            let rStr = remote?.string ?? ""
            if let ld = parseISO(lStr), let rd = parseISO(rStr) {
                return .string(ld >= rd ? lStr : rStr)
            }
            return .string(max(lStr, rStr))
        }
        return remote ?? local
    }

    private static func parseISO(_ text: String) -> Date? {
        guard !text.isEmpty else { return nil }
        let iso = ISO8601DateFormatter()
        iso.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let d = iso.date(from: text) { return d }
        iso.formatOptions = [.withInternetDateTime]
        return iso.date(from: text)
    }

    private static func mergeObject(base: [String: JSON], local: [String: JSON], remote: [String: JSON], isStroke: Bool) -> JSON? {
        var result = [String: JSON]()
        let allKeys = Set(base.keys).union(local.keys).union(remote.keys)

        // Special handling for stroke sample representation (`points` vs `pointsCoded`).
        if isStroke && (allKeys.contains("points") || allKeys.contains("pointsCoded")) {
            guard let (sampleKey, sampleVal) = mergeStrokeSamples(base: base, local: local, remote: remote) else {
                return nil
            }
            if let sampleKey, let sampleVal { result[sampleKey] = sampleVal }
        }

        for key in allKeys {
            if isStroke && (key == "points" || key == "pointsCoded") { continue }
            let b = base[key], l = local[key], r = remote[key]
            if volatileKeys.contains(key), let merged = mergeVolatile(key: key, base: b, local: l, remote: r) {
                result[key] = merged
                continue
            }
            if isStroke, let def = strokeHistoricalDefaults[key] {
                let bNorm = normalizedStrokeDefault(b, defaultValue: def)
                let lNorm = normalizedStrokeDefault(l, defaultValue: def)
                let rNorm = normalizedStrokeDefault(r, defaultValue: def)
                if lNorm == rNorm {
                    if let val = r ?? l { result[key] = val }
                    continue
                }
                if lNorm == bNorm {
                    if let r { result[key] = r }
                    continue
                }
                if rNorm == bNorm {
                    if let l { result[key] = l }
                    continue
                }
                return nil
            }
            if equivalentOpt(l, r, ignoreVolatile: false, inStroke: false) {
                if let r { result[key] = r }
                continue
            }
            if equivalentOpt(l, b, ignoreVolatile: false, inStroke: false) {
                if let r { result[key] = r }
                continue
            }
            if equivalentOpt(r, b, ignoreVolatile: false, inStroke: false) {
                if let l { result[key] = l }
                continue
            }
            // Both modified this key.
            if l == nil || r == nil { return nil }
            guard let merged = mergeValue(base: b, local: l, remote: r, key: key, inStroke: false) else {
                return nil
            }
            result[key] = merged
        }
        return .object(result)
    }

    private static func normalizedStrokeDefault(_ value: JSON?, defaultValue: Double) -> JSON? {
        guard let value else { return nil }
        if case .number(let n) = value, abs(n - defaultValue) < 1e-9 { return nil }
        return value
    }

    private static func canonicalSamples(_ obj: [String: JSON]) -> (key: String, raw: JSON, canonical: JSON?)? {
        if let coded = obj["pointsCoded"], case .string(let text) = coded {
            return ("pointsCoded", coded, .string(text))
        }
        if let pts = obj["points"], case .array(let arr) = pts {
            if let encoded = InkPoints.encode(arr) {
                return ("points", pts, .string(encoded))
            }
            return ("points", pts, pts)
        }
        return nil
    }

    private static func mergeStrokeSamples(base: [String: JSON], local: [String: JSON], remote: [String: JSON]) -> (String?, JSON?)? {
        let b = canonicalSamples(base)
        let l = canonicalSamples(local)
        let r = canonicalSamples(remote)

        // Check concurrent creation with incompatible sample representations when base had no samples.
        if b == nil, let l, let r {
            if l.key != r.key { return nil }
            if l.canonical == r.canonical { return (r.key, r.raw) }
            return nil
        }

        if l?.canonical == r?.canonical {
            return (r?.key, r?.raw)
        }
        if l?.canonical == b?.canonical {
            return (r?.key, r?.raw)
        }
        if r?.canonical == b?.canonical {
            return (l?.key, l?.raw)
        }
        return nil
    }

    private static func mergeArray(base: [JSON], local: [JSON], remote: [JSON], key: String?) -> JSON? {
        let allItems = base + local + remote
        guard allItems.allSatisfy({ itemID($0) != nil }) else {
            return nil
        }
        let isStrokeList = key == "strokes"
        let baseMap = indexByID(base), localMap = indexByID(local), remoteMap = indexByID(remote)
        guard baseMap != nil, localMap != nil, remoteMap != nil else { return nil }
        let bMap = baseMap!, lMap = localMap!, rMap = remoteMap!

        var mergedByID = [String: JSON]()
        let allIDs = Set(bMap.keys).union(lMap.keys).union(rMap.keys)
        for id in allIDs {
            let b = bMap[id], l = lMap[id], r = rMap[id]
            switch (b, l, r) {
            case (_, let lv?, let rv?) where equivalent(lv, rv, inStroke: isStrokeList):
                mergedByID[id] = rv
            case (let bv?, let lv?, nil):
                if equivalent(lv, bv, inStroke: isStrokeList) { continue }
                return nil
            case (let bv?, nil, let rv?):
                if equivalent(rv, bv, inStroke: isStrokeList) { continue }
                return nil
            case (let bv?, nil, nil):
                _ = bv
                continue
            case (let bv?, let lv?, let rv?):
                if equivalent(lv, bv, inStroke: isStrokeList) { mergedByID[id] = rv }
                else if equivalent(rv, bv, inStroke: isStrokeList) { mergedByID[id] = lv }
                else {
                    guard let combined = mergeValue(base: bv, local: lv, remote: rv, key: nil, inStroke: isStrokeList) else {
                        return nil
                    }
                    mergedByID[id] = combined
                }
            case (nil, let lv?, nil):
                mergedByID[id] = lv
            case (nil, nil, let rv?):
                mergedByID[id] = rv
            case (nil, let lv?, let rv?):
                guard let combined = mergeValue(base: nil, local: lv, remote: rv, key: nil, inStroke: isStrokeList) else {
                    return nil
                }
                mergedByID[id] = combined
            case (nil, nil, nil):
                continue
            }
        }

        // Order: start from remote order for surviving remote items, then insert local-only additions
        // immediately after their nearest surviving local predecessor.
        var order = [String]()
        var placed = Set<String>()
        for item in remote {
            guard let id = itemID(item), mergedByID[id] != nil else { continue }
            order.append(id)
            placed.insert(id)
        }
        var lastAnchor: String? = nil
        for item in local {
            guard let id = itemID(item) else { continue }
            if placed.contains(id) {
                lastAnchor = id
                continue
            }
            guard mergedByID[id] != nil else { continue }
            if let anchor = lastAnchor, let idx = order.firstIndex(of: anchor) {
                order.insert(id, at: idx + 1)
            } else {
                order.insert(id, at: 0)
            }
            placed.insert(id)
            lastAnchor = id
        }
        return .array(order.compactMap { mergedByID[$0] })
    }

    private static func itemID(_ item: JSON) -> String? {
        guard case .object(let fields) = item, case .string(let id)? = fields["id"], !id.isEmpty else { return nil }
        return id
    }

    private static func indexByID(_ array: [JSON]) -> [String: JSON]? {
        var map = [String: JSON]()
        for item in array {
            guard let id = itemID(item), map.updateValue(item, forKey: id) == nil else { return nil }
        }
        return map
    }

    private static func equivalentOpt(_ a: JSON?, _ b: JSON?, ignoreVolatile: Bool = false, inStroke: Bool = false) -> Bool {
        switch (a, b) {
        case (nil, nil): return true
        case (let x?, let y?): return equivalent(x, y, ignoreVolatile: ignoreVolatile, inStroke: inStroke)
        default: return false
        }
    }

    static func equivalent(_ a: JSON, _ b: JSON, ignoreVolatile: Bool = false, inStroke: Bool = false) -> Bool {
        switch (a, b) {
        case (.null, .null): return true
        case (.bool(let x), .bool(let y)): return x == y
        case (.string(let x), .string(let y)): return x == y
        case (.number(let x), .number(let y)): return x == y
        case (.array(let x), .array(let y)):
            guard x.count == y.count else { return false }
            return zip(x, y).allSatisfy { equivalent($0, $1, ignoreVolatile: ignoreVolatile, inStroke: false) }
        case (.object(let x), .object(let y)):
            if inStroke {
                let sx = canonicalSamples(x)?.canonical
                let sy = canonicalSamples(y)?.canonical
                if sx != sy { return false }
            }
            let keys = Set(x.keys).union(y.keys)
            for key in keys {
                if ignoreVolatile && volatileKeys.contains(key) { continue }
                if inStroke && (key == "points" || key == "pointsCoded") { continue }
                let vx = x[key], vy = y[key]
                if inStroke, let def = strokeHistoricalDefaults[key] {
                    let nx = normalizedStrokeDefault(vx, defaultValue: def)
                    let ny = normalizedStrokeDefault(vy, defaultValue: def)
                    if !equivalentOpt(nx, ny, ignoreVolatile: false, inStroke: false) { return false }
                    continue
                }
                let childStroke = key == "strokes"
                if childStroke {
                    guard case .array(let ax)? = vx, case .array(let ay)? = vy, ax.count == ay.count else {
                        if vx == nil && vy == nil { continue }
                        return false
                    }
                    if !zip(ax, ay).allSatisfy({ equivalent($0, $1, ignoreVolatile: ignoreVolatile, inStroke: true) }) {
                        return false
                    }
                    continue
                }
                if !equivalentOpt(vx, vy, ignoreVolatile: ignoreVolatile, inStroke: false) { return false }
            }
            return true
        default:
            return false
        }
    }
}
