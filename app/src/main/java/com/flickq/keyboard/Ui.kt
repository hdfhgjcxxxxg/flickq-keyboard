package com.flickq.keyboard

import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.View

fun Context.dp(value: Float): Float = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_DIP,
    value,
    resources.displayMetrics
)

fun Context.sp(value: Float): Float = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_SP,
    value,
    resources.displayMetrics
)

data class KeyboardPalette(
    val background: Int,
    val toolbar: Int,
    val key: Int,
    val specialKey: Int,
    val keyPressed: Int,
    val text: Int,
    val hint: Int,
    val accent: Int,
    val border: Int,
    val chip: Int,
    val chipPressed: Int,
    val surface: Int,
    val surfaceAlt: Int
)

object PaletteProvider {
    fun resolve(context: Context): KeyboardPalette {
        val selected = Prefs.prefs(context).getString(Prefs.THEME, "light") ?: "light"
        val systemDark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val dark = when (selected) {
            "dark" -> true
            "nothing" -> systemDark
            "light" -> false
            else -> systemDark
        }

        return when {
            selected == "nothing" && dark -> KeyboardPalette(
                background = Color.rgb(8, 8, 8),
                toolbar = Color.rgb(8, 8, 8),
                key = Color.rgb(24, 24, 24),
                specialKey = Color.rgb(36, 36, 36),
                keyPressed = Color.rgb(58, 58, 58),
                text = Color.WHITE,
                hint = Color.rgb(164, 164, 164),
                accent = Color.WHITE,
                border = Color.rgb(62, 62, 62),
                chip = Color.rgb(26, 26, 26),
                chipPressed = Color.rgb(48, 48, 48),
                surface = Color.rgb(17, 17, 17),
                surfaceAlt = Color.rgb(28, 28, 28)
            )
            selected == "nothing" -> KeyboardPalette(
                background = Color.rgb(247, 247, 248),
                toolbar = Color.rgb(247, 247, 248),
                key = Color.rgb(253, 253, 254),
                specialKey = Color.rgb(247, 247, 248),
                keyPressed = Color.rgb(232, 232, 234),
                text = Color.rgb(18, 18, 18),
                hint = Color.rgb(138, 138, 142),
                accent = Color.BLACK,
                border = Color.rgb(223, 223, 226),
                chip = Color.rgb(251, 251, 252),
                chipPressed = Color.rgb(233, 233, 235),
                surface = Color.rgb(253, 253, 254),
                surfaceAlt = Color.rgb(242, 242, 244)
            )
            dark -> KeyboardPalette(
                background = Color.rgb(20, 20, 22),
                toolbar = Color.rgb(20, 20, 22),
                key = Color.rgb(48, 48, 52),
                specialKey = Color.rgb(39, 39, 43),
                keyPressed = Color.rgb(72, 72, 78),
                text = Color.rgb(248, 248, 250),
                hint = Color.rgb(164, 164, 172),
                accent = Color.rgb(236, 236, 240),
                border = Color.rgb(62, 62, 68),
                chip = Color.rgb(44, 44, 48),
                chipPressed = Color.rgb(68, 68, 74),
                surface = Color.rgb(28, 28, 31),
                surfaceAlt = Color.rgb(36, 36, 40)
            )
            else -> KeyboardPalette(
                background = Color.rgb(246, 246, 247),
                toolbar = Color.rgb(246, 246, 247),
                key = Color.rgb(253, 253, 254),
                specialKey = Color.rgb(247, 247, 248),
                keyPressed = Color.rgb(232, 232, 234),
                text = Color.rgb(22, 22, 24),
                hint = Color.rgb(135, 135, 140),
                accent = Color.rgb(16, 16, 18),
                border = Color.rgb(224, 224, 227),
                chip = Color.rgb(250, 250, 251),
                chipPressed = Color.rgb(232, 232, 234),
                surface = Color.rgb(252, 252, 253),
                surfaceAlt = Color.rgb(241, 241, 243)
            )
        }
    }
}

fun roundedDrawable(fill: Int, radiusDp: Float, context: Context, stroke: Int? = null, strokeDp: Float = 1f): GradientDrawable =
    GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(fill)
        cornerRadius = context.dp(radiusDp)
        stroke?.let { setStroke(context.dp(strokeDp).toInt().coerceAtLeast(1), it) }
    }

fun View.setRoundedBackground(fill: Int, radiusDp: Float, stroke: Int? = null, strokeDp: Float = 1f) {
    background = roundedDrawable(fill, radiusDp, context, stroke, strokeDp)
}
