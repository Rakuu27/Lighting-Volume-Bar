package com.volume_plus_plus.app.overlay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PointF
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Full-display, transparent VOLT effect. The current volume controls how far the fractures have
 * physically propagated from one impact point: 0% is clear glass, 100% reaches the display edges.
 *
 * Crack strokes are deliberately opaque. Progress changes their visible length and branching,
 * never their alpha, so the effect grows instead of fading in.
 */
internal class VoltCrackView(context: Context) : View(context) {

    private data class Fracture(
        val points: List<PointF>,
        /** Main cracks start at the impact. Branches begin when their parent fracture reaches here. */
        val opensAt: Float,
        val main: Boolean,
    )

    private val density = resources.displayMetrics.density
    private var fractures: List<Fracture> = emptyList()
    private var drawnLevel = 0f
    private var levelAnimator: ValueAnimator? = null

    private val darkEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(4, 12, 19)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val electricEdge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(58, 220, 255)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val glassCore = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.rgb(248, 254, 255)
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    init {
        // No tint, scrim or opaque surface: the app underneath remains completely visible.
        setBackgroundColor(Color.TRANSPARENT)
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Update the fracture extent from the live stream level (0..1). */
    fun updateLevel(level: Float) {
        val target = level.coerceIn(0f, 1f)
        if (abs(target - drawnLevel) < 0.002f) return
        levelAnimator?.cancel()
        levelAnimator = ValueAnimator.ofFloat(drawnLevel, target).apply {
            duration = (100L + (abs(target - drawnLevel) * 210L).toLong())
            interpolator = DecelerateInterpolator(1.35f)
            addUpdateListener {
                drawnLevel = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fractures = if (w > 0 && h > 0) buildFractures(w.toFloat(), h.toFloat()) else emptyList()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (drawnLevel <= 0f || fractures.isEmpty()) return

        // The level reveals actual additional crack length. No alpha ramp is applied to any stroke.
        fractures.forEach { fracture ->
            if (drawnLevel <= fracture.opensAt) return@forEach
            val progress = if (fracture.opensAt <= 0f) {
                drawnLevel
            } else {
                ((drawnLevel - fracture.opensAt) / (1f - fracture.opensAt)).coerceIn(0f, 1f)
            }
            drawFracture(canvas, fracture, progress)
        }
    }

    private fun drawFracture(canvas: Canvas, fracture: Fracture, progress: Float) {
        if (progress <= 0f || fracture.points.size < 2) return
        val segmentPosition = (fracture.points.size - 1) * progress
        val completeSegments = floor(segmentPosition).toInt()
        val partial = segmentPosition - completeSegments

        val darkWidth = dp(if (fracture.main) 4.2f else 2.8f)
        val electricWidth = dp(if (fracture.main) 2.5f else 1.65f)
        val coreWidth = dp(if (fracture.main) 1.05f else 0.68f)
        darkEdge.strokeWidth = darkWidth
        electricEdge.strokeWidth = electricWidth
        glassCore.strokeWidth = coreWidth

        val last = min(completeSegments, fracture.points.lastIndex)
        for (i in 0 until last) {
            drawSegment(canvas, fracture.points[i], fracture.points[i + 1])
        }
        if (completeSegments < fracture.points.lastIndex && partial > 0f) {
            val a = fracture.points[completeSegments]
            val b = fracture.points[completeSegments + 1]
            val end = PointF(a.x + (b.x - a.x) * partial, a.y + (b.y - a.y) * partial)
            drawSegment(canvas, a, end)
        }
    }

    private fun drawSegment(canvas: Canvas, a: PointF, b: PointF) {
        canvas.drawLine(a.x, a.y, b.x, b.y, darkEdge)
        canvas.drawLine(a.x, a.y, b.x, b.y, electricEdge)
        canvas.drawLine(a.x, a.y, b.x, b.y, glassCore)
    }

    private fun buildFractures(w: Float, h: Float): List<Fracture> {
        val random = Random(0x564f4c54)
        val centre = PointF(w * 0.485f, h * 0.515f)
        val diagonal = kotlin.math.hypot(w.toDouble(), h.toDouble()).toFloat()
        val minSide = min(w, h)
        val result = ArrayList<Fracture>()

        // Twelve long, jagged radial fissures. Each one grows from the impact point toward an edge.
        val rayCount = 12
        val rotation = -0.19f
        repeat(rayCount) { index ->
            val angle = rotation + (2.0 * PI * index / rayCount).toFloat() +
                (random.nextFloat() * 0.15f - 0.075f)
            val dx = cos(angle)
            val dy = sin(angle)
            val edge = edgeDistance(centre.x, centre.y, dx, dy, w, h)
            val main = jaggedLine(
                centre, angle, edge * 0.985f, 18, minSide * 0.012f, random, w, h,
            )
            result += Fracture(main, opensAt = 0f, main = true)

            // Branches only appear once the parent crack has travelled far enough. They also grow
            // progressively, giving higher volume visibly more fractures rather than more opacity.
            val anchors = floatArrayOf(0.22f, 0.47f, 0.71f)
            anchors.forEachIndexed { branchIndex, anchor ->
                val point = main[(main.lastIndex * anchor).roundToInt()]
                val side = if ((index + branchIndex) % 2 == 0) 1f else -1f
                val branchAngle = angle + side * (0.48f + random.nextFloat() * 0.57f)
                val wantedLength = diagonal * (0.105f + random.nextFloat() * 0.085f)
                val branchEdge = edgeDistance(point.x, point.y, cos(branchAngle), sin(branchAngle), w, h)
                val branchLength = min(wantedLength, branchEdge * 0.92f)
                if (branchLength > dp(24f)) {
                    result += Fracture(
                        jaggedLine(
                            point, branchAngle, branchLength, 7, minSide * 0.006f,
                            random, w, h,
                        ),
                        opensAt = anchor,
                        main = false,
                    )
                }
            }
        }
        return result
    }

    private fun jaggedLine(
        start: PointF,
        angle: Float,
        length: Float,
        steps: Int,
        jitter: Float,
        random: Random,
        width: Float,
        height: Float,
    ): List<PointF> {
        val directionX = cos(angle)
        val directionY = sin(angle)
        val normalX = -directionY
        val normalY = directionX
        return (0..steps).map { index ->
            val t = index / steps.toFloat()
            val sideways = if (index == 0 || index == steps) 0f
                else (random.nextFloat() * (2f * jitter) - jitter)
            PointF(
                (start.x + directionX * length * t + normalX * sideways).coerceIn(0f, width),
                (start.y + directionY * length * t + normalY * sideways).coerceIn(0f, height),
            )
        }
    }

    private fun edgeDistance(
        x: Float,
        y: Float,
        dx: Float,
        dy: Float,
        width: Float,
        height: Float,
    ): Float {
        val tx = when {
            dx > 0.0001f -> (width - x) / dx
            dx < -0.0001f -> -x / dx
            else -> Float.POSITIVE_INFINITY
        }
        val ty = when {
            dy > 0.0001f -> (height - y) / dy
            dy < -0.0001f -> -y / dy
            else -> Float.POSITIVE_INFINITY
        }
        return min(tx, ty).coerceAtLeast(0f)
    }

    private fun dp(value: Float): Float = value * density
}
