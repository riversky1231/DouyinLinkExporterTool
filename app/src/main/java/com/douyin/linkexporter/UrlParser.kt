package com.douyin.linkexporter

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL

object UrlParser {

    private val URL_REGEX = Regex("""https?://[^\s"'<>；，。、！？】）]+""")

    /**
     * Extract the first HTTP/HTTPS URL from user-pasted text
     * (handles Douyin share text such as "长按复制此条消息... https://v.douyin.com/xxxx/").
     */
    fun extractFirstUrl(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null
        val match = URL_REGEX.find(trimmed)?.value ?: return null
        return match.trimEnd(',', '.', ';', ':', ')', ']', '!', '?', '，', '。', '；', '：', '）', '】', '！', '？')
    }

    /**
     * Resolve short links like https://v.douyin.com/xxxx/ to the target homepage URL.
     * Falls back to the original URL if redirect resolution fails.
     */
    suspend fun resolveHomepageUrl(inputUrl: String): String = withContext(Dispatchers.IO) {
        if (!inputUrl.contains("v.douyin.com", ignoreCase = true)) {
            return@withContext normalizeDouyinUserUrl(inputUrl)
        }
        var current = inputUrl
        repeat(5) {
            var connection: HttpURLConnection? = null
            try {
                connection = (URL(current).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 8000
                    readTimeout = 8000
                    requestMethod = "GET"
                    setRequestProperty(
                        "User-Agent",
                        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Safari/537.36"
                    )
                }
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                    if (!location.isNullOrBlank() &&
                        (location.startsWith("http://") || location.startsWith("https://") || location.startsWith("/"))
                    ) {
                        current = URL(URL(current), location).toString()
                        return@repeat
                    }
                }
                return@withContext normalizeDouyinUserUrl(current)
            } catch (_: Exception) {
                return@withContext normalizeDouyinUserUrl(current)
            } finally {
                connection?.disconnect()
            }
        }
        normalizeDouyinUserUrl(current)
    }

    /**
     * Converts mobile share/user URLs to the desktop web user homepage when possible,
     * which renders the full work list grid cleanly inside WebView.
     */
    fun normalizeDouyinUserUrl(url: String): String {
        val secUidMatch = Regex("""(?:iesdouyin\.com/share/user/|douyin\.com/user/)([A-Za-z0-9_-]+)""")
            .find(url)
        if (secUidMatch != null) {
            val secUid = secUidMatch.groupValues[1]
            return "https://www.douyin.com/user/$secUid"
        }
        return url
    }

    /**
     * Build a canonical pure share link if a direct share_url is unavailable.
     */
    fun buildCanonicalUrl(id: String, type: WorkType): String {
        return when (type) {
            WorkType.IMAGE -> "https://www.douyin.com/note/$id"
            WorkType.VIDEO -> "https://www.douyin.com/video/$id"
        }
    }

    /**
     * Extract a pure https:// link from a share_url field if present.
     */
    fun cleanShareUrl(rawUrl: String?, fallbackId: String, type: WorkType): String {
        if (!rawUrl.isNullOrBlank()) {
            val extracted = extractFirstUrl(rawUrl)
            if (extracted != null && (extracted.contains("douyin.com") || extracted.contains("iesdouyin.com"))) {
                // Keep clean link without tracking noise when it's a standard video/note URL
                val videoMatch = Regex("""/(video|note)/(\d+)""").find(extracted)
                if (videoMatch != null) {
                    val id = videoMatch.groupValues[2]
                    val pathType = if (type == WorkType.IMAGE) "note" else "video"
                    return "https://www.douyin.com/$pathType/$id"
                }
                return extracted
            }
        }
        return buildCanonicalUrl(fallbackId, type)
    }

    /**
     * Best-effort extraction of author name from user-pasted share text.
     * Returns empty string when the share text only contains generic boilerplate.
     */
    fun extractAuthorNameHint(rawInput: String): String {
        val text = rawInput.trim()
        if (text.isEmpty()) return ""

        // Pattern 1: 【作者名】的抖音 / 【作者名的作品】
        Regex("""【([^】]{1,40})】""").find(text)?.groupValues?.getOrNull(1)?.let { inside ->
            val cleaned = inside
                .removeSuffix("的作品")
                .removeSuffix("的抖音")
                .removeSuffix("的主页")
                .trim()
            if (isValidAuthorName(cleaned)) return cleaned
        }

        // Pattern 2: "xxx的抖音主页" / "xxx的抖音"
        Regex("""([^\s,，。！!？?：:【】]{1,30})的抖音(?:主页)?""").find(text)?.groupValues?.getOrNull(1)?.let { candidate ->
            val cleaned = candidate.trim()
            if (isValidAuthorName(cleaned)) return cleaned
        }

        // Pattern 3: Custom prefix before the URL, e.g. "张三 https://v.douyin.com/xxx/"
        val urlMatch = URL_REGEX.find(text)
        if (urlMatch != null && urlMatch.range.first > 0) {
            val prefix = text.substring(0, urlMatch.range.first)
                .replace(Regex("""抖音号\s*[：:]\s*[A-Za-z0-9_.-]+"""), "")
                .trim()
                .trimEnd('-', '—', ':', '：', '|', '/', '·', '，', ',', '。')
                .trim()
            if (prefix.length in 1..30 && isValidAuthorName(prefix)) {
                return prefix
            }
        }

        return ""
    }

    /**
     * Best-effort extraction of Douyin ID (抖音号) from user-pasted text if present.
     */
    fun extractDouyinIdHint(rawInput: String): String {
        val match = Regex("""抖音号\s*[：:]\s*([A-Za-z0-9_.-]+)""").find(rawInput)
        return match?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun isValidAuthorName(name: String): Boolean {
        if (name.isBlank()) return false
        val boilerplate = listOf(
            "长按复制", "复制此", "打开抖音", "查看TA", "抖音搜索",
            "更多作品", "快来关注", "分享主页", "点击链接", "http"
        )
        return boilerplate.none { name.contains(it, ignoreCase = true) }
    }
}
