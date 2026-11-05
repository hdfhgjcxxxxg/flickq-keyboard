package com.flickq.keyboard

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.GridLayout
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.SeekBar
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private val prefs by lazy { Prefs.prefs(this) }
    private lateinit var palette: KeyboardPalette
    private var previewKeyboard: KeyboardRootView? = null
    private var previewMode: KeyboardMode = KeyboardMode.JAPANESE
    private var notificationAccessState: Boolean? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showUi()
        notificationAccessState = isNotificationListenerEnabled()
    }

    override fun onResume() {
        super.onResume()
        val enabled = isNotificationListenerEnabled()
        if (notificationAccessState != null && notificationAccessState != enabled) {
            showUi()
        }
        notificationAccessState = enabled
    }

    private fun showUi() {
        previewKeyboard = null
        palette = PaletteProvider.resolve(this)
        applySystemBars()
        setContentView(buildUi())
    }

    private fun applySystemBars() {
        val darkBg = Color.red(palette.background) < 90
        window.statusBarColor = palette.background
        window.navigationBarColor = palette.background
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (darkBg) 0 else
            View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
    }

    private fun buildUi(): View {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(palette.background)
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f).toInt(), dp(18f).toInt(), dp(18f).toInt(), dp(44f).toInt())
        }
        scroll.addView(root)

        root.addView(TextView(this).apply {
            text = "FlickQ Keyboard 2.38.1"
            textSize = 30f
            setTextColor(palette.text)
            typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
        })
        root.addView(TextView(this).apply {
            text = "QWERTY + 記号フリック + 日本語12キー"
            textSize = 14f
            setTextColor(palette.hint)
            setPadding(0, dp(3f).toInt(), 0, dp(18f).toInt())
        })

        root.addView(sectionTitle("セットアップ"))
        root.addView(card().apply {
            addView(stepButton("1", "FlickQを有効にする", "Androidの入力方法設定を開きます") {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            })
            addView(divider())
            addView(stepButton("2", "使用するキーボードを選ぶ", "FlickQ Keyboard 2.38.1を選択します") {
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).showInputMethodPicker()
            })
        })

        root.addView(sectionTitle("英字レイアウト"))
        root.addView(layoutGrid())

        root.addView(sectionTitle("テーマ"))
        root.addView(themeCard("light", "Modern Light", "白 + 薄いグレー。画像に一番近い", false))
        root.addView(themeCard("dark", "Modern Dark", "黒系の柔らかいキートップ", true))
        root.addView(themeCard("nothing", "Nothing Mono", "モノクロ + 細い境界線", false))
        root.addView(themeCard("system", "Dynamic / System", "端末のライト・ダークに追従", false))

        root.addView(sectionTitle("見た目"))
        root.addView(keyboardPreviewCard())
        root.addView(settingsCard().apply {
            addView(toggleRow("上部ツールバー", "絵文字・貼付・言語・検索・設定を表示", Prefs.TOOLBAR, true))
            addView(divider())
            addView(toggleRow("数字行", "英字QWERTYの上に0〜9を表示", Prefs.NUMBER_ROW, true))
            addView(divider())
            addView(toggleRow("フリック記号を表示", "各キーの周囲に記号ヒントを表示", Prefs.SHOW_HINTS, true))
            addView(divider())
            val linkedSizes = prefs.getBoolean(Prefs.LINK_LANGUAGE_SCALES, true)
            addView(toggleRow(
                "日本語と英字のサイズを同じにする",
                "ONなら1つのサイズ設定を両方に適用。OFFなら日本語/英字を別々に調整",
                Prefs.LINK_LANGUAGE_SCALES,
                true,
                rebuild = true
            ))
            addView(divider())
            if (linkedSizes) {
                addView(sliderRow("共通キーボードサイズ", Prefs.KEYBOARD_SCALE, 75, 125, 100, "%"))
            } else {
                val common = prefs.getInt(Prefs.KEYBOARD_SCALE, 100).coerceIn(75, 125)
                addView(sliderRow("日本語キーボードサイズ", Prefs.KEYBOARD_SCALE_JA, 75, 125, common, "%"))
                addView(divider())
                addView(sliderRow("英字キーボードサイズ", Prefs.KEYBOARD_SCALE_EN, 75, 125, common, "%"))
            }
            addView(divider())
            addView(sliderRow("キーの高さ（微調整）", Prefs.KEY_HEIGHT, 46, 70, 56, "dp"))
        })

        root.addView(sectionTitle("入力"))
        root.addView(settingsCard().apply {
            addView(toggleRow(
                "SMS・メールの認証コードを自動入力",
                "SMS/メール通知から4〜8桁の認証コードを端末内で検出し、認証コード欄へ自動入力",
                Prefs.OTP_AUTOFILL,
                true
            ))
            addView(divider())
            addView(actionButton(
                "通知へのアクセス",
                if (isNotificationListenerEnabled())
                    "許可済み。SMS/メールの通知本文から認証コードを検出できます"
                else
                    "ここを押してFlickQへ通知アクセスを許可してください"
            ) {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            })
            addView(divider())
            addView(toggleRow(
                "使うほど賢くなるパーソナル学習（統計LM + Neural）",
                "候補タップをDynamic Model・文脈N-gram・端末内ニューラル再ランキングへ反映。学習データは端末内に保存",
                Prefs.ADAPTIVE_LEARNING,
                true
            ))
            addView(divider())
            addView(toggleRow("オンライン機能", "英字のオンライン候補に使用。日本語変換は2.1T-token事前学習LLM + Fluency + 個人学習を端末内で実行", Prefs.ONLINE_SUGGESTIONS, true))
            addView(divider())
            addView(toggleRow("日本語 高精度Fluency変換", "Fluency候補生成後、2.1T-token事前学習済みLLM-jp 3 150Mで上位候補を端末内再ランキング。OFFでは軽量探索", Prefs.JAPANESE_HIGH_ACCURACY, true))
            addView(divider())
            addView(toggleRow("英字の予測変換", "入力中の単語補完・次の単語候補を表示。選んだ候補と自分で入力した単語も学習", Prefs.ENGLISH_PREDICTION, true))
            addView(divider())
            addView(toggleRow("触覚フィードバック", "タップ時に短く振動", Prefs.HAPTIC, true))
            addView(divider())
            addView(sliderRow("振動の強さ", Prefs.HAPTIC_STRENGTH, 1, 100, 35, " / 100"))
            addView(divider())
            addView(toggleRow("斜めフリック", "上下左右 + 4方向の斜め、合計8方向", Prefs.DIAGONAL_FLICK, true))
            addView(divider())
            addView(sliderRow("フリック判定距離", Prefs.SWIPE_THRESHOLD, 10, 36, 18, "dp"))
        })

        root.addView(sectionTitle("単語帳"))
        root.addView(userDictionaryCard())

        root.addView(sectionTitle("変換学習"))
        root.addView(card().apply {
            addView(info("日本語はFluency変換・圧縮Corpus N-gram・読み別Dynamic Model・最大4-gram文脈に加え、2.1Tトークン事前学習済みLLM-jp 3 150Mで上位候補を再評価します。候補タップの個人学習は端末内だけに保存し、パスワード欄では学習しません。"))
            addView(divider())
            addView(actionButton("日本語の変換学習をリセット", "候補の使用回数・並び順の学習だけを消します。単語帳は残ります。") {
                FluencyJapaneseEngine(this@MainActivity).clearLearning()
                Toast.makeText(this@MainActivity, "日本語の統計・ニューラル学習をリセットしました", Toast.LENGTH_SHORT).show()
            })
            addView(divider())
            addView(actionButton("英字の予測学習をリセット", "選んだ候補・自分で入力した単語・次単語予測の学習を消します。") {
                EnglishPredictor(this@MainActivity).clearLearning()
                EnglishContextPredictor(this@MainActivity).clearLearning()
                Toast.makeText(this@MainActivity, "英字の単語・文脈学習をリセットしました", Toast.LENGTH_SHORT).show()
            })
        })

        root.addView(sectionTitle("使い方"))
        root.addView(card().apply {
            addView(info("英字はタップで文字。上下左右・斜めフリックで @ ! ? _ - / : ; などを入力します。"))
            addView(divider())
            addView(info("スペースを長押ししたまま左右へ滑らせるとカーソル移動。⌫を左フリックすると入力欄の文字を一括削除。⌫長押しは連続削除。"))
            addView(divider())
            addView(info("日本語は12キーフリック。やキーは↑ゆ / ↓よ。日本語配列には空白キーを置き、濁点/半濁点は「小」から直接付与します。日本語だけでなく英字入力もSwiftKey風に、確定後の文脈から次に来る語を出し続けます。日本語のjp位置はspace化し、絵文字アイコンは白黒表示に統一。"))
        })

        root.addView(sectionTitle("プライバシー"))
        root.addView(card().apply {
            addView(info("日本語変換・日本語文脈学習は端末内で処理し、未確定の読みを変換目的で外部へ送信しません。オンライン機能がONの場合は英字候補取得のみ通信します。パスワード/機密入力タイプでは通信・学習を停止します。認証コード自動入力はAndroidの通知アクセスを使い、検出コードはオンライン候補へ送信しません。"))
        })

        return scroll
    }

    private fun userDictionaryCard(): View {
        val store = UserDictionaryStore(this)
        val entries = store.entries()
        return card().apply {
            val header = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5f).toInt(), 0, dp(7f).toInt())
            }
            header.addView(
                labelBlock(
                    "自分の単語帳  ${entries.size}語",
                    "読み → 単語を登録。登録した単語は同じ読みの変換候補で最優先に表示"
                ),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            header.addView(TextView(this@MainActivity).apply {
                text = "＋ 追加"
                textSize = 14f
                gravity = Gravity.CENTER
                setTextColor(palette.text)
                setPadding(dp(13f).toInt(), 0, dp(13f).toInt(), 0)
                setRoundedBackground(palette.surfaceAlt, 16f, palette.border, .7f)
                setOnClickListener { showWordDialog(null) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(38f).toInt()))
            addView(header)

            if (entries.isEmpty()) {
                addView(info("まだ単語はありません。「＋ 追加」から、例：よみ＝ふりっくきゅー / 単語＝FlickQ のように登録できます。"))
            } else {
                entries.forEachIndexed { index, entry ->
                    if (index > 0) addView(divider())
                    addView(userDictionaryEntryRow(entry))
                }
            }
        }
    }

    private fun userDictionaryEntryRow(entry: UserDictionaryEntry): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f).toInt(), 0, dp(8f).toInt())
            setOnClickListener { showWordDialog(entry) }

            val texts = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = entry.word
                    textSize = 17f
                    setTextColor(palette.text)
                    typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
                })
                addView(TextView(this@MainActivity).apply {
                    text = "よみ：${entry.reading}"
                    textSize = 12.5f
                    setTextColor(palette.hint)
                    setPadding(0, dp(2f).toInt(), 0, 0)
                })
            }
            addView(texts, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

            addView(TextView(this@MainActivity).apply {
                text = "編集"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(palette.text)
                setPadding(dp(10f).toInt(), 0, dp(10f).toInt(), 0)
                setRoundedBackground(palette.surfaceAlt, 14f, palette.border, .6f)
                setOnClickListener { showWordDialog(entry) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34f).toInt()).apply {
                marginEnd = dp(6f).toInt()
            })

            addView(TextView(this@MainActivity).apply {
                text = "削除"
                textSize = 13f
                gravity = Gravity.CENTER
                setTextColor(palette.text)
                setPadding(dp(10f).toInt(), 0, dp(10f).toInt(), 0)
                setRoundedBackground(palette.surfaceAlt, 14f, palette.border, .6f)
                setOnClickListener { confirmDeleteWord(entry) }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34f).toInt()))
        }
    }

    private fun showWordDialog(entry: UserDictionaryEntry?) {
        val inputBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20f).toInt(), dp(4f).toInt(), dp(20f).toInt(), 0)
        }
        val readingInput = EditText(this).apply {
            hint = "よみ（ひらがな）"
            setText(entry?.reading.orEmpty())
            textSize = 16f
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        val wordInput = EditText(this).apply {
            hint = "変換する単語"
            setText(entry?.word.orEmpty())
            textSize = 16f
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        inputBox.addView(readingInput)
        inputBox.addView(wordInput)

        AlertDialog.Builder(this)
            .setTitle(if (entry == null) "単語帳に追加" else "単語を編集")
            .setView(inputBox)
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("保存") { _, _ ->
                val saved = UserDictionaryStore(this).save(
                    reading = readingInput.text?.toString().orEmpty(),
                    word = wordInput.text?.toString().orEmpty(),
                    id = entry?.id
                )
                if (saved == null) {
                    Toast.makeText(this, "よみと単語を両方入力してください", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "単語帳に保存しました", Toast.LENGTH_SHORT).show()
                    showUi()
                }
            }
            .show()
    }

    private fun confirmDeleteWord(entry: UserDictionaryEntry) {
        AlertDialog.Builder(this)
            .setTitle("「${entry.word}」を削除しますか？")
            .setMessage("よみ：${entry.reading}")
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("削除") { _, _ ->
                UserDictionaryStore(this).delete(entry.id)
                showUi()
            }
            .show()
    }

    private fun isNotificationListenerEnabled(): Boolean {
        val enabled = Settings.Secure.getString(
            contentResolver,
            "enabled_notification_listeners"
        ).orEmpty()
        return enabled.split(':').any { it.startsWith(packageName + "/") }
    }

    private fun actionButton(title: String, sub: String, action: () -> Unit): View {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f).toInt(), 0, dp(8f).toInt())
            setOnClickListener { action() }
            addView(labelBlock(title, sub), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@MainActivity).apply {
                text = "›"
                textSize = 26f
                gravity = Gravity.CENTER
                setTextColor(palette.hint)
            }, LinearLayout.LayoutParams(dp(34f).toInt(), dp(38f).toInt()))
        }
    }

    private fun sectionTitle(text: String) = TextView(this).apply {
        this.text = text
        textSize = 18f
        setTextColor(palette.text)
        typeface = android.graphics.Typeface.create("sans-serif", android.graphics.Typeface.BOLD)
        setPadding(dp(4f).toInt(), dp(24f).toInt(), 0, dp(10f).toInt())
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(14f).toInt(), dp(8f).toInt(), dp(14f).toInt(), dp(8f).toInt())
        setRoundedBackground(palette.surface, 22f, palette.border, .7f)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10f).toInt()
        }
    }

    private fun settingsCard() = card()

    private fun stepButton(number: String, title: String, sub: String, action: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8f).toInt(), 0, dp(8f).toInt())
            setOnClickListener { action() }
        }
        row.addView(TextView(this).apply {
            text = number
            textSize = 16f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            setRoundedBackground(palette.surfaceAlt, 18f)
        }, LinearLayout.LayoutParams(dp(36f).toInt(), dp(36f).toInt()))
        row.addView(labelBlock(title, sub), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = dp(12f).toInt()
        })
        row.addView(TextView(this).apply {
            text = "›"
            textSize = 28f
            setTextColor(palette.hint)
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(dp(34f).toInt(), dp(44f).toInt()))
        return row
    }

    private fun labelBlock(title: String, sub: String): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(TextView(this@MainActivity).apply {
            text = title
            textSize = 16f
            setTextColor(palette.text)
        })
        addView(TextView(this@MainActivity).apply {
            text = sub
            textSize = 12.5f
            setTextColor(palette.hint)
            setPadding(0, dp(3f).toInt(), 0, 0)
        })
    }

    private fun layoutGrid(): GridLayout {
        val grid = GridLayout(this).apply {
            columnCount = 2
            alignmentMode = GridLayout.ALIGN_BOUNDS
            useDefaultMargins = false
        }
        val current = prefs.getString(Prefs.EN_LAYOUT, "qwerty") ?: "qwerty"
        listOf(
            Triple("qwerty", "QWERTY", listOf("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")),
            Triple("azerty", "AZERTY", listOf("AZERTYUIOP", "QSDFGHJKLM", "WXCVBN")),
            Triple("colemak", "Colemak", listOf("QWFPGJLUY", "ARSTDHNEIO", "ZXCVBKM")),
            Triple("dvorak", "Dvorak", listOf("',.PYFGCRL", "AOEUIDHTNS", ";QJKXBMWVZ"))
        ).forEachIndexed { index, item ->
            val view = layoutCard(item.first, item.second, item.third, current == item.first)
            val params = GridLayout.LayoutParams().apply {
                width = 0
                height = GridLayout.LayoutParams.WRAP_CONTENT
                columnSpec = GridLayout.spec(index % 2, 1f)
                rowSpec = GridLayout.spec(index / 2)
                setMargins(dp(4f).toInt(), dp(4f).toInt(), dp(4f).toInt(), dp(4f).toInt())
            }
            grid.addView(view, params)
        }
        return grid
    }

    private fun layoutCard(value: String, title: String, rows: List<String>, checked: Boolean): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(12f).toInt(), dp(10f).toInt(), dp(12f).toInt(), dp(12f).toInt())
        setRoundedBackground(if (checked) palette.surface else palette.surfaceAlt, 20f, if (checked) palette.accent else palette.border, if (checked) 1.4f else .7f)
        setOnClickListener {
            prefs.edit().putString(Prefs.EN_LAYOUT, value).apply()
            showUi()
        }

        addView(RadioButton(this@MainActivity).apply {
            text = title
            textSize = 15f
            setTextColor(palette.text)
            isChecked = checked
            isClickable = false
        })
        rows.forEach { letters ->
            addView(TextView(this@MainActivity).apply {
                text = letters.toCharArray().joinToString("  ")
                textSize = 8.5f
                setTextColor(palette.text)
                gravity = Gravity.CENTER
                setPadding(dp(3f).toInt(), dp(4f).toInt(), dp(3f).toInt(), dp(4f).toInt())
                setRoundedBackground(palette.key, 7f, palette.border, .5f)
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(24f).toInt()).apply {
                topMargin = dp(3f).toInt()
            })
        }
    }

    private fun themeCard(value: String, title: String, sub: String, darkPreview: Boolean): View {
        val selected = (prefs.getString(Prefs.THEME, "light") ?: "light") == value
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14f).toInt(), dp(11f).toInt(), dp(14f).toInt(), dp(11f).toInt())
            setRoundedBackground(palette.surface, 20f, if (selected) palette.accent else palette.border, if (selected) 1.4f else .7f)
            setOnClickListener {
                prefs.edit().putString(Prefs.THEME, value).apply()
                showUi()
            }
        }
        row.addView(RadioButton(this).apply {
            isChecked = selected
            isClickable = false
        })
        row.addView(labelBlock(title, sub), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val previewBg = if (darkPreview) Color.rgb(25,25,27) else Color.rgb(245,245,246)
        val previewKey = if (darkPreview) Color.rgb(65,65,69) else Color.WHITE
        row.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(5f).toInt(), dp(5f).toInt(), dp(5f).toInt(), dp(5f).toInt())
            setRoundedBackground(previewBg, 10f)
            repeat(3) {
                addView(TextView(this@MainActivity).apply {
                    text = "▢ ▢ ▢ ▢ ▢"
                    textSize = 8f
                    setTextColor(previewKey)
                    gravity = Gravity.CENTER
                }, LinearLayout.LayoutParams(dp(82f).toInt(), dp(15f).toInt()))
            }
        }, LinearLayout.LayoutParams(dp(92f).toInt(), dp(58f).toInt()))
        row.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(8f).toInt()
        }
        return row
    }

    private fun keyboardPreviewCard(): View {
        val box = card()
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(3f).toInt(), 0, dp(8f).toInt())
        }
        header.addView(labelBlock("実際のキーボードプレビュー", "サイズ・キー高さ・記号表示・テーマをそのまま反映"),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val modeSwitch = TextView(this).apply {
            text = if (previewMode == KeyboardMode.JAPANESE) "日本語" else "English"
            textSize = 13f
            gravity = Gravity.CENTER
            setTextColor(palette.text)
            setPadding(dp(10f).toInt(), 0, dp(10f).toInt(), 0)
            setRoundedBackground(palette.surfaceAlt, 15f, palette.border, .6f)
            setOnClickListener {
                previewMode = if (previewMode == KeyboardMode.JAPANESE) KeyboardMode.ENGLISH else KeyboardMode.JAPANESE
                text = if (previewMode == KeyboardMode.JAPANESE) "日本語" else "English"
                refreshPreview()
            }
        }
        header.addView(modeSwitch, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, dp(34f).toInt()))
        box.addView(header)

        val frame = FrameLayout(this).apply {
            setRoundedBackground(palette.background, 18f, palette.border, .7f)
            clipToOutline = true
        }
        val preview = KeyboardRootView(
            context = this,
            onKey = { _, _, _ -> },
            onCandidate = { _ -> },
            onSettings = { }
        )
        previewKeyboard = preview
        frame.addView(preview, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        // Transparent touch shield: the preview is visual only, so settings-page scrolling remains natural.
        frame.addView(View(this).apply {
            isClickable = true
            isFocusable = true
            setOnTouchListener { _, _ -> true }
        }, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        box.addView(frame, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        refreshPreview()
        return box
    }

    private fun refreshPreview() {
        val preview = previewKeyboard ?: return
        preview.render(previewMode, shift = false, capsLock = false, lastLanguageMode = previewMode)
        preview.setCandidates(
            if (previewMode == KeyboardMode.JAPANESE) listOf("変換", "候補", "予測")
            else listOf("FlickQ", "Keyboard", "Preview")
        )
    }

    private fun toggleRow(title: String, sub: String, key: String, default: Boolean, rebuild: Boolean = false): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(7f).toInt(), 0, dp(7f).toInt())
        }
        row.addView(labelBlock(title, sub), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Switch(this).apply {
            isChecked = prefs.getBoolean(key, default)
            setOnCheckedChangeListener { _, checked ->
                prefs.edit().putBoolean(key, checked).apply()
                if (rebuild) showUi() else refreshPreview()
            }
        })
        return row
    }

    private fun sliderRow(title: String, key: String, min: Int, max: Int, default: Int, suffix: String): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8f).toInt(), 0, dp(6f).toInt())
        }
        val current = prefs.getInt(key, default).coerceIn(min, max)
        val label = TextView(this).apply {
            text = "$title  $current$suffix"
            textSize = 15f
            setTextColor(palette.text)
        }
        val seek = SeekBar(this).apply {
            this.max = max - min
            progress = current - min
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    val v = min + progress
                    label.text = "$title  $v$suffix"
                    if (fromUser) {
                        prefs.edit().putInt(key, v).apply()
                        refreshPreview()
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
            })
        }
        box.addView(label)
        box.addView(seek)
        return box
    }

    private fun divider() = View(this).apply {
        setBackgroundColor(palette.border)
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(.7f).toInt().coerceAtLeast(1))
    }

    private fun info(text: String) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setTextColor(palette.text)
        setLineSpacing(0f, 1.22f)
        setPadding(0, dp(10f).toInt(), 0, dp(10f).toInt())
    }
}
