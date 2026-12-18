package com.watchbridge.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The hex strings are shared with SyncProtocolTests.swift: change them on both sides only. */
class HealthProtocolTest {

    private fun hex(bytes: ByteArray) = bytes.joinToString("") { "%02x".format(it) }

    @Test
    fun recordsFrame() {
        val records = listOf(
            HealthRecord(HealthType.STEPS, 1_765_324_800, 1_765_325_100, 412.0, id = 7),
            HealthRecord(HealthType.HEART_RATE, 1_765_325_160, 1_765_325_160, 71.5, id = 258)
        )
        assertEquals(
            "0102" + "07000000" + "01" + "00b83869" + "2c01" + "0000ce43" +
                "02010000" + "04" + "68b93869" + "0000" + "00008f42",
            hex(HealthProtocol.recordsFrame(records))
        )
    }

    @Test
    fun manualAndMotionSleepMatchTheIPhone() {
        val records = listOf(
            HealthRecord(HealthType.SLEEP, 1_765_324_800, 1_765_353_600, SleepSource.MANUAL.code, id = 7),
            HealthRecord(HealthType.SLEEP, 1_765_361_920, 1_765_363_720, SleepSource.MOTION.code, id = 8)
        )
        assertEquals(
            "0102" + "070000000500b83869807000000040" + "080000000500493969080700004040",
            hex(HealthProtocol.recordsFrame(records))
        )
    }

    @Test
    fun longSleepFitsInOneRecord() {
        val frame = HealthProtocol.recordsFrame(
            listOf(HealthRecord(HealthType.SLEEP, 0, 10 * 3600, 1.0, id = 1))
        )
        assertEquals("a08c", hex(frame.copyOfRange(11, 13)))
    }

    @Test
    fun status() {
        assertEquals(
            "01" + "0807060504030201" + "02010000" + "07000000" + "55" + "17",
            hex(
                HealthProtocol.status(
                    0x0102030405060708, 258, 7,
                    WatchState(battery = 85, charging = true, onWrist = true, recording = true)
                )
            )
        )
        assertEquals("ff00", hex(HealthProtocol.status(1, 0, 0, WatchState()).copyOfRange(17, 19)))
        assertEquals(
            "640a",
            hex(
                HealthProtocol.status(1, 0, 0, WatchState(100, onWrist = false, batterySaver = true))
                    .copyOfRange(17, 19)
            )
        )
    }

    @Test
    fun endAndHeartRate() {
        assertEquals("0202010000", hex(HealthProtocol.endFrame(258)))
        assertEquals("0648", hex(HealthProtocol.heartRateMeasurement(72.4)))
    }

    @Test
    fun commands() {
        assertEquals(
            HealthProtocol.Command.ReadAfter(258),
            HealthProtocol.parseCommand(byteArrayOf(1, 2, 1, 0, 0))
        )
        assertEquals(
            HealthProtocol.Command.Ack(0xFFFFFFFF),
            HealthProtocol.parseCommand(byteArrayOf(2, -1, -1, -1, -1))
        )
        assertNull(HealthProtocol.parseCommand(byteArrayOf(9, 0, 0, 0, 0)))
        assertNull(HealthProtocol.parseCommand(byteArrayOf(1)))
    }

    @Test
    fun framesFitTheConnection() {
        assertEquals(1, HealthProtocol.recordsPerFrame(20))
        assertEquals(12, HealthProtocol.recordsPerFrame(182))
    }

    @Test
    fun mergesStepsIntoFiveMinutes() {
        val merged = HealthThinning.mergeIntervals(
            listOf(
                HealthRecord(HealthType.STEPS, 0, 60, 10.0),
                HealthRecord(HealthType.STEPS, 60, 120, 0.0),
                HealthRecord(HealthType.STEPS, 120, 180, 20.0),
                HealthRecord(HealthType.DISTANCE, 120, 180, 14.0),
                HealthRecord(HealthType.STEPS, 300, 360, 5.0)
            )
        )
        assertEquals(
            listOf(
                HealthRecord(HealthType.STEPS, 0, 180, 30.0),
                HealthRecord(HealthType.DISTANCE, 120, 180, 14.0),
                HealthRecord(HealthType.STEPS, 300, 360, 5.0)
            ),
            merged
        )
    }

    @Test
    fun keepsOneHeartRatePerMinute() {
        val samples = (100L..260L step 10).map { HealthRecord(HealthType.HEART_RATE, it, it, 70.0) }
        assertEquals(listOf(150L, 210L), HealthThinning.spaceHeartRates(samples, 90).map { it.start })
    }
}
