package com.aljesi.aljesi

import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import rikka.shizuku.Shizuku

class MainActivity : FlutterActivity() {
    private val capReq = 1001
    private val shzReq = 2001
    private val listener = Shizuku.OnRequestPermissionResultListener { _, _ -> }

    override fun onCreate(b: Bundle?) { super.onCreate(b); Shizuku.addRequestPermissionResultListener(listener) }
    override fun onDestroy() { Shizuku.removeRequestPermissionResultListener(listener); super.onDestroy() }

    override fun configureFlutterEngine(engine: FlutterEngine) {
        super.configureFlutterEngine(engine)
        MethodChannel(engine.dartExecutor.binaryMessenger, "aljesi/main").setMethodCallHandler { call, res ->
            when (call.method) {
                "overlay" -> { startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))); res.success(true) }
                "capture" -> { startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), capReq); res.success(true) }
                "shizuku" -> { Shizuku.requestPermission(shzReq); res.success(true) }
                "check" -> res.success(mapOf("overlay" to Settings.canDrawOverlays(this),
                    "shizuku" to (Shizuku.pingBinder() && Shizuku.checkSelfPermission() == 0)))
                "panel" -> {
                    val i = Intent(this, OverlayService::class.java)
                    if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
                    res.success(true)
                }
            }
        }
    }

    override fun onActivityResult(rq: Int, rc: Int, d: Intent?) {
        super.onActivityResult(rq, rc, d)
        if (rq == capReq && rc == Activity.RESULT_OK && d != null) { AimService.resultCode = rc; AimService.resultData = d }
    }
}
