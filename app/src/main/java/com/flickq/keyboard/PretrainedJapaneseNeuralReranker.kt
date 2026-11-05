package com.flickq.keyboard

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import android.util.Log
import tokenizers.Tokenizer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.nio.ShortBuffer
import kotlin.math.exp
import kotlin.math.ln

/**
 * Offline neural reranker backed by the real LLM-jp 3 150M model.
 *
 * The model bundled by the Termux builder is the INT8 ONNX conversion of
 * llm-jp/llm-jp-3-150m-instruct3. Its base model reports 2.1T seen tokens,
 * including well over one trillion Japanese pre-training tokens. This class
 * uses that already-trained language model only to score FlickQ's conversion
 * candidates; it never generates or uploads user text.
 *
 * The reranker is deliberately fail-open. If the large model is absent,
 * unsupported by the device, or inference fails, the existing local FlickQ
 * Fluency/corpus/personal model order is returned unchanged.
 */
class PretrainedJapaneseNeuralReranker(private val appContext: Context) {
    data class Status(
        val loaded: Boolean,
        val reason: String,
        val modelBytes: Long = 0L
    )

    private data class RuntimeState(
        val env: OrtEnvironment,
        val session: OrtSession,
        val tokenizer: Tokenizer,
        val inputInfo: Map<String, ai.onnxruntime.NodeInfo>,
        val vocabSize: Int
    )

    private data class EncodedCandidate(
        val text: String,
        val ids: LongArray,
        val candidateStart: Int,
        val candidateTokenCount: Int,
        val originalIndex: Int
    )

    @Volatile private var state: RuntimeState? = null
    @Volatile private var initAttempted = false
    @Volatile private var disabledReason = "not initialized"
    private val initLock = Any()

    fun status(): Status {
        val ready = state
        val file = File(appContext.noBackupFilesDir, RUNTIME_MODEL_RELATIVE_PATH)
        return Status(ready != null, if (ready != null) "ready" else disabledReason, file.length())
    }

    /**
     * Return length-normalized conditional log-probabilities for the front of the
     * candidate list.  This is exposed to the hybrid v2.38 ranker so the pretrained
     * LM can be combined with the statistical model and on-device personal model
     * instead of replacing their order wholesale.
     *
     * `null` means the model is unavailable/failed; callers must keep the local order.
     */
    fun scoreCandidates(
        contextText: String,
        candidates: List<String>,
        maxCandidates: Int = DEFAULT_TOP_K
    ): Map<String, Double>? {
        val clean = candidates.filter { it.isNotBlank() }.distinct()
        if (clean.size < 2 || Thread.currentThread().isInterrupted) return null
        val runtime = ensureLoaded() ?: return null
        val topCount = minOf(maxCandidates.coerceAtLeast(2), clean.size, MAX_BATCH)
        val head = clean.take(topCount)
        val scored = runCatching { scoreBatch(runtime, contextText, head) }
            .onFailure {
                disabledReason = "inference failed: ${it.javaClass.simpleName}: ${it.message.orEmpty()}"
                Log.w(TAG, disabledReason, it)
            }
            .getOrNull()
            ?: return null
        if (scored.size != head.size) return null
        return scored.toMap(LinkedHashMap())
    }

    /** Compatibility helper used by non-hybrid callers. */
    fun rerank(contextText: String, candidates: List<String>, maxCandidates: Int = DEFAULT_TOP_K): List<String> {
        val clean = candidates.filter { it.isNotBlank() }.distinct()
        if (clean.size < 2 || Thread.currentThread().isInterrupted) return clean
        val topCount = minOf(maxCandidates.coerceAtLeast(2), clean.size, MAX_BATCH)
        val head = clean.take(topCount)
        val tail = clean.drop(topCount)
        val scores = scoreCandidates(contextText, head, topCount) ?: return clean
        val reranked = head.sortedWith(
            compareByDescending<String> { scores[it] ?: Double.NEGATIVE_INFINITY }
                .thenBy { head.indexOf(it) }
        )
        return (reranked + tail).distinct()
    }

