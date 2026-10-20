package com.metavitae.fplab

import android.content.ContentValues
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Environment
import android.os.SystemClock
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class Stopped : Exception()

/**
 * The lab's tests. Each runs on its own thread as plain step-by-step code: show something
 * on the stage, collect camera frames for a while, score, save.
 */
class Tests(private val ctx: Context, private val stage: StageView, private val tracker: Tracker, private val setup: () -> JSONObject) {
    @Volatile var collector: ((Tracker.Frame) -> Unit)? = null
    @Volatile var stopFlag = false

    fun frame(f: Tracker.Frame) { collector?.invoke(f) }

    private fun show(title: String = stage.title, prompt: String = "", sub: String = "", shape: List<P>? = null, clock: Boolean = false) {
        stage.title = title; stage.prompt = prompt; stage.sub = sub; stage.shape = shape; stage.clock = clock
        stage.clearTrail(); stage.postInvalidate()
    }

    /** Shows `prompt` for ms, counting down in the sub-line ({s} = seconds left), feeding frames to `onFrame`. */
    private fun phase(prompt: String, sub: String, ms: Long, shape: List<P>? = null, stopWhen: () -> Boolean = { false }, onFrame: ((Tracker.Frame) -> Unit)? = null) {
        show(prompt = prompt, sub = sub.replace("{s}", ((ms + 999) / 1000).toString()), shape = shape)
        collector = onFrame
        val end = SystemClock.uptimeMillis() + ms
        try {
            while (SystemClock.uptimeMillis() < end && !stopWhen()) {
                if (stopFlag) throw Stopped()
                stage.sub = sub.replace("{s}", ((end - SystemClock.uptimeMillis() + 999) / 1000).toString()); stage.postInvalidate()
                Thread.sleep(200)
            }
        } finally { collector = null }
    }

