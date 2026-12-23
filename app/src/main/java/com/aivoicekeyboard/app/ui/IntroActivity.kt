package com.aivoicekeyboard.app.ui

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import com.aivoicekeyboard.app.databinding.ActivityIntroBinding
import com.aivoicekeyboard.app.settings.UiPrefs

/**
 * Branded app Intro & Splash screen featuring AI Voice Keyboard logo,
 * key highlights, and developer credit (Pravej Ahmad).
 */
class IntroActivity : AppCompatActivity() {

    private lateinit var binding: ActivityIntroBinding
    private lateinit var uiPrefs: UiPrefs
    private val splashHandler = Handler(Looper.getMainLooper())
    private val autoAdvanceRunnable = Runnable { openMain() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityIntroBinding.inflate(layoutInflater)
        setContentView(binding.root)

        uiPrefs = UiPrefs(this)
        val forceReplay = intent.getBooleanExtra(EXTRA_REPLAY, false)

        // Subtle logo entrance animation
        binding.ivIntroLogo.alpha = 0f
        binding.ivIntroLogo.scaleX = 0.85f
        binding.ivIntroLogo.scaleY = 0.85f
        binding.ivIntroLogo.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(420L)
            .start()

        if (uiPrefs.introSeen && !forceReplay) {
            // Fast branded splash for returning users
            binding.layoutIntroFeatures.visibility = View.GONE
            binding.btnIntroStart.visibility = View.GONE
            splashHandler.postDelayed(autoAdvanceRunnable, SPLASH_DURATION_MS)
        } else {
            binding.layoutIntroFeatures.visibility = View.VISIBLE
            binding.btnIntroStart.visibility = View.VISIBLE
            binding.btnIntroStart.setOnClickListener {
                uiPrefs.introSeen = true
                openMain()
            }
        }
    }

    override fun onDestroy() {
        splashHandler.removeCallbacks(autoAdvanceRunnable)
        super.onDestroy()
    }

    private fun openMain() {
        if (isFinishing) return
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }

    companion object {
        const val EXTRA_REPLAY = "extra_replay_intro"
        private const val SPLASH_DURATION_MS = 850L
    }
}
