package com.aljesi.aljesi

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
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
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import rikka.shizuku.Shizuku
import java.io.BufferedWriter
import java.io.File
import java.io.OutputStreamWriter
import java.util.Arrays
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

class OverlayService : Service() {

    companion object {
        @Volatile var live = false
        private const val PANEL_W = 206
        private const val BANNER_H = 54

        private const val R_MIN = 125
        private const val R_G_MAX = 108
        private const val R_B_MAX = 118
        private const val R_GAP = 62

        private const val RING_MIN_DP = 14f
        private const val RING_MAX_DP = 260f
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
    private var ghost: View? = null
    private var ringView: AimRingView? = null
    private var esp: MarkView? = null
    private var editor: RingEditor? = null
    private var marquee: View? = null
    private var countTv: TextView? = null
    private var fileTv: TextView? = null
    private var bgBmp: Bitmap? = null

    private var aimOn = false
    private var espOn = false
    private var recoilOn = false
    private var smartReady = false
    private var ringHidden = false
    private var editing = false

    private val red = 0xFFFF1E1E.toInt()
    private val purple = 0xFFB14CFF.toInt()
    private val green = 0xFF35D07F.toInt()

    private var projection: MediaProjection? = null
    private var vDisplay: VirtualDisplay? = null
    private var reader: ImageReader? = null
    private var grabThread: HandlerThread? = null
    private var grab: Handler? = null

    private var capW = 0
    private var capH = 0
    private var raw = ByteArray(0)
    private var luma = IntArray(0)
    private var rCh = ByteArray(0)
    private var gCh = ByteArray(0)
    private var bCh = ByteArray(0)
    private var mask = ByteArray(0)
    private var mask2 = ByteArray(0)
    private var stack = IntArray(0)
    private val tracks = ArrayList<Track>()
    private var lastFrameAt = 0L

    private var fireBase = -1f
    private var fireAt = 0L
    private var nextSwipe = 0L

    private var scopeHits = 0
    private var scoped = false
    private var sticky: Track? = null
    private var stickyUntil = 0L
    private var ringBase = -1f

    private val shellLock = Any()
    private var shellProc: Process? = null
    private var shellIn: BufferedWriter? = null

    private class Box(val cx: Float, val top: Float, val w: Float, val h: Float, val score: Float)
    private class Track(var cx: Float, var top: Float, var w: Float, var h: Float, var hits: Int, var miss: Int) {
        var vx = 0f
        var vy = 0f
    }
    private class Mark(val x: Float, val y: Float, val w: Float)

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        live = true
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        Config.load(this)
        smartReady = Config.ringR > 0f
        bgBmp = loadBackground()
        startForeground(1, buildNotification())
        showPanel()
        prepareFile()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        intent?.let { startCapture(it) }
        return START_STICKY
    }

    override fun onDestroy() {
        live = false
        ui.removeCallbacksAndMessages(null)
        teardownCapture()
        closeShell()
        listOf(panel, ghost, ringView, esp, marquee).forEach { remove(it) }
        editor?.let { remove(it.root) }
        panel = null; ghost = null; ringView = null; esp = null; editor = null; marquee = null
        bgBmp = null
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
    private fun dpf(v: Float) = v * resources.displayMetrics.density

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

    private fun loadBackground(): Bitmap? = try {
        assets.open("flutter_assets/assets/jesi.jpg").use { BitmapFactory.decodeStream(it) }
    } catch (_: Throwable) {
        try { assets.open("assets/jesi.jpg").use { BitmapFactory.decodeStream(it) } } catch (_: Throwable) { null }
    }

    // ---------- ملف الحقن ----------

    private fun prepareFile() {
        Thread {
            val max = File("/sdcard/Android/data/com.dts.freefiremax")
            val th = File("/sdcard/Android/data/com.dts.freefireth")
            val target = when {
                max.isDirectory -> Config.PATH_MAX
                th.isDirectory -> Config.PATH_TH
                else -> Config.PATH_MAX
            }
            Config.path = target
            val body = Config.kvText()
            send("mkdir -p ${File(target).parent}")
            val exists = runOut("test -f $target && echo 1")?.trim() == "1"
            if (!exists) send("cat > $target <<'ALJEOF'\n$body\nALJEOF")
            val got = runOut("cat $target")
            if (got.isNullOrBlank()) {
                Config.fileOk = false
            } else {
                Config.fileOk = true
                Config.applyKv(got)
                ui.post {
                    smartReady = Config.ringR > 0f
                    fileTv?.text = "ملف: OK"
                    fileTv?.setTextColor(green)
                }
            }
            if (!Config.fileOk) ui.post {
                fileTv?.text = "ملف: مفقود"
                fileTv?.setTextColor(red)
            }
        }.start()
    }

    private fun persist() {
        Config.save(this)
        val body = Config.kvText()
        Thread { send("cat > ${Config.path} <<'ALJEOF'\n$body\nALJEOF") }.start()
    }

    // ---------- panel ----------

    private fun showPanel() {
        if (panel != null) return
        remove(ghost); ghost = null
        remove(panel); panel = null

        val card = LinearLayout(this)
        card.orientation = LinearLayout.VERTICAL
        card.setPadding(dp(9), dp(7), dp(9), dp(9))
        card.background = PanelBg(bgBmp)

        val mq = Marquee(this)
        marquee = mq
        card.addView(mq, LinearLayout.LayoutParams(-1, dp(16)))

        val head = FrameLayout(this)
        head.addView(TextView(this).apply {
            text = "ALJESI"
            setTextColor(red)
            textSize = 15f
            letterSpacing = 0.18f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(2), 0, 0, dp(4))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START))
        head.addView(TextView(this).apply {
            text = "⠿"
            setTextColor(0x88FFFFFF.toInt())
            textSize = 15f
            setPadding(0, 0, dp(2), dp(3))
        }, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.END))
        card.addView(head, LinearLayout.LayoutParams(-1, dp(BANNER_H)).apply {
            setMargins(0, dp(2), 0, dp(4))
        })

