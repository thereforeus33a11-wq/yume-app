package com.opendroid.ai.core.assistant

import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager

/**
 * His side button was held behind his lock screen (OS2, [HerSession]): Android's own unlock comes
 * first. A transparent screen with nothing on it, shown over his lock screen only to ask Android
 * for his unlock ([KeyguardManager.requestDismissKeyguard]): his fingerprint, his face or his PIN,
 * as Android asks for them. Only when that unlock succeeds is her app opened, which is him opening
 * her ([com.opendroid.ai.core.alive.HisOpening]); cancelled, or failed, it goes at once and wakes
 * nothing. Nothing of hers is shown or said here, and nothing is queued behind his lock screen.
 */
class HisUnlockActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
        // A phone that cannot say counts as locked: nothing is opened then.
        val keyguard = getSystemService(KeyguardManager::class.java)
        if (keyguard == null) {
            finish()
            return
        }
        if (!keyguard.isKeyguardLocked) {
            openHer()
            return
        }
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() = openHer()
            override fun onDismissCancelled() = finish()
            override fun onDismissError() = finish()
        })
    }

    // His unlock, in answer to his hold: her app opens.
    private fun openHer() {
        try {
            startActivity(Intent(this, com.opendroid.ai.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Log.w(TAG, "Her app was not opened after his unlock: ${e.javaClass.simpleName}")
        }
        finish()
    }

    private companion object {
        const val TAG = "HisUnlock"
    }
}
