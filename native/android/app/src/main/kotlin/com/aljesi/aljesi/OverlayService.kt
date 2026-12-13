package com.aljesi.aljesi

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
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
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import rikka.shizuku.Shizuku
import java.io.BufferedWriter
import java.io.OutputStreamWriter
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class OverlayService : Service() {

    companion object {
        @Volatile var live = false
        private const val PANEL_W = 196
        private const val BANNER_H = 52
    }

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

    private val ui = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager

    private var panel: View? = null
    private var bubble: View? = null
    private var cross: View? = null
    private var detect: View? = null
    private var marquee: View? = null
    private var countTv: TextView? = null

    private var aimOn = false
    private var detectOn = false
    private var recoilOn = false

    private val red = 0xFFFF1E1E.toInt()
    private val purple = 0xFFB14CFF.toInt()

    // ---- capture ----
    private var projection: MediaProjection? = null
    private var vDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var grabThread: HandlerThread? = null
    private var grab: Handler? = null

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
    @Volatile private var aimPending = false

    // ---- shell ----
    private val shellLock = Any()
    private var shellProc: Process? = null
    private var shellIn: BufferedWriter? = null

    private class Box(val cx: Float, val top: Float, val w: Float, val h: Float, val score: Float)
    private class Track(var cx: Float, var top: Float, var w: Float, var h: Float, var hits: Int, var miss: Int)

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        Config.load(this)
        startForeground(1, buildNotification())
        showPanel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.let { startCapture(it) }
        return START_STICKY
    }

    override fun onDestroy() {
        live = false
        ui.removeCallbacks(recoilTask)
        teardownCapture()
        closeShell()
        listOf(panel, bubble, cross, detect, marquee).forEach { remove(it) }
        panel = null; bubble = null; cross = null; detect = null; marquee = null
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

    // ---------- helpers ----------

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
        if (panel != null) return
        remove(bubble); bubble = null

        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(9), dp(7), dp(9), dp(9))
        card.background = GradientDrawable().apply {
            cornerRadius = dp(16).toFloat()
            setColor(0xF209090B.toInt())
            setStroke(dp(1), 0x55FF1E1E)
        }

        // شريط النص المتحرك
        val mq = Marquee(this)
        marquee = mq
        card.addView(mq, LinearLayout.LayoutParams(-1, dp(17)))

        // بانر بارتفاع ثابت (هذا اللي كان يفجّر مقاس اللوحة)
        val head = FrameLayout(this)
        val bg = ImageView(this)
        loadBackground()?.let { bg.setImageBitmap(it) }
        bg.scaleType = ImageView.ScaleType.CENTER_CROP
        bg.alpha = 0.55f
        bg.clipToOutline = true
        bg.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) =
                o.setRoundRect(0, 0, v.width, v.height, dp(11).toFloat())
        }
        head.addView(bg, FrameLayout.LayoutParams(-1, -1))

        val scrim = View(this)
        scrim.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(0xE6000000.toInt(), 0x66000000)
        )
        head.addView(scrim, FrameLayout.LayoutParams(-1, -1))

        head.addView(TextView(this).apply {
            text = "ALJESI"
            setTextColor(red)
            textSize = 14f
            letterSpacing = 0.18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(7), 0, 0, dp(5))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))

        head.addView(TextView(this).apply {
            text = "⠿"
            setTextColor(Color.parseColor("#77FFFFFF"))
            textSize = 15f
            setPadding(0, 0, dp(7), dp(3))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END))

        card.addView(head, LinearLayout.LayoutParams(-1, dp(BANNER_H)).apply {
            setMargins(0, dp(3), 0, dp(6))
        })

        card.addView(SwitchRow("هيدشوت 💀") { setAim(it) })
        card.addView(SwitchRow("كشف 🔍") { setDetect(it) })

        val crow = LinearLayout(this)
        crow.orientation = LinearLayout.HORIZONTAL
        crow.gravity = Gravity.CENTER_VERTICAL
        crow.setPadding(dp(8), dp(4), dp(8), 0)
        crow.addView(TextView(this).apply {
            text = "أهداف"
            setTextColor(0xFFAAAAAA.toInt())
            textSize = 11f
        })
        countTv = TextView(this).apply {
            text = "0"
            setTextColor(purple)
            textSize = 11f
            setPadding(dp(6), 0, 0, 0)
        }
        crow.addView(countTv)
        card.addView(crow)

        card.addView(SwitchRow("ارتداد 🎯") { setRecoil(it) })

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        val mini = button("تصغير") { minimize() }
        val close = button("إغلاق") { stopSelf() }
        row.addView(mini, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(6), dp(3), 0) })
        row.addView(close, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(3), dp(6), 0, 0) })
        card.addView(row)

        val lp = params(dp(PANEL_W), -2, true).apply { x = dp(20); y = dp(130) }
        dragOrTap(head, lp) {}
        dragOrTap(mq, lp) {}

        panel = card
        add(card, lp)
    }

    private fun button(label: String, onTap: () -> Unit): TextView {
        val b = TextView(this)
        b.text = label
        b.gravity = Gravity.CENTER
        b.setTextColor(Color.WHITE)
        b.textSize = 12f
        b.setPadding(dp(4), dp(9), dp(4), dp(9))
        b.background = GradientDrawable().apply {
            cornerRadius = dp(10).toFloat()
            setColor(0x2AFFFFFF)
            setStroke(dp(1), 0x44FF1E1E)
        }
        b.setOnClickListener { onTap() }
        return b
    }

    private inner class SwitchRow(label: String, private val onChange: (Boolean) -> Unit) : LinearLayout(this@OverlayService) {
        private var on = false
        private val pill = TextView(this@OverlayService)

        init {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(7), dp(6), dp(7))
            background = GradientDrawable().apply {
                cornerRadius = dp(10).toFloat()
                setColor(0x1AFFFFFF)
                setStroke(dp(1), 0x33FF1E1E)
            }
            addView(TextView(this@OverlayService).apply {
                text = label
                setTextColor(0xFFEDEDED.toInt())
                textSize = 13f
            }, LayoutParams(0, -2, 1f))
            pill.text = "OFF"
            pill.textSize = 10f
            pill.gravity = Gravity.CENTER
            pill.setPadding(dp(8), dp(3), dp(8), dp(3))
            addView(pill, LayoutParams(-2, -2))
            paint(false)
            setOnClickListener { set(!on, true) }
            layoutParams = LayoutParams(-1, -2).apply { setMargins(0, dp(4), 0, 0) }
        }

        private fun paint(v: Boolean) {
            pill.text = if (v) "ON" else "OFF"
            pill.setTextColor(if (v) Color.WHITE else 0xFFAAAAAA.toInt())
            pill.background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(if (v) red else 0x33FFFFFF)
            }
        }

        fun set(v: Boolean, notify: Boolean) {
            on = v
            paint(v)
            if (notify) onChange(v)
        }
    }

    private fun dragOrTap(handle: View, lp: WindowManager.LayoutParams, onTap: () -> Unit) {
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false; true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (e.rawX - downX).toInt()
                    val dy = (e.rawY - downY).toInt()
                    if (!moved && (abs(dx) > dp(6) || abs(dy) > dp(6))) moved = true
                    if (moved) {
                        lp.x = startX + dx
                        lp.y = startY + dy
                        try { wm.updateViewLayout(handle.parent as View ?: handle, lp) } catch (_: Throwable) {}
                    }
                    true
                }
                MotionEvent.ACTION_UP -> { if (!moved) onTap(); true }
                else -> false
            }
        }
    }

    // ---------- minimize ----------

    private fun minimize() {
        if (panel == null) return
        remove(panel); panel = null

        val b = TextView(this)
        b.text = "💀"
        b.gravity = Gravity.CENTER
        b.textSize = 20f
        b.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0xF2000000.toInt())
            setStroke(dp(2), red)
        }

        val lp = params(dp(50), dp(50), true).apply { x = dp(18); y = dp(190) }
        dragOrTap(b, lp) {
            ui.post {
                remove(b)
                if (bubble === b) bubble = null
                showPanel()
            }
        }

        bubble = b
        add(b, lp)
    }

    // ---------- toggles ----------

    private fun setAim(v: Boolean) {
        aimOn = v
        flashBase = -1f
        if (v) {
            if (cross == null) {
                cross = CrossView(this)
                add(cross!!, params(-1, -1, false))
            }
        } else {
            remove(cross); cross = null
        }
    }

    private fun setDetect(v: Boolean) {
        detectOn = v
        if (v) {
            if (detect == null) {
                detect = DetectView(this)
                add(detect!!, params(-1, -1, false))
            }
        } else {
            remove(detect); detect = null
            countTv?.text = "0"
        }
    }

    private fun setRecoil(v: Boolean) {
        recoilOn = v
        ui.removeCallbacks(recoilTask)
        if (v) ui.postDelayed(recoilTask, 150)
    }

    private val recoilTask = object : Runnable {
        override fun run() {
            if (!recoilOn) return
            val dm = resources.displayMetrics
            val x = (dm.widthPixels * Config.fireX).toInt()
            val y = (dm.heightPixels * Config.fireY).toInt()
            send("input swipe $x $y $x ${y + dp(Config.recoilPx)} 60")
            ui.postDelayed(this, 200)
        }
    }

    // ---------- shell (persistent, no process per command) ----------

    private fun closeShell() {
        synchronized(shellLock) {
            try { shellIn?.close() } catch (_: Throwable) {}
            try { shellProc?.destroy() } catch (_: Throwable) {}
            shellIn = null; shellProc = null
        }
    }

    private fun ensureShell(): BufferedWriter? {
        synchronized(shellLock) {
            val alive = shellProc?.let { p -> try { p.exitValue(); false } catch (_: Throwable) { true } } == true
            if (alive) return shellIn
            closeShell()
            val p = try { newProcess?.invoke(null, arrayOf("sh"), null, null) as? Process } catch (_: Throwable) { null } ?: return null
            val w = BufferedWriter(OutputStreamWriter(p.outputStream))
            shellProc = p
            shellIn = w
            Thread {
                try { p.inputStream.bufferedReader().forEachLine { } } catch (_: Throwable) {}
            }.apply { isDaemon = true }.start()
            return w
        }
    }

    private fun send(cmd: String) {
        try {
            val w = ensureShell() ?: return
            synchronized(shellLock) { w.write(cmd); w.newLine(); w.flush() }
        } catch (_: Throwable) { closeShell() }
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

        // كل المعالجة الثقيلة على ثريد مستقل، مش على الـ UI
        grabThread = HandlerThread("aljesi-grab").also { it.start() }
        grab = Handler(grabThread!!.looper)

        reader = ImageReader.newInstance(capW, capH, PixelFormat.RGBA_8888, 2)
        reader?.setOnImageAvailableListener({ r -> onFrame(r) }, grab)
        vDisplay = projection?.createVirtualDisplay(
            "aljesi", capW, capH, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader!!.surface, null, grab
        )
    }

    private fun teardownCapture() {
        try { reader?.setOnImageAvailableListener(null, null) } catch (_: Throwable) {}
        try { vDisplay?.release() } catch (_: Throwable) {}
        try { reader?.close() } catch (_: Throwable) {}
        try { projection?.stop() } catch (_: Throwable) {}
        vDisplay = null; reader = null; projection = null
        grabThread?.quitSafely(); grabThread = null; grab = null
        tracks.clear()
        ui.post {
            (detect as? DetectView)?.let { it.rects = emptyList(); it.invalidate() }
            countTv?.text = "0"
        }
    }

    private fun onFrame(r: ImageReader) {
        val img: Image = try { r.acquireLatestImage() } catch (_: Throwable) { null } ?: return
        val now = System.currentTimeMillis()
        if (now - lastFrameAt < Config.frameMs) { img.close(); return }
        lastFrameAt = now
        try {
            readLuma(img)
            img.close()
            analyze(now)
        } catch (_: Throwable) {
            try { img.close() } catch (_: Throwable) {}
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

        // نافذة وميض الإطلاق
        val by0 = (h * 0.58f).toInt(); val by1 = (h * 0.90f).toInt()
        val bx0 = (w * 0.32f).toInt(); val bx1 = (w * 0.68f).toInt()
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
        val fired = bandMean > flashBase + 20f && now - lastSnapAt > Config.cooldown
        flashBase = if (fired) flashBase * 0.6f + bandMean * 0.4f
        else flashBase * 0.90f + bandMean * 0.10f

        val top = (h * 0.18f).toInt(); val bot = (h * 0.97f).toInt()
        val lf = (w * 0.02f).toInt(); val rt = (w * 0.98f).toInt()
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

        Arrays.fill(mask, 0)
        var contrast = 0L
        var hits = 0
        for (y in top + 2 until bot - 2) {
            val base = y * w
            val gy = (y / cell) * gw
            for (x in lf + 2 until rt - 2) {
                val i = base + x
                val l = luma[i]
                if (l < 20 || l > 238) continue
                val mean = sums[gy + x / cell] / (cell * cell)
                val c = l - mean
                if (c > -20 && c < 20) continue
                val gx = (luma[i - w + 1] + 2 * luma[i + 1] + luma[i + w + 1]) -
                         (luma[i - w - 1] + 2 * luma[i - 1] + luma[i + w - 1])
                val gyv = (luma[i + w - 1] + 2 * luma[i + w] + luma[i + w + 1]) -
                          (luma[i - w - 1] + 2 * luma[i - w] + luma[i - w + 1])
                if (abs(gx) + abs(gyv) < 84) continue
                mask[i] = 1
                contrast += abs(c).toLong()
                hits++
            }
        }
        if (hits < 180) { publish(emptyList()); return }
        val contrastAvg = contrast.toFloat() / hits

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

        val minW = max(3, (w * 0.010f).toInt())
        val maxW = (w * 0.26f).toInt()
        val minH = (h * 0.016f).toInt()
        val maxH = (h * 0.45f).toInt()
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
                if (ar < 0.95f || ar > 6.0f) continue
                val fill = count.toFloat() / (bw * bh)
                if (fill < 0.16f) continue
                val cx = (x0 + x1) * 0.5f
                val bias = 1f - abs(cx - w * 0.5f) / (w * 0.5f)
                val score = fill * (0.6f + 0.4f * bias) * min(1f, count / 900f)
                boxes.add(Box(cx, y0.toFloat(), bw.toFloat(), bh.toFloat(), score))
            }
        }
        boxes.sortByDescending { it.score }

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
            } else t.miss++
        }
        tracks.removeAll { it.miss > 2 }
        for (b in boxes) {
            if (tracks.size >= 8) break
            if (b.score > 0.22f && b !in used) tracks.add(Track(b.cx, b.top, b.w, b.h, 1, 0))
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

        if (!aimOn || !fired || stable.isEmpty() || aimPending) return
        if (contrastAvg < 18f) return

        val cx = w * 0.5f
        val cy = h * 0.42f
        var target: Track? = null
        var td = w * 0.60f
        for (t in stable) {
            val d = hypot(t.cx - cx, (t.top - t.h * 1.05f) - cy)
            if (d < td) { td = d; target = t }
        }
        val t = target ?: return
        lastSnapAt = now

        var dx = (t.cx * fx - dm.widthPixels * 0.5f) * Config.gain
        var dy = ((t.top - t.h * 1.05f) * fy - dm.heightPixels * 0.42f) * Config.gain
        val len = hypot(dx, dy)
        if (len > Config.maxStep) { dx = dx / len * Config.maxStep; dy = dy / len * Config.maxStep }
        if (hypot(dx, dy) < 5f) return
        inject(dx, dy)
    }

    private fun publish(rects: List<RectF>) {
        ui.post {
            (detect as? DetectView)?.let { it.rects = rects; it.invalidate() }
            countTv?.text = rects.size.toString()
        }
    }

    private fun inject(dx: Float, dy: Float) {
        aimPending = true
        ui.postDelayed({ aimPending = false }, 150)
        val dm = resources.displayMetrics
        val ax = (dm.widthPixels * Config.fireX).toInt()
        val ay = (dm.heightPixels * Config.fireY).toInt()
        val ex = (ax + dx).toInt().coerceIn(6, dm.widthPixels - 6)
        val ey = (ay + dy).toInt().coerceIn(6, dm.heightPixels - 6)
        send("input swipe $ax $ay $ex $ey 45")
    }

    // ---------- views ----------

    private fun loadBackground() = try {
        assets.open("flutter_assets/assets/jesi.jpg").use { BitmapFactory.decodeStream(it) }
    } catch (_: Throwable) { null }

    private inner class Marquee(c: Context) : View(c) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = dp(10).toFloat()
            color = 0xFFFF7A7A.toInt()
            isFakeBoldText = true
        }
        private val text = "الجيسي مر من هنا 🔥💀"
        private var x = 0f
        private val tick = object : Runnable {
            override fun run() {
                if (width == 0) { postDelayed(this, 60); return }
                if (x == 0f) x = width.toFloat()
                x -= max(1, dp(2)).toFloat()
                if (x < -paint.measureText(text)) x = width.toFloat()
                invalidate()
                postDelayed(this, 16)
            }
        }
        init { setBackgroundColor(0x33000000) }
        override fun onAttachedToWindow() { super.onAttachedToWindow(); post(tick) }
        override fun onDetachedFromWindow() { removeCallbacks(tick); super.onDetachedFromWindow() }
        override fun onDraw(canvas: Canvas) {
            val base = height / 2f - (paint.descent() + paint.ascent()) / 2f
            canvas.drawText(text, x, base, paint)
        }
    }

    private inner class CrossView(c: Context) : View(c) {
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = red; style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat()
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = red }
        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height * 0.42f
            canvas.drawCircle(cx, cy, dp(13).toFloat(), ring)
            canvas.drawCircle(cx, cy, dp(2.5f).toFloat(), dot)
            canvas.drawLine(cx - dp(18), cy, cx - dp(15), cy, ring)
            canvas.drawLine(cx + dp(15), cy, cx + dp(18), cy, ring)
        }
    }

    private inner class DetectView(c: Context) : View(c) {
        @Volatile var rects: List<RectF> = emptyList()
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = purple; style = Paint.Style.STROKE; strokeWidth = dp(1.5f).toFloat()
        }
        private val feet = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = purple; style = Paint.Style.FILL }
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x22B14CFF; style = Paint.Style.FILL }
        override fun onDraw(canvas: Canvas) {
            for (b in rects) {
                canvas.drawRoundRect(b, dp(4).toFloat(), dp(4).toFloat(), glow)
                canvas.drawRoundRect(b, dp(4).toFloat(), dp(4).toFloat(), line)
                canvas.drawRect(RectF(b.left, b.bottom - dp(4), b.right, b.bottom), feet)
                canvas.drawCircle(b.centerX(), b.top, dp(2).toFloat(), feet)
            }
        }
    }
}
