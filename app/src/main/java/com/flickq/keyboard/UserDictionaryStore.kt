package com.flickq.keyboard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class UserDictionaryEntry(
    val id: String,
    val reading: String,
    val word: String
)

/**
 * User-managed Japanese wordbook (読み -> 単語).
 *
 * Entries are stored only on the device. Registered words are treated as the
 * highest-priority candidates for an exact reading and also participate in
 * prefix prediction.
 */
class UserDictionaryStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun entries(): List<UserDictionaryEntry> = load()
        .sortedWith(compareBy<UserDictionaryEntry> { it.reading }.thenBy { it.word })

    fun exactCandidates(reading: String): List<String> {
        val normalized = normalizeReading(reading)
        if (normalized.isBlank()) return emptyList()
        return load().asSequence()
            .filter { normalizeReading(it.reading) == normalized }
            .map { it.word }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    }

    fun prefixCandidates(prefix: String, limit: Int = 8): List<String> {
        val normalized = normalizeReading(prefix)
        if (normalized.isBlank()) return emptyList()
        return load().asSequence()
            .filter { normalizeReading(it.reading).startsWith(normalized) }
            .map { it.word }
            .filter { it.isNotBlank() }
            .distinct()
            .take(limit)
            .toList()
    }

    fun save(reading: String, word: String, id: String? = null): UserDictionaryEntry? {
        val cleanReading = normalizeReading(reading)
        val cleanWord = word.trim()
        if (cleanReading.isBlank() || cleanWord.isBlank()) return null

        val list = load().toMutableList()
        val existingIndex = when {
            !id.isNullOrBlank() -> list.indexOfFirst { it.id == id }
            else -> list.indexOfFirst {
                normalizeReading(it.reading) == cleanReading && it.word == cleanWord
            }
        }
        val entry = UserDictionaryEntry(
            id = if (existingIndex >= 0) list[existingIndex].id else UUID.randomUUID().toString(),
            reading = cleanReading,
            word = cleanWord
        )
        if (existingIndex >= 0) list[existingIndex] = entry else list.add(entry)
        persist(list)
        return entry
    }

    fun delete(id: String) {
        persist(load().filterNot { it.id == id })
    }

    fun isExactUserWord(reading: String, candidate: String): Boolean {
        val normalized = normalizeReading(reading)
        return load().any {
            normalizeReading(it.reading) == normalized && it.word == candidate
        }
    }

    private fun load(): List<UserDictionaryEntry> {
        val raw = prefs.getString(KEY_ENTRIES, "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val id = obj.optString("id")
                    val reading = normalizeReading(obj.optString("reading"))
                    val word = obj.optString("word").trim()
                    if (id.isNotBlank() && reading.isNotBlank() && word.isNotBlank()) {
                        add(UserDictionaryEntry(id, reading, word))
                    }
                }
            }
        }.getOrElse { emptyList() }
    }

    private fun persist(entries: List<UserDictionaryEntry>) {
        val array = JSONArray()
        entries.forEach { entry ->
            array.put(JSONObject().apply {
                put("id", entry.id)
                put("reading", normalizeReading(entry.reading))
                put("word", entry.word.trim())
            })
        }
        prefs.edit().putString(KEY_ENTRIES, array.toString()).apply()
    }

    companion object {
        private const val FILE = "flickq_user_dictionary"
        private const val KEY_ENTRIES = "entries_json"

        fun normalizeReading(text: String): String = buildString {
            text.trim().forEach { c ->
                append(
                    if (c.code in 0x30A1..0x30F6) (c.code - 0x60).toChar()
                    else c
                )
            }
        }
    }
}
