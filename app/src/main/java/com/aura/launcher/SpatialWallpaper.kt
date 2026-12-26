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
import android.widget.Toast
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions
import java.io.File
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.util.concurrent.Executors
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * 3D spatial wallpaper.
 * 1. ML Kit Subject Segmentation splits the chosen photo into a subject and a background (hole filled), cached on disk.
 * 2. The game rotation vector, remapped to the current screen rotation, gives a smoothed tilt in -1..1.
 * The page draws: background, clock, subject.
 */
class SpatialWallpaper(private val activity: Activity, private val js: (String) -> Unit) : SensorEventListener {

    private val io = Executors.newSingleThreadExecutor()
    private val dir = File(activity.filesDir, "spatial")

    fun process(dataUrl: String, token: Int) {
        io.execute {
            try {
                val key = MessageDigest.getInstance("SHA-1").digest(dataUrl.toByteArray())
                    .joinToString("") { "%02x".format(it) }
                if (File(dir, "$key.fg").exists()) { deliver(key, token); return@execute }
                val raw = Base64.decode(dataUrl.substring(dataUrl.indexOf(',') + 1), Base64.DEFAULT)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(raw, 0, raw.size, bounds)
                var sample = 1
                while (max(bounds.outWidth, bounds.outHeight) / sample > 1280) sample *= 2
                val photo = BitmapFactory.decodeByteArray(raw, 0, raw.size,
                    BitmapFactory.Options().apply { inSampleSize = sample })
                    ?: return@execute fail(token, "Could not read the photo")
                val segmenter = SubjectSegmentation.getClient(
                    SubjectSegmenterOptions.Builder().enableForegroundConfidenceMask().build())
                segmenter.process(InputImage.fromBitmap(photo, 0))
                    .addOnSuccessListener(io) { result ->
                        try {
                            val mask = result.foregroundConfidenceMask
                            if (mask == null) fail(token, "No subject found in this photo")
                            else if (split(photo, mask, key)) deliver(key, token)
                            else fail(token, "No clear subject, so this photo stays flat")
                        } catch (t: Throwable) {
                            fail(token, "Could not build the 3D wallpaper: ${why(t)}")
                        }
                        segmenter.close()
                    }
                    .addOnFailureListener(io) { e ->
                        fail(token, "3D cutout failed: ${why(e)}")
                        segmenter.close()
                    }
            } catch (t: Throwable) {
                fail(token, "Could not build the 3D wallpaper: ${why(t)}")
            }
        }
    }

    private fun why(t: Throwable) = "${t.javaClass.simpleName} ${t.message ?: ""}".take(120)

    private fun split(photo: Bitmap, mask: FloatBuffer, key: String): Boolean {
        val w = photo.width
        val h = photo.height
        val px = IntArray(w * h)
        photo.getPixels(px, 0, w, 0, 0, w, h)
        mask.rewind()
        check(mask.remaining() >= w * h) { "mask ${mask.remaining()} for ${w}x$h" }

        // crisp but anti-aliased edge: faint, uncertain areas are dropped so they never show as smudges
        val alpha = IntArray(w * h)
        var total = 0L
        for (i in alpha.indices) {
            val t = ((mask.get() - 0.45f) / 0.3f).coerceIn(0f, 1f)
            alpha[i] = (t * t * (3 - 2 * t) * 255).toInt()
            total += alpha[i]
        }
        val coverage = total / 255f / (w * h)
        if (coverage < 0.015f || coverage > 0.75f) return false

        val fg = IntArray(w * h) { (px[it] and 0x00ffffff) or (alpha[it] shl 24) }
        val hole = dilate(alpha, w, h, max(4, max(w, h) / 110))
        val bg = fill(px, hole, w, h)

        dir.mkdirs()
        dir.listFiles()?.forEach { it.delete() }   // one wallpaper is cached at a time
        save(bg, w, h, File(dir, "$key.bg"), Bitmap.CompressFormat.JPEG)
        save(fg, w, h, File(dir, "$key.fg"), Bitmap.CompressFormat.PNG)
        return true
    }

    private fun dilate(alpha: IntArray, w: Int, h: Int, r: Int): BooleanArray {
        val row = BooleanArray(w * h)
        for (y in 0 until h) {
            var last = -10000
            for (x in 0 until w) { if (alpha[y * w + x] > 20) last = x; if (x - last <= r) row[y * w + x] = true }
            last = 10000
            for (x in w - 1 downTo 0) { if (alpha[y * w + x] > 20) last = x; if (last - x <= r) row[y * w + x] = true }
        }
        val out = BooleanArray(w * h)
        for (x in 0 until w) {
            var last = -10000
            for (y in 0 until h) { if (row[y * w + x]) last = y; if (y - last <= r) out[y * w + x] = true }
            last = 10000
            for (y in h - 1 downTo 0) { if (row[y * w + x]) last = y; if (last - y <= r) out[y * w + x] = true }
        }
        return out
    }

