package moe.antimony.hoshi.features.reader

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderPopupLookupRecorderTest {
    @Test
    fun recordsEnabledCategoriesOnlyAfterTwoSecondsAndKeepsThemIndependent() = runTest {
        val history = mutableListOf<String>()
        val statistics = mutableListOf<Triple<Long, Long, Int>>()
        val recorder = ReaderPopupLookupRecorder(
            scope = backgroundScope,
            recordHistory = history::add,
            recordStatistics = { startedAt, endedAt, lookupCount ->
                statistics += Triple(startedAt, endedAt, lookupCount)
            },
            now = { 0L },
        )

        recorder.onPopupContentReady("history", " 猫 ", includeHistory = true, includeStatistics = false)
        recorder.onPopupContentReady("statistics", "犬", includeHistory = false, includeStatistics = true)
        val minimumVisibleMillis = readerPopupLookupMinimumVisibleMillis(
            ReaderPopupLookupMinimumVisibleDefaultSeconds,
        )
        advanceTimeBy(minimumVisibleMillis - 1)
        runCurrent()

        assertEquals(emptyList<String>(), history)
        assertEquals(emptyList<Triple<Long, Long, Int>>(), statistics)

        advanceTimeBy(1)
        runCurrent()

        assertEquals(listOf("猫"), history)
        assertEquals(listOf(Triple(0L, 0L, 1)), statistics)
        assertEquals(
            ReaderPopupLookupRecord("猫", historyRecorded = true, statisticsRecorded = false),
            recorder.recordFor("history", "猫"),
        )
        assertEquals(
            ReaderPopupLookupRecord("犬", historyRecorded = false, statisticsRecorded = true),
            recorder.recordFor("statistics", "犬"),
        )
        assertNull(recorder.recordFor("history", "犬"))

        recorder.onPopupContentReady("history", "猫", includeHistory = true, includeStatistics = true)
        advanceTimeBy(minimumVisibleMillis)
        runCurrent()
        assertEquals(listOf("猫"), history)
        assertEquals(listOf(Triple(0L, 0L, 1)), statistics)
    }

    @Test
    fun recordsAfterConfiguredHalfSecond() = runTest {
        val history = mutableListOf<String>()
        val recorder = ReaderPopupLookupRecorder(
            scope = backgroundScope,
            recordHistory = history::add,
            recordStatistics = { _, _, _ -> },
        )

        recorder.onPopupContentReady(
            "popup",
            "猫",
            includeHistory = true,
            includeStatistics = false,
            minimumVisibleMillis = 500L,
        )
        advanceTimeBy(499)
        runCurrent()
        assertEquals(emptyList<String>(), history)

        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("猫"), history)
    }

    @Test
    fun zeroMinimumVisibleTimeRecordsSynchronously() = runTest {
        val history = mutableListOf<String>()
        val statistics = mutableListOf<Triple<Long, Long, Int>>()
        val recorder = ReaderPopupLookupRecorder(
            scope = backgroundScope,
            recordHistory = history::add,
            recordStatistics = { startedAt, endedAt, lookupCount ->
                statistics += Triple(startedAt, endedAt, lookupCount)
            },
            now = { 123L },
        )

        recorder.onPopupContentReady(
            "popup",
            "猫",
            includeHistory = true,
            includeStatistics = true,
            includeDuration = true,
            minimumVisibleMillis = 0L,
        )

        assertEquals(listOf("猫"), history)
        assertEquals(listOf(Triple(123L, 123L, 1)), statistics)
        assertEquals(
            ReaderPopupLookupRecord("猫", historyRecorded = true, statisticsRecorded = true, durationStartedAt = 123L),
            recorder.recordFor("popup", "猫"),
        )
    }

    @Test
    fun durationStartsAfterThresholdAndSettlesWhenPopupCloses() = runTest {
        var now = 0L
        val statistics = mutableListOf<Triple<Long, Long, Int>>()
        val recorder = ReaderPopupLookupRecorder(
            scope = backgroundScope,
            recordHistory = {},
            recordStatistics = { startedAt, endedAt, lookupCount ->
                statistics += Triple(startedAt, endedAt, lookupCount)
            },
            now = { now },
        )

        recorder.onPopupContentReady(
            popupId = "popup",
            query = "猫",
            includeHistory = false,
            includeStatistics = true,
            includeDuration = true,
            minimumVisibleMillis = 2_000L,
        )
        advanceTimeBy(1_999)
        runCurrent()
        assertEquals(emptyList<Triple<Long, Long, Int>>(), statistics)

        now = 2_000L
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf(Triple(2_000L, 2_000L, 1)), statistics)

        now = 4_500L
        recorder.updateActivePopupIds(emptySet())
        assertEquals(
            listOf(Triple(2_000L, 2_000L, 1), Triple(2_000L, 4_500L, 0)),
            statistics,
        )
    }

    @Test
    fun changingPopupQuerySettlesOldDurationAndStartsNewThreshold() = runTest {
        var now = 0L
        val statistics = mutableListOf<Triple<Long, Long, Int>>()
        val recorder = ReaderPopupLookupRecorder(
            scope = backgroundScope,
            recordHistory = {},
            recordStatistics = { startedAt, endedAt, lookupCount ->
                statistics += Triple(startedAt, endedAt, lookupCount)
            },
            now = { now },
        )

        recorder.onPopupContentReady(
            "popup",
            "猫",
            includeHistory = false,
            includeStatistics = false,
            includeDuration = true,
            minimumVisibleMillis = 1_000L,
        )
        now = 1_000L
        advanceTimeBy(1_000)
        runCurrent()

        now = 1_500L
        recorder.onPopupContentReady(
            "popup",
            "犬",
            includeHistory = false,
            includeStatistics = false,
            includeDuration = true,
            minimumVisibleMillis = 1_000L,
        )
        assertEquals(listOf(Triple(1_000L, 1_500L, 0)), statistics)

        now = 2_500L
        advanceTimeBy(1_000)
        runCurrent()
        now = 3_000L
        recorder.updateActivePopupIds(emptySet())
        assertEquals(
            listOf(Triple(1_000L, 1_500L, 0), Triple(2_500L, 3_000L, 0)),
            statistics,
        )
    }

    @Test
    fun dictionaryRedirectFinishesDurationAndReturnsOnlyRecordedCategories() = runTest {
        var now = 0L
        val statistics = mutableListOf<Triple<Long, Long, Int>>()
        val recorder = ReaderPopupLookupRecorder(
            scope = backgroundScope,
            recordHistory = {},
            recordStatistics = { startedAt, endedAt, lookupCount ->
                statistics += Triple(startedAt, endedAt, lookupCount)
            },
            now = { now },
        )

        recorder.onPopupContentReady(
            "popup",
            "猫",
            includeHistory = true,
            includeStatistics = true,
            includeDuration = true,
            minimumVisibleMillis = 0L,
        )
        now = 2_000L
        val record = recorder.finishFor("popup", "猫")

        assertEquals(true, record?.historyRecorded)
        assertEquals(true, record?.statisticsRecorded)
        assertEquals(null, record?.durationStartedAt)
        assertEquals(
            listOf(Triple(0L, 0L, 1), Triple(0L, 2_000L, 0)),
            statistics,
        )
    }

    @Test
    fun durationOnlyDoesNotMarkLookupCountAsRecorded() = runTest {
        var now = 0L
        val statistics = mutableListOf<Triple<Long, Long, Int>>()
        val recorder = ReaderPopupLookupRecorder(
            scope = backgroundScope,
            recordHistory = {},
            recordStatistics = { startedAt, endedAt, lookupCount ->
                statistics += Triple(startedAt, endedAt, lookupCount)
            },
            now = { now },
        )

        recorder.onPopupContentReady(
            "popup",
            "猫",
            includeHistory = false,
            includeStatistics = false,
            includeDuration = true,
            minimumVisibleMillis = 0L,
        )
        now = 2_000L
        val record = recorder.finishFor("popup", "猫")

        assertEquals(false, record?.statisticsRecorded)
        assertEquals(listOf(Triple(0L, 2_000L, 0)), statistics)
    }

    @Test
    fun dictionaryRedirectBeforeThresholdCancelsPendingRecord() = runTest {
        val history = mutableListOf<String>()
        val recorder = ReaderPopupLookupRecorder(
            scope = backgroundScope,
            recordHistory = history::add,
            recordStatistics = { _, _, _ -> },
        )

        recorder.onPopupContentReady(
            "popup",
            "猫",
            includeHistory = true,
            includeStatistics = true,
            minimumVisibleMillis = 2_000L,
        )
        assertNull(recorder.finishFor("popup", "猫"))
        advanceTimeBy(2_000L)
        runCurrent()

        assertEquals(emptyList<String>(), history)
    }

    @Test
    fun removingPopupBeforeMaximumConfiguredTimeCancelsItsRecord() = runTest {
        val history = mutableListOf<String>()
        val statistics = mutableListOf<Long>()
        val recorder = ReaderPopupLookupRecorder(
            scope = backgroundScope,
            recordHistory = history::add,
            recordStatistics = { startedAt, endedAt, _ -> statistics += endedAt - startedAt },
        )

        recorder.onPopupContentReady(
            "popup",
            "猫",
            includeHistory = true,
            includeStatistics = true,
            minimumVisibleMillis = 5_000L,
        )
        advanceTimeBy(4_999)
        recorder.updateActivePopupIds(emptySet())
        advanceTimeBy(1)
        runCurrent()

        assertEquals(emptyList<String>(), history)
        assertEquals(emptyList<Long>(), statistics)
        assertNull(recorder.recordFor("popup", "猫"))
    }
}
