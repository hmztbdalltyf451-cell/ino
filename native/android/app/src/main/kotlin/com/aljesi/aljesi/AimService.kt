package com.aljesi.aljesi

import android.app.*
import android.content.Intent
import android.graphics.Point
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.*
import rikka.shizuku.Shizuku
import java.lang.reflect.Method
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class AimService : Service() {
    companion object {
        @Volatile var resultCode = 0
        @Volatile var resultData: Intent? = null
        @Volatile var enabled = false
        @Volatile var espOn = true
        @Volatile var head: Point? = null
        val boxes = CopyOnWriteArrayList<Rect>()
        const val SCALE = 4
    }

    private var proj: MediaProjection? = null
    private var display: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var bg: HandlerThread? = null
    private var h: Handler? = null
    private var lastTap = 0L
    private val worker = Executors.newSingleThreadExecutor()
    private var newProcess: Method? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        newProcess = try {
            Shizuku::class.java.getDeclaredMethod(
                "newProcess",
                Array<String>::class.java, Array<String>::class.java, String::class.java
            ).apply { isAccessible = true }
        } catch (e: Throwable) { null }

        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(
            NotificationChannel("aljesi", "ALJESI", NotificationManager.IMPORTANCE_LOW))
        startForeground(11, Notification.Builder(this, "aljesi").setContentTitle("𝑨𝑳𝑱𝑬𝑺𝑰")
            .setContentText("المحرك يعمل").setSmallIcon(android.R.drawable.ic_menu_compass).build())
        boot()
    }

    private fun boot() {
        val data = resultData ?: return
        proj = getSystemService(MediaProjectionManager::class.java).getMediaProjection(resultCode, data) ?: return
        val m = resources.displayMetrics
        val w = m.widthPixels / SCALE
        val hh = m.heightPixels / SCALE
        bg = HandlerThread("grab").also { it.start() }
        h = Handler(bg!!.looper)
        reader = ImageReader.newInstance(w, hh, android.graphics.PixelFormat.RGBA_8888, 2)
        reader!!.setOnImageAvailableListener({ r -> r.acquireLatestImage()?.use { onFrame(it) } }, h)
        display = proj!!.createVirtualDisplay("aljesi", w, hh, m.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, h)
    }

    private fun onFrame(img: Image) {
        val w = img.width; val hh = img.height
        val pl = img.planes[0]
        val rowW = pl.rowStride / 4
        val data = IntArray(rowW * hh)
        pl.buffer.rewind()
        pl.buffer.asIntBuffer().get(data)

        val cols = HashMap<Int, IntArray>()
        for (y in 0 until hh step 2) {
            val row = y * rowW
            for (x in 0 until w step 2) {
                val p = data[row + x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                if (b > 140 && r > 90 && b > r && g < 110 && b - g > 45) {
                    val a = cols[x]
                    if (a == null) cols[x] = intArrayOf(y, y)
                    else { if (y < a[0]) a[0] = y; if (y > a[1]) a[1] = y }
                }
            }
        }
        if (cols.isEmpty()) { boxes.clear(); head = null; return }

        val xs = cols.keys.sorted()
        val found = ArrayList<Rect>()
        var s = -1; var last = -2; var mn = 999999; var mx = 0
        for (x in xs) {
            val c = cols[x]!!
            if (x - last > 4) {
                if (s >= 0 && last - s >= 2) found.add(Rect(s, mn, last, mx))
                s = x; mn = c[0]; mx = c[1]
            } else { if (c[0] < mn) mn = c[0]; if (c[1] > mx) mx = c[1] }
            last = x
        }
        if (s >= 0 && last - s >= 2) found.add(Rect(s, mn, last, mx))

        val out = ArrayList<Rect>()
        for (r in found) {
            val hgt = r.bottom - r.top
            if (hgt < 6 || hgt > hh * 0.7) continue
            out.add(Rect(r.left * SCALE, r.top * SCALE, r.right * SCALE, r.bottom * SCALE))
        }
        boxes.clear(); boxes.addAll(out)

        val cx = w / 2
        var best: Rect? = null
        var bd = Int.MAX_VALUE
        for (r in found) {
            if (r.left < w * 0.08 || r.right > w * 0.92) continue
            val d = Math.abs((r.left + r.right) / 2 - cx)
            if (d < bd) { bd = d; best = r }
        }
        if (best == null) { head = null; return }

        head = Point(((best.left + best.right) / 2) * SCALE, (best.top - 2) * SCALE)
        if (enabled && bd < w * 0.30) {
            val now = System.currentTimeMillis()
            if (now - lastTap > 260) { lastTap = now; head?.let { tap(it.x, it.y) } }
        }
    }

    private fun tap(x: Int, y: Int) {
        worker.execute {
            try {
                if (!Shizuku.pingBinder()) return@execute
                val cmd = arrayOf("input", "tap", x.toString(), y.toString())
                val p = newProcess?.invoke(null, cmd, null, null) as? java.lang.Process
                if (p != null) { p.waitFor(); return@execute }
                val c = Class.forName("rikka.shizuku.ShizukuRemoteProcess").getDeclaredConstructor(
                    IBinder::class.java, Array<String>::class.java, Array<String>::class.java, String::class.java
                )
                c.isAccessible = true
                (c.newInstance(Shizuku.getBinder(), cmd, null, null) as? java.lang.Process)?.waitFor()
            } catch (e: Throwable) {}
        }
    }

    override fun onDestroy() {
        try { display?.release() } catch (e: Throwable) {}
        try { reader?.close() } catch (e: Throwable) {}
        try { proj?.stop() } catch (e: Throwable) {}
        worker.shutdownNow()
        bg?.quitSafely()
        super.onDestroy()
    }
}
