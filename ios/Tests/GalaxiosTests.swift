import HealthKit
import XCTest
@testable import Galaxios

private func bytes(_ hex: String) -> Data {
    var data = Data()
    var rest = Substring(hex)
    while !rest.isEmpty {
        data.append(UInt8(rest.prefix(2), radix: 16)!)
        rest = rest.dropFirst(2)
    }
    return data
}

/// The hex strings are shared with HealthProtocolTest.kt: change them on both sides only.
final class SyncProtocolTests: XCTestCase {
    private let first = "07000000" + "01" + "00b83869" + "2c01" + "0000ce43"
    private let second = "02010000" + "04" + "68b93869" + "0000" + "00008f42"
    private let records = [
        HealthRecord(id: 7, type: .steps, start: 1_765_324_800, duration: 300, value: 412),
        HealthRecord(id: 258, type: .heartRate, start: 1_765_325_160, duration: 0, value: 71.5)
    ]

    func testRecordsFrame() {
        let frame = bytes("0102" + first + second)
        XCTAssertEqual(SyncProtocol.parseFrame(frame), .records(records))
        XCTAssertEqual(SyncProtocol.encode(records), bytes(first + second))
        XCTAssertNil(SyncProtocol.parseFrame(frame.dropLast()))
        XCTAssertNil(SyncProtocol.parseFrame(Data()))
    }

    func testUnknownKindsAreSkipped() {
        let newer = "07000000" + "63" + "00b83869" + "2c01" + "0000ce43"
        XCTAssertEqual(SyncProtocol.parseFrame(bytes("0102" + newer + second)), .records([records[1]]))
    }

    func testStatus() {
        XCTAssertEqual(
            SyncProtocol.parseStatus(bytes("01" + "0807060504030201" + "02010000" + "07000000" + "55" + "17")),
            SyncProtocol.Status(
                storeId: 0x0102030405060708, newestId: 258, ackedId: 7, battery: 85, isCharging: true,
                isOnWrist: true, isBatterySaverOn: false, isRecording: true
            )
        )
        let unknown = SyncProtocol.parseStatus(bytes("01" + "0100000000000000" + "0000000000000000" + "ff00"))
        XCTAssertNotNil(unknown)
        XCTAssertNil(unknown?.battery)
        XCTAssertNil(unknown?.isOnWrist)
        XCTAssertNil(SyncProtocol.parseStatus(bytes("02" + String(repeating: "00", count: 18))))
    }

    func testEndAndCommands() {
        XCTAssertEqual(SyncProtocol.parseFrame(bytes("0202010000")), .end(258))
        XCTAssertEqual(SyncProtocol.readAfter(258), bytes("0102010000"))
        XCTAssertEqual(SyncProtocol.acknowledge(.max), bytes("02ffffffff"))
    }
}

