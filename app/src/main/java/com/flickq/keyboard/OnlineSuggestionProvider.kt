package com.flickq.keyboard

import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset
import java.text.Normalizer
import java.util.LinkedHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class OnlineSuggestionProvider {
    enum class Language(val hl: String) { JAPANESE("ja"), ENGLISH("en") }
    private data class CacheKey(val language: Language, val query: String)
    private data class CacheEntry(val values: List<String>, val timeMs: Long)

    private val scheduler = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    private val network = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicInteger(0)
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<CacheKey, CacheEntry>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, CacheEntry>?): Boolean = size > 96
    }
    @Volatile private var pending: ScheduledFuture<*>? = null
    @Volatile private var activeConnection: HttpURLConnection? = null

    fun request(query: String, language: Language = Language.JAPANESE, callback: (String, List<String>) -> Unit) {
        if (query.isBlank()) return
        val requestId = generation.incrementAndGet()
        pending?.cancel(false)
        activeConnection?.disconnect()
        activeConnection = null

        val key = CacheKey(language, query.lowercase())
        val now = System.currentTimeMillis()
        val exact = synchronized(cacheLock) { cache[key] }
        val immediate = exact?.values ?: prefixSeed(query, language)
        if (immediate.isNotEmpty()) {
            main.post { if (generation.get() == requestId) callback(query, immediate) }
        }
        if (exact != null && now - exact.timeMs < 600_000L) return

        pending = scheduler.schedule({
            if (generation.get() != requestId) return@schedule
            network.execute {
                try {
                    if (generation.get() != requestId) return@execute
                    val result = fetch(query, language, requestId)
                    if (generation.get() != requestId || result.isEmpty()) return@execute
                    synchronized(cacheLock) { cache[key] = CacheEntry(result, System.currentTimeMillis()) }
                    main.post { if (generation.get() == requestId) callback(query, result) }
                } catch (_: Throwable) {
                }
            }
        }, 20L, TimeUnit.MILLISECONDS)
    }

    fun cancel() {
        generation.incrementAndGet()
        pending?.cancel(false)
        pending = null
        activeConnection?.disconnect()
        activeConnection = null
    }

    fun close() {
        cancel()
        scheduler.shutdownNow()
        network.shutdownNow()
    }

    private fun prefixSeed(query: String, language: Language): List<String> {
        val lower = query.lowercase()
        val match = synchronized(cacheLock) {
            cache.entries.asSequence()
                .filter { (k, _) -> k.language == language && k.query.length < lower.length && lower.startsWith(k.query) }
                .maxByOrNull { it.key.query.length }
                ?.value?.values
        } ?: return emptyList()
        return match.filter { it.startsWith(query, ignoreCase = true) }.take(10)
    }

    private fun fetch(query: String, language: Language, requestId: Int): List<String> {
        val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
        val url = URL("https://suggestqueries.google.com/complete/search?client=firefox&hl=${language.hl}&ie=UTF-8&oe=UTF-8&q=$encoded")
        val connection = (url.openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 900
            readTimeout = 1300
            useCaches = true
            setRequestProperty("Accept", "application/json")
            setRequestProperty("Accept-Charset", "UTF-8")
            setRequestProperty("Connection", "keep-alive")
            setRequestProperty("User-Agent", "FlickQKeyboard/2.29 Android")
        }
        if (generation.get() != requestId) {
            connection.disconnect()
            return emptyList()
        }
        activeConnection = connection
        return try {
            if (connection.responseCode !in 200..299) return emptyList()
            val bytes = connection.inputStream.use { it.readBytes() }
            decodeAndParse(bytes, connection.contentType, query, language)
        } finally {
            if (activeConnection === connection) activeConnection = null
            connection.disconnect()
        }
    }

    private fun decodeAndParse(bytes: ByteArray, contentType: String?, query: String, language: Language): List<String> {
        if (bytes.isEmpty()) return emptyList()
        val charsets = LinkedHashSet<Charset>()
        Regex("charset\\s*=\\s*['\"]?([^; '\"]+)", RegexOption.IGNORE_CASE)
            .find(contentType.orEmpty())?.groupValues?.getOrNull(1)
            ?.let { runCatching { Charset.forName(it) }.getOrNull() }?.let { charsets += it }
        charsets += Charsets.UTF_8
        runCatching { Charset.forName("Shift_JIS") }.getOrNull()?.let { charsets += it }
        runCatching { Charset.forName("EUC-JP") }.getOrNull()?.let { charsets += it }

        var best: List<String> = emptyList()
        var bestScore = Int.MIN_VALUE
        for (charset in charsets) {
            val body = runCatching { String(bytes, charset) }.getOrNull() ?: continue
            val parsed = parseSuggestions(body, query, language) ?: continue
            val score = parsed.sumOf { candidateScore(it, language) } - body.count { it == '\uFFFD' } * 100
            if (score > bestScore) { bestScore = score; best = parsed }
        }
        return best
    }

    private fun parseSuggestions(body: String, query: String, language: Language): List<String>? {
        val root = runCatching { JSONArray(body) }.getOrNull() ?: return null
        val suggestions = root.optJSONArray(1) ?: return emptyList()
        val out = LinkedHashSet<String>()
        for (i in 0 until suggestions.length()) {
            cleanCandidate(suggestions.optString(i), query, language)?.let { out += it }
            if (out.size >= 24) break
        }
        return out.toList()
    }

    private fun cleanCandidate(raw: String, query: String, language: Language): String? {
        val value = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)
        if (value.isEmpty() || value == query || value.length > 96) return null
        if (value.any { it == '\uFFFD' || it == '\u0000' || (it.code < 0x20 && it !in "\t\n\r") }) return null
        if (looksLikeMojibake(value)) return null
        if (language == Language.ENGLISH && !value.startsWith(query, ignoreCase = true)) return null
        return value
    }

    private fun looksLikeMojibake(text: String): Boolean {
        val markers = charArrayOf('縺', '繧', '譁', '蜿', '荳', '逡', '驥', '髫', '螟', '莉')
        return text.count { it in markers } >= 2
    }

    private fun candidateScore(text: String, language: Language): Int {
        var score = 0
        for (c in text) {
            when {
                c == '\uFFFD' -> score -= 100
                c.isLetterOrDigit() || c.isWhitespace() -> score += 2
                c.code in 0x3040..0x30FF -> score += if (language == Language.JAPANESE) 4 else 0
                c.code in 0x4E00..0x9FFF -> score += if (language == Language.JAPANESE) 4 else 0
                c.code in 0x20..0x7E -> score += 1
            }
        }
        return score
    }
}
