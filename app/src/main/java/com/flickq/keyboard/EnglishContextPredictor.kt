package com.flickq.keyboard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

class EnglishContextPredictor(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun phraseCandidates(contextText: String, prefix: String, limit: Int = 18): List<String> {
        val contextWords = englishWords(contextText).takeLast(8)
        val typedPrefix = prefix.lowercase()
        val out = LinkedHashSet<String>()

        for (phrase in phraseCorpus) {
            val words = englishWords(phrase)
            if (words.isEmpty()) continue
            val maxMatch = minOf(contextWords.size, words.size)
            for (matchLen in maxMatch downTo 0) {
                if (matchLen > 0 &&
                    contextWords.takeLast(matchLen).map { it.lowercase() } !=
                    words.take(matchLen).map { it.lowercase() }) continue

                val nextIndex = matchLen
                if (nextIndex >= words.size) continue
                val first = words[nextIndex]
                if (typedPrefix.isNotEmpty() && !first.lowercase().startsWith(typedPrefix)) continue

                val one = preservePrefixCase(first, prefix)
                out += one
                if (nextIndex + 1 < words.size) out += listOf(one, words[nextIndex + 1]).joinToString(" ")
                if (nextIndex + 2 < words.size) out += listOf(one, words[nextIndex + 1], words[nextIndex + 2]).joinToString(" ")
                break
            }
        }
        return out.take(limit)
    }

    fun extractRemotePhraseCandidates(query: String, prefix: String, suggestions: List<String>): List<String> {
        val q = query.trim()
        if (q.isBlank()) return emptyList()
        val out = LinkedHashSet<String>()
        suggestions.forEach { raw ->
            val suggestion = raw.trim()
            if (!suggestion.startsWith(q, ignoreCase = true) || suggestion.length <= q.length) return@forEach
            val remainder = suggestion.substring(q.length)
            val rebuilt = (prefix + remainder).trim()
            val words = englishWords(rebuilt)
            if (words.isEmpty()) return@forEach
            val one = preservePrefixCase(words[0], prefix)
            out += one
            if (words.size >= 2) out += listOf(one, words[1]).joinToString(" ")
            if (words.size >= 3) out += listOf(one, words[1], words[2]).joinToString(" ")
        }
        return out.take(18)
    }

    fun searchQuery(contextText: String, prefix: String): String {
        val words = englishWords(contextText).takeLast(8)
        val base = words.joinToString(" ")
        return when {
            base.isBlank() -> prefix
            prefix.isBlank() -> base
            else -> "$base $prefix"
        }.trim().takeLast(80)
    }

    fun candidates(contextText: String, previousWord: String? = null, limit: Int = 24): List<String> {
        val context = normalizeContext(contextText)
        val result = LinkedHashSet<String>()

        if (context.isNotBlank()) {
            contextKeys(context).forEach { key ->
                learnedNext(key).forEach { result += it }
            }
        }

        previousWord?.let { prev ->
            builtInNext(prev.lowercase()).forEach { result += matchSentenceCase(it, previousWord) }
        }

        recentGlobal().forEach { result += it }

        return result.asSequence()
            .filter { it.isNotBlank() && it.length <= 32 }
            .take(limit)
            .toList()
    }

    fun learn(contextText: String, candidate: String, weight: Int = 2) {
        val context = normalizeContext(contextText)
        val value = candidate.trim()
        if (context.isBlank() || value.isBlank() || value.length > 48) return

        val now = System.currentTimeMillis()
        val edit = prefs.edit()
        contextKeys(context).forEach { key ->
            val old = prefs.getInt(scoreKey(key, value), 0)
            edit.putInt(scoreKey(key, value), (old + weight).coerceAtMost(1_000_000))
            edit.putLong(contextLastKey(key, value), now)
            rememberNext(key, value, edit)
        }
        val globalOld = prefs.getInt(globalScoreKey(value), 0)
        edit.putInt(globalScoreKey(value), (globalOld + weight).coerceAtMost(1_000_000))
        edit.putLong(globalLastKey(value), now)
        edit.apply()
        rememberGlobal(value)
    }

    fun clearLearning() {
        prefs.edit().clear().apply()
    }

    fun extractRemoteContinuations(contextText: String, suggestions: List<String>): List<String> {
        val context = normalizeContext(contextText)
        if (context.length < 2) return emptyList()
        val out = LinkedHashSet<String>()
        suggestions.forEach { raw ->
            val suggestion = raw.trim()
            if (!suggestion.startsWith(context, ignoreCase = true)) return@forEach
            val suffix = suggestion.substring(context.length).trimStart()
            if (suffix.isBlank()) return@forEach
            val words = Regex("[A-Za-z][A-Za-z'’-]*").findAll(suffix).map { it.value }.toList()
            if (words.isNotEmpty()) {
                out += words.first()
                if (words.size >= 2) out += words.take(2).joinToString(" ")
                if (words.size >= 3) out += words.take(3).joinToString(" ")
            } else {
                val chunk = suffix.takeWhile { it !in ".,!?;:\n\r\t" }.trim().take(20)
                if (chunk.isNotBlank()) out += chunk
            }
        }
        return out.take(18)
    }

    private fun builtInNext(previous: String): List<String> = when (previous) {
        "i" -> listOf("am", "have", "think", "want", "need", "will")
        "you" -> listOf("are", "can", "have", "want", "need", "will")
        "we" -> listOf("are", "can", "have", "need", "should", "will")
        "it" -> listOf("is", "was", "can", "will")
        "this" -> listOf("is", "looks", "means", "works")
        "that" -> listOf("is", "looks", "means", "works")
        "please" -> listOf("check", "send", "help", "try")
        "thank" -> listOf("you")
        "thanks" -> listOf("for")
        else -> emptyList()
    }

    private fun englishWords(text: String): List<String> =
        Regex("[A-Za-z][A-Za-z'’-]*").findAll(text).map { it.value }.toList()

    private fun preservePrefixCase(word: String, prefix: String): String {
        if (word.isEmpty()) return word
        return when {
            prefix.firstOrNull()?.isUpperCase() == true -> word.replaceFirstChar { it.uppercase() }
            prefix.isEmpty() && word.equals("i", ignoreCase = true) -> "I"
            else -> word
        }
    }

    private val phraseCorpus = listOf(
        "it was so nice to meet you", "it was so nice to see you", "it was so nice to have you",
        "it was nice to meet you", "it was nice to see you", "nice to meet you", "nice to see you",
        "nice to have you", "have you in the garden", "in the garden",
        "I was just thinking of you", "I was just thinking of you and your family",
        "just thinking of you", "thinking of you and your family", "you and your family",
        "thank you so much", "thank you very much", "thanks for letting me know",
        "please let me know", "let me know if you need anything", "I hope you are doing well",
        "I hope you have a great day", "I think it is", "I think this is", "I think you are",
        "I would like to", "I want to", "I need to", "do you want to", "are you going to",
        "would you like to", "have a good day", "have a nice day", "see you soon", "see you later",
        "talk to you soon", "looking forward to seeing you", "good to see you",
        "good morning", "good afternoon", "good evening"
    )

    private fun contextKeys(context: String): List<String> {
        val lengths = intArrayOf(96, 64, 48, 32, 24, 16, 8, 4)
        return lengths.asSequence()
            .map { len -> if (context.length <= len) context else context.takeLast(len) }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    }

    private fun normalizeContext(text: String): String =
        text.replace(Regex("\\s+"), " ").trim().takeLast(120)

    private fun rememberNext(key: String, value: String, edit: SharedPreferences.Editor) {
        val current = learnedNext(key).toMutableList()
        current.removeAll { it.equals(value, ignoreCase = true) }
        current.add(0, value)
        val arr = JSONArray()
        current.take(96).forEach { arr.put(it) }
        edit.putString(listKey(key), arr.toString())
    }

    private fun learnedNext(key: String): List<String> {
        val raw = prefs.getString(listKey(key), "[]") ?: "[]"
        val values = runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotBlank()) add(v)
                }
            }
        }.getOrElse { emptyList() }
        return values.sortedWith(
            compareByDescending<String> { prefs.getInt(scoreKey(key, it), 0) }
                .thenByDescending { prefs.getLong(contextLastKey(key, it), 0L) }
                .thenByDescending { prefs.getInt(globalScoreKey(it), 0) }
                .thenByDescending { prefs.getLong(globalLastKey(it), 0L) }
        )
    }

    private fun rememberGlobal(value: String) {
        val current = recentGlobal().toMutableList()
        current.removeAll { it.equals(value, ignoreCase = true) }
        current.add(0, value)
        val arr = JSONArray()
        current.take(256).forEach { arr.put(it) }
        prefs.edit().putString(KEY_GLOBAL, arr.toString()).putLong(globalLastKey(value), System.currentTimeMillis()).apply()
    }

    private fun recentGlobal(): List<String> {
        val raw = prefs.getString(KEY_GLOBAL, "[]") ?: "[]"
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotBlank()) add(v)
                }
            }
        }.getOrElse { emptyList() }
            .sortedWith(
                compareByDescending<String> { prefs.getInt(globalScoreKey(it), 0) }
                    .thenByDescending { prefs.getLong(globalLastKey(it), 0L) }
            )
    }

    private fun matchSentenceCase(candidate: String, previousWord: String?): String =
        if (previousWord == null && candidate == "i") "I" else candidate

    private fun listKey(context: String) = "list::$context"
    private fun scoreKey(context: String, value: String) = "score::$context::${value.lowercase()}"
    private fun contextLastKey(context: String, value: String) =
        "context_last::$context::${value.lowercase()}"
    private fun globalScoreKey(value: String) = "global_score::${value.lowercase()}"
    private fun globalLastKey(value: String) = "global_last::${value.lowercase()}"

    companion object {
        private const val FILE = "flickq_english_context_prediction"
        private const val KEY_GLOBAL = "global_recent"
    }
}
