package com.flickq.keyboard

import android.content.Context
import android.content.res.Configuration
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

class KeyboardRootView(
    context: Context,
    private val onKey: (KeySpec, String, FlickDirection) -> Unit,
    private val onCandidate: (String) -> Unit,
    private val onSettings: () -> Unit
) : LinearLayout(context) {

    private val prefs = Prefs.prefs(context)
    private var palette = PaletteProvider.resolve(context)
    private val candidateRow = LinearLayout(context)
    private val keyboardArea = LinearLayout(context)
    private val modeLabel = TextView(context)
    private val topToolbar = LinearLayout(context)
    private val candidateBar = LinearLayout(context)
    private val candidateExpandArea = ScrollView(context)
    private val candidateExpandContent = LinearLayout(context)
    private var currentMode: KeyboardMode = KeyboardMode.ENGLISH
    private lateinit var emojiButton: ImageView
    private lateinit var pasteButton: TextView
    private lateinit var collapseButton: TextView
    private lateinit var listButton: ImageView
    private val toolbarTextButtons = mutableListOf<TextView>()
    private var candidateTexts: List<String> = emptyList()
    private var candidateExpanded = false

    init {
        orientation = VERTICAL
        setPadding(0, context.dp(3f).toInt(), 0, context.dp(4f).toInt())
        setBackgroundColor(palette.background)
        buildToolbar()
        buildCandidateBar()
        candidateExpandContent.orientation = VERTICAL
        candidateExpandArea.visibility = View.GONE
        candidateExpandArea.isFillViewport = true
        candidateExpandArea.overScrollMode = View.OVER_SCROLL_NEVER
        candidateExpandArea.addView(candidateExpandContent, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(candidateExpandArea, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(188f).toInt()))
        keyboardArea.orientation = VERTICAL
        addView(keyboardArea, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildToolbar() {
        topToolbar.orientation = HORIZONTAL
        topToolbar.gravity = Gravity.CENTER
        topToolbar.setPadding(context.dp(6f).toInt(), 0, context.dp(6f).toInt(), 0)
        topToolbar.setBackgroundColor(palette.toolbar)

        // Only one emoji-mode button.  The icon is the inverse-colour version of
        // the face reference supplied by the user. Pressing it again while in
        // emoji mode returns to the language used immediately before emoji mode.
        emojiButton = ImageView(context).apply {
            setImageResource(com.flickq.keyboard.R.drawable.ic_emoji_mono)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageTintList = android.content.res.ColorStateList.valueOf(palette.text)
            setPadding(context.dp(11f).toInt(), context.dp(9f).toInt(), context.dp(11f).toInt(), context.dp(9f).toInt())
            contentDescription = "絵文字"
            isClickable = true
            isFocusable = true
            setOnClickListener { fire("@EMOJI") }
        }
        topToolbar.addView(emojiButton, LayoutParams(0, context.dp(42f).toInt(), 1f))

        // Make paste unmistakable: use a visible Japanese label instead of the
        // ambiguous square glyph used in older versions.
        pasteButton = TextView(context).apply {
            text = "貼付"
            textSize = 12.5f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            setRoundedBackground(palette.surface, 12f, palette.border, .55f)
            elevation = context.dp(1.1f)
            contentDescription = "クリップボードから貼り付け"
            isClickable = true
            isFocusable = true
            setOnClickListener { fire("@CLIPBOARD") }
        }
        topToolbar.addView(pasteButton, LayoutParams(0, context.dp(34f).toInt(), 1.05f).apply {
            marginStart = context.dp(3f).toInt()
            marginEnd = context.dp(3f).toInt()
        })

        modeLabel.apply {
            text = "あ↔A"
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            setRoundedBackground(palette.surface, 12f, palette.border, .55f)
            elevation = context.dp(1.1f)
            setOnClickListener { fire("@NEXT_IME") }
        }
        topToolbar.addView(modeLabel, LayoutParams(0, context.dp(34f).toInt(), 1.15f).apply {
            marginStart = context.dp(4f).toInt()
            marginEnd = context.dp(4f).toInt()
        })
        toolbarButton("⌨", "入力方法") { fire("@IME_PICKER") }
        toolbarButton("⌕", "検索") { fire("@SEARCH") }
        toolbarButton("⋯", "設定") { onSettings() }

        addView(topToolbar, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(44f).toInt()))
    }

    private fun toolbarButton(symbol: String, desc: String, action: () -> Unit) {
        val v = TextView(context).apply {
            text = symbol
            contentDescription = desc
            textSize = 19f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            setRoundedBackground(palette.surface, 12f, palette.border, .55f)
            elevation = context.dp(1.1f)
            setOnClickListener { action() }
        }
        toolbarTextButtons += v
        topToolbar.addView(v, LayoutParams(0, context.dp(34f).toInt(), 1f).apply {
            marginStart = context.dp(4f).toInt()
            marginEnd = context.dp(4f).toInt()
        })
    }

    private fun buildCandidateBar() {
        candidateBar.orientation = HORIZONTAL
        candidateBar.gravity = Gravity.CENTER_VERTICAL
        candidateBar.setPadding(context.dp(6f).toInt(), context.dp(2f).toInt(), context.dp(5f).toInt(), context.dp(2f).toInt())
        candidateBar.setBackgroundColor(palette.toolbar)

        collapseButton = TextView(context).apply {
            text = "⌄"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            setRoundedBackground(palette.surfaceAlt, 18f)
            isClickable = true
            isFocusable = true
            contentDescription = "キーボードを閉じる"
            setOnClickListener { fire("@HIDE") }
        }
        candidateBar.addView(collapseButton, LayoutParams(context.dp(34f).toInt(), context.dp(34f).toInt()).apply {
            marginEnd = context.dp(5f).toInt()
        })

        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(candidateRow, android.widget.FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(38f).toInt()))
        }
        candidateRow.orientation = HORIZONTAL
        candidateRow.gravity = Gravity.CENTER_VERTICAL
        candidateBar.addView(scroll, LayoutParams(0, context.dp(38f).toInt(), 1f))

        listButton = ImageView(context).apply {
            setImageResource(R.drawable.ic_expand_more_bold)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            imageTintList = android.content.res.ColorStateList.valueOf(palette.text)
            setPadding(
                context.dp(7f).toInt(),
                context.dp(7f).toInt(),
                context.dp(7f).toInt(),
                context.dp(7f).toInt()
            )
            setRoundedBackground(palette.surfaceAlt, 19f)
            elevation = context.dp(.7f)
            isClickable = true
            isFocusable = true
            contentDescription = "変換候補を展開"
            setOnClickListener {
                candidateExpanded = !candidateExpanded
                animate()
                    .rotation(if (candidateExpanded) 180f else 0f)
                    .setDuration(120L)
                    .start()
                contentDescription =
                    if (candidateExpanded) "変換候補を閉じる" else "変換候補を展開"
                candidateExpandArea.visibility =
                    if (candidateExpanded && candidateTexts.isNotEmpty()) View.VISIBLE else View.GONE
                refreshExpandedCandidates()
            }
        }
        candidateBar.addView(listButton, LayoutParams(context.dp(38f).toInt(), context.dp(38f).toInt()).apply {
            marginStart = context.dp(5f).toInt()
        })
        addView(candidateBar, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(44f).toInt()))
    }

    private fun fire(token: String) {
        onKey(KeySpec("", token, special = true), token, FlickDirection.CENTER)
    }

    fun render(mode: KeyboardMode, shift: Boolean = false, capsLock: Boolean = false, lastLanguageMode: KeyboardMode = KeyboardMode.ENGLISH, actionLabel: String = "↵") {
        currentMode = mode
        palette = PaletteProvider.resolve(context)
        topToolbar.visibility = if (prefs.getBoolean(Prefs.TOOLBAR, true)) View.VISIBLE else View.GONE
        // Both Japanese and English now have their own emoji key in the keyboard grid.
        // Hide the toolbar copy so only one emoji button is visible.
        emojiButton.visibility = View.GONE
        setBackgroundColor(palette.background)
        topToolbar.setBackgroundColor(palette.toolbar)
        candidateBar.setBackgroundColor(palette.toolbar)
        refreshChromeColors()
        modeLabel.text = when (mode) {
            KeyboardMode.ENGLISH -> when { capsLock -> "A ⇪"; shift -> "A ⇧"; else -> "A↔あ" }
            KeyboardMode.JAPANESE -> "あ↔A"
            KeyboardMode.SYMBOLS, KeyboardMode.EMOJI -> if (lastLanguageMode == KeyboardMode.JAPANESE) "あ" else "A"
        }

        keyboardArea.removeAllViews()
        val numberRow = prefs.getBoolean(Prefs.NUMBER_ROW, false)
        val enLayout = prefs.getString(Prefs.EN_LAYOUT, "qwerty") ?: "qwerty"
        val rows = when (mode) {
            KeyboardMode.ENGLISH -> KeyboardLayouts.english(numberRow, enLayout, actionLabel)
            KeyboardMode.JAPANESE -> KeyboardLayouts.japanese(actionLabel)
            KeyboardMode.SYMBOLS -> KeyboardLayouts.symbols()
            KeyboardMode.EMOJI -> KeyboardLayouts.emoji()
        }
        val keyHeightDp = prefs.getInt(Prefs.KEY_HEIGHT, 56).coerceIn(46, 70)
        val commonScale = prefs.getInt(Prefs.KEYBOARD_SCALE, 100).coerceIn(75, 125)
        val linked = prefs.getBoolean(Prefs.LINK_LANGUAGE_SCALES, true)
        val languageForScale = when (mode) {
            KeyboardMode.JAPANESE -> KeyboardMode.JAPANESE
            KeyboardMode.ENGLISH -> KeyboardMode.ENGLISH
            KeyboardMode.SYMBOLS, KeyboardMode.EMOJI -> lastLanguageMode
        }
        val scalePercent = if (linked) commonScale else when (languageForScale) {
            KeyboardMode.JAPANESE -> prefs.getInt(Prefs.KEYBOARD_SCALE_JA, commonScale).coerceIn(75, 125)
            else -> prefs.getInt(Prefs.KEYBOARD_SCALE_EN, commonScale).coerceIn(75, 125)
        }
        val keyboardScale = scalePercent / 100f
        // Landscape: the portrait layout used to stretch to the full width at
        // portrait height, covering most of the screen with giant keys.  Use
        // shorter keys, slimmer chrome and side insets instead.
        val landscape = context.resources.configuration.orientation ==
            Configuration.ORIENTATION_LANDSCAPE
        val scaledKeyHeightDp = (keyHeightDp * keyboardScale * if (landscape) 0.62f else 1f)
            .coerceIn(30f, 88f)
        val sideInset = if (landscape) {
            (context.resources.displayMetrics.widthPixels * 0.10f).toInt()
        } else 0
        keyboardArea.setPadding(sideInset, 0, sideInset, 0)
        (topToolbar.layoutParams as? LayoutParams)?.let {
            it.height = context.dp(if (landscape) 36f else 44f).toInt()
            topToolbar.layoutParams = it
        }
        (candidateBar.layoutParams as? LayoutParams)?.let {
            it.height = context.dp(if (landscape) 38f else 44f).toInt()
            candidateBar.layoutParams = it
        }
        (candidateExpandArea.layoutParams as? LayoutParams)?.let {
            it.height = context.dp(if (landscape) 118f else 188f).toInt()
            candidateExpandArea.layoutParams = it
        }
        val showHints = prefs.getBoolean(Prefs.SHOW_HINTS, true)
        val threshold = prefs.getInt(Prefs.SWIPE_THRESHOLD, 18).coerceIn(10, 36)
        val diagonal = prefs.getBoolean(Prefs.DIAGONAL_FLICK, true)

        rows.forEachIndexed { index, specs ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(context.dp(if (index == 1 && mode == KeyboardMode.ENGLISH) 16f else 2f).toInt(), 0,
                    context.dp(if (index == 1 && mode == KeyboardMode.ENGLISH) 16f else 2f).toInt(), 0)
            }
            specs.forEach { original ->
                val displaySpec = when {
                    mode == KeyboardMode.ENGLISH && original.center == "@SHIFT" && capsLock -> original.copy(label = "⇪")
                    mode == KeyboardMode.ENGLISH && (shift || capsLock) && original.center.length == 1 && original.center[0].isLetter() ->
                        original.copy(label = original.label.uppercase(), center = original.center.uppercase())
                    else -> original
                }
                val key = FlickKeyView(
                    context = context,
                    spec = displaySpec,
                    palette = palette,
                    showHints = showHints,
                    swipeThresholdDp = threshold,
                    diagonalFlick = diagonal,
                    onResolved = onKey
                )
                row.addView(key, LayoutParams(0, context.dp(scaledKeyHeightDp).toInt(), displaySpec.weight))
            }
            keyboardArea.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(scaledKeyHeightDp).toInt()))
        }
    }

    private fun refreshChromeColors() {
        // Theme can be changed while the IME is already visible. Older versions only
        // rebuilt the key area, leaving toolbar labels painted with the previous theme
        // (dark text on a dark toolbar, etc.). Refresh every persistent chrome view.
        modeLabel.setTextColor(palette.text)
        pasteButton.setTextColor(palette.text)
        pasteButton.setRoundedBackground(palette.surface, 12f, palette.border, .55f)
        modeLabel.setRoundedBackground(palette.surface, 12f, palette.border, .55f)
        collapseButton.setTextColor(palette.text)
        collapseButton.setRoundedBackground(palette.surfaceAlt, 18f)
        listButton.imageTintList = android.content.res.ColorStateList.valueOf(palette.text)
        listButton.setRoundedBackground(palette.surfaceAlt, 19f)
        toolbarTextButtons.forEach {
            it.setTextColor(palette.text)
            it.setRoundedBackground(palette.surface, 12f, palette.border, .55f)
        }
        for (i in 0 until candidateRow.childCount) {
            (candidateRow.getChildAt(i) as? TextView)?.apply {
                setTextColor(palette.text)
                setRoundedBackground(palette.chip, 15f, palette.border, .55f)
            }
        }
        emojiButton.imageTintList = android.content.res.ColorStateList.valueOf(palette.text)
        emojiButton.alpha = 1f
    }

    fun setCandidates(items: List<String>) {
        val desired = items.distinct().take(72)
        if (desired == candidateTexts) return

        // The collapsed bar can only show a handful of chips on screen.
        // Creating/styling 72 TextViews for every key press was one of the main
        // sources of visible prediction lag.  Keep the full list for expansion,
        // but only maintain 12 lightweight views in the horizontal bar.
        val collapsedLimit = 12
        val oldVisible = candidateTexts.take(collapsedLimit)
        val visible = desired.take(collapsedLimit)
        candidateTexts = desired

        if (!candidateExpanded && oldVisible == visible) {
            candidateExpandArea.visibility = View.GONE
            return
        }

        for (i in visible.indices) {
            val value = visible[i]
            val existing = candidateRow.getChildAt(i) as? TextView
            val chip = existing ?: TextView(context).also { view ->
                view.textSize = 14.5f
                view.gravity = Gravity.CENTER
                view.setPadding(context.dp(13f).toInt(), 0, context.dp(13f).toInt(), 0)
                view.isClickable = true
                view.isFocusable = true
                view.setTextColor(palette.text)
                view.setRoundedBackground(palette.chip, 15f, palette.border, .55f)
                candidateRow.addView(view, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(34f).toInt()).apply {
                    marginEnd = context.dp(6f).toInt()
                })
            }

            if (chip.text.toString() != value) {
                chip.text = value
                chip.setOnClickListener { onCandidate(value) }
            }
        }
        while (candidateRow.childCount > visible.size) {
            candidateRow.removeViewAt(candidateRow.childCount - 1)
        }

        if (candidateTexts.isEmpty()) {
            candidateExpanded = false
            listButton.rotation = 0f
            listButton.contentDescription = "変換候補を展開"
        }
        candidateExpandArea.visibility = if (candidateExpanded && candidateTexts.isNotEmpty()) View.VISIBLE else View.GONE
        if (candidateExpanded) refreshExpandedCandidates()
    }

    private fun refreshExpandedCandidates() {
        if (!candidateExpanded || candidateTexts.isEmpty()) return
        val rowsNeeded = (candidateTexts.size + 3) / 4
        for (rowIndex in 0 until rowsNeeded) {
            val row = (candidateExpandContent.getChildAt(rowIndex) as? LinearLayout)
                ?: LinearLayout(context).also {
                    it.orientation = HORIZONTAL
                    it.gravity = Gravity.CENTER_VERTICAL
                    it.setPadding(context.dp(6f).toInt(), context.dp(4f).toInt(), context.dp(6f).toInt(), 0)
                    candidateExpandContent.addView(it, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }
            row.visibility = View.VISIBLE
            val count = minOf(4, candidateTexts.size - rowIndex * 4)
            for (column in 0 until 4) {
                val chip = (row.getChildAt(column) as? TextView) ?: TextView(context).also {
                    it.textSize = 13f
                    it.gravity = Gravity.CENTER
                    it.setPadding(context.dp(8f).toInt(), context.dp(8f).toInt(), context.dp(8f).toInt(), context.dp(8f).toInt())
                    it.isClickable = true
                    it.isFocusable = true
                    it.setOnClickListener { _ -> onCandidate(it.text.toString()) }
                    row.addView(it, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = context.dp(6f).toInt()
                    })
                }
                chip.visibility = if (column < count) View.VISIBLE else View.GONE
                if (column < count) {
                    val value = candidateTexts[rowIndex * 4 + column]
                    if (chip.text.toString() != value) chip.text = value
                    if (chip.tag !== palette) {
                        chip.setTextColor(palette.text)
                        chip.setRoundedBackground(palette.chip, 15f, palette.border, .55f)
                        chip.tag = palette
                    }
                }
            }
        }
        // Retain the bounded view pool for the next keystroke instead of allocating it again.
        for (i in rowsNeeded until candidateExpandContent.childCount) {
            candidateExpandContent.getChildAt(i).visibility = View.GONE
        }
    }

}
