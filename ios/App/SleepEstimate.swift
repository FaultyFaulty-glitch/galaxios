import Foundation
import SwiftUI

/// Exploratory pattern matching on minute-level BPM. No beat-to-beat HRV or EEG is available.
/// Recompute from the local archive so late Bluetooth batches can fill in missing minutes.
/// Estimates never create HealthRecords or HealthKit samples.
struct SleepEstimate {
    enum Phase { case unknown, rem, deep }
    let minutes: [Phase]
    var rem: Int { minutes.filter { $0 == .rem }.count }
    var deep: Int { minutes.filter { $0 == .deep }.count }

    static func calculate(_ sleep: HealthRecord, heart: [HealthRecord], steps: [HealthRecord]) -> Self? {
        let start = Int(sleep.start), count = Int(sleep.duration) / 60
        guard sleep.type == .sleep, count >= 90 else { return nil }
        var rates = [Int: Double]()
        for point in heart where point.type == .heartRate && (30...200).contains(point.value) {
            let offset = Int(point.start) - start
            if offset >= 0 && offset < count * 60 { rates[offset / 60] = Double(point.value) }
        }
        var moving = Set<Int>()
        for step in steps where step.type == .steps && step.value > 0 {
            let first = max(start, Int(step.start))
            let end = min(start + count * 60, max(step.end, Int(step.start) + 1))
            guard first < end else { continue }
            moving.formUnion(((first - start) / 60)...((end - start - 1) / 60))
        }
        let usable = rates.filter { !moving.contains($0.key) }
        guard usable.count * 3 >= count * 2 else { return nil }
        let sorted = usable.values.sorted()
        let baseline = sorted[sorted.count / 2]
        var result = Array(repeating: Phase.unknown, count: count)
        var previous = Phase.unknown
        // Require ten contiguous minutes of matching evidence. Thresholds are experimental,
        // and unclassified minutes must never be counted as light sleep.
        for i in stride(from: 0, through: count - 5, by: 5) {
            let window = (i..<(i + 5)).compactMap { usable[$0] }
            guard window.count == 5 else { previous = .unknown; continue }
            let mean = window.reduce(0, +) / 5
            let spread = window.map { ($0 - mean) * ($0 - mean) }.reduce(0, +) / 5
            var phase = Phase.unknown
            if mean <= baseline - 4 && spread <= 4 {
                phase = .deep
            } else if mean >= baseline + 2 && mean <= baseline + 15 && spread >= 16 && spread <= 100 {
                phase = .rem
            }
            if phase != .unknown && previous == phase {
                for minute in (i - 5)..<(i + 5) { result[minute] = phase }
            }
            previous = phase
        }
        return Self(minutes: result)
    }
}

struct SleepEstimateView: View {
    let session: HealthRecord
    let archive: HealthArchive

    var body: some View {
        VStack(alignment: .leading, spacing: 7) {
            Text("Experimental stage estimates").font(.caption.bold())
            if let estimate = SleepEstimate.calculate(
                session, heart: archive.byType[.heartRate] ?? [], steps: archive.byType[.steps] ?? []
            ) {
                Canvas { context, size in
                    let width = size.width / CGFloat(estimate.minutes.count)
                    for (index, phase) in estimate.minutes.enumerated() {
                        let rect = CGRect(x: CGFloat(index) * width, y: 0, width: width + 0.5, height: size.height)
                        let color: Color = phase == .rem ? .teal : (phase == .deep ? .indigo : .gray.opacity(0.25))
                        context.fill(Path(rect), with: .color(color))
                    }
                }
                .frame(height: 12).clipShape(Capsule()).accessibilityHidden(true)
                HStack {
                    Label("REM \(estimate.rem) min", systemImage: "circle.fill").foregroundStyle(.teal)
                    Spacer()
                    Label("Deep \(estimate.deep) min", systemImage: "circle.fill").foregroundStyle(.indigo)
                }
                .font(.caption.weight(.medium))
                Text("Unclassified · \(estimate.minutes.count - estimate.rem - estimate.deep) min")
                    .font(.caption).foregroundStyle(.secondary)
            } else {
                Text("Needs at least 90 minutes of sleep and regular heart rate readings. Allow background heart rate on the watch.")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        .padding(.top, 6)
    }
}