    private fun ensureLoaded(): RuntimeState? {
        state?.let { return it }
        if (initAttempted) return null
        synchronized(initLock) {
            state?.let { return it }
            if (initAttempted) return null
            initAttempted = true

            val loaded = runCatching {
                val modelFile = materializeModelAsset()
                val tokenizerBytes = appContext.assets.open(TOKENIZER_ASSET).use { it.readBytes() }
                require(tokenizerBytes.size >= MIN_TOKENIZER_BYTES) { "tokenizer asset is too small" }

                val tokenizer = Tokenizer.fromBytes(tokenizerBytes)
                val env = OrtEnvironment.getEnvironment()
                val options = OrtSession.SessionOptions().apply {
                    setIntraOpNumThreads(2)
                    setInterOpNumThreads(1)
                    setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
                }
                val session = try {
                    env.createSession(modelFile.absolutePath, options)
                } finally {
                    options.close()
                }
                val outputInfo = session.outputInfo[LOGITS_OUTPUT]?.info as? TensorInfo
                    ?: error("ONNX output '$LOGITS_OUTPUT' is missing")
                val shape = outputInfo.shape
                val vocab = shape.lastOrNull()?.takeIf { it > 0 }?.toInt() ?: EXPECTED_VOCAB_SIZE
                require(vocab >= 90_000) { "unexpected vocabulary size: $vocab" }

                val required = session.inputNames
                require(INPUT_IDS in required) { "input_ids is missing" }
                require(ATTENTION_MASK in required) { "attention_mask is missing" }
                RuntimeState(env, session, tokenizer, session.inputInfo, vocab)
            }.onFailure {
                disabledReason = "load failed: ${it.javaClass.simpleName}: ${it.message.orEmpty()}"
                Log.w(TAG, disabledReason, it)
            }.getOrNull()

            state = loaded
            // A new key can interrupt the first model copy. Allow a later idle
            // request to retry instead of disabling AI until the IME restarts.
            if (loaded == null && Thread.currentThread().isInterrupted) initAttempted = false
            if (loaded != null) disabledReason = "ready"
            return loaded
        }
    }

