package com.aura.launcher

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.util.Base64
import android.view.Surface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.max

/**
 * 3D spatial wallpaper.
 * 1. ML Kit Subject Segmentation finds the subject and a 256x256 depth map is made from it (gradient only if it fails).
 * 2. The game rotation vector, remapped to the current screen rotation, gives a smoothed tilt in -1..1.
 * The page warps the photo per pixel by that depth map (see spatial code in index.html).
 */
class SpatialWallpaper(private val activity: Activity, private val js: (String) -> Unit) : SensorEventListener {

    private companion object { const val SIZE = 256 }

    private val io = Executors.newSingleThreadExecutor()
    private val dir = File(activity.filesDir, "spatial")

    /** Always answers with a depth map: red = blurred depth (white is near), green = subject mask. */
    fun process(dataUrl: String, token: Int) {
        io.execute {
            var photo: Bitmap? = null
            try {
                val key = MessageDigest.getInstance("SHA-1").digest(dataUrl.toByteArray())
                    .joinToString("") { "%02x".format(it) }
                val cached = File(dir, "$key.depth")
                if (cached.exists()) { deliver(cached.readBytes(), token, true); return@execute }
                val raw = Base64.decode(dataUrl.substring(dataUrl.indexOf(',') + 1), Base64.DEFAULT)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                var sample = 1
                while (max(bounds.outWidth, bounds.outHeight) / sample > 1024) sample *= 2
                val bitmap = BitmapFactory.decodeByteArray(raw, 0, raw.size,
                    BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: return@execute deliver(depthMap(null, 0, 0), token, false)
                photo = bitmap
                val segmenter = SubjectSegmentation.getClient(
                    SubjectSegmenterOptions.Builder().enableForegroundConfidenceMask().build())
                segmenter.process(InputImage.fromBitmap(bitmap, 0))
                    .addOnCompleteListener(io) { task ->
                        var found = false
                        try {
                            val mask = if (task.isSuccessful) task.result.foregroundConfidenceMask else null
                            val subject = mask?.let { shrink(it, bitmap.width, bitmap.height) }
                            val usable = subject?.takeIf { s -> s.average() in 0.015..0.75 }
                            val png = depthMap(usable, SIZE, SIZE)
                            found = usable != null
                            if (found) {
                                dir.mkdirs()
                                dir.listFiles()?.forEach { it.delete() }   // one wallpaper is cached at a time
                                File(dir, "$key.depth").writeBytes(png)
                            }
                            deliver(png, token, found)
                        } catch (t: Throwable) {
                            deliver(depthMap(null, 0, 0), token, false)
                        }
                        bitmap.recycle()
                        segmenter.close()
                    }
            } catch (t: Throwable) {   // includes out of memory and a missing ML Kit
                photo?.recycle()
                deliver(depthMap(null, 0, 0), token, false)
            }
        }
    }

    /** confidence mask (w x h) averaged down to SIZE x SIZE, values 0..1 */
    private fun shrink(mask: FloatBuffer, w: Int, h: Int): FloatArray {
        mask.rewind()
        check(mask.remaining() >= w * h) { "mask too small" }
        val sum = FloatArray(SIZE * SIZE)
        val count = IntArray(SIZE * SIZE)
        for (y in 0 until h) for (x in 0 until w) {
            val i = (y * SIZE / h) * SIZE + x * SIZE / w
            sum[i] += mask.get()
            count[i]++
        }
        return FloatArray(SIZE * SIZE) { if (count[it] > 0) sum[it] / count[it] else 0f }
    }

    /** soft gradient (near at the bottom centre), with the subject raised above it when there is one */
    private fun depthMap(subject: FloatArray?, w: Int, h: Int): ByteArray {
        // the depth reaches a little past the subject, so its edge moves as one piece with no ghost outline
        val wide = subject?.let { widen(widen(it, 1, SIZE), SIZE, 1) }
        val depth = FloatArray(SIZE * SIZE) {
            val x = it % SIZE / (SIZE - 1f)
            val y = it / SIZE / (SIZE - 1f)
            val bottom = (1f - kotlin.math.hypot(x - 0.5f, y - 0.8f) / 0.75f).coerceAtLeast(0f)
            val back = 0.08f + 0.45f * y + 0.1f * bottom
            val s = wide?.get(it) ?: 0f
            back + (0.72f + 0.25f * y - back) * s
        }
        repeat(2) { blur(depth, 1, SIZE); blur(depth, SIZE, 1) }
        val px = IntArray(SIZE * SIZE) {
            val d = (depth[it] * 255).toInt().coerceIn(0, 255)
            val m = ((subject?.get(it) ?: 0f) * 255).toInt().coerceIn(0, 255)
            -0x1000000 or (d shl 16) or (m shl 8)
        }
        val bitmap = Bitmap.createBitmap(px, SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun widen(a: FloatArray, step: Int, line: Int) = FloatArray(a.size) {
        val i = it / step % SIZE
        var best = 0f
        for (o in -6..6) best = max(best, a[it + ((i + o).coerceIn(0, SIZE - 1) - i) * step])
        best
    }

    private fun blur(a: FloatArray, step: Int, line: Int) {
        val src = a.copyOf()
        for (n in 0 until SIZE) for (i in 0 until SIZE) {
            var sum = 0f
            for (o in -3..3) sum += src[n * line + (i + o).coerceIn(0, SIZE - 1) * step]
            a[n * line + i * step] = sum / 7
        }
    }

    private fun deliver(png: ByteArray, token: Int, found: Boolean) {
        val url = "data:image/png;base64," + Base64.encodeToString(png, Base64.NO_WRAP)
        activity.runOnUiThread { js("window.auraSpatial&&auraSpatial($token,'$url',$found)") }
    }

    // ---- gyroscope ----

    private val sensors = activity.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private var wanted = false
    private var resumed = false
    private var running = false
    private var rotation = -1
    private var baseX = 0f
    private var baseY = 0f
    private var tiltX = 0f
    private var tiltY = 0f
    private var lastTime = 0L
    private val matrix = FloatArray(9)
    private val screen = FloatArray(9)

    fun setActive(on: Boolean) { wanted = on; update() }
    fun resume() { resumed = true; update() }
    fun pause() { resumed = false; update() }

    private fun update() {
        val on = wanted && resumed
        if (on == running) return
        if (on) {
            val sensor = sensors.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR) ?: return
            rotation = -1
            sensors.registerListener(this, sensor, SensorManager.SENSOR_DELAY_GAME)
        } else sensors.unregisterListener(this)
        running = on
    }

    @Suppress("DEPRECATION")
    override fun onSensorChanged(event: SensorEvent) {
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        // screen axes in device axes. Rotation is relative to the device's natural orientation,
        // so this holds for portrait phones and for tablets that are naturally landscape.
        val r = activity.windowManager.defaultDisplay.rotation
        val (ax, ay) = when (r) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        SensorManager.remapCoordinateSystem(matrix, ax, ay, screen)
        val gx = screen[6]   // "up" seen along the screen's right axis
        val gy = screen[7]   // and along its top axis
        if (r != rotation) { rotation = r; baseX = gx; baseY = gy; tiltX = 0f; tiltY = 0f; lastTime = event.timestamp }
        val dt = ((event.timestamp - lastTime) / 1e9f).coerceIn(0f, 0.1f)
        lastTime = event.timestamp
        val recentre = 1 - exp(-dt / 6f)      // follows how you are holding it
        baseX += (gx - baseX) * recentre
        baseY += (gy - baseY) * recentre
        val x = ((baseX - gx) / 0.22f).coerceIn(-1f, 1f)
        val y = ((gy - baseY) / 0.22f).coerceIn(-1f, 1f)
        if (Math.abs(x - tiltX) + Math.abs(y - tiltY) > 0.002f) {
            tiltX = x
            tiltY = y
            js("window.auraTilt&&auraTilt($x,$y)")
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
}
