import CoreLocation
import Foundation
import HealthKit

/// Saves the watch's records to Apple Health.
@MainActor
final class HealthExporter: ObservableObject {
    enum State: Equatable {
        case off, on
        /// This copy of the app was signed without Apple Health, or the device has none.
        case unavailable
        case failed(String)
    }

    @Published private(set) var state: State
    private let store = HKHealthStore()
    private let defaults = UserDefaults.standard
    private var isExporting = false
    private var pending: (archive: HealthArchive, watch: String?)?
    @Published private(set) var sleepAllowed = false

    private static let enabledKey = "healthEnabled"
    private static let cursorKey = "healthCursor"
    private static let sleepCursorKey = "healthSleepCursor"
    private static let batchSize = 500

    init() {
        if !HKHealthStore.isHealthDataAvailable() || !Signing.allowsHealthKit {
            state = .unavailable
        } else {
            state = defaults.bool(forKey: Self.enabledKey) ? .on : .off
            sleepAllowed = store.authorizationStatus(for: HKCategoryType(.sleepAnalysis)) == .sharingAuthorized
        }
    }

    private static let types: [HealthType: HKSampleType] = [
        .steps: HKQuantityType(.stepCount),
        .distance: HKQuantityType(.distanceWalkingRunning),
        .floors: HKQuantityType(.flightsClimbed),
        .heartRate: HKQuantityType(.heartRate),
        .sleep: HKCategoryType(.sleepAnalysis)
    ]

    /// What Galaxios Health measures with Samsung's sensors.
    private static let readings: Set<HKSampleType> = [
        HKQuantityType(.oxygenSaturation), HKQuantityType(.heartRateVariabilitySDNN),
        HKQuantityType(.bodyFatPercentage), HKQuantityType(.leanBodyMass), HKCategoryType(.mindfulSession)
    ]

    private static let shared = Set(types.values).union([HKWorkoutType.workoutType(), HKSeriesType.workoutRoute()])
        .union(readings)

    /// Height, weight, sex and age: the watch needs them for body composition.
    private static let read: Set<HKObjectType> = [
        HKQuantityType(.height), HKQuantityType(.bodyMass),
        HKCharacteristicType(.biologicalSex), HKCharacteristicType(.dateOfBirth)
    ]

    /// Turned on by a version that didn't know workouts or Samsung's sensors yet.
    var shouldAskAgain: Bool {
        state != .off && state != .unavailable
            && (store.authorizationStatus(for: HKWorkoutType.workoutType()) == .notDetermined
                || store.authorizationStatus(for: HKQuantityType(.oxygenSaturation)) == .notDetermined
                || store.authorizationStatus(for: HKCategoryType(.mindfulSession)) == .notDetermined
                || store.authorizationStatus(for: HKCategoryType(.sleepAnalysis)) == .notDetermined)
    }

    func turnOn() async {
        do {
            try await store.requestAuthorization(toShare: Self.shared, read: Self.read)
            defaults.set(true, forKey: Self.enabledKey)
            state = .on
        } catch {
            state = .failed(error.localizedDescription)
        }
    }

    func turnOff() {
        defaults.set(false, forKey: Self.enabledKey)
        pending = nil
        state = .off
    }

    /// Saves what hasn't been saved yet. Harmless to repeat: every sample carries a sync
    /// identifier, so Health never ends up with one twice.
    func export(_ archive: HealthArchive, watch: String?) async {
        guard defaults.bool(forKey: Self.enabledKey), state != .unavailable else { return }
        // A Bluetooth batch can land while HealthKit is saving the previous one.
        // The newest archive includes all earlier batches from this watch.
        pending = (archive, watch)
        guard !isExporting else { return }
        isExporting = true
        defer { isExporting = false }
        while let next = pending {
            pending = nil
            await saveRecords(next.archive, watch: next.watch)
        }
    }

    /// A step export must never mark a night as saved when Sleep access was off.
    static func waiting(
        _ archive: HealthArchive, allowed: Set<HealthType>, cursor: UInt32, sleepCursor: UInt32
    ) -> [HealthRecord] {
        archive.records.filter {
            allowed.contains($0.type) && $0.id > ($0.type == .sleep ? sleepCursor : cursor)
        }
    }

