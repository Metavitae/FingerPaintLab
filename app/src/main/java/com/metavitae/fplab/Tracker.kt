package com.metavitae.fplab

import android.graphics.Bitmap
import android.graphics.Matrix
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.os.SystemClock
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import org.json.JSONObject
import java.util.concurrent.Executors

/**
 * Camera + MediaPipe hand tracker, all on the phone. For every camera picture it calls
 * onFrame (on a background thread) with the hands found.
 * Hold: after the tracker loses the hand, it keeps reporting it, moving along its last
 * path, for holdMs (marked held = true), so short drops don't make the cursor vanish.
 */
class Tracker(private val act: ComponentActivity, private val preview: PreviewView, private val onFrame: (Frame) -> Unit) {
    data class Hand(val lm: List<P>, val gesture: String, val held: Boolean)
    data class Frame(val hands: List<Hand>, val seen: Int, val inferMs: Long, val nowMs: Long, val expNs: Long, val iso: Int)

    @Volatile var holdMs = 500L
    var onError: (String) -> Unit = {}
    /** What the camera allows and what was really applied; goes into every result file. */
    val info: JSONObject get() = JSONObject(camInfo.toString()).put("delegate", delegateNote)
    private var camInfo = JSONObject()
    @Volatile private var delegateNote = "?"

    private var landmarker: HandLandmarker? = null
    private val exec = Executors.newSingleThreadExecutor()
    private var lastTs = 0L
    @Volatile private var expNs = 0L
    @Volatile private var iso = 0
    private var last: Hand? = null
    private var lastT = 0L
    private var velX = 0f
    private var velY = 0f
    private var lostSince = -1L

    /** exposure: "auto", or "250" / "500" for a locked 1/250 s or 1/500 s at the camera's top ISO. */
    fun start(front: Boolean, exposure: String) {
        exec.execute { landmarker?.close(); landmarker = makeLandmarker() }
        val fut = ProcessCameraProvider.getInstance(act)
        fut.addListener({
            val provider = fut.get()
            provider.unbindAll()
            val facing = if (front) CameraCharacteristics.LENS_FACING_FRONT else CameraCharacteristics.LENS_FACING_BACK
            val cm = act.getSystemService(CameraManager::class.java)
            val ch = cm.cameraIdList.map { cm.getCameraCharacteristics(it) }.firstOrNull { it[CameraCharacteristics.LENS_FACING] == facing }
            val isoRange = ch?.get(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)
            val expRange = ch?.get(CameraCharacteristics.SENSOR_INFO_EXPOSURE_TIME_RANGE)
            val inf = JSONObject().put("camera", if (front) "front" else "back").put("exposureAsked", exposure)
                .put("isoRange", isoRange?.toString()).put("exposureRangeNs", expRange?.toString())

            val pv = Preview.Builder().build().also { it.setSurfaceProvider(preview.surfaceProvider) }
            @Suppress("DEPRECATION")
            val ab = ImageAnalysis.Builder()
                .setTargetResolution(Size(640, 480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
            val ext = Camera2Interop.Extender(ab)
            if (exposure != "auto" && isoRange != null) {
                ext.setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
                ext.setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, 1_000_000_000L / exposure.toLong())
                ext.setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, isoRange.upper) // make up for the light lost
                ext.setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, 33_333_333L)
                inf.put("exposureApplied", "manual 1/$exposure s, ISO ${isoRange.upper}")
            } else inf.put("exposureApplied", "auto")
            // Read back what the camera really used, picture by picture.
            ext.setSessionCaptureCallback(object : CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(s: CameraCaptureSession, r: CaptureRequest, res: TotalCaptureResult) {
                    expNs = res.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: 0L
                    iso = res.get(CaptureResult.SENSOR_SENSITIVITY) ?: 0
                }
            })
            val analysis = ab.build()
            analysis.setAnalyzer(exec) { proxy ->
                val lmk = landmarker
                if (lmk == null) { proxy.close(); return@setAnalyzer }
                val bmp = proxy.toBitmap()
                val rot = proxy.imageInfo.rotationDegrees
                proxy.close()
                val upright = if (rot == 0) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rot.toFloat()) }, false)
                val ts = maxOf(lastTs + 1, SystemClock.uptimeMillis()); lastTs = ts
                try { lmk.detectAsync(BitmapImageBuilder(upright).build(), ts) } catch (e: Exception) { onError("tracker: ${e.message}") }
            }
            val sel = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            try {
                provider.bindToLifecycle(act, sel, pv, analysis)
            } catch (e: Exception) { onError("camera: ${e.message}") }
            camInfo = inf
        }, act.mainExecutor)
    }

    private fun makeLandmarker(): HandLandmarker {
        fun build(d: Delegate): HandLandmarker = HandLandmarker.createFromOptions(act,
            HandLandmarker.HandLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").setDelegate(d).build())
                .setNumHands(2)
                .setMinHandDetectionConfidence(0.3f).setMinHandPresenceConfidence(0.3f).setMinTrackingConfidence(0.3f)
                .setRunningMode(RunningMode.LIVE_STREAM)
                .setResultListener { r, _ -> handle(r) }
                .setErrorListener { e -> onError("tracker: ${e.message}") }
                .build())
        return try { build(Delegate.GPU).also { delegateNote = "GPU" } }
        catch (e: Exception) { delegateNote = "CPU (GPU failed: ${e.message})"; build(Delegate.CPU) }
    }

    private fun handle(r: HandLandmarkerResult) {
        val now = SystemClock.uptimeMillis()
        val found = r.landmarks().map { hand -> hand.map { P(it.x(), it.y(), it.z()) } }
        var hands = found.map { Hand(it, Gestures.classify(it), false) }
        if (hands.isNotEmpty()) {
            val lm = hands[0].lm
            val prev = last
            if (prev != null && lostSince < 0) {
                val dt = maxOf(1L, now - lastT).toFloat()
                velX = (lm[0].x - prev.lm[0].x) / dt; velY = (lm[0].y - prev.lm[0].y) / dt
            } else { velX = 0f; velY = 0f }
            last = hands[0]; lastT = now; lostSince = -1
        } else last?.let { prev ->
            if (lostSince < 0) lostSince = now
            if (now - lostSince <= holdMs) {
                val dt = (now - lastT).toFloat()
                hands = listOf(Hand(prev.lm.map { P(it.x + velX * dt, it.y + velY * dt, it.z) }, prev.gesture, true))
            }
        }
        onFrame(Frame(hands, found.size, now - r.timestampMs(), now, expNs, iso))
    }

    fun close() { exec.execute { landmarker?.close(); landmarker = null } }
}
