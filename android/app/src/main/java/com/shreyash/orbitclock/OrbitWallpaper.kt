package com.shreyash.orbitclock

import android.content.res.Configuration
import android.graphics.Canvas
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.wallpaper.WallpaperService
import android.view.MotionEvent
import android.view.SurfaceHolder

/**
 * The animated clock, as a live wallpaper. This is the one place on Android
 * where the real render loop runs: app widgets are static bitmaps, a wallpaper
 * service owns a surface and can draw every frame.
 */
class OrbitWallpaper : WallpaperService() {

    override fun onCreateEngine(): Engine = OrbitEngine()

    private inner class OrbitEngine : Engine() {

        private val renderer = OrbitRenderer()
        private val handler = Handler(Looper.getMainLooper())
        private var visible = false
        private var width = 0
        private var height = 0
        private var lastFrameNs = 0L
        private var started = false

        private val frameMs: Long
            get() = if (Prefs.highFrameRate(this@OrbitWallpaper)) 16L else 33L

        private val tick = object : Runnable {
            override fun run() {
                drawFrame()
                if (visible) handler.postDelayed(this, frameMs)
            }
        }

        override fun onCreate(holder: SurfaceHolder?) {
            super.onCreate(holder)
            setTouchEventsEnabled(true)
        }

        override fun onVisibilityChanged(v: Boolean) {
            visible = v
            handler.removeCallbacks(tick)
            if (v) {
                lastFrameNs = 0L
                if (!started) {
                    renderer.startIntro(System.currentTimeMillis() / 1000.0)
                    started = true
                }
                handler.post(tick)
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder?, fmt: Int, w: Int, h: Int) {
            super.onSurfaceChanged(holder, fmt, w, h)
            width = w
            height = h
            drawFrame()
        }

        override fun onSurfaceDestroyed(holder: SurfaceHolder?) {
            super.onSurfaceDestroyed(holder)
            visible = false
            handler.removeCallbacks(tick)
        }

        override fun onTouchEvent(event: MotionEvent) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                    if (renderer.touchActive) {
                        renderer.touchVx = event.x - renderer.touchX
                        renderer.touchVy = event.y - renderer.touchY
                    }
                    renderer.touchX = event.x
                    renderer.touchY = event.y
                    renderer.touchActive = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    renderer.touchActive = false
                    renderer.touchVx = 0f
                    renderer.touchVy = 0f
                }
            }
            super.onTouchEvent(event)
        }

        private fun drawFrame() {
            val holder = surfaceHolder
            var canvas: Canvas? = null
            try {
                canvas = holder.lockCanvas()
                if (canvas != null && width > 0 && height > 0) {
                    val nowNs = SystemClock.elapsedRealtimeNanos()
                    val dt = if (lastFrameNs == 0L) 1f / 60f
                    else ((nowNs - lastFrameNs) / 1_000_000_000.0).toFloat().coerceAtMost(0.033f)
                    lastFrameNs = nowNs

                    renderer.draw(
                        canvas = canvas,
                        width = width.toFloat(),
                        height = height.toFloat(),
                        nowSec = System.currentTimeMillis() / 1000.0,
                        dt = dt,
                        theme = currentTheme(),
                        density = resources.displayMetrics.density,
                        animate = true
                    )
                    // the pointer impulse decays the same way it does in the browser
                    renderer.touchVx *= 0.85f
                    renderer.touchVy *= 0.85f
                }
            } finally {
                if (canvas != null) holder.unlockCanvasAndPost(canvas)
            }
        }

        private fun currentTheme(): OrbitRenderer.Theme = when (Prefs.theme(this@OrbitWallpaper)) {
            Prefs.THEME_LIGHT -> OrbitRenderer.Theme.LIGHT
            Prefs.THEME_DARK -> OrbitRenderer.Theme.DARK
            else -> {
                val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                if (night == Configuration.UI_MODE_NIGHT_YES) OrbitRenderer.Theme.DARK
                else OrbitRenderer.Theme.LIGHT
            }
        }
    }
}
