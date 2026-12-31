package com.watermelon.player

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private val vm: AppVm by viewModels()
    private val audioPerm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
    private val askPerms = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (it[audioPerm] == true) vm.loadLibrary()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { WatermelonTheme(vm.style) { WatermelonApp(vm) { requestAccess() } } }
        if (ContextCompat.checkSelfPermission(this, audioPerm) == PackageManager.PERMISSION_GRANTED) vm.loadLibrary() else requestAccess()
        handle(intent)
        vm.startSharingIfEnabled()
    }
    override fun onResume() { super.onResume(); vm.refreshDuck() } // (re)start the dialogue-ducking service while the app is visible
    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handle(intent) }
    private fun handle(i: Intent?) { if (i?.action == Intent.ACTION_VIEW) i.data?.let { vm.playUri(it) } }

    private fun requestAccess() {
        val p = mutableListOf(audioPerm)
        if (Build.VERSION.SDK_INT >= 33) { p += Manifest.permission.POST_NOTIFICATIONS; p += Manifest.permission.READ_MEDIA_VIDEO }
        askPerms.launch(p.toTypedArray())
    }
}
