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
import java.util.concurrent.Executors

class OverlayService : Service() {

    private val ui = Handler(Looper.getMainLooper())
    private val shell = Executors.newSingleThreadExecutor()
    private lateinit var wm: WindowManager

    private var panel: View? = null
    private var bubble: View? = null
    private var cross: View? = null
    private var detect: View? = null
    private var recoil: Runnable? = null

    private var aimOn = false
    private var detectOn = false

    private val red = 0xFFFF1E1E.toInt()
    private val purple = 0xFFB14CFF.toInt()

    override fun onBind(i: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startForeground(1, buildNotification())
        showPanel()
    }

    override fun onDestroy() {
        stopRecoil()
        listOf(panel, bubble, cross, detect).forEach { remove(it) }
        panel = null; bubble = null; cross = null; detect = null
        shell.shutdownNow()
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
        try { wm.addView(v, lp) } catch (t: Throwable) { stopSelf() }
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
        handle.setOnTouchListener { v, e ->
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
            cross = CrossView(this)
            add(cross!!, params(-1, -1, false))
            startRecoil()
        } else {
            remove(cross); cross = null
            stopRecoil()
        }
    }

    private fun toggleDetect() {
        detectOn = !detectOn
        if (detectOn) {
            detect = DetectView(this)
            add(detect!!, params(-1, -1, false))
        } else {
            remove(detect); detect = null
        }
    }

    private fun startRecoil() {
        stopRecoil()
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        val x = w / 2
        val y = (h * 0.72f).toInt()
        recoil = object : Runnable {
            override fun run() {
                shell.execute {
                    try {
                        Shizuku.newProcess(
                            arrayOf("sh", "-c", "input swipe $x $y $x ${y - 12} 70"),
                            null, null
                        )?.waitFor()
                    } catch (_: Throwable) {}
                }
                ui.postDelayed(this, 170)
            }
        }
        ui.post(recoil!!)
    }

    private fun stopRecoil() {
        recoil?.let { ui.removeCallbacks(it) }
        recoil = null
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
            val cy = height / 2f
            canvas.drawCircle(cx, cy, dp(16).toFloat(), ring)
            canvas.drawCircle(cx, cy, dp(3).toFloat(), dot)
        }
    }

    private inner class DetectView(c: Context) : View(c) {
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = purple; style = Paint.Style.STROKE; strokeWidth = dp(2).toFloat()
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x1FB14CFF }
        override fun onDraw(canvas: Canvas) {
            val top = height * 0.62f
            val r = RectF(dp(10).toFloat(), top, width - dp(10).toFloat(), height - dp(10).toFloat())
            canvas.drawRoundRect(r, dp(18).toFloat(), dp(18).toFloat(), fill)
            canvas.drawRoundRect(r, dp(18).toFloat(), dp(18).toFloat(), line)
        }
    }
}