final class HealthArchiveTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 1_765_330_000)
    private let file = FileManager.default.temporaryDirectory.appending(path: "\(UUID()).bin")

    override func tearDown() { try? FileManager.default.removeItem(at: file) }

    private func record(
        _ id: UInt32, _ type: HealthType = .steps, at offset: Double, duration: UInt16 = 60, value: Float = 10
    ) -> HealthRecord {
        HealthRecord(
            id: id, type: type, start: UInt32(now.timeIntervalSince1970 + offset), duration: duration, value: value
        )
    }

    func testSurvivesARestartWithoutDuplicates() {
        var archive = HealthArchive(file: file)
        archive.use(storeId: .max)
        XCTAssertTrue(archive.add([record(1, at: -600), record(2, at: -300)], upTo: 2, now: now))
        // The acknowledgement got lost: the watch sends the second one again
        XCTAssertTrue(archive.add([record(2, at: -300), record(3, at: -60)], upTo: 3, now: now))
        let restored = HealthArchive(file: file)
        XCTAssertEqual(restored.records.map(\.id), [1, 2, 3])
        XCTAssertEqual(restored.lastId, 3)
        XCTAssertEqual(restored.storeId, .max)
    }

    func testAnInterruptedSaveIsIgnored() throws {
        var archive = HealthArchive(file: file)
        archive.use(storeId: 1)
        XCTAssertTrue(archive.add([record(1, at: -600)], upTo: 1, now: now))
        // The records were written, but not yet that they are complete
        let handle = try FileHandle(forUpdating: file)
        try handle.seekToEnd()
        try handle.write(contentsOf: SyncProtocol.encode([record(2, at: -300)]) + Data([1, 2, 3]))
        try handle.close()
        var restored = HealthArchive(file: file)
        XCTAssertEqual(restored.records.map(\.id), [1])
        XCTAssertTrue(restored.add([record(2, at: -300), record(3, .sleep, at: -200)], upTo: 3, now: now))
        XCTAssertTrue(restored.add([record(4, at: -100)], upTo: 4, now: now))
        let again = HealthArchive(file: file)
        XCTAssertEqual(again.records.map(\.id), [1, 2, 3, 4])
        XCTAssertEqual(again.byType[.steps]?.map(\.id), [1, 2, 4])
    }

    func testOldRecordsLeaveTheFile() {
        var archive = HealthArchive(file: file)
        XCTAssertTrue(archive.add([record(1, at: -60), record(2, at: -30)], upTo: 2, now: now))
        let later = now.addingTimeInterval(32 * 86_400)
        XCTAssertTrue(archive.add([record(3, at: 32 * 86_400 - 60)], upTo: 3, now: later))
        XCTAssertEqual(archive.records.map(\.id), [3])
        XCTAssertEqual(HealthArchive(file: file).records.map(\.id), [3])
    }

    func testTrends() throws {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        let midnight = calendar.startOfDay(for: now).timeIntervalSince(now)
        var records: [HealthRecord] = []
        func add(_ type: HealthType, _ offset: Double, _ value: Float) {
            records.append(record(UInt32(records.count + 1), type, at: offset, duration: 0, value: value))
        }
        for day in (1...14).reversed() {
            let noon = midnight - Double(day) * 86_400 + 43_200
            add(.steps, noon, day <= 7 ? 9000 : 6000)
            // Readings of 50, 51, … 69 BPM
            for index in 0..<20 { add(.heartRate, noon + Double(index) * 60, 50 + Float(index)) }
        }
        var archive = HealthArchive(file: nil)
        XCTAssertTrue(archive.add(records, upTo: UInt32(records.count), now: now))
        XCTAssertEqual(archive.weeklyAverage(.steps, ago: 1, now: now, calendar: calendar), 9000)
        XCTAssertEqual(archive.weeklyAverage(.steps, ago: 8, now: now, calendar: calendar), 6000)
        XCTAssertNil(archive.weeklyAverage(.floors, ago: 1, now: now, calendar: calendar))
        // The lowest tenth of twenty is 50 and 51
        XCTAssertEqual(try XCTUnwrap(archive.restingHeartRate(days: 7, now: now, calendar: calendar)), 50.5, accuracy: 0.01)
        XCTAssertNil(archive.restingHeartRate(days: 1, now: now, calendar: calendar))
    }

    func testForgetsAfterThirtyDaysAndWithANewDatabase() {
        var archive = HealthArchive(file: nil)
        archive.use(storeId: 1)
        XCTAssertTrue(archive.add([record(1, at: -31 * 86_400), record(2, at: -60)], upTo: 2, now: now))
        XCTAssertEqual(archive.records.map(\.id), [2])
        archive.use(storeId: 2)
        XCTAssertEqual(archive.lastId, 0)
        XCTAssertTrue(archive.records.isEmpty)
    }

    func testDaysAndNights() {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "UTC")!
        let midnight = calendar.startOfDay(for: now).timeIntervalSince(now)
        var archive = HealthArchive(file: nil)
        let records = [
            record(1, at: midnight - 60, value: 100),
            record(2, at: midnight + 60, value: 5),
            record(3, .sleep, at: midnight - 3600, duration: 7 * 3600, value: 1),
            record(4, .heartRate, at: midnight + 120, value: 60),
            record(5, .heartRate, at: midnight + 240, value: 90)
        ]
        XCTAssertTrue(archive.add(records, upTo: 5, now: now))
        XCTAssertEqual(archive.today(.steps, now: now, calendar: calendar), 5)
        XCTAssertEqual(archive.today(.sleep, now: now, calendar: calendar), 7)
        XCTAssertEqual(archive.today(.heartRate, now: now, calendar: calendar), 90)
        XCTAssertNil(archive.today(.floors, now: now, calendar: calendar))
        XCTAssertEqual(archive.daily(.steps, days: 7, now: now, calendar: calendar).map(\.high), [100, 5])
        let hours = archive.hourly(.heartRate, on: now, calendar: calendar)
        XCTAssertEqual(hours.map(\.low), [60])
        XCTAssertEqual(hours.map(\.high), [90])
    }
}

