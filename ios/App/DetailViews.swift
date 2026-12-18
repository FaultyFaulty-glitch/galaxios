import Charts
import SwiftUI

/// One kind of data over a day, a week or a month.
struct MetricView: View {
    enum Period: String, CaseIterable, Identifiable {
        case day = "D", week = "W", month = "M"
        var id: Self { self }
    }

    @EnvironmentObject private var link: WatchLink
    @EnvironmentObject private var companion: Companion
    @AppStorage("exportExperimentalSleepStages") private var exportStages = false
    @State private var period: Period
    /// Where the finger is on the chart.
    @State private var touched: Date?
    let metric: Metric

    init(metric: Metric) {
        self.metric = metric
        _period = State(initialValue: metric == .sleep ? .week : .day)
    }

    var body: some View {
        let values = values
        let shown = touched.flatMap { touched in values.last { $0.date <= touched && touched < end(of: $0) } }
        List {
            Section {
                VStack(alignment: .leading, spacing: 16) {
                    Picker("Period", selection: $period) {
                        // A night is one block: hours of one day say nothing about it
                        ForEach(Period.allCases.filter { metric != .sleep || $0 != .day }) { Text($0.rawValue) }
                    }
                    .pickerStyle(.segmented)
                    VStack(alignment: .leading, spacing: 0) {
                        Text(shown.map(title) ?? summaryTitle).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                        HStack(alignment: .firstTextBaseline, spacing: 4) {
                            Text(shown.map { summary([$0], isOne: true) } ?? summary(values))
                                .font(.system(.largeTitle, design: .rounded, weight: .semibold))
                            Text(metric.unit).font(.headline).foregroundStyle(.secondary)
                        }
                    }
                    chart(values).frame(height: 240)
                }
                .padding(.vertical, 8)
            } footer: {
                if metric == .energy {
                    Text("Everything you burned, including at rest. It isn't saved to Apple Health, which keeps active and resting energy apart.")
                } else if metric == .sleep {
                    Text("REM and deep sleep are experimental guesses from heart rate patterns and steps. They can be wrong, even when you are awake. Grey means unclassified.")
                }
            }
            if metric == .sleep {
                Section {
                    Toggle("Send estimated stages to Apple Health", isOn: $exportStages)
                } footer: {
                    Text("Requires Apple Health and Sleep write access. Health may display estimates like measured stages. Applies to future exports only. Previously saved nights stay unchanged.")
                }
                sleepSessions
            }
            trends
        }
        .navigationTitle(metric.title)
        .navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder private var sleepSessions: some View {
        let recent = (link.archive.byType[.sleep] ?? []).sorted { $0.end > $1.end }.prefix(7)
        Section("Recent sessions") {
            if recent.isEmpty {
                Text("Open Health on your watch to start a session or turn on Auto Sleep.")
                    .foregroundStyle(.secondary)
            }
            ForEach(recent, id: \.id) { record in
                let minutes = Int(record.duration) / 60
                VStack(alignment: .leading, spacing: 4) {
                    LabeledContent(record.sleepSource, value: "\(minutes / 60) h \(minutes % 60) min")
                    Text(record.startDate..<record.endDate, format: .interval.day().month().hour().minute())
                        .font(.footnote).foregroundStyle(.secondary)
                    SleepEstimateView(session: record, archive: link.archive)
                }
            }
        }
    }

    /// This week next to the one before. Today isn't over yet, so it doesn't count.
    @ViewBuilder private var trends: some View {
        let recent = link.archive.weeklyAverage(metric, ago: 1), before = link.archive.weeklyAverage(metric, ago: 8)
        if let recent {
            Section {
                LabeledContent(metric == .heartRate ? "Resting Rate, Last 7 Days" : "Last 7 Days", value: text(recent))
                if let before {
                    LabeledContent("7 Days Before", value: text(before))
                    if before > 0 {
                        let change = (recent - before) / before
                        LabeledContent("Change") {
                            let symbol = abs(change) < 0.005 ? "equal" : change > 0 ? "arrow.up" : "arrow.down"
                            Text("\(Image(systemName: symbol)) \(abs(change).formatted(.percent.precision(.fractionLength(0))))")
                        }
                    }
                }
                if metric == .steps {
                    let days = link.archive.daily(.steps, days: 7, ago: 1)
                    LabeledContent("Goal Reached", value: "\(days.filter { $0.high >= Double(companion.stepGoal) }.count) of 7 days")
                }
            } header: {
                Text("Trends")
            } footer: {
                Text(metric == .heartRate
                    ? "An estimate from each day's lowest readings. It isn't medical advice."
                    : "Daily averages, without today.")
            }
        }
    }

    private func text(_ value: Double) -> String { "\(metric.text(value)) \(metric.unit)" }

    private func end(of value: ChartValue) -> Date {
        Calendar.current.date(byAdding: period == .day ? .hour : .day, value: 1, to: value.date)!
    }

    private func title(_ value: ChartValue) -> String {
        period == .day
            ? value.date.formatted(.dateTime.hour()).uppercased()
            : value.date.formatted(.dateTime.weekday(.abbreviated).day().month(.abbreviated)).uppercased()
    }

    private var values: [ChartValue] {
        switch period {
        case .day: link.archive.hourly(metric, on: .now)
        case .week: link.archive.daily(metric, days: 7)
        case .month: link.archive.daily(metric, days: 30)
        }
    }

    private var summaryTitle: String {
        if metric == .heartRate { return "RANGE" }
        return period == .day ? "TOTAL" : "DAILY AVERAGE"
    }

    private func summary(_ values: [ChartValue], isOne: Bool = false) -> String {
        guard !values.isEmpty else { return "--" }
        if metric == .heartRate {
            let low = values.map(\.low).min()!, high = values.map(\.high).max()!
            return "\(metric.text(low))–\(metric.text(high))"
        }
        let total = values.reduce(0) { $0 + $1.high }
        return metric.text(period == .day || isOne ? total : total / Double(values.count))
    }

    /// The whole period, so empty hours and days show as gaps.
    private var domain: ClosedRange<Date> {
        let calendar = Calendar.current, today = calendar.startOfDay(for: .now)
        let end = calendar.date(byAdding: .day, value: 1, to: today)!
        let days = period == .day ? 0 : period == .week ? 6 : 29
        return calendar.date(byAdding: .day, value: -days, to: today)!...end
    }

    private func chart(_ values: [ChartValue]) -> some View {
        Chart {
            ForEach(values) { value in
                BarMark(
                    x: .value("Time", value.date, unit: period == .day ? .hour : .day),
                    // A single heart rate still needs some height to be seen
                    yStart: .value("Low", metric == .heartRate ? value.low - 1 : 0),
                    yEnd: .value("High", metric == .heartRate ? value.high + 1 : value.high),
                    width: .ratio(metric == .heartRate ? 0.45 : 0.7)
                )
                .foregroundStyle(metric.color.gradient)
                .clipShape(RoundedRectangle(cornerRadius: 4, style: .continuous))
            }
            if metric == .steps, period != .day {
                RuleMark(y: .value("Goal", companion.stepGoal))
                    .foregroundStyle(.secondary)
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [4, 4]))
            }
        }
        .chartXSelection(value: $touched)
        .chartXScale(domain: domain)
        .chartYScale(domain: .automatic(includesZero: metric != .heartRate))
        .chartXAxis {
            switch period {
            case .day:
                AxisMarks(values: .stride(by: .hour, count: 6)) {
                    AxisGridLine()
                    AxisValueLabel(format: .dateTime.hour())
                }
            case .week:
                AxisMarks(values: .stride(by: .day)) {
                    AxisGridLine()
                    AxisValueLabel(format: .dateTime.weekday(.abbreviated), centered: true)
                }
            case .month:
                AxisMarks(values: .stride(by: .day, count: 7)) {
                    AxisGridLine()
                    AxisValueLabel(format: .dateTime.day().month(.abbreviated))
                }
            }
        }
        .overlay {
            if values.isEmpty { Text("No Data").font(.headline).foregroundStyle(.secondary) }
        }
    }
}

