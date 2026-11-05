package com.flickq.keyboard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray

/**
 * Lightweight English prediction with adaptive learning.
 *
 * v2.8 adds:
 *  - global frequency + recency learning, not only per-prefix scoring
 *  - learned words remain available even when they are not in the bundled list
 *  - next-word (bigram) learning from what the user actually types/selects
 *  - typed words are learned when a word is finished with space/punctuation/enter
 */
class EnglishPredictor(context: Context) {
    private val learning: SharedPreferences =
        context.getSharedPreferences("flickq_english_learning", Context.MODE_PRIVATE)

    fun candidates(prefix: String, previousWord: String? = null): List<String> {
        val p = prefix.lowercase()
        val result = LinkedHashSet<String>()

        if (p.isNotEmpty()) {
            val pool = LinkedHashSet<String>()
            learnedWords().forEach { pool += it }
            words.forEach { pool += it }

            // Exact/prefix matches stay first. A word typed only once does not
            // immediately dominate built-in vocabulary; repeated use promotes it.
            pool.asSequence()
                .filter { it.startsWith(p, ignoreCase = true) && !it.equals(p, ignoreCase = true) }
                .sortedWith(
                    compareByDescending<String> { reliabilityScore(it) }
                        .thenByDescending { combinedScore(p, it) }
                        .thenByDescending { globalLastUsed(it) }
                        .thenBy { it.length }
                )
                .take(20)
                .forEach { result += matchCase(prefix, it) }

            // SwiftKey-like close-match behavior: common 1-edit mistakes such as
            // transposed letters, a missing/extra letter, or a neighboring-key typo
            // can still produce a correction without replacing strong exact matches.
            if (p.length >= 2) {
                closeMatchCandidates(p, pool)
                    .take(6)
                    .forEach { result += matchCase(prefix, it) }

                // Infer a missing space for a merged pair such as "thankyou".
                inferSpaceCandidates(p)
                    .take(3)
                    .forEach { result += matchCase(prefix, it) }
            }
        } else {
            val prev = previousWord?.lowercase()
            learnedNextWords(prev).forEach { result += matchCaseForSentence(it, previousWord) }
            nextWords[prev].orEmpty().forEach { result += it }
            learnedWords()
                .filter { globalScore(it) >= PERSONAL_PROMOTION_THRESHOLD }
                .sortedWith(
                    compareByDescending<String> { globalScore(it) }
                        .thenByDescending { globalLastUsed(it) }
                )
                .take(8)
                .forEach { result += it }
            if (previousWord == null) nextWords[null].orEmpty().forEach { result += it }
        }
        return result.take(24)
    }

    /** Learn a prediction the user tapped. */
    fun learn(prefix: String, candidate: String, previousWord: String? = null) {
        if (candidate.isBlank()) return
        val normalized = candidate.trim()
        val prefixKey = prefix.lowercase()
        val now = System.currentTimeMillis()

        val prefixScoreKey = "score::$prefixKey::${normalized.lowercase()}"
        val oldPrefix = learning.getInt(prefixScoreKey, 0)
        val globalKey = globalScoreKey(normalized)
        val oldGlobal = learning.getInt(globalKey, 0)

        learning.edit()
            .putInt(prefixScoreKey, (oldPrefix + 4).coerceAtMost(1_000_000))
            .putInt(globalKey, (oldGlobal + 3).coerceAtMost(1_000_000))
            .putLong(globalLastKey(normalized), now)
            .apply()

        rememberWord(normalized)
        previousWord?.takeIf { it.isNotBlank() }?.let { learnNextPair(it, normalized, weight = 3) }
    }

    /** Learn a word the user typed manually rather than selecting from candidates. */
    fun learnTypedWord(word: String, previousWord: String? = null) {
        val normalized = word.trim().trim('’', '\'', '-', '–', '—')
        if (normalized.length < 2 || normalized.none { it.isLetter() }) return
        val key = globalScoreKey(normalized)
        val old = learning.getInt(key, 0)
        learning.edit()
            .putInt(key, (old + 1).coerceAtMost(1_000_000))
            .putLong(globalLastKey(normalized), System.currentTimeMillis())
            .apply()
        rememberWord(normalized)
        previousWord?.takeIf { it.isNotBlank() }?.let { learnNextPair(it, normalized, weight = 1) }
    }

    fun clearLearning() {
        learning.edit().clear().apply()
    }

    private fun reliabilityScore(candidate: String): Int {
        val lower = candidate.lowercase()
        return when {
            lower in builtInWordSet -> 3
            globalScore(candidate) >= PERSONAL_PROMOTION_THRESHOLD -> 2
            globalScore(candidate) > 0 -> 1
            else -> 0
        }
    }

