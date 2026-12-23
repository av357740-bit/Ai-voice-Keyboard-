package com.aivoicekeyboard.app.settings

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Tracks daily Groq Whisper API request usage using UTC midnight reset
 * (matching Groq's free-tier daily quota boundary).
 */
class GroqQuotaTracker(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(
        PREFS_NAME,
        Context.MODE_PRIVATE
    )

    fun getTodayCount(): Int {
        val today = currentUtcDay()
        val storedDay = prefs.getString(KEY_DAY, null)
        return if (storedDay == today) prefs.getInt(KEY_COUNT, 0) else 0
    }

    fun increment(): Int {
        val today = currentUtcDay()
        val next = getTodayCount() + 1
        prefs.edit()
            .putString(KEY_DAY, today)
            .putInt(KEY_COUNT, next)
            .apply()
        return next
    }

    private fun currentUtcDay(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.timeZone = TimeZone.getTimeZone("UTC")
        return fmt.format(Date())
    }

    companion object {
        private const val PREFS_NAME = "ai_voice_groq_quota"
        private const val KEY_DAY = "utc_day"
        private const val KEY_COUNT = "request_count"
        const val FREE_TIER_DAILY_HINT = 100
    }
}
