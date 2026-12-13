package com.aljesi.aljesi

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import rikka.shizuku.Shizuku
import java.util.Arrays
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class OverlayService : Service() {

    companion object {
        @Volatile var live = false
        private const val AIM_GAIN = 1.7f
        private const val SNAP_CAP = 240f
        private const val COOLDOWN = 320L

        // Shizuku.newProcess is private in API 13.x -> reach it via reflection.
        private val newProcess by lazy {
            try {
                Shizuku::class.java.getDeclaredMethod(
                    "newProcess",
                    Array<String>::class.java,
                    Array<String>::class.java,
                    String::class.java
                ).apply { isAccessible = true }
            } catch (_: Throwable) { null }
        }
    }

    private fun sh(cmd: String): Process? = try {
        newProcess?.invoke(null, arrayOf("sh", "-c", cmd), null, null) as? Process
    } catch (_: Throwable) { null }

    private val ui = Handler(Looper.getMainLooper())
    private val shell = Executors.newSingleThreadExecutor()
    private val aimExec = Executors.newSingleThreadExecutor()
    private val vision = Executors.newSingleThreadExecutor()
    private lateinit var wm: WindowManager

    private var panel: View? = null
    private var bubble: View? = null
    private var cross: View? = null
    private var detect: View? = null
    private var recoilProc: Process? = null

    private var aimOn = false
    private var detectOn = false

    private val red = 0xFFFF1E1E.toInt()
    private val purple = 0xFFB14CFF.toInt()

    private var projection: MediaProjection? = null
    private var vDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    @Volatile private var busy = false
    private var capW = 0
    private var capH = 0
    private var luma = IntArray(0)
    private var raw = ByteArray(0)
    private var mask = ByteArray(0)
    private var second = ByteArray(0)
    private var sums = IntArray(0)
    private var stack = IntArray(0)
    private var tracks = ArrayList<Track>()
    private var lastFrameAt = 0L
    private var lastSnapAt = 0L
    private var flashBase = -1f

    private class Box(val cx: Float, val top: Float, val w: Float, val h: Float, val score: Float)
    private class Track(var cx: Float, var top: Float, var w: Float, var h: Float, var hits: Int, var miss: Int)

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(1, buildNotification())
        showPanel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.let { startCapture(it) }
        return START_STICKY
    }

    override fun onDestroy() {
        live = false
        stopRecoil()
        teardownCapture()
        listOf(panel, bubble, cross, detect).forEach { remove(it) }
        panel = null; bubble = null; cross = null; detect = null
        shell.shutdownNow(); aimExec.shutdownNow(); vision.shutdownNow()
        super.onDestroy()
    }

    // ---------- notification ----------

    private fun buildNotification() = android.app.Notification.Builder(this, channel())
        .setContentTitle("ALJESI")
        .setContentText("اللوحة شغالة")
        .setSmallIcon(R.mipmap.ic_launcher)
        .setOngoing(true)
        .build()

    private fun channel(): String {
        val id = "aljesi"
        if (Build.VERSION.SDK_INT >= 26) {
            val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(NotificationChannel(id, "ALJESI", NotificationManager.IMPORTANCE_LOW))
        }
        return id
    }

    // ---------- window helpers ----------

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun params(w: Int, h: Int, touch: Boolean) =
        WindowManager.LayoutParams(
            w, h,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                (if (touch) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }

    private fun add(v: View, lp: WindowManager.LayoutParams) {
        try { wm.addView(v, lp) } catch (_: Throwable) {}
    }

    private fun remove(v: View?) {
        if (v == null) return
        try { if (v.isAttachedToWindow) wm.removeView(v) } catch (_: Throwable) {}
    }

    // ---------- panel ----------

    private fun showPanel() {
        remove(bubble); bubble = null
        if (panel != null) return

        val root = FrameLayout(this)

        val bg = ImageView(this)
        loadBackground()?.let {
            bg.setImageBitmap(it)
            bg.scaleType = ImageView.ScaleType.CENTER_CROP
            bg.alpha = 0.5f
        }
        root.addView(bg, FrameLayout.LayoutParams(-1, -1))

        val scrim = View(this)
        scrim.background = GradientDrawable(
            GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(0xF2000000.toInt(), 0xB3000000.toInt(), 0xE6000000.toInt())
        )
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))

        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(12), dp(10), dp(12), dp(12))
        card.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor(0xCC0A0A0A.toInt())
            setStroke(dp(1), 0x66FF1E1E.toInt())
        }

        val head = LinearLayout(this)
        head.orientation = LinearLayout.HORIZONTAL
        head.gravity = Gravity.CENTER_VERTICAL
        head.setPadding(dp(4), dp(2), dp(4), dp(8))
        head.addView(TextView(this).apply {
            text = "💀 ALJESI"
            setTextColor(red)
            textSize = 15f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(TextView(this).apply {
            text = "⠿"
            setTextColor(Color.parseColor("#66FFFFFF"))
            textSize = 16f
        })
        card.addView(head)

        card.addView(button("هيدشوت 99% 💀🔥") { toggleAim() })
        card.addView(button("كشف 🔍") { toggleDetect() })
        card.addView(button("تصغير ♻") { minimize() })
        card.addView(button("اغلاق اللوحة ❌") { stopSelf() })

        root.addView(card, FrameLayout.LayoutParams(-1, -2).apply {
            setMargins(dp(8), dp(8), dp(8), dp(8))
        })

        val lp = params(dp(230), -2, true).apply { x = dp(24); y = dp(140) }
        drag(head, lp) { wm.updateViewLayout(root, lp) }
        drag(bg, lp) { wm.updateViewLayout(root, lp) }

        panel = root
        add(root, lp)
    }

    private fun button(label: String, onTap: () -> Unit): TextView {
        val b = TextView(this)
        b.text = label
        b.gravity = Gravity.CENTER
        b.setTextColor(Color.WHITE)
        b.textSize = 14f
        b.setPadding(dp(6), dp(11), dp(6), dp(11))
        b.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(0x33FFFFFF)
            setStroke(dp(1), 0x55FF1E1E.toInt())
        }
        val p = LinearLayout.LayoutParams(-1, -2)
        p.setMargins(0, dp(5), 0, 0)
        b.layoutParams = p
        b.setOnClickListener { onTap() }
        return b
    }

    private fun drag(handle: View, lp: WindowManager.LayoutParams, apply: () -> Unit) {
        var dx = 0; var dy = 0; var sx = 0; var sy = 0
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dx = e.rawX.toInt(); dy = e.rawY.toInt(); sx = lp.x; sy = lp.y; true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = sx + (e.rawX.toInt() - dx)
                    lp.y = sy + (e.rawY.toInt() - dy)
                    apply()
                    true
                }
                else -> false
            }
        }
    }

    // ---------- minimize ----------

    private fun minimize() {
        remove(panel); panel = null

        val b = TextView(this)
        b.text = "💀"
        b.gravity = Gravity.CENTER
        b.textSize = 22f
        b.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xE6000000.toInt())
            setStroke(dp(2), red)
        }

        val lp = params(dp(54), dp(54), true).apply { x = dp(20); y = dp(200) }
        drag(b, lp) { wm.updateViewLayout(b, lp) }
        b.setOnClickListener {
            remove(b); bubble = null
            showPanel()
        }

        bubble = b
        add(b, lp)
    }

    // ---------- toggles ----------

    private fun toggleAim() {
        aimOn = !aimOn
        if (aimOn) {
            if (cross == null) {
                cross = CrossView(this)
                add(cross!!, params(-1, -1, false))
            }
            startRecoil()
        } else {
            remove(cross); cross = null
            stopRecoil()
        }
    }

    private fun toggleDetect() {
        detectOn = !detectOn
        if (detectOn) {
            if (detect == null) {
                detect = DetectView(this)
                add(detect!!, params(-1, -1, false))
            }
        } else {
            remove(detect); detect = null
        }
    }

    // ---------- recoil (persistent shell loop) ----------

    private fun startRecoil() {
        stopRecoil()
        val dm = resources.displayMetrics
        val x = (dm.widthPixels * 0.75f).toInt()
        val y = (dm.heightPixels * 0.50f).toInt()
        shell.execute {
            try {
                recoilProc = sh("while true; do input swipe $x $y $x ${y - 12} 70; sleep 0.17; done")
                recoilProc?.waitFor()
            } catch (_: Throwable) {}
        }
    }

    private fun stopRecoil() {
        try { recoilProc?.destroy() } catch (_: Throwable) {}
        recoilProc = null
    }

    // ---------- capture ----------

    private fun startCapture(intent: Intent) {
        if (projection != null) return
        val code = intent.getIntExtra("code", 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra("data", Intent::class.java)
        else @Suppress("DEPRECATION") intent.getParcelableExtra("data")
        if (code == 0 || data == null) return

        val mgr = getSystemService(MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = try { mgr.getMediaProjection(code, data) } catch (_: Throwable) { null } ?: return
        projection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { teardownCapture() }
        }, ui)

        val dm = resources.displayMetrics
        capW = (dm.widthPixels / 3) and 0xFFFE
        capH = (dm.heightPixels / 3) and 0xFFFE
        luma = IntArray(capW * capH)
        mask = ByteArray(capW * capH)
        second = ByteArray(capW * capH)
        sums = IntArray((capW / 8 + 1) * (capH / 8 + 1))
        stack = IntArray(capW * capH / 2)

        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        reader?.setOnImageAvailableListener({ r -> onFrame(r) }, ui)
        vDisplay = projection?.createVirtualDisplay(
            "aljesi", capW, capH, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, ui
        )
    }

    private fun teardownCapture() {
        try { reader?.setOnImageAvailableListener(null, null) } catch (_: Throwable) {}
        try { vDisplay?.release() } catch (_: Throwable) {}
        try { reader?.close() } catch (_: Throwable) {}
        try { projection?.stop() } catch (_: Throwable) {}
        vDisplay = null; reader = null; projection = null
        tracks.clear()
        ui.post { (detect as? DetectView)?.rects = emptyList(); (detect as? DetectView)?.invalidate() }
    }

    private fun onFrame(r: ImageReader) {
        val img: Image = try { r.acquireLatestImage() } catch (_: Throwable) { null } ?: return
        val now = System.currentTimeMillis()
        if (busy || now - lastFrameAt < 78) { img.close(); return }
        lastFrameAt = now
        busy = true
        try {
            readLuma(img)
        } catch (_: Throwable) {
            img.close(); busy = false; return
        }
        img.close()
        vision.execute {
            try { analyze(now) } catch (_: Throwable) {} finally { busy = false }
        }
    }

    private fun readLuma(img: Image) {
        val plane = img.planes[0]
        val buf = plane.buffer
        val stride = plane.rowStride
        val pix = plane.pixelStride
        val w = img.width
        val h = img.height
        if (w <= 0 || h <= 0) return
        val need = stride * h
        if (raw.size < need) raw = ByteArray(need)
        buf.rewind()
        buf.get(raw, 0, min(need, buf.remaining()))
        if (luma.size < w * h) luma = IntArray(w * h)
        for (y in 0 until h) {
            val src = y * stride
            val dst = y * w
            for (x in 0 until w) {
                val i = src + x * pix
                val r = raw[i].toInt() and 255
                val g = raw[i + 1].toInt() and 255
                val b = raw[i + 2].toInt() and 255
                luma[dst + x] = (r * 77 + g * 151 + b * 28) shr 8
            }
        }
    }

    // ---------- vision ----------

    private fun analyze(now: Long) {
        val w = capW
        val h = capH
        if (w < 64 || h < 64 || luma.size < w * h) return

        val dm = resources.displayMetrics
        val fx = dm.widthPixels / w.toFloat()
        val fy = dm.heightPixels / h.toFloat()

        // --- muzzle flash band ---
        val by0 = (h * 0.58f).toInt(); val by1 = (h * 0.90f).toInt()
        val bx0 = (w * 0.30f).toInt(); val bx1 = (w * 0.70f).toInt()
        var band = 0L; var bn = 0
        var yy = by0
        while (yy < by1) {
            val base = yy * w
            var xx = bx0
            while (xx < bx1) { band += luma[base + xx]; bn++; xx += 2 }
            yy += 2
        }
        if (bn == 0) return
        val bandMean = band.toFloat() / bn
        if (flashBase < 0f) flashBase = bandMean
        val fired = bandMean > flashBase + 22f && now - lastSnapAt > COOLDOWN
        flashBase = if (fired) flashBase * 0.6f + bandMean * 0.4f
        else flashBase * 0.90f + bandMean * 0.10f

        // --- ROI ---
        val top = (h * 0.24f).toInt(); val bot = (h * 0.96f).toInt()
        val lf = (w * 0.03f).toInt(); val rt = (w * 0.97f).toInt()
        val cell = 8
        val gw = w / cell + 1
        val gh = h / cell + 1
        if (sums.size < gw * gh) sums = IntArray(gw * gh)
        Arrays.fill(sums, 0, gw * gh, 0)
        for (y in top until bot) {
            val base = y * w
            val gy = (y / cell) * gw
            for (x in lf until rt) sums[gy + x / cell] += luma[base + x]
        }

        // --- edges + local contrast ---
        Arrays.fill(mask, 0)
        var contrast = 0L
        var hits = 0
        for (y in top + 2 until bot - 2) {
            val base = y * w
            val gy = (y / cell) * gw
            for (x in lf + 2 until rt - 2) {
                val i = base + x
                val l = luma[i]
                if (l < 22 || l > 236) continue
                val mean = sums[gy + x / cell] / (cell * cell)
                val c = l - mean
                if (c > -26 && c < 26) continue
                val gx = (luma[i - w + 1] + 2 * luma[i + 1] + luma[i + w + 1]) -
                         (luma[i - w - 1] + 2 * luma[i - 1] + luma[i + w - 1])
                val gyv = (luma[i + w - 1] + 2 * luma[i + w] + luma[i + w + 1]) -
                          (luma[i - w - 1] + 2 * luma[i - w] + luma[i - w + 1])
                if (abs(gx) + abs(gyv) < 96) continue
                mask[i] = 1
                contrast += abs(c).toLong()
                hits++
            }
        }
        if (hits < 240) { publish(emptyList()); return }
        val contrastAvg = contrast.toFloat() / hits

        // --- vertical run filter ---
        Arrays.fill(second, 0)
        for (y in top + 3 until bot - 3) {
            val base = y * w
            for (x in lf + 3 until rt - 3) {
                val i = base + x
                if (mask[i].toInt() == 0) continue
                var c = 0
                if (mask[i - 2 * w].toInt() != 0) c++
                if (mask[i - w].toInt() != 0) c++
                if (mask[i + w].toInt() != 0) c++
                if (mask[i + 2 * w].toInt() != 0) c++
                if (mask[i - 1].toInt() != 0) c++
                if (mask[i + 1].toInt() != 0) c++
                if (c >= 3) second[i] = 1
            }
        }

        // --- connected components ---
        val minW = max(4, (w * 0.012f).toInt())
        val maxW = (w * 0.20f).toInt()
        val minH = (h * 0.022f).toInt()
        val maxH = (h * 0.34f).toInt()
        val boxes = ArrayList<Box>(8)

        for (y in top until bot) {
            val base = y * w
            for (x in lf until rt) {
                val i = base + x
                if (second[i].toInt() == 0) continue
                var sp = 0
                stack[sp++] = i
                second[i] = 0
                var count = 0
                var x0 = x; var x1 = x; var y0 = y; var y1 = y
                while (sp > 0) {
                    val p = stack[--sp]
                    count++
                    val px = p % w
                    val py = p / w
                    if (px < x0) x0 = px
                    if (px > x1) x1 = px
                    if (py < y0) y0 = py
                    if (py > y1) y1 = py
                    if (count > 24000) break
                    if (px > lf) { val q = p - 1; if (second[q].toInt() != 0) { second[q] = 0; stack[sp++] = q } }
                    if (px < rt - 1) { val q = p + 1; if (second[q].toInt() != 0) { second[q] = 0; stack[sp++] = q } }
                    if (py > top) { val q = p - w; if (second[q].toInt() != 0) { second[q] = 0; stack[sp++] = q } }
                    if (py < bot - 1) { val q = p + w; if (second[q].toInt() != 0) { second[q] = 0; stack[sp++] = q } }
                }
                val bw = x1 - x0 + 1
                val bh = y1 - y0 + 1
                if (bw < minW || bw > maxW || bh < minH || bh > maxH) continue
                val ar = bh.toFloat() / bw
                if (ar < 1.05f || ar > 5.5f) continue
                val fill = count.toFloat() / (bw * bh)
                if (fill < 0.24f) continue
                val cx = (x0 + x1) * 0.5f
                val bias = 1f - abs(cx - w * 0.5f) / (w * 0.5f)
                val score = fill * (0.6f + 0.4f * bias) * min(1f, count / 900f)
                boxes.add(Box(cx, y0.toFloat(), bw.toFloat(), bh.toFloat(), score))
            }
        }
        boxes.sortByDescending { it.score }

        // --- tracking ---
        val used = HashSet<Box>()
        for (t in tracks) {
            var best: Box? = null
            var bestD = Float.MAX_VALUE
            for (b in boxes) {
                if (b in used) continue
                val d = abs(b.cx - t.cx) + abs(b.top - t.top) * 0.4f
                if (d < bestD && d < w * 0.16f) { bestD = d; best = b }
            }
            if (best != null) {
                used.add(best)
                t.cx = t.cx * 0.55f + best.cx * 0.45f
                t.top = t.top * 0.50f + best.top * 0.50f
                t.w = best.w
                t.h = best.h
                t.hits = min(9, t.hits + 1)
                t.miss = 0
            } else {
                t.miss++
            }
        }
        tracks.removeAll { it.miss > 2 }
        for (b in boxes) {
            if (tracks.size >= 8) break
            if (b.score > 0.30f && b !in used) tracks.add(Track(b.cx, b.top, b.w, b.h, 1, 0))
        }

        val stable = tracks.filter { it.hits >= 2 }
        val rects = ArrayList<RectF>(stable.size)
        for (t in stable) {
            rects.add(RectF(
                (t.cx - t.w * 0.5f) * fx,
                (t.top - t.h * 1.05f) * fy,
                (t.cx + t.w * 0.5f) * fx,
                (t.top + t.h) * fy + t.h * fy * 0.08f
            ))
        }
        publish(rects)

        if (!aimOn || !fired || stable.isEmpty()) return
        if (contrastAvg < 20f) return

        val cx = w * 0.5f
        val cy = h * 0.42f
        var target: Track? = null
        var td = w * 0.60f
        for (t in stable) {
            val hx = t.cx
            val hy = t.top - t.h * 1.05f
            val d = hypot(hx - cx, hy - cy)
            if (d < td) { td = d; target = t }
        }
        val t = target ?: return
        lastSnapAt = now

        var dx = (t.cx * fx - dm.widthPixels * 0.5f) * AIM_GAIN
        var dy = ((t.top - t.h * 1.05f) * fy - dm.heightPixels * 0.42f) * AIM_GAIN
        val len = hypot(dx, dy)
        if (len > SNAP_CAP) { dx = dx / len * SNAP_CAP; dy = dy / len * SNAP_CAP }
        if (hypot(dx, dy) > 6f) inject(dx, dy)
    }

    private fun publish(rects: List<RectF>) {
        ui.post {
            val d = detect as? DetectView ?: return@post
            d.rects = rects
            d.invalidate()
        }
    }

    private fun inject(dx: Float, dy: Float) {
        val dm = resources.displayMetrics
        val ax = (dm.widthPixels * 0.78f).toInt()
        val ay = (dm.heightPixels * 0.45f).toInt()
        val ex = (ax + dx).toInt().coerceIn(8, dm.widthPixels - 8)
        val ey = (ay + dy).toInt().coerceIn(8, dm.heightPixels - 8)
        aimExec.execute {
            try {
                sh("input swipe $ax $ay $ex $ey 70")?.waitFor()
            } catch (_: Throwable) {}
        }
    }

    // ---------- views ----------

    private fun loadBackground() = try {
        assets.open("flutter_assets/assets/jesi.jpg").use { BitmapFactory.decodeStream(it) }
    } catch (_: Throwable) { null }

    private inner class CrossView(c: Context) : View(c) {
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = red; style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat()
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red }
        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height * 0.42f
            canvas.drawCircle(cx, cy, dp(16).toFloat(), ring)
            canvas.drawCircle(cx, cy, dp(3).toFloat(), dot)
        }
    }

    private inner class DetectView(c: Context) : View(c) {
        @Volatile var rects: List<RectF> = emptyList()
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = purple; style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat()
        }
        private val feet = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = purple; style = Paint.Style.FILL
        }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x33B14CFF; style = Paint.Style.FILL
        }
        override fun onDraw(canvas: Canvas) {
            val r = rects
            for (b in r) {
                canvas.drawRoundRect(b, dp(4).toFloat(), dp(4).toFloat(), glow)
                canvas.drawRoundRect(b, dp(4).toFloat(), dp(4).toFloat(), line)
                val bar = RectF(b.left, b.bottom - dp(5), b.right, b.bottom)
                canvas.drawRect(bar, feet)
                canvas.drawCircle(b.centerX(), b.top, dp(2).toFloat(), feet)
            }
        }
    }
}