    private fun closeMatchCandidates(prefix: String, pool: Collection<String>): List<String> =
        pool.asSequence()
            .filter { candidate ->
                val lower = candidate.lowercase()
                lower != prefix &&
                    kotlin.math.abs(lower.length - prefix.length) <= 1 &&
                    isCloseMatch(prefix, lower)
            }
            .sortedWith(
                compareByDescending<String> { reliabilityScore(it) }
                    .thenByDescending { globalScore(it) }
                    .thenByDescending { globalLastUsed(it) }
                    .thenBy { it.length }
            )
            .distinctBy { it.lowercase() }
            .toList()

    private fun isCloseMatch(a: String, b: String): Boolean {
        if (a == b) return false
        if (kotlin.math.abs(a.length - b.length) > 1) return false

        if (a.length == b.length) {
            val diffs = a.indices.filter { a[it] != b[it] }
            if (diffs.size == 1) {
                val i = diffs[0]
                return areKeyboardNeighbors(a[i], b[i]) || true
            }
            if (diffs.size == 2) {
                val i = diffs[0]
                val j = diffs[1]
                return j == i + 1 && a[i] == b[j] && a[j] == b[i]
            }
            return false
        }

        val shorter = if (a.length < b.length) a else b
        val longer = if (a.length < b.length) b else a
        var i = 0
        var j = 0
        var skipped = 0
        while (i < shorter.length && j < longer.length) {
            if (shorter[i] == longer[j]) {
                i++
                j++
            } else {
                skipped++
                if (skipped > 1) return false
                j++
            }
        }
        return true
    }

    private fun areKeyboardNeighbors(a: Char, b: Char): Boolean {
        if (a == b) return true
        val aa = a.lowercaseChar()
        val bb = b.lowercaseChar()
        return qwertyNeighbors[aa]?.contains(bb) == true
    }

    private fun inferSpaceCandidates(prefix: String): List<String> {
        if (prefix.length !in 4..24) return emptyList()
        val out = ArrayList<String>()
        for (split in 2 until prefix.length - 1) {
            val left = prefix.substring(0, split)
            val right = prefix.substring(split)
            if (left in builtInWordSet && right in builtInWordSet) {
                out += "$left $right"
            }
        }
        return out
    }

    private fun combinedScore(prefix: String, candidate: String): Long {
        val prefixScore = learning.getInt("score::$prefix::${candidate.lowercase()}", 0)
        val global = globalScore(candidate)
        val promotion = if (global >= PERSONAL_PROMOTION_THRESHOLD) 50_000L else 0L
        return promotion +
            prefixScore.toLong() * 10_000L +
            global.toLong() * 100L +
            (globalLastUsed(candidate) / 86_400_000L).coerceAtMost(10_000L)
    }

    private fun globalScore(candidate: String): Int =
        learning.getInt(globalScoreKey(candidate), 0)

    private fun globalLastUsed(candidate: String): Long =
        learning.getLong(globalLastKey(candidate), 0L)

    private fun globalScoreKey(candidate: String) = "global::${candidate.lowercase()}"
    private fun globalLastKey(candidate: String) = "global_last::${candidate.lowercase()}"
    private fun learnedWordsKey() = "learned_words"
    private fun nextListKey(previous: String?) = "next::${previous?.lowercase().orEmpty()}"
    private fun nextScoreKey(previous: String, candidate: String) =
        "next_score::${previous.lowercase()}::${candidate.lowercase()}"

    private fun rememberWord(word: String) {
        val current = learnedWords().toMutableList()
        current.removeAll { it.equals(word, ignoreCase = true) }
        current.add(0, word)
        val array = JSONArray()
        current.take(512).forEach { array.put(it) }
        learning.edit().putString(learnedWordsKey(), array.toString()).apply()
    }

    private fun learnedWords(): List<String> {
        val raw = learning.getString(learnedWordsKey(), "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val value = array.optString(i).trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
        }.getOrElse { emptyList() }
    }

    private fun learnNextPair(previous: String, candidate: String, weight: Int) {
        val p = previous.lowercase()
        val c = candidate.trim()
        if (c.isBlank()) return
        val scoreKey = nextScoreKey(p, c)
        val old = learning.getInt(scoreKey, 0)
        learning.edit().putInt(scoreKey, (old + weight).coerceAtMost(1_000_000)).apply()

        val current = learnedNextWords(p).toMutableList()
        current.removeAll { it.equals(c, ignoreCase = true) }
        current.add(0, c)
        val array = JSONArray()
        current.take(64).forEach { array.put(it) }
        learning.edit().putString(nextListKey(p), array.toString()).apply()
    }