    /** Push-pull fill: hole pixels take colour from ever-coarser averages of the pixels around them. */
    private fun fill(px: IntArray, hole: BooleanArray, w: Int, h: Int): IntArray {
        class Level(val w: Int, val h: Int) { val c = Array(3) { FloatArray(w * h) }; val n = FloatArray(w * h) }
        val levels = ArrayList<Level>()
        var cur = Level(w, h)
        for (i in px.indices) if (!hole[i]) {
            cur.c[0][i] = (px[i] shr 16 and 255).toFloat()
            cur.c[1][i] = (px[i] shr 8 and 255).toFloat()
            cur.c[2][i] = (px[i] and 255).toFloat()
            cur.n[i] = 1f
        }
        levels.add(cur)
        while (cur.w > 1 || cur.h > 1) {
            val next = Level((cur.w + 1) / 2, (cur.h + 1) / 2)
            for (y in 0 until cur.h) for (x in 0 until cur.w) {
                val a = y * cur.w + x
                if (cur.n[a] == 0f) continue
                val b = (y / 2) * next.w + x / 2
                for (k in 0..2) next.c[k][b] += cur.c[k][a] * cur.n[a]
                next.n[b] += cur.n[a]
            }
            for (i in next.n.indices) if (next.n[i] > 0f) {
                for (k in 0..2) next.c[k][i] /= next.n[i]
                next.n[i] = 1f
            }
            levels.add(next)
            cur = next
        }
        for (l in levels.size - 2 downTo 0) {
            val fine = levels[l]
            val coarse = levels[l + 1]
            for (y in 0 until fine.h) for (x in 0 until fine.w) {
                val i = y * fine.w + x
                if (fine.n[i] > 0f) continue
                val cx = ((x - 0.5f) / 2f).coerceIn(0f, coarse.w - 1f)
                val cy = ((y - 0.5f) / 2f).coerceIn(0f, coarse.h - 1f)
                val x0 = cx.toInt(); val y0 = cy.toInt()
                val x1 = min(x0 + 1, coarse.w - 1); val y1 = min(y0 + 1, coarse.h - 1)
                val fx = cx - x0; val fy = cy - y0
                for (k in 0..2) {
                    val c = coarse.c[k]
                    fine.c[k][i] = (c[y0 * coarse.w + x0] * (1 - fx) + c[y0 * coarse.w + x1] * fx) * (1 - fy) +
                            (c[y1 * coarse.w + x0] * (1 - fx) + c[y1 * coarse.w + x1] * fx) * fy
                }
            }
        }
        val base = levels[0]
        return IntArray(w * h) {
            if (!hole[it]) px[it]
            else -0x1000000 or (base.c[0][it].toInt() shl 16) or (base.c[1][it].toInt() shl 8) or base.c[2][it].toInt()
        }
    }

    private fun save(px: IntArray, w: Int, h: Int, file: File, format: Bitmap.CompressFormat) {
        val tmp = File(file.path + ".tmp")
        val bitmap = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        tmp.outputStream().use { bitmap.compress(format, 92, it) }
        tmp.renameTo(file)
        bitmap.recycle()
    }

    private fun deliver(key: String, token: Int) {
        fun url(ext: String, type: String) =
            "data:image/$type;base64," + Base64.encodeToString(File(dir, "$key.$ext").readBytes(), Base64.NO_WRAP)
        val code = "window.auraSpatial&&auraSpatial($token,'${url("bg", "jpeg")}','${url("fg", "png")}')"
        activity.runOnUiThread { js(code) }
    }

    private fun fail(token: Int, message: String) {
        activity.runOnUiThread {
            Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
            js("window.auraSpatialFail&&auraSpatialFail($token)")
        }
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
        val recentre = 1 - exp(-dt / 4f)      // follows how you are holding it
        baseX += (gx - baseX) * recentre
        baseY += (gy - baseY) * recentre
        val smooth = 1 - exp(-dt / 0.09f)
        val oldX = tiltX
        val oldY = tiltY
        tiltX += (((baseX - gx) / 0.3f).coerceIn(-1f, 1f) - tiltX) * smooth
        tiltY += (((gy - baseY) / 0.3f).coerceIn(-1f, 1f) - tiltY) * smooth
        if (Math.abs(tiltX - oldX) + Math.abs(tiltY - oldY) > 0.001f) js("window.auraTilt&&auraTilt($tiltX,$tiltY)")
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
}
