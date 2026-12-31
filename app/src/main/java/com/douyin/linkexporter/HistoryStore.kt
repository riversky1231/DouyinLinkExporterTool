package com.douyin.linkexporter

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ScrapeSnapshot(
    val sessionId: String,
    val updatedAt: Long,
    val videoLinks: List<String>,
    val imageLinks: List<String>
)

data class HistoryRecord(
    val key: String,
    val label: String,
    val authorUrl: String,
    val latest: ScrapeSnapshot,
    val previous: ScrapeSnapshot?
) {
    val updatedAt: Long get() = latest.updatedAt

    fun newVideoLinks(): List<String> {
        val prevSet = previous?.videoLinks?.toSet().orEmpty()
        return latest.videoLinks.filterNot { it in prevSet }
    }

    fun newImageLinks(): List<String> {
        val prevSet = previous?.imageLinks?.toSet().orEmpty()
        return latest.imageLinks.filterNot { it in prevSet }
    }
}

/**
 * Persists at most two rolling scrape snapshots per author in SharedPreferences:
 * - latest ("本次")
 * - previous ("上一次")
 *
 * When a new sessionId arrives for an author, the old `latest` automatically
 * overwrites `previous`, and the new session becomes `latest`.
 */
class HistoryStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getRecords(): List<HistoryRecord> {
        val raw = prefs.getString(KEY_RECORDS, "[]") ?: "[]"
        val list = mutableListOf<HistoryRecord>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val key = obj.optString("key")
                if (key.isBlank()) continue
                val label = obj.optString("label")
                val authorUrl = obj.optString("authorUrl")

                val latestObj = obj.optJSONObject("latest")
                val latest = if (latestObj != null) {
                    parseSnapshot(latestObj)
                } else {
                    // Migrate legacy single-snapshot record
                    ScrapeSnapshot(
                        sessionId = "legacy_${obj.optLong("updatedAt", 0L)}",
                        updatedAt = obj.optLong("updatedAt", 0L),
                        videoLinks = jsonArrayToList(obj.optJSONArray("videoLinks")),
                        imageLinks = jsonArrayToList(obj.optJSONArray("imageLinks"))
                    )
                }

                val previousObj = obj.optJSONObject("previous")
                val previous = if (previousObj != null) parseSnapshot(previousObj) else null

                list.add(
                    HistoryRecord(
                        key = key,
                        label = label,
                        authorUrl = authorUrl,
                        latest = latest,
                        previous = previous
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list.sortedByDescending { it.updatedAt }
    }

    fun getRecord(authorKey: String): HistoryRecord? {
        if (authorKey.isBlank()) return null
        return getRecords().firstOrNull { it.key == authorKey }
    }

    /**
     * Returns the "上一次" snapshot to compare against for the given active sessionId.
     * - If this sessionId has already rotated into `latest`, returns `record.previous`.
     * - If this sessionId has not saved yet, returns `record.latest` (which will become `previous` upon save).
     */
    fun getPreviousForSession(authorKey: String, sessionId: String): ScrapeSnapshot? {
        val record = getRecord(authorKey) ?: return null
        return if (record.latest.sessionId == sessionId) {
            record.previous
        } else {
            record.latest
        }
    }

    fun saveSessionItems(
        authorKey: String,
        authorUrl: String,
        sessionId: String,
        items: Collection<WorkItem>
    ) {
        if (items.isEmpty()) return

        val key = authorKey.ifBlank { authorUrl.ifBlank { "default" } }
        val label = if (authorKey.isNotBlank()) {
            "作者 ${authorKey.takeLast(8)}"
        } else {
            authorUrl.take(36).ifBlank { "未命名作者" }
        }

        val currentVideos = items
            .filter { it.type == WorkType.VIDEO }
            .map { it.shareUrl }
            .distinct()
        val currentImages = items
            .filter { it.type == WorkType.IMAGE }
            .map { it.shareUrl }
            .distinct()

        val newSnapshot = ScrapeSnapshot(
            sessionId = sessionId,
            updatedAt = System.currentTimeMillis(),
            videoLinks = currentVideos,
            imageLinks = currentImages
        )

        val records = getRecords().toMutableList()
        val existingIdx = records.indexOfFirst { it.key == key }
        val existing = if (existingIdx >= 0) records[existingIdx] else null

        val previousSnapshot = when {
            existing == null -> null
            existing.latest.sessionId == sessionId -> existing.previous
            else -> existing.latest
        }

        val updated = HistoryRecord(
            key = key,
            label = label,
            authorUrl = authorUrl.ifBlank { existing?.authorUrl.orEmpty() },
            latest = newSnapshot,
            previous = previousSnapshot
        )

        if (existingIdx >= 0) {
            records[existingIdx] = updated
        } else {
            records.add(0, updated)
        }

        persist(records)
    }

    fun deleteRecord(key: String) {
        val records = getRecords().filterNot { it.key == key }
        persist(records)
    }

    fun clearAll() {
        prefs.edit().remove(KEY_SEEN_IDS).remove(KEY_RECORDS).apply()
    }

    private fun persist(records: List<HistoryRecord>) {
        val array = JSONArray()
        records.forEach { r ->
            val obj = JSONObject().apply {
                put("key", r.key)
                put("label", r.label)
                put("authorUrl", r.authorUrl)
                put("latest", snapshotToJson(r.latest))
                if (r.previous != null) {
                    put("previous", snapshotToJson(r.previous))
                }
            }
            array.put(obj)
        }
        prefs.edit()
            .putString(KEY_RECORDS, array.toString())
            .apply()
    }

    private fun snapshotToJson(snapshot: ScrapeSnapshot): JSONObject {
        return JSONObject().apply {
            put("sessionId", snapshot.sessionId)
            put("updatedAt", snapshot.updatedAt)
            put("videoLinks", JSONArray(snapshot.videoLinks))
            put("imageLinks", JSONArray(snapshot.imageLinks))
        }
    }

    private fun parseSnapshot(obj: JSONObject): ScrapeSnapshot {
        return ScrapeSnapshot(
            sessionId = obj.optString("sessionId"),
            updatedAt = obj.optLong("updatedAt", 0L),
            videoLinks = jsonArrayToList(obj.optJSONArray("videoLinks")),
            imageLinks = jsonArrayToList(obj.optJSONArray("imageLinks"))
        )
    }

    private fun jsonArrayToList(arr: JSONArray?): List<String> {
        if (arr == null) return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i).trim()
            if (s.isNotEmpty()) result.add(s)
        }
        return result
    }

    companion object {
        private const val PREFS_NAME = "douyin_link_history"
        private const val KEY_SEEN_IDS = "seen_ids"
        private const val KEY_RECORDS = "records"
    }
}
