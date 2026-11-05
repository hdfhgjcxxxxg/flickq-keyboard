package com.flickq.keyboard

import android.content.Context
import org.json.JSONArray
import kotlin.math.ln

/** Independent, bounded on-device word-transition model. No SwiftKey binaries. */
internal class JapaneseSequenceModel(context: Context) {
    private val prefs = context.getSharedPreferences("flickq_japanese_sequences_v1", Context.MODE_PRIVATE)
    private val counts = LinkedHashMap<String, Int>()

    init {
        runCatching {
            val rows = JSONArray(prefs.getString("pairs", "[]") ?: "[]")
            for (i in 0 until minOf(rows.length(), LIMIT)) {
                val row = rows.optJSONArray(i) ?: continue
                val key = row.optString(0)
                val count = row.optInt(1, 0)
                if (key.isNotBlank() && key.length <= 361 && count > 0) counts[key] = count.coerceAtMost(100)
            }
        }
    }

    @Synchronized fun snapshot(): Map<String, Int> = HashMap(counts)

    /** Bounded in-memory lookup; prediction never loads a neural model or writes storage. */
    @Synchronized fun next(previous: String): Map<String, Int> {
        if (previous.isBlank() || previous.any { it in BOUNDARIES }) return emptyMap()
        val prefix = previous + '\u001f'
        return counts.entries.asSequence().filter { it.key.startsWith(prefix) }
            .associate { it.key.substring(prefix.length) to it.value }
    }

    @Synchronized fun learn(terms: List<String>) {
        var changed = false
        for ((previous, next) in terms.zipWithNext()) {
            if (previous.isBlank() || next.isBlank() || previous.length > 180 || next.length > 180) continue
            if (previous.any { it in BOUNDARIES } || next.any { it in BOUNDARIES }) continue
            val key = key(previous, next)
            val count = counts.remove(key) ?: 0
            counts[key] = (count + 1).coerceAtMost(100)
            while (counts.size > LIMIT) counts.remove(counts.keys.first())
            changed = true
        }
        if (changed) persist()
    }

    @Synchronized fun clear() { counts.clear(); prefs.edit().clear().apply() }

    private fun persist() {
        val rows = JSONArray()
        counts.forEach { (key, count) -> rows.put(JSONArray().put(key).put(count)) }
        prefs.edit().putString("pairs", rows.toString()).apply()
    }

    companion object {
        private const val LIMIT = 1024
        private const val BOUNDARIES = "。！？!?\n\r\u001f"
        private fun key(previous: String, next: String) = previous + '\u001f' + next
        fun bonus(snapshot: Map<String, Int>, previous: String?, next: String): Double {
            if (previous.isNullOrBlank()) return 0.0
            val count = snapshot[key(previous, next)] ?: return 0.0
            return (0.25 * ln(1.0 + count)).coerceAtMost(0.8)
        }
    }
}