/// Everything the watch says about itself.
struct WatchDetailsView: View {
    @EnvironmentObject private var link: WatchLink

    var body: some View {
        List {
            Section {
                VStack(spacing: 10) {
                    BatteryRing(battery: link.watch?.battery, isCharging: link.watch?.isCharging ?? false, lineWidth: 11)
                        .frame(width: 130, height: 130)
                    Text(link.watch?.battery.map { "\($0)%" } ?? "--")
                        .font(.system(.largeTitle, design: .rounded, weight: .semibold))
                    Text(link.link.text).font(.subheadline).foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                .padding(.vertical, 8)
            }
            .listRowBackground(Color.clear)

            Section("Status") {
                row("Charging", yesNo(link.watch?.isCharging))
                row("On Wrist", yesNo(link.watch?.isOnWrist))
                row("Power Saving", onOff(link.watch?.isBatterySaverOn))
                row("Recording Health", onOff(link.watch?.isRecording))
                row("Battery Temperature", link.details?.batteryC.map { "\(Int($0.rounded())) °C" })
                row("Last Update", link.watch.map { $0.updatedAt.formatted(.relative(presentation: .named)) })
            }
            Section {
                row("Model", link.details?.model)
                row("Android Version", link.details?.android)
                row("Galaxios Version", link.details?.app)
                row("Storage Available", storage)
                row("Last Restart", link.details?.uptimeS.map {
                    Date.now.addingTimeInterval(-Double($0)).formatted(.relative(presentation: .named))
                })
            } header: {
                Text("About")
            } footer: {
                if Signing.groupContainer == nil {
                    Text("This install can't share data with its widget, so the widget stays empty. Sign the app with a tool that supports App Groups, such as SideStore or AltStore.")
                }
            }
        }
        .navigationTitle(link.watch?.name ?? "Galaxy Watch")
        .navigationBarTitleDisplayMode(.inline)
        .refreshable { link.refresh() }
    }

    private var storage: String? {
        guard let free = link.details?.freeMB, let total = link.details?.totalMB else { return nil }
        func size(_ megabytes: Int) -> String {
            (Int64(megabytes) * 1_048_576).formatted(.byteCount(style: .file))
        }
        return "\(size(free)) of \(size(total))"
    }

    private func yesNo(_ value: Bool?) -> String? { value.map { $0 ? "Yes" : "No" } }
    private func onOff(_ value: Bool?) -> String? { value.map { $0 ? "On" : "Off" } }

    private func row(_ title: String, _ value: String?) -> some View {
        LabeledContent(title, value: value ?? "--")
    }
}
