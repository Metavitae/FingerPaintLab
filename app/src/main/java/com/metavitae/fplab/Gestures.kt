package com.metavitae.fplab

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** One hand point, 0..1 across the camera picture (z = rough depth). */
data class P(val x: Float, val y: Float, val z: Float = 0f)

object Gestures {
    /** Tip-to-wrist vs knuckle-to-wrist above this = finger straight (Aug 25 prototype). */
    const val EXTEND_RATIO = 1.35f
    private val FINGERS = listOf(5 to 8, 9 to 12, 13 to 16, 17 to 20) // index, middle, ring, pinky

    private fun d(a: P, b: P): Float {
        val dx = a.x - b.x; val dy = a.y - b.y; val dz = a.z - b.z
        return sqrt(dx * dx + dy * dy + dz * dz)
    }

    fun classify(lm: List<P>): String {
        val e = FINGERS.map { (knuckle, tip) -> d(lm[0], lm[tip]) / max(1e-6f, d(lm[0], lm[knuckle])) > EXTEND_RATIO }
        val n = e.count { it }
        return when {
            e[0] && !e[1] && !e[2] && !e[3] -> "POINT"
            e[0] && e[1] && !e[2] && !e[3] -> "PEACE"
            n == 4 -> "OPEN"
            n == 0 -> "FIST"
            else -> "OTHER"
        }
    }

    /** Wrist to middle knuckle, as a share of the picture: a rough "how close is the hand". */
    fun handSize(lm: List<P>): Float = hypot(lm[9].x - lm[0].x, lm[9].y - lm[0].y)

    /**
     * Camera point -> screen point (0..1). The middle 70% of the picture covers the whole
     * screen, and left/right is mirrored so the cursor moves the way the hand moves
     * (true for both cameras when the camera faces the person).
     */
    fun toScreen(p: P): P {
        val m = 0.15f
        val x = (p.x - m) / (1 - 2 * m); val y = (p.y - m) / (1 - 2 * m)
        return P(min(1f, max(0f, 1 - x)), min(1f, max(0f, y)))
    }
}

/** Shapes to trace on the TV, in screen units (0..1), for a screen `aspect` = width / height. */
object Shapes {
    fun circle(aspect: Float): List<P> = (0..120).map {
        val a = -PI / 2 + 2 * PI * it / 120
        P(0.5f + (0.32 * cos(a) / aspect).toFloat(), 0.5f + (0.32 * sin(a)).toFloat())
    }

    fun zigzag(aspect: Float): List<P> {
        val corners = listOf(0.0 to 0.7, 0.2 to 0.3, 0.4 to 0.7, 0.6 to 0.3, 0.8 to 0.7, 1.0 to 0.3)
            .map { (x, y) -> P((0.5 + (x - 0.5) * 0.9 * 1.2 / aspect).toFloat(), y.toFloat()) }
        return densify(corners)
    }

    fun square(aspect: Float): List<P> {
        val h = 0.3f; val w = h / aspect
        return densify(listOf(P(0.5f - w, 0.5f - h), P(0.5f + w, 0.5f - h), P(0.5f + w, 0.5f + h), P(0.5f - w, 0.5f + h), P(0.5f - w, 0.5f - h)))
    }

    private fun densify(c: List<P>): List<P> = c.zipWithNext().flatMap { (a, b) ->
        (0 until 30).map { i -> val t = i / 30f; P(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t) }
    } + c.last()
}

/** How well a traced line follows a shape. Distances are in screen heights. */
object Trace {
    data class Score(val meanErrPct: Double, val coveragePct: Int, val samples: Int)

    private fun dist(a: P, b: P, aspect: Float) = hypot((a.x - b.x) * aspect, a.y - b.y).toDouble()

    fun score(shape: List<P>, drawn: List<P>, aspect: Float, nearPct: Double = 5.0): Score {
        if (drawn.isEmpty()) return Score(-1.0, 0, 0)
        val err = drawn.map { s -> shape.minOf { dist(s, it, aspect) } }.average() * 100
        val covered = shape.count { p -> drawn.any { dist(p, it, aspect) * 100 <= nearPct } }
        return Score(err, Math.round(100.0 * covered / shape.size).toInt(), drawn.size)
    }
}

/** Counts, per block, how often the hand was lost and for how long (same rules as the web test page). */
class LossCounter(private val holdMs: Long) {
    var frames = 0; var withHand = 0; var held = 0
    val losses = mutableListOf<Long>(); val infer = mutableListOf<Long>()
    private var lostSince = -1L; private var seen = false

    fun frame(detected: Boolean, nowMs: Long, inferMs: Long) {
        frames++; infer.add(inferMs)
        if (detected) {
            withHand++
            if (lostSince >= 0) { losses.add(nowMs - lostSince); lostSince = -1 }
            seen = true
        } else if (seen && lostSince < 0) lostSince = nowMs
        if (!detected && lostSince >= 0 && nowMs - lostSince <= holdMs) held++
    }

    fun end(nowMs: Long) { if (lostSince >= 0) { losses.add(nowMs - lostSince); lostSince = -1 } }

    fun seenPct() = if (frames == 0) 0 else Math.round(100.0 * withHand / frames).toInt()
    fun withHoldPct() = if (frames == 0) 0 else Math.round(100.0 * (withHand + held) / frames).toInt()
}

fun median(v: List<Long>): Long = if (v.isEmpty()) 0 else v.sorted().let { s ->
    if (s.size % 2 == 1) s[s.size / 2] else (s[s.size / 2 - 1] + s[s.size / 2]) / 2
}
