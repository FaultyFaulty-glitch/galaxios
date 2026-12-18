import HealthKit
import XCTest
@testable import Galaxios

@MainActor
final class SleepEstimateTests: XCTestCase {
    private let night = HealthRecord(id: 201, type: .sleep, start: 1_765_324_800, duration: 7215, value: 3)

    private func rates() -> [HealthRecord] {
        var result: [HealthRecord] = []
        for minute in 0..<120 {
            var bpm: Float = 65
            if minute < 15 { bpm = 57 }
            if minute >= 100 { bpm = minute.isMultiple(of: 2) ? 63 : 77 }
            result.append(HealthRecord(id: UInt32(minute + 1), type: .heartRate,
                                       start: night.start + UInt32(minute * 60), duration: 0, value: bpm))
        }
        return result
    }

    func testPartitionAndOptIn() throws {
        var archive = HealthArchive(file: nil)
        archive.use(storeId: 8)
        XCTAssertTrue(archive.add(rates(), upTo: 120, now: night.endDate))
        let off = HealthExporter.samples(night, archive: archive, device: nil, estimateStages: false)
        XCTAssertEqual(off.count, 1)
        XCTAssertEqual((off.first as? HKCategorySample)?.value, HKCategoryValueSleepAnalysis.asleepUnspecified.rawValue)
        func export() -> [HKCategorySample] {
            HealthExporter.samples(night, archive: archive, device: nil, estimateStages: true)
                .compactMap { $0 as? HKCategorySample }
        }
        let saved = export()
        let expected: [HKCategoryValueSleepAnalysis] = [.asleepDeep, .asleepUnspecified, .asleepREM, .asleepUnspecified]
        XCTAssertEqual(saved.map(\.value), expected.map(\.rawValue))
        XCTAssertEqual(saved.first?.startDate, night.startDate)
        XCTAssertEqual(saved.last?.endDate, night.endDate)
        for (a, b) in zip(saved, saved.dropFirst()) { XCTAssertEqual(a.endDate, b.startDate) }
        let ids = saved.compactMap { $0.metadata?[HKMetadataKeySyncIdentifier] as? String }
        XCTAssertEqual(Set(ids).count, saved.count)
        XCTAssertEqual(ids, export().compactMap { $0.metadata?[HKMetadataKeySyncIdentifier] as? String })
    }

    func testMissingDataAndMovement() {
        XCTAssertNil(SleepEstimate.calculate(night, heart: Array(rates().prefix(20)), steps: []))
        let walk = HealthRecord(id: 200, type: .steps, start: night.start, duration: 900, value: 20)
        let estimate = SleepEstimate.calculate(night, heart: rates(), steps: [walk])
        XCTAssertEqual(estimate?.deep, 0)
        XCTAssertEqual(estimate?.rem, 20)
    }
}
