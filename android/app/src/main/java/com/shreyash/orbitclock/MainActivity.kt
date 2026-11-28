package com.shreyash.orbitclock

import android.app.Activity
import android.app.WallpaperManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Canvas
import android.os.Bundle
import android.os.SystemClock
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.CheckBox

/** Live preview of the clock, using the same renderer as the wallpaper. */
class OrbitPreview @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private val renderer = OrbitRenderer()
    private var lastFrameNs = 0L
    private var introStarted = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!introStarted) {
            renderer.startIntro(System.currentTimeMillis() / 1000.0)
            introStarted = true
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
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
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val nowNs = SystemClock.elapsedRealtimeNanos()
        val dt = if (lastFrameNs == 0L) 1f / 60f
        else ((nowNs - lastFrameNs) / 1_000_000_000.0).toFloat().coerceAtMost(0.033f)
        lastFrameNs = nowNs

        val night = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val theme = when (Prefs.theme(context)) {
            Prefs.THEME_LIGHT -> OrbitRenderer.Theme.LIGHT
            Prefs.THEME_DARK -> OrbitRenderer.Theme.DARK
            else -> if (night == Configuration.UI_MODE_NIGHT_YES) OrbitRenderer.Theme.DARK
            else OrbitRenderer.Theme.LIGHT
        }

        renderer.draw(
            canvas = canvas,
            width = width.toFloat(),
            height = height.toFloat(),
            nowSec = System.currentTimeMillis() / 1000.0,
            dt = dt,
            theme = theme,
            density = resources.displayMetrics.density,
            animate = true
        )
        renderer.touchVx *= 0.85f
        renderer.touchVy *= 0.85f
        postInvalidateOnAnimation()
    }
}

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        findViewById<Button>(R.id.set_wallpaper).setOnClickListener {
            val intent = Intent(WallpaperManager.ACTION_CHANGE_LIVE_WALLPAPER).putExtra(
                WallpaperManager.EXTRA_LIVE_WALLPAPER_COMPONENT,
                ComponentName(this, OrbitWallpaper::class.java)
            )
            try {
                startActivity(intent)
            } catch (e: Exception) {
                // some launchers block the direct picker; fall back to the list
                startActivity(Intent(WallpaperManager.ACTION_LIVE_WALLPAPER_CHOOSER))
            }
        }

        val fps = findViewById<CheckBox>(R.id.high_fps)
        fps.isChecked = Prefs.highFrameRate(this)
        fps.setOnCheckedChangeListener { _, checked -> Prefs.setHighFrameRate(this, checked) }

        findViewById<Button>(R.id.cycle_theme).setOnClickListener {
            val next = (Prefs.theme(this) + 1) % 3
            Prefs.setTheme(this, next)
            (it as Button).text = themeLabel(next)
            OrbitWidget.redrawAll(this)
        }
        findViewById<Button>(R.id.cycle_theme).text = themeLabel(Prefs.theme(this))
    }

    private fun themeLabel(value: Int) = when (value) {
        Prefs.THEME_LIGHT -> "Theme: Light"
        Prefs.THEME_DARK -> "Theme: Dark"
        else -> "Theme: System"
    }
}
