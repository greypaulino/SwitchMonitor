package com.greypaulino.switchmonitor

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.greypaulino.switchmonitor.data.Locator

/** The phone locator's screen: over the lock screen, a big Stop key, and the window's own brightness following the locator's breathing. */
class LocatorActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showing = this
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(Color.WHITE)
            setPadding(48, 48, 48, 48)
        }
        column.addView(TextView(this).apply {
            text = "Your computer is looking for this phone"
            textSize = 24f; typeface = Typeface.DEFAULT_BOLD; setTextColor(Color.BLACK); gravity = Gravity.CENTER
        })
        column.addView(Button(this).apply {
            text = "Stop"; textSize = 28f
            setOnClickListener { Locator.stop(true) }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 360).apply { topMargin = 96 })
        setContentView(column)
        handle(intent)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handle(intent)
    }

    private fun handle(intent: android.content.Intent?) {
        if (intent?.getBooleanExtra("stop", false) == true) { Locator.stop(true); finish() }
        else if (!Locator.ringing.value) finish()
    }

    override fun onDestroy() {
        if (showing === this) showing = null
        super.onDestroy()
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() { Locator.stop(true); finish() }

    companion object {
        @Volatile var showing: LocatorActivity? = null

        fun apply(level: Float) {
            val screen = showing ?: return
            screen.runOnUiThread { screen.window.attributes = screen.window.attributes.apply { screenBrightness = level } }
        }

        fun close() { showing?.runOnUiThread { showing?.finish() } }
    }
}