        fileTv = TextView(this).apply {
            text = if (Config.fileOk) "ملف: OK" else "ملف: ..."
            setTextColor(if (Config.fileOk) green else 0xFFBBBBBB.toInt())
            textSize = 10f
            setPadding(dp(2), 0, 0, dp(3))
        }
        val frow = LinearLayout(this)
        frow.orientation = LinearLayout.HORIZONTAL
        frow.gravity = Gravity.CENTER_VERTICAL
        frow.addView(fileTv, LinearLayout.LayoutParams(0, -2, 1f))
        frow.addView(small("تحديث") { prepareFile() }, LinearLayout.LayoutParams(dp(52), -2))
        card.addView(frow)

        card.addView(SwitchRow("هيدشوت 💀", aimOn) { setAim(it) })
        card.addView(SwitchRow("كشف 🔍", espOn) { setDetect(it) })
        card.addView(SwitchRow("سكوب ذكي 🔭", Config.scopeOn) { v ->
            Config.scopeOn = v
            persist()
        })

        val crow = LinearLayout(this)
        crow.orientation = LinearLayout.HORIZONTAL
        crow.gravity = Gravity.CENTER_VERTICAL
        crow.setPadding(dp(8), dp(3), dp(8), 0)
        crow.addView(TextView(this).apply {
            text = "أهداف"
            setTextColor(0xFFAAAAAA.toInt())
            textSize = 11f
        })
        countTv = TextView(this).apply {
            text = tracks.size.toString()
            setTextColor(purple)
            textSize = 11f
            setPadding(dp(6), 0, 0, 0)
        }
        crow.addView(countTv)
        card.addView(crow)

        val recoilRow = SwitchRow("ارتداد 🎯", recoilOn) { setRecoil(it) }
        recoilRow.longPress = { openEditor() }
        card.addView(recoilRow)

