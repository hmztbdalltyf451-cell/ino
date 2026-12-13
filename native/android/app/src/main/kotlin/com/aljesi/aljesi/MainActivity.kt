package com.aljesi.aljesi

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import rikka.shizuku.Shizuku

class MainActivity : FlutterActivity() {

    private val capReq = 1001
    private val notifReq = 1002

    override fun configureFlutterEngine(engine: FlutterEngine) {
        super.configureFlutterEngine(engine)
        MethodChannel(engine.dartExecutor.binaryMessenger, "aljesi/ctrl")
            .setMethodCallHandler { call, res ->
                when (call.method) {
                    "status" -> res.success(state())
                    "askShizuku" -> { askShizuku(); res.success(true) }
                    "askOverlay" -> { askOverlay(); res.success(true) }
                    "askFiles" -> { askFiles(); res.success(true) }
                    "hasFiles" -> res.success(hasFiles())
                    "hasOverlay" -> res.success(Settings.canDrawOverlays(this))
                    "start" -> { startPanel(); res.success(true) }
                    "stop" -> { stopService(Intent(this, OverlayService::class.java)); res.success(true) }
                    "game" -> { openGame(); res.success(true) }
                    "device" -> res.success(deviceTag())
                    "sync" -> {
                        Thread {
                            val r = try { Config.sync(this) } catch (_: Throwable) { "fail" }
                            runOnUiThread { res.success(r) }
                        }.start()
                    }
                    "applyConfig" -> {
                        Config.apply(call.argument<String>("json") ?: "")
                        res.success(true)
                    }
                    "saveConfig" -> {
                        Config.save(this)
                        res.success(true)
                    }
                    else -> res.notImplemented()
                }
            }
    }

    private fun hasFiles(): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager() else true

    private fun deviceTag(): String = try {
        (Build.MANUFACTURER + "_" + Build.MODEL + "_" + Build.DEVICE)
            .replace(" ", "-").lowercase()
    } catch (_: Throwable) { "unknown" }

    private fun state(): String = try {
        when {
            !Shizuku.pingBinder() -> "off"
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> "ok"
            else -> "ask"
        }
    } catch (_: Throwable) { "off" }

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
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName"))
                )
            }
        } catch (_: Throwable) {}
    }

    private fun askFiles() {
        if (Build.VERSION.SDK_INT < 30) return
        try {
            startActivity(Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                Uri.parse("package:$packageName")))
        } catch (_: Throwable) {
            try { startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) } catch (_: Throwable) {}
        }
    }

    private fun startPanel() {
        if (OverlayService.live) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), notifReq)
        }
        try {
            val mgr = getSystemService(MediaProjectionManager::class.java)
            startActivityForResult(mgr.createScreenCaptureIntent(), capReq)
        } catch (_: Throwable) {}
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != capReq) return
        if (resultCode != Activity.RESULT_OK || data == null) return
        val i = Intent(this, OverlayService::class.java)
        i.putExtra("code", resultCode)
        i.putExtra("data", data)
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
