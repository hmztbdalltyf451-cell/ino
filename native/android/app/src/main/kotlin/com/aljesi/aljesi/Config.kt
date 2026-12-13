package com.aljesi.aljesi

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object Config {
    @Volatile var base = "https://ino-production.up.railway.app"

    @Volatile var fireX = 0.84f
    @Volatile var fireY = 0.86f
    @Volatile var recoilPx = 12
    @Volatile var cooldown = 110L
    @Volatile var frameMs = 90L

    @Volatile var gain = 1.0f
    @Volatile var maxStep = 260f
    @Volatile var aimCool = 130L
    @Volatile var aimMode = 0
    @Volatile var espScale = 1.0f
    @Volatile var scopeOn = true

    @Volatile var ringX = 0.5f
    @Volatile var ringY = 0.5f
    @Volatile var ringR = 0f

    private fun file(ctx: Context) = File(ctx.filesDir, "config.json")

    private fun device(): String =
        (Build.MANUFACTURER + "_" + Build.MODEL + "_" + Build.DEVICE)
            .replace(" ", "-").lowercase()

    fun load(ctx: Context) {
        try {
            val f = file(ctx)
            if (!f.exists()) return
            apply(f.readText())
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
            aimCool = o.optLong("aim_cool", aimCool).coerceIn(70L, 1000L)
            aimMode = o.optInt("aim_mode", aimMode).coerceIn(0, 1)
            espScale = o.optDouble("esp_scale", espScale.toDouble()).toFloat().coerceIn(0.5f, 2f)
            scopeOn = o.optInt("scope_on", if (scopeOn) 1 else 0) != 0
            ringX = o.optDouble("ring_x", ringX.toDouble()).toFloat().coerceIn(0.02f, 0.98f)
            ringY = o.optDouble("ring_y", ringY.toDouble()).toFloat().coerceIn(0.02f, 0.98f)
            ringR = o.optDouble("ring_r", ringR.toDouble()).toFloat().coerceIn(0f, 0.35f)
        } catch (_: Throwable) {}
    }

    fun save(ctx: Context) {
        try {
            val o = JSONObject()
            o.put("gain", gain)
            o.put("max_step", maxStep)
            o.put("fire_x", fireX)
            o.put("fire_y", fireY)
            o.put("recoil_px", recoilPx)
            o.put("cooldown", cooldown)
            o.put("frame_ms", frameMs)
            o.put("aim_cool", aimCool)
            o.put("aim_mode", aimMode)
            o.put("esp_scale", espScale)
            o.put("scope_on", if (scopeOn) 1 else 0)
            o.put("ring_x", ringX)
            o.put("ring_y", ringY)
            o.put("ring_r", ringR)
            file(ctx).writeText(o.toString())
        } catch (_: Throwable) {}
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
