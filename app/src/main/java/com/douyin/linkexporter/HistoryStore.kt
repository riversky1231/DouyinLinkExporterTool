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
    val douyinId: String = "",
    val isCustomLabel: Boolean = false,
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
 * Also stores the author's real display name and Douyin ID (auto-detected or manually edited).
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
                val label = obj.optString("label").ifBlank { "未命名作者" }
                val douyinId = obj.optString("douyinId").trim()
                val isCustomLabel = obj.optBoolean("isCustomLabel", false)
                val authorUrl = obj.optString("authorUrl")

                val latestObj = obj.optJSONObject("latest")
                val latest = if (latestObj != null) {
                    parseSnapshot(latestObj)
                } else {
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
                        douyinId = douyinId,
                        isCustomLabel = isCustomLabel,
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
        authorName: String,
        douyinId: String,
        sessionId: String,
        items: Collection<WorkItem>
    ) {
        if (items.isEmpty()) return

        val key = authorKey.ifBlank { authorUrl.ifBlank { "default" } }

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

        val resolvedLabel = resolveLabel(existing, authorName)
        val resolvedDouyinId = when {
            existing != null && existing.douyinId.isNotBlank() -> existing.douyinId
            douyinId.isNotBlank() -> douyinId.trim()
            else -> ""
        }

        val updated = HistoryRecord(
            key = key,
            label = resolvedLabel,
            douyinId = resolvedDouyinId,
            isCustomLabel = existing?.isCustomLabel ?: false,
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

    /**
     * Updates an existing author's auto-detected name/Douyin ID without overwriting user-edited values.
     */
    fun updateAutoDetectedMeta(authorKey: String, detectedName: String, detectedDouyinId: String) {
        if (authorKey.isBlank()) return
        val records = getRecords().toMutableList()
        val idx = records.indexOfFirst { it.key == authorKey }
        if (idx < 0) return

        val existing = records[idx]
        val newLabel = resolveLabel(existing, detectedName)
        val newDouyinId = if (existing.douyinId.isBlank() && detectedDouyinId.isNotBlank()) {
            detectedDouyinId.trim()
        } else {
            existing.douyinId
        }

        if (newLabel != existing.label || newDouyinId != existing.douyinId) {
            records[idx] = existing.copy(label = newLabel, douyinId = newDouyinId)
            persist(records)
        }
    }

    /**
     * Manually edits an author's display name and Douyin ID (user-specified values take precedence).
     */
    fun updateAuthorMeta(authorKey: String, newName: String, newDouyinId: String): Boolean {
        if (authorKey.isBlank()) return false
        val records = getRecords().toMutableList()
        val idx = records.indexOfFirst { it.key == authorKey }
        if (idx < 0) return false

        val existing = records[idx]
        val cleanName = newName.trim().ifBlank { existing.label }
        val cleanDouyinId = newDouyinId.trim()
        records[idx] = existing.copy(
            label = cleanName,
            douyinId = cleanDouyinId,
            isCustomLabel = true
        )
        persist(records)
        return true
    }

    private fun resolveLabel(existing: HistoryRecord?, incomingName: String): String {
        val cleanIncoming = incomingName.trim()
        if (existing != null) {
            if (existing.isCustomLabel && existing.label.isNotBlank()) {
                return existing.label
            }
            if (cleanIncoming.isNotBlank()) {
                return cleanIncoming
            }
            if (existing.label.isNotBlank() && !isPlaceholderLabel(existing.label)) {
                return existing.label
            }
            return existing.label.ifBlank { "未命名作者" }
        }
        return cleanIncoming.ifBlank { "未命名作者" }
    }

    private fun isPlaceholderLabel(label: String): Boolean {
        return label == "未命名作者" || Regex("""^作者\s+[A-Za-z0-9_-]{6,12}$""").matches(label)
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
                put("douyinId", r.douyinId)
                put("isCustomLabel", r.isCustomLabel)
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
