package com.aljesi.aljesi

import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

object Config {
    @Volatile var base = "https://ino-production.up.railway.app"
    @Volatile var gain = 1.35f
    @Volatile var maxStep = 170f
    @Volatile var fireX = 0.62f
    @Volatile var fireY = 0.52f
    @Volatile var recoilPx = 14
    @Volatile var cooldown = 260L
    @Volatile var frameMs = 110L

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
            gain = o.optDouble("gain", gain.toDouble()).toFloat()
            maxStep = o.optDouble("max_step", maxStep.toDouble()).toFloat()
            fireX = o.optDouble("fire_x", fireX.toDouble()).toFloat()
            fireY = o.optDouble("fire_y", fireY.toDouble()).toFloat()
            recoilPx = o.optInt("recoil_px", recoilPx)
            cooldown = o.optLong("cooldown", cooldown)
            frameMs = o.optLong("frame_ms", frameMs)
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
        file(ctx).writeText(body)
        "ok"
    } catch (e: Throwable) { "fail" }
}
