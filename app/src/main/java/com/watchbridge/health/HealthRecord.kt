package com.watchbridge.health

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** What a record measures. The codes are part of the sync protocol: never renumber them. */
enum class HealthType(val code: Int) {
    /** Steps taken during the interval. */
    STEPS(1),
    /** Metres walked or run during the interval. */
    DISTANCE(2),
    /** Floors climbed during the interval. */
    FLOORS(3),
    /** Heart rate in beats per minute, at [HealthRecord.start]. */
    HEART_RATE(4),
    /** Asleep for the whole interval. Value is the SleepSource code (legacy value 1). */
    SLEEP(5),
    /** All kilocalories burned during the interval, including those burned at rest. */
    CALORIES(6);

    companion object {
        fun of(code: Int): HealthType? = entries.find { it.code == code }
    }
}

/** One measurement. Times are seconds since 1970; [id] is 0 until it's stored. */
data class HealthRecord(
    val type: HealthType,
    val start: Long,
    val end: Long,
    val value: Double,
    val id: Long = 0
)

/** The watch's own state, sent along with every sync status. */
data class WatchState(
    val battery: Int? = null,
    val charging: Boolean = false,
    /** Null when the watch can't tell. */
    val onWrist: Boolean? = null,
    val batterySaver: Boolean = false,
    val recording: Boolean = false
)

/**
 * The wire format between the watch and the iPhone app (little-endian). Must match
 * SyncProtocol.swift; both sides are tested against the same example bytes.
 */
object HealthProtocol {
    const val VERSION = 1

    /** id u32, type u8, start u32, duration u16, value f32 */
    const val RECORD_SIZE = 15
    const val FRAME_HEADER_SIZE = 2

    /** Longest interval one record can carry. */
    const val MAX_DURATION_S = 0xFFFFL

    private const val BATTERY_UNKNOWN = 0xFF
    private const val FLAG_CHARGING = 1
    private const val FLAG_WRIST_KNOWN = 2
    private const val FLAG_ON_WRIST = 4
    private const val FLAG_BATTERY_SAVER = 8
    private const val FLAG_RECORDING = 16

    // iPhone -> watch
    const val COMMAND_READ_AFTER = 1
    const val COMMAND_ACK = 2

    // watch -> iPhone
    const val FRAME_RECORDS = 1
    const val FRAME_END = 2

    sealed interface Command {
        /** Send everything stored after this id. */
        data class ReadAfter(val id: Long) : Command
        /** Everything up to this id is safely on the iPhone. */
        data class Ack(val id: Long) : Command
    }

    fun parseCommand(bytes: ByteArray): Command? {
        if (bytes.size != 5) return null
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val code = buffer.get().toInt()
        val id = buffer.int.toLong() and 0xFFFFFFFFL
        return when (code) {
            COMMAND_READ_AFTER -> Command.ReadAfter(id)
            COMMAND_ACK -> Command.Ack(id)
            else -> null
        }
    }

    /**
     * version u8, store id u64, newest record id u32, acknowledged id u32, battery u8, flags u8.
     * 19 bytes: fits one notification even on a connection with the smallest packet size.
     */
    fun status(storeId: Long, newestId: Long, ackedId: Long, watch: WatchState): ByteArray {
        var flags = 0
        if (watch.charging) flags = flags or FLAG_CHARGING
        if (watch.onWrist != null) flags = flags or FLAG_WRIST_KNOWN
        if (watch.onWrist == true) flags = flags or FLAG_ON_WRIST
        if (watch.batterySaver) flags = flags or FLAG_BATTERY_SAVER
        if (watch.recording) flags = flags or FLAG_RECORDING
        return ByteBuffer.allocate(19).order(ByteOrder.LITTLE_ENDIAN)
            .put(VERSION.toByte())
            .putLong(storeId)
            .putInt(newestId.toInt())
            .putInt(ackedId.toInt())
            .put((watch.battery ?: BATTERY_UNKNOWN).toByte())
            .put(flags.toByte())
            .array()
    }

    fun recordsPerFrame(payloadSize: Int): Int =
        ((payloadSize - FRAME_HEADER_SIZE) / RECORD_SIZE).coerceIn(1, 255)

    fun recordsFrame(records: List<HealthRecord>): ByteArray {
        val buffer = ByteBuffer.allocate(FRAME_HEADER_SIZE + records.size * RECORD_SIZE)
            .order(ByteOrder.LITTLE_ENDIAN)
            .put(FRAME_RECORDS.toByte())
            .put(records.size.toByte())
        for (record in records) {
            buffer.putInt(record.id.toInt())
                .put(record.type.code.toByte())
                .putInt(record.start.toInt())
                .putShort((record.end - record.start).coerceIn(0, MAX_DURATION_S).toInt().toShort())
                .putFloat(record.value.toFloat())
        }
        return buffer.array()
    }

    /** Everything asked for was sent; [lastId] is the last id that was. */
    fun endFrame(lastId: Long): ByteArray =
        ByteBuffer.allocate(5).order(ByteOrder.LITTLE_ENDIAN)
            .put(FRAME_END.toByte())
            .putInt(lastId.toInt())
            .array()

    /** Standard Bluetooth Heart Rate Measurement: 8-bit value, skin contact detected. */
    fun heartRateMeasurement(bpm: Double): ByteArray =
        byteArrayOf(0x06, bpm.toInt().coerceIn(0, 255).toByte())
}

/** Thins out raw sensor data, so the watch stores and sends minutes instead of seconds. */
object HealthThinning {
    const val BUCKET_S = 300L
    const val HEART_RATE_SPACING_S = 60L

    /** Adds up intervals of the same type that start in the same five minutes. */
    fun mergeIntervals(records: List<HealthRecord>): List<HealthRecord> =
        records.filter { it.value > 0 && it.end >= it.start }
            .groupBy { it.type to it.start / BUCKET_S }
            .map { (key, group) ->
                HealthRecord(
                    type = key.first,
                    start = group.minOf { it.start },
                    end = group.maxOf { it.end },
                    value = group.sumOf { it.value }
                )
            }
            .sortedBy { it.start }

    /** At most one heart rate per minute, continuing from the last one kept. */
    fun spaceHeartRates(records: List<HealthRecord>, lastKept: Long): List<HealthRecord> {
        var last = lastKept
        return records.filter { it.value > 0 }.sortedBy { it.start }.filter { record ->
            (record.start - last >= HEART_RATE_SPACING_S).also { if (it) last = record.start }
        }
    }
}
