package com.example.holoassistant

import android.app.Service
import android.content.Context
import android.graphics.PixelFormat
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.DisplayMetrics
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.VideoView

/**
 * Frameless roaming avatar overlay.
 *
 * Put source clips in res/raw as holo_01.mp4 ... holo_14.mp4.
 * The service plays them in order; avatar.mp4 remains the fallback until
 * the complete clip set is added. The user explicitly grants overlay access.
 */
class HoloOverlayService : Service() {
    private lateinit var wm: WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private var panel: FrameLayout? = null
    private var windowParams: WindowManager.LayoutParams? = null
    private var isDragging = false
    private var moveX = 1.25f
    private var moveY = 0.55f

    private val roam = object : Runnable {
        override fun run() {
            val root = panel ?: return
            val lp = windowParams ?: return
            if (!isDragging) {
                val metrics = DisplayMetrics()
                @Suppress("DEPRECATION")
                wm.defaultDisplay.getRealMetrics(metrics)
                val maxX = (metrics.widthPixels - lp.width).coerceAtLeast(0)
                val maxY = (metrics.heightPixels - lp.height).coerceAtLeast(0)
                val nextX = lp.x + moveX.toInt().let { if (it == 0) moveX.signInt() else it }
                val nextY = lp.y + moveY.toInt().let { if (it == 0) moveY.signInt() else it }
                lp.x = nextX.coerceIn(0, maxX)
                lp.y = nextY.coerceIn(0, maxY)
                if (lp.x == 0 || lp.x == maxX) moveX = -moveX
                if (lp.y == 0 || lp.y == maxY) moveY = -moveY
                try { wm.updateViewLayout(root, lp) } catch (_: Exception) { return }
            }
            handler.postDelayed(this, 45L)
        }
    }

    private fun Float.signInt(): Int = if (this >= 0f) 1 else -1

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

    private fun avatarPlaylist(): List<Int> {
        val clips = R.raw::class.java.fields
            .filter { it.name.matches(Regex("holo_\\d{2}")) }
            .sortedBy { it.name }
            .mapNotNull { field -> runCatching { field.getInt(null) }.getOrNull() }
        return clips.ifEmpty { listOf(R.raw.avatar) }
    }

    private fun showAvatar() {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()

        // No panel, title bar, border, or close button: only the avatar video.
        val root = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
        }
        val avatar = VideoView(this).apply {
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
        root.addView(avatar, FrameLayout.LayoutParams(-1, -1))

        val playlist = avatarPlaylist()
        var clipIndex = 0
        fun playClip() {
            val resourceId = playlist[clipIndex]
            avatar.setVideoURI(Uri.parse("android.resource://$packageName/$resourceId"))
        }
        avatar.setOnPreparedListener { player ->
            player.isLooping = playlist.size == 1
            player.setVolume(0f, 0f)
            avatar.start()
        }
        fun playNext() {
            if (playlist.size > 1) {
                clipIndex = (clipIndex + 1) % playlist.size
                playClip()
            }
        }
        avatar.setOnCompletionListener { playNext() }
        avatar.setOnErrorListener { _, _, _ ->
            if (playlist.size > 1) playNext()
            true
        }
        playClip()

        @Suppress("DEPRECATION")
        val legacyWindowType = WindowManager.LayoutParams.TYPE_PHONE
        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else legacyWindowType
        // Large portrait window: replace the tiny floating figure.
        val screen = resources.displayMetrics
        val avatarWidth = (screen.widthPixels * 0.72f).toInt()
        val avatarHeight = (avatarWidth * 16f / 9f).toInt()
            .coerceAtMost((screen.heightPixels * 0.72f).toInt())
        val lp = WindowManager.LayoutParams(
            avatarWidth,
            avatarHeight,
            windowType,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = ((screen.widthPixels - avatarWidth) / 2).coerceAtLeast(0)
            y = (screen.heightPixels * 0.12f).toInt().coerceAtLeast(0)
        }
        windowParams = lp

        var originX = 0
        var originY = 0
        var touchX = 0f
        var touchY = 0f
        avatar.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    isDragging = true
                    handler.removeCallbacks(roam)
                    originX = lp.x
                    originY = lp.y
                    touchX = event.rawX
                    touchY = event.rawY
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val metrics = DisplayMetrics()
                    @Suppress("DEPRECATION")
                    wm.defaultDisplay.getRealMetrics(metrics)
                    lp.x = (originX + event.rawX - touchX).toInt()
                        .coerceIn(0, (metrics.widthPixels - lp.width).coerceAtLeast(0))
                    lp.y = (originY + event.rawY - touchY).toInt()
                        .coerceIn(0, (metrics.heightPixels - lp.height).coerceAtLeast(0))
                    try { wm.updateViewLayout(root, lp) } catch (_: Exception) { }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    isDragging = false
                    handler.postDelayed(roam, 250L)
                    true
                }
                else -> false
            }
        }

        try {
            wm.addView(root, lp)
            panel = root
            handler.postDelayed(roam, 45L)
        } catch (_: Exception) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        panel?.let { try { wm.removeView(it) } catch (_: Exception) { } }
        panel = null
        windowParams = null
        super.onDestroy()
    }
}
