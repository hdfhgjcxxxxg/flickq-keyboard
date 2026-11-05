package com.flickq.keyboard

import android.content.Context

object Prefs {
    const val FILE = "flickq_prefs"
    const val THEME = "theme"
    const val HAPTIC = "haptic"
    const val HAPTIC_STRENGTH = "haptic_strength"
    const val NUMBER_ROW = "number_row"
    const val SHOW_HINTS = "show_hints"
    const val KEY_HEIGHT = "key_height"

    // Legacy/common scale used by v2.4 and earlier. Kept for migration and for
    // the "same size" mode.
    const val KEYBOARD_SCALE = "keyboard_scale"
    const val LINK_LANGUAGE_SCALES = "link_language_scales"
    const val KEYBOARD_SCALE_JA = "keyboard_scale_ja"
    const val KEYBOARD_SCALE_EN = "keyboard_scale_en"

    const val SWIPE_THRESHOLD = "swipe_threshold"
    const val EN_LAYOUT = "english_layout"
    const val TOOLBAR = "toolbar"
    const val DIAGONAL_FLICK = "diagonal_flick"
    const val LAST_LANGUAGE = "last_language"
    const val ONLINE_SUGGESTIONS = "online_suggestions"
    const val JAPANESE_HIGH_ACCURACY = "japanese_high_accuracy"
    const val ENGLISH_PREDICTION = "english_prediction"
    const val ADAPTIVE_LEARNING = "adaptive_learning"
    const val OTP_AUTOFILL = "otp_autofill"
    const val OTP_LAST_CODE = "otp_last_code"
    const val OTP_LAST_TIMESTAMP = "otp_last_timestamp"
    const val OTP_LAST_SOURCE_PACKAGE = "otp_last_source_package"
    const val OTP_LAST_FINGERPRINT = "otp_last_fingerprint"
    const val OTP_LAST_CONSUMED_TIMESTAMP = "otp_last_consumed_timestamp"

    fun prefs(context: Context) = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
}