        card.addView(small("تعيير الدائرة ⦿") { openEditor() })

        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.addView(small("إخفاء الدائرة") { toggleRing() }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(5), dp(2), 0) })
        row.addView(small("إخفاء اللوحة") { hidePanel() }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(5), 0, 0) })
        card.addView(row)

        val row2 = LinearLayout(this)
        row2.orientation = LinearLayout.HORIZONTAL
        row2.addView(button("تصغير") { minimize() }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(0, dp(5), dp(2), 0) })
        row2.addView(button("إغلاق") { stopSelf() }, LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(5), 0, 0) })
        card.addView(row2)

        val lp = params(dp(PANEL_W), -2, true).apply { x = dp(20); y = dp(110) }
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

    private fun small(label: String, onTap: () -> Unit): TextView {
        val b = TextView(this)
        b.text = label
        b.gravity = Gravity.CENTER
        b.setTextColor(0xFFDDDDDD.toInt())
        b.textSize = 10.5f
        b.setPadding(dp(3), dp(7), dp(3), dp(7))
        b.background = GradientDrawable().apply {
            cornerRadius = dp(9).toFloat()
            setColor(0x1FFFFFFF)
            setStroke(dp(1), 0x33B14CFF)
        }
        b.setOnClickListener { onTap() }
        return b
    }

    private inner class PanelBg(private val bmp: Bitmap?) : Drawable() {
        private val rr = dpf(16f)
        private val scrim = Paint().apply { color = 0xC4000000.toInt() }
        private val tint = Paint().apply { color = 0x24FF1E1E }
        private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1f)
            color = 0x66FF1E1E
        }
        private val img = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = 150 }

        override fun draw(c: Canvas) {
            val b = bounds
            if (b.isEmpty) return
            val rf = RectF(b)
            val path = Path().apply { addRoundRect(rf, rr, rr, Path.Direction.CW) }
            c.save()
            c.clipPath(path)
            val bm = bmp
            if (bm != null && bm.width > 0 && bm.height > 0) {
                val s = max(b.width() / bm.width.toFloat(), b.height() / bm.height.toFloat())
                val dw = bm.width * s
                val dh = bm.height * s
                val l = b.left + (b.width() - dw) / 2f
                val t = b.top + (b.height() - dh) / 2f
                c.drawBitmap(bm, null, RectF(l, t, l + dw, t + dh), img)
            }
            c.drawRect(rf, scrim)
            c.drawRect(rf, tint)
            c.restore()
            c.drawRoundRect(rf, rr, rr, border)
        }

        override fun setAlpha(a: Int) {}
        override fun setColorFilter(cf: android.graphics.ColorFilter?) {}
        @Suppress("DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }

    private inner class SwitchRow(label: String, initial: Boolean, private val onChange: (Boolean) -> Unit) : LinearLayout(this@OverlayService) {
        var longPress: (() -> Unit)? = null
        private var on = initial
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
            pill.textSize = 10f
            pill.gravity = Gravity.CENTER
            pill.setPadding(dp(8), dp(3), dp(8), dp(3))
            addView(pill, LayoutParams(-2, -2))
            paint(initial)
            setOnClickListener { set(!on, true) }
            setOnLongClickListener { longPress?.invoke(); true }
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

    private fun minimize() {
        if (panel == null) return
        remove(panel); panel = null
        remove(ghost); ghost = null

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
                if (ghost === b) ghost = null
                showPanel()
            }
        }

        ghost = b
        add(b, lp)
    }

    private fun hidePanel() {
        remove(panel); panel = null
        remove(ghost)
        val dot = View(this)
        dot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x33FFFFFF)
            setStroke(dp(1), 0x55B14CFF)
        }
        dot.alpha = 0.7f
        val lp = params(dp(22), dp(22), true).apply { x = dp(6); y = dp(160) }
        dragOrTap(dot, lp) {
            ui.post { remove(dot); if (ghost === dot) ghost = null; showPanel() }
        }
        ghost = dot
        add(dot, lp)
    }

    private fun toggleRing() {
        ringHidden = !ringHidden
        ringView?.visibility = if (ringHidden) View.GONE else View.VISIBLE
    }

    private fun setAim(v: Boolean) {
        aimOn = v
        if (v) {
            if (!smartReady) { openEditor(); return }
            showRing()
        } else {
            remove(ringView); ringView = null
        }
    }

    private fun showRing() {
        if (ringView == null) {
            ringView = AimRingView(this)
            add(ringView!!, params(-1, -1, false))
        }
        ringView?.visibility = if (ringHidden) View.GONE else View.VISIBLE
    }

    private fun setDetect(v: Boolean) {
        espOn = v
        if (v) {
            if (esp == null) {
                esp = MarkView(this)
                add(esp!!, params(-1, -1, false))
            }
        } else {
            remove(esp); esp = null
            tracks.clear()
            countTv?.text = "0"
        }
    }

    private fun setRecoil(v: Boolean) {
        recoilOn = v
        if (v) {
            if (!smartReady) openEditor()
            if (!aimOn) setAim(true)
        }
    }

    // ---------- محرر الدائرة (سلايدر + أزرار) ----------

    private fun openEditor() {
        if (editor != null) return
        val e = RingEditor(resources.displayMetrics)
        editor = e
        editing = true
        ringView?.visibility = View.GONE
        e.show()
    }

    private fun closeEditor() {
        editor?.let { remove(it.root) }
        editor = null
        editing = false
        ringView?.visibility = if (ringHidden) View.GONE else View.VISIBLE
    }

    private inner class RingEditor(dm: android.util.DisplayMetrics) {
        val root = LinearLayout(this@OverlayService)
        val preview = RingPreview(this@OverlayService)
        val bar = SeekBar(this@OverlayService)
        val lp: WindowManager.LayoutParams
        var r: Float
        var ccx: Float
        var ccy: Float
        private var downX = 0f
        private var downY = 0f
        private var startCx = 0f
        private var startCy = 0f

        init {
            r = if (Config.ringR > 0f) (Config.ringR * dm.widthPixels).coerceIn(dpf(RING_MIN_DP), dpf(RING_MAX_DP)) else dpf(56f)
            ccx = if (Config.ringR > 0f) Config.ringX * dm.widthPixels else dm.widthPixels / 2f
            ccy = if (Config.ringR > 0f) Config.ringY * dm.heightPixels else dm.heightPixels / 2f

            root.orientation = LinearLayout.VERTICAL
            root.gravity = Gravity.CENTER_HORIZONTAL

            root.addView(preview, LinearLayout.LayoutParams(-1, (r * 2).toInt()))

            bar.max = (RING_MAX_DP - RING_MIN_DP).toInt()
            bar.progress = ((r / dpf(1f)) - RING_MIN_DP).toInt().coerceIn(0, bar.max)
            bar.progressTintList = ColorStateList.valueOf(red)
            bar.thumbTintList = ColorStateList.valueOf(Color.WHITE)
            bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                    if (!fromUser) return
                    r = dpf(RING_MIN_DP + p)
                    apply()
                }
                override fun onStartTrackingTouch(sb: SeekBar?) {}
                override fun onStopTrackingTouch(sb: SeekBar?) {}
            })
            root.addView(bar, LinearLayout.LayoutParams(-1, dp(36)))

            val row = LinearLayout(this@OverlayService)
            row.orientation = LinearLayout.HORIZONTAL
            row.gravity = Gravity.CENTER
            row.addView(tiny("حفظ") { commit() }, LinearLayout.LayoutParams(0, dp(26), 1f))
            row.addView(tiny("الغاء") { cancel() }, LinearLayout.LayoutParams(0, dp(26), 1f))
            root.addView(row, LinearLayout.LayoutParams(-1, dp(26)))

            lp = params(widthPx(), heightPx(), true)
            lp.x = (ccx - widthPx() / 2f).toInt()
            lp.y = (ccy - r).toInt()
        }

        private fun widthPx() = max((r * 2).toInt(), dp(210))
        private fun heightPx() = (r * 2).toInt() + dp(36) + dp(26) + dp(4)

        private fun tiny(label: String, onTap: () -> Unit): TextView {
            val t = TextView(this@OverlayService)
            t.text = label
            t.gravity = Gravity.CENTER
            t.setTextColor(Color.WHITE)
            t.textSize = 11f
            t.background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(0xCC101013.toInt())
                setStroke(dp(1), red)
            }
            t.setOnClickListener { onTap() }
            return t
        }

        fun show() {
            preview.setOnTouchListener { _, ev ->
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        downX = ev.rawX; downY = ev.rawY
                        startCx = ccx; startCy = ccy
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        ccx = startCx + (ev.rawX - downX)
                        ccy = startCy + (ev.rawY - downY)
                        apply()
                        true
                    }
                    else -> true
                }
            }
            add(root, lp)
            apply()
        }

        fun apply() {
            val dm = resources.displayMetrics
            r = r.coerceIn(dpf(RING_MIN_DP), min(dpf(RING_MAX_DP), dm.widthPixels * 0.45f))
            ccx = ccx.coerceIn(r + dp(2), dm.widthPixels - r - dp(2))
            ccy = ccy.coerceIn(r + dp(2), dm.heightPixels - r - dp(2))
            lp.width = widthPx()
            lp.height = heightPx()
            lp.x = (ccx - lp.width / 2f).toInt()
            lp.y = (ccy - r).toInt()
            (preview.layoutParams as LinearLayout.LayoutParams).let {
                it.height = (r * 2).toInt()
                preview.layoutParams = it
            }
            try { wm.updateViewLayout(root, lp) } catch (_: Throwable) {}
            preview.invalidate()
        }

        private fun commit() {
            val dm = resources.displayMetrics
            Config.ringX = (ccx / dm.widthPixels).coerceIn(0.02f, 0.98f)
            Config.ringY = (ccy / dm.heightPixels).coerceIn(0.02f, 0.98f)
            Config.ringR = (r / dm.widthPixels).coerceIn(0.02f, 0.35f)
            persist()
            smartReady = true
            closeEditor()
            showRing()
            if (!aimOn) setAim(true)
        }

        private fun cancel() {
            val wasReady = smartReady
            closeEditor()
            if (!wasReady && Config.ringR <= 0f && aimOn) {
                aimOn = false
                remove(ringView); ringView = null
                showPanel()
            }
        }
    }

    private inner class RingPreview(c: Context) : View(c) {
        private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(2.2f)
            color = Color.WHITE
        }
        private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1.2f)
            color = 0x99FFFFFF.toInt()
        }
        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val rr = min(width, height) / 2f - dpf(2f)
            if (rr < 2f) return
            canvas.drawCircle(cx, cy, rr, ring)
            canvas.drawLine(cx - dpf(5f), cy, cx + dpf(5f), cy, cross)
            canvas.drawLine(cx, cy - dpf(5f), cx, cy + dpf(5f), cross)
        }
    }

    // ---------- shell ----------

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

    private fun runOut(cmd: String): String? = try {
        val p = newProcess?.invoke(null, arrayOf("sh", "-c", cmd), null, null) as? Process
        if (p == null) null else {
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out
        }
    } catch (_: Throwable) { null }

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
        val n = capW * capH
        raw = ByteArray(0)
        luma = IntArray(n)
        rCh = ByteArray(n)
        gCh = ByteArray(n)
        bCh = ByteArray(n)
        mask = ByteArray(n)
        mask2 = ByteArray(n)
        stack = IntArray(n)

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
            esp?.let { it.marks = emptyList(); it.invalidate() }
            countTv?.text = "0"
        }
    }

    private fun onFrame(r: ImageReader) {
        val img: Image = try { r.acquireLatestImage() } catch (_: Throwable) { null } ?: return
        val now = System.currentTimeMillis()
        if (now - lastFrameAt < Config.frameMs) { img.close(); return }
        lastFrameAt = now
        try {
            readFrame(img)
            img.close()
            analyze(now)
        } catch (_: Throwable) {
            try { img.close() } catch (_: Throwable) {}
        }
    }

    private fun readFrame(img: Image) {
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
        if (rCh.size < w * h) {
            rCh = ByteArray(w * h); gCh = ByteArray(w * h); bCh = ByteArray(w * h)
            luma = IntArray(w * h)
            mask = ByteArray(w * h); mask2 = ByteArray(w * h); stack = IntArray(w * h)
        }
        for (y in 0 until h) {
            val src = y * stride
            val dst = y * w
            for (x in 0 until w) {
                val i = src + x * pix
                val r = raw[i].toInt() and 255
                val g = raw[i + 1].toInt() and 255
                val b = raw[i + 2].toInt() and 255
                rCh[dst + x] = r.toByte()
                gCh[dst + x] = g.toByte()
                bCh[dst + x] = b.toByte()
                luma[dst + x] = (r * 77 + g * 151 + b * 28) shr 8
            }
        }
    }

    // ---------- vision ----------

    private fun analyze(now: Long) {
        val w = capW
        val h = capH
        if (w < 64 || h < 64 || rCh.size < w * h) return
        val dm = resources.displayMetrics
        val fx = dm.widthPixels / w.toFloat()
        val fy = dm.heightPixels / h.toFloat()

        detectFire(now, w, h)
        detectScope(w, h)
        updateTracks(scanPlates(w, h), w, h)
        publishMarks(fx, fy)

        val firing = now - fireAt < 380
        val aimReady = aimOn && smartReady && Config.ringR > 0f && !editing

        var did = false
        if (aimReady) {
            val rcx = Config.ringX * dm.widthPixels
            val rcy = Config.ringY * dm.heightPixels
            val rr = Config.ringR * dm.widthPixels
            val ratio = ringRatio(rcx, rcy, rr, fx, fy)
            if (ringBase < 0f) ringBase = ratio
            val hot = ratio > 0.010f || (ratio > ringBase + 0.005f && ratio > 0.003f)
            ringBase += (ratio - ringBase) * 0.20f
            setRingState(if (hot) 1 else 0)
            if (hot && now >= nextSwipe) {
                val cool = if (Config.scopeOn && scoped) 40L else Config.aimCool
                if (now - nextSwipe > -cool) {
                    did = aimAt(now, rcx, rcy, rr, fx, fy, dm)
                    if (did) nextSwipe = now + cool
                }
            }
        }

        if (!did && recoilOn && firing && now >= nextSwipe) {
            recoil(now, dm)
            nextSwipe = now + Config.cooldown
        }
    }

    private fun detectFire(now: Long, w: Int, h: Int) {
        val px = (Config.fireX * w).toInt().coerceIn(6, w - 7)
        val py = (Config.fireY * h).toInt().coerceIn(6, h - 7)
        var sum = 0L
        var n = 0
        var y = py - 6
        while (y <= py + 6) {
            val base = y * w
            var x = px - 6
            while (x <= px + 6) { sum += luma[base + x]; n++; x++ }
            y++
        }
        if (n == 0) return
        val mean = sum.toFloat() / n
        if (fireBase < 0f) { fireBase = mean; return }
        if (mean > fireBase + 15f) fireAt = now
        fireBase += (mean - fireBase) * (if (mean > fireBase) 0.06f else 0.18f)
    }

    private fun detectScope(w: Int, h: Int) {
        var cs = 0L
        var cn = 0
        var y = h / 2 - h / 8
        while (y < h / 2 + h / 8) {
            val base = y * w
            var x = w / 2 - w / 8
            while (x < w / 2 + w / 8) { cs += luma[base + x]; cn++; x += 2 }
            y += 2
        }
        var bs = 0L
        var bn = 0
        y = (h * 0.20f).toInt()
        while (y < (h * 0.80f).toInt()) {
            val base = y * w
            var x = (w * 0.03f).toInt()
            while (x < (w * 0.14f).toInt()) { bs += luma[base + x]; bn++; x += 2 }
            x = (w * 0.86f).toInt()
            while (x < (w * 0.97f).toInt()) { bs += luma[base + x]; bn++; x += 2 }
            y += 3
        }
        if (cn == 0 || bn == 0) return
        val ratio = (cs.toFloat() / cn) / max(1f, bs.toFloat() / bn)
        if (ratio > 2.0f) scopeHits = min(4, scopeHits + 1) else scopeHits = max(0, scopeHits - 1)
        scoped = scopeHits >= 2
    }

    private fun scanPlates(w: Int, h: Int): List<Box> {
        val y0 = (h * 0.10f).toInt()
        val y1 = (h * 0.92f).toInt()
        val split = (h * 0.32f).toInt()
        val nl = (w * 0.24f).toInt()
        val nr = (w * 0.78f).toInt()

        Arrays.fill(mask, 0)
        var hits = 0
        var y = y0
        while (y < y1) {
            val xs = if (y < split) nl else 0
            val xe = if (y < split) nr else w
            val base = y * w
            var x = xs
            while (x < xe) {
                val i = base + x
                val r = rCh[i].toInt() and 255
                if (r >= R_MIN) {
                    val g = gCh[i].toInt() and 255
                    if (g <= R_G_MAX && r - g >= R_GAP) {
                        val b = bCh[i].toInt() and 255
                        if (b <= R_B_MAX && r - b >= R_GAP) {
                            mask[i] = 1
                            hits++
                        }
                    }
                }
                x++
            }
            y++
        }
        if (hits < 40) return emptyList()

        Arrays.fill(mask2, 0)
        y = y0 + 1
        while (y < y1 - 1) {
            val base = y * w
            var x = 1
            while (x < w - 1) {
                val i = base + x
                if (mask[i].toInt() != 0) {
                    var c = 0
                    if (mask[i - 1].toInt() != 0) c++
                    if (mask[i + 1].toInt() != 0) c++
                    if (mask[i - w].toInt() != 0) c++
                    if (mask[i + w].toInt() != 0) c++
                    if (c >= 2) mask2[i] = 1
                }
                x++
            }
            y++
        }

        val minW = max(6, (w * 0.014f).toInt())
        val maxW = (w * 0.34f).toInt()
        val out = ArrayList<Box>(8)

        y = y0
        while (y < y1) {
            val base = y * w
            var x = 0
            while (x < w) {
                val i = base + x
                if (mask2[i].toInt() != 0) {
                    var sp = 0
                    stack[sp++] = i
                    mask2[i] = 0
                    var count = 0
                    var x0 = x; var x1 = x; var yy0 = y; var yy1 = y
                    while (sp > 0) {
                        val p = stack[--sp]
                        count++
                        val px = p % w
                        val py = p / w
                        if (px < x0) x0 = px
                        if (px > x1) x1 = px
                        if (py < yy0) yy0 = py
                        if (py > yy1) yy1 = py
                        if (count > 24000) break
                        if (px > 0) { val q = p - 1; if (mask2[q].toInt() != 0) { mask2[q] = 0; stack[sp++] = q } }
                        if (px < w - 1) { val q = p + 1; if (mask2[q].toInt() != 0) { mask2[q] = 0; stack[sp++] = q } }
                        if (py > 0) { val q = p - w; if (mask2[q].toInt() != 0) { mask2[q] = 0; stack[sp++] = q } }
                        if (py < h - 1) { val q = p + w; if (mask2[q].toInt() != 0) { mask2[q] = 0; stack[sp++] = q } }
                    }
                    val bw = x1 - x0 + 1
                    val bh = yy1 - yy0 + 1
                    if (bw < minW || bw > maxW || bh < 2 || bh > 20) continue
                    val ar = bw.toFloat() / bh
                    if (ar < 2.2f || ar > 15f) continue
                    val fill = count.toFloat() / (bw * bh)
                    if (fill < 0.22f) continue
                    val cx = (x0 + x1) * 0.5f
                    val bias = 1f - abs(cx - w * 0.5f) / (w * 0.5f)
                    out.add(Box(cx, yy0.toFloat(), bw.toFloat(), bh.toFloat(),
                        fill * (0.6f + 0.4f * bias) * min(1f, bw / (w * 0.08f))))
                }
                x++
            }
            y++
        }
        out.sortByDescending { it.score }
        return merge(out)
    }

    private fun merge(list: List<Box>): List<Box> {
        val out = ArrayList<Box>(list.size)
        for (b in list) {
            val hit = out.firstOrNull {
                abs(it.cx - b.cx) < it.w * 0.5f && abs(it.top - b.top) < it.h * 2.4f
            }
            if (hit == null) out.add(b)
            else {
                val top = min(hit.top, b.top)
                val bot = max(hit.top + hit.h, b.top + b.h)
                val l = min(hit.cx - hit.w / 2, b.cx - b.w / 2)
                val r = max(hit.cx + hit.w / 2, b.cx + b.w / 2)
                out.remove(hit)
                out.add(Box((l + r) / 2f, top, r - l, bot - top, max(hit.score, b.score)))
            }
        }
        return out
    }

    private fun updateTracks(boxes: List<Box>, w: Int, h: Int) {
        val used = HashSet<Box>()
        for (t in tracks) {
            var best: Box? = null
            var bestD = Float.MAX_VALUE
            for (b in boxes) {
                if (b in used) continue
                val d = abs(b.cx - t.cx) + abs(b.top - t.top) * 0.7f
                if (d < bestD && d < w * 0.10f) { bestD = d; best = b }
            }
            if (best != null) {
                used.add(best)
                val ncx = t.cx * 0.45f + best.cx * 0.55f
                val ntop = t.top * 0.40f + best.top * 0.60f
                t.vx = t.vx * 0.55f + (ncx - t.cx) * 0.45f
                t.vy = t.vy * 0.55f + (ntop - t.top) * 0.45f
                t.cx = ncx
                t.top = ntop
                t.w = best.w
                t.h = best.h
                t.hits = min(9, t.hits + 1)
                t.miss = 0
            } else t.miss++
        }
        tracks.removeAll { it.miss > 1 }
        for (b in boxes) {
            if (tracks.size >= 6) break
            if (b.score > 0.24f && b !in used) tracks.add(Track(b.cx, b.top, b.w, b.h, 1, 0))
        }
    }

    private fun publishMarks(fx: Float, fy: Float) {
        val list = ArrayList<Mark>(4)
        if (espOn) {
            for (t in tracks) {
                if (t.hits < 2 || t.miss > 0) continue
                list.add(Mark(t.cx * fx, t.top * fy - dpf(5f), max(dpf(16f), t.w * fx * 1.15f)))
            }
        }
        ui.post {
            esp?.let { it.marks = list; it.invalidate() }
            countTv?.text = list.size.toString()
        }
    }

    private fun recoil(now: Long, dm: android.util.DisplayMetrics) {
        val x = (dm.widthPixels * Config.fireX).toInt()
        val y = (dm.heightPixels * Config.fireY).toInt()
        send("input swipe $x $y $x ${y + dp(Config.recoilPx)} 24")
    }

    private fun ringRatio(cx: Float, cy: Float, r: Float, fx: Float, fy: Float): Float {
        val ccx = cx / fx
        val ccy = cy / fy
        val cr = r / fx
        if (cr < 3f) return 0f
        val step = max(1f, cr / 10f)
        var total = 0
        var hit = 0
        var y = ccy - cr
        while (y <= ccy + cr) {
            var x = ccx - cr
            while (x <= ccx + cr) {
                val ix = x.toInt()
                val iy = y.toInt()
                if (ix in 0 until capW && iy in 0 until capH) {
                    val i = iy * capW + ix
                    val rr = rCh[i].toInt() and 255
                    val gg = gCh[i].toInt() and 255
                    val bb = bCh[i].toInt() and 255
                    total++
                    if (rr >= 115 && rr - gg >= 45 && rr - bb >= 40) hit++
                }
                x += step
            }
            y += step
        }
        return if (total == 0) 0f else hit.toFloat() / total
    }

    private fun aimAt(now: Long, rcx: Float, rcy: Float, rr: Float, fx: Float, fy: Float, dm: android.util.DisplayMetrics): Boolean {
        val scopedNow = Config.scopeOn && scoped
        var t: Track? = null
        if (scopedNow && sticky != null && now < stickyUntil && tracks.contains(sticky)) t = sticky

        if (t == null) {
            var best: Track? = null
            var bestD = Float.MAX_VALUE
            val gate = if (scopedNow) max(rr * 1.6f, dm.widthPixels * 0.12f) else rr + dpf(40f)
            for (c in tracks) {
                if (c.hits < 2 || c.miss > 0) continue
                val hx = c.cx * fx
                val hy = (c.top + c.h * 1.7f) * fy
                val d = hypot(hx - rcx, hy - rcy)
                if (d < gate + c.w * fx && d < bestD) { bestD = d; best = c }
            }
            t = best
        }
        val target = t ?: return false

        sticky = target
        stickyUntil = now + (if (scopedNow) 600L else 260L)

        val pw = target.w * fx
        var hx = target.cx * fx + target.vx * fx * 1.1f
        var hy = (target.top + target.h * 1.7f) * fy
        if (target.vy < -0.9f) hy -= pw * 0.30f
        if (target.vy > 0.9f || target.h < 5) hy += pw * 0.18f

        val g = Config.gain * (if (scopedNow) 1.5f else 1f)
        var dx = (hx - rcx) * g
        var dy = (hy - rcy) * g
        val len = hypot(dx, dy)
        if (len > Config.maxStep) { dx = dx / len * Config.maxStep; dy = dy / len * Config.maxStep }
        if (hypot(dx, dy) < 2.5f) { setRingState(2); return false }

        setRingState(2)
        send("input swipe ${rcx.toInt()} ${rcy.toInt()} ${(rcx + dx).toInt()} ${(rcy + dy).toInt()} 22")
        return true
    }

    private fun setRingState(s: Int) {
        ui.post { ringView?.let { if (it.state != s) { it.state = s; it.invalidate() } } }
    }

    // ---------- views ----------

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

    private inner class AimRingView(c: Context) : View(c) {
        @Volatile var state = 0
        private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(1.8f)
            color = Color.WHITE
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }

        override fun onDraw(canvas: Canvas) {
            val dm = resources.displayMetrics
            val cx = Config.ringX * dm.widthPixels
            val cy = Config.ringY * dm.heightPixels
            val r = Config.ringR * dm.widthPixels
            if (r < 3f) return
            val col = when (state) { 1 -> red; 2 -> green; else -> Color.WHITE }
            stroke.color = col
            dot.color = col
            canvas.drawCircle(cx, cy, r, stroke)
            canvas.drawCircle(cx, cy, dpf(1.4f), dot)
        }
    }

    private inner class MarkView(c: Context) : View(c) {
        @Volatile var marks: List<Mark> = emptyList()
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(2f)
            color = purple
        }
        private val cap = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = dpf(2f)
            color = purple
        }
        private val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = purple }

        override fun onDraw(canvas: Canvas) {
            for (m in marks) {
                val half = m.w / 2f
                canvas.drawLine(m.x - half, m.y, m.x + half, m.y, line)
                canvas.drawLine(m.x - half, m.y, m.x - half, m.y + dpf(4f), cap)
                canvas.drawLine(m.x + half, m.y, m.x + half, m.y + dpf(4f), cap)
                canvas.drawCircle(m.x, m.y, dpf(2.2f), dot)
            }
        }
    }
}
