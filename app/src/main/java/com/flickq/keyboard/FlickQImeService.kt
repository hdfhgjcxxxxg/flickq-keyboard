package com.flickq.keyboard

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.ExtractedTextRequest
import android.view.inputmethod.InputMethodSubtype
import android.inputmethodservice.InputMethodService
import java.util.concurrent.Future
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class FlickQImeService : InputMethodService() {
    private var root: KeyboardRootView? = null
    private var mode: KeyboardMode = KeyboardMode.ENGLISH
    private var lastLanguageMode: KeyboardMode = KeyboardMode.ENGLISH
    private var shift = false
    private var capsLock = false
    private var lastShiftTapMs = 0L
    private var japaneseBuffer = ""
    private var japaneseLiteralSuffix = ""
    private lateinit var japaneseEngine: FluencyJapaneseEngine
    private lateinit var englishPredictor: EnglishPredictor
    private lateinit var englishContextPredictor: EnglishContextPredictor
    private lateinit var onlineSuggestions: OnlineSuggestionProvider
    private lateinit var englishPhraseSuggestions: OnlineSuggestionProvider
    private var currentJapaneseCandidates: List<String> = emptyList()
    private var currentEnglishCandidates: List<String> = emptyList()

    private val otpReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != OtpNotificationListenerService.ACTION_OTP_AVAILABLE) return
            val code = intent.getStringExtra(OtpNotificationListenerService.EXTRA_CODE).orEmpty()
            val timestamp = intent.getLongExtra(
                OtpNotificationListenerService.EXTRA_TIMESTAMP,
                0L
            )
            maybeAutoInsertOtp(code, timestamp)
        }
    }

    // Lint cannot see through the API-level guard in onCreate, so the legacy
    // registration is isolated here with the suppression scoped to this one
    // call. It is unreachable on API 33+, and the Android 14 flag mandate
    // does not apply below API 34.
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    private fun registerOtpReceiverLegacy(filter: IntentFilter) {
        @Suppress("DEPRECATION")
        registerReceiver(otpReceiver, filter)
    }

    // Full local conversion includes typo correction + phrase segmentation.
    // Keep that work off the IME main thread so the candidate row can update
    // on the same frame as the key press.
    // Keep at most one queued full-conversion job. A new key press cancels the
    // previous Future and replaces any still-waiting work instead of building a
    // FIFO backlog that would make candidates chase fast flick input.
    private val localConversionExecutor = ThreadPoolExecutor(
        1, 1,
        0L, TimeUnit.MILLISECONDS,
        LinkedBlockingQueue<Runnable>(1),
        ThreadPoolExecutor.DiscardOldestPolicy()
    )
    // Native ONNX calls may not stop immediately on Future.cancel(true).
    // Isolate them so they never occupy the worker needed for the next key.
    private val neuralConversionExecutor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, LinkedBlockingQueue<Runnable>(1),
        ThreadPoolExecutor.DiscardOldestPolicy()
    )
    private var neuralConversionFuture: Future<*>? = null
    private var pendingLocalConversion: Runnable? = null
    private var pendingNeuralConversion: Runnable? = null
    private val localConversionGeneration = AtomicInteger(0)
    // v2.42.0: next-word prediction (Japanese) and English prediction used to
    // run synchronously on the IME main thread — callers posted them with
    // root?.post {}, but that is still the main thread, so the model work
    // (sequence-model snapshot, corpus scoring, phrase lookup) competed with
    // key handling right after every commit. v2.41.1 moved conversion off
    // the main thread; prediction now uses the same pattern: a single
    // worker, at most one queued job, and a generation guard so a stale
    // result can never overwrite fresher candidates.
    private val predictionExecutor = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS,
        LinkedBlockingQueue<Runnable>(1),
        ThreadPoolExecutor.DiscardOldestPolicy()
    )
    private val predictionGeneration = AtomicInteger(0)
    @Volatile private var predictionFuture: Future<*>? = null

    private fun cancelPredictions() {
        predictionGeneration.incrementAndGet()
        predictionFuture?.cancel(false)
        predictionFuture = null
        predictionExecutor.purge()
    }
    @Volatile private var localConversionFuture: Future<*>? = null
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private var pendingSubtypeApply = true
    // Prevent a stale/stray Enter action immediately after rebuilding the keyboard
    // for a language/symbol mode switch.
    private var suppressEnterUntilMs = 0L

    override fun onCreate() {
        super.onCreate()
        japaneseEngine = FluencyJapaneseEngine(this)
        englishPredictor = EnglishPredictor(this)
        englishContextPredictor = EnglishContextPredictor(this)
        onlineSuggestions = OnlineSuggestionProvider()
        englishPhraseSuggestions = OnlineSuggestionProvider()

        val otpFilter = IntentFilter(OtpNotificationListenerService.ACTION_OTP_AVAILABLE)
        // Apps targeting Android 14 (API 34) must state the exported flag for
        // non-system broadcasts. The flagged overload exists since API 33,
        // so every API 33+ device registers with RECEIVER_NOT_EXPORTED and
        // the unflagged legacy call below only ever runs on API 32 or lower,
        // where the mandate does not exist.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(otpReceiver, otpFilter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerOtpReceiverLegacy(otpFilter)
        }

        val saved = Prefs.prefs(this).getString(Prefs.LAST_LANGUAGE, "ja") ?: "ja"
        mode = if (saved == "en") KeyboardMode.ENGLISH else KeyboardMode.JAPANESE
        lastLanguageMode = mode
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Re-render with orientation-aware metrics (landscape uses shorter
        // keys and side insets instead of stretching the portrait layout).
        if (root != null) refresh()
    }

    override fun onCreateInputView(): View {
        root = KeyboardRootView(
            context = this,
            onKey = ::handleKey,
            onCandidate = ::commitCandidate,
            onSettings = {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        )
        refresh()
        return root!!
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        japaneseBuffer = ""
        japaneseLiteralSuffix = ""
        shift = false
        capsLock = false
        lastShiftTapMs = 0L
        suppressEnterUntilMs = 0L
        onlineSuggestions.cancel()
        englishPhraseSuggestions.cancel()
        currentJapaneseCandidates = emptyList()
        cancelLocalConversion()
        cancelPredictions()
        if (!restarting) pendingSubtypeApply = true
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        if (pendingSubtypeApply || !restarting) {
            applyCurrentSystemSubtype()
            pendingSubtypeApply = false
        }
        refresh()
        mainHandler.post { maybeAutoInsertLatestOtp() }
    }

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype?) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        applySubtype(newSubtype)
        pendingSubtypeApply = false
        refresh()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        if (finishingInput) pendingSubtypeApply = true
    }

    override fun onFinishInput() {
        if (mode == KeyboardMode.ENGLISH) learnEnglishWordBeforeBoundary()
        cancelPredictions()
        onlineSuggestions.cancel()
        englishPhraseSuggestions.cancel()
        commitJapaneseBuffer()
        super.onFinishInput()
    }

    override fun onDestroy() {
        onlineSuggestions.close()
        englishPhraseSuggestions.close()
        cancelLocalConversion()
        cancelPredictions()
        localConversionExecutor.shutdownNow()
        neuralConversionExecutor.shutdownNow()
        predictionExecutor.shutdownNow()
        runCatching { unregisterReceiver(otpReceiver) }
        super.onDestroy()
    }

    override fun onWindowShown() {
        super.onWindowShown()
        refresh()
    }

    private fun maybeAutoInsertLatestOtp() {
        val prefs = Prefs.prefs(this)
        if (!prefs.getBoolean(Prefs.OTP_AUTOFILL, true)) return

        val code = prefs.getString(Prefs.OTP_LAST_CODE, "").orEmpty()
        val timestamp = prefs.getLong(Prefs.OTP_LAST_TIMESTAMP, 0L)
        maybeAutoInsertOtp(code, timestamp)
    }

    private fun maybeAutoInsertOtp(code: String, timestamp: Long) {
        if (code.length !in 4..8 || code.any { !it.isDigit() }) return

        val prefs = Prefs.prefs(this)
        if (!prefs.getBoolean(Prefs.OTP_AUTOFILL, true)) return

        val now = System.currentTimeMillis()
        if (timestamp <= 0L ||
            now - timestamp !in 0..OtpNotificationListenerService.OTP_TTL_MS
        ) {
            return
        }

        val consumedAt = prefs.getLong(Prefs.OTP_LAST_CONSUMED_TIMESTAMP, 0L)
        if (timestamp <= consumedAt) return

        if (!looksLikeOtpField()) return

        val ic = currentInputConnection ?: return
        val before = ic.getTextBeforeCursor(24, 0)?.toString().orEmpty()
        val after = ic.getTextAfterCursor(24, 0)?.toString().orEmpty()

        // Avoid duplicating a code that is already present.
        if ((before + after).contains(code)) {
            markOtpConsumed(timestamp)
            return
        }

        // Authentication codes should bypass conversion/learning completely.
        cancelLocalConversion()
        onlineSuggestions.cancel()
        englishPhraseSuggestions.cancel()
        japaneseBuffer = ""
        japaneseLiteralSuffix = ""
        currentJapaneseCandidates = emptyList()
        currentEnglishCandidates = emptyList()
        ic.finishComposingText()
        ic.commitText(code, 1)
        root?.setCandidates(emptyList())

        markOtpConsumed(timestamp)
        haptic()
    }

    private fun markOtpConsumed(timestamp: Long) {
        Prefs.prefs(this).edit()
            .putLong(Prefs.OTP_LAST_CONSUMED_TIMESTAMP, timestamp)
            .remove(Prefs.OTP_LAST_CODE)
            .apply()
    }

    private fun looksLikeOtpField(): Boolean {
        val info = currentInputEditorInfo ?: return false
        val inputClass = info.inputType and InputType.TYPE_MASK_CLASS

        // A phone-number editor is never safe for automatic OTP insertion, even if
        // it is empty. This intentionally favors a missed autofill over a wrong one.
        if (inputClass == InputType.TYPE_CLASS_PHONE) return false

        val extrasText = runCatching {
            info.extras?.keySet()?.joinToString(" ") { key ->
                "$key ${info.extras?.get(key)}"
            }.orEmpty()
        }.getOrDefault("")

        val semanticText = buildString {
            append(info.hintText?.toString().orEmpty())
            append(' ')
            append(info.actionLabel?.toString().orEmpty())
            append(' ')
            append(info.privateImeOptions.orEmpty())
            append(' ')
            append(extrasText)
        }.lowercase()

        // EditorInfo does not expose View.autofillHints directly to an IME, but
        // several editors mirror SMS-OTP hints into privateImeOptions/extras. Use
        // those when present, and otherwise require explicit OTP wording.
        val explicitOtpSemantics = OTP_FIELD_HINTS.any { semanticText.contains(it) } ||
            OTP_AUTOFILL_HINTS.any { semanticText.contains(it) }

        // No generic fallback for empty numeric or password fields. A normal number
        // input or password input must never receive a recent OTP just because it is
        // empty; only explicit OTP semantics opt the field in.
        return explicitOtpSemantics
    }

    private fun handleKey(spec: KeySpec, token: String, direction: FlickDirection) {
        if (token != "@CURSOR_LEFT" && token != "@CURSOR_RIGHT") haptic()
        when (token) {
            "@SHIFT" -> {
                val now = SystemClock.uptimeMillis()
                when {
                    capsLock -> {
                        capsLock = false
                        shift = false
                        lastShiftTapMs = 0L
                    }
                    shift && now - lastShiftTapMs <= 420L -> {
                        capsLock = true
                        shift = false
                        lastShiftTapMs = 0L
                    }
                    shift -> {
                        shift = false
                        lastShiftTapMs = 0L
                    }
                    else -> {
                        shift = true
                        lastShiftTapMs = now
                    }
                }
                refresh()
            }
            "@BACKSPACE" -> backspace()
            "@DELETE_ALL" -> deleteAllText()
            "@SPACE" -> space()
            "@ENTER" -> enter()
            "@ACTION" -> smartAction()
            "@SEARCH" -> searchAction()
            "@SYM" -> switchMode(KeyboardMode.SYMBOLS)
            "@EN" -> switchMode(KeyboardMode.ENGLISH)
            "@JA" -> switchMode(KeyboardMode.JAPANESE)
            "@EMOJI" -> if (mode == KeyboardMode.EMOJI) switchMode(lastLanguageMode) else switchMode(KeyboardMode.EMOJI)
            "@NEXT_IME" -> switchImeOrLanguage()
            "@CLIPBOARD" -> pasteClipboard()
            "@IME_PICKER" -> showImePicker()
            "@HIDE" -> requestHideSelf(0)
            "@CURSOR_LEFT" -> sendCursor(KeyEvent.KEYCODE_DPAD_LEFT)
            "@CURSOR_RIGHT" -> sendCursor(KeyEvent.KEYCODE_DPAD_RIGHT)
            "@JP_MOD" -> {
                if (mode == KeyboardMode.JAPANESE && japaneseBuffer.isNotEmpty()) {
                    japaneseBuffer = japaneseEngine.applyKanaModifier(japaneseBuffer)
                    updateJapaneseComposing()
                }
            }
            "@JP_DAKUTEN" -> {
                if (mode == KeyboardMode.JAPANESE && japaneseBuffer.isNotEmpty()) {
                    val changed = japaneseEngine.applyDakuten(japaneseBuffer)
                    if (changed != japaneseBuffer) {
                        japaneseBuffer = changed
                        updateJapaneseComposing()
                    }
                }
            }
            "@JP_HANDAKUTEN" -> {
                if (mode == KeyboardMode.JAPANESE && japaneseBuffer.isNotEmpty()) {
                    val changed = japaneseEngine.applyHandakuten(japaneseBuffer)
                    if (changed != japaneseBuffer) {
                        japaneseBuffer = changed
                        updateJapaneseComposing()
                    }
                }
            }
            else -> commitToken(token)
        }
    }

    private fun commitToken(token: String) {
        val predictionModeBeforeCommit = predictionLanguageMode()

        // Continue kana input. If digits/symbols were appended immediately before,
        // fold them into the still-active composing text instead of finalizing it.
        if (predictionModeBeforeCommit == KeyboardMode.JAPANESE && isJapaneseComposable(token)) {
            if (japaneseLiteralSuffix.isNotEmpty()) {
                japaneseBuffer += japaneseLiteralSuffix
                japaneseLiteralSuffix = ""
            }
            japaneseBuffer += token
            updateJapaneseComposing()
            return
        }

        val japaneseCompositionActive =
            predictionModeBeforeCommit == KeyboardMode.JAPANESE &&
                (japaneseBuffer.isNotEmpty() || japaneseLiteralSuffix.isNotEmpty())

        // Digits and symbols must NOT finalize Japanese composing text.
        // Keep the Android composing span alive and keep the existing candidates.
        if (japaneseCompositionActive && token.isNotEmpty()) {
            japaneseLiteralSuffix += token
            currentInputConnection?.setComposingText(japaneseComposingText(), 1)

            // Do not ask the conversion engine to reinterpret a mixed kana+symbol string.
            // Render the suffix while retaining raw candidates for learning and commit.
            onlineSuggestions.cancel()
            displayJapaneseCandidates(currentJapaneseCandidates)
            return
        }

        if (mode == KeyboardMode.ENGLISH &&
            token.none { it.isLetter() || it == '\'' || it == '’' || it == '-' }) {
            learnEnglishWordBeforeBoundary()
        }

        val text = if (mode == KeyboardMode.ENGLISH &&
            (shift || capsLock) && token.length == 1 && token[0].isLetter()) {
            token.uppercase()
        } else token

        currentInputConnection?.commitText(text, 1)

        // With no active composing span, digits still leave the prediction row visible.
        if (token.isNotEmpty() && token.all { it.isDigit() }) {
            when (predictionModeBeforeCommit) {
                KeyboardMode.JAPANESE -> displayJapaneseCandidates(currentJapaneseCandidates)
                KeyboardMode.ENGLISH -> root?.setCandidates(currentEnglishCandidates)
                else -> Unit
            }
            return
        }

        if (mode == KeyboardMode.JAPANESE ||
            (mode == KeyboardMode.SYMBOLS && lastLanguageMode == KeyboardMode.JAPANESE)) {
            root?.post { updateJapaneseNextPredictions() }
        }

        if (mode == KeyboardMode.ENGLISH ||
            (mode == KeyboardMode.SYMBOLS && lastLanguageMode == KeyboardMode.ENGLISH)) {
            if (mode == KeyboardMode.ENGLISH && shift && !capsLock && text.any { it.isLetter() }) {
                shift = false
                lastShiftTapMs = 0L
                root?.render(mode, shift, capsLock, lastLanguageMode, currentActionLabel())
            }
            root?.post { updateEnglishPredictions() }
        }
    }

    private fun isJapaneseComposable(token: String): Boolean {
        if (token.startsWith("@") || token.isEmpty()) return false
        return token.all { c -> c.code in 0x3040..0x30ff || c == 'ー' || c == '〜' }
    }

    private fun japaneseTextBeforeCursor(limit: Int = 120): String {
        return currentInputConnection?.getTextBeforeCursor(limit, 0)?.toString().orEmpty()
    }

    private fun japaneseComposingText(): String = japaneseBuffer + japaneseLiteralSuffix

    private fun committedJapaneseContext(excludeComposingReading: Boolean = false): String {
        var text = japaneseTextBeforeCursor()
        val composing = japaneseComposingText()
        if (excludeComposingReading && composing.isNotEmpty() && text.endsWith(composing)) {
            text = text.dropLast(composing.length)
        }
        return text.takeLast(80)
    }

    private fun predictionLanguageMode(): KeyboardMode = when (mode) {
        KeyboardMode.SYMBOLS -> lastLanguageMode
        else -> mode
    }

    private fun updateJapaneseNextPredictions() {
        val predictionMode = predictionLanguageMode()
        if (predictionMode != KeyboardMode.JAPANESE || japaneseBuffer.isNotEmpty() || isSensitiveInputField()) return

        // SwiftKey's Fluency engine keeps next-word prediction inside the same
        // static + dynamic language model. FlickQ now does the same locally; the
        // old web-search continuation path is intentionally gone.
        // v2.42.0: the InputConnection-derived context is captured here on the
        // main thread; the model work itself runs on the prediction worker and
        // the result is dropped unless the context is still exactly the same.
        val context = committedJapaneseContext()
        cancelPredictions()
        val requestId = predictionGeneration.get()
        predictionFuture = predictionExecutor.submit(Runnable {
            val local = japaneseEngine.nextCandidates(context, 24)
                .filter(::isDisplaySafeCandidate)
                .distinct()
                .take(24)
            mainHandler.post {
                if (predictionGeneration.get() != requestId) return@post
                if (predictionLanguageMode() != KeyboardMode.JAPANESE || japaneseBuffer.isNotEmpty()) return@post
                if (committedJapaneseContext() != context) return@post
                currentJapaneseCandidates = local
                displayJapaneseCandidates(local)
            }
        })
    }

    private fun stabilizeCandidateOrder(
        previous: List<String>,
        incoming: List<String>,
        limit: Int,
        stickyCount: Int = 2
    ): List<String> {
        val clean = incoming
            .filter(::isDisplaySafeCandidate)
            .distinct()
        if (previous.isEmpty() || clean.isEmpty()) return clean.take(limit)

        val byKey = clean.associateBy { it.lowercase() }
        val sticky = previous
            .take(stickyCount)
            .mapNotNull { old -> byKey[old.lowercase()] }
            .distinctBy { it.lowercase() }

        val stickyKeys = sticky.map { it.lowercase() }.toHashSet()
        return (sticky + clean.filterNot { it.lowercase() in stickyKeys })
            .take(limit)
    }

    private fun rankJapaneseWithContext(
        reading: String,
        candidates: List<String>,
        capturedContext: String? = null
    ): List<String> {
        val context = capturedContext ?: committedJapaneseContext(excludeComposingReading = true)
        return japaneseEngine.rankCandidates(reading, context, candidates).distinct()
    }

    private fun updateJapaneseComposing() {
        val reading = japaneseBuffer
        currentInputConnection?.setComposingText(japaneseComposingText(), 1)
        val context = committedJapaneseContext(excludeComposingReading = true)

        // Publish the raw reading in this frame. Dictionary scans and all
        // candidate ranking stay off the IME main thread; this is the first
        // visible response while the worker prepares the real candidates.
        val immediate = listOf(reading)
        currentJapaneseCandidates = immediate
        displayJapaneseCandidates(immediate)
        requestFullLocalJapaneseCandidates(reading, immediate)
    }

    private fun requestFullLocalJapaneseCandidates(reading: String, immediate: List<String>) {
        cancelLocalConversion()
        val requestId = localConversionGeneration.get()
        val context = committedJapaneseContext(excludeComposingReading = true)
        val highAccuracy = Prefs.prefs(this).getBoolean(Prefs.JAPANESE_HIGH_ACCURACY, true)

        fun isCurrent(): Boolean = localConversionGeneration.get() == requestId &&
            predictionLanguageMode() == KeyboardMode.JAPANESE && japaneseBuffer == reading

        val localTask = Runnable {
            pendingLocalConversion = null
            if (isCurrent()) {
                localConversionFuture = localConversionExecutor.submit localWork@ {
                    if (Thread.currentThread().isInterrupted) return@localWork
                    val fast = japaneseEngine.fastCandidates(reading, context)
                        .filter(::isDisplaySafeCandidate).take(16)
                    if (Thread.currentThread().isInterrupted || !isCurrent()) return@localWork
                    val preview = if (highAccuracy) japaneseEngine.previewCandidates(reading) else emptyList()
                    if (Thread.currentThread().isInterrupted || !isCurrent()) return@localWork
                    // Publish fast + preview as ONE strip update. Posting them
                    // separately rebuilt the visible candidate bar twice per
                    // keystroke for no benefit: both are ready microseconds
                    // apart on this worker, long before the full conversion.
                    val early = (
                        if (preview.isNotEmpty()) preview + fast + immediate
                        else fast + immediate
                        ).filter(::isDisplaySafeCandidate).distinct().take(32)
                    mainHandler.post {
                        if (isCurrent()) {
                            currentJapaneseCandidates = early
                            displayJapaneseCandidates(early)
                        }
                    }
                    val prepared = japaneseEngine.prepareConversion(reading, context, highAccuracy)
                    if (Thread.currentThread().isInterrupted || localConversionGeneration.get() != requestId) return@localWork
                    val local = (prepared.local + immediate).filter(::isDisplaySafeCandidate).distinct().take(64)
                    mainHandler.post {
                        if (isCurrent()) {
                            // Publish useful phrase conversion BEFORE any neural inference.
                            currentJapaneseCandidates = local
                            displayJapaneseCandidates(local)
                            if (highAccuracy && local.size >= 2) {
                                val neuralTask = Runnable {
                                    pendingNeuralConversion = null
                                    if (isCurrent()) {
                                        neuralConversionFuture = neuralConversionExecutor.submit neuralWork@ {
                                            if (Thread.currentThread().isInterrupted || localConversionGeneration.get() != requestId) return@neuralWork
                                            val refined = prepared.refine().filter(::isDisplaySafeCandidate)
                                            if (Thread.currentThread().isInterrupted || localConversionGeneration.get() != requestId) return@neuralWork
                                            mainHandler.post {
                                                if (isCurrent() && refined.isNotEmpty()) {
                                                    // Stability pin: when the neural order
                                                    // only narrowly demotes the candidate
                                                    // already shown first (it stays inside
                                                    // the neural top 2), keep it first.
                                                    // The user has usually fixated that
                                                    // chip by the time this lands; swapping
                                                    // it for a near-tie feels like the list
                                                    // is jumping around. A decisive neural
                                                    // disagreement (current first falls
                                                    // outside the neural top 2) still
                                                    // replaces it. Measured on 307 bench
                                                    // sentences: same top-1 total as the
                                                    // unpinned merge, far fewer late swaps.
                                                    val base = (refined + local).distinct().take(64)
                                                    val head = local.firstOrNull()
                                                    val merged = if (head != null && base.firstOrNull() != head &&
                                                        refined.take(2).contains(head)
                                                    ) {
                                                        listOf(head) + base.filter { it != head }
                                                    } else base
                                                    currentJapaneseCandidates = merged
                                                    displayJapaneseCandidates(merged)
                                                }
                                            }
                                        }
                                    }
                                }
                                pendingNeuralConversion = neuralTask
                                // 450ms rarely fired during real typing, so the
                                // context-aware neural order almost never applied.
                                mainHandler.postDelayed(neuralTask, 250L)
                            }
                        }
                    }
                }
            }
        }
        pendingLocalConversion = localTask
        mainHandler.post(localTask)
    }

    private fun cancelLocalConversion() {
        localConversionGeneration.incrementAndGet()
        pendingLocalConversion?.let { mainHandler.removeCallbacks(it) }
        pendingNeuralConversion?.let { mainHandler.removeCallbacks(it) }
        pendingLocalConversion = null
        pendingNeuralConversion = null
        localConversionFuture?.cancel(true)
        neuralConversionFuture?.cancel(true)
        localConversionFuture = null
        neuralConversionFuture = null
        localConversionExecutor.purge()
        neuralConversionExecutor.purge()
    }

    private fun englishTextBeforeCursor(limit: Int = 200): String {
        return currentInputConnection?.getTextBeforeCursor(limit, 0)?.toString().orEmpty()
    }

    private fun englishCommittedContext(excludePrefix: Boolean = false): String {
        val before = englishTextBeforeCursor()
        val prefix = Regex("[A-Za-z][A-Za-z'’-]*$").find(before)?.value.orEmpty()
        val base = if (excludePrefix && prefix.isNotEmpty()) before.dropLast(prefix.length) else before
        return base.takeLast(120)
    }

    private fun updateEnglishPredictions() {
        val predictionMode = predictionLanguageMode()
        if (predictionMode != KeyboardMode.ENGLISH || isSensitiveInputField()) {
            if (predictionMode == KeyboardMode.ENGLISH) root?.setCandidates(currentEnglishCandidates)
            onlineSuggestions.cancel()
            englishPhraseSuggestions.cancel()
            return
        }
        val enabled = Prefs.prefs(this).getBoolean(Prefs.ENGLISH_PREDICTION, true)
        if (!enabled) {
            cancelPredictions()
            onlineSuggestions.cancel()
            englishPhraseSuggestions.cancel()
            currentEnglishCandidates = emptyList()
            root?.setCandidates(emptyList())
            return
        }

        // v2.42.0: prefix/context are captured on the main thread, the local
        // phrase/word predictors run on the prediction worker, and the result
        // is published only if the text before the cursor is unchanged.
        // Online suggestions are still requested from the main thread after
        // the local result lands; their callbacks re-validate as before.
        val (prefix, previousWord) = englishContext()
        val context = englishCommittedContext(excludePrefix = prefix.isNotEmpty())
        cancelPredictions()
        val requestId = predictionGeneration.get()
        predictionFuture = predictionExecutor.submit(Runnable {
            val phraseLocal = englishContextPredictor.phraseCandidates(context, prefix, 18).filter(::isDisplaySafeCandidate)
            val wordLocal = englishPredictor.candidates(prefix, previousWord).filter(::isDisplaySafeCandidate)
            val nextLocal = if (prefix.isEmpty()) englishContextPredictor.candidates(context, previousWord, 24).filter(::isDisplaySafeCandidate) else emptyList()
            val local = (phraseLocal + wordLocal + nextLocal).distinctBy { it.lowercase() }.take(32)
            mainHandler.post {
                if (predictionGeneration.get() != requestId) return@post
                if (predictionLanguageMode() != KeyboardMode.ENGLISH) return@post
                val (currentPrefix, _) = englishContext()
                if (!currentPrefix.equals(prefix, ignoreCase = true)) return@post
                if (englishCommittedContext(excludePrefix = prefix.isNotEmpty()) != context) return@post
                currentEnglishCandidates = local
                root?.setCandidates(local)
                requestEnglishOnlineSuggestions(prefix, context)
            }
        })
    }

    private fun requestEnglishOnlineSuggestions(prefix: String, context: String) {
        val prefs = Prefs.prefs(this)
        if (!prefs.getBoolean(Prefs.ONLINE_SUGGESTIONS, true)) {
            onlineSuggestions.cancel()
            englishPhraseSuggestions.cancel()
            return
        }

        if (prefix.length >= 2) {
            onlineSuggestions.request(prefix, OnlineSuggestionProvider.Language.ENGLISH) callback@ { sentPrefix, remote ->
                if (predictionLanguageMode() != KeyboardMode.ENGLISH) return@callback
                val (currentPrefix, currentPreviousWord) = englishContext()
                if (!currentPrefix.equals(sentPrefix, ignoreCase = true)) return@callback
                val phraseNow = englishContextPredictor.phraseCandidates(englishCommittedContext(excludePrefix = true), currentPrefix, 18)
                val merged = (phraseNow + englishPredictor.candidates(currentPrefix, currentPreviousWord) + remote)
                    .filter(::isDisplaySafeCandidate).distinctBy { it.lowercase() }.take(32)
                val stable = stabilizeCandidateOrder(currentEnglishCandidates, merged, 32)
                currentEnglishCandidates = stable
                root?.setCandidates(stable)
            }
        } else onlineSuggestions.cancel()

        val phraseQuery = englishContextPredictor.searchQuery(context, prefix)
        if (phraseQuery.length >= 3) {
            englishPhraseSuggestions.request(phraseQuery, OnlineSuggestionProvider.Language.ENGLISH) callback@ { sentQuery, remote ->
                if (predictionLanguageMode() != KeyboardMode.ENGLISH) return@callback
                val (currentPrefix, currentPreviousWord) = englishContext()
                val currentContext = englishCommittedContext(excludePrefix = currentPrefix.isNotEmpty())
                val expected = englishContextPredictor.searchQuery(currentContext, currentPrefix)
                if (!expected.equals(sentQuery, ignoreCase = true)) return@callback
                val remotePhrase = englishContextPredictor.extractRemotePhraseCandidates(sentQuery, currentPrefix, remote).filter(::isDisplaySafeCandidate)
                val localPhrase = englishContextPredictor.phraseCandidates(currentContext, currentPrefix, 18)
                val baseWords = englishPredictor.candidates(currentPrefix, currentPreviousWord)
                val next = if (currentPrefix.isEmpty()) englishContextPredictor.candidates(currentContext, currentPreviousWord, 24) else emptyList()
                val merged = (localPhrase + remotePhrase + baseWords + next + currentEnglishCandidates)
                    .filter(::isDisplaySafeCandidate).distinctBy { it.lowercase() }.take(36)
                val stable = stabilizeCandidateOrder(currentEnglishCandidates, merged, 36)
                currentEnglishCandidates = stable
                root?.setCandidates(stable)
            }
        } else englishPhraseSuggestions.cancel()
    }

    private fun englishContext(): Pair<String, String?> {
        val before = currentInputConnection?.getTextBeforeCursor(160, 0)?.toString().orEmpty()
        val prefix = Regex("[A-Za-z][A-Za-z'’-]*$").find(before)?.value.orEmpty()
        val withoutPrefix = if (prefix.isNotEmpty()) before.dropLast(prefix.length) else before
        val previous = Regex("[A-Za-z][A-Za-z'’-]*").findAll(withoutPrefix.trimEnd()).lastOrNull()?.value
        return prefix to previous
    }

    private fun isDisplaySafeCandidate(value: String): Boolean {
        if (value.isBlank() || value.length > 180) return false
        if (value.any { it == '\uFFFD' || it == '\u0000' || (it.code < 0x20 && it !in "\t\n\r") }) return false
        // Extra final guard against the exact mojibake family visible in v2.4.
        val markers = charArrayOf('縺', '繧', '譁', '蜿', '荳', '逡', '驥', '髫', '螟', '莉')
        return value.count { it in markers } < 2
    }

    private fun safeJapaneseCandidates(reading: String): List<String> {
        // This helper may be reached from IME key handling, so keep it strictly
        // low-latency. The full correction/multi-term lattice always runs on
        // localConversionExecutor via requestFullLocalJapaneseCandidates().
        val clean = japaneseEngine.fastCandidates(
            reading,
            committedJapaneseContext(excludeComposingReading = true)
        ).filter(::isDisplaySafeCandidate).distinct()
        // Even if a model/asset response is ever malformed, always keep the
        // typed reading available as a readable fallback instead of showing �.
        return if (clean.isNotEmpty()) clean else listOf(reading)
    }

    private fun adaptiveLearningEnabled(): Boolean =
        Prefs.prefs(this).getBoolean(Prefs.ADAPTIVE_LEARNING, true) && !isSensitiveInputField()

    private fun isSensitiveInputField(): Boolean {
        val inputType = currentInputEditorInfo?.inputType ?: return false
        val clazz = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (clazz == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) return true
        if (clazz != InputType.TYPE_CLASS_TEXT) return false
        return variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
    }

    private fun displayJapaneseCandidates(items: List<String>) {
        val suffix = if (japaneseBuffer.isNotEmpty()) japaneseLiteralSuffix else ""
        val displayed = if (japaneseBuffer.isNotEmpty()) {
            HybridSearchSupport.withReadingFirst(japaneseBuffer, items)
        } else items
        root?.setCandidates(displayed.map { HybridSearchSupport.displayCandidate(it, suffix) }
            .filter(::isDisplaySafeCandidate))
    }

    private fun commitCandidate(displayedCandidate: String) {
        val candidate = if (predictionLanguageMode() == KeyboardMode.JAPANESE && japaneseBuffer.isNotEmpty()) {
            HybridSearchSupport.resolveCandidate(displayedCandidate, HybridSearchSupport.withReadingFirst(japaneseBuffer, currentJapaneseCandidates), japaneseLiteralSuffix)
        } else displayedCandidate
        if (!isDisplaySafeCandidate(candidate)) return
        cancelLocalConversion()
        when {
            predictionLanguageMode() == KeyboardMode.JAPANESE && japaneseBuffer.isNotEmpty() -> {
                val reading = japaneseBuffer
                val previousContext = committedJapaneseContext(excludeComposingReading = true)
                val shownAlternatives = currentJapaneseCandidates.take(12)
                if (adaptiveLearningEnabled()) {
                    japaneseEngine.learnSelection(
                        reading, candidate, previousContext,
                        alternatives = shownAlternatives, weight = 5
                    )
                }
                currentInputConnection?.commitText(candidate + japaneseLiteralSuffix, 1)
                japaneseBuffer = ""
                japaneseLiteralSuffix = ""
                currentInputConnection?.finishComposingText()
                onlineSuggestions.cancel()
                currentJapaneseCandidates = emptyList()
                root?.post { updateJapaneseNextPredictions() }
            }
            predictionLanguageMode() == KeyboardMode.JAPANESE && japaneseBuffer.isEmpty() && japaneseLiteralSuffix.isEmpty() -> {
                // This is a SwiftKey-like next-word / next-phrase prediction.
                val previousContext = committedJapaneseContext()
                if (adaptiveLearningEnabled()) {
                    japaneseEngine.learnNext(previousContext, candidate, weight = 5)
                }
                currentInputConnection?.commitText(candidate, 1)
                currentJapaneseCandidates = emptyList()
                root?.post { updateJapaneseNextPredictions() }
            }
            mode == KeyboardMode.ENGLISH -> commitEnglishCandidate(candidate)
            else -> currentInputConnection?.commitText(candidate, 1)
        }
    }

    private fun commitEnglishCandidate(candidate: String) {
        val ic = currentInputConnection ?: return
        val (prefix, previousWord) = englishContext()
        val previousContext = englishCommittedContext(excludePrefix = prefix.isNotEmpty())
        if (prefix.isNotEmpty()) {
            val cp = prefix.codePointCount(0, prefix.length)
            ic.deleteSurroundingTextInCodePoints(cp, 0)
        }
        val smartSpace = candidate.lastOrNull()?.let { it.isLetterOrDigit() || it == '\'' || it == '’' } == true
        val committed = if (smartSpace) "$candidate " else candidate
        ic.commitText(committed, 1)
        if (adaptiveLearningEnabled()) {
            englishPredictor.learn(prefix, candidate, previousWord)
            englishContextPredictor.learn(previousContext, candidate, weight = 5)
        }
        onlineSuggestions.cancel()
        englishPhraseSuggestions.cancel()
        root?.post { updateEnglishPredictions() }
    }

    private fun learnEnglishWordBeforeBoundary() {
        if (mode != KeyboardMode.ENGLISH || isSensitiveInputField()) return
        val before = englishTextBeforeCursor()
        val word = Regex("[A-Za-z][A-Za-z'’-]*$").find(before)?.value.orEmpty()
        if (word.isBlank()) return
        val withoutWord = before.dropLast(word.length).trimEnd()
        val previousWord = Regex("[A-Za-z][A-Za-z'’-]*").findAll(withoutWord).lastOrNull()?.value
        if (adaptiveLearningEnabled()) {
            englishPredictor.learnTypedWord(word, previousWord)
            englishContextPredictor.learn(withoutWord, word, weight = 1)
        }
    }

    private fun commitJapaneseBuffer(preserveCandidates: Boolean = false) {
        if (japaneseBuffer.isNotEmpty() || japaneseLiteralSuffix.isNotEmpty()) {
            cancelLocalConversion()
            val previousContext = committedJapaneseContext(excludeComposingReading = true)
            if (adaptiveLearningEnabled() && japaneseBuffer.isNotEmpty()) {
                japaneseEngine.learnCommitted(previousContext, japaneseBuffer, weight = 1)
            }
            // japaneseBuffer is already present in the editor via setComposingText().
            // Re-sending the same text with commitText() can make some search/chat
            // editors interpret the transition as an IME action.  Finalize the existing
            // composing span instead, without synthesizing Enter/Search.
            currentInputConnection?.finishComposingText()
            japaneseBuffer = ""
            japaneseLiteralSuffix = ""
            onlineSuggestions.cancel()
            if (!preserveCandidates) {
                currentJapaneseCandidates = emptyList()
                root?.setCandidates(emptyList())
            }
        }
    }

    private fun backspace() {
        cancelLocalConversion()
        val ic = currentInputConnection ?: return
        // Surrounding-text deletion excludes a selection. Replace it explicitly,
        // before editing any stale local composing buffer.
        if (!ic.getSelectedText(0).isNullOrEmpty()) {
            ic.beginBatchEdit()
            try {
                ic.finishComposingText()
                ic.commitText("", 1)
                japaneseBuffer = ""
                japaneseLiteralSuffix = ""
                currentJapaneseCandidates = emptyList()
                onlineSuggestions.cancel()
                root?.setCandidates(emptyList())
            } finally {
                ic.endBatchEdit()
            }
            if (mode == KeyboardMode.ENGLISH) root?.post { updateEnglishPredictions() }
            if (predictionLanguageMode() == KeyboardMode.JAPANESE) root?.post { updateJapaneseNextPredictions() }
            return
        }
        if (predictionLanguageMode() == KeyboardMode.JAPANESE && japaneseLiteralSuffix.isNotEmpty()) {
            japaneseLiteralSuffix = japaneseLiteralSuffix.dropLast(1)
            currentInputConnection?.setComposingText(japaneseComposingText(), 1)
            displayJapaneseCandidates(currentJapaneseCandidates)
            return
        }

        if (predictionLanguageMode() == KeyboardMode.JAPANESE && japaneseBuffer.isNotEmpty()) {
            japaneseBuffer = japaneseBuffer.dropLast(1)
            if (japaneseBuffer.isEmpty()) {
                currentInputConnection?.setComposingText("", 1)
                currentInputConnection?.finishComposingText()
                onlineSuggestions.cancel()
                currentJapaneseCandidates = emptyList()
                root?.setCandidates(emptyList())
            } else updateJapaneseComposing()
            return
        }
        currentInputConnection?.deleteSurroundingTextInCodePoints(1, 0)
        if (mode == KeyboardMode.ENGLISH) root?.post { updateEnglishPredictions() }
        if (mode == KeyboardMode.JAPANESE) root?.post { updateJapaneseNextPredictions() }
    }

    private fun deleteAllText() {
        // Left-flick on Backspace = clear the entire editable field in one action.
        cancelLocalConversion()
        // Do not use Cut, so the user's clipboard is never overwritten.
        japaneseBuffer = ""
        japaneseLiteralSuffix = ""
        onlineSuggestions.cancel()
        currentJapaneseCandidates = emptyList()
        root?.setCandidates(emptyList())

        val ic = currentInputConnection ?: return
        ic.finishComposingText()

        val extracted = runCatching {
            ic.getExtractedText(ExtractedTextRequest(), 0)
        }.getOrNull()
        val fullText = extracted?.text?.toString().orEmpty()

        if (fullText.isNotEmpty()) {
            // Select the complete editor contents and replace the selection with nothing.
            // This also removes any text after the current cursor, unlike normal backspace.
            val selected = runCatching { ic.setSelection(0, fullText.length) }.getOrDefault(false)
            if (selected) {
                ic.commitText("", 1)
            } else {
                // Fallback for editors that reject setSelection().
                val cursor = extracted?.selectionStart?.coerceIn(0, fullText.length) ?: fullText.length
                val before = fullText.substring(0, cursor)
                val after = fullText.substring(cursor)
                val beforeCp = before.codePointCount(0, before.length)
                val afterCp = after.codePointCount(0, after.length)
                ic.deleteSurroundingTextInCodePoints(beforeCp, afterCp)
            }
        } else {
            // Some editors do not expose ExtractedText. Ask the editor to select all,
            // then replace the selection without touching the clipboard.
            val selectedAll = runCatching {
                ic.performContextMenuAction(android.R.id.selectAll)
            }.getOrDefault(false)
            if (selectedAll) ic.commitText("", 1)
        }

        if (mode == KeyboardMode.ENGLISH) root?.post { updateEnglishPredictions() }
        if (mode == KeyboardMode.JAPANESE) root?.post { updateJapaneseNextPredictions() }
    }

    private fun space() {
        if (predictionLanguageMode() == KeyboardMode.JAPANESE && japaneseBuffer.isNotEmpty()) {
            val first = currentJapaneseCandidates.firstOrNull()
                ?: safeJapaneseCandidates(japaneseBuffer).firstOrNull()
                ?: japaneseBuffer
            commitCandidate(HybridSearchSupport.displayCandidate(first, japaneseLiteralSuffix))
        } else {
            if (mode == KeyboardMode.ENGLISH) learnEnglishWordBeforeBoundary()
            currentInputConnection?.commitText(" ", 1)
            if (mode == KeyboardMode.ENGLISH) root?.post { updateEnglishPredictions() }
            if (mode == KeyboardMode.JAPANESE) root?.post { updateJapaneseNextPredictions() }
        }
    }

    private fun enter() {
        // Enterは「改行」専用。検索/送信とは分離する。
        if (SystemClock.uptimeMillis() < suppressEnterUntilMs) return
        if (mode == KeyboardMode.ENGLISH) learnEnglishWordBeforeBoundary()
        commitJapaneseBuffer()
        onlineSuggestions.cancel()
        currentJapaneseCandidates = emptyList()
        root?.setCandidates(emptyList())

        // commitText("\n") keeps this key distinct from IME_ACTION_SEARCH/SEND.
        currentInputConnection?.commitText("\n", 1)
        if (mode == KeyboardMode.JAPANESE) root?.post { updateJapaneseNextPredictions() }
    }

    private fun currentActionLabel(): String {
        val info = currentInputEditorInfo
        if (mode == KeyboardMode.ENGLISH && info != null) {
            val noEnterAction = (info.imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
            val isMultiline =
                (info.inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
                    (info.inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0
            if (noEnterAction || isMultiline) return "↵"

            val customLabel = info.actionLabel?.toString()?.trim().orEmpty()
            if (info.actionId != 0 && customLabel.isNotEmpty()) return customLabel
        }

        val configured = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
            ?: EditorInfo.IME_ACTION_NONE
        return when (configured) {
            EditorInfo.IME_ACTION_SEARCH -> "⌕"
            EditorInfo.IME_ACTION_SEND -> "➤"
            EditorInfo.IME_ACTION_DONE -> "✓"
            EditorInfo.IME_ACTION_GO -> "→"
            EditorInfo.IME_ACTION_NEXT -> "→"
            EditorInfo.IME_ACTION_PREVIOUS -> "←"
            else -> "↵"
        }
    }

    private fun smartAction() {
        if (mode != KeyboardMode.ENGLISH) {
            // Keep the Japanese v2.32 behavior byte-for-byte equivalent in intent:
            // only the English action key receives the expanded EditorInfo handling.
            legacyJapaneseSmartAction()
            return
        }

        if (SystemClock.uptimeMillis() < suppressEnterUntilMs) return
        val info = currentInputEditorInfo
        val imeOptions = info?.imeOptions ?: EditorInfo.IME_ACTION_NONE
        val configured = imeOptions and EditorInfo.IME_MASK_ACTION
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val inputType = info?.inputType ?: 0
        val isMultiline =
            (inputType and InputType.TYPE_MASK_CLASS) == InputType.TYPE_CLASS_TEXT &&
                (inputType and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0

        // Android explicitly requests a real Enter for multiline/no-enter-action
        // editors. Never turn that into Search/Go/Send.
        if (noEnterAction || isMultiline) {
            enter()
            return
        }

        learnEnglishWordBeforeBoundary()
        onlineSuggestions.cancel()
        currentJapaneseCandidates = emptyList()
        currentEnglishCandidates = emptyList()
        root?.setCandidates(emptyList())

        // Custom editor actions take precedence when the app supplies an actionId.
        val customActionId = info?.actionId ?: 0
        if (customActionId != 0 && currentInputConnection?.performEditorAction(customActionId) == true) {
            return
        }

        val standardAction = when (configured) {
            EditorInfo.IME_ACTION_SEARCH,
            EditorInfo.IME_ACTION_GO,
            EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_DONE,
            EditorInfo.IME_ACTION_NEXT,
            EditorInfo.IME_ACTION_PREVIOUS -> configured
            else -> EditorInfo.IME_ACTION_NONE
        }

        if (standardAction != EditorInfo.IME_ACTION_NONE &&
            currentInputConnection?.performEditorAction(standardAction) == true) {
            return
        }

        // Unspecified action or an editor that rejected performEditorAction():
        // fall back to a normal Enter. Boundary learning already ran above, so
        // commit the newline directly and avoid learning the same word twice.
        currentInputConnection?.commitText("\n", 1)
    }

    private fun legacyJapaneseSmartAction() {
        if (SystemClock.uptimeMillis() < suppressEnterUntilMs) return
        val configured = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
            ?: EditorInfo.IME_ACTION_NONE

        if (configured != EditorInfo.IME_ACTION_NONE &&
            configured != EditorInfo.IME_ACTION_UNSPECIFIED) {
            commitJapaneseBuffer()
            onlineSuggestions.cancel()
            currentJapaneseCandidates = emptyList()
            root?.setCandidates(emptyList())
            if (currentInputConnection?.performEditorAction(configured) == true) return
        }
        enter()
    }

    private fun searchAction() {
        // 検索ボタンは改行を入れず、IME actionだけを実行する。
        if (SystemClock.uptimeMillis() < suppressEnterUntilMs) return
        if (mode == KeyboardMode.ENGLISH) learnEnglishWordBeforeBoundary()
        commitJapaneseBuffer()
        onlineSuggestions.cancel()
        currentJapaneseCandidates = emptyList()
        root?.setCandidates(emptyList())

        val configured = currentInputEditorInfo?.imeOptions?.and(EditorInfo.IME_MASK_ACTION)
            ?: EditorInfo.IME_ACTION_NONE

        // 検索欄ならSEARCHを優先。送信/Go/Doneなど明示されたactionはそのまま尊重。
        val action = when (configured) {
            EditorInfo.IME_ACTION_SEARCH,
            EditorInfo.IME_ACTION_GO,
            EditorInfo.IME_ACTION_SEND,
            EditorInfo.IME_ACTION_DONE,
            EditorInfo.IME_ACTION_NEXT,
            EditorInfo.IME_ACTION_PREVIOUS -> configured
            else -> EditorInfo.IME_ACTION_SEARCH
        }
        if (currentInputConnection?.performEditorAction(action) == true) return

        // FallbackもEnterにはしないので、改行キーとは役割が混ざらない。
        sendDownUpKeyEvents(KeyEvent.KEYCODE_SEARCH)
    }

    private fun switchMode(newMode: KeyboardMode) {
        cancelLocalConversion()
        cancelPredictions()
        val enteringSymbols = newMode == KeyboardMode.SYMBOLS
        if (mode == KeyboardMode.ENGLISH && enteringSymbols) {
            learnEnglishWordBeforeBoundary()
        }
        // Opening the symbol/number layout must keep Japanese composition active.
        if (newMode != KeyboardMode.JAPANESE && !enteringSymbols) {
            commitJapaneseBuffer()
        }
        onlineSuggestions.cancel()
        englishPhraseSuggestions.cancel()
        if (!enteringSymbols) {
            currentJapaneseCandidates = emptyList()
            currentEnglishCandidates = emptyList()
        }
        if (newMode == KeyboardMode.ENGLISH || newMode == KeyboardMode.JAPANESE) {
            lastLanguageMode = newMode
            Prefs.prefs(this).edit()
                .putString(Prefs.LAST_LANGUAGE, if (newMode == KeyboardMode.JAPANESE) "ja" else "en")
                .apply()
        }
        mode = newMode
        shift = false
        capsLock = false
        lastShiftTapMs = 0L
        // Defensive guard for editors that dispatch an IME action while the key layout
        // is being replaced.  220 ms is short enough to be invisible in normal typing.
        suppressEnterUntilMs = SystemClock.uptimeMillis() + 220L
        root?.post { refresh() }
    }

    private fun switchImeOrLanguage() {
        when (mode) {
            KeyboardMode.ENGLISH -> switchMode(KeyboardMode.JAPANESE)
            KeyboardMode.JAPANESE -> switchMode(KeyboardMode.ENGLISH)
            KeyboardMode.SYMBOLS, KeyboardMode.EMOJI -> switchMode(lastLanguageMode)
        }
    }

    private fun applyCurrentSystemSubtype() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        applySubtype(imm.currentInputMethodSubtype)
    }

    private fun applySubtype(subtype: InputMethodSubtype?) {
        if (subtype == null) return
        val tag = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) subtype.languageTag else ""
        @Suppress("DEPRECATION")
        val locale = if (tag.isNotBlank()) tag else subtype.locale.orEmpty()
        val selected = when {
            locale.startsWith("ja", ignoreCase = true) -> KeyboardMode.JAPANESE
            locale.startsWith("en", ignoreCase = true) -> KeyboardMode.ENGLISH
            else -> return
        }
        if (mode == KeyboardMode.JAPANESE && selected != KeyboardMode.JAPANESE) commitJapaneseBuffer()
        onlineSuggestions.cancel()
        currentJapaneseCandidates = emptyList()
        mode = selected
        lastLanguageMode = selected
        shift = false
        capsLock = false
        lastShiftTapMs = 0L
        Prefs.prefs(this).edit()
            .putString(Prefs.LAST_LANGUAGE, if (selected == KeyboardMode.JAPANESE) "ja" else "en")
            .apply()
    }

    private fun pasteClipboard() {
        commitJapaneseBuffer()
        val clipboard = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip ?: return
        if (clip.itemCount <= 0) return
        val text = clip.getItemAt(0).coerceToText(this)?.toString().orEmpty()
        if (text.isNotEmpty()) currentInputConnection?.commitText(text, 1)
        if (mode == KeyboardMode.ENGLISH) root?.post { updateEnglishPredictions() }
        if (mode == KeyboardMode.JAPANESE) root?.post { updateJapaneseNextPredictions() }
    }

    private fun showImePicker() {
        commitJapaneseBuffer()
        val imm = getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showInputMethodPicker()
    }

    private fun sendCursor(keyCode: Int) {
        commitJapaneseBuffer()
        sendDownUpKeyEvents(keyCode)
        if (mode == KeyboardMode.ENGLISH) root?.post { updateEnglishPredictions() }
        if (mode == KeyboardMode.JAPANESE) root?.post { updateJapaneseNextPredictions() }
    }

    private fun refresh() {
        root?.render(mode, shift, capsLock, lastLanguageMode, currentActionLabel())
        when {
            mode == KeyboardMode.JAPANESE && japaneseBuffer.isNotEmpty() -> {
                val local = safeJapaneseCandidates(japaneseBuffer).take(48)
                currentJapaneseCandidates = local
                displayJapaneseCandidates(local)
                requestFullLocalJapaneseCandidates(japaneseBuffer, local)
            }
            mode == KeyboardMode.JAPANESE -> root?.post { updateJapaneseNextPredictions() }
            mode == KeyboardMode.ENGLISH -> root?.post { updateEnglishPredictions() }
            mode == KeyboardMode.SYMBOLS &&
                lastLanguageMode == KeyboardMode.JAPANESE &&
                (japaneseBuffer.isNotEmpty() || japaneseLiteralSuffix.isNotEmpty()) -> {
                currentInputConnection?.setComposingText(japaneseComposingText(), 1)
                displayJapaneseCandidates(currentJapaneseCandidates)
            }
            mode == KeyboardMode.SYMBOLS && lastLanguageMode == KeyboardMode.JAPANESE ->
                root?.post { updateJapaneseNextPredictions() }
            mode == KeyboardMode.SYMBOLS && lastLanguageMode == KeyboardMode.ENGLISH ->
                root?.post { updateEnglishPredictions() }
            else -> {
                onlineSuggestions.cancel()
                root?.setCandidates(emptyList())
            }
        }
    }

    private fun haptic() {
        val prefs = Prefs.prefs(this)
        if (!prefs.getBoolean(Prefs.HAPTIC, true)) return

        val strength = prefs.getInt(Prefs.HAPTIC_STRENGTH, 35).coerceIn(1, 100)
        // Android vibration amplitude is 1..255. Keep the user-facing control 1..100.
        val amplitude = (1 + ((strength - 1) * 254 / 99)).coerceIn(1, 255)

        fun effectFor(vibrator: Vibrator): VibrationEffect {
            return if (vibrator.hasAmplitudeControl()) {
                VibrationEffect.createOneShot(12L, amplitude)
            } else {
                // Some vibration motors ignore amplitude. Approximate the requested
                // strength by changing the very short pulse duration instead.
                val durationMs = (6L + ((strength - 1) * 18L / 99L)).coerceIn(6L, 24L)
                VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
            }
        }

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vm = getSystemService(VIBRATOR_MANAGER_SERVICE) as VibratorManager
                val vibrator = vm.defaultVibrator
                vibrator.vibrate(effectFor(vibrator))
            } else {
                @Suppress("DEPRECATION")
                val vibrator = getSystemService(VIBRATOR_SERVICE) as Vibrator
                vibrator.vibrate(effectFor(vibrator))
            }
        }
    }

    companion object {
        private val OTP_AUTOFILL_HINTS = listOf(
            // AndroidX Autofill HintConstants values, normalized to lowercase.
            // smsOTPCode also covers positional hints such as smsOTPCode1..8.
            "smsotpcode",
            "emailotpcode",
            "2faappotpcode",
            // Common editor/private-IME variants used by apps and web wrappers.
            "sms_otp_code",
            "email_otp_code",
            "one-time-code",
            "one_time_code",
            "onetimecode",
            "verificationcode",
            "verification_code"
        )

        private val OTP_FIELD_HINTS = listOf(
            // Keep these deliberately code-specific. Broad words such as "verify",
            // "verification" or "passcode" can describe an ordinary password/PIN
            // field, and false autofill is worse than requiring manual entry.
            "otp",
            "one-time code", "one time code",
            "one-time password", "one time password",
            "verification code", "verification number",
            "auth code", "authentication code",
            "認証コード", "認証番号", "確認コード", "検証コード",
            "ワンタイム", "ワンタイムパスワード"
        )
    }
}
