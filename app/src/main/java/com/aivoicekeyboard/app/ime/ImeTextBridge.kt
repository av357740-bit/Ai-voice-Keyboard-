package com.aivoicekeyboard.app.ime

import java.lang.ref.WeakReference

/**
 * Lightweight in-process bridge letting the optional Floating Mic Popup commit voice text
 * directly into the currently focused field when AI Voice Keyboard is active.
 */
object ImeTextBridge {
    private var imeRef: WeakReference<AiVoiceImeService>? = null

    fun attach(service: AiVoiceImeService) {
        imeRef = WeakReference(service)
    }

    fun detach(service: AiVoiceImeService) {
        if (imeRef?.get() === service) {
            imeRef = null
        }
    }

    fun getTextBeforeCursor(maxChars: Int = 12): CharSequence? =
        imeRef?.get()?.currentInputConnection?.getTextBeforeCursor(maxChars, 0)

    /** Returns true if text was inserted into an active text field. */
    fun commitFromPopup(text: String): Boolean {
        val ime = imeRef?.get() ?: return false
        val ic = ime.currentInputConnection ?: return false
        return try {
            ime.commitTrackedText(text)
            true
        } catch (_: Throwable) {
            try {
                ic.commitText(text, 1)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }
}
