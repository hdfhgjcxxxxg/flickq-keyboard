package com.flickq.keyboard

import android.content.Context
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.text.Normalizer
import kotlin.math.ln

/** Fixed-memory word 1..3-gram statistics, newly counted from FineWeb2 Japanese.
 * Hash collisions and runtime/training segmentation differences make this an
 * auxiliary ranking signal, never an authority for inventing kanji candidates.
 */
class WordCorpusLanguageModel private constructor(
    val trainingWords: Long,
    val trainingDocuments: Long,
    private val tables: Array<IntArray>,
    private val totals: LongArray
) {
    private val mask = tables[0].size - 1

    fun score(context: List<String>, candidate: List<String>): Double {
        val history = ArrayList<Int>(3)
        var sum = 0.0
        var weights = 0.0
        fun accept(raw: String, evaluate: Boolean) {
            val token = Normalizer.normalize(raw, Normalizer.Form.NFKC)
            if (!token.codePoints().anyMatch { c ->
                c in 48..57 || c in 65..90 || c in 97..122 ||
                    c in 0x3041..0x3096 || c in 0x30a1..0x30fa ||
                    c in 0x3400..0x9fff || c in 0x20000..0x3134f
            }) { history.clear(); return }
            var hash = 0x811c9dc5.toInt()
            for (b in token.toByteArray(Charsets.UTF_8)) hash = (hash xor (b.toInt() and 255)) * 0x01000193
            history.add(hash)
            if (history.size > 3) history.removeAt(0)
            if (!evaluate) return
            for (order in 1..history.size) {
                var key = 0x811c9dc5.toInt()
                for (j in history.size - order until history.size) {
                    for (shift in 0..24 step 8) key = (key xor ((history[j] ushr shift) and 255)) * 0x01000193
                }
                val count = tables[order - 1][key and mask].toLong() and 0xffffffffL
                val mean = totals[order - 1].toDouble() / tables[0].size
                val weight = order.toDouble()
                sum += weight * ln((count + 1.0) / (mean + 1.0)).coerceIn(-3.0, 3.0)
                weights += weight
            }
        }
        context.takeLast(2).forEach { accept(it, false) }
        candidate.take(64).forEach { accept(it, true) }
        return if (weights == 0.0) 0.0 else sum / weights
    }

    companion object {
        fun load(context: Context): WordCorpusLanguageModel? = runCatching {
            context.assets.open("jp_billion_word_lm.bin").use(::load)
        }.getOrNull()

        internal fun load(input: InputStream): WordCorpusLanguageModel {
            DataInputStream(BufferedInputStream(input)).use { data ->
                val magic = ByteArray(8); data.readFully(magic)
                require(magic.contentEquals(byteArrayOf(70, 81, 87, 76, 49, 0, 0, 0)))
                require(data.readInt() == 1)
                val bits = data.readInt(); require(bits in 8..20)
                require(data.readInt() == 1 && data.readInt() == 3)
                val words = data.readLong(); val documents = data.readLong()
                require(words >= 0 && documents >= 0)
                val totals = LongArray(3)
                val tables = Array(3) { index ->
                    totals[index] = data.readLong(); require(totals[index] >= 0)
                    IntArray(1 shl bits) { data.readInt() }
                }
                require(totals[0] == words)
                require(data.read() == -1)
                return WordCorpusLanguageModel(words, documents, tables, totals)
            }
        }
    }
}
