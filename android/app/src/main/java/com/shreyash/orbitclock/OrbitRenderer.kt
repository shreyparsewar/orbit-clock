package com.shreyash.orbitclock

import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.view.animation.PathInterpolator
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin

/**
 * The orbit clock.
 *
 * Sixty second-markers ride a ring, each tethered to the centre by a quadratic
 * strand whose bend is a damped spring driven by wind, a pluck on arrival and
 * touch. One renderer instance holds the spring state, so reuse it across
 * frames; the widget makes a throwaway instance for its single still frame.
 */
class OrbitRenderer {

    companion object {
        private const val SECONDS = 60
        private const val STEP_DEG = 360f / SECONDS
        private const val LEAD = 0.6              // the hand runs ahead of real time
        private const val EASE_FLOOR = 0.08
        private const val TICK_WINDOW = 0.45      // per-second landing animation
        private const val OVERSHOOT = 0.254       // how far past the ring a second lands
        private const val TICK_FADE = 0.1
        private const val COLOR_IN = 0.1
        private const val COLOR_OUT = 0.28
        private const val SWEEP_START = 59.1      // when a minute starts flying off
        private const val STAGGER = 1.0 / 60.0
        private const val ANIM = 0.5
        private const val DECAY_K = 0.855
        private const val FADE_BAND = 0.3f
        private const val CENTER_PAD = 8f
        private const val INTRO_DELAY = 0.15
        private const val MAX_BLUR = 1.5f
        private val SWEEP_WINDOW = SWEEP_START + (SECONDS - 1) * STAGGER + ANIM - 60

        private const val LINE_WIDTH = 1.0f
        private const val STRAND_GAP = 6f
        private const val DAMPING = 14f
        private const val INERTIA = 1.2f
        private const val PLUCK = 260f
        private const val WIND_AMP = 18f
        private const val TOUCH_RADIUS = 250f
        private const val TOUCH_FORCE = 2400f
        private const val PULSE_SPEED = 0.8
        private const val PULSE_WIDTH = 0.3f
        private const val PULSE_ALPHA = 0.8f
        private const val MAX_BEND = 60f
        private const val SPRING_K = 140f

        private const val CHAR_W = 1.2f
        private const val GAP_F = 0.8f
        private const val PAD = 4f
        private const val FS_MAX_DP = 12f

        private const val ROLL_MS = 620.0
        private const val ROLL_STEP_MS = 50.0

        fun clamp01(v: Float) = max(0f, min(1f, v))

        fun smoothstep(a: Float, b: Float, t: Float): Float {
            val o = clamp01((t - a) / (b - a))
            return o * o * (3 - 2 * o)
        }

        private fun easeInOutCubic(t: Double) =
            if (t < 0.5) 4 * t * t * t else 1 - Math.pow(-2 * t + 2, 3.0) / 2

        private fun secondEase(t: Double) =
            (1 - EASE_FLOOR) * easeInOutCubic(Math.pow(t, 1.25)) + EASE_FLOOR * t

        /** The hand position: real time, eased, running [LEAD] seconds ahead. */
        fun smoothSecond(t: Double): Double {
            val a = t + LEAD
            val r = floor(a)
            return r + secondEase(a - r)
        }

        fun radiusDecay(t: Float) =
            max(0f, 1f - 0.088f * t * DECAY_K.toFloat() - 1.262f * (t * DECAY_K.toFloat()) * (t * DECAY_K.toFloat()))

        fun decaySpeed(t: Float) = (0.088f + 2.524f * t * DECAY_K.toFloat()) * DECAY_K.toFloat()

        /** Seeded PRNG, so each marker's wind phase is stable. */
        fun rng(seed0: Int): () -> Float {
            var s = seed0
            return {
                s += 1831565813
                var a = (s xor (s ushr 15)) * (1 or s)
                a = (a + ((a xor (a ushr 7)) * (61 or a))) xor a
                (((a xor (a ushr 14)).toLong() and 0xFFFFFFFFL).toFloat() / 4294967296f)
            }
        }

        /** Deterministic permutation: sweeps look random but replay identically. */
        fun shuffleRanks(n: Int, rand: () -> Float, weight: ((Int) -> Float)? = null): IntArray {
            val keys = Array(n) { j -> j to rand() * (weight?.invoke(j) ?: 1f) }
            keys.sortBy { it.second }
            val out = IntArray(n)
            keys.forEachIndexed { rank, (j, _) -> out[j] = rank }
            return out
        }

        fun pad2(n: Int) = if (n < 10) "0$n" else "$n"
    }

