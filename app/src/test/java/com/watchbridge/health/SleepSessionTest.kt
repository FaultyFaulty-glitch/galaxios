package com.watchbridge.health

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SleepSessionTest {
    private val start = 1_765_324_800L
    private val manual = SleepSource.MANUAL
    private val wear = SleepSource.WEAR_OS
    private val motion = SleepSource.MOTION

    @Test
    fun localWindowAllowsLateWakeUpsOnlyForAnExistingSession() {
        assertTrue(MotionSleep.inWindow(20, false))
        assertTrue(MotionSleep.inWindow(0, false))
        assertTrue(MotionSleep.inWindow(9, false))
        assertFalse(MotionSleep.inWindow(10, false))
        assertTrue(MotionSleep.inWindow(11, true))
        assertFalse(MotionSleep.inWindow(12, true))
        assertFalse(MotionSleep.inWindow(19, false))
    }

    @Test
    fun missingStaleAndFutureHeartRatesCannotSubstituteForWristContact() {
        val heart = HealthRecord(HealthType.HEART_RATE, start, start, 64.0)
        assertTrue(MotionSleep.recentHeartRate(start + 300, heart))
        assertFalse(MotionSleep.recentHeartRate(start + 601, heart))
        assertFalse(MotionSleep.recentHeartRate(start - 1, heart))
        assertFalse(MotionSleep.recentHeartRate(start, heart.copy(value = 0.0)))
        assertFalse(MotionSleep.recentHeartRate(start, null))
    }

    @Test
    fun restoredManualSessionIgnoresAutomationAndCannotBeSavedTwice() {
        val open = SleepState().begin(start, manual)
        val restored = SleepState(open.session, open.closedThrough)
        assertEquals(open, restored.begin(start + 100, wear))
        assertEquals(open to null, restored.close(start + 1200, motion))
        val end = start + 8 * 3600
        val (closed, record) = restored.close(end, manual)
        assertEquals(HealthRecord(HealthType.SLEEP, start, end, 2.0), record)
        assertNull(closed.close(end, manual).second)
        assertEquals(closed, closed.begin(start + 100, wear))
        assertEquals(closed, closed.begin(start + 300, motion))
        assertEquals(SleepSession(end + 1, manual), closed.begin(end + 1, manual).session)
    }

    @Test
    fun outOfOrderWearEventsDoNotReplaceAnOpenSessionOrReplayAClosedOne() {
        val open = SleepState().begin(start, wear)
        assertEquals(open, open.begin(start + 60, wear))
        assertEquals(open to null, open.close(start - 10, wear))
        val (closed, record) = open.close(start + 600, wear)
        assertEquals(HealthRecord(HealthType.SLEEP, start, start + 600, 1.0), record)
        assertEquals(closed, closed.begin(start, wear))
        assertNull(SleepState().close(start + 800, wear).first.begin(start, wear).session)
    }

    @Test
    fun shortInvalidAndUnrepresentableIntervalsAreRejected() {
        val session = SleepSession(start, manual)
        assertNull(session.finish(start - 100))
        assertNull(session.finish(start + 59))
        assertEquals(60L, session.finish(start + 60)!!.end - start)
        assertNull(SleepSession(start, wear).finish(start + 599))
        assertEquals(start + 65535, session.finish(start + 65535)!!.end)
        assertNull(session.finish(start + 65536))
    }

    private val detector = MotionSleep()
    private var asleep = false
    private val events = mutableListOf<MotionSleep.Event>()

    /** Simulate 1 Hz samples from a quiet wrist or a wrist in continuous motion. */
    private fun minute(index: Int, active: Boolean = false, count: Int = 60) {
        repeat(count) { second ->
            val x = if (active && second % 2 == 0) 3f else 0f
            val event = detector.sample(start + index * 60L + second, x, 0f, 9.81f, asleep)
            if (event != null) {
                events.add(event)
                asleep = event is MotionSleep.Event.Start
            }
        }
    }

    @Test
    fun estimateBackdatesSleepToleratesTurningAndStopsAtFirstSustainedActivity() {
        for (i in 0..29) minute(i, active = i == 7 || i == 20)
        assertEquals(emptyList<MotionSleep.Event>(), events)
        for (i in 30..40) minute(i, active = i == 31 || i == 32 || i >= 37)
        assertEquals(listOf(MotionSleep.Event.Start(start), MotionSleep.Event.End(start + 37 * 60)), events)
    }

    @Test
    fun activityOrMissingSamplesAreNotSleep() {
        for (i in 0..39) minute(i, active = i % 3 == 0)
        for (i in 40..80) minute(i, count = 20)
        for (i in 81..99) minute(i)
        for (i in 130..149) minute(i)
        assertEquals(emptyList<MotionSleep.Event>(), events)
    }

    @Test
    fun longGapEndsAnEstimateAtTheLastRealReading() {
        for (i in 0..34) minute(i)
        minute(51)
        assertEquals(listOf(MotionSleep.Event.Start(start), MotionSleep.Event.End(start + 35 * 60 - 1)), events)
    }
}
