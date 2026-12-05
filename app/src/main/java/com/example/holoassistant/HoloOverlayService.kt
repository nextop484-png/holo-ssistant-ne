package com.example.holoassistant

import android.app.Service
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.VideoView

/** Movable avatar window. User must explicitly grant "Display over other apps". */
class HoloOverlayService : Service() {
    private lateinit var wm: WindowManager
    private var panel: FrameLayout? = null

    override fun onBind(intent: android.content.Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            stopSelf()
            return
        }
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        showAvatar()
    }

    private fun showAvatar() {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val root = FrameLayout(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.argb(235, 4, 20, 38), Color.argb(220, 8, 55, 78))).apply {
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), Color.rgb(83, 231, 255))
            }
        }
        val avatar = VideoView(this)
        root.addView(avatar, FrameLayout.LayoutParams(-1, -1).apply { setMargins(dp(3), dp(34), dp(3), dp(3)) })
        avatar.setVideoURI(Uri.parse("android.resource://$packageName/${R.raw.avatar}"))
        avatar.setOnPreparedListener { player -> player.isLooping = true; player.setVolume(0f, 0f); avatar.start() }

        val header = TextView(this).apply {
            text = "HOLO  ·  AI"; setTextColor(Color.rgb(154, 245, 255)); textSize = 11f
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), 0, 0, 0)
        }
        root.addView(header, FrameLayout.LayoutParams(-1, dp(34), Gravity.TOP))
        val close = TextView(this).apply {
            text = "×"; textSize = 24f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setOnClickListener { stopSelf() }
        }
        root.addView(close, FrameLayout.LayoutParams(dp(38), dp(34), Gravity.TOP or Gravity.END))

        @Suppress("DEPRECATION")
        val legacyWindowType = WindowManager.LayoutParams.TYPE_PHONE
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else legacyWindowType
        val lp = WindowManager.LayoutParams(dp(220), dp(300), windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = dp(16); y = dp(120) }
        var originX = 0; var originY = 0; var touchX = 0f; var touchY = 0f
        header.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> { originX = lp.x; originY = lp.y; touchX = event.rawX; touchY = event.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = originX + (event.rawX - touchX).toInt(); lp.y = originY + (event.rawY - touchY).toInt()
                    try { wm.updateViewLayout(root, lp) } catch (_: Exception) { }
                    true
                }
                else -> false
            }
        }
        try { wm.addView(root, lp); panel = root } catch (_: Exception) { stopSelf() }
    }

    override fun onDestroy() {
        panel?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        panel = null
        super.onDestroy()
    }
}