@MainActor
final class HealthExporterTests: XCTestCase {
    func testWatchSleepSurvivesRetryAndLatePermission() throws {
        // Same 8-hour manual session and 30-minute motion estimate as HealthProtocolTest.kt.
        let frame = bytes("0102" + "070000000500b83869807000000040" + "080000000500493969080700004040")
        guard case .records(let records) = SyncProtocol.parseFrame(frame) else {
            return XCTFail("Expected sleep records")
        }
        XCTAssertEqual(records.map(\.duration), [28_800, 1_800])
        XCTAssertEqual(records.map(\.sleepSource), ["Manual", "Motion estimate"])
        let now = Date(timeIntervalSince1970: 1_765_370_000)
        var archive = HealthArchive(file: nil)
        archive.use(storeId: 42)
        XCTAssertTrue(archive.add(records, upTo: 8, now: now))
        XCTAssertTrue(archive.add(records, upTo: 8, now: now))
        XCTAssertEqual(archive.records.count, 2)
        XCTAssertTrue(HealthExporter.waiting(archive, allowed: [.steps], cursor: 0, sleepCursor: 0).isEmpty)
        let waiting = HealthExporter.waiting(archive, allowed: [.sleep], cursor: 20, sleepCursor: 0)
        XCTAssertEqual(waiting, records)
        XCTAssertTrue(HealthExporter.waiting(archive, allowed: [.sleep], cursor: 20, sleepCursor: 8).isEmpty)
        for record in waiting {
            let sample = try XCTUnwrap(HealthExporter.sample(record, storeId: 42, device: nil) as? HKCategorySample)
            XCTAssertEqual(sample.categoryType, HKCategoryType(.sleepAnalysis))
            XCTAssertEqual(sample.value, HKCategoryValueSleepAnalysis.asleepUnspecified.rawValue)
            XCTAssertEqual(sample.startDate, record.startDate)
            XCTAssertEqual(sample.endDate, record.endDate)
            XCTAssertEqual(sample.metadata?[HKMetadataKeySyncIdentifier] as? String, "watchbridge-42-\(record.id)")
            XCTAssertEqual(sample.metadata?[HKMetadataKeyWasUserEntered] as? Bool ?? false, record.id == 7)
        }
        let invalid = HealthRecord(id: 9, type: .sleep, start: 1_765_324_800, duration: 0, value: 1)
        XCTAssertNil(HealthExporter.sample(invalid, storeId: 42, device: nil))
    }

    private func sample(_ type: HealthType, _ value: Float) -> HKSample? {
        HealthExporter.sample(
            HealthRecord(id: 9, type: type, start: 1_765_324_800, duration: 300, value: value),
            storeId: 4, device: nil
        )
    }

