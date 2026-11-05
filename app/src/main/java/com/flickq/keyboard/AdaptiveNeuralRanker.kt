package com.flickq.keyboard

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.util.Random
import kotlin.math.exp
import kotlin.math.tanh

/**
 * Tiny on-device neural reranker trained only from the user's explicit candidate
 * choices. It never sends learned data off-device. A 32 -> 16 -> 1 MLP is small
 * enough to update synchronously after a candidate tap while conversion itself
 * stays allocation-light.
 */
class AdaptiveNeuralRanker(context: Context) {
    private val modelFile = File(context.filesDir, MODEL_FILE)
    private val w1 = Array(HIDDEN) { FloatArray(INPUTS) }
    private val b1 = FloatArray(HIDDEN)
    private val w2 = FloatArray(HIDDEN)
    private var b2 = 0f

    init {
        if (!load()) initialize()
    }

    @Synchronized
    fun score(features: FloatArray): Double {
        if (features.size != INPUTS) return 0.0
        return forward(features).output
    }

    /** Pairwise logistic learning: preferred should score above rejected. */
    @Synchronized
    fun learnPair(preferred: FloatArray, rejected: FloatArray, strength: Int = 1) {
        learnPreference(preferred, listOf(rejected), strength)
    }

    /** Learn against several alternatives and persist once, avoiding UI-time I/O bursts. */
    @Synchronized
    fun learnPreference(preferred: FloatArray, rejected: List<FloatArray>, strength: Int = 1) {
        if (preferred.size != INPUTS) return
        val negatives = rejected.filter { it.size == INPUTS }.take(MAX_NEGATIVES)
        if (negatives.isEmpty()) return
        val steps = strength.coerceIn(1, MAX_STEPS)
        repeat(steps) {
            for (negative in negatives) updatePair(preferred, negative)
        }
        save()
    }

    private fun updatePair(preferred: FloatArray, rejected: FloatArray) {
        val pos = forward(preferred)
        val neg = forward(rejected)
        val diff = (pos.output - neg.output).coerceIn(-12.0, 12.0)
        val lossGrad = -1.0 / (1.0 + exp(diff)) // d[-log(sigmoid(diff))]/d(diff)
        val oldW2 = w2.clone()

        for (j in 0 until HIDDEN) {
            val grad = lossGrad * (pos.hidden[j] - neg.hidden[j]) + L2 * w2[j]
            w2[j] = clampWeight(w2[j] - (LEARNING_RATE * grad).toFloat())
        }
        b2 = clampWeight(b2 - (LEARNING_RATE * (lossGrad + L2 * b2)).toFloat())

        for (j in 0 until HIDDEN) {
            val posBack = lossGrad * oldW2[j] * (1.0 - pos.hidden[j] * pos.hidden[j])
            val negBack = -lossGrad * oldW2[j] * (1.0 - neg.hidden[j] * neg.hidden[j])
            for (k in 0 until INPUTS) {
                val grad = posBack * preferred[k] + negBack * rejected[k] + L2 * w1[j][k]
                w1[j][k] = clampWeight(w1[j][k] - (LEARNING_RATE * grad).toFloat())
            }
            val biasGrad = posBack + negBack + L2 * b1[j]
            b1[j] = clampWeight(b1[j] - (LEARNING_RATE * biasGrad).toFloat())
        }
    }

    @Synchronized
    fun reset() {
        initialize()
        save()
    }

    private data class Forward(val hidden: DoubleArray, val output: Double)

    private fun forward(features: FloatArray): Forward {
        val hidden = DoubleArray(HIDDEN)
        for (j in 0 until HIDDEN) {
            var sum = b1[j].toDouble()
            for (k in 0 until INPUTS) sum += w1[j][k] * features[k]
            hidden[j] = tanh(sum)
        }
        var output = b2.toDouble()
        for (j in 0 until HIDDEN) output += w2[j] * hidden[j]
        return Forward(hidden, output.coerceIn(-OUTPUT_CLAMP, OUTPUT_CLAMP))
    }

    private fun initialize() {
        val random = Random(SEED)
        for (j in 0 until HIDDEN) {
            for (k in 0 until INPUTS) {
                w1[j][k] = (((random.nextDouble() - 0.5) * 0.05) + if (k == j) 0.38 else 0.0).toFloat()
            }
            b1[j] = 0f
            w2[j] = ((random.nextDouble() - 0.5) * 0.05).toFloat()
        }
        b2 = 0f
    }

    private fun load(): Boolean = runCatching {
        if (!modelFile.isFile || modelFile.length() < 64) return@runCatching false
        DataInputStream(BufferedInputStream(modelFile.inputStream())).use { input ->
            if (input.readInt() != MAGIC || input.readInt() != VERSION) return@runCatching false
            if (input.readInt() != INPUTS || input.readInt() != HIDDEN) return@runCatching false
            for (j in 0 until HIDDEN) for (k in 0 until INPUTS) w1[j][k] = input.readFloat()
            for (j in 0 until HIDDEN) b1[j] = input.readFloat()
            for (j in 0 until HIDDEN) w2[j] = input.readFloat()
            b2 = input.readFloat()
        }
        true
    }.getOrDefault(false)

    private fun save() {
        runCatching {
            val tmp = File(modelFile.parentFile, "${modelFile.name}.tmp")
            DataOutputStream(BufferedOutputStream(tmp.outputStream())).use { output ->
                output.writeInt(MAGIC)
                output.writeInt(VERSION)
                output.writeInt(INPUTS)
                output.writeInt(HIDDEN)
                for (j in 0 until HIDDEN) for (k in 0 until INPUTS) output.writeFloat(w1[j][k])
                for (v in b1) output.writeFloat(v)
                for (v in w2) output.writeFloat(v)
                output.writeFloat(b2)
            }
            if (modelFile.exists()) modelFile.delete()
            if (!tmp.renameTo(modelFile)) {
                tmp.copyTo(modelFile, overwrite = true)
                tmp.delete()
            }
        }
    }

    private fun clampWeight(value: Float): Float = value.coerceIn(-WEIGHT_CLAMP, WEIGHT_CLAMP)

    companion object {
        const val INPUTS = 32
        private const val HIDDEN = 16
        private const val MODEL_FILE = "flickq_personal_neural_ranker_v1.bin"
        private const val MAGIC = 0x46514E4E // FQNN
        private const val VERSION = 2
        private const val SEED = 0x23560L
        private const val MAX_STEPS = 5
        private const val MAX_NEGATIVES = 8
        private const val LEARNING_RATE = 0.065
        private const val L2 = 0.00015
        private const val WEIGHT_CLAMP = 3.0f
        private const val OUTPUT_CLAMP = 6.0
    }
}
