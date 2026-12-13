package com.aljesi.aljesi

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object Config {
    const val PATH_MAX = "/sdcard/Android/data/com.dts.freefiremax/files/aljesi.cfg"
    const val PATH_TH = "/sdcard/Android/data/com.dts.freefireth/files/aljesi.cfg"

    @Volatile var path = PATH_MAX
    @Volatile var fileOk = false

    @Volatile var base = "https://ino-production.up.railway.app"

    @Volatile var fireX = 0.84f
    @Volatile var fireY = 0.86f
    @Volatile var recoilPx = 12
    @Volatile var cooldown = 120L
    @Volatile var frameMs = 55L

    @Volatile var gain = 1.0f
    @Volatile var maxStep = 260f
    @Volatile var aimCool = 55L
    @Volatile var aimMode = 0
    @Volatile var espScale = 1.0f
    @Volatile var scopeOn = true

    @Volatile var ringX = 0.5f
    @Volatile var ringY = 0.5f
    @Volatile var ringR = 0f

    private fun backup(ctx: Context) = File(ctx.filesDir, "config.json")

    private fun device(): String =
        (Build.MANUFACTURER + "_" + Build.MODEL + "_" + Build.DEVICE)
            .replace(" ", "-").lowercase()

    fun load(ctx: Context) {
        try {
            val f = backup(ctx)
            if (f.exists()) apply(f.readText())
        } catch (_: Throwable) {}
    }

    fun apply(json: String) {
        try {
            val o = JSONObject(json)
            gain = o.optDouble("gain", gain.toDouble()).toFloat().coerceIn(0.3f, 3f)
            maxStep = o.optDouble("max_step", maxStep.toDouble()).toFloat().coerceIn(20f, 800f)
            fireX = o.optDouble("fire_x", fireX.toDouble()).toFloat().coerceIn(0.02f, 0.98f)
            fireY = o.optDouble("fire_y", fireY.toDouble()).toFloat().coerceIn(0.02f, 0.98f)
            recoilPx = o.optInt("recoil_px", recoilPx).coerceIn(0, 60)
            cooldown = o.optLong("cooldown", cooldown).coerceIn(60L, 1000L)
            frameMs = o.optLong("frame_ms", frameMs).coerceIn(40L, 300L)
            aimCool = o.optLong("aim_cool", aimCool).coerceIn(45L, 1000L)
            aimMode = o.optInt("aim_mode", aimMode).coerceIn(0, 1)
            espScale = o.optDouble("esp_scale", espScale.toDouble()).toFloat().coerceIn(0.5f, 2f)
            scopeOn = o.optInt("scope_on", if (scopeOn) 1 else 0) != 0
            ringX = o.optDouble("ring_x", ringX.toDouble()).toFloat().coerceIn(0.02f, 0.98f)
            ringY = o.optDouble("ring_y", ringY.toDouble()).toFloat().coerceIn(0.02f, 0.98f)
            ringR = o.optDouble("ring_r", ringR.toDouble()).toFloat().coerceIn(0f, 0.35f)
        } catch (_: Throwable) {}
    }

    // ---------- ملف الحقن داخل مجلد اللعبة ----------

    fun kvText(): String = buildString {
        appendLine("# ALJESI — ملف ضبط خارجي (نسخة 3)")
        appendLine("# ما بينلمس أي ملف من اللعبة، اللعبة بتتجاهل هالملف تماماً")
        appendLine("# القيم: 0 = إيقاف، 1 = تشغيل")
        appendLine("aim=1")
        appendLine("esp=1")
        appendLine("recoil=1")
        appendLine("scope_on=${if (scopeOn) 1 else 0}")
        appendLine("gain=$gain")
        appendLine("max_step=${maxStep.toInt()}")
        appendLine("aim_cool=$aimCool")
        appendLine("aim_mode=$aimMode")
        appendLine("esp_scale=$espScale")
        appendLine("fire_x=$fireX")
        appendLine("fire_y=$fireY")
        appendLine("recoil_px=$recoilPx")
        appendLine("cooldown=$cooldown")
        appendLine("frame_ms=$frameMs")
        appendLine("ring_x=$ringX")
        appendLine("ring_y=$ringY")
        appendLine("ring_r=$ringR")
    }

    fun applyKv(text: String) {
        try {
            val o = JSONObject()
            for (raw in text.lineSequence()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val i = line.indexOf('=')
                if (i <= 0) continue
                val k = line.substring(0, i).trim()
                val v = line.substring(i + 1).trim()
                when (k) {
                    "scope_on", "aim_mode", "recoil_px", "cooldown", "frame_ms", "max_step" ->
                        o.put(k, v.toIntOrNull() ?: continue)
                    "aim", "esp", "recoil" -> o.put("ui_$k", v.toIntOrNull() ?: continue)
                    else -> o.put(k, v.toDoubleOrNull() ?: continue)
                }
            }
            apply(o.toString())
        } catch (_: Throwable) {}
    }

    fun save(ctx: Context) {
        try { backup(ctx).writeText(kvText()) } catch (_: Throwable) {}
    }

    fun sync(ctx: Context): String = try {
        val url = URL("$base/v1/config?device=${device()}")
        val c = url.openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 8000
        val body = c.inputStream.bufferedReader().readText()
        c.disconnect()
        apply(body)
        "ok"
    } catch (e: Throwable) { "fail" }
}
