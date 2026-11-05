package com.flickq.keyboard

object KeyboardLayouts {
    private data class FlickSymbols(
        val up: String? = null,
        val left: String? = null,
        val right: String? = null,
        val down: String? = null,
        val upLeft: String? = null,
        val upRight: String? = null,
        val downLeft: String? = null,
        val downRight: String? = null
    )

    private val symbolMap = mapOf(
        'q' to FlickSymbols(up="1", left="!", right="?", down="%", upLeft="`", upRight="~", downLeft="_", downRight="-"),
        'w' to FlickSymbols(up="2", left="<", right=">", down="^", upLeft="@", upRight="#", downLeft="[", downRight="]"),
        'e' to FlickSymbols(up="3", left="[", right="]", down="~", upLeft="#", upRight="&", downLeft="{", downRight="}"),
        'r' to FlickSymbols(up="4", left="{", right="}", down="|", upLeft="\$", upRight="%", downLeft="<", downRight=">"),
        't' to FlickSymbols(up="5", left="_", right="-", down="[", upLeft="(", upRight=")", downLeft="+", downRight="="),
        'y' to FlickSymbols(up="6", left="+", right="=", down="]", upLeft="{", upRight="}", downLeft="/", downRight="\\"),
        'u' to FlickSymbols(up="7", left="|", right="\\", down="<", upLeft="&", upRight="*", downLeft=":", downRight=";"),
        'i' to FlickSymbols(up="8", left="/", right=":", down=">", upLeft="*", upRight="(", downLeft="'", downRight="\""),
        'o' to FlickSymbols(up="9", left=";", right="\"", down="{", upLeft="(", upRight=")", downLeft=",", downRight="."),
        'p' to FlickSymbols(up="0", left="'", right="…", down="}", upLeft=")", upRight="?", downLeft="/", downRight="!"),
        'a' to FlickSymbols(up="@", left="!", right="?", down="1", upLeft="#", upRight="&", downLeft="_", downRight="-"),
        's' to FlickSymbols(up="#", left="\$", right="%", down="2", upLeft="@", upRight="^", downLeft="<", downRight=">"),
        'd' to FlickSymbols(up="&", left="(", right=")", down="3", upLeft="[", upRight="]", downLeft="'", downRight="\""),
        'f' to FlickSymbols(up="*", left="+", right="=", down="4", upLeft="{", upRight="}", downLeft="'", downRight="\""),
        'g' to FlickSymbols(up="-", left="=", right="+", down="5", upLeft="_", upRight="~", downLeft="/", downRight="\\"),
        'h' to FlickSymbols(up="+", left="[", right="]", down="6", upLeft="{", upRight="}", downLeft=":", downRight=";"),
        'j' to FlickSymbols(up="=", left="<", right=">", down="7", upLeft="|", upRight="\\", downLeft="'", downRight="\""),
        'k' to FlickSymbols(up="(", left="(", right=")", down="8", upLeft="[", upRight="]", downLeft=",", downRight="."),
        'l' to FlickSymbols(up=")", left="{", right="}", down="9", upLeft="~", upRight="`", downLeft=":", downRight=";"),
        'z' to FlickSymbols(up="¥", left="@", right="#", down="0", upLeft="!", upRight="?", downLeft="_", downRight="-"),
        'x' to FlickSymbols(up="\"", left="\$", right="%", down="2", upLeft="<", upRight=">", downLeft="[", downRight="]"),
        'c' to FlickSymbols(up="'", left="&", right="*", down="3", upLeft="(", upRight=")", downLeft="{", downRight="}"),
        'v' to FlickSymbols(up=":", left="/", right="\\", down="4", upLeft="[", upRight="{", downLeft="<", downRight=">"),
        'b' to FlickSymbols(up=";", left=":", right=";", down="5", upLeft="]", upRight="}", downLeft="'", downRight="\""),
        'n' to FlickSymbols(up="/", left="-", right="_", down="6", upLeft=",", upRight="`", downLeft="+", downRight="="),
        'm' to FlickSymbols(up="?", left="+", right="=", down="7", upLeft=".", upRight="…", downLeft="!", downRight="@")
    )

    private fun letter(ch: Char): KeySpec {
        if (!ch.isLetter()) return KeySpec(ch.toString(), ch.toString())
        val lower = ch.lowercaseChar()
        val s = symbolMap[lower] ?: FlickSymbols()
        return KeySpec(
            label = lower.toString(),
            center = lower.toString(),
            left = s.left, right = s.right, up = s.up, down = s.down,
            upLeft = s.upLeft, upRight = s.upRight,
            downLeft = s.downLeft, downRight = s.downRight
        )
    }

