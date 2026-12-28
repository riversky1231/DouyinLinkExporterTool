package com.douyin.linkexporter

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class HistoryRecord(
    val key: String,
    val label: String,
    val authorUrl: String,
    val updatedAt: Long,
    val videoLinks: List<String>,
    val imageLinks: List<String>
)

/**
 * Persists captured links locally in SharedPreferences so that:
 * 1. Future scrapes automatically skip already-captured work IDs.
 * 2. Users can view history records and re-copy video/image links anytime.
 */
class HistoryStore(context: Context) {

    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun getSeenIds(): Set<String> {
        return prefs.getStringSet(KEY_SEEN_IDS, emptySet())?.toSet() ?: emptySet()
    }

    fun getRecords(): List<HistoryRecord> {
        val raw = prefs.getString(KEY_RECORDS, "[]") ?: "[]"
        val list = mutableListOf<HistoryRecord>()
        try {
            val array = JSONArray(raw)
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                list.add(
                    HistoryRecord(
                        key = obj.optString("key"),
                        label = obj.optString("label"),
                        authorUrl = obj.optString("authorUrl"),
                        updatedAt = obj.optLong("updatedAt", 0L),
                        videoLinks = jsonArrayToList(obj.optJSONArray("videoLinks")),
                        imageLinks = jsonArrayToList(obj.optJSONArray("imageLinks"))
                    )
                )
            }
        } catch (_: Exception) {
        }
        return list.sortedByDescending { it.updatedAt }
    }

    fun saveSessionItems(
        authorKey: String,
        authorUrl: String,
        items: Collection<WorkItem>
    ) {
        if (items.isEmpty()) return

        val key = authorKey.ifBlank { authorUrl.ifBlank { "default" } }
        val label = if (authorKey.isNotBlank()) {
            "作者 ${authorKey.takeLast(8)}"
        } else {
            authorUrl.take(36).ifBlank { "未命名作者" }
        }

        // Update global seen IDs
        val seen = getSeenIds().toMutableSet()
        items.forEach { seen.add(it.id) }

        // Merge into existing author record
        val records = getRecords().toMutableList()
        val existingIdx = records.indexOfFirst { it.key == key }
        val existingVideos = if (existingIdx >= 0) records[existingIdx].videoLinks else emptyList()
        val existingImages = if (existingIdx >= 0) records[existingIdx].imageLinks else emptyList()

        val mergedVideos = (existingVideos + items.filter { it.type == WorkType.VIDEO }.map { it.shareUrl }).distinct()
        val mergedImages = (existingImages + items.filter { it.type == WorkType.IMAGE }.map { it.shareUrl }).distinct()

        val updated = HistoryRecord(
            key = key,
            label = label,
            authorUrl = authorUrl,
            updatedAt = System.currentTimeMillis(),
            videoLinks = mergedVideos,
            imageLinks = mergedImages
        )

        if (existingIdx >= 0) {
            records[existingIdx] = updated
        } else {
            records.add(0, updated)
        }

        persist(seen, records)
    }

    fun deleteRecord(key: String) {
        val records = getRecords().filterNot { it.key == key }
        persist(getSeenIds(), records)
    }

    fun clearAll() {
        prefs.edit().remove(KEY_SEEN_IDS).remove(KEY_RECORDS).apply()
    }

    private fun persist(seenIds: Set<String>, records: List<HistoryRecord>) {
        val array = JSONArray()
        records.forEach { r ->
            val obj = JSONObject().apply {
                put("key", r.key)
                put("label", r.label)
                put("authorUrl", r.authorUrl)
                put("updatedAt", r.updatedAt)
                put("videoLinks", JSONArray(r.videoLinks))
                put("imageLinks", JSONArray(r.imageLinks))
            }
            array.put(obj)
        }
        prefs.edit()
            .putStringSet(KEY_SEEN_IDS, seenIds)
            .putString(KEY_RECORDS, array.toString())
            .apply()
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
