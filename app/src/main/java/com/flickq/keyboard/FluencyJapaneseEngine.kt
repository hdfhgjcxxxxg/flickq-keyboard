package com.flickq.keyboard

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import java.io.BufferedReader
import java.io.InputStreamReader
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.tanh

/**
 * FlickQ Japanese conversion engine rebuilt from scratch around the architecture
 * observable in the user-supplied Microsoft SwiftKey 9.13.14.5 APK.
 *
 * This is a clean-room implementation.  It does NOT load, copy, redistribute or
 * call SwiftKey's proprietary libfluency-java-internal.so, language packs,
 * dictionaries or model files.  The APK was used only to understand externally
 * observable architecture, JNI surface and configuration parameters.
 *
 * Pipeline used here:
 *   normalized input -> stochastic candidate lattice -> static language prior
 *   + dynamic term model + context n-gram model -> result filtering.
 *
 * Result families deliberately mirror observable Fluency metadata:
 *   exact, close-match/keypress-corrected, prefix, partial, multi-term,
 *   katakana and verbatim.
 */
class FluencyJapaneseEngine(context: Context) {
    private enum class Kind {
        USER_EXACT,
        DYNAMIC_EXACT,
        STATIC_EXACT,
        INFLECTED_EXACT,
        MULTI_TERM,
        CLOSE_MATCH,
        PREFIX,
        PARTIAL,
        KATAKANA,
        VERBATIM
    }

    private data class Lexeme(
        val reading: String,
        val surface: String,
        val rank: Int,
        val generateInflections: Boolean = true,
        val sourceRankOffset: Int = 0
    )

    private data class Candidate(
        val text: String,
        val kind: Kind,
        val reading: String,
        val staticRank: Int = 0,
        val inputLogProbability: Double = 0.0,
        val languageLogPrior: Double = 0.0,
        val extraChars: Int = 0,
        val termCount: Int = 1,
        val termSurfaces: List<String> = emptyList(),
        val sourceOrder: Int = 0
    )

    private data class ScoredCandidate(
        val candidate: Candidate,
        val score: Double
    )

    private data class BeamState(
        val pos: Int,
        val text: String,
        val terms: List<String>,
        val lexicalTerms: Int,
        val fallbackChars: Int,
        val logProbability: Double,
        val sourceOrder: Int
    )