    private func saveRecords(_ archive: HealthArchive, watch: String?) async {
        let device = HKDevice(
            name: "Galaxy Watch", manufacturer: "Samsung", model: watch, hardwareVersion: nil,
            firmwareVersion: nil, softwareVersion: nil, localIdentifier: nil, udiDeviceIdentifier: nil
        )
        let allowed = Set(Self.types.filter { store.authorizationStatus(for: $0.value) == .sharingAuthorized }.keys)
        sleepAllowed = allowed.contains(.sleep)
        guard !allowed.isEmpty else {
            state = .failed("Allow Galaxios in Health › your picture › Apps.")
            return
        }
        // "store/id", so a reinstalled watch app starts from the beginning
        func cursor(_ key: String) -> UInt32 {
            let saved = defaults.string(forKey: key)?.split(separator: "/") ?? []
            return saved.first.map(String.init) == String(archive.storeId) ? UInt32(saved.last ?? "") ?? 0 : 0
        }
        let waiting = Self.waiting(
            archive, allowed: allowed, cursor: cursor(Self.cursorKey), sleepCursor: cursor(Self.sleepCursorKey)
        )
        do {
            for start in stride(from: 0, to: waiting.count, by: Self.batchSize) {
                guard defaults.bool(forKey: Self.enabledKey) else { return }
                let batch = waiting[start..<min(start + Self.batchSize, waiting.count)]
                let stages = defaults.bool(forKey: "exportExperimentalSleepStages")
                let samples = batch.flatMap {
                    Self.samples($0, archive: archive, device: device, estimateStages: stages)
                }
                if !samples.isEmpty { try await store.save(samples) }
                if let last = batch.last(where: { $0.type != .sleep }) {
                    defaults.set("\(archive.storeId)/\(last.id)", forKey: Self.cursorKey)
                }
                if let sleep = batch.last(where: { $0.type == .sleep }) {
                    defaults.set("\(archive.storeId)/\(sleep.id)", forKey: Self.sleepCursorKey)
                }
            }
            if defaults.bool(forKey: Self.enabledKey) { state = .on }
        } catch {
            if defaults.bool(forKey: Self.enabledKey) { state = .failed(error.localizedDescription) }
        }
    }

    /// Saves a workout with its route; true when it's there. The steps, distance and heart rate
    /// of that time come with the other records, so they aren't added again.
    /// A measurement from Galaxios Health. Returns true when Health has it, or doesn't want it.
    func save(reading: WatchReading, watch: String?) async -> Bool {
        guard defaults.bool(forKey: Self.enabledKey), state != .unavailable else { return true }
        let device = HKDevice(
            name: "Galaxy Watch", manufacturer: "Samsung", model: watch, hardwareVersion: nil,
            firmwareVersion: nil, softwareVersion: nil, localIdentifier: nil, udiDeviceIdentifier: nil
        )
        func sample(
            _ type: HKQuantityTypeIdentifier, _ unit: HKUnit, _ value: Double?, at: Date? = nil, part: String = ""
        ) -> HKSample? {
            let quantityType = HKQuantityType(type)
            guard let value, store.authorizationStatus(for: quantityType) == .sharingAuthorized else { return nil }
            return HKQuantitySample(
                type: quantityType, quantity: HKQuantity(unit: unit, doubleValue: value),
                start: at ?? reading.date, end: at ?? reading.date, device: device,
                metadata: [HKMetadataKeySyncIdentifier: "watchbridge-\(reading.id)\(part)-\(type.rawValue)", HKMetadataKeySyncVersion: 1]
            )
        }
        func mindful() -> HKSample? {
            let type = HKCategoryType(.mindfulSession)
            guard store.authorizationStatus(for: type) == .sharingAuthorized else { return nil }
            let start = reading.value("start").map { Date(timeIntervalSince1970: $0) }
                ?? reading.date.addingTimeInterval(-60 * (reading.value("minutes") ?? 1))
            return HKCategorySample(
                type: type, value: HKCategoryValue.notApplicable.rawValue, start: start, end: reading.date, device: device,
                metadata: [HKMetadataKeySyncIdentifier: "watchbridge-\(reading.id)", HKMetadataKeySyncVersion: 1]
            )
        }
        let bpm = HKUnit.count().unitDivided(by: .minute())
        let samples: [HKSample?] = switch reading.kind {
        case .heart: [sample(.heartRate, bpm, reading.value("hr"))]
        case .oxygen: [sample(.oxygenSaturation, .percent(), reading.value("spo2").map { $0 / 100 }),
                       sample(.heartRate, bpm, reading.value("hr"))]
        case .hrv: [sample(.heartRateVariabilitySDNN, .secondUnit(with: .milli), reading.value("sdnn")),
                    sample(.heartRate, bpm, reading.value("hr"))]
        case .body: [sample(.bodyFatPercentage, .percent(), reading.value("fat").map { $0 / 100 }),
                     sample(.leanBodyMass, .gramUnit(with: .kilo), reading.value("lean"))]
        case .breathe: [mindful(), sample(.heartRate, bpm, reading.value("hr"))]
        // Every five still minutes of the night, as Apple Watch does it
        case .night: (reading.windows ?? []).map { window in
            window.count >= 2
                ? sample(.heartRateVariabilitySDNN, .secondUnit(with: .milli), window[1],
                         at: Date(timeIntervalSince1970: window[0]), part: "-\(Int(window[0]))")
                : nil
        }
        case .ecg: [sample(.heartRate, bpm, reading.value("hr"))]
        // Apple Health has no place for skin temperature or sweat loss: they stay in Galaxios
        case .skin, .sweat: []
        }
        let ready = samples.compactMap { $0 }
        guard !ready.isEmpty else { return true }
        do {
            try await store.save(ready)
            return true
        } catch {
            return false
        }
    }

