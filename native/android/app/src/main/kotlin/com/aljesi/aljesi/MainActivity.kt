package com.aljesi.aljesi

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import rikka.shizuku.Shizuku

class MainActivity : FlutterActivity() {

    override fun configureFlutterEngine(engine: FlutterEngine) {
        super.configureFlutterEngine(engine)
        MethodChannel(engine.dartExecutor.binaryMessenger, "aljesi/ctrl")
            .setMethodCallHandler { call, res ->
                when (call.method) {
                    "status" -> res.success(state())
                    "askShizuku" -> { askShizuku(); res.success(true) }
                    "askOverlay" -> { askOverlay(); res.success(true) }
                    "hasOverlay" -> res.success(Settings.canDrawOverlays(this))
                    "start" -> { startPanel(); res.success(true) }
                    "stop" -> { stopService(Intent(this, OverlayService::class.java)); res.success(true) }
                    "game" -> { openGame(); res.success(true) }
                    else -> res.notImplemented()
                }
            }
    }

    private fun state(): String = try {
        when {
            !Shizuku.pingBinder() -> "off"
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> "ok"
            else -> "ask"
        }
    } catch (t: Throwable) { "off" }

    private fun askShizuku() {
        try {
            if (Shizuku.pingBinder() &&
                Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                Shizuku.requestPermission(7)
            }
        } catch (_: Throwable) {}
    }

    private fun askOverlay() {
        try {
            if (!Settings.canDrawOverlays(this)) {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:$packageName")))
            }
        } catch (_: Throwable) {}
    }

    private fun startPanel() {
        val i = Intent(this, OverlayService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }

    private fun openGame() {
        for (p in listOf("com.dts.freefireth", "com.dts.freefiremax")) {
            val i = packageManager.getLaunchIntentForPackage(p)
            if (i != null) {
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                startActivity(i)
                return
            }
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW,
                Uri.parse("market://search?q=Free+Fire")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Throwable) {}
    }
}