    func testSamples() throws {
        let steps = try XCTUnwrap(sample(.steps, 412) as? HKQuantitySample)
        XCTAssertEqual(steps.quantity.doubleValue(for: .count()), 412)
        XCTAssertEqual(steps.endDate.timeIntervalSince(steps.startDate), 300)
        XCTAssertEqual(steps.metadata?[HKMetadataKeySyncIdentifier] as? String, "watchbridge-4-9")
        let heart = try XCTUnwrap(sample(.heartRate, 72) as? HKQuantitySample)
        XCTAssertEqual(heart.quantity.doubleValue(for: HKUnit(from: "count/min")), 72)
        XCTAssertTrue(sample(.sleep, 1) is HKCategorySample)
        XCTAssertNil(sample(.calories, 100))
    }
}

final class SigningTests: XCTestCase {
    func testAppAndWidgetPickTheSameGroup() {
        let shared = "group.com.watchbridge.companion.TEAM"
        let app = ["group.com.watchbridge.companion.TEAM.TEAM", shared]
        let widget = ["group.com.watchbridge.companion.TEAM.widget.TEAM", shared]
        XCTAssertEqual(Signing.candidates(app).first, shared)
        XCTAssertEqual(Signing.candidates(widget).first, shared)
        XCTAssertEqual(Signing.candidates([]), [Signing.declaredGroup])
    }

    func testReadsEntitlementsFromAProfile() {
        let plist = """
        <?xml version="1.0" encoding="UTF-8"?><plist version="1.0"><dict><key>Entitlements</key><dict>
        <key>com.apple.security.application-groups</key><array><string>group.x</string></array></dict></dict></plist>
        """
        let profile = bytes("3082ff00") + Data(plist.utf8) + bytes("00ff")
        let entitlements = Signing.entitlements(inProfile: profile)
        XCTAssertEqual(entitlements?["com.apple.security.application-groups"] as? [String], ["group.x"])
        XCTAssertNil(Signing.entitlements(inProfile: bytes("3082ff00")))
    }
}

/// The same bytes as SharingTest.kt.
final class SharingTests: XCTestCase {
    func testFileMessageRoundTrip() {
        let message = Sharing.fileMessage(name: "a.txt", type: "text/plain", data: Data("hi".utf8))
        XCTAssertEqual(message.first, UInt8(ascii: "F"))
        let file = Sharing.parseFile(message)
        XCTAssertEqual(file?.name, "a.txt")
        XCTAssertEqual(file?.type, "text/plain")
        XCTAssertEqual(file?.data, Data("hi".utf8))
    }

    func testReadsTheWatchsFormat() {
        // "F", header length 33 little-endian, {"name":"b.jpg","type":"image/jpeg"}, then 0xFF 0xD8
        let header = Data(#"{"name":"b.jpg","type":"image/jpeg"}"#.utf8)
        var message = Data("F".utf8)
        message.append(UInt8(header.count))
        message.append(0)
        message += header + Data([0xFF, 0xD8])
        let file = Sharing.parseFile(message)
        XCTAssertEqual(file?.name, "b.jpg")
        XCTAssertEqual(file?.data, Data([0xFF, 0xD8]))
    }
}

final class SpokenReminderTests: XCTestCase {
    func testWithoutADate() {
        let (title, due) = AgendaService.reminder(from: "remind me to buy milk")
        XCTAssertEqual(title, "Buy milk")
        XCTAssertNil(due)
    }

