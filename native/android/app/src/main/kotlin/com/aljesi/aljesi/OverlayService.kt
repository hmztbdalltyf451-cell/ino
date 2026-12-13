package com.aljesi.aljesi

import android.app.*
import android.content.Intent
import android.graphics.*
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.IBinder
import android.text.TextUtils
import android.view.*
import android.widget.*

class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private var panel: FrameLayout? = null
    private var body: LinearLayout? = null
    private lateinit var tone: ToneGenerator
    private val tones = intArrayOf(ToneGenerator.TONE_PROP_BEEP, ToneGenerator.TONE_PROP_ACK, ToneGenerator.TONE_PROP_BEEP2)

    override fun onBind(i: Intent?): IBinder? = null
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun click() { try { tone.startTone(tones[(Math.random() * tones.size).toInt()], 70) } catch (e: Throwable) {} }

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel("aljesi", "ALJESI", NotificationManager.IMPORTANCE_LOW))
        startForeground(12, Notification.Builder(this, "aljesi").setContentTitle("𝑨𝑳𝑱𝑬𝑺𝑰")
            .setContentText("اللوحة").setSmallIcon(android.R.drawable.ic_menu_compass).build())
        tone = ToneGenerator(AudioManager.STREAM_MUSIC, 70)
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        addEsp(); addPanel()
    }

    private fun addEsp() {
        val p = WindowManager.LayoutParams(-1, -1,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT)
        wm.addView(EspView(this), p)
    }

    private fun addPanel() {
        val root = FrameLayout(this)
        val gd = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.parseColor("#F2140308"), Color.parseColor("#F23A0716")))
        gd.cornerRadius = dp(16).toFloat(); gd.setStroke(dp(1), Color.parseColor("#C08A3E"))
        root.background = gd
        val im = ImageView(this)
        try { im.setImageDrawable(BitmapDrawable(resources, assets.open("jesi.jpg"))) } catch (e: Throwable) {}
        im.scaleType = ImageView.ScaleType.CENTER_CROP; im.alpha = 0.40f
        root.addView(im, FrameLayout.LayoutParams(-1, -1))
        root.clipToOutline = true

        val col = LinearLayout(this); col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(10), dp(8), dp(10), dp(10))

        val head = LinearLayout(this); head.orientation = LinearLayout.VERTICAL
        val t = TextView(this); t.text = "𝑨𝑳𝑱𝑬𝑺𝑰"; t.setTextColor(Color.parseColor("#E8C36A"))
        t.textSize = 22f; t.gravity = Gravity.CENTER
        head.addView(t)
        val tick = TextView(this)
        tick.text = "🔥 الجيسي لديك لا خوف عليك 💀   •   🔥 الجيسي لديك لا خوف عليك 💀   •   "
        tick.setTextColor(Color.parseColor("#FF5C7A")); tick.textSize = 11f
        tick.isSingleLine = true; tick.ellipsize = TextUtils.TruncateAt.MARQUEE
        tick.marqueeRepeatLimit = -1; tick.isSelected = true; tick.setHorizontallyScrolling(true)
        head.addView(tick)
        head.setOnTouchListener(object : View.OnTouchListener {
            var x0 = 0; var y0 = 0; var tx = 0; var ty = 0
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                val lp = panel?.layoutParams as? WindowManager.LayoutParams ?: return false
                when (e.action) {
                    MotionEvent.ACTION_DOWN -> { x0 = e.rawX.toInt(); y0 = e.rawY.toInt(); tx = lp.x; ty = lp.y; return true }
                    MotionEvent.ACTION_MOVE -> { lp.x = tx + (e.rawX.toInt() - x0); lp.y = ty + (e.rawY.toInt() - y0); wm.updateViewLayout(panel, lp); return true }
                }
                return false
            }
        })
        col.addView(head)

        val b = LinearLayout(this); b.orientation = LinearLayout.VERTICAL
        b.addView(btn("التصويب: واقف") { v ->
            AimService.enabled = !AimService.enabled
            if (AimService.enabled) {
                val i = Intent(this, AimService::class.java)
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
            }
            (v as TextView).text = if (AimService.enabled) "التصويب: شغّال" else "التصويب: واقف"
            click()
        })
        b.addView(btn("إخفاء / إظهار") { body?.visibility = if (body?.visibility == View.VISIBLE) View.GONE else View.VISIBLE; click() })
        b.addView(btn("إغلاق اللوحة") { click(); AimService.enabled = false; stopSelf() })
        col.addView(b)
        body = b
        root.addView(col)

        val lp = WindowManager.LayoutParams(dp(250), -2,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT)
        lp.x = dp(16); lp.y = dp(90)
        panel = root
        wm.addView(root, lp)
    }

    private fun btn(txt: String, f: (View) -> Unit): TextView {
        val v = TextView(this); v.text = txt; v.setTextColor(Color.WHITE); v.textSize = 13f
        v.gravity = Gravity.CENTER; v.setPadding(dp(6), dp(10), dp(6), dp(10))
        val g = GradientDrawable(); g.cornerRadius = dp(10).toFloat()
        g.setColor(Color.parseColor("#6B0F26")); g.setStroke(dp(1), Color.parseColor("#8E6A2E"))
        v.background = g
        val lp = LinearLayout.LayoutParams(-1, -2); lp.topMargin = dp(6); v.layoutParams = lp
        v.setOnClickListener { f(it) }
        return v
    }

    override fun onDestroy() { panel?.let { try { wm.removeView(it) } catch (e: Throwable) {} }; super.onDestroy() }
}

class EspView(c: android.content.Context) : View(c) {
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.parseColor("#B14CFF") }
    private val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.parseColor("#E0A6FF") }
    private val h = android.os.Handler(android.os.Looper.getMainLooper())
    private val r = object : Runnable { override fun run() { invalidate(); h.postDelayed(this, 60) } }
    init { h.post(r) }
    override fun onDraw(canvas: Canvas) {
        if (!AimService.espOn) return
        for (b in AimService.boxes) canvas.drawRect(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(), p)
        AimService.head?.let { canvas.drawCircle(it.x.toFloat(), it.y.toFloat(), 7f, f) }
    }
}
