import CoreBluetooth
import Foundation

/// What a record measures. The codes are part of the wire format: see HealthRecord.kt.
enum HealthType: UInt8, CaseIterable {
    case steps = 1, distance, floors, heartRate, sleep
    /// Everything burned, including at rest.
    case calories
}

/// One measurement from the watch.
struct HealthRecord: Equatable {
    var id: UInt32
    var type: HealthType
    /// Seconds since 1970.
    var start: UInt32
    var duration: UInt16
    var value: Float

    var startDate: Date { Date(timeIntervalSince1970: TimeInterval(start)) }
    var endDate: Date { startDate.addingTimeInterval(TimeInterval(duration)) }
    /// Seconds since 1970.
    var end: Int { Int(start) + Int(duration) }

    // Sleep uses the existing value field. Older watches send 1 (Wear OS).
    var isManualSleep: Bool { type == .sleep && value == 2 }
    var sleepSource: String {
        switch value {
        case 2: "Manual"
        case 3: "Motion estimate"
        default: "Wear OS"
        }
    }
}

/// The format spoken with the watch (little-endian). Must match HealthRecord.kt; both sides are
/// tested against the same example bytes.
enum SyncProtocol {
    static let service = uuid("0001")
    static let status = uuid("0002")
    static let data = uuid("0003")
    static let control = uuid("0004")
    static let details = uuid("0005")
    /// Messages both ways, see Companion.
    static let toWatch = uuid("0006")
    static let fromWatch = uuid("0007")
    private static func uuid(_ part: String) -> CBUUID {
        CBUUID(string: "7b1e\(part)-5c0a-4f6b-9a34-2f6d8c1e57a0")
    }

    static let version: UInt8 = 1
    static let recordSize = 15

    struct Status: Equatable {
        var storeId: UInt64
        var newestId: UInt32
        var ackedId: UInt32
        var battery: Int?
        var isCharging: Bool
        var isOnWrist: Bool?
        var isBatterySaverOn: Bool
        var isRecording: Bool
    }

    enum Frame: Equatable {
        case records([HealthRecord])
        /// Everything asked for was sent, up to this id.
        case end(UInt32)
    }

    static func readAfter(_ id: UInt32) -> Data { command(1, id) }
    static func acknowledge(_ id: UInt32) -> Data { command(2, id) }

    private static func command(_ code: UInt8, _ id: UInt32) -> Data {
        var data = Data([code])
        data.append(little: id)
        return data
    }

    static func parseStatus(_ data: Data) -> Status? {
        var reader = Reader(data)
        guard data.count >= 19, reader.next(UInt8.self) == version else { return nil }
        let storeId = reader.next(UInt64.self), newest = reader.next(UInt32.self)
        let acked = reader.next(UInt32.self)
        let battery = reader.next(UInt8.self), flags = reader.next(UInt8.self)
        return Status(
            storeId: storeId, newestId: newest, ackedId: acked,
            battery: battery == 0xFF ? nil : Int(battery),
            isCharging: flags & 1 != 0,
            isOnWrist: flags & 2 != 0 ? flags & 4 != 0 : nil,
            isBatterySaverOn: flags & 8 != 0,
            isRecording: flags & 16 != 0
        )
    }

    static func parseFrame(_ data: Data) -> Frame? {
        guard let kind = data.first else { return nil }
        switch kind {
        case 1:
            guard data.count >= 2 else { return nil }
            let count = Int(data[data.startIndex + 1])
            let body = data.dropFirst(2)
            guard body.count == count * recordSize else { return nil }
            return .records(parseRecords(body))
        case 2:
            guard data.count == 5 else { return nil }
            var reader = Reader(data.dropFirst())
            return .end(reader.next(UInt32.self))
        default:
            return nil
        }
    }

    /// Records one after another; kinds a newer watch app may add are skipped.
    static func parseRecords(_ data: Data) -> [HealthRecord] {
        var reader = Reader(data)
        return (0..<data.count / recordSize).compactMap { _ in
            let id = reader.next(UInt32.self), code = reader.next(UInt8.self)
            let start = reader.next(UInt32.self), duration = reader.next(UInt16.self)
            let value = Float(bitPattern: reader.next(UInt32.self))
            guard let type = HealthType(rawValue: code), value.isFinite else { return nil }
            return HealthRecord(id: id, type: type, start: start, duration: duration, value: value)
        }
    }

    static func encode(_ records: [HealthRecord]) -> Data {
        var data = Data(capacity: records.count * recordSize)
        for record in records {
            data.append(little: record.id)
            data.append(record.type.rawValue)
            data.append(little: record.start)
            data.append(little: record.duration)
            data.append(little: record.value.bitPattern)
        }
        return data
    }

    struct Reader {
        private let bytes: [UInt8]
        private var position = 0
        init(_ data: Data) { bytes = [UInt8](data) }

        /// The caller has checked that enough bytes are left.
        mutating func next<T: FixedWidthInteger>(_: T.Type) -> T {
            var value: T = 0
            for index in 0..<MemoryLayout<T>.size {
                value |= T(truncatingIfNeeded: bytes[position + index]) << (8 * index)
            }
            position += MemoryLayout<T>.size
            return value
        }
    }
}

extension Data {
    mutating func append<T: FixedWidthInteger>(little value: T) {
        Swift.withUnsafeBytes(of: value.littleEndian) { append(contentsOf: $0) }
    }
}

/// Facts about the watch, read as JSON.
struct WatchDetails: Codable, Equatable {
    var model: String?
    var android: String?
    var app: String?
    var freeMB: Int?
    var totalMB: Int?
    var uptimeS: Int?
    var batteryC: Double?
}
