package com.flickq.keyboard

import android.app.Notification
import android.content.Intent
import android.os.Bundle
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class OtpNotificationListenerService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        val prefs = Prefs.prefs(this)
        if (!prefs.getBoolean(Prefs.OTP_AUTOFILL, true)) return

        val notification = item.notification ?: return
        val text = collectNotificationText(notification.extras)
        if (text.isBlank()) return

        val sourcePackage = item.packageName.orEmpty()
        val sourceKind = classifySource(sourcePackage, notification.category)
        val code = extractVerificationCode(text, sourceKind) ?: return

        val now = System.currentTimeMillis()
        val fingerprint = "$sourcePackage|$code|${text.take(240)}".hashCode().toString()

        // Avoid duplicate notifications / group-summary repeats.
        val previousFingerprint = prefs.getString(Prefs.OTP_LAST_FINGERPRINT, "") ?: ""
        val previousTime = prefs.getLong(Prefs.OTP_LAST_TIMESTAMP, 0L)
        if (fingerprint == previousFingerprint && now - previousTime < 30_000L) return

        prefs.edit()
            .putString(Prefs.OTP_LAST_CODE, code)
            .putLong(Prefs.OTP_LAST_TIMESTAMP, now)
            .putString(Prefs.OTP_LAST_SOURCE_PACKAGE, sourcePackage)
            .putString(Prefs.OTP_LAST_FINGERPRINT, fingerprint)
            .apply()

        // Wake a currently-open FlickQ IME immediately. If the IME is not open,
        // the saved code is picked up the next time an OTP-like field gains focus.
        sendBroadcast(
            Intent(ACTION_OTP_AVAILABLE)
                .setPackage(applicationContext.packageName)
                .putExtra(EXTRA_CODE, code)
                .putExtra(EXTRA_TIMESTAMP, now)
        )
    }

    private fun collectNotificationText(extras: Bundle): String {
        val parts = ArrayList<String>()

        fun add(value: CharSequence?) {
            val text = value?.toString()?.trim().orEmpty()
            if (text.isNotEmpty()) parts += text
        }

        add(extras.getCharSequence(Notification.EXTRA_TITLE))
        add(extras.getCharSequence(Notification.EXTRA_TITLE_BIG))
        add(extras.getCharSequence(Notification.EXTRA_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_SUB_TEXT))
        add(extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT))

        extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.forEach(::add)

        return parts.distinct().joinToString("\n")
    }

    private enum class SourceKind {
        SMS_OR_MESSAGE,
        EMAIL,
        OTHER
    }

    private fun classifySource(packageName: String, category: String?): SourceKind {
        val p = packageName.lowercase()

        if (category == Notification.CATEGORY_EMAIL ||
            p.contains("gmail") ||
            p.contains(".gm") ||
            p.contains("outlook") ||
            p.contains("mail") ||
            p.contains("proton") ||
            p.contains("yahoo")
        ) {
            return SourceKind.EMAIL
        }

        if (category == Notification.CATEGORY_MESSAGE ||
            p.contains("message") ||
            p.contains("messaging") ||
            p.contains("sms") ||
            p.contains("mms")
        ) {
            return SourceKind.SMS_OR_MESSAGE
        }

        return SourceKind.OTHER
    }

    private fun extractVerificationCode(text: String, source: SourceKind): String? {
        val lower = text.lowercase()

        val keywordPositions = OTP_KEYWORDS.mapNotNull { keyword ->
            val i = lower.indexOf(keyword)
            if (i >= 0) i else null
        }

        val rawCandidates = ArrayList<Pair<String, Int>>()

        // Standard 4–8 digit codes.
        DIGIT_CODE.findAll(text).forEach { match ->
            rawCandidates += match.groupValues[1] to match.range.first
        }

        // Common grouped six-digit formats such as "123 456" or "123-456".
        GROUPED_SIX_DIGIT.findAll(text).forEach { match ->
            val normalized = match.groupValues[1].filter(Char::isDigit)
            if (normalized.length == 6) {
                rawCandidates += normalized to match.range.first
            }
        }

        val candidates = rawCandidates
            .distinctBy { it.first }
            .filterNot { (code, _) ->
                // Avoid obvious years and long-ish date fragments when there is
                // no explicit verification-code wording.
                keywordPositions.isEmpty() && code.length == 4 &&
                    code.toIntOrNull() in 1900..2099
            }

        if (candidates.isEmpty()) return null

        // Email notifications are noisy (order numbers, prices, dates), so require
        // explicit OTP wording. SMS/message notifications may omit the wording;
        // accept a single short numeric code in that case.
        if (keywordPositions.isEmpty()) {
            return if (source == SourceKind.SMS_OR_MESSAGE &&
                candidates.size == 1 &&
                text.length <= 240
            ) {
                candidates.first().first
            } else {
                null
            }
        }

        // Pick the code closest to an OTP keyword.
        return candidates.minByOrNull { (_, position) ->
            keywordPositions.minOf { kotlin.math.abs(position - it) }
        }?.first
    }

    companion object {
        const val ACTION_OTP_AVAILABLE = "com.flickq.keyboard.action.OTP_AVAILABLE"
        const val EXTRA_CODE = "code"
        const val EXTRA_TIMESTAMP = "timestamp"
        const val OTP_TTL_MS = 10 * 60 * 1000L

        private val DIGIT_CODE = Regex("""(?<!\d)(\d{4,8})(?!\d)""")
        private val GROUPED_SIX_DIGIT = Regex("""(?<!\d)(\d{3}[\s-]\d{3})(?!\d)""")

        private val OTP_KEYWORDS = listOf(
            "認証コード",
            "確認コード",
            "検証コード",
            "セキュリティコード",
            "ワンタイム",
            "ワンタイムパスワード",
            "verification code",
            "security code",
            "one-time code",
            "one time code",
            "one-time password",
            "one time password",
            "otp",
            "passcode",
            "auth code",
            "authentication code",
            "verification number"
        )
    }
}