    /// For body composition on the watch, from what Health knows.
    func profile() async -> [String: Any]? {
        guard defaults.bool(forKey: Self.enabledKey), state != .unavailable else { return nil }
        func latest(_ type: HKQuantityTypeIdentifier, _ unit: HKUnit) async -> Double? {
            let descriptor = HKSampleQueryDescriptor(
                predicates: [.quantitySample(type: HKQuantityType(type))],
                sortDescriptors: [SortDescriptor(\.endDate, order: .reverse)], limit: 1
            )
            return try? await descriptor.result(for: store).first?.quantity.doubleValue(for: unit)
        }
        guard let height = await latest(.height, .meterUnit(with: .centi)),
              let weight = await latest(.bodyMass, .gramUnit(with: .kilo)) else { return nil }
        var profile: [String: Any] = ["h": height, "w": weight]
        if let sex = try? store.biologicalSex().biologicalSex, sex == .male || sex == .female {
            profile["male"] = sex == .male
        }
        if let birth = try? store.dateOfBirthComponents(), let date = Calendar.current.date(from: birth),
           let age = Calendar.current.dateComponents([.year], from: date, to: .now).year {
            profile["age"] = age
        }
        return profile
    }

    func save(_ workout: Workout, name: String, watch: String?) async -> Bool {
        guard defaults.bool(forKey: Self.enabledKey), state != .unavailable,
              store.authorizationStatus(for: HKWorkoutType.workoutType()) == .sharingAuthorized else { return false }
        let device = HKDevice(
            name: "Galaxy Watch", manufacturer: "Samsung", model: watch, hardwareVersion: nil,
            firmwareVersion: nil, softwareVersion: nil, localIdentifier: nil, udiDeviceIdentifier: nil
        )
        // The watch's calories include those burned at rest, which Health would count as active
        let saved = HKWorkout(
            activityType: workout.sport.healthType, start: workout.startDate, end: workout.endDate,
            duration: TimeInterval(workout.active), totalEnergyBurned: nil,
            totalDistance: workout.distance > 0 ? HKQuantity(unit: .meter(), doubleValue: workout.distance) : nil,
            device: device,
            metadata: [
                HKMetadataKeySyncIdentifier: "watchbridge-workout-\(workout.id)", HKMetadataKeySyncVersion: 1,
                HKMetadataKeyIndoorWorkout: workout.sport.isIndoor, HKMetadataKeyWorkoutBrandName: name
            ]
        )
        do {
            try await store.save(saved)
        } catch { return false }
        guard workout.hasRoute, store.authorizationStatus(for: HKSeriesType.workoutRoute()) == .sharingAuthorized
        else { return true }
        let locations = workout.points.compactMap { point -> CLLocation? in
            guard let coordinate = point.coordinate else { return nil }
            return CLLocation(
                coordinate: coordinate, altitude: point.altitude ?? 0, horizontalAccuracy: 8,
                verticalAccuracy: point.altitude == nil ? -1 : 5,
                timestamp: workout.startDate.addingTimeInterval(TimeInterval(point.time))
            )
        }
        let route = HKWorkoutRouteBuilder(healthStore: store, device: device)
        // Without the route the workout is still worth keeping
        try? await route.insertRouteData(locations)
        _ = try? await route.finishRoute(with: saved, metadata: nil)
        return true
    }

