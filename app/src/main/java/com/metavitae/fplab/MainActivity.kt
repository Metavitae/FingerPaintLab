package com.metavitae.fplab

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import org.json.JSONObject

/**
 * Finger Paint Lab. The phone watches the hand and draws everything itself; its screen is
 * cast to a TV with the phone's own screen casting. The menu hides while a test runs so
 * the TV shows only the test.
 */
class MainActivity : ComponentActivity() {
    private lateinit var stage: StageView
    private lateinit var preview: PreviewView
    private lateinit var panel: ScrollView
    private lateinit var stopBtn: Button
    private lateinit var results: TextView
    private lateinit var note: EditText
    private lateinit var tracker: Tracker
    private lateinit var tests: Tests
    private var running: Thread? = null

    private val lights = listOf("Usual room light", "Bright: lamp aimed at the hand", "Daylight from a window", "Dim (TV light only)")
    private val cameras = listOf("Front camera (screen faces you)", "Back camera (screen faces away)")
    private val exposures = listOf("Automatic" to "auto", "Short, 1/250 s" to "250", "Very short, 1/500 s" to "500")
    private val holds = listOf("Hold when lost: half a second" to 500L, "Hold when lost: off" to 0L)
    private val previews = listOf("Camera picture: small", "Camera picture: hidden")
    private var light = 0; private var camera = 0; private var exposure = 0; private var hold = 0

    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) restartCamera() else results.text = "The lab needs the camera. Tap Allow next time."
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val root = FrameLayout(this)
        stage = StageView(this)
        root.addView(stage, FrameLayout.LayoutParams(-1, -1))
        preview = PreviewView(this).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        root.addView(preview, FrameLayout.LayoutParams(dp(176), dp(132), Gravity.TOP or Gravity.END).apply { setMargins(0, dp(8), dp(8), 0) })

        tracker = Tracker(this, preview) { f ->
            stage.setHands(f.hands)
            tests.frame(f)
        }
        tracker.onError = { m -> runOnUiThread { results.text = m } }
        tests = Tests(this, stage, tracker) { setupJson() }

        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(16)) }
        col.addView(TextView(this).apply { text = "Finger Paint Lab"; textSize = 20f; setTextColor(Color.WHITE) })
        col.addView(TextView(this).apply {
            text = "Cast this phone's screen to the TV first (button below), then pick a test."
            textSize = 13f; setTextColor(Color.rgb(0xcb, 0xd5, 0xe1)); setPadding(0, dp(4), 0, dp(8))
        })
        col.addView(button("Open screen casting") { openCasting() })
        col.addView(button("1 · Tracking: slow / medium / fast") { run("tracking") { tests.blur() } })
        col.addView(button("2 · Gestures") { run("gestures") { tests.gestures() } })
        col.addView(button("3 · Trace on the TV") { run("trace") { tests.trace() } })
        col.addView(button("4 · Distance") { run("distance") { tests.distance() } })
        col.addView(button("5 · Casting delay clock") { run("cast-clock") { tests.castClock() } })
        col.addView(spinner(lights) { light = it })
        col.addView(spinner(cameras) { if (camera != it) { camera = it; restartCamera() } })
        col.addView(spinner(exposures.map { it.first }) { if (exposure != it) { exposure = it; restartCamera() } })
        col.addView(spinner(holds.map { it.first }) { hold = it; tracker.holdMs = holds[it].second })
        col.addView(spinner(previews) { preview.alpha = if (it == 0) 1f else 0f })
        note = EditText(this).apply { hint = "Note: where, which TV (optional)"; setTextColor(Color.WHITE); setHintTextColor(Color.GRAY); textSize = 14f }
        col.addView(note)
        results = TextView(this).apply { textSize = 13f; setTextColor(Color.rgb(0xfa, 0xcc, 0x15)); setPadding(0, dp(10), 0, 0) }
        col.addView(results)
        panel = ScrollView(this).apply { setBackgroundColor(Color.argb(235, 20, 22, 28)); addView(col) }
        root.addView(panel, FrameLayout.LayoutParams(dp(330), -1, Gravity.START))

        stopBtn = button("■ Stop") { tests.stopFlag = true }.apply { visibility = View.GONE }
        root.addView(stopBtn, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(8), dp(40)) })
        val menuBtn = button("☰") { if (running == null) panel.visibility = if (panel.visibility == View.VISIBLE) View.GONE else View.VISIBLE }
        root.addView(menuBtn, FrameLayout.LayoutParams(dp(52), dp(52), Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(8), 0, 0, dp(40)) })
        setContentView(root)
        hideBars()
        stage.title = "Free draw"
        stage.sub = "point at the screen to draw · menu ☰"

        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) restartCamera()
        else askCamera.launch(Manifest.permission.CAMERA)
    }

    private fun restartCamera() {
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
            tracker.start(front = camera == 0, exposure = exposures[exposure].second)
    }

    private fun setupJson() = JSONObject().put("light", lights[light]).put("note", note.text.toString())
        .put("hold", holds[hold].first).put("exposureChoice", exposures[exposure].first).put("cameraChoice", cameras[camera])

    /** Runs one test on its own thread; the menu hides so the TV shows only the test. */
    private fun run(name: String, body: () -> Pair<String, JSONObject>) {
        if (running != null) return
        panel.visibility = View.GONE; stopBtn.visibility = View.VISIBLE
        tests.stopFlag = false
        running = Thread {
            val msg = try {
                val (summary, json) = body()
                summary + "\n\nSaved: " + Tests.save(this, name, json)
            } catch (_: Stopped) { "Stopped. Nothing saved." }
            catch (e: Exception) { "Test failed: ${e.message}" }
            runOnUiThread {
                running = null
                stage.title = "Free draw"; stage.prompt = ""; stage.sub = "point at the screen to draw · menu ☰"; stage.shape = null; stage.clock = false
                stage.invalidate()
                results.text = msg
                panel.visibility = View.VISIBLE; stopBtn.visibility = View.GONE
                buzz()
            }
        }.apply { start() }
    }

    /** Android has no single casting screen on every phone; try the standard one, then explain. */
    private fun openCasting() {
        val tries = listOf(Intent(Settings.ACTION_CAST_SETTINGS), Intent("android.settings.WIFI_DISPLAY_SETTINGS"))
        for (i in tries) {
            try { startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (_: Exception) {}
        }
        results.text = "This phone has no casting screen to open from here.\nSwipe down from the top twice and look for Cast, Screen cast, Smart View or Mirror."
    }

    private fun buzz() {
        try { getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(150, VibrationEffect.DEFAULT_AMPLITUDE)) } catch (_: Exception) {}
    }

    private fun hideBars() {
        window.insetsController?.let {
            it.hide(WindowInsets.Type.systemBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); if (hasFocus) hideBars() }

    override fun onDestroy() { tests.stopFlag = true; tracker.close(); super.onDestroy() }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label; isAllCaps = false; textSize = 15f
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) }
    }

    private fun spinner(items: List<String>, onPick: (Int) -> Unit) = Spinner(this).apply {
        adapter = object : ArrayAdapter<String>(this@MainActivity, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as TextView).apply { setTextColor(Color.WHITE) }
        }.also { it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item) }
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) = onPick(pos)
            override fun onNothingSelected(p: AdapterView<*>?) {}
        }
        layoutParams = LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) }
    }
}
