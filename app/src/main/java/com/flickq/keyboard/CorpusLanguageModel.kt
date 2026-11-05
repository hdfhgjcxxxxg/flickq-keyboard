package com.flickq.keyboard

import android.content.Context
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.InputStream
import java.text.Normalizer
import kotlin.math.ln

/**
 * Compact, fixed-memory statistical character n-gram language model.
 *
 * The bundled model is intentionally small, but the model format/trainer is
 * streaming and can be trained from very large corpora (including billion-unit
 * corpora) without changing the Android runtime implementation. The APK never
 * claims a corpus size that is not recorded in the model header.
 */
class CorpusLanguageModel private constructor(
    val metadata: Metadata,
    private val tables: Array<IntArray>,
    private val totals: LongArray
) {
    data class Metadata(
        val version: Int,
        val bucketBits: Int,
        val minOrder: Int,
        val maxOrder: Int,
        val trainingUnits: Long,
        val trainingLines: Long
    )

    private val bucketMask = (1 shl metadata.bucketBits) - 1
    private val bucketCount = 1 shl metadata.bucketBits

    /**
     * Relative contextual log-frequency score. 0 ~= average hashed n-gram
     * frequency in the training corpus; positive is more corpus-like.
     */
    fun score(context: String, candidate: String): Double {
        val cand = normalize(candidate)
        if (cand.isEmpty()) return 0.0
        val ctx = normalize(context).takeLast(MAX_CONTEXT_CHARS)
        val combined = ctx + cand
        val candidateStart = ctx.length
        var weighted = 0.0
        var weightTotal = 0.0

        for (end in candidateStart until combined.length) {
            for (order in metadata.minOrder..metadata.maxOrder) {
                val start = end - order + 1
                if (start < 0) continue
                val tableIndex = order - metadata.minOrder
                val bucket = hashUtf16(combined, start, end + 1) and bucketMask
                val count = tables[tableIndex][bucket].toLong() and 0xffffffffL
                val mean = totals[tableIndex].toDouble() / bucketCount.toDouble()
                // Hash collisions create a floor. Relative-to-mean scoring is
                // robust to that floor and remains useful across corpus sizes.
                val signal = ln((count + 1.0) / (mean + 1.0)).coerceIn(-MAX_SIGNAL, MAX_SIGNAL)
                val w = ORDER_WEIGHTS.getOrElse(order) { 1.0 }
                weighted += signal * w
                weightTotal += w
            }
        }
        return if (weightTotal == 0.0) 0.0 else weighted / weightTotal
    }

    fun surfaceScore(candidate: String): Double = score("", candidate)

    companion object {
        private const val ASSET_NAME = "jp_corpus_lm_v1.bin"
        private val MAGIC = byteArrayOf('F'.code.toByte(), 'Q'.code.toByte(), 'L'.code.toByte(), 'M'.code.toByte(), '1'.code.toByte(), 0, 0, 0)
        private const val MAX_CONTEXT_CHARS = 48
        private const val MAX_SIGNAL = 5.0
        private val ORDER_WEIGHTS = doubleArrayOf(0.0, 0.0, 0.35, 0.60, 0.82, 1.0, 1.10)

        fun load(context: Context, assetName: String = ASSET_NAME): CorpusLanguageModel? = runCatching {
            context.assets.open(assetName).use(::load)
        }.getOrNull()

        internal fun load(input: InputStream): CorpusLanguageModel {
            DataInputStream(BufferedInputStream(input)).use { data ->
                val magic = ByteArray(MAGIC.size)
                data.readFully(magic)
                require(magic.contentEquals(MAGIC)) { "Invalid FlickQ corpus LM magic" }
                val version = data.readInt()
                val bucketBits = data.readInt()
                val minOrder = data.readInt()
                val maxOrder = data.readInt()
                val units = data.readLong()
                val lines = data.readLong()
                require(version == 1) { "Unsupported FlickQ corpus LM version: $version" }
                require(bucketBits in 8..20) { "Invalid bucketBits: $bucketBits" }
                require(minOrder in 1..6 && maxOrder in minOrder..6) { "Invalid n-gram order" }
                val buckets = 1 shl bucketBits
                val tableCount = maxOrder - minOrder + 1
                val totals = LongArray(tableCount)
                val tables = Array(tableCount) { IntArray(buckets) }
                for (tableIndex in 0 until tableCount) {
                    totals[tableIndex] = data.readLong()
                    val table = tables[tableIndex]
                    for (i in 0 until buckets) table[i] = data.readInt()
                }
                return CorpusLanguageModel(
                    Metadata(version, bucketBits, minOrder, maxOrder, units, lines),
                    tables,
                    totals
                )
            }
        }

        private fun normalize(text: String): String {
            if (text.isEmpty()) return ""
            val nfkc = Normalizer.normalize(text, Normalizer.Form.NFKC)
            val out = StringBuilder(nfkc.length)
            var previousSpace = false
            for (ch in nfkc) {
                if (ch.isWhitespace()) {
                    if (!previousSpace) out.append(' ')
                    previousSpace = true
                } else if (!ch.isISOControl()) {
                    out.append(ch)
                    previousSpace = false
                }
            }
            return out.toString().trim()
        }

        /** FNV-1a over UTF-16 code units, serialized little-endian per code unit. */
        private fun hashUtf16(text: String, start: Int, end: Int): Int {
            var hash = 0x811c9dc5.toInt()
            for (i in start until end) {
                val code = text[i].code
                hash = (hash xor (code and 0xff)) * 0x01000193
                hash = (hash xor ((code ushr 8) and 0xff)) * 0x01000193
            }
            return hash
        }
    }
}