    private fun base(test: String): JSONObject = JSONObject()
        .put("lab", "Finger Paint Lab").put("test", test)
        .put("at", SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date()))
        .put("phone", "${Build.MANUFACTURER} ${Build.MODEL}").put("android", Build.VERSION.RELEASE)
        .put("setup", setup()).put("camera", tracker.info).put("screens", screens())
        .put("stageAspect", stage.aspect.toDouble())

    /** Every screen the phone is showing on. More than one = the phone is being cast/mirrored somewhere. */
    fun screens(): JSONArray {
        val dm = ctx.getSystemService(DisplayManager::class.java)
        return JSONArray(dm.displays.map { d -> JSONObject().put("id", d.displayId).put("name", d.name).put("flags", d.flags) })
    }

    // ---------- 1. Tracking (blur): slow / medium / fast ----------
    fun blur(): Pair<String, JSONObject> {
        stage.title = "1 · Tracking"
        val blocks = JSONArray(); val lines = mutableListOf<String>()
        for ((word, key) in listOf("SLOW" to "slow", "MEDIUM" to "medium", "FAST" to "fast")) {
            phase("Get ready: $word", "starts in {s}", 5000)
            val lc = LossCounter(tracker.holdMs); val exp = mutableListOf<Long>(); val isos = mutableListOf<Long>()
            phase(word, "point, peace, open hand, moving across the picture · {s} s left", 30000) { f ->
                lc.frame(f.seen > 0, f.nowMs, f.inferMs); exp.add(f.expNs); isos.add(f.iso.toLong())
            }
            lc.end(SystemClock.uptimeMillis())
            blocks.put(JSONObject().put("block", key).put("frames", lc.frames).put("handSeenPct", lc.seenPct())
                .put("withHoldPct", lc.withHoldPct()).put("lostCount", lc.losses.size).put("longestMs", lc.losses.maxOrNull() ?: 0)
                .put("lostAfterHold", lc.losses.count { it > tracker.holdMs }).put("medianInferMs", median(lc.infer))
                .put("medianExposureUs", median(exp) / 1000).put("medianIso", median(isos)).put("losses", JSONArray(lc.losses)))
            lines += "$key: seen ${lc.seenPct()}%, with hold ${lc.withHoldPct()}%, lost ${lc.losses.size}x, longest ${lc.losses.maxOrNull() ?: 0} ms"
        }
        return lines.joinToString("\n") to base("tracking").put("blocks", blocks)
    }

    // ---------- 2. Gestures: each shape asked 3 times, random order ----------
    fun gestures(): Pair<String, JSONObject> {
        stage.title = "2 · Gestures"
        val asks = (listOf("POINT", "FIST", "OPEN", "PEACE", "TWO HANDS") * 3).shuffled()
        val out = JSONArray()
        phase("Get ready", "show each shape until it turns green · starts in {s}", 5000)
        for (target in asks) {
            var matchSince = -1L; var doneAt = -1L; val reads = mutableMapOf<String, Int>()
            val t0 = SystemClock.uptimeMillis()
            // Read = the shape held for half a second; the time counts to the start of that half second.
            phase(target, "hold it still · {s} s", 6000, stopWhen = { doneAt >= 0 }) { f ->
                val real = f.hands.filter { !it.held }
                val ok = if (target == "TWO HANDS") f.seen >= 2 else real.any { it.gesture == target }
                real.firstOrNull()?.let { synchronized(reads) { reads[it.gesture] = (reads[it.gesture] ?: 0) + 1 } }
                if (ok) { if (matchSince < 0) matchSince = f.nowMs; if (f.nowMs - matchSince >= 500 && doneAt < 0) doneAt = matchSince }
                else matchSince = -1
            }
            out.put(JSONObject().put("target", target).put("ok", doneAt >= 0).put("ms", if (doneAt >= 0) doneAt - t0 else -1).put("reads", JSONObject(reads as Map<*, *>)))
            phase(if (doneAt >= 0) "✓" else "✗", "relax", 1200)
        }
        val lines = listOf("POINT", "FIST", "OPEN", "PEACE", "TWO HANDS").map { g ->
            val r = (0 until out.length()).map { out.getJSONObject(it) }.filter { it.getString("target") == g }
            val ok = r.filter { it.getBoolean("ok") }
            "$g: ${ok.size}/${r.size} read, typical ${median(ok.map { it.getLong("ms") })} ms"
        }
        return lines.joinToString("\n") to base("gestures").put("asks", out)
    }
    private operator fun <T> List<T>.times(n: Int): List<T> = (1..n).flatMap { this }

    // ---------- 3. Trace on the TV ----------
    fun trace(): Pair<String, JSONObject> {
        stage.title = "3 · Trace"
        val a = stage.aspect
        val out = JSONArray(); val lines = mutableListOf<String>()
        for ((name, shape) in listOf("circle" to Shapes.circle(a), "zigzag" to Shapes.zigzag(a), "square" to Shapes.square(a))) {
            phase("", "point your finger at the green dot · starts in {s}", 4000, shape)
            stage.clearTrail()
            val drawn = mutableListOf<P>(); val lc = LossCounter(tracker.holdMs); var point = 0
            phase("", "trace the $name with your fingertip · {s} s", 10000, shape) { f ->
                lc.frame(f.seen > 0, f.nowMs, f.inferMs)
                f.hands.firstOrNull()?.let { h -> if (!h.held) { drawn += Gestures.toScreen(h.lm[8]); if (h.gesture == "POINT") point++ } }
            }
            lc.end(SystemClock.uptimeMillis())
            val sc = Trace.score(shape, drawn, a)
            val pointPct = if (drawn.isEmpty()) 0 else 100 * point / drawn.size
            out.put(JSONObject().put("shape", name).put("meanErrPct", sc.meanErrPct).put("coveragePct", sc.coveragePct).put("samples", sc.samples)
                .put("pointPct", pointPct).put("handSeenPct", lc.seenPct()).put("lostCount", lc.losses.size).put("longestMs", lc.losses.maxOrNull() ?: 0))
            lines += "$name: off the line ${"%.1f".format(sc.meanErrPct)}% of screen, covered ${sc.coveragePct}%, seen ${lc.seenPct()}%"
            phase("", "", 1500, shape)
        }
        return lines.joinToString("\n") to base("trace").put("shapes", out)
    }

    // ---------- 4. Distance ----------
    fun distance(): Pair<String, JSONObject> {
        stage.title = "4 · Distance"
        val out = JSONArray(); val lines = mutableListOf<String>()
        for (m in listOf("0.5", "1", "1.5", "2")) {
            phase("$m m", "move so your hand is $m metres from the phone · {s}", 8000)
            val lc = LossCounter(tracker.holdMs); val sizes = mutableListOf<Long>()
            phase("$m m", "open hand, wave slowly · {s} s", 10000) { f ->
                lc.frame(f.seen > 0, f.nowMs, f.inferMs)
                f.hands.firstOrNull { !it.held }?.let { sizes += (Gestures.handSize(it.lm) * 1000).toLong() }
            }
            lc.end(SystemClock.uptimeMillis())
            out.put(JSONObject().put("metres", m).put("handSeenPct", lc.seenPct()).put("lostCount", lc.losses.size)
                .put("medianHandSizePermille", median(sizes)).put("medianInferMs", median(lc.infer)))
            lines += "$m m: seen ${lc.seenPct()}%, hand size ${median(sizes)}‰ of picture"
        }
        return lines.joinToString("\n") to base("distance").put("steps", out)
    }

    // ---------- 5. Casting delay clock ----------
    fun castClock(): Pair<String, JSONObject> {
        stage.title = "5 · Casting delay"
        val sc = screens()
        stage.prompt = ""; stage.shape = null
        show(title = "5 · Casting delay", sub = "take 3 photos showing the phone AND the TV · {s} s", clock = true)
        val end = SystemClock.uptimeMillis() + 60000
        try {
            while (SystemClock.uptimeMillis() < end) {
                if (stopFlag) throw Stopped()
                stage.sub = "take 3 photos showing the phone AND the TV together · ${(end - SystemClock.uptimeMillis()) / 1000} s"
                Thread.sleep(250)
            }
        } finally { stage.clock = false }
        val casting = sc.length() > 1
        return "Screens seen by the phone: ${sc.length()} (${if (casting) "casting is on" else "NOT casting"})\nSend the photos; the delay = phone number minus TV number." to
            base("cast-clock").put("castingDetected", casting)
    }

    companion object {
        /** Saves to Download/FingerPaintLab/ so it shows up in Files by Google. */
        fun save(ctx: Context, test: String, r: JSONObject): String {
            val stamp = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US).format(Date())
            val name = "fplab_${test}_${Build.MODEL.replace(' ', '-')}_$stamp.json"
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/json")
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/FingerPaintLab")
            }
            return try {
                val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)!!
                ctx.contentResolver.openOutputStream(uri)!!.use { it.write(r.toString(1).toByteArray()) }
                "Download/FingerPaintLab/$name"
            } catch (e: Exception) { "NOT SAVED: ${e.message}" }
        }
    }
}