    fun english(numberRow: Boolean, layout: String = "qwerty", actionLabel: String = "↵"): List<List<KeySpec>> {
        val rows = mutableListOf<List<KeySpec>>()
        if (numberRow) {
            rows += listOf(
                KeySpec("1", "1", up = "!"), KeySpec("2", "2", up = "@"),
                KeySpec("3", "3", up = "#"), KeySpec("4", "4", up = "\$"),
                KeySpec("5", "5", up = "%"), KeySpec("6", "6", up = "^"),
                KeySpec("7", "7", up = "&"), KeySpec("8", "8", up = "*"),
                KeySpec("9", "9", up = "("), KeySpec("0", "0", up = ")")
            )
        }

        val layoutRows = when (layout) {
            "azerty" -> listOf("AZERTYUIOP", "QSDFGHJKLM", "WXCVBN")
            "colemak" -> listOf("QWFP GJLUY".replace(" ", ""), "ARSTDHNEIO", "ZXCVBKM")
            "dvorak" -> listOf("',.PYFGCRL", "AOEUIDHTNS", ";QJKXBMWVZ")
            else -> listOf("QWERTYUIOP", "ASDFGHJKL", "ZXCVBNM")
        }
        rows += layoutRows[0].map(::letter)
        rows += layoutRows[1].map(::letter)
        rows.add(buildList<KeySpec> {
            add(KeySpec("⇧", "@SHIFT", weight = 1.35f, special = true))
            addAll(layoutRows[2].map(::letter))
            add(KeySpec("⌫", "@BACKSPACE", left = "@DELETE_ALL", weight = 1.35f, special = true))
        })
        rows += listOf(
            KeySpec("123", "@SYM", weight = 1.18f, special = true),
            KeySpec("", "@EMOJI", weight = .92f, special = true),
            KeySpec(",", ",", up = "<", weight = .72f),
            KeySpec("", "@SPACE", left = "@CURSOR_LEFT", right = "@CURSOR_RIGHT", weight = 4.55f, special = true),
            KeySpec(".", ".", up = ">", weight = .72f),
            // English-only smart action key.
            // Search field => search, send field => send, normal text => Enter.
            KeySpec(actionLabel, "@ACTION", weight = 1.2f, special = true)
        )
        return rows
    }

    fun japanese(actionLabel: String = "↵"): List<List<KeySpec>> = listOf(
        // Microsoft SwiftKey Japanese 12-key style: numeric row + 4 five-key rows.
        listOf("1","2","3","4","5","6","7","8","9","0").map { KeySpec(it, it) },
        listOf(
            KeySpec("", "@EMOJI", special = true),
            jp("あ", "い", "え", "う", "お"),
            jp("か", "き", "け", "く", "こ"),
            jp("さ", "し", "せ", "す", "そ"),
            KeySpec("⌫", "@BACKSPACE", left = "@DELETE_ALL", special = true)
        ),
        listOf(
            KeySpec("←", "@CURSOR_LEFT", special = true),
            jp("た", "ち", "て", "つ", "と"),
            jp("な", "に", "ね", "ぬ", "の"),
            jp("は", "ひ", "へ", "ふ", "ほ"),
            KeySpec("→", "@CURSOR_RIGHT", special = true)
        ),
        listOf(
            KeySpec("1&+", "@SYM", special = true),
            jp("ま", "み", "め", "む", "も"),
            // Requested mapping is kept: ↑ = ゆ, ↓ = よ.
            KeySpec("や", "や", left = "ゃ", right = "ょ", up = "ゆ", down = "よ"),
            jp("ら", "り", "れ", "る", "ろ"),
            // SwiftKey-like Japanese space/language key position.
            // Long-press + slide keeps FlickQ's cursor trackpad behavior.
            KeySpec("", "@SPACE", left = "@CURSOR_LEFT", right = "@CURSOR_RIGHT", special = true)
        ),
        listOf(
            KeySpec("abc", "@EN", special = true),
            // No visible ﾞ / ﾟ hints. Internal flick tokens apply the mark directly.
            // ↑ = 濁点 (つ→づ を含む), → = 半濁点。4方向判定なので少し斜めでも取りこぼしにくい。
            KeySpec("小", "@JP_MOD", up = "@JP_DAKUTEN", right = "@JP_HANDAKUTEN", special = true),
            KeySpec("わ", "わ", left = "を", right = "ー", up = "ん", down = "〜"),
            KeySpec("、。?!", "、", left = "。", right = "！", up = "？", down = "…"),
            // Same location as SwiftKey's context-sensitive action key:
            // search field => magnifier, normal multiline field => Enter, etc.
            KeySpec(actionLabel, "@ACTION", special = true)
        )
    )

    private fun jp(center: String, left: String, right: String, up: String, down: String) =
        KeySpec(center, center, left = left, right = right, up = up, down = down)

    fun symbols(): List<List<KeySpec>> = listOf(
        listOf("1","2","3","4","5","6","7","8","9","0").map { KeySpec(it, it) },
        listOf("@","#","\$","%","&","*","-","+","(",")").map { KeySpec(it, it) },
        listOf("!","?","\"","'",":",";","/","\\","_","=").map { KeySpec(it, it) },
        listOf("[","]","{","}","<",">","|","~","`","…").map { KeySpec(it, it) },
        listOf(
            KeySpec("ABC", "@EN", weight = 1.25f, special = true),
            KeySpec("あいう", "@JA", weight = 1.25f, special = true),
            KeySpec("space", "@SPACE", weight = 3.9f, special = true),
            KeySpec("⌫", "@BACKSPACE", left = "@DELETE_ALL", weight = 1.15f, special = true),
            KeySpec("↵", "@ENTER", weight = 1.15f, special = true)
        )
    )

    fun emoji(): List<List<KeySpec>> = listOf(
        listOf("😀","😃","😄","😁","😂","🤣","🥹","😊","😍","🥰").map { KeySpec(it, it) },
        listOf("🙂","😉","😎","🤔","😳","😭","😡","🤯","🫡","👀").map { KeySpec(it, it) },
        listOf("👍","👎","👌","👏","🙏","💪","🔥","❤️","💕","✨").map { KeySpec(it, it) },
        listOf("⚽","🎮","🎧","📱","💻","📷","✅","❌","⭐","💀").map { KeySpec(it, it) },
        listOf(
            KeySpec("ABC", "@EN", weight = 1.2f, special = true),
            KeySpec("あいう", "@JA", weight = 1.2f, special = true),
            KeySpec("123", "@SYM", weight = 1.1f, special = true),
            KeySpec("space", "@SPACE", weight = 3.2f, special = true),
            KeySpec("⌫", "@BACKSPACE", left = "@DELETE_ALL", weight = 1.1f, special = true),
            KeySpec("↵", "@ENTER", weight = 1.1f, special = true)
        )
    )
}
