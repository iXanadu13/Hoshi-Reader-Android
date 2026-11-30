package moe.antimony.hoshi.features.reader

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

internal data class ReaderPopupLookupRecord(
    val query: String,
    val historyRecorded: Boolean,
    val statisticsRecorded: Boolean,
    val durationStartedAt: Long? = null,
)

internal class ReaderPopupLookupRecorder(
    private val scope: CoroutineScope,
    private val recordHistory: (String) -> Unit,
    private val recordStatistics: (Long, Long, Int) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val pendingJobs = mutableMapOf<String, Job>()
    private val pendingRecords = mutableMapOf<String, ReaderPopupLookupRecord>()
    private val records = mutableMapOf<String, ReaderPopupLookupRecord>()

    fun onPopupContentReady(
        popupId: String,
        query: String,
        includeHistory: Boolean,
        includeStatistics: Boolean,
        includeDuration: Boolean = false,
        minimumVisibleMillis: Long = readerPopupLookupMinimumVisibleMillis(
            ReaderPopupLookupMinimumVisibleDefaultSeconds,
        ),
    ) {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty() || !includeHistory && !includeStatistics && !includeDuration) return
        if (pendingRecords[popupId]?.query == trimmedQuery || records[popupId]?.query == trimmedQuery) return

        cancelPending(popupId)
        if (records.containsKey(popupId)) {
            finishPopup(popupId)
            records.remove(popupId)
        }

        val record = ReaderPopupLookupRecord(
            query = trimmedQuery,
            historyRecorded = includeHistory,
            statisticsRecorded = includeStatistics,
        )
        if (minimumVisibleMillis <= 0L) {
            commitRecord(popupId, record, includeDuration)
            return
        }

        pendingRecords[popupId] = record
        val job = scope.launch {
            delay(minimumVisibleMillis)
            if (!isActive) return@launch
            commitRecord(popupId, record, includeDuration)
        }
        pendingJobs[popupId] = job
        job.invokeOnCompletion {
            if (pendingJobs[popupId] === job) pendingJobs.remove(popupId)
            if (pendingRecords[popupId] === record) pendingRecords.remove(popupId)
        }
    }

    private fun commitRecord(
        popupId: String,
        record: ReaderPopupLookupRecord,
        includeDuration: Boolean,
    ) {
        val timestamp = now()
        records[popupId] = record.copy(durationStartedAt = timestamp.takeIf { includeDuration })
        pendingRecords.remove(popupId)
        pendingJobs.remove(popupId)
        if (record.historyRecorded) recordHistory(record.query)
        if (record.statisticsRecorded) recordStatistics(timestamp, timestamp, 1)
    }

    private fun cancelPending(popupId: String) {
        pendingJobs.remove(popupId)?.cancel()
        pendingRecords.remove(popupId)
    }

    fun finishPopup(popupId: String): ReaderPopupLookupRecord? {
        cancelPending(popupId)
        val record = records[popupId] ?: return null
        val startedAt = record.durationStartedAt ?: return record
        val endedAt = maxOf(startedAt, now())
        if (endedAt > startedAt) recordStatistics(startedAt, endedAt, 0)
        return record.copy(durationStartedAt = null).also { records[popupId] = it }
    }

    fun finishFor(popupId: String, query: String): ReaderPopupLookupRecord? {
        cancelPending(popupId)
        val record = records[popupId] ?: return null
        if (record.query != query.trim()) return null
        return finishPopup(popupId)
    }

    fun updateActivePopupIds(activeIds: Set<String>) {
        (pendingJobs.keys + pendingRecords.keys)
            .filterNot(activeIds::contains)
            .toSet()
            .forEach(::cancelPending)
        records.keys.filterNot(activeIds::contains).toList().forEach { popupId ->
            finishPopup(popupId)
            records.remove(popupId)
        }
    }

    fun recordFor(popupId: String, query: String): ReaderPopupLookupRecord? {
        val record = records[popupId] ?: return null
        return record.takeIf { it.query == query.trim() }
    }

    fun clear() {
        (pendingJobs.keys + pendingRecords.keys).toSet().forEach(::cancelPending)
        records.keys.toList().forEach(::finishPopup)
        records.clear()
    }
}