    data class Theme(val ground: Int, val title: Int, val body: Int, val accent: Int) {
        companion object {
            val LIGHT = Theme(0xFFE6E1DF.toInt(), 0xFF1A0902.toInt(), 0xFF1A0902.toInt(), 0xFFFF5610.toInt())
            val DARK = Theme(0xFF201F1E.toInt(), 0xFFFEF3EE.toInt(), 0xFFFEF3EE.toInt(), 0xFFFF5610.toInt())
        }
    }

    private class Strand(seed: Int) {
        var bend = 0f
        var vel = 0f
        var px = 0f
        var py = 0f
        var seen = false
        val phase: Float
        val period: Float

        init {
            val r = rng(seed)
            phase = r() * (Math.PI * 2).toFloat()
            period = 5f + r() * 6f
        }
    }

    private val strands = HashMap<Long, Strand>()
    // insertion-ordered so the LRU trim below evicts the oldest minute, not a random one
    private val orders = LinkedHashMap<Long, IntArray>()

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
    }
    private val centerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.LEFT
        isFakeBoldText = true
    }
    private val path = Path()
    private val rollInterp = PathInterpolator(0.16f, 1f, 0.3f, 1f)

    /** Touch state, driven by the wallpaper engine. */
    var touchX = -1e4f
    var touchY = -1e4f
    var touchVx = 0f
    var touchVy = 0f
    var touchActive = false

    private var density = 2.5f
    private var introAt = -1.0
    private var introMinute = 0L
    private var introLast = 0
    private var introOrder: IntArray? = null

    // per-character roll state for the centre label
    private var shownLabel = ""
    private val charChangedAt = HashMap<Int, Double>()

    /** Call once when the clock becomes visible to replay the fly-out intro. */
    fun startIntro(nowSec: Double) {
        val minute = floor(nowSec / 60).toLong() * 60
        val elapsed = (floor(nowSec).toLong() - minute).toInt()
        introAt = nowSec
        introMinute = minute
        introLast = elapsed
        introOrder = shuffleRanks(elapsed + 1, rng((Math.random() * Int.MAX_VALUE).toInt()))
    }

    private fun orderFor(minute: Long): IntArray {
        val order = orders.getOrPut(minute) {
            shuffleRanks(SECONDS, rng(minute.toInt())) { i -> if (i < 2) 0.25f else 1f }
        }
        while (orders.size > 3) {
            val eldest = orders.keys.first { it != minute }
            orders.remove(eldest)
        }
        return order
    }

    private fun withAlpha(color: Int, alpha: Float): Int =
        (color and 0x00FFFFFF) or ((clamp01(alpha) * 255).toInt() shl 24)

    private fun mix(a: Int, b: Int, t: Float): Int {
        val u = clamp01(t)
        fun ch(shift: Int): Int {
            val av = (a shr shift) and 0xFF
            val bv = (b shr shift) and 0xFF
            return (av + (bv - av) * u).toInt()
        }
        return Color.argb(ch(24), ch(16), ch(8), ch(0))
    }

    private val gradColors = IntArray(7)
    private val gradStops = FloatArray(7) { it / 6f }

    /**
     * Draw one frame.
     *
     * @param dt seconds since the previous frame; drives the springs. Pass 0 for
     *           a still frame, which leaves every strand at its resting bend.
     * @param animate false renders the plain state used by the widget snapshot.
     */
    fun draw(
        canvas: Canvas,
        width: Float,
        height: Float,
        nowSec: Double,
        dt: Float,
        theme: Theme,
        density: Float,
        animate: Boolean,
        fillBackground: Boolean = true
    ) {
        this.density = density
        // the widget draws onto a transparent bitmap so it sits on the wallpaper;
        // the wallpaper and the in-app preview need their own ground painted
        if (fillBackground) canvas.drawColor(theme.ground)

        val cx = width / 2f
        val cy = height / 2f
        val short = min(width, height)

        // fit the marker type to the arc spacing, but a fixed
        // surface cannot grow the ring, so clamp instead of expanding
        val sinStep = sin(Math.PI / SECONDS).toFloat()
        val diag = hypot(CHAR_W, 0.7f)
        val fsMaxPx = FS_MAX_DP * density
        var radius = short / 2f - PAD * density
        var fontSize = 2f * radius * sinStep / (diag + GAP_F)
        fontSize = max(4.5f * density, min(fsMaxPx, fontSize))
        radius = short / 2f - PAD * density - fontSize * CHAR_W / 2f
        val strandRadius = radius - fontSize * CHAR_W / 2f - STRAND_GAP * density

        // below ~6dp two digits stop being legible, so label every fifth
        val labelEvery = if (fontSize < 6f * density) 5 else 1

        val nowWhole = floor(nowSec).toLong()
        val frac = (nowSec - nowWhole).toFloat()
        val minute = floor(nowSec / 60).toLong() * 60
        val index = (nowWhole - minute).toInt()
        val intoMinute = nowSec - minute
        val hand = if (animate) smoothSecond(nowSec) else (nowWhole + 1).toDouble()
        val pulse = ((nowSec * PULSE_SPEED) % 1.0).toFloat()

        val cal = Calendar.getInstance().apply { timeInMillis = nowWhole * 1000L }
        val label = "${pad2(cal.get(Calendar.HOUR_OF_DAY))}:${pad2(cal.get(Calendar.MINUTE))}"

        val centerSize = max(20f * density, min(46f * density, short * 0.2f))
        centerPaint.textSize = centerSize
        val labelWidth = centerPaint.measureText(label)
        val centerRatio = min(0.6f, (labelWidth / 2f + CENTER_PAD * density) / max(1f, radius))

        noteLabel(label, nowSec, animate)

        markPaint.textSize = fontSize
        strokePaint.strokeWidth = LINE_WIDTH * density * 0.7f

        val dimAlpha = 0.6f * 0.25f
        val litAlpha = 0.6f

        val groups = ArrayList<Pair<Long, Int>>(2)
        if (animate && intoMinute < SWEEP_WINDOW && (introAt < 0 || minute - 60 >= introMinute)) {
            groups.add((minute - 60) to (SECONDS - 1))
        }
        groups.add(minute to index)

        val alive = HashSet<Long>()

        for ((m0, upTo) in groups) {
            for (i in 0..upTo) {
                val abs = m0 + i
                val deg = 180f - STEP_DEG * (hand - (abs + 1)).toFloat()
                var r = radius
                var opacity = 1f
                var blur = 0f
                var tint = 0
                var entering = false
                var bendScale = 1f

                if (animate) {
                    // sweeping away at the end of a minute
                    if (upTo == SECONDS - 1) {
                        val t = ((nowSec - (m0 + SWEEP_START + orderFor(m0)[i] * STAGGER)) / ANIM).toFloat()
                        if (t > 0f) {
                            if (t >= 1f) continue
                            val k = radiusDecay(t)
                            r = radius * k
                            opacity = smoothstep(centerRatio, centerRatio + FADE_BAND, k)
                            blur = MAX_BLUR * min(1f, decaySpeed(t) / ANIM.toFloat() / 3f)
                        }
                    }

                    // first paint: markers fly out from the centre
                    var intro = false
                    val order = introOrder
                    if (introAt >= 0 && order != null && m0 == introMinute && i <= introLast && i < order.size) {
                        val t = ((nowSec - (introAt + INTRO_DELAY + order[i] * STAGGER)) / ANIM).toFloat()
                        if (t < 1f) {
                            intro = true
                            val p = radiusDecay(1f - max(0f, t))
                            r = radius * p
                            opacity = if (t <= 0f) 0f else smoothstep(centerRatio, centerRatio + FADE_BAND, p)
                            blur = MAX_BLUR * min(1f, decaySpeed(1f - max(0f, t)) / ANIM.toFloat() / 3f)
                        }
                    }

                    // the second that just landed: overshoot, fade in, accent -> body
                    if (!intro && m0 == minute && i == index && frac < TICK_WINDOW) {
                        val e = 1f - Math.pow((1f - frac / TICK_WINDOW).toDouble(), 4.0).toFloat()
                        r = radius + radius * OVERSHOOT.toFloat() * (1f - e)
                        opacity = smoothstep(0f, TICK_FADE.toFloat(), frac)
                        tint = mix(theme.accent, withAlpha(theme.body, 0.6f),
                            smoothstep(COLOR_IN.toFloat(), COLOR_OUT.toFloat(), frac))
                        blur = MAX_BLUR * (1f - e)
                        entering = true
                        bendScale = e
                    }
                }

                if (opacity <= 0.001f) continue

                val a = Math.toRadians(deg.toDouble())
                val lr = strandRadius * (if (entering) bendScale else min(1f, r / radius))
                val tipX = cx + (cos(a) * lr).toFloat()
                val tipY = cy - (sin(a) * lr).toFloat()

                alive.add(abs)
                val strand = strands.getOrPut(abs) {
                    Strand((abs * 7919).toInt()).also { it.px = tipX; it.py = tipY }
                }

                val len = max(1f, lr)
                val nx = -(tipY - cy) / len      // unit normal to the strand
                val ny = (tipX - cx) / len

                if (animate && dt > 0f) {
                    if (strand.seen) {
                        strand.bend -= ((tipX - strand.px) * nx + (tipY - strand.py) * ny) * 0.5f * INERTIA
                    }
                    if (!strand.seen && entering) {
                        strand.vel += PLUCK * density * (if (rng(abs.toInt())() < 0.5f) -1f else 1f)
                    }
                    strand.seen = true

                    val wind = sin(nowSec / strand.period * Math.PI * 2 + strand.phase).toFloat() *
                        WIND_AMP * density

                    if (touchActive) {
                        val dx = tipX - cx
                        val dy = tipY - cy
                        val len2 = max(1f, dx * dx + dy * dy)
                        val proj = clamp01(((touchX - cx) * dx + (touchY - cy) * dy) / len2)
                        val px = cx + dx * proj
                        val py = cy + dy * proj
                        val dist = hypot(touchX - px, touchY - py)
                        val reach = TOUCH_RADIUS * density
                        if (dist < reach) {
                            val falloff = Math.pow((1f - dist / reach).toDouble(), 1.7).toFloat() *
                                sin(Math.PI * proj).toFloat()
                            val side = sign((touchX - px) * nx + (touchY - py) * ny).let {
                                if (it == 0f) 1f else it
                            }
                            val speed = min(2.2f, 0.4f + hypot(touchVx, touchVy) * 0.08f)
                            strand.vel -= side * falloff * TOUCH_FORCE * density * speed * dt
                        }
                    }

                    val accel = -SPRING_K * (strand.bend - wind) - DAMPING * strand.vel
                    strand.vel += accel * dt
                    strand.bend = max(-MAX_BEND * density,
                        min(MAX_BEND * density, strand.bend + strand.vel * dt))
                } else if (!strand.seen) {
                    // still frame: sit at the resting bend the spring settles onto
                    strand.bend = sin(nowSec / strand.period * Math.PI * 2 + strand.phase).toFloat() *
                        WIND_AMP * density
                    strand.seen = true
                }

                strand.px = tipX
                strand.py = tipY

                val ctrlX = (cx + tipX) / 2f + nx * strand.bend * 2f
                val ctrlY = (cy + tipY) / 2f + ny * strand.bend * 2f

                // travelling pulse along the strand
                for (s in 0..6) {
                    val p = s / 6f
                    var d = abs(p - pulse)
                    d = min(d, 1f - d)
                    val k = smoothstep(PULSE_WIDTH, 0f, d) * PULSE_ALPHA
                    val alpha = (dimAlpha + (litAlpha - dimAlpha) * k) * opacity
                    gradColors[s] = withAlpha(theme.body, alpha)
                }
                strokePaint.shader = LinearGradient(
                    cx, cy, tipX, tipY, gradColors, gradStops, Shader.TileMode.CLAMP
                )

                path.reset()
                path.moveTo(cx, cy)
                path.quadTo(ctrlX, ctrlY, tipX, tipY)
                canvas.drawPath(path, strokePaint)

                // the marker itself
                val mx = cx + (cos(a) * r).toFloat()
                val my = cy - (sin(a) * r).toFloat()
                val color = if (tint != 0) tint else withAlpha(theme.body, 0.6f)
                markPaint.color = withAlpha(color, ((color ushr 24) / 255f) * opacity)
                markPaint.maskFilter =
                    if (blur > 0.2f) BlurMaskFilter(blur * density, BlurMaskFilter.Blur.NORMAL) else null

                if (i % labelEvery == 0 || entering) {
                    canvas.drawText(pad2(i), mx, my + fontSize * 0.36f, markPaint)
                } else {
                    canvas.drawCircle(mx, my, 1.1f * density, markPaint)
                }
                markPaint.maskFilter = null
            }
        }

        strokePaint.shader = null
        strands.keys.retainAll(alive)

        drawCenter(canvas, cx, cy, label, centerSize, theme, nowSec, animate)
    }

    private fun noteLabel(label: String, nowSec: Double, animate: Boolean) {
        if (label == shownLabel) return
        if (shownLabel.length == label.length && animate) {
            var n = 0
            for (i in label.indices) {
                if (shownLabel[i] != label[i]) {
                    charChangedAt[i] = nowSec + n * (ROLL_STEP_MS / 1000.0)
                    n++
                }
            }
        }
        shownLabel = label
    }

    /** Centre time, with the per-character vertical roll on each change. */
    private fun drawCenter(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        label: String,
        size: Float,
        theme: Theme,
        nowSec: Double,
        animate: Boolean
    ) {
        centerPaint.textSize = size
        centerPaint.color = theme.title
        val total = centerPaint.measureText(label)
        var x = cx - total / 2f
        val baseline = cy + size * 0.36f
        val boxTop = cy - size * 0.72f
        val boxH = size * 1.44f

        for (i in label.indices) {
            val ch = label[i].toString()
            val w = centerPaint.measureText(ch)
            val started = charChangedAt[i]
            val t = if (animate && started != null) ((nowSec - started) / (ROLL_MS / 1000.0)) else 2.0

            if (t in 0.0..1.0) {
                val e = rollInterp.getInterpolation(t.toFloat())
                val shift = boxH * (1f - e)
                canvas.save()
                canvas.clipRect(x, boxTop, x + w, boxTop + boxH)
                canvas.drawText(ch, x, baseline + shift, centerPaint)       // arriving
                canvas.drawText(ch, x, baseline + shift - boxH, centerPaint) // leaving
                canvas.restore()
            } else {
                if (started != null && t > 1.0) charChangedAt.remove(i)
                canvas.drawText(ch, x, baseline, centerPaint)
            }
            x += w
        }
    }
}