    /** Copy the uncompressed APK asset to a real file path exactly once. */
    private fun materializeModelAsset(): File {
        val dir = File(appContext.noBackupFilesDir, "flickq-neural")
        if (!dir.exists()) require(dir.mkdirs()) { "cannot create model directory" }
        val target = File(dir, RUNTIME_MODEL_FILE)
        if (target.isFile && target.length() >= MIN_MODEL_BYTES) return target

        val tmp = File(dir, "$RUNTIME_MODEL_FILE.part")
        tmp.delete()
        appContext.assets.open(MODEL_ASSET).use { input ->
            FileOutputStream(tmp).use { output ->
                val buffer = ByteArray(1024 * 1024)
                while (true) {
                    if (Thread.currentThread().isInterrupted) error("model copy interrupted")
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
                output.fd.sync()
            }
        }
        require(tmp.length() >= MIN_MODEL_BYTES) { "model asset is missing or truncated (${tmp.length()} bytes)" }
        if (target.exists()) target.delete()
        require(tmp.renameTo(target)) { "cannot finalize model file" }
        return target
    }

    private fun scoreBatch(runtime: RuntimeState, contextText: String, candidates: List<String>): List<Pair<String, Double>> {
        if (Thread.currentThread().isInterrupted) return emptyList()

        val contextIds = runtime.tokenizer
            .encode(contextText.takeLast(MAX_CONTEXT_CHARS), withSpecialTokens = false)
            .ids.asSequence().map { it.toLong() }.toList()
            .takeLast(MAX_CONTEXT_TOKENS)

        val encoded = ArrayList<EncodedCandidate>()
        candidates.forEachIndexed { index, candidate ->
            val ids = runtime.tokenizer.encode(candidate, withSpecialTokens = false)
                .ids.map { it.toLong() }
            val windows = HybridSearchSupport.tokenWindows(
                contextIds, ids, BOS_TOKEN_ID,
                MAX_CONTEXT_TOKENS, MAX_CANDIDATE_TOKENS, MAX_TOTAL_CANDIDATE_TOKENS
            ) ?: error("candidate exceeds complete neural scoring budget")
            windows.forEach { window ->
                encoded += EncodedCandidate(candidate, window.ids, window.targetStart, window.targetCount, index)
            }
        }
        val totals = DoubleArray(candidates.size)
        val counts = IntArray(candidates.size)
        // Micro-batches bound logits to ~2 * 81 * 99584 floats (~62 MiB).
        // Do not publish partial scores after cancellation or an inference failure.
        for (chunk in encoded.chunked(INFERENCE_BATCH)) {
            if (Thread.currentThread().isInterrupted) error("neural scoring interrupted")
            val scored = scoreEncodedBatch(runtime, chunk)
            chunk.zip(scored).forEach { (item, score) ->
                totals[item.originalIndex] += score.second * item.candidateTokenCount
                counts[item.originalIndex] += item.candidateTokenCount
            }
        }
        if (Thread.currentThread().isInterrupted) error("neural scoring interrupted")
        return candidates.mapIndexed { index, text ->
            require(counts[index] > 0)
            text to (totals[index] / counts[index] - index * LOCAL_ORDER_PRIOR)
        }
    }

    private fun scoreEncodedBatch(runtime: RuntimeState, encoded: List<EncodedCandidate>): List<Pair<String, Double>> {
        val batch = encoded.size
        val maxSeq = encoded.maxOf { it.ids.size }.coerceAtLeast(2)
        val inputIds = LongArray(batch * maxSeq) { PAD_TOKEN_ID }
        val attention = LongArray(batch * maxSeq)
        val positions = LongArray(batch * maxSeq)
        encoded.forEachIndexed { b, item ->
            item.ids.forEachIndexed { p, token ->
                val idx = b * maxSeq + p
                inputIds[idx] = token
                attention[idx] = 1L
                positions[idx] = p.toLong()
            }
        }

        val tensors = LinkedHashMap<String, OnnxTensor>()
        try {
            for ((name, nodeInfo) in runtime.inputInfo) {
                val info = nodeInfo.info as? TensorInfo ?: error("unsupported input type for $name")
                tensors[name] = when {
                    name == INPUT_IDS -> longTensor(runtime.env, inputIds, longArrayOf(batch.toLong(), maxSeq.toLong()))
                    name == ATTENTION_MASK -> longTensor(runtime.env, attention, longArrayOf(batch.toLong(), maxSeq.toLong()))
                    name == POSITION_IDS -> longTensor(runtime.env, positions, longArrayOf(batch.toLong(), maxSeq.toLong()))
                    name == CACHE_POSITION -> longTensor(
                        runtime.env,
                        LongArray(maxSeq) { it.toLong() },
                        longArrayOf(maxSeq.toLong())
                    )
                    name == USE_CACHE_BRANCH -> boolTensor(runtime.env, false)
                    name.startsWith("past_key_values.") -> emptyPastTensor(runtime.env, info, batch)
                    else -> error("unsupported ONNX input: $name shape=${info.shape.contentToString()} type=${info.type}")
                }
            }

            runtime.session.run(tensors, setOf(LOGITS_OUTPUT)).use { result ->
                val logits = result.get(LOGITS_OUTPUT).orElseThrow { IllegalStateException("logits output missing") } as? OnnxTensor
                    ?: error("logits is not a tensor")
                val shape = (logits.info as? TensorInfo)?.shape ?: longArrayOf(batch.toLong(), maxSeq.toLong(), runtime.vocabSize.toLong())
                val vocab = shape.lastOrNull()?.takeIf { it > 0 }?.toInt() ?: runtime.vocabSize
                val seq = shape.getOrNull(shape.size - 2)?.takeIf { it > 0 }?.toInt() ?: maxSeq
                require(vocab == runtime.vocabSize || vocab >= 90_000) { "unexpected logits vocab: $vocab" }
                val data = logits.floatBuffer ?: error("float logits unavailable")

                return encoded.mapIndexed { b, item ->
                    var total = 0.0
                    var used = 0
                    for (j in 0 until item.candidateTokenCount) {
                        if (Thread.currentThread().isInterrupted) error("neural scoring interrupted")
                        val tokenPos = item.candidateStart + j
                        val predictPos = tokenPos - 1
                        require(predictPos in 0 until seq) { "incomplete logits sequence" }
                        val tokenId = item.ids[tokenPos].toInt()
                        require(tokenId in 0 until vocab) { "token outside model vocabulary" }
                        val base = (b * seq + predictPos) * vocab
                        total += logProbability(data, base, vocab, tokenId)
                        used++
                    }
                    val avg = if (used > 0) total / used.toDouble() else Double.NEGATIVE_INFINITY
                    require(avg.isFinite()) { "non-finite neural score" }
                    item.text to avg
                }
            }
        } finally {
            tensors.values.forEach { runCatching { it.close() } }
        }
    }

    /** Exact log-softmax(target), reading logits directly from the native tensor buffer. */
    private fun logProbability(buffer: FloatBuffer, base: Int, vocab: Int, target: Int): Double {
        var max = Double.NEGATIVE_INFINITY
        for (i in 0 until vocab) {
            val v = buffer.get(base + i).toDouble()
            if (v > max) max = v
        }
        if (!max.isFinite()) return -100.0
        var sum = 0.0
        for (i in 0 until vocab) sum += exp(buffer.get(base + i).toDouble() - max)
        val targetLogit = buffer.get(base + target).toDouble()
        return targetLogit - max - ln(sum.coerceAtLeast(1e-30))
    }

    private fun longTensor(env: OrtEnvironment, values: LongArray, shape: LongArray): OnnxTensor =
        OnnxTensor.createTensor(env, LongBuffer.wrap(values), shape)

    private fun boolTensor(env: OrtEnvironment, value: Boolean): OnnxTensor {
        val buffer = ByteBuffer.allocateDirect(1).order(ByteOrder.nativeOrder())
        buffer.put(if (value) 1.toByte() else 0.toByte())
        buffer.flip()
        return OnnxTensor.createTensor(env, buffer, longArrayOf(1L), OnnxJavaType.BOOL)
    }

    private fun emptyPastTensor(env: OrtEnvironment, info: TensorInfo, batch: Int): OnnxTensor {
        val original = info.shape
        val shape = if (original.size == 4) {
            longArrayOf(
                batch.toLong(),
                original[1].takeIf { it > 0 } ?: NUM_KV_HEADS.toLong(),
                0L,
                original[3].takeIf { it > 0 } ?: HEAD_DIM.toLong()
            )
        } else {
            original.mapIndexed { index, dim ->
                when {
                    index == 0 -> batch.toLong()
                    dim > 0 -> dim
                    else -> 0L
                }
            }.toLongArray()
        }

        return when (info.type) {
            OnnxJavaType.FLOAT -> OnnxTensor.createTensor(env, FloatBuffer.allocate(0), shape)
            OnnxJavaType.FLOAT16, OnnxJavaType.BFLOAT16 -> OnnxTensor.createTensor(
                env,
                ShortBuffer.allocate(0),
                shape,
                info.type
            )
            else -> error("unsupported past tensor type: ${info.type}")
        }
    }

    companion object {
        private const val TAG = "FlickQ.PretrainedLM"
        private const val MODEL_ASSET = "neural/llm-jp-3-150m-instruct3-int8.onnx"
        private const val TOKENIZER_ASSET = "neural/tokenizer.json"
        private const val RUNTIME_MODEL_RELATIVE_PATH = "flickq-neural/llm-jp-3-150m-instruct3-int8.onnx"
        private const val RUNTIME_MODEL_FILE = "llm-jp-3-150m-instruct3-int8.onnx"
        private const val MIN_MODEL_BYTES = 140_000_000L
        private const val MIN_TOKENIZER_BYTES = 5_000_000

        private const val INPUT_IDS = "input_ids"
        private const val ATTENTION_MASK = "attention_mask"
        private const val POSITION_IDS = "position_ids"
        private const val CACHE_POSITION = "cache_position"
        private const val USE_CACHE_BRANCH = "use_cache_branch"
        private const val LOGITS_OUTPUT = "logits"

        private const val BOS_TOKEN_ID = 1L
        private const val PAD_TOKEN_ID = 4L
        private const val EXPECTED_VOCAB_SIZE = 99_584
        private const val NUM_KV_HEADS = 8
        private const val HEAD_DIM = 64
        private const val MAX_CONTEXT_CHARS = 120
        private const val MAX_CONTEXT_TOKENS = 32
        private const val MAX_CANDIDATE_TOKENS = 48
        private const val MAX_TOTAL_CANDIDATE_TOKENS = 512
        private const val INFERENCE_BATCH = 2
        private const val MAX_BATCH = 6
        private const val DEFAULT_TOP_K = 6
        private const val LOCAL_ORDER_PRIOR = 0.08
    }
}