    func testWithADate() {
        let (title, due) = AgendaService.reminder(from: "Remind me to call Omar tomorrow at 5 pm")
        XCTAssertEqual(title, "Call Omar")
        let date = try! XCTUnwrap(due)
        XCTAssertTrue(Calendar.current.isDateInTomorrow(date))
        XCTAssertEqual(Calendar.current.component(.hour, from: date), 17)
    }
}

final class VerseTests: XCTestCase {
    func testReadsTheService() throws {
        let json = """
        {"code":200,"status":"OK","data":[{"number":6095,"text":"فَإِنَّ مَعَ ٱلْعُسْرِ يُسْرًا","edition":{"identifier":"quran-uthmani"},"surah":{"number":94,"englishName":"Ash-Sharh"},"numberInSurah":5},{"number":6095,"text":"For indeed, with hardship [will be] ease.","edition":{"identifier":"en.sahih"},"surah":{"number":94,"englishName":"Ash-Sharh"},"numberInSurah":5}]}
        """
        let verse = try XCTUnwrap(DailyVerse.parse(Data(json.utf8)))
        XCTAssertEqual(verse.english, "For indeed, with hardship [will be] ease.")
        XCTAssertEqual(verse.reference, "Ash-Sharh 94:5")
        XCTAssertFalse(verse.arabic.isEmpty)
    }

    func testEveryReferenceIsAVerse() {
        for reference in DailyVerse.references {
            let parts = reference.split(separator: ":").compactMap { Int($0) }
            XCTAssertEqual(parts.count, 2, reference)
            XCTAssertTrue((1...114).contains(parts[0]), reference)
        }
        XCTAssertEqual(Set(DailyVerse.references).count, DailyVerse.references.count)
    }

    @MainActor
    func testADifferentVerseTomorrow() {
        let today = Date.now, tomorrow = Calendar.current.date(byAdding: .day, value: 1, to: today)!
        XCTAssertNotEqual(DailyVerse.reference(for: today), DailyVerse.reference(for: tomorrow))
    }
}

final class PrayerTimesTests: XCTestCase {
    private var settings: FaithSettings {
        var settings = FaithSettings()
        settings.prayersOn = true
        settings.method = .dubai
        settings.latitude = 24.45
        settings.longitude = 54.38
        return settings
    }

    private var calendar: Calendar {
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(identifier: "Asia/Dubai")!
        return calendar
    }

    func testADayInOrder() throws {
        let noon = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 14, hour: 12)))
        let day = try XCTUnwrap(PrayerDay(on: noon, settings: settings, calendar: calendar))
        XCTAssertEqual(day.times.map(\.name), PrayerDay.Name.allCases)
        XCTAssertEqual(day.times.map(\.date), day.times.map(\.date).sorted())
        XCTAssertEqual(day.prayers.count, 5)
        // Abu Dhabi in December: Fajr a little after 5, Maghrib before 6
        XCTAssertEqual(calendar.component(.hour, from: day.times[0].date), 5)
        XCTAssertEqual(calendar.component(.hour, from: day.times[4].date), 17)
    }

    func testAfterIshaComesTomorrowsFajr() throws {
        let late = try XCTUnwrap(calendar.date(from: DateComponents(year: 2026, month: 12, day: 14, hour: 23)))
        let next = try XCTUnwrap(PrayerDay.next(after: late, settings: settings, calendar: calendar))
        XCTAssertEqual(next.name, .fajr)
        XCTAssertEqual(calendar.component(.day, from: next.date), 15)
    }

    func testNoTimesWithoutAPlace() {
        XCTAssertNil(PrayerDay(on: .now, settings: FaithSettings()))
    }

    func testOffUnlessTurnedOn() {
        let settings = FaithSettings()
        XCTAssertFalse(settings.verseOn)
        XCTAssertFalse(settings.prayersOn)
    }
}

final class ShortcutRunnerTests: XCTestCase {
    func testLinkKeepsTheNameWhole() throws {
        let url = try XCTUnwrap(ShortcutRunner.url(for: "Lights & Fan 50%"))
        let items = URLComponents(url: url, resolvingAgainstBaseURL: false)?.queryItems
        XCTAssertEqual(url.scheme, "shortcuts")
        XCTAssertEqual(url.host, "run-shortcut")
        XCTAssertEqual(items?.first { $0.name == "name" }?.value, "Lights & Fan 50%")
    }
}