    private data class EditState(
        val score: Double,
        val corrections: Int
    )

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREF_FILE, Context.MODE_PRIVATE)
    private val userDictionary = UserDictionaryStore(context)
    private val sequenceModel = JapaneseSequenceModel(context)
    private val segmentHistory = LinkedHashMap<String, List<String>>()
    private val corpusLanguageModel = CorpusLanguageModel.load(context)
    private val dialogueCorpusLanguageModel = CorpusLanguageModel.load(context, "jp_dialogue_corpus.bin")
    private val webCorpusLanguageModel = CorpusLanguageModel.load(context, "jp_web_corpus_lm_v1.bin")
    // First access is full background ranking; fast/preview paths never load these.
    private val billionCharacterModel by lazy { CorpusLanguageModel.load(context, "jp_billion_char_lm.bin") }
    private val billionWordModel by lazy { WordCorpusLanguageModel.load(context) }

    private val adaptiveNeuralRanker = AdaptiveNeuralRanker(context)
    private val pretrainedNeuralReranker = PretrainedJapaneseNeuralReranker(context.applicationContext)

    private val exact = LinkedHashMap<String, MutableList<Lexeme>>()
    private val inflectedExact = LinkedHashMap<String, MutableList<Lexeme>>()
    private val coreLexemes = ArrayList<Lexeme>()
    private val allReadings = ArrayList<String>()
    private val prefixBuckets = HashMap<Char, MutableList<String>>()
    private val prefix2Buckets = HashMap<String, MutableList<String>>()
    private var maxLexiconReadingLength = 1
    private val surfacePrior = HashMap<String, Int>()
    private val surfaceReadings = HashMap<String, MutableList<String>>()
    private val staticTransitions = HashMap<String, MutableMap<String, Int>>()

    init {
        discardLegacyLearningOnce(context)
        loadLexicon(context)
        buildInflectionIndex()
        buildIndexes()
        bootstrapStaticTransitions()
    }

    private fun discardLegacyLearningOnce(context: Context) {
        if (prefs.getBoolean(KEY_LEGACY_LEARNING_CLEARED, false)) return
        context.getSharedPreferences(LEGACY_CONVERSION_PREF_FILE, Context.MODE_PRIVATE)
            .edit().clear().apply()
        context.getSharedPreferences(LEGACY_CONTEXT_PREF_FILE, Context.MODE_PRIVATE)
            .edit().clear().apply()
        // v2.34 used an additive-score Fluency approximation. v2.35 intentionally
        // starts the probability model from a clean dynamic store so no old
        // ranking weights leak into this engine. The user dictionary is separate.
        context.getSharedPreferences(LEGACY_FLUENCY_PREF_FILE, Context.MODE_PRIVATE)
            .edit().clear().apply()
        prefs.edit().putBoolean(KEY_LEGACY_LEARNING_CLEARED, true).apply()
    }

    /** Low-latency first frame: exact, learned, prefix and safe fallbacks only. */
    fun fastCandidates(reading: String, contextText: String = ""): List<String> {
        val r = normalizeReading(reading)
        if (r.isBlank()) return emptyList()
        val context = normalizeContext(contextText)

        val raw = ArrayList<Candidate>(28)
        appendUserExact(raw, r)
        appendDynamicExact(raw, r)
        appendStaticExact(raw, r)
        appendInflectedExact(raw, r)
        appendPrefix(raw, r, FAST_PREFIX_READINGS)
        appendFallback(raw, r, hasStructuredCandidate = raw.any { it.kind != Kind.VERBATIM && it.kind != Kind.KATAKANA })

        // Provisional key-frame candidates: avoid corpus scoring, context tokenization
        // and adaptive-network inference on the IME thread. Full ranking follows.
        return raw.sortedWith(compareBy<Candidate> { it.kind.ordinal }
            .thenByDescending { it.languageLogPrior }.thenBy { it.sourceOrder })
            .map { it.text }.distinct().take(FAST_RESULT_LIMIT)
    }

    /**
     * Full local prediction/conversion path.  Expensive correction and
     * multi-term lattice work stays off the IME/UI thread.
     */
    fun candidates(
        reading: String,
        contextText: String = "",
        highAccuracy: Boolean = true
    ): List<String> {
        val r = normalizeReading(reading)
        val context = normalizeContext(contextText)
        return ensureFallbacks(rankAndFilter(r, context, collectCandidates(r, highAccuracy)).take(FULL_RESULT_LIMIT), r)
    }

    /**
     * The ranked pool can saturate with kanji candidates and push the
     * verbatim/katakana fallbacks past the result cap (こしょう lost its
     * own hiragana form that way). The literal forms must always be
     * reachable, so re-insert any missing one at the tail, displacing the
     * lowest-ranked entry.
     */
    private fun ensureFallbacks(ranked: List<String>, reading: String): List<String> {
        // An empty result means the request was interrupted; never resurrect it.
        if (ranked.isEmpty()) return ranked
        val missing = listOf(reading, toKatakana(reading)).distinct()
            .filter { it.isNotBlank() && it !in ranked }
        if (missing.isEmpty()) return ranked
        val out = ranked.toMutableList()
        for (fallback in missing) {
            if (out.size >= FULL_RESULT_LIMIT) out.removeAt(out.lastIndex)
            out += fallback
        }
        return out
    }

    /** Small phrase beam for first useful sentence candidates, before full ranking. */
    fun previewCandidates(reading: String): List<String> {
        val r = normalizeReading(reading)
        if (r.isBlank() || cancelled()) return emptyList()
        val raw = ArrayList<Candidate>()
        appendUserExact(raw, r)
        appendDynamicExact(raw, r)
        appendStaticExact(raw, r)
        appendInflectedExact(raw, r)
        appendUnknownHeadPhrase(raw, r)
        appendMultiTerm(raw, r, preview = true)
        // Keep explicit exact words first, then the best lightweight phrase paths.
        return raw.sortedWith(compareBy<Candidate> { if (it.kind == Kind.MULTI_TERM) 1 else 0 }
            .thenByDescending { it.languageLogPrior }.thenBy { it.sourceOrder })
            .map { it.text }.distinct().take(16)
    }

    /** One immutable request snapshot, reused by the later neural worker. */
    class PreparedConversion(val local: List<String>, val refine: () -> List<String>)

    fun prepareConversion(reading: String, contextText: String, highAccuracy: Boolean): PreparedConversion {
        val r = normalizeReading(reading)
        val context = normalizeContext(contextText)
        val raw = collectCandidates(r, highAccuracy)
        val local = ensureFallbacks(rankAndFilter(r, context, raw).take(FULL_RESULT_LIMIT), r)
        val generated = LinkedHashMap<String, Candidate>()
        val retained = local.toHashSet()
        raw.forEach { if (it.text in retained) generated.putIfAbsent(it.text, it) }
        return PreparedConversion(local) {
            if (highAccuracy) rankPreparedPipeline(r, context, local, 6, generated) else local
        }
    }

    private fun collectCandidates(reading: String, highAccuracy: Boolean): List<Candidate> {
        val r = normalizeReading(reading)
        if (r.isBlank() || cancelled()) return emptyList()

        val raw = ArrayList<Candidate>(128)
        appendUserExact(raw, r)
        appendDynamicExact(raw, r)
        appendStaticExact(raw, r)
        appendNumericExact(raw, r)
        appendInflectedExact(raw, r)
        if (cancelled()) return emptyList()

        appendPrefix(raw, r, if (highAccuracy) PREFIX_CANDIDATE_LIMIT else FAST_PREFIX_READINGS)
        appendPartial(raw, r, if (highAccuracy) MAX_PARTIAL_RANK else 8)
        if (cancelled()) return emptyList()

        if (highAccuracy) {
            // Close-match editing is useful for short words, but on long sentences a
            // two-edit whole-string comparison produces noisy alternatives and wastes
            // the worker budget. Sentence conversion is handled by the phrase lattice.
            if (r.length < SENTENCE_READING_THRESHOLD) {
                appendCloseMatch(raw, r)
                if (cancelled()) return emptyList()
            }
            appendUnknownHeadPhrase(raw, r)
            appendMultiTerm(raw, r)
            appendPhrasePrefix(raw, r)
            appendAuxiliarySurfaceVariants(raw)
            appendGohanSurfaceVariants(raw)
        }

        val structured = raw.any {
            it.kind != Kind.VERBATIM && it.kind != Kind.KATAKANA && it.text != r
        }
        appendFallback(raw, r, structured)
        return raw
    }

    /**
     * The lattice usually keeps only the best auxiliary surface per path, so
     * in longer sentences the kanji auxiliary （貰う） crowds out the hiragana
     * one （もらう） that standard orthography prefers after て/で. Mirror each
     * affected multi-term candidate with its hiragana-auxiliary variant so
     * the language models can choose between them.
     */
    private fun appendAuxiliarySurfaceVariants(raw: MutableList<Candidate>) {
        val existing = raw.mapTo(HashSet()) { it.text }
        val additions = ArrayList<Candidate>()
        for (c in raw) {
            if (c.kind != Kind.MULTI_TERM) continue
            if (!c.text.contains("て貰") && !c.text.contains("で貰")) continue
            val variantText = c.text.replace("て貰", "てもら").replace("で貰", "でもら")
            if (variantText == c.text || variantText in existing) continue
            existing += variantText
            additions += c.copy(
                text = variantText,
                languageLogPrior = c.languageLogPrior - 0.05,
                termSurfaces = c.termSurfaces.map {
                    it.replace("て貰", "てもら").replace("で貰", "でもら")
                },
                sourceOrder = raw.size + additions.size
            )
        }
        raw += additions
    }

    /**
     * Meal compounds surface with the kanji ご飯/御飯 because those are the
     * head surfaces of the ごはん lexicon entry, but the hiragana ごはん
     * spelling is the modern standard for 〜ごはん compounds and can be
     * missing entirely (晩ごはん was not generated at all: only 晩ご飯 and
     * 晩御飯 were). Mirror each affected candidate with its ごはん variant
     * so the language models can choose between them.
     */
    private fun appendGohanSurfaceVariants(raw: MutableList<Candidate>) {
        val existing = raw.mapTo(HashSet()) { it.text }
        val additions = ArrayList<Candidate>()
        for (c in raw) {
            if (c.kind != Kind.MULTI_TERM && c.kind != Kind.STATIC_EXACT) continue
            val suffix = when {
                c.text.endsWith("ご飯") -> "ご飯"
                c.text.endsWith("御飯") -> "御飯"
                else -> continue
            }
            val variantText = c.text.dropLast(suffix.length) + "ごはん"
            if (variantText in existing) continue
            existing += variantText
            val surfaces = c.termSurfaces.toMutableList()
            val lastIdx = surfaces.lastIndex
            if (lastIdx >= 0) {
                val last = surfaces[lastIdx]
                surfaces[lastIdx] = when {
                    last.endsWith("ご飯") || last.endsWith("御飯") -> last.dropLast(2) + "ごはん"
                    last == c.text -> variantText
                    else -> last
                }
            }
            additions += c.copy(
                text = variantText,
                languageLogPrior = c.languageLogPrior - 0.05,
                termSurfaces = surfaces,
                sourceOrder = raw.size + additions.size
            )
        }
        raw += additions
    }

    /**
     * Re-rank external/already generated values through the same model.
     * Used when the IME merges an immediate row with a high-accuracy row.
     */
    fun rankCandidates(reading: String, contextText: String, values: List<String>): List<String> =
        rankExternalCandidates(
            reading = reading,
            contextText = contextText,
            values = values,
            includeAdaptive = true,
            highAccuracyLookup = false,
            statisticalOnly = false
        )

    private fun rankExternalCandidates(
        reading: String,
        contextText: String,
        values: List<String>,
        includeAdaptive: Boolean,
        highAccuracyLookup: Boolean,
        statisticalOnly: Boolean = false
    ): List<String> {
        val r = normalizeReading(reading)
        val context = normalizeContext(contextText)
        if (r.isBlank()) return values.filter { it.isNotBlank() }.distinct()

        val generated = buildCandidateLookup(r, highAccuracy = highAccuracyLookup)
        val synthetic = values
            .filter { it.isNotBlank() }
            .distinct()
            .mapIndexed { index, value ->
                generated[value]?.copy(sourceOrder = index)
                    ?: classifyExternalCandidate(r, value, index)
            }
        return rankAndFilter(r, context, synthetic, includeAdaptive, statisticalOnly)
    }

    /**
     * v2.38 high-accuracy pipeline:
     *   phrase lattice / inflections
     *   -> fixed corpus 2..5-gram statistical LM
     *   -> pretrained LLM-jp sequence probability
     *   -> on-device personal model + frequency/recency
     *   -> final dynamic 5-gram context correction.
     *
     * The transformer scores only the front of the locally plausible list.  If it
     * cannot load, the function fails open to the full local/personal ranking.
     */
    fun rankHighAccuracyPipeline(
        reading: String,
        contextText: String,
        values: List<String>,
        neuralTopK: Int = 6
    ): List<String> {
        return rankPreparedPipeline(reading, contextText, values, neuralTopK,
            buildCandidateLookup(normalizeReading(reading), highAccuracy = true))
    }

    private fun rankPreparedPipeline(
        reading: String, contextText: String, values: List<String>, neuralTopK: Int,
        generated: Map<String, Candidate>
    ): List<String> {
        if (values.size < 2 || cancelled()) return values.filter { it.isNotBlank() }.distinct()
        val r = normalizeReading(reading)
        val context = normalizeContext(contextText)
        if (r.isBlank()) return values.filter { it.isNotBlank() }.distinct()

        // Before the pretrained pass, intentionally exclude per-user adaptation and
        // the dynamic context correction.  The fixed 2..5-gram corpus score remains
        // in the baseline, giving the requested statistical-LM -> neural ordering.
        val raw = values.mapIndexed { index, text ->
            generated[text]?.copy(sourceOrder = index) ?: classifyExternalCandidate(r, text, index)
        }
        val statisticalOrder = rankAndFilter(r, context, raw,
            includeAdaptive = false, statisticalOnly = true)
        if (statisticalOrder.size < 2 || cancelled()) return statisticalOrder

        val topCount = minOf(neuralTopK.coerceAtLeast(2), statisticalOrder.size, 6)
        val head = statisticalOrder.take(topCount)
        val tail = statisticalOrder.drop(topCount)
        val neuralScores = pretrainedNeuralReranker.scoreCandidates(context, head, topCount)
            ?: return values
        val bestNeural = neuralScores.values.maxOrNull() ?: return statisticalOrder

        val rescoredHead = head.mapIndexed { index, text ->
            val c = generated[text]?.copy(sourceOrder = index)
                ?: classifyExternalCandidate(r, text, index)
            val signals = scoreSignals(r, context, c)

            // Remove user-specific and dynamic-context terms from the pre-neural
            // baseline, then apply them after the pretrained sequence score.
            val statisticalBase = statisticalBase(signals)
            val neuralRelative = ((neuralScores[text] ?: bestNeural) - bestNeural)
                .coerceIn(-PRETRAINED_MAX_LOG_GAP, 0.0)
            val personalNeural = adaptiveNeuralRanker.score(candidateFeatures(r, context, c, signals))
            val personalStage =
                PRIOR_STRENGTH * DYNAMIC_LANGUAGE_WEIGHT * signals.dynamic +
                signals.recency +
                NEURAL_RERANK_WEIGHT * personalNeural
            val finalContext = PRIOR_STRENGTH * FINAL_CONTEXT_WEIGHT * signals.contextBoost
            val pretrainedWeight = if (r.length >= SENTENCE_READING_THRESHOLD) {
                PRETRAINED_LONG_SEQUENCE_WEIGHT
            } else {
                PRETRAINED_SEQUENCE_WEIGHT
            }
            ScoredCandidate(
                c,
                statisticalBase + pretrainedWeight * neuralRelative + personalStage + finalContext
            )
        }.sortedWith(
            compareByDescending<ScoredCandidate> { it.score }
                .thenBy { it.candidate.sourceOrder }
                .thenBy { it.candidate.text }
        ).map { it.candidate.text }

        return (rescoredHead + tail).distinct()
    }

    /** Backward-compatible direct transformer rerank. */
    fun rankWithPretrainedModel(contextText: String, values: List<String>, topK: Int = 6): List<String> {
        if (values.size < 2 || cancelled()) return values
        return pretrainedNeuralReranker.rerank(normalizeContext(contextText), values, topK)
    }

    fun pretrainedModelStatus(): PretrainedJapaneseNeuralReranker.Status =
        pretrainedNeuralReranker.status()

    /** Context tiers prevent unrelated frequency from overriding a learned continuation. */
    fun nextCandidates(contextText: String, limit: Int = 24): List<String> {
        if (limit <= 0) return emptyList()
        val boundedLimit = limit.coerceAtMost(64)
        val context = normalizeContext(contextText)
        if (context.isBlank()) return recentGlobal(boundedLimit)
        val tokens = tokenizeContext(context)
        data class Prediction(val tier: Int, val score: Double)
        val scores = LinkedHashMap<String, Prediction>()
        fun offer(value: String, tier: Int, score: Double) {
            if (value.isBlank() || value.length > MAX_LEARNED_TEXT_CHARS) return
            val old = scores[value]
            if (old == null || tier > old.tier || (tier == old.tier && score > old.score)) {
                scores[value] = Prediction(tier, score)
            }
        }
        for (order in minOf(MAX_NGRAM_ORDER - 1, tokens.size) downTo 1) {
            val key = tokens.takeLast(order).joinToString(SEP)
            val options = dynamicNext(key)
            if (options.isEmpty()) continue
            val total = options.sumOf { ngramCount(key, it).coerceAtLeast(0).toLong() }.coerceAtLeast(1L)
            options.forEachIndexed { index, value ->
                val count = ngramCount(key, value)
                if (count <= 0) return@forEachIndexed
                val p = (count + NGRAM_ALPHA) / (total + NGRAM_ALPHA * options.size.coerceAtLeast(1))
                offer(value, 2 + order, ln(p) +
                    DYNAMIC_LANGUAGE_WEIGHT * dynamicGlobalBoost(value) +
                    recencyBoost(ngramLast(key, value)) - index * 0.002)
            }
        }
        tokens.lastOrNull()?.let { last ->
            // Only match complete context tokens, never a suffix inside an unrelated name.
            sequenceModel.next(last).forEach { (next, count) ->
                offer(next, 2, ln(1.0 + count))
            }
            val map = staticTransitions[last].orEmpty()
            val total = map.values.sum().coerceAtLeast(1)
            map.forEach { (next, count) ->
                val p = (count + STATIC_TRANSITION_ALPHA) /
                    (total + STATIC_TRANSITION_ALPHA * map.size.coerceAtLeast(1))
                offer(next, 1, STATIC_CONTEXT_WEIGHT * ln(p))
            }
        }
        recentGlobal(boundedLimit * 4).forEachIndexed { index, value ->
            val count = globalCount(value)
            val extendedBonus = if (count >= EXTENDED_FREQUENCY_THRESHOLD && index < EXTENDED_RANK_LIMIT) {
                EXTENDED_PREDICTION_BONUS
            } else 0.0
            offer(value, 0, GLOBAL_BACKOFF_WEIGHT * dynamicGlobalBoost(value) +
                recencyBoost(globalLast(value)) + extendedBonus - index * 0.004)
        }
        return scores.entries.sortedWith(
            compareByDescending<Map.Entry<String, Prediction>> { it.value.tier }
                .thenByDescending { it.value.score }.thenBy { it.key }
        ).take(boundedLimit).map { it.key }
    }

    /** Strong explicit-candidate learning, including pairwise neural preference learning. */
    fun learnSelection(
        reading: String,
        candidate: String,
        contextText: String,
        alternatives: List<String> = emptyList(),
        weight: Int = 5
    ) {
        val r = normalizeReading(reading)
        val value = candidate.trim()
        if (r.isBlank() || value.isBlank() || value.length > MAX_LEARNED_TEXT_CHARS) return
        val normalizedContext = normalizeContext(contextText)

        // Learn the user's ranking preference before incrementing statistical
        // counts, so the neural update observes the choice that was actually
        // presented rather than a state already biased by that same tap.
        val chosen = classifyExternalCandidate(r, value, 0)
        val chosenFeatures = candidateFeatures(r, normalizedContext, chosen)
        val rejectedFeatures = alternatives
            .asSequence()
            .filter { it.isNotBlank() && it != value }
            .distinct()
            .take(NEURAL_NEGATIVE_LIMIT)
            .mapIndexed { index, other ->
                candidateFeatures(r, normalizedContext, classifyExternalCandidate(r, other, index + 1))
            }
            .toList()
        adaptiveNeuralRanker.learnPreference(chosenFeatures, rejectedFeatures, weight.coerceAtMost(5))

        // Use only boundaries produced by the conversion lattice for this exact
        // reading and selected surface; do not guess boundaries from kanji text.
        val chosenTerms = synchronized(segmentHistory) { segmentHistory[r + SEP + value] }
        if (chosenTerms != null) sequenceModel.learn(chosenTerms)

        val now = System.currentTimeMillis()
        val edit = prefs.edit()
        val countKey = exactCountKey(r, value)
        edit.putInt(countKey, saturatingAdd(prefs.getInt(countKey, 0), weight))
        edit.putLong(exactLastKey(r, value), now)
        rememberString(readingListKey(r), value, MAX_DYNAMIC_TERMS_PER_READING, edit)
        rememberString(LEARNED_SEGMENT_READINGS, r, 256, edit)

        val gKey = globalCountKey(value)
        edit.putInt(gKey, saturatingAdd(prefs.getInt(gKey, 0), weight))
        edit.putLong(globalLastKey(value), now)
        rememberString(GLOBAL_RECENT_KEY, value, MAX_GLOBAL_RECENT, edit)

        learnNgrams(tokenizeContext(normalizedContext), value, weight, now, edit)
        edit.apply()
    }

    /** Weak learning for committed composing/raw text. */
    fun learnCommitted(contextText: String, committedText: String, weight: Int = 1) {
        val value = committedText.trim()
        if (value.isBlank() || value.length > MAX_LEARNED_TEXT_CHARS) return
        val now = System.currentTimeMillis()
        val edit = prefs.edit()
        val gKey = globalCountKey(value)
        edit.putInt(gKey, saturatingAdd(prefs.getInt(gKey, 0), weight))
        edit.putLong(globalLastKey(value), now)
        rememberString(GLOBAL_RECENT_KEY, value, MAX_GLOBAL_RECENT, edit)
        learnNgrams(tokenizeContext(normalizeContext(contextText)), value, weight, now, edit)
        edit.apply()
    }

    fun learnNext(contextText: String, candidate: String, weight: Int = 5) {
        learnCommitted(contextText, candidate, weight)
    }

    fun clearLearning() {
        prefs.edit().clear().apply()
        adaptiveNeuralRanker.reset()
        sequenceModel.clear()
        synchronized(segmentHistory) { segmentHistory.clear() }
    }

    // These are key-modifier operations, not conversion rules.  Kept compatible
    // with the existing Japanese 12-key input behavior.
    fun applyKanaModifier(text: String): String {
        if (text.isEmpty()) return text
        val replacement = KANA_CYCLES[text.last()] ?: return text
        return text.dropLast(1) + replacement
    }

    fun applyDakuten(text: String): String {
        if (text.isEmpty()) return text
        val replacement = DAKUTEN_MAP[text.last()] ?: return text
        return text.dropLast(1) + replacement
    }

    fun applyHandakuten(text: String): String {
        if (text.isEmpty()) return text
        val replacement = HANDAKUTEN_MAP[text.last()] ?: return text
        return text.dropLast(1) + replacement
    }

    private fun appendUserExact(out: MutableList<Candidate>, reading: String) {
        userDictionary.exactCandidates(reading)
            .take(NUM_EXACT_MATCH_LIMIT)
            .forEachIndexed { index, value ->
                out += Candidate(
                    text = value,
                    kind = Kind.USER_EXACT,
                    reading = reading,
                    staticRank = index,
                    languageLogPrior = USER_DICTIONARY_LOG_BONUS,
                    sourceOrder = out.size
                )
            }
    }

    private fun appendDynamicExact(out: MutableList<Candidate>, reading: String) {
        rememberedForReading(reading)
            .take(NUM_EXACT_MATCH_LIMIT)
            .forEachIndexed { index, value ->
                out += Candidate(
                    text = value,
                    kind = Kind.DYNAMIC_EXACT,
                    reading = reading,
                    staticRank = index,
                    languageLogPrior = dynamicReadingBoost(reading, value),
                    sourceOrder = out.size
                )
            }
    }

    private fun appendStaticExact(out: MutableList<Candidate>, reading: String) {
        exact[reading].orEmpty().take(NUM_EXACT_MATCH_LIMIT).forEach { lex ->
            out += Candidate(
                text = lex.surface,
                kind = Kind.STATIC_EXACT,
                reading = reading,
                staticRank = lex.rank,
                languageLogPrior = lexemeLogPrior(lex),
                sourceOrder = out.size
            )
        }
    }

    /**
     * Exact match against forms generated from dictionary lemmas (e.g.
     * おわる -> おわってる / 終わってる). This keeps the compact TSV as a
     * lemma lexicon while allowing natural Japanese composing text.
     */
    private fun appendInflectedExact(out: MutableList<Candidate>, reading: String) {
        synthesizedInflections(reading).take(NUM_EXACT_MATCH_LIMIT).forEach { lex ->
            if (out.any { it.text == lex.surface }) return@forEach
            out += Candidate(
                text = lex.surface,
                kind = Kind.INFLECTED_EXACT,
                reading = reading,
                staticRank = lex.rank,
                languageLogPrior = lexemeLogPrior(lex) + INFLECTION_LOG_PENALTY,
                sourceOrder = out.size
            )
        }
        inflectedExact[reading].orEmpty().take(NUM_EXACT_MATCH_LIMIT).forEach { lex ->
            out += Candidate(
                text = lex.surface,
                kind = Kind.INFLECTED_EXACT,
                reading = reading,
                staticRank = lex.rank,
                languageLogPrior = lexemeLogPrior(lex) + INFLECTION_LOG_PENALTY,
                sourceOrder = out.size
            )
        }
    }

    private fun appendPrefix(out: MutableList<Candidate>, reading: String, maxReadings: Int) {
        val bucket = candidateReadingBucket(reading)
        if (bucket.isEmpty()) return
        var matched = 0
        for (i in HybridSearchSupport.lowerBound(bucket, reading) until bucket.size) {
            val candidateReading = bucket[i]
            if (!candidateReading.startsWith(reading)) break
            if (cancelled()) return
            if (candidateReading.length <= reading.length || !candidateReading.startsWith(reading)) continue
            val extra = candidateReading.length - reading.length
            val inputLog = PREFIX_BASE_LOG_PROBABILITY +
                extra * ln((1.0 - PROGRESSIVE_PREFIX_PENALTY).coerceIn(0.01, 0.999999))
            exact[candidateReading].orEmpty().take(MAX_PREFIX_RANK).forEach { lex ->
                out += Candidate(
                    text = lex.surface,
                    kind = Kind.PREFIX,
                    reading = candidateReading,
                    staticRank = lex.rank,
                    inputLogProbability = inputLog,
                    languageLogPrior = lexemeLogPrior(lex),
                    extraChars = extra,
                    sourceOrder = out.size
                )
            }
            matched++
            if (matched >= maxReadings) break
        }
    }

    /** Complete the unfinished tail on the worker, with bounded dictionary expansion. */
    /** Preserve an unknown name as kana before a possessive particle and known noun. */
    private fun appendUnknownHeadPhrase(out: MutableList<Candidate>, reading: String) {
        if (reading.length !in 6..24 || exact.containsKey(reading)) return
        val split = reading.lastIndexOf('の')
        if (split !in 3..16 || split >= reading.length - 1) return
        val head = reading.substring(0, split)
        if (exact.containsKey(head) || inflectedExact.containsKey(head)) return
        val tail = reading.substring(split + 1)
        if (tail.length !in 2..8) return
        val words = exact[tail].orEmpty().sortedBy { it.rank }.take(2)
        for (lex in words) {
            for (literal in listOf(head, toKatakana(head)).distinct()) {
                out += Candidate(text = literal + "の" + lex.surface,
                    kind = Kind.MULTI_TERM, reading = reading,
                    inputLogProbability = -0.4,
                    languageLogPrior = -2.0 + latticeLexemePrior(lex),
                    termCount = 2, sourceOrder = out.size)
            }
        }
    }

    private fun appendPhrasePrefix(out: MutableList<Candidate>, reading: String) {
        if (reading.length < 5) return
        for (tailLength in minOf(4, reading.length - 2) downTo 2) {
            if (cancelled()) return
            val split = reading.length - tailLength
            val tailReading = reading.substring(split)
            // A complete dictionary word is not an unfinished prefix.
            if (exact.containsKey(tailReading) || inflectedExact.containsKey(tailReading)) continue
            val tail = ArrayList<Candidate>()
            appendPrefix(tail, reading.substring(split), 4)
            if (tail.isEmpty()) continue
            val headReading = reading.substring(0, split)
            val particle = headReading.last()
            if (particle !in "のはがをにとでへ") continue
            val heads = rankCandidates(headReading, "", previewCandidates(headReading))
                .filter { it.endsWith(particle) }.take(4)
            for (head in heads) for (completion in tail.take(3)) {
                out += completion.copy(text = head + completion.text,
                    reading = headReading + completion.reading,
                    inputLogProbability = completion.inputLogProbability - 0.6,
                    sourceOrder = out.size)
            }
        }
    }

    private fun appendPartial(out: MutableList<Candidate>, reading: String, maxReadings: Int) {
        if (reading.length < 2) return
        val bucket = candidateReadingBucket(reading)
        if (bucket.isEmpty()) return
        var emitted = 0
        for (candidateReading in bucket) {
            if (cancelled()) return
            if (candidateReading == reading || candidateReading.startsWith(reading)) continue
            val common = commonPrefixLength(reading, candidateReading)
            val minCommon = maxOf(2, reading.length - 1)
            if (common < minCommon) continue
            val skipped = maxOf(1, reading.length - common)
            val extra = maxOf(0, candidateReading.length - common)
            if (extra > 6) continue
            val inputLog = ln(PARTIAL_PROBABILITY) +
                skipped * ln(PARTIAL_SKIP_PROBABILITY) - extra * PARTIAL_EXTRA_CHAR_PENALTY
            exact[candidateReading].orEmpty().take(1).forEach { lex ->
                out += Candidate(
                    text = lex.surface,
                    kind = Kind.PARTIAL,
                    reading = candidateReading,
                    staticRank = lex.rank,
                    inputLogProbability = inputLog,
                    languageLogPrior = lexemeLogPrior(lex),
                    extraChars = extra,
                    sourceOrder = out.size
                )
                emitted++
            }
            if (emitted >= maxReadings) break
        }
    }

    /**
     * Text-level approximation of Fluency's keypress-corrected/close-match path.
     * The native engine combines touch history and a KeyPressModel.  FlickQ does
     * not reuse that proprietary model, so we use a stochastic kana edit lattice
     * whose operation priors are based on the APK's observable input parameters.
     */
    private fun appendCloseMatch(out: MutableList<Candidate>, reading: String) {
        val scoredReadings = ArrayList<Pair<String, EditState>>()
        val closeBucket = candidateReadingBucket(reading)
        var scanned = 0
        for (candidateReading in closeBucket) {
            if (++scanned > MAX_CLOSE_MATCH_SCAN) break
            if (cancelled()) return
            if (candidateReading == reading) continue
            if (abs(candidateReading.length - reading.length) > 2) continue
            val state = kanaEditLogProbability(reading, candidateReading)
            if (state.corrections <= 0 || state.corrections > MAX_CORRECTION_EDITS) continue
            if (!state.score.isFinite()) continue
            scoredReadings += candidateReading to state
        }

        scoredReadings
            .sortedWith(
                compareByDescending<Pair<String, EditState>> { it.second.score }
                    .thenBy { it.second.corrections }
                    .thenBy { it.first.length }
            )
            .take(NUM_CLOSE_MATCH_LIMIT)
            .forEach { (candidateReading, state) ->
                exact[candidateReading].orEmpty().take(MAX_CORRECTION_RANK).forEach { lex ->
                    out += Candidate(
                        text = lex.surface,
                        kind = Kind.CLOSE_MATCH,
                        reading = candidateReading,
                        staticRank = lex.rank,
                        inputLogProbability = state.score + ln(CLOSE_MATCH_CONFIDENCE_FACTOR),
                        languageLogPrior = lexemeLogPrior(lex),
                        sourceOrder = out.size
                    )
                }
            }
    }

    /**
     * Phrase lattice over the complete reading.
     *
     * v2.38.1 kept every partially consumed path in one global beam and compared
     * raw accumulated log-probabilities. That is fine for a word, but it is biased
     * against a long sentence: a state that has already consumed many terms has
     * accumulated more negative log-probability than a state that has barely moved,
     * so good full-sentence paths can be pruned before they reach the end.
     *
     * v2.38.2 uses a position-aware beam. States are compared only with other states
     * that consumed the same number of reading characters. This is essentially a
     * compact Viterbi/beam hybrid and keeps sentence boundaries stable without
     * changing the short-word conversion path.
     */
    // ---- Numeric expressions -------------------------------------------------
    // The TSV lexicon has no productive number grammar, so dates, times and
    // counters (三月十五日, 五時半, 三本ください) never converted at all.
    // Numeric lexemes are generated per conversion and fed to the lattice
    // through the same side channel as user-dictionary words.

    private fun kanjiNumber(value: Int): String {
        if (value <= 0) return ""
        val digitChars = charArrayOf('〇', '一', '二', '三', '四', '五', '六', '七', '八', '九')
        fun under10000(v: Int): String {
            val sb = StringBuilder()
            val th = v / 1000
            val hu = v / 100 % 10
            val te = v / 10 % 10
            val on = v % 10
            if (th > 0) { if (th > 1) sb.append(digitChars[th]); sb.append('千') }
            if (hu > 0) { if (hu > 1) sb.append(digitChars[hu]); sb.append('百') }
            if (te > 0) { if (te > 1) sb.append(digitChars[te]); sb.append('十') }
            if (on > 0) sb.append(digitChars[on])
            return sb.toString()
        }
        val man = value / 10000
        val rest = value % 10000
        val sb = StringBuilder()
        if (man > 0) { sb.append(under10000(man)); sb.append('万') }
        if (rest > 0 || man == 0) sb.append(under10000(rest))
        return sb.toString()
    }

    /** Parses a sub-10000 kana number span starting at [start]; returns value to end index. */
    private fun parseSub10000(s: String, start: Int, limit: Int): Pair<Int, Int>? {
        var i = start
        var total = 0
        var pendingDigit: Int? = null
        var consumed = false
        while (i < limit) {
            val unit = when {
                s.startsWith("ひゃく", i) || s.startsWith("びゃく", i) || s.startsWith("ぴゃく", i) -> 100 to 3
                s.startsWith("せん", i) || s.startsWith("ぜん", i) -> 1000 to 2
                s.startsWith("じゅう", i) -> 10 to 3
                else -> null
            }
            if (unit != null) {
                total += (pendingDigit ?: 1) * unit.first
                pendingDigit = null
                consumed = true
                i += unit.second
                continue
            }
            if (s.startsWith("じゅっ", i)) {
                // Terminal sokuon form (じゅっこ = 10個): only valid as the last token.
                total += (pendingDigit ?: 1) * 10
                pendingDigit = null
                consumed = true
                i += 3
                break
            }
            val digit = NUMERIC_DIGIT_TOKENS.firstOrNull { s.startsWith(it.first, i) }
            if (digit != null) {
                if (pendingDigit != null) break
                pendingDigit = digit.second
                i += digit.first.length
                continue
            }
            break
        }
        val p = pendingDigit
        if (p != null) { total += p; consumed = true }
        return if (consumed && total > 0) total to i else null
    }

    private fun parseKanaNumber(s: String, start: Int): Pair<Int, Int>? {
        val manIdx = s.indexOf("まん", start)
        if (manIdx >= start) {
            val left = if (manIdx == start) 1 to start
                else parseSub10000(s, start, manIdx)?.takeIf { it.second == manIdx }
            if (left != null) {
                val right = parseSub10000(s, manIdx + 2, s.length)
                val value = left.first * 10000 + (right?.first ?: 0)
                if (value in 1..99_999_999) return value to (right?.second ?: (manIdx + 2))
            }
        }
        return parseSub10000(s, start, s.length)?.takeIf { it.first in 1..99_999_999 }
    }

    private fun numericLexemes(reading: String): Map<String, List<Lexeme>> {
        val map = LinkedHashMap<String, MutableList<Lexeme>>()
        fun add(piece: String, surface: String, rank: Int) {
            if (piece.isEmpty() || piece == surface) return
            val list = map.getOrPut(piece) { mutableListOf() }
            if (list.none { it.surface == surface }) {
                list += Lexeme(piece, surface, rank, generateInflections = false)
            }
        }
        for (start in reading.indices) {
            for ((token, surface) in NUMERIC_SPECIAL_TOKENS) {
                if (!reading.startsWith(token, start)) continue
                val after = start + token.length
                if (surface.endsWith('日')) {
                    // Day-of-month names double as ordinary words (いつか = someday);
                    // only treat them as dates at a phrase end or before a particle.
                    if (after == reading.length || reading[after] in "にはがもをのへとからまで、") {
                        add(token, surface, 1)
                    }
                } else {
                    add(token, surface, 1)
                }
            }
            if (reading.startsWith("はん", start)) add("はん", "半", 2)
            val parsed = parseKanaNumber(reading, start) ?: continue
            val (value, numEnd) = parsed
            var used = false
            for ((counterReading, surfaces) in NUMERIC_COUNTERS) {
                if (reading.startsWith(counterReading, numEnd)) {
                    val piece = reading.substring(start, numEnd + counterReading.length)
                    val pieceEnd = numEnd + counterReading.length
                    // Place/name collisions: 仙台 (せんだい = 千+台) is a dictionary
                    // word in its own right.  When the whole span is a known word
                    // at a phrase boundary, leave it to the dictionary.
                    val atBoundary = pieceEnd == reading.length ||
                        reading[pieceEnd] in "のにはがをへとも、"
                    if (atBoundary && exact.containsKey(piece)) break
                    surfaces.forEach { add(piece, kanjiNumber(value) + it, 0) }
                    used = true
                    break
                }
            }
            if (!used && value >= 10) {
                add(reading.substring(start, numEnd), kanjiNumber(value), 1)
            }
        }
        return map
    }

    private fun appendNumericExact(out: MutableList<Candidate>, reading: String) {
        numericLexemes(reading)[reading]?.forEach { lex ->
            out += Candidate(
                text = lex.surface,
                kind = Kind.STATIC_EXACT,
                reading = reading,
                staticRank = lex.rank,
                languageLogPrior = lexemeLogPrior(lex),
                sourceOrder = out.size
            )
        }
    }

    private fun appendMultiTerm(out: MutableList<Candidate>, reading: String, preview: Boolean = false) {
        if (reading.length < 3) return
        val sentenceMode = reading.length >= SENTENCE_READING_THRESHOLD
        // The length-normalized lattice prior exists so that long paths are
        // not crushed by raw per-term sums, but the sentence threshold (18)
        // left the common 12-17 kana band unnormalized. Apply the same
        // normalization from the long-input threshold (12) for prior purposes
        // only; beam widths and result limits keep the sentence threshold.
        val priorNormalize = sentenceMode || reading.length >= LONG_READING_THRESHOLD
        val longInput = reading.length >= LONG_READING_THRESHOLD
        val beamWidth = when {
            preview -> 6
            sentenceMode -> SENTENCE_BEAM_WIDTH
            longInput -> LONG_READING_BEAM_WIDTH
            else -> BEAM_WIDTH
        }
        val nodeLimit = when {
            preview -> 8
            sentenceMode -> SENTENCE_NODE_EXPANSION_LIMIT
            longInput -> LONG_NODE_EXPANSION_LIMIT
            else -> NODE_EXPANSION_LIMIT
        }
        val maxFallbackChars = when {
            sentenceMode -> maxOf(
                MAX_MULTI_TERM_FALLBACK_CHARS,
                minOf(MAX_SENTENCE_FALLBACK_CHARS, reading.length / 5)
            )
            longInput -> maxOf(
                MAX_MULTI_TERM_FALLBACK_CHARS,
                minOf(MAX_LONG_FALLBACK_CHARS, reading.length / 4)
            )
            else -> MAX_MULTI_TERM_FALLBACK_CHARS
        }
        val resultLimit = when {
            preview -> 8
            sentenceMode -> MAX_SENTENCE_MULTI_TERM_RANK
            longInput -> MAX_LONG_MULTI_TERM_RANK
            else -> MAX_MULTI_TERM_RANK
        }

        // Snapshot personal words once per conversion, never parse preferences per edge.
        val personal = LinkedHashMap<String, MutableList<Lexeme>>()
        userDictionary.entries().forEach { entry ->
            val r = normalizeReading(entry.reading)
            if (r.isNotEmpty() && reading.contains(r)) {
                personal.getOrPut(r) { mutableListOf() }.add(Lexeme(r, entry.word, 0, false))
            }
        }
        readStringList(LEARNED_SEGMENT_READINGS).take(256).forEach { r ->
            if (r.isNotEmpty() && reading.contains(r)) {
                rememberedForReading(r).take(3).forEach { word ->
                    personal.getOrPut(r) { mutableListOf() }.add(Lexeme(r, word, 1, false))
                }
            }
        }
        val numeric = numericLexemes(reading)
        val learnedTransitions = sequenceModel.snapshot()
        val transitionCache = HashMap<Triple<String, String?, String>, Double>()
        val hasWholeLexical = exact.containsKey(reading) || inflectedExact.containsKey(reading)
        val buckets = arrayOfNulls<MutableList<BeamState>>(reading.length + 1)
        buckets[0] = mutableListOf(BeamState(0, "", emptyList(), 0, 0, 0.0, 0))
        var serial = 0

        fun pruneBucket(states: MutableList<BeamState>, width: Int = beamWidth): MutableList<BeamState> {
            if (states.size <= width) return states
            return states.asSequence()
                .sortedWith(
                    compareByDescending<BeamState> { sentenceAwareLatticePrior(it, priorNormalize) }
                        .thenBy { it.fallbackChars }
                        .thenBy { it.lexicalTerms }
                        .thenBy { it.sourceOrder }
                )
                // Sort first so duplicate surfaces keep their best-scoring path.
                .distinctBy { listOf(it.text, it.terms.takeLast(2), it.lexicalTerms, it.fallbackChars) }
                .take(width)
                .toMutableList()
        }

        fun addState(targetPos: Int, state: BeamState) {
            val bucket = buckets[targetPos] ?: mutableListOf<BeamState>().also { buckets[targetPos] = it }
            bucket += state
            // Keep temporary growth bounded while several source positions feed the
            // same target. Final pruning still happens when that position is visited.
            if (bucket.size > beamWidth * SENTENCE_BUCKET_GROWTH_FACTOR) {
                buckets[targetPos] = pruneBucket(bucket)
            }
        }

        for (pos in 0 until reading.length) {
            if (cancelled()) return
            val source = buckets[pos] ?: continue
            val states = pruneBucket(source)
            // Earlier positions cannot be revisited; release their path lists.
            buckets[pos] = null

            val matches = HybridSearchSupport.coverEndpoints(
                segmentMatches(reading, pos, personal, numeric), nodeLimit
            ) { it.first }
            for (state in states) {
                if (cancelled()) return
                if (matches.isEmpty()) {
                    if (state.fallbackChars < maxFallbackChars) {
                        val ch = reading[pos].toString()
                        addState(
                            pos + 1,
                            BeamState(
                                pos = pos + 1,
                                text = state.text + ch,
                                terms = state.terms + ch,
                                lexicalTerms = state.lexicalTerms,
                                fallbackChars = state.fallbackChars + 1,
                                logProbability = state.logProbability + MULTI_TERM_FALLBACK_LOG_PROBABILITY,
                                sourceOrder = serial++
                            )
                        )
                    }
                    continue
                }

                matches.forEach { (end, lex) ->
                    val boundary = if (state.terms.isEmpty()) 0.0 else MULTI_TERM_BOUNDARY_LOG_PROBABILITY
                    // Particles and other function words are near-free in real
                    // text; without a small bonus a same-reading noun （から→空）
                    // wins the lattice path over the particle から.
                    val functionBonus = if (lex.rank == FUNCTION_WORD_RANK &&
                        lex.surface == lex.reading && lex.reading in FUNCTION_WORDS
                    ) FUNCTION_EDGE_BONUS else 0.0
                    val transition = if (sentenceMode && !preview) {
                        transitionCache.getOrPut(Triple(state.text.takeLast(4), state.terms.lastOrNull(), lex.surface)) {
                            multiTermTransitionBonus(state.terms.lastOrNull(), lex.surface) +
                                0.08 * (corpusLanguageModel?.score(state.text.takeLast(4), lex.surface) ?: 0.0)
                                    .coerceIn(-3.0, 3.0)
                        }
                    } else 0.0
                    addState(
                        end,
                        BeamState(
                            pos = end,
                            text = state.text + lex.surface,
                            terms = state.terms + lex.surface,
                            lexicalTerms = state.lexicalTerms + 1,
                            fallbackChars = state.fallbackChars,
                            logProbability = state.logProbability + latticeLexemePrior(lex) + boundary + transition + functionBonus +
                                JapaneseSequenceModel.bonus(learnedTransitions, state.terms.lastOrNull(), lex.surface),
                            sourceOrder = serial++
                        )
                    )
                }

                // Preserve an unknown-kana route for long input even if a lexical
                // match exists. Names, new product names and slang can then coexist
                // with ordinary sentence segments instead of killing the whole path.
                if (longInput && state.fallbackChars < maxFallbackChars) {
                    val ch = reading[pos].toString()
                    addState(
                        pos + 1,
                        BeamState(
                            pos = pos + 1,
                            text = state.text + ch,
                            terms = state.terms + ch,
                            lexicalTerms = state.lexicalTerms,
                            fallbackChars = state.fallbackChars + 1,
                            logProbability = state.logProbability + MULTI_TERM_FALLBACK_LOG_PROBABILITY,
                            sourceOrder = serial++
                        )
                    )
                }
            }
        }

        // The final bucket gets a wider net than intermediate positions: paths
        // whose pieces are each a "second choice" (診て + もらいました) lose the
        // beam race to single-choice junk variants even though the full-scoring
        // stage would rank them correctly.
        val completed = pruneBucket(buckets[reading.length] ?: mutableListOf(), maxOf(beamWidth, 96))
        completed.asSequence()
            .filter {
                it.pos == reading.length &&
                    it.lexicalTerms >= 2 &&
                    it.fallbackChars <= maxFallbackChars &&
                    it.text != reading
            }
            .distinctBy { it.text }
            .sortedWith(
                compareByDescending<BeamState> { sentenceAwareLatticePrior(it, priorNormalize) }
                    .thenBy { it.fallbackChars }
                    .thenBy { it.sourceOrder }
            )
            .take(resultLimit)
            .forEachIndexed { index, state ->
                out += Candidate(
                    text = state.text,
                    kind = Kind.MULTI_TERM,
                    reading = reading,
                    staticRank = index,
                    inputLogProbability = MULTI_TERM_INPUT_LOG_PROBABILITY,
                    languageLogPrior = sentenceAwareLatticePrior(state, priorNormalize) +
                        if (hasWholeLexical) WHOLE_MATCH_SEGMENT_LOG_PENALTY else 0.0,
                    termCount = state.lexicalTerms,
                    termSurfaces = if (state.fallbackChars == 0) state.terms else emptyList(),
                    sourceOrder = out.size
                )
            }
    }

    /** Normalize sentence cost by known reading coverage. Per-term cost discourages
     * fragmentation without growing the final penalty with sentence length.
     * Unknown characters keep a separate, undiluted penalty.
     */
    private fun sentenceAwareLatticePrior(state: BeamState, sentenceMode: Boolean): Double {
        if (!sentenceMode) return state.logProbability
        val lexicalScore = state.logProbability -
            state.fallbackChars * MULTI_TERM_FALLBACK_LOG_PROBABILITY
        // Normalize by consumed known kana, not number of terms: adding cheap
        // particles must not dilute the cost of a bad lexical choice.
        val knownChars = (state.pos - state.fallbackChars).coerceAtLeast(1)
        val normalizedLexical = 4.0 * (lexicalScore - state.lexicalTerms) / knownChars
        val unknownPenalty = state.fallbackChars * SENTENCE_FALLBACK_LOG_PENALTY
        return normalizedLexical + unknownPenalty
    }

    /** Small local transition signal used only while building long-sentence paths. */
    private fun multiTermTransitionBonus(previous: String?, next: String): Double {
        if (previous.isNullOrBlank()) return 0.0
        val map = staticTransitions[previous].orEmpty()
        val count = map[next] ?: return 0.0
        val total = map.values.sum().coerceAtLeast(1)
        val probability = count.toDouble() / total.toDouble()
        return max(
            0.0,
            SENTENCE_STATIC_TRANSITION_WEIGHT * ln(probability.coerceAtLeast(MIN_PROBABILITY)) +
                SENTENCE_STATIC_TRANSITION_BONUS
        )
    }

    private fun appendFallback(out: MutableList<Candidate>, reading: String, hasStructuredCandidate: Boolean) {
        val katakana = toKatakana(reading)
        if (katakana != reading) {
            out += Candidate(
                text = katakana,
                kind = Kind.KATAKANA,
                reading = reading,
                // Verbatim katakana intent gets less plausible with length:
                // without a per-kana cost the flat -2.30 beat every real
                // multi-term conversion of a long sentence.
                inputLogProbability = KATAKANA_LOG_PROBABILITY -
                    KATAKANA_LENGTH_PENALTY * maxOf(0, reading.length - 4),
                sourceOrder = out.size
            )
        }

        val verbatimProbability = if (hasStructuredCandidate) {
            VERBATIM_PROBABILITY
        } else {
            max(VERBATIM_PROBABILITY, VERBATIM_BACKOFF)
        }
        out += Candidate(
            text = reading,
            kind = Kind.VERBATIM,
            reading = reading,
            inputLogProbability = ln(verbatimProbability),
            sourceOrder = out.size
        )
    }

    private val scoringTokens = ThreadLocal<List<String>>()

    private fun rankAndFilter(
        reading: String,
        context: String,
        raw: List<Candidate>,
        includeAdaptive: Boolean = true,
        statisticalOnly: Boolean = false
    ): List<String> {
        scoringTokens.set(tokenizeContext(context))
        return try {
            rankAndFilterImpl(reading, context, raw, includeAdaptive, statisticalOnly)
        } finally {
            scoringTokens.remove()
        }
    }

    private fun rankAndFilterImpl(
        reading: String,
        context: String,
        raw: List<Candidate>,
        includeAdaptive: Boolean = true,
        statisticalOnly: Boolean = false
    ): List<String> {
        if (raw.isEmpty()) return emptyList()
        val bestByText = LinkedHashMap<String, ScoredCandidate>()
        raw.forEach { c ->
            if (cancelled()) return emptyList()
            if (c.text.isBlank()) return@forEach
            val score = if (statisticalOnly) {
                val signals = scoreSignals(reading, context, c)
                statisticalBase(signals)
            } else {
                scoreCandidate(reading, context, c, includeAdaptive)
            }
            val scored = ScoredCandidate(c, score)
            val old = bestByText[c.text]
            if (old == null || scored.score > old.score) bestByText[c.text] = scored
        }

        val comparator = compareByDescending<ScoredCandidate> { it.score }
            .thenBy { it.candidate.sourceOrder }.thenBy { it.candidate.text }
        val baseline = bestByText.values.sortedWith(comparator)
        // Bounded reranking of a small shortlist: no extra beam expansion or UI work.
        // Runtime dictionary segmentation approximates the training MeCab segments.
        // A context ending in "。" (the common case) used to yield an empty
        // tail, silently disabling the word-LM context for the next sentence.
        val contextTail = context.trimEnd { it in PUNCTUATION || it.isWhitespace() }
            .takeLastWhile { it !in PUNCTUATION }
        val wordContext = tokenizeContext(contextTail)
        val refined = baseline.take(64).map { entry ->
            if (cancelled()) return emptyList()
            val c = entry.candidate
            val characters = billionCharacterModel?.score(context, c.text)?.coerceIn(-3.0, 3.0) ?: 0.0
            val terms = c.termSurfaces.ifEmpty { tokenizeContext(c.text) }
            val words = billionWordModel?.score(wordContext, terms) ?: 0.0
            entry.copy(score = entry.score + 0.70 * characters + 0.30 * words)
        }.sortedWith(comparator)
        val sorted = refined + baseline.drop(64)
        if (sorted.isEmpty()) return emptyList()

        val bestScore = sorted.first().score
        val promotableExact = sorted.asSequence()
            .filter { it.candidate.kind in EXACT_KINDS }
            .filter { exp((it.score - bestScore).coerceAtMost(0.0)) >= EXACT_MATCH_THRESHOLD }
            .take(NUM_EXACT_MATCH_LIMIT)
            .toList()

        val promotedTexts = promotableExact.mapTo(HashSet()) { it.candidate.text }
        val output = ArrayList<ScoredCandidate>(sorted.size)
        output += promotableExact

        var closeCount = 0
        var prefixCount = 0
        var partialCount = 0
        var multiCount = 0
        val multiResultLimit = when {
            reading.length >= SENTENCE_READING_THRESHOLD -> MAX_SENTENCE_MULTI_TERM_RANK
            reading.length >= LONG_READING_THRESHOLD -> MAX_LONG_MULTI_TERM_RANK
            else -> MAX_MULTI_TERM_RANK
        }
        for (entry in sorted) {
            if (entry.candidate.text in promotedTexts) continue
            when (entry.candidate.kind) {
                Kind.CLOSE_MATCH -> if (++closeCount > NUM_CLOSE_MATCH_LIMIT) continue
                Kind.PREFIX -> if (++prefixCount > MAX_PREFIX_RANK * 4) continue
                Kind.PARTIAL -> if (++partialCount > MAX_PARTIAL_RANK) continue
                Kind.MULTI_TERM -> if (++multiCount > multiResultLimit) continue
                else -> Unit
            }
            output += entry
        }

        val unique = output.distinctBy { it.candidate.text }
        if (includeAdaptive && !statisticalOnly && !cancelled()) {
            synchronized(segmentHistory) {
                unique.take(FULL_RESULT_LIMIT).forEach { scored ->
                    val c = scored.candidate
                    if (c.termSurfaces.size >= 2) {
                        val key = reading + SEP + c.text
                        segmentHistory.remove(key)
                        segmentHistory[key] = c.termSurfaces.toList()
                        while (segmentHistory.size > 128) segmentHistory.remove(segmentHistory.keys.first())
                    }
                }
            }
        }
        return unique.map { it.candidate.text }
    }

    /**
     * Log-linear approximation of Fluency's InputModel + ContextModel.  Exact
     * candidates have input probability 1.0; correction/prefix/partial paths are
     * penalized by their stochastic input probabilities.  Dynamic language
     * evidence is mixed with static evidence using the observable 0.33 weight.
     */
    private data class ScoreSignals(
        val base: Double,
        val dynamic: Double,
        val contextBoost: Double,
        val corpusContext: Double,
        val corpusSurface: Double,
        val recency: Double
    )

    private fun statisticalBase(signals: ScoreSignals): Double =
        signals.base -
            (PRIOR_STRENGTH * DYNAMIC_LANGUAGE_WEIGHT * signals.dynamic) -
            (PRIOR_STRENGTH * signals.contextBoost) -
            signals.recency

    private fun scoreCandidate(
        reading: String,
        context: String,
        c: Candidate,
        includeAdaptive: Boolean = true
    ): Double {
        val signals = scoreSignals(reading, context, c)
        if (!includeAdaptive) return signals.base
        val neural = adaptiveNeuralRanker.score(candidateFeatures(reading, context, c, signals))
        return signals.base + NEURAL_RERANK_WEIGHT * neural
    }

    private fun scoreSignals(reading: String, context: String, c: Candidate): ScoreSignals {
        var language = c.languageLogPrior

        // Stable static lexicon prior. Unknown/verbatim values get no positive
        // static evidence rather than an arbitrary hard-coded rank bonus.
        val globalStaticRank = surfacePrior[c.text]
        if (globalStaticRank != null) {
            language += STATIC_SURFACE_WEIGHT * -ln(1.0 + globalStaticRank)
        }

        val dynamic = dynamicReadingBoost(reading, c.text) +
            GLOBAL_DYNAMIC_WEIGHT * dynamicGlobalBoost(c.text)
        language += DYNAMIC_LANGUAGE_WEIGHT * dynamic

        val contextBoost = if (context.isNotBlank()) contextLogBoost(context, c.text) else 0.0
        language += contextBoost

        // The corpus model is independent of the compact kana dictionary. It
        // evaluates whether the surface/context resembles text seen during
        // offline corpus training. The bundled starter is small; a larger model
        // generated by tools/train_corpus_lm.py drops into the same asset format.
        val corpusContext = corpusLanguageModel?.score(context, c.text) ?: 0.0
        val corpusSurface = corpusLanguageModel?.surfaceScore(c.text) ?: 0.0
        language += CORPUS_CONTEXT_WEIGHT * corpusContext + CORPUS_SURFACE_WEIGHT * corpusSurface
        // Keep broad web statistics a bounded auxiliary signal, preserving curated priors.
        language += 0.03 * (dialogueCorpusLanguageModel?.score(context, c.text) ?: 0.0).coerceIn(-3.0, 3.0)
        language += 0.06 * (webCorpusLanguageModel?.score(context, c.text) ?: 0.0).coerceIn(-3.0, 3.0)

        // Explicit user words remain stronger than learned/static terms, but via
        // a language prior rather than the old large fixed result-kind scores.
        if (c.kind == Kind.USER_EXACT) language += USER_DICTIONARY_LOG_BONUS

        // Mild term-count regularization prevents over-segmented phrases from
        // beating equally probable whole-word entries.
        if (c.termCount > 1) {
            val boundaryCount = if (reading.length >= SENTENCE_READING_THRESHOLD) {
                minOf(c.termCount - 1, SENTENCE_BOUNDARY_PENALTY_CAP)
            } else {
                c.termCount - 1
            }
            language += boundaryCount * MULTI_TERM_BOUNDARY_LOG_PROBABILITY
        }

        val recency = recencyBoost(maxOf(exactLast(reading, c.text), globalLast(c.text)))
        val base = c.inputLogProbability + PRIOR_STRENGTH * language + recency -
            c.sourceOrder.coerceAtMost(512) * STABLE_ORDER_EPSILON
        return ScoreSignals(base, dynamic, contextBoost, corpusContext, corpusSurface, recency)
    }

    private fun candidateFeatures(
        reading: String,
        context: String,
        c: Candidate,
        supplied: ScoreSignals? = null
    ): FloatArray {
        val s = supplied ?: scoreSignals(reading, context, c)
        val exactKind = if (c.kind in EXACT_KINDS) 1f else 0f
        val closeKind = if (c.kind == Kind.CLOSE_MATCH) 1f else 0f
        val multiKind = if (c.kind == Kind.MULTI_TERM) 1f else 0f
        val prefixKind = if (c.kind == Kind.PREFIX || c.kind == Kind.PARTIAL) 1f else 0f
        val lengthDenom = maxOf(1, reading.length, c.text.length).toDouble()
        val lengthDelta = ((c.text.length - reading.length) / lengthDenom).coerceIn(-1.0, 1.0)
        val kanjiRatio = if (c.text.isEmpty()) 0.0 else
            c.text.count { it.code in 0x3400..0x9FFF }.toDouble() / c.text.length.toDouble()

        val features = FloatArray(AdaptiveNeuralRanker.INPUTS)
        val base = floatArrayOf(
            1f,
            tanh(s.base / 4.0).toFloat(),
            tanh(s.corpusContext / 3.0).toFloat(),
            tanh(s.corpusSurface / 3.0).toFloat(),
            tanh(c.inputLogProbability / 5.0).toFloat(),
            tanh(c.languageLogPrior / 3.0).toFloat(),
            tanh(s.dynamic / 3.0).toFloat(),
            tanh(s.contextBoost / 3.0).toFloat(),
            tanh(s.recency).toFloat(),
            exactKind,
            closeKind,
            multiKind,
            prefixKind,
            ((c.termCount.coerceIn(1, 5) - 1) / 4.0).toFloat(),
            lengthDelta.toFloat(),
            (kanjiRatio * 2.0 - 1.0).toFloat()
        )
        base.copyInto(features)
        for (i in 0 until 8) {
            features[16 + i] = lexicalHashFeature(c.text, HASH_SEEDS[i])
            features[24 + i] = lexicalHashFeature(context.takeLast(48) + SEP + c.text, HASH_SEEDS[i + 8])
        }
        return features
    }

    /** Signed hash projections let the tiny neural model learn individual words
     * and context+word preferences without storing a huge embedding table. */
    private fun lexicalHashFeature(text: String, seed: Int): Float {
        var h = seed
        for (ch in text) {
            h = (h xor ch.code) * 0x01000193
            h = h xor (h ushr 13)
        }
        val magnitude = ((h ushr 8) and 0x7fff) / 16383.5f - 1f
        return magnitude.coerceIn(-1f, 1f)
    }

    private fun dynamicReadingBoost(reading: String, value: String): Double {
        val list = rememberedForReading(reading)
        val count = exactCount(reading, value)
        if (count <= 0 && value !in list) return 0.0

        val universe = if (list.isEmpty()) listOf(value) else list
        val total = universe.sumOf { exactCount(reading, it).coerceAtLeast(0).toLong() }.coerceAtLeast(1L)
        val vocab = universe.size.coerceAtLeast(1)
        val p = (count + DYNAMIC_ALPHA) / (total + DYNAMIC_ALPHA * vocab)
        val uniform = 1.0 / vocab
        return ln((p / uniform).coerceAtLeast(MIN_PROBABILITY))
    }

    private fun dynamicGlobalBoost(value: String): Double {
        val list = recentGlobal(MAX_GLOBAL_RECENT)
        val count = globalCount(value)
        if (count <= 0 && value !in list) return 0.0
        val universe = if (list.isEmpty()) listOf(value) else list
        val total = universe.sumOf { globalCount(it).coerceAtLeast(0).toLong() }.coerceAtLeast(1L)
        val vocab = universe.size.coerceAtLeast(1)
        val p = (count + DYNAMIC_ALPHA) / (total + DYNAMIC_ALPHA * vocab)
        val uniform = 1.0 / vocab
        return ln((p / uniform).coerceAtLeast(MIN_PROBABILITY))
    }

    private fun contextLogBoost(context: String, candidate: String): Double {
        val tokens = scoringTokens.get() ?: tokenizeContext(context)
        if (tokens.isEmpty()) return 0.0

        var dynamicBoost = 0.0
        var backoffWeight = 1.0
        for (order in minOf(MAX_NGRAM_ORDER - 1, tokens.size) downTo 1) {
            val key = tokens.takeLast(order).joinToString(SEP)
            val options = dynamicNext(key)
            val count = ngramCount(key, candidate)
            if (count > 0 && options.isNotEmpty()) {
                val total = options.sumOf { ngramCount(key, it).coerceAtLeast(0).toLong() }.coerceAtLeast(1L)
                val vocab = options.size.coerceAtLeast(1)
                val p = (count + NGRAM_ALPHA) / (total + NGRAM_ALPHA * vocab)
                val uniform = 1.0 / vocab
                dynamicBoost += backoffWeight * ln((p / uniform).coerceAtLeast(MIN_PROBABILITY))
                dynamicBoost += backoffWeight * recencyBoost(ngramLast(key, candidate)) * 0.25
                // Longest matching context dominates; shorter contexts are a
                // backoff signal instead of an independent full-strength bonus.
                backoffWeight *= NGRAM_BACKOFF_FACTOR
            } else {
                backoffWeight *= NGRAM_BACKOFF_FACTOR
            }
        }

        var staticBoost = 0.0
        val last = tokens.lastOrNull()
        if (last != null) {
            val map = staticTransitions[last].orEmpty()
            val count = map[candidate] ?: 0
            if (count > 0 && map.isNotEmpty()) {
                val total = map.values.sum().coerceAtLeast(1)
                val p = (count + STATIC_TRANSITION_ALPHA) /
                    (total + STATIC_TRANSITION_ALPHA * map.size)
                val uniform = 1.0 / map.size
                staticBoost = ln((p / uniform).coerceAtLeast(MIN_PROBABILITY))
            }
        }

        return DYNAMIC_LANGUAGE_WEIGHT * dynamicBoost + STATIC_CONTEXT_WEIGHT * staticBoost
    }

    private fun classifyExternalCandidate(reading: String, value: String, sourceOrder: Int): Candidate {
        if (userDictionary.isExactUserWord(reading, value)) {
            return Candidate(value, Kind.USER_EXACT, reading, sourceOrder = sourceOrder)
        }
        if (isRememberedExact(reading, value)) {
            return Candidate(
                value, Kind.DYNAMIC_EXACT, reading,
                languageLogPrior = dynamicReadingBoost(reading, value), sourceOrder = sourceOrder
            )
        }
        exact[reading].orEmpty().firstOrNull { it.surface == value }?.let { lex ->
            return Candidate(
                value, Kind.STATIC_EXACT, reading,
                staticRank = lex.rank, languageLogPrior = lexemeLogPrior(lex), sourceOrder = sourceOrder
            )
        }
        inflectedExact[reading].orEmpty().firstOrNull { it.surface == value }?.let { lex ->
            return Candidate(
                value, Kind.INFLECTED_EXACT, reading,
                staticRank = lex.rank,
                languageLogPrior = lexemeLogPrior(lex) + INFLECTION_LOG_PENALTY,
                sourceOrder = sourceOrder
            )
        }
        if (value == toKatakana(reading)) {
            return Candidate(value, Kind.KATAKANA, reading, inputLogProbability = KATAKANA_LOG_PROBABILITY, sourceOrder = sourceOrder)
        }
        if (value == reading) {
            return Candidate(value, Kind.VERBATIM, reading, inputLogProbability = ln(VERBATIM_BACKOFF), sourceOrder = sourceOrder)
        }

        val knownReading = surfaceReadings[value].orEmpty().firstOrNull()
        if (knownReading != null) {
            val lex = exact[knownReading].orEmpty().firstOrNull { it.surface == value }
            val prior = lex?.let(::lexemeLogPrior) ?: 0.0
            if (knownReading.startsWith(reading) && knownReading.length > reading.length) {
                val extra = knownReading.length - reading.length
                return Candidate(
                    value, Kind.PREFIX, knownReading,
                    staticRank = lex?.rank ?: 0,
                    inputLogProbability = PREFIX_BASE_LOG_PROBABILITY +
                        extra * ln(1.0 - PROGRESSIVE_PREFIX_PENALTY),
                    languageLogPrior = prior,
                    extraChars = extra,
                    sourceOrder = sourceOrder
                )
            }
            val edit = kanaEditLogProbability(reading, knownReading)
            if (edit.corrections in 1..MAX_CORRECTION_EDITS && edit.score.isFinite()) {
                return Candidate(
                    value, Kind.CLOSE_MATCH, knownReading,
                    staticRank = lex?.rank ?: 0,
                    inputLogProbability = edit.score + ln(CLOSE_MATCH_CONFIDENCE_FACTOR),
                    languageLogPrior = prior,
                    sourceOrder = sourceOrder
                )
            }
        }

        return Candidate(
            value, Kind.PARTIAL, reading,
            inputLogProbability = ln(PARTIAL_PROBABILITY),
            sourceOrder = sourceOrder
        )
    }

    private fun buildCandidateLookup(reading: String, highAccuracy: Boolean): Map<String, Candidate> {
        val raw = ArrayList<Candidate>()
        appendUserExact(raw, reading)
        appendDynamicExact(raw, reading)
        appendStaticExact(raw, reading)
        appendInflectedExact(raw, reading)
        appendPrefix(raw, reading, if (highAccuracy) PREFIX_CANDIDATE_LIMIT else FAST_PREFIX_READINGS)
        appendPartial(raw, reading, if (highAccuracy) MAX_PARTIAL_RANK else 8)
        if (highAccuracy) {
            if (reading.length < SENTENCE_READING_THRESHOLD) appendCloseMatch(raw, reading)
            appendUnknownHeadPhrase(raw, reading)
            appendMultiTerm(raw, reading)
        }
        appendFallback(raw, reading, raw.isNotEmpty())
        val out = LinkedHashMap<String, Candidate>()
        raw.forEach { c -> out.putIfAbsent(c.text, c) }
        return out
    }

    private fun segmentMatches(
        reading: String,
        start: Int,
        personal: Map<String, List<Lexeme>> = emptyMap(),
        numeric: Map<String, List<Lexeme>> = emptyMap()
    ): List<Pair<Int, Lexeme>> {
        val out = ArrayList<Pair<Int, Lexeme>>()
        val segmentLimit = maxOf(BASE_SEGMENT_READING_CHARS, maxLexiconReadingLength)
            .coerceAtMost(MAX_SUPPORTED_READING_CHARS)
        val maxEnd = minOf(reading.length, start + segmentLimit)
        for (end in (start + 1)..maxEnd) {
            val piece = reading.substring(start, end)
            exact[piece].orEmpty().take(NUM_EXACT_MATCH_LIMIT).forEach { out += end to it }
            inflectedExact[piece].orEmpty().take(NUM_EXACT_MATCH_LIMIT).forEach { out += end to it }
            synthesizedInflections(piece).take(NUM_EXACT_MATCH_LIMIT).forEach { out += end to it }
        }

        personal.forEach { (r, words) ->
            if (reading.startsWith(r, start)) {
                words.forEach { out += (start + r.length) to it }
            }
        }

        numeric.forEach { (r, words) ->
            if (reading.startsWith(r, start)) {
                words.forEach { out += (start + r.length) to it }
            }
        }

        // Keep alternative boundaries: a longer dictionary match is evidence,
        // not proof that a short particle path is invalid.
        FUNCTION_WORDS.sortedByDescending { it.length }.forEach { word ->
            if (!reading.startsWith(word, start)) return@forEach
            val end = start + word.length
            if (end > maxEnd) return@forEach
            out += end to Lexeme(word, word, FUNCTION_WORD_RANK)
        }

        return out
            .asSequence()
            .sortedBy { it.second.rank }
            .distinctBy { it.first to it.second.surface }
            .sortedWith(
                compareByDescending<Pair<Int, Lexeme>> { it.first - start }
                    .thenBy { it.second.rank }
            )
            .toList()
    }

    // The imported lexicon offset only controls whole-word source priority.
    // Applying the full offset on every long-word edge favors splitting names
    // into cheap core words. Discount it for readings of at least four kana;
    // preserve short-word priors so rare one-kana kanji do not swamp particles.
    private fun latticeLexemePrior(lex: Lexeme): Double {
        val rankPrior = -ln(1.0 + (lex.rank - if (lex.reading.length >= 4) lex.sourceRankOffset * 0.65 else 0.0)
            .coerceAtLeast(0.0) * STATIC_RANK_SCALE)
        // Global corpus frequency of the surface: without it, rare dictionary
        // headwords (勾引) win lattice paths over everyday words (工員) purely
        // by per-reading list order, and the correct path never becomes a
        // candidate for the scoring stage to rescue.
        val frequencyPrior = surfacePrior[lex.surface]
            ?.let { STATIC_SURFACE_WEIGHT * -ln(1.0 + it) } ?: 0.0
        return rankPrior + frequencyPrior
    }

    private fun lexemeLogPrior(lex: Lexeme): Double {
        // A small Zipf-like prior from dictionary order.  Fluency's static model
        // stores real LM probabilities; FlickQ's compact TSV only has rank order.
        return -ln(1.0 + lex.rank * STATIC_RANK_SCALE)
    }

    /**
     * Viterbi edit lattice.  Returns the most probable edit path and number of
     * non-match operations.  This approximates keypress-corrected predictions
     * without requiring SwiftKey's proprietary touch model.
     */
    private fun kanaEditLogProbability(input: String, target: String): EditState {
        val n = input.length
        val m = target.length
        val neg = Double.NEGATIVE_INFINITY
        val scores = Array(n + 1) { DoubleArray(m + 1) { neg } }
        val corrections = Array(n + 1) { IntArray(m + 1) { Int.MAX_VALUE / 4 } }
        scores[0][0] = 0.0
        corrections[0][0] = 0

        fun relax(i: Int, j: Int, score: Double, corr: Int) {
            if (corr > MAX_CORRECTION_EDITS) return
            if (score > scores[i][j] || (score == scores[i][j] && corr < corrections[i][j])) {
                scores[i][j] = score
                corrections[i][j] = corr
            }
        }

        for (i in 0..n) {
            if (cancelled()) return EditState(neg, Int.MAX_VALUE)
            for (j in 0..m) {
                val base = scores[i][j]
                if (!base.isFinite()) continue
                val corr = corrections[i][j]

                if (i < n && j < m) {
                    if (input[i] == target[j]) {
                        relax(i + 1, j + 1, base, corr)
                    } else {
                        val p = substitutionProbability(input[i], target[j])
                        relax(i + 1, j + 1, base + ln(p), corr + 1)
                    }
                }

                // Fluency's layout config disables generic skip, but the base
                // replace probability is non-zero.  Use it as the conservative
                // floor for a missing/extra kana in this text-only approximation.
                if (i < n) {
                    val p = if (input[i].isWhitespace()) INFER_SPACE_PROBABILITY else REPLACE_PROBABILITY
                    relax(i + 1, j, base + ln(p), corr + 1)
                }
                if (j < m) {
                    val p = if (target[j].isWhitespace()) INFER_SPACE_PROBABILITY else REPLACE_PROBABILITY
                    relax(i, j + 1, base + ln(p), corr + 1)
                }

                if (i + 1 < n && j + 1 < m &&
                    input[i] == target[j + 1] && input[i + 1] == target[j]
                ) {
                    relax(i + 2, j + 2, base + ln(SWAP_PROBABILITY), corr + 1)
                }
            }
        }
        return EditState(scores[n][m], corrections[n][m])
    }

    private fun substitutionProbability(a: Char, b: Char): Double {
        if (a == b) return 1.0
        if (baseKana(a) == baseKana(b)) return KEYPRESS_RELATED_PROBABILITY
        val ga = kanaGroup(a)
        val gb = kanaGroup(b)
        if (ga >= 0 && ga == gb) return KEYPRESS_SAME_KEY_PROBABILITY
        if (isNearbyKanaGroup(ga, gb)) return KEYPRESS_NEIGHBOR_PROBABILITY
        return ANYKEY_PROBABILITY
    }

    private fun isNearbyKanaGroup(a: Int, b: Int): Boolean {
        if (a < 0 || b < 0) return false
        return abs(a - b) == 1
    }

    private fun learnNgrams(
        contextTokens: List<String>,
        value: String,
        weight: Int,
        now: Long,
        edit: SharedPreferences.Editor
    ) {
        if (contextTokens.isEmpty()) return
        for (order in 1..minOf(MAX_NGRAM_ORDER - 1, contextTokens.size)) {
            val key = contextTokens.takeLast(order).joinToString(SEP)
            val delta = max(1, weight * order)
            val countKey = ngramCountKey(key, value)
            edit.putInt(countKey, saturatingAdd(prefs.getInt(countKey, 0), delta))
            edit.putLong(ngramLastKey(key, value), now)
            rememberString(ngramListKey(key), value, MAX_NGRAM_FANOUT, edit)
        }
    }

    private fun tokenizeContext(text: String): List<String> {
        val context = normalizeContext(text)
        if (context.isBlank()) return emptyList()

        val tokens = ArrayList<String>()
        var cursor = 0
        while (cursor < context.length) {
            val c = context[cursor]
            if (c.isWhitespace() || c in PUNCTUATION) {
                cursor++
                continue
            }

            var best: String? = null
            val maxEnd = minOf(context.length, cursor + MAX_CONTEXT_TOKEN_CHARS)
            for (end in maxEnd downTo cursor + 1) {
                val piece = context.substring(cursor, end)
                if (surfacePrior.containsKey(piece) || globalCount(piece) > 0) {
                    best = piece
                    break
                }
            }

            if (best == null) {
                var end = cursor + 1
                while (end < context.length && end - cursor < 8) {
                    val next = context[end]
                    if (next.isWhitespace() || next in PUNCTUATION) break
                    var startsKnown = false
                    val probeEnd = minOf(context.length, end + MAX_CONTEXT_TOKEN_CHARS)
                    for (p in probeEnd downTo end + 1) {
                        if (surfacePrior.containsKey(context.substring(end, p))) {
                            startsKnown = true
                            break
                        }
                    }
                    if (startsKnown) break
                    end++
                }
                best = context.substring(cursor, end)
            }
            tokens += best
            cursor += best.length
        }
        return tokens.takeLast(MAX_CONTEXT_TOKENS)
    }

    private fun loadLexicon(context: Context) {
        // Keep the hand-curated compact lexicon first so its candidate order wins
        // ties, then merge the much larger NAIST-JDIC-derived kana->surface index.
        loadLexiconAsset(context, CORE_DICTIONARY_ASSET, generateInflections = true, rankOffset = 0)
        runCatching {
            loadLexiconAsset(context, "jp_web_words.tsv", generateInflections = false, rankOffset = 12)
            loadLexiconAsset(context, "jp_neologd.tsv", generateInflections = false, rankOffset = 18)
            loadLexiconAsset(context, "jp_colloquial.tsv", generateInflections = false, rankOffset = 3)
            loadLexiconAsset(context, "jp_proper_names.tsv", generateInflections = false, rankOffset = 18)
        }
        runCatching {
            loadLexiconAsset(
                context,
                LARGE_DICTIONARY_ASSET,
                generateInflections = false,
                rankOffset = LARGE_DICTIONARY_RANK_OFFSET
            )
        }
    }

    private fun loadLexiconAsset(
        context: Context,
        assetName: String,
        generateInflections: Boolean,
        rankOffset: Int
    ) {
        context.assets.open(assetName).use { input ->
            BufferedReader(InputStreamReader(input, Charsets.UTF_8), 64 * 1024).forEachLine { raw ->
                val line = raw.trim()
                if (line.isBlank() || line.startsWith("#")) return@forEachLine
                val parts = line.split('\t', limit = 2)
                if (parts.size != 2) return@forEachLine
                val reading = normalizeReading(parts[0])
                if (reading.isBlank() || reading.length > MAX_SUPPORTED_READING_CHARS) return@forEachLine
                val bucket = exact.getOrPut(reading) { mutableListOf() }
                parts[1].split(',')
                    .asSequence()
                    .map { it.trim() }
                    .filter { it.isNotBlank() && it.length <= MAX_LEARNED_TEXT_CHARS }
                    .take(MAX_SURFACES_PER_DICTIONARY_READING)
                    .forEachIndexed { rank, surface ->
                        if (bucket.none { it.surface == surface }) {
                            val lex = Lexeme(reading, surface, rank + rankOffset, generateInflections, rankOffset)
                            bucket += lex
                            if (generateInflections) coreLexemes += lex
                            // v2.42.0: large-lexicon verbs are NOT expanded
                            // here. Their inflected forms are synthesized on
                            // demand by synthesizedInflections() from the
                            // lemma entries already in this bucket, so the
                            // memory cost of 〜ました/〜ている forms for
                            // ~200k readings stays near zero.
                        }
                        val effectiveRank = rank + rankOffset
                        surfacePrior[surface] = minOf(surfacePrior[surface] ?: Int.MAX_VALUE, effectiveRank)
                        surfaceReadings.getOrPut(surface) { mutableListOf() }.apply {
                            if (reading !in this) add(reading)
                        }
                    }
            }
        }
    }

    /**
     * Build a small morphology layer from dictionary lemmas. SwiftKey's Japanese
     * language model handles inflection inside its language pack; FlickQ's compact
     * TSV stores mostly dictionary forms, so we generate the common forms needed
     * by composing text and multi-term conversion.
     */
    /**
     * Conservative verb-shape test for large-lexicon inflection generation.
     * The TSV has no POS tags, so require the surface to end with the same
     * kana as the reading (okurigana) and to contain a kanji: that pattern is
     * overwhelmingly verb lemmas, while nouns whose reading merely ends in a
     * godan kana (e.g. 理由/ゆう) fail the surface check. Compound 〜する verbs
     * are excluded because their te/polite forms are irregular (して/します),
     * not the godan forms the generator would produce.
     */
    private fun isVerbLikeForInflection(reading: String, surface: String): Boolean {
        if (reading.length < 2 || surface.length < 2) return false
        if (reading.length > 2 && reading.endsWith("する")) return false
        if (reading.length > 2 && reading.endsWith("くる")) return false
        val ending = reading.last()
        if (ending !in GODAN_ENDINGS) return false
        if (!surface.endsWith(ending)) return false
        return surface.any { it in '\u4E00'..'\u9FFF' }
    }

    private fun buildInflectionIndex() {
        inflectedExact.clear()
        coreLexemes.forEach { lex ->
            if (!lex.generateInflections) return@forEach
            generatedInflections(lex).forEach inflection@{ (reading, surface) ->
                if (reading == lex.reading || reading.isBlank() || surface.isBlank()) return@inflection
                val bucket = inflectedExact.getOrPut(reading) { mutableListOf() }
                if (bucket.none { it.surface == surface }) {
                    bucket += Lexeme(reading, surface, lex.rank + INFLECTION_RANK_PENALTY)
                }
            }
        }
    }

    /**
     * v2.42.0 on-demand inflections for lexemes that were loaded without
     * inflection generation (the large NAIST lexicon and the web/neologd
     * lists). Before v2.42.0 those verbs had no 〜ました/〜ている forms at
     * all: ゆるしました produced only garbage splits because 許す exists
     * solely in the large lexicon. Materializing every form at load time
     * costs ~90 MB of extra index (measured on the JVM harness), so instead
     * the lemma readings that could produce [piece] are reconstructed from
     * its inflection suffix, looked up in the exact index, and verified by
     * actually generating the lemma's inflections and keeping only exact
     * matches. False reconstructions are therefore harmless.
     */
    private fun synthesizedInflections(piece: String): List<Lexeme> {
        if (piece.length < 3) return emptyList()
        val lemmas = candidateLemmaReadings(piece)
        if (lemmas.isEmpty()) return emptyList()
        val out = ArrayList<Lexeme>()
        for (lemma in lemmas) {
            if (lemma.length < 2) continue
            for (lex in exact[lemma].orEmpty()) {
                if (lex.generateInflections) continue
                if (!isVerbLikeForInflection(lemma, lex.surface)) continue
                for ((reading, surface) in generatedInflections(lex)) {
                    if (reading == piece && out.none { it.surface == surface }) {
                        out += Lexeme(piece, surface, lex.rank + INFLECTION_RANK_PENALTY)
                    }
                }
            }
        }
        return out
    }

    /** Reconstruct possible lemma readings for an inflected [piece]. */
    private fun candidateLemmaReadings(piece: String): Set<String> {
        val out = LinkedHashSet<String>()
        fun stemLemmas(stem: String, row: Map<Char, Char>) {
            if (stem.isEmpty()) return
            row[stem.last()]?.let { out += stem.dropLast(1) + it }
            out += stem + "る"
            if (stem.last() == 'し') {
                out += stem.dropLast(1) + "する"
                if (stem == "し") out += "する"
            }
            if (stem == "き") out += "くる"
        }
        fun teLemmas(form: String) {
            val replacements = listOf(
                "いて" to "く", "いで" to "ぐ", "して" to "す", "して" to "する",
                "って" to "う", "って" to "つ", "って" to "る",
                "んで" to "む", "んで" to "ぶ", "んで" to "ぬ",
                "て" to "る", "で" to "る"
            )
            for ((suffix, lemmaSuffix) in replacements) {
                if (form.endsWith(suffix)) out += form.dropLast(suffix.length) + lemmaSuffix
            }
            if (form == "して") out += "する"
            if (form == "きて") out += "くる"
        }
        fun taLemmas(form: String) {
            val replacements = listOf(
                "いた" to "く", "いだ" to "ぐ", "した" to "す", "した" to "する",
                "った" to "う", "った" to "つ", "った" to "る",
                "んだ" to "む", "んだ" to "ぶ", "んだ" to "ぬ",
                "た" to "る", "だ" to "る"
            )
            for ((suffix, lemmaSuffix) in replacements) {
                if (form.endsWith(suffix)) out += form.dropLast(suffix.length) + lemmaSuffix
            }
            if (form == "した") out += "する"
            if (form == "きた") out += "くる"
        }
        when {
            piece.endsWith("ましょう") -> stemLemmas(piece.dropLast(3), GODAN_I_TO_U)
            piece.endsWith("なければ") -> stemLemmas(piece.dropLast(4), GODAN_A_TO_U)
            piece.endsWith("られませんでした") -> out += piece.dropLast(8) + "る"
            piece.endsWith("られません") -> out += piece.dropLast(5) + "る"
            piece.endsWith("られました") -> out += piece.dropLast(5) + "る"
            piece.endsWith("られます") -> out += piece.dropLast(4) + "る"
            piece.endsWith("られなかった") -> out += piece.dropLast(6) + "る"
            piece.endsWith("られない") -> out += piece.dropLast(4) + "る"
            piece.endsWith("ませんでした") -> {
                stemLemmas(piece.dropLast(6), GODAN_I_TO_U)
                stemLemmas(piece.dropLast(6), GODAN_E_TO_U)
            }
            piece.endsWith("ません") -> {
                stemLemmas(piece.dropLast(3), GODAN_I_TO_U)
                stemLemmas(piece.dropLast(3), GODAN_E_TO_U)
            }
            piece.endsWith("ました") -> {
                stemLemmas(piece.dropLast(3), GODAN_I_TO_U)
                stemLemmas(piece.dropLast(3), GODAN_E_TO_U)
            }
            piece.endsWith("ます") -> {
                stemLemmas(piece.dropLast(2), GODAN_I_TO_U)
                stemLemmas(piece.dropLast(2), GODAN_E_TO_U)
            }
            piece.endsWith("たかった") -> stemLemmas(piece.dropLast(4), GODAN_I_TO_U)
            piece.endsWith("たくない") -> stemLemmas(piece.dropLast(4), GODAN_I_TO_U)
            piece.endsWith("たくて") -> stemLemmas(piece.dropLast(3), GODAN_I_TO_U)
            piece.endsWith("たい") -> stemLemmas(piece.dropLast(2), GODAN_I_TO_U)
            piece.endsWith("なかった") -> {
                stemLemmas(piece.dropLast(4), GODAN_A_TO_U)
                stemLemmas(piece.dropLast(4), GODAN_E_TO_U)
            }
            piece.endsWith("ない") -> {
                stemLemmas(piece.dropLast(2), GODAN_A_TO_U)
                stemLemmas(piece.dropLast(2), GODAN_E_TO_U)
            }
            piece.endsWith("ている") -> teLemmas(piece.dropLast(3))
            piece.endsWith("てる") -> teLemmas(piece.dropLast(2))
            piece.endsWith("ていた") -> teLemmas(piece.dropLast(3))
            piece.endsWith("てた") -> teLemmas(piece.dropLast(2))
            piece.endsWith("れば") -> stemLemmas(piece.dropLast(2), GODAN_E_TO_U)
            piece.endsWith("よう") && piece.length >= 3 -> stemLemmas(piece.dropLast(2), GODAN_O_TO_U)
            piece.endsWith("られる") -> out += piece.dropLast(3) + "る"
            piece.endsWith("させる") -> out += piece.dropLast(3) + "る"
            piece.endsWith("れる") -> stemLemmas(piece.dropLast(2), GODAN_A_TO_U)
            piece.endsWith("せる") -> stemLemmas(piece.dropLast(2), GODAN_A_TO_U)
            piece.endsWith("る") && piece.length >= 3 ->
                stemLemmas(piece.dropLast(1), GODAN_E_TO_U)
            piece.endsWith("て") || piece.endsWith("で") -> teLemmas(piece)
            piece.endsWith("た") || piece.endsWith("だ") -> taLemmas(piece)
            else -> Unit
        }
        return out
    }

    private fun generatedInflections(lex: Lexeme): List<Pair<String, String>> {
        val r = lex.reading
        val s = lex.surface
        if (r.length < 2 || s.isEmpty()) return emptyList()

        // The TSV has no POS tags. Restrict adjective rules to verified lemmas;
        // ending in い alone would incorrectly inflect nouns such as 世界 and 携帯.
        if (r in I_ADJECTIVE_READINGS && s.endsWith('い')) {
            val readingStem = r.dropLast(1)
            val surfaceStem = s.dropLast(1)
            return listOf("く", "くて", "かった", "くない", "くなかった",
                "ければ", "すぎる", "すぎて", "すぎた", "すぎます", "すぎない")
                .map { suffix -> (readingStem + suffix) to (surfaceStem + suffix) }
        }

        // Irregular verbs first.
        if (r == "する" && s.endsWith("する")) {
            val stem = s.dropLast(2)
            return listOf(
                "して" to (stem + "して"),
                "してる" to (stem + "してる"),
                "している" to (stem + "している"),
                "してた" to (stem + "してた"),
                "していた" to (stem + "していた"),
                "した" to (stem + "した"),
                "しない" to (stem + "しない"),
                "しなかった" to (stem + "しなかった"),
                "します" to (stem + "します"),
                "しました" to (stem + "しました"),
                "しません" to (stem + "しません"),
                "しませんでした" to (stem + "しませんでした"),
                "すれば" to (stem + "すれば"),
                "しよう" to (stem + "しよう"),
                "しなければ" to (stem + "しなければ"),
                "したい" to (stem + "したい"),
                "したかった" to (stem + "したかった"),
                "したくない" to (stem + "したくない"),
                "できる" to (stem + "できる"),
                "できます" to (stem + "できます"),
                "できました" to (stem + "できました"),
                "できない" to (stem + "できない"),
                "できなかった" to (stem + "できなかった"),
                "される" to (stem + "される"),
                "されます" to (stem + "されます"),
                "された" to (stem + "された"),
                "されて" to (stem + "されて"),
                "されない" to (stem + "されない"),
                "させる" to (stem + "させる"),
                "させます" to (stem + "させます"),
                "させた" to (stem + "させた"),
                "しましょう" to (stem + "しましょう")
            )
        }
        if (r == "くる" && s.endsWith("る")) {
            val stem = s.dropLast(1)
            return listOf(
                "きて" to (stem + "て"),
                "きてる" to (stem + "てる"),
                "きている" to (stem + "ている"),
                "きてた" to (stem + "てた"),
                "きた" to (stem + "た"),
                "こない" to (stem + "ない"),
                "こなかった" to (stem + "なかった"),
                "きます" to (stem + "ます"),
                "きました" to (stem + "ました"),
                "きません" to (stem + "ません"),
                "きませんでした" to (stem + "ませんでした"),
                "くれば" to (stem + "れば"),
                "こよう" to (stem + "よう"),
                "こなければ" to (stem + "なければ"),
                "きたい" to (stem + "たい"),
                "きたかった" to (stem + "たかった"),
                "こられる" to (stem + "られる"),
                "こられます" to (stem + "られます"),
                "こられない" to (stem + "られない"),
                "きましょう" to (stem + "ましょう")
            )
        }

        val ending = r.last()
        if (ending !in GODAN_ENDINGS && ending != 'る') return emptyList()
        if (!s.endsWith(ending)) return emptyList()
        val readingStem = r.dropLast(1)
        val surfaceStem = s.dropLast(1)

        fun progressive(te: String, ta: String): List<Pair<String, String>> = listOf(
            (readingStem + te) to (surfaceStem + te),
            (readingStem + te + "る") to (surfaceStem + te + "る"),
            (readingStem + te + "いる") to (surfaceStem + te + "いる"),
            (readingStem + te + "た") to (surfaceStem + te + "た"),
            (readingStem + te + "いた") to (surfaceStem + te + "いた"),
            (readingStem + ta) to (surfaceStem + ta)
        )

        if (ending == 'る' && isLikelyIchidan(r)) {
            return progressive("て", "た") + listOf(
                (readingStem + "ない") to (surfaceStem + "ない"),
                (readingStem + "なかった") to (surfaceStem + "なかった"),
                (readingStem + "ます") to (surfaceStem + "ます"),
                (readingStem + "ました") to (surfaceStem + "ました"),
                (readingStem + "ません") to (surfaceStem + "ません"),
                (readingStem + "ませんでした") to (surfaceStem + "ませんでした"),
                (readingStem + "れば") to (surfaceStem + "れば"),
                (readingStem + "よう") to (surfaceStem + "よう"),
                (readingStem + "られる") to (surfaceStem + "られる"),
                (readingStem + "させる") to (surfaceStem + "させる"),
                (readingStem + "なければ") to (surfaceStem + "なければ"),
                (readingStem + "たい") to (surfaceStem + "たい"),
                (readingStem + "たかった") to (surfaceStem + "たかった"),
                (readingStem + "たくない") to (surfaceStem + "たくない"),
                (readingStem + "たくて") to (surfaceStem + "たくて"),
                (readingStem + "られます") to (surfaceStem + "られます"),
                (readingStem + "られました") to (surfaceStem + "られました"),
                (readingStem + "られません") to (surfaceStem + "られません"),
                (readingStem + "られませんでした") to (surfaceStem + "られませんでした"),
                (readingStem + "られない") to (surfaceStem + "られない"),
                (readingStem + "られなかった") to (surfaceStem + "られなかった"),
                (readingStem + "させます") to (surfaceStem + "させます"),
                (readingStem + "させました") to (surfaceStem + "させました"),
                (readingStem + "させません") to (surfaceStem + "させません"),
                (readingStem + "させない") to (surfaceStem + "させない"),
                (readingStem + "させなかった") to (surfaceStem + "させなかった"),
                (readingStem + "ましょう") to (surfaceStem + "ましょう")
            )
        }

        val (te, ta) = when (ending) {
            'う', 'つ', 'る' -> "って" to "った"
            'む', 'ぶ', 'ぬ' -> "んで" to "んだ"
            'く' -> if (r == "いく") "って" to "った" else "いて" to "いた"
            'ぐ' -> "いで" to "いだ"
            'す' -> "して" to "した"
            else -> return emptyList()
        }
        val negativeStem = readingStem + GODAN_A_ROW.getValue(ending)
        val politeStem = readingStem + GODAN_I_ROW.getValue(ending)
        val negativeSurfaceStem = surfaceStem + GODAN_A_ROW.getValue(ending)
        val politeSurfaceStem = surfaceStem + GODAN_I_ROW.getValue(ending)
        val conditionalStem = readingStem + GODAN_E_ROW.getValue(ending)
        val conditionalSurfaceStem = surfaceStem + GODAN_E_ROW.getValue(ending)
        val volitionalStem = readingStem + GODAN_O_ROW.getValue(ending)
        val volitionalSurfaceStem = surfaceStem + GODAN_O_ROW.getValue(ending)
        return progressive(te, ta) + listOf(
            (negativeStem + "ない") to (negativeSurfaceStem + "ない"),
            (negativeStem + "なかった") to (negativeSurfaceStem + "なかった"),
            (politeStem + "ます") to (politeSurfaceStem + "ます"),
            (politeStem + "ました") to (politeSurfaceStem + "ました"),
            (politeStem + "ません") to (politeSurfaceStem + "ません"),
            (politeStem + "ませんでした") to (politeSurfaceStem + "ませんでした"),
            (conditionalStem + "ば") to (conditionalSurfaceStem + "ば"),
            (conditionalStem + "る") to (conditionalSurfaceStem + "る"),
            (volitionalStem + "う") to (volitionalSurfaceStem + "う"),
            // Obligation (〜なければ), potential chains, desire (〜たい),
            // passive and causative: everyday forms that previously had no
            // generated surface at all (買えません, 急がなければ).
            (negativeStem + "なければ") to (negativeSurfaceStem + "なければ"),
            (conditionalStem + "ます") to (conditionalSurfaceStem + "ます"),
            (conditionalStem + "ました") to (conditionalSurfaceStem + "ました"),
            (conditionalStem + "ません") to (conditionalSurfaceStem + "ません"),
            (conditionalStem + "ませんでした") to (conditionalSurfaceStem + "ませんでした"),
            (conditionalStem + "ない") to (conditionalSurfaceStem + "ない"),
            (conditionalStem + "なかった") to (conditionalSurfaceStem + "なかった"),
            (conditionalStem + "て") to (conditionalSurfaceStem + "て"),
            (conditionalStem + "た") to (conditionalSurfaceStem + "た"),
            (politeStem + "たい") to (politeSurfaceStem + "たい"),
            (politeStem + "たかった") to (politeSurfaceStem + "たかった"),
            (politeStem + "たくない") to (politeSurfaceStem + "たくない"),
            (politeStem + "たくて") to (politeSurfaceStem + "たくて"),
            (negativeStem + "れる") to (negativeSurfaceStem + "れる"),
            (negativeStem + "れます") to (negativeSurfaceStem + "れます"),
            (negativeStem + "れました") to (negativeSurfaceStem + "れました"),
            (negativeStem + "れません") to (negativeSurfaceStem + "れません"),
            (negativeStem + "れない") to (negativeSurfaceStem + "れない"),
            (negativeStem + "れなかった") to (negativeSurfaceStem + "れなかった"),
            (negativeStem + "れて") to (negativeSurfaceStem + "れて"),
            (negativeStem + "れた") to (negativeSurfaceStem + "れた"),
            (negativeStem + "せる") to (negativeSurfaceStem + "せる"),
            (negativeStem + "せます") to (negativeSurfaceStem + "せます"),
            (negativeStem + "せました") to (negativeSurfaceStem + "せました"),
            (negativeStem + "せません") to (negativeSurfaceStem + "せません"),
            (negativeStem + "せない") to (negativeSurfaceStem + "せない"),
            (negativeStem + "せなかった") to (negativeSurfaceStem + "せなかった"),
            (negativeStem + "せて") to (negativeSurfaceStem + "せて"),
            (negativeStem + "せた") to (negativeSurfaceStem + "せた"),
            (politeStem + "ましょう") to (politeSurfaceStem + "ましょう")
        )
    }

    private fun isLikelyIchidan(reading: String): Boolean {
        if (!reading.endsWith('る') || reading.length < 2) return false
        if (reading in GODAN_RU_EXCEPTIONS) return false
        return reading[reading.length - 2] in ICHIDAN_PRECEDING_KANA
    }

    private fun buildIndexes() {
        allReadings.clear()
        prefixBuckets.clear()
        prefix2Buckets.clear()
        allReadings += exact.keys
        allReadings.sort()
        maxLexiconReadingLength = (exact.keys.asSequence() + inflectedExact.keys.asSequence())
            .maxOfOrNull { it.length }
            ?.coerceAtMost(MAX_SUPPORTED_READING_CHARS)
            ?: 1
        allReadings.forEach { reading ->
            reading.firstOrNull()?.let { prefixBuckets.getOrPut(it) { mutableListOf() }.add(reading) }
            if (reading.length >= 2) {
                prefix2Buckets.getOrPut(reading.substring(0, 2)) { mutableListOf() }.add(reading)
            }
        }
    }

    private fun candidateReadingBucket(reading: String): List<String> {
        if (reading.length >= 2) prefix2Buckets[reading.substring(0, 2)]?.let { return it }
        return reading.firstOrNull()?.let { prefixBuckets[it] }.orEmpty()
    }

    private fun bootstrapStaticTransitions() {
        // Build this tiny heuristic only from the curated core lexicon. Running the
        // old O(vocabulary²) bootstrap over the large NAIST lexicon would slow IME startup.
        val vocab = coreLexemes.map { it.surface }.distinct().filter { it.length in 1..16 }.sortedByDescending { it.length }
        coreLexemes.forEach { lex ->
            val surface = lex.surface
            if (surface.length < 3) return@forEach
            val pieces = ArrayList<String>()
            var pos = 0
            while (pos < surface.length) {
                val match = vocab.firstOrNull { term ->
                    term.length < surface.length && pos + term.length <= surface.length && surface.startsWith(term, pos)
                } ?: break
                pieces += match
                pos += match.length
            }
            if (pos != surface.length || pieces.size < 2) return@forEach
            for (i in 0 until pieces.lastIndex) {
                val map = staticTransitions.getOrPut(pieces[i]) { linkedMapOf() }
                map[pieces[i + 1]] = (map[pieces[i + 1]] ?: 0) + 1
            }
        }
    }

    private fun rememberedForReading(reading: String): List<String> = readStringList(readingListKey(reading))
    private fun isRememberedExact(reading: String, value: String): Boolean = rememberedForReading(reading).contains(value)
    private fun recentGlobal(limit: Int): List<String> = readStringList(GLOBAL_RECENT_KEY).take(limit)
    private fun dynamicNext(key: String): List<String> = readStringList(ngramListKey(key))

    private fun rememberString(key: String, value: String, limit: Int, edit: SharedPreferences.Editor) {
        val list = readStringList(key).toMutableList()
        list.remove(value)
        list.add(0, value)
        val array = JSONArray()
        list.take(limit).forEach(array::put)
        edit.putString(key, array.toString())
    }

    private fun readStringList(key: String): List<String> {
        val raw = prefs.getString(key, "[]") ?: "[]"
        return runCatching {
            val array = JSONArray(raw)
            buildList {
                for (i in 0 until array.length()) {
                    val value = array.optString(i).trim()
                    if (value.isNotBlank()) add(value)
                }
            }
        }.getOrElse { emptyList() }
    }

    private fun exactCount(reading: String, value: String): Int = prefs.getInt(exactCountKey(reading, value), 0)
    private fun exactLast(reading: String, value: String): Long = prefs.getLong(exactLastKey(reading, value), 0L)
    private fun globalCount(value: String): Int = prefs.getInt(globalCountKey(value), 0)
    private fun globalLast(value: String): Long = prefs.getLong(globalLastKey(value), 0L)
    private fun ngramCount(contextKey: String, value: String): Int = prefs.getInt(ngramCountKey(contextKey, value), 0)
    private fun ngramLast(contextKey: String, value: String): Long = prefs.getLong(ngramLastKey(contextKey, value), 0L)

    private fun readingListKey(reading: String) = "reading.list.${digest(reading)}"
    private fun exactCountKey(reading: String, value: String) = "reading.count.${digest(reading + SEP + value)}"
    private fun exactLastKey(reading: String, value: String) = "reading.last.${digest(reading + SEP + value)}"
    private fun globalCountKey(value: String) = "global.count.${digest(value)}"
    private fun globalLastKey(value: String) = "global.last.${digest(value)}"
    private fun ngramListKey(contextKey: String) = "ngram.list.${digest(contextKey)}"
    private fun ngramCountKey(contextKey: String, value: String) = "ngram.count.${digest(contextKey + SEP + value)}"
    private fun ngramLastKey(contextKey: String, value: String) = "ngram.last.${digest(contextKey + SEP + value)}"

    private fun digest(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return bytes.take(12).joinToString("") { "%02x".format(Locale.US, it.toInt() and 0xff) }
    }

    private fun normalizeContext(text: String): String {
        val compact = text.replace(Regex("\\s+"), " ").trim().takeLast(160)
        if (compact.isBlank()) return ""
        val boundary = compact.indexOfLast { it in SENTENCE_BOUNDARIES }
        return when {
            boundary < 0 -> compact.takeLast(120)
            boundary == compact.lastIndex -> ""
            else -> compact.substring(boundary + 1).trimStart().takeLast(120)
        }
    }

    private fun commonPrefixLength(a: String, b: String): Int {
        val limit = minOf(a.length, b.length)
        var i = 0
        while (i < limit && a[i] == b[i]) i++
        return i
    }

    private fun recencyBoost(lastUsed: Long): Double {
        if (lastUsed <= 0L) return 0.0
        val ageHours = (System.currentTimeMillis() - lastUsed).coerceAtLeast(0L) / 3_600_000.0
        return when {
            ageHours < 1 -> 0.70
            ageHours < 24 -> 0.48
            ageHours < 24 * 7 -> 0.26
            ageHours < 24 * 30 -> 0.10
            else -> 0.02
        }
    }

    private fun saturatingAdd(value: Int, delta: Int): Int =
        (value.toLong() + delta).coerceAtMost(MAX_COUNT.toLong()).toInt()

    private fun cancelled(): Boolean = Thread.currentThread().isInterrupted

    companion object {
        private val I_ADJECTIVE_READINGS = setOf(
            "すごい", "あたらしい", "おおきい", "おもしろい", "たかい", "たのしい",
            "ちいさい", "つよい", "はやい", "ふるい", "ほしい", "むずかしい", "よい",
            "わるい", "くらい", "あかるい", "つかいやすい", "ながい", "みじかい",
            "あつい", "あたたかい", "おかしい"
        )

        private const val LEGACY_CONVERSION_PREF_FILE = "flickq_conversion_learning"
        private const val LEGACY_CONTEXT_PREF_FILE = "flickq_japanese_context_prediction"
        private const val LEGACY_FLUENCY_PREF_FILE = "flickq_fluency_dynamic_v1"
        private const val LEARNED_SEGMENT_READINGS = "segment.readings.v2391"
        private const val PREF_FILE = "flickq_fluency_dynamic_v2"
        private const val KEY_LEGACY_LEARNING_CLEARED = "migration.legacy_japanese_learning_cleared"

        // Values observed in the user-supplied SwiftKey 9.13.14.5 APK's current
        // assets/appconfig/fluency/params/models/fluency_params.json for both
        // Japanese `hiragana` and `romaji` layouts, where applicable.
        private const val NODE_EXPANSION_LIMIT = 32
        private const val PREFIX_CANDIDATE_LIMIT = 50_000
        private const val MULTI_TERM_LENIENCY = 45.0
        private const val ANYKEY_PROBABILITY = 3e-5
        private const val REPLACE_PROBABILITY = 3e-6
        private const val SWAP_PROBABILITY = 4.1e-6
        private const val NUM_EXACT_MATCH_LIMIT = 8
        private const val EXACT_MATCH_THRESHOLD = 0.1
        private const val MAX_CORRECTION_RANK = 1
        private const val NUM_CLOSE_MATCH_LIMIT = 1
        private const val MAX_MULTI_TERM_RANK = 56
        private const val MAX_PREFIX_RANK = 3
        private const val MAX_PARTIAL_RANK = 50
        private const val PARTIAL_PROBABILITY = 0.1
        private const val PARTIAL_SKIP_PROBABILITY = 0.001
        private const val PRIOR_STRENGTH = 1.0
        private const val DYNAMIC_LANGUAGE_WEIGHT = 0.33
        private const val CLOSE_MATCH_CONFIDENCE_FACTOR = 0.5
        private const val INFER_SPACE_PROBABILITY = 0.0006
        private const val PROGRESSIVE_PREFIX_PENALTY = 0.03
        private const val VERBATIM_PROBABILITY = 2e-7
        private const val VERBATIM_BACKOFF = 0.02
        private const val EXTENDED_FREQUENCY_THRESHOLD = 3
        private const val EXTENDED_RANK_LIMIT = 1

        // Clean-room mapping from those model concepts onto FlickQ's compact TSV.
        private const val BEAM_WIDTH = NODE_EXPANSION_LIMIT
        private const val FAST_PREFIX_READINGS = 10
        private const val FAST_RESULT_LIMIT = 16
        private const val FULL_RESULT_LIMIT = 64
        private const val BASE_SEGMENT_READING_CHARS = 24
        private const val MAX_SUPPORTED_READING_CHARS = 96
        private const val LONG_READING_THRESHOLD = 12
        private const val SENTENCE_READING_THRESHOLD = 18
        private const val LONG_READING_BEAM_WIDTH = 48
        private const val LONG_NODE_EXPANSION_LIMIT = 36
        private const val SENTENCE_BEAM_WIDTH = 72
        private const val SENTENCE_NODE_EXPANSION_LIMIT = 48
        private const val SENTENCE_BUCKET_GROWTH_FACTOR = 3
        private const val MAX_LONG_MULTI_TERM_RANK = 56
        private const val MAX_SENTENCE_MULTI_TERM_RANK = 56
        private const val MAX_MULTI_TERM_FALLBACK_CHARS = 2
        private const val MAX_LONG_FALLBACK_CHARS = 10
        private const val MAX_SENTENCE_FALLBACK_CHARS = 24
        private const val MAX_LEARNED_TEXT_CHARS = 360
        private const val MAX_SURFACES_PER_DICTIONARY_READING = 8
        private const val CORE_DICTIONARY_ASSET = "jp_dictionary.tsv"
        private const val LARGE_DICTIONARY_ASSET = "jp_naist_dictionary.tsv"
        private const val LARGE_DICTIONARY_RANK_OFFSET = 4
        private const val INFLECTION_RANK_PENALTY = 0
        private const val INFLECTION_LOG_PENALTY = -0.10
        private const val FUNCTION_WORD_RANK = 1
        private const val FUNCTION_EDGE_BONUS = 0.4
        private const val MAX_CORRECTION_EDITS = 2
        private const val MAX_CLOSE_MATCH_SCAN = 3_000
        private const val PREFIX_BASE_LOG_PROBABILITY = -2.15
        private const val PARTIAL_EXTRA_CHAR_PENALTY = 0.16
        private const val MULTI_TERM_INPUT_LOG_PROBABILITY = -0.08
        private const val MULTI_TERM_BOUNDARY_LOG_PROBABILITY = -0.10
        private const val MULTI_TERM_FALLBACK_LOG_PROBABILITY = -7.5
        private const val KATAKANA_LOG_PROBABILITY = -2.30
        private const val KATAKANA_LENGTH_PENALTY = 0.55
        private const val STATIC_RANK_SCALE = 1.0
        private const val STATIC_SURFACE_WEIGHT = 0.12
        private const val USER_DICTIONARY_LOG_BONUS = 1.35
        private const val GLOBAL_DYNAMIC_WEIGHT = 0.35
        private const val STATIC_CONTEXT_WEIGHT = 0.45
        private const val GLOBAL_BACKOFF_WEIGHT = 0.25
        private const val EXTENDED_PREDICTION_BONUS = 0.55
        private const val DYNAMIC_ALPHA = 0.5
        private const val NGRAM_ALPHA = 0.35
        private const val STATIC_TRANSITION_ALPHA = 0.25
        private const val NGRAM_BACKOFF_FACTOR = 0.45
        private const val MIN_PROBABILITY = 1e-12
        private const val STABLE_ORDER_EPSILON = 1e-6
        private const val CORPUS_CONTEXT_WEIGHT = 0.24
        private const val CORPUS_SURFACE_WEIGHT = 0.08
        private const val NEURAL_RERANK_WEIGHT = 0.35
        private const val PRETRAINED_SEQUENCE_WEIGHT = 0.58
        // Keep a conservative neural weight for sentences until device benchmarks
        // validate the full-coverage rolling-window scorer.
        private const val PRETRAINED_LONG_SEQUENCE_WEIGHT = 0.24
        private const val PRETRAINED_MAX_LOG_GAP = 10.0
        private const val FINAL_CONTEXT_WEIGHT = 1.08
        private const val WHOLE_MATCH_SEGMENT_LOG_PENALTY = -0.55
        private const val SENTENCE_BOUNDARY_PENALTY_CAP = 4
        private const val SENTENCE_FALLBACK_LOG_PENALTY = -2.25
        private const val SENTENCE_STATIC_TRANSITION_WEIGHT = 0.12
        private const val SENTENCE_STATIC_TRANSITION_BONUS = 0.10
        private const val NEURAL_NEGATIVE_LIMIT = 8
        private val HASH_SEEDS = intArrayOf(
            0x13579BDF, 0x2468ACE1, 0x10293847, 0x56473829,
            0x6D2B79F5, 0x1B873593, 0x7F4A7C15, 0x31415927,
            0x27182818, 0x5BD1E995, 0x4CF5AD43, 0x165667B1,
            0x2C1B3C6D, 0x45D9F3B, 0x119DE1F3, 0x3449F5D7
        )

        // Numeric grammar tables (longest token first where prefix-related).
        private val NUMERIC_DIGIT_TOKENS: List<Pair<String, Int>> = listOf(
            "きゅう" to 9, "しち" to 7, "なな" to 7, "はち" to 8, "ろく" to 6,
            "いち" to 1, "さん" to 3, "よん" to 4, "いっ" to 1, "ろっ" to 6,
            "はっ" to 8, "ご" to 5, "く" to 9, "し" to 4, "に" to 2
        )
        private val NUMERIC_SPECIAL_TOKENS: List<Pair<String, String>> = listOf(
            "ついたち" to "一日", "ふつか" to "二日", "みっか" to "三日",
            "よっか" to "四日", "いつか" to "五日", "むいか" to "六日",
            "なのか" to "七日", "ようか" to "八日", "ここのか" to "九日",
            "とおか" to "十日", "はつか" to "二十日",
            "ひとり" to "一人", "ふたり" to "二人"
        )
        private val NUMERIC_COUNTERS: List<Pair<String, List<String>>> = listOf(
            "しゅうかん" to listOf("週間"),
            "かげつ" to listOf("か月"), "じかん" to listOf("時間"),
            "がつ" to listOf("月"), "にち" to listOf("日"),
            "ふん" to listOf("分"), "ぷん" to listOf("分"), "びょう" to listOf("秒"),
            "ねん" to listOf("年"), "まい" to listOf("枚"),
            "ほん" to listOf("本"), "ぽん" to listOf("本"), "ぼん" to listOf("本"),
            "ひき" to listOf("匹"), "ぴき" to listOf("匹"), "びき" to listOf("匹"),
            "はい" to listOf("杯"), "ぱい" to listOf("杯"),
            "にん" to listOf("人"), "えん" to listOf("円"),
            "かい" to listOf("回", "階"), "さい" to listOf("歳"),
            "さつ" to listOf("冊"), "だい" to listOf("台"),
            "けん" to listOf("件", "軒"), "ばん" to listOf("番"),
            "くみ" to listOf("組"), "そく" to listOf("足"), "とう" to listOf("頭"),
            "つう" to listOf("通"), "ちゃく" to listOf("着"),
            "じ" to listOf("時"), "ど" to listOf("度"), "わ" to listOf("羽"),
            "こ" to listOf("個")
        )

        // Touch-history/KeyPressModel cannot be copied from SwiftKey.  These
        // probabilities approximate its observable keypress-corrected path for
        // FlickQ's 12-key kana geometry while retaining the APK's any-key floor.
        private const val KEYPRESS_RELATED_PROBABILITY = 0.35
        private const val KEYPRESS_SAME_KEY_PROBABILITY = 0.075
        private const val KEYPRESS_NEIGHBOR_PROBABILITY = 0.0025

        private const val GLOBAL_RECENT_KEY = "global.recent"
        private const val MAX_DYNAMIC_TERMS_PER_READING = 64
        private const val MAX_GLOBAL_RECENT = 192
        private const val MAX_NGRAM_FANOUT = 96
        private const val MAX_NGRAM_ORDER = 5
        private const val MAX_CONTEXT_TOKENS = 8
        private const val MAX_CONTEXT_TOKEN_CHARS = 48
        private const val MAX_COUNT = 1_000_000
        private const val SEP = "\u001F"
        private const val SENTENCE_BOUNDARIES = "。！？!?\n\r"
        private const val PUNCTUATION = "。、！？!?（）()「」『』【】[]…・,:;：；"

        private val EXACT_KINDS = setOf(
            Kind.USER_EXACT, Kind.DYNAMIC_EXACT, Kind.STATIC_EXACT, Kind.INFLECTED_EXACT
        )

        private val FUNCTION_WORDS = setOf(
            "が", "は", "を", "に", "へ", "と", "で", "の", "も", "や", "か", "ね", "よ",
            "から", "まで", "より", "だけ", "しか", "でも", "って", "ので", "のに", "なら",
            "けど", "けれど", "そして", "また"
        )
        private val GODAN_ENDINGS = setOf('う', 'く', 'ぐ', 'す', 'つ', 'ぬ', 'ぶ', 'む', 'る')
        private val GODAN_I_TO_U = mapOf(
            'い' to 'う', 'き' to 'く', 'ぎ' to 'ぐ', 'し' to 'す', 'ち' to 'つ',
            'に' to 'ぬ', 'び' to 'ぶ', 'み' to 'む', 'り' to 'る'
        )
        private val GODAN_A_TO_U = mapOf(
            'わ' to 'う', 'か' to 'く', 'が' to 'ぐ', 'さ' to 'す', 'た' to 'つ',
            'な' to 'ぬ', 'ば' to 'ぶ', 'ま' to 'む', 'ら' to 'る'
        )
        private val GODAN_E_TO_U = mapOf(
            'え' to 'う', 'け' to 'く', 'げ' to 'ぐ', 'せ' to 'す', 'て' to 'つ',
            'ね' to 'ぬ', 'べ' to 'ぶ', 'め' to 'む', 'れ' to 'る'
        )
        private val GODAN_O_TO_U = mapOf(
            'お' to 'う', 'こ' to 'く', 'ご' to 'ぐ', 'そ' to 'す', 'と' to 'つ',
            'の' to 'ぬ', 'ぼ' to 'ぶ', 'も' to 'む', 'ろ' to 'る'
        )
        private val GODAN_A_ROW = mapOf(
            'う' to "わ", 'く' to "か", 'ぐ' to "が", 'す' to "さ", 'つ' to "た",
            'ぬ' to "な", 'ぶ' to "ば", 'む' to "ま", 'る' to "ら"
        )
        private val GODAN_I_ROW = mapOf(
            'う' to "い", 'く' to "き", 'ぐ' to "ぎ", 'す' to "し", 'つ' to "ち",
            'ぬ' to "に", 'ぶ' to "び", 'む' to "み", 'る' to "り"
        )
        private val GODAN_E_ROW = mapOf(
            'う' to "え", 'く' to "け", 'ぐ' to "げ", 'す' to "せ", 'つ' to "て",
            'ぬ' to "ね", 'ぶ' to "べ", 'む' to "め", 'る' to "れ"
        )
        private val GODAN_O_ROW = mapOf(
            'う' to "お", 'く' to "こ", 'ぐ' to "ご", 'す' to "そ", 'つ' to "と",
            'ぬ' to "の", 'ぶ' to "ぼ", 'む' to "も", 'る' to "ろ"
        )
        private val ICHIDAN_PRECEDING_KANA = setOf(
            'い','き','ぎ','し','じ','ち','ぢ','に','ひ','び','ぴ','み','り',
            'え','け','げ','せ','ぜ','て','で','ね','へ','べ','ぺ','め','れ'
        )
        private val GODAN_RU_EXCEPTIONS = setOf(
            "はしる", "はいる", "かえる", "きる", "しる", "いる", "しゃべる", "すべる",
            "へる", "あせる", "かぎる", "にぎる", "まいる"
        )

        private val DAKUTEN_MAP: Map<Char, Char> = mapOf(
            'か' to 'が', 'き' to 'ぎ', 'く' to 'ぐ', 'け' to 'げ', 'こ' to 'ご',
            'さ' to 'ざ', 'し' to 'じ', 'す' to 'ず', 'せ' to 'ぜ', 'そ' to 'ぞ',
            'た' to 'だ', 'ち' to 'ぢ', 'つ' to 'づ', 'て' to 'で', 'と' to 'ど',
            'は' to 'ば', 'ひ' to 'び', 'ふ' to 'ぶ', 'へ' to 'べ', 'ほ' to 'ぼ',
            'う' to 'ゔ',
            'カ' to 'ガ', 'キ' to 'ギ', 'ク' to 'グ', 'ケ' to 'ゲ', 'コ' to 'ゴ',
            'サ' to 'ザ', 'シ' to 'ジ', 'ス' to 'ズ', 'セ' to 'ゼ', 'ソ' to 'ゾ',
            'タ' to 'ダ', 'チ' to 'ヂ', 'ツ' to 'ヅ', 'テ' to 'デ', 'ト' to 'ド',
            'ハ' to 'バ', 'ヒ' to 'ビ', 'フ' to 'ブ', 'ヘ' to 'ベ', 'ホ' to 'ボ',
            'ウ' to 'ヴ'
        )

        private val HANDAKUTEN_MAP: Map<Char, Char> = mapOf(
            'は' to 'ぱ', 'ひ' to 'ぴ', 'ふ' to 'ぷ', 'へ' to 'ぺ', 'ほ' to 'ぽ',
            'ば' to 'ぱ', 'び' to 'ぴ', 'ぶ' to 'ぷ', 'べ' to 'ぺ', 'ぼ' to 'ぽ',
            'ハ' to 'パ', 'ヒ' to 'ピ', 'フ' to 'プ', 'ヘ' to 'ペ', 'ホ' to 'ポ',
            'バ' to 'パ', 'ビ' to 'ピ', 'ブ' to 'プ', 'ベ' to 'ペ', 'ボ' to 'ポ'
        )

        private val KANA_CYCLES: Map<Char, Char> = buildMap {
            fun cycle(chars: String) {
                chars.forEachIndexed { i, c -> put(c, chars[(i + 1) % chars.length]) }
            }
            listOf(
                "かが", "きぎ", "くぐ", "けげ", "こご",
                "さざ", "しじ", "すず", "せぜ", "そぞ",
                "ただ", "ちぢ", "つづ", "てで", "とど",
                "はばぱ", "ひびぴ", "ふぶぷ", "へべぺ", "ほぼぽ",
                "あぁ", "いぃ", "うぅ", "えぇ", "おぉ",
                "やゃ", "ゆゅ", "よょ", "つっ", "わゎ"
            ).forEach(::cycle)
        }

        fun normalizeReading(text: String): String = buildString {
            text.trim().forEach { c ->
                append(if (c.code in 0x30A1..0x30F6) (c.code - 0x60).toChar() else c)
            }
        }

        fun toKatakana(text: String): String = buildString {
            text.forEach { c ->
                append(if (c.code in 0x3041..0x3096) (c.code + 0x60).toChar() else c)
            }
        }

        private fun baseKana(c: Char): Char = when (c) {
            'が' -> 'か'; 'ぎ' -> 'き'; 'ぐ' -> 'く'; 'げ' -> 'け'; 'ご' -> 'こ'
            'ざ' -> 'さ'; 'じ' -> 'し'; 'ず' -> 'す'; 'ぜ' -> 'せ'; 'ぞ' -> 'そ'
            'だ' -> 'た'; 'ぢ' -> 'ち'; 'づ' -> 'つ'; 'で' -> 'て'; 'ど' -> 'と'
            'ば', 'ぱ' -> 'は'; 'び', 'ぴ' -> 'ひ'; 'ぶ', 'ぷ' -> 'ふ'; 'べ', 'ぺ' -> 'へ'; 'ぼ', 'ぽ' -> 'ほ'
            'ぁ' -> 'あ'; 'ぃ' -> 'い'; 'ぅ' -> 'う'; 'ぇ' -> 'え'; 'ぉ' -> 'お'
            'ゃ' -> 'や'; 'ゅ' -> 'ゆ'; 'ょ' -> 'よ'; 'っ' -> 'つ'; 'ゎ' -> 'わ'
            else -> c
        }

        private fun kanaGroup(c: Char): Int = when (baseKana(c)) {
            'あ','い','う','え','お' -> 0
            'か','き','く','け','こ' -> 1
            'さ','し','す','せ','そ' -> 2
            'た','ち','つ','て','と' -> 3
            'な','に','ぬ','ね','の' -> 4
            'は','ひ','ふ','へ','ほ' -> 5
            'ま','み','む','め','も' -> 6
            'や','ゆ','よ' -> 7
            'ら','り','る','れ','ろ' -> 8
            'わ','を','ん' -> 9
            else -> -1
        }
    }
}