    private fun learnedNextWords(previous: String?): List<String> {
        if (previous.isNullOrBlank()) return emptyList()
        val p = previous.lowercase()
        val raw = learning.getString(nextListKey(p), "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val value = array.optString(i).trim()
                    if (value.isNotEmpty()) add(value)
                }
            }
        }.getOrElse { emptyList() }
            .sortedWith(compareByDescending<String> { learning.getInt(nextScoreKey(p, it), 0) })
    }

    private fun matchCase(prefix: String, candidate: String): String = when {
        prefix.isNotEmpty() && prefix.all { it.isUpperCase() } -> candidate.uppercase()
        prefix.firstOrNull()?.isUpperCase() == true -> candidate.replaceFirstChar { it.uppercase() }
        else -> candidate
    }

    private fun matchCaseForSentence(candidate: String, previousWord: String?): String {
        return if (previousWord == null && candidate == "i") "I" else candidate
    }

    private val builtInWordSet: Set<String> by lazy {
        words.map { it.lowercase() }.toHashSet()
    }

    private val qwertyNeighbors: Map<Char, Set<Char>> = mapOf(
        'q' to setOf('w', 'a'),
        'w' to setOf('q', 'e', 'a', 's'),
        'e' to setOf('w', 'r', 's', 'd'),
        'r' to setOf('e', 't', 'd', 'f'),
        't' to setOf('r', 'y', 'f', 'g'),
        'y' to setOf('t', 'u', 'g', 'h'),
        'u' to setOf('y', 'i', 'h', 'j'),
        'i' to setOf('u', 'o', 'j', 'k'),
        'o' to setOf('i', 'p', 'k', 'l'),
        'p' to setOf('o', 'l'),
        'a' to setOf('q', 'w', 's', 'z'),
        's' to setOf('w', 'e', 'a', 'd', 'z', 'x'),
        'd' to setOf('e', 'r', 's', 'f', 'x', 'c'),
        'f' to setOf('r', 't', 'd', 'g', 'c', 'v'),
        'g' to setOf('t', 'y', 'f', 'h', 'v', 'b'),
        'h' to setOf('y', 'u', 'g', 'j', 'b', 'n'),
        'j' to setOf('u', 'i', 'h', 'k', 'n', 'm'),
        'k' to setOf('i', 'o', 'j', 'l', 'm'),
        'l' to setOf('o', 'p', 'k'),
        'z' to setOf('a', 's', 'x'),
        'x' to setOf('s', 'd', 'z', 'c'),
        'c' to setOf('d', 'f', 'x', 'v'),
        'v' to setOf('f', 'g', 'c', 'b'),
        'b' to setOf('g', 'h', 'v', 'n'),
        'n' to setOf('h', 'j', 'b', 'm'),
        'm' to setOf('j', 'k', 'n')
    )

    companion object {
        private const val PERSONAL_PROMOTION_THRESHOLD = 3
        private val words: List<String> = """
            a able about above actually after again against all almost also always am amazing an and android another any anyone anything app apple are around as ask at awesome
            back be because been before being best better between big bit both build but by
            can cannot care change chat check clear click come could current
            day did different do does doing done down download
            each easy else end english enough even ever every everyone everything exactly
            fast feel few find first flick flickq for from full function
            game get give go going good got great
            had happen has have he help her here hey hi him his home how
            i if in input install into is it its
            japanese just
            keep keyboard kind know
            language last later learn left let like little long look love
            make many may me mean message might mode more most much must my
            need never new next nice no not nothing now
            of off offline ok okay old on once one online only open option or other our out over
            people phone please prediction problem probably put
            really right run
            same say screen search see send set setting should show simple so some something soon space start still stop sure switch
            take termux text than thank thanks that the their them then there these they thing think this those through time to today too try turn two type
            under up update use used useful using
            very
            want was way we well were what when where which while who why will with without word work would write
            yeah yes you your
            hello hey hi thanks thank sorry please welcome morning afternoon evening night today tomorrow yesterday
            microsoft swiftkey google gboard emoji clipboard paste theme dark light size japanese english qwerty symbol symbols cursor backspace shift capslock
        """.trimIndent().split(Regex("\\s+")).distinct().sorted()

        private val nextWords: Map<String?, List<String>> = mapOf(
            "i" to listOf("am", "have", "think", "want", "need", "will"),
            "you" to listOf("are", "can", "have", "know", "want", "will"),
            "we" to listOf("are", "can", "have", "need", "should", "will"),
            "it" to listOf("is", "was", "will", "can", "looks"),
            "thank" to listOf("you"),
            "thanks" to listOf("for"),
            "good" to listOf("morning", "night", "idea", "luck"),
            "how" to listOf("are", "do", "is", "can"),
            "what" to listOf("is", "are", "do", "does", "about"),
            "can" to listOf("you", "we", "I"),
            "please" to listOf("check", "send", "help", "try"),
            "flickq" to listOf("keyboard", "is", "settings"),
            null to listOf("I", "The", "This", "It", "You")
        )
    }
}
