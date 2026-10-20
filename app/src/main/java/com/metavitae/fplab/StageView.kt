package com.metavitae.fplab

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.os.SystemClock
import android.view.View

/**
 * What the TV shows (the phone's screen is cast to it): the hand, the fingertip trail,
 * a shape to trace, a big prompt, and the casting-delay clock.
 */
class StageView(ctx: Context) : View(ctx) {
    @Volatile var title = ""
    @Volatile var prompt = ""
    @Volatile var sub = ""
    @Volatile var shape: List<P>? = null
    @Volatile var clock = false
    @Volatile private var hands: List<Tracker.Hand> = emptyList()
    private val trail = ArrayDeque<P>()
    private var frames = 0
    private var fpsT = SystemClock.uptimeMillis()
    private var fps = 0

    private val bones = intArrayOf(0,1, 1,2, 2,3, 3,4, 0,5, 5,6, 6,7, 7,8, 5,9, 9,10, 10,11, 11,12, 9,13, 13,14, 14,15, 15,16, 13,17, 17,18, 18,19, 19,20, 0,17)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    val aspect: Float get() = if (height > 0) width.toFloat() / height else 16f / 9

    fun clearTrail() = synchronized(trail) { trail.clear() }

    fun setHands(h: List<Tracker.Hand>) {
        hands = h
        h.firstOrNull()?.let { synchronized(trail) { trail.addLast(Gestures.toScreen(it.lm[8])); if (trail.size > 90) trail.removeFirst() } }
        postInvalidateOnAnimation()
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat(); val u = h / 100
        frames++
        val now = SystemClock.uptimeMillis()
        if (now - fpsT > 1000) { fps = (frames * 1000 / (now - fpsT)).toInt(); frames = 0; fpsT = now }
        c.drawColor(Color.rgb(0x14, 0x16, 0x1c))

        shape?.let { s ->
            line.color = Color.argb(70, 255, 255, 255); line.strokeWidth = 3 * u
            c.drawPath(Path().apply { s.forEachIndexed { i, p -> if (i == 0) moveTo(p.x * w, p.y * h) else lineTo(p.x * w, p.y * h) } }, line)
            fill.color = Color.rgb(0x4a, 0xde, 0x80); c.drawCircle(s[0].x * w, s[0].y * h, 1.6f * u, fill)
        }
        synchronized(trail) {
            if (trail.size > 1) {
                line.color = Color.rgb(0xe8, 0xa3, 0x3d); line.strokeWidth = 0.8f * u
                c.drawPath(Path().apply { trail.forEachIndexed { i, p -> if (i == 0) moveTo(p.x * w, p.y * h) else lineTo(p.x * w, p.y * h) } }, line)
            }
        }
        for (hand in hands) {
            val pts = hand.lm.map { Gestures.toScreen(it) }
            val a = if (hand.held) 90 else 255
            line.color = Color.argb(a, 74, 222, 128); line.strokeWidth = 0.5f * u
            for (i in bones.indices step 2) c.drawLine(pts[bones[i]].x * w, pts[bones[i]].y * h, pts[bones[i + 1]].x * w, pts[bones[i + 1]].y * h, line)
            fill.color = Color.argb(a, 0xe0, 0x5a, 0x47); c.drawCircle(pts[8].x * w, pts[8].y * h, 1.4f * u, fill)
        }

        text.textAlign = Paint.Align.CENTER; text.color = Color.WHITE
        if (title.isNotEmpty()) { text.typeface = Typeface.DEFAULT_BOLD; text.textSize = 4 * u; c.drawText(title, w / 2, 8 * u, text) }
        if (prompt.isNotEmpty()) { text.typeface = Typeface.DEFAULT_BOLD; text.textSize = 14 * u; c.drawText(prompt, w / 2, h / 2 + 5 * u, text) }
        if (sub.isNotEmpty()) { text.typeface = Typeface.DEFAULT; text.textSize = 4.5f * u; text.color = Color.rgb(0xcb, 0xd5, 0xe1); c.drawText(sub, w / 2, h - 8 * u, text) }
        if (clock) { // casting delay: photograph the phone and the TV together, the two numbers differ by the delay
            text.typeface = Typeface.MONOSPACE; text.textSize = 20 * u; text.color = Color.rgb(0xfa, 0xcc, 0x15)
            c.drawText(String.format("%06.2f", (now % 1_000_000) / 1000.0 % 1000), w / 2, h / 2 + 7 * u, text)
            postInvalidateOnAnimation()
        }
        val hd = hands.firstOrNull()
        text.typeface = Typeface.DEFAULT; text.textSize = 3 * u; text.color = Color.rgb(0x94, 0xa3, 0xb8)
        text.textAlign = Paint.Align.LEFT
        c.drawText(if (hd == null) "no hand" else if (hd.held) "holding (hand lost a moment)" else hd.gesture, 2 * u, h - 2 * u, text)
        text.textAlign = Paint.Align.RIGHT
        c.drawText("$fps fps", w - 2 * u, h - 2 * u, text)
    }
}