    static func samples(
        _ record: HealthRecord, archive: HealthArchive, device: HKDevice?, estimateStages: Bool
    ) -> [HKSample] {
        guard let original = sample(record, storeId: archive.storeId, device: device) else { return [] }
        guard estimateStages, record.type == .sleep,
              let estimate = SleepEstimate.calculate(
                record, heart: archive.byType[.heartRate] ?? [], steps: archive.byType[.steps] ?? []
              ), estimate.deep + estimate.rem > 0 else { return [original] }

        // Partition the interval, including trailing seconds. Never also emit the whole night.
        var phases = estimate.minutes
        if record.duration % 60 != 0 { phases.append(.unknown) }
        var result: [HKSample] = []
        var first = 0
        for end in 1...phases.count {
            if end < phases.count && phases[end] == phases[first] { continue }
            let stage: HKCategoryValueSleepAnalysis
            switch phases[first] {
            case .rem: stage = .asleepREM
            case .deep: stage = .asleepDeep
            case .unknown: stage = .asleepUnspecified
            }
            var metadata = original.metadata ?? [:]
            metadata[HKMetadataKeySyncIdentifier] = "watchbridge-\(archive.storeId)-\(record.id)-segment-\(first)"
            metadata["com.watchbridge.sleep.method"] = "Experimental BPM and steps estimate v1"
            result.append(HKCategorySample(
                type: HKCategoryType(.sleepAnalysis), value: stage.rawValue,
                start: record.startDate.addingTimeInterval(Double(first * 60)),
                end: min(record.endDate, record.startDate.addingTimeInterval(Double(end * 60))),
                device: device, metadata: metadata
            ))
            first = end
        }
        return result
    }

    static func sample(_ record: HealthRecord, storeId: UInt64, device: HKDevice?) -> HKSample? {
        let metadata: [String: Any] = [
            HKMetadataKeySyncIdentifier: "watchbridge-\(storeId)-\(record.id)",
            HKMetadataKeySyncVersion: 1
        ]
        func quantity(_ type: HKQuantityTypeIdentifier, _ unit: HKUnit, _ value: Double) -> HKSample {
            HKQuantitySample(
                type: HKQuantityType(type), quantity: HKQuantity(unit: unit, doubleValue: value),
                start: record.startDate, end: record.endDate, device: device, metadata: metadata
            )
        }
        let value = Double(record.value)
        switch record.type {
        case .steps: return quantity(.stepCount, .count(), value.rounded())
        case .distance: return quantity(.distanceWalkingRunning, .meter(), value)
        case .floors: return quantity(.flightsClimbed, .count(), value.rounded())
        case .heartRate: return quantity(.heartRate, .count().unitDivided(by: .minute()), value)
        case .sleep:
            guard record.duration > 0 else { return nil }
            var sleepMetadata = metadata
            if record.isManualSleep { sleepMetadata[HKMetadataKeyWasUserEntered] = true }
            return HKCategorySample(
                type: HKCategoryType(.sleepAnalysis),
                value: HKCategoryValueSleepAnalysis.asleepUnspecified.rawValue,
                start: record.startDate, end: record.endDate, device: device, metadata: sleepMetadata
            )
        // Includes energy burned at rest, so it would be wrong as active energy
        case .calories: return nil
        }
    }
}
