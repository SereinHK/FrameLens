package com.framelens

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.framelens.ui.MainScreen
import com.framelens.ui.SamplerController
import com.framelens.ui.FrameLensTheme
import rikka.shizuku.Shizuku

/**
 * The main screen host.
 *
 * All state lives in [SamplerController]; this class only wires the Shizuku
 * lifecycle callbacks into it, because those arrive on the app's main thread and
 * need to outlive recomposition.
 *
 * The measurement path is untouched by the UI redesign: Shizuku binds
 * service/SamplerUserService, which does the sampling in its own process.
 */
class MainActivity : ComponentActivity() {

    private lateinit var controller: SamplerController

    /** Set while the user is off granting the overlay permission. */
    private var pendingOverlay = false

    private val permissionListener = Shizuku.OnRequestPermissionResultListener { code, result ->
        if (code == REQ_SHIZUKU) {
            if (result == PackageManager.PERMISSION_GRANTED) {
                controller.refreshShizuku()
            } else {
                toast("已拒绝 Shizuku 授权")
            }
        }
    }

    private val binderReceived = Shizuku.OnBinderReceivedListener { controller.refreshShizuku() }
    private val binderDead = Shizuku.OnBinderDeadListener { controller.refreshShizuku() }

    companion object {
        private const val REQ_SHIZUKU = 1001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        controller = SamplerController(this, lifecycleScope)

        Shizuku.addRequestPermissionResultListener(permissionListener)
        Shizuku.addBinderReceivedListenerSticky(binderReceived)
        Shizuku.addBinderDeadListener(binderDead)

        setContent {
            FrameLensTheme {
                val live by controller.live.collectAsState()
                val state by controller.shizukuState.collectAsState()
                val message by controller.message.collectAsState()
                var overlayShowing by remember { mutableStateOf(OverlayService.isShowing) }

                MainScreen(
                    controller = controller,
                    live = live,
                    shizukuState = state,
                    message = message,
                    overlayShowing = overlayShowing,
                    onOpenSessions = {
                        startActivity(Intent(this, SessionsActivity::class.java))
                    },
                    onRequestShizuku = {
                        // "Not running" and "needs permission" are different
                        // problems: the first can only be solved inside Shizuku's
                        // own UI, the second by a dialog this app can raise.
                        if (state == SamplerController.ShizukuState.NEEDS_PERMISSION) {
                            controller.requestPermission(REQ_SHIZUKU)
                        } else {
                            controller.openShizukuApp()
                        }
                    },
                    onToggleOverlay = { overlayShowing = toggleOverlay() },
                    onToast = { toast(it) }
                )
            }
        }

        controller.refreshShizuku()
        // Ask up front rather than waiting for a tap: once the user is in a game
        // with the overlay up, a missing permission would only surface as a failed
        // toggle with no dialog left to answer.
        if (controller.shizukuState.value == SamplerController.ShizukuState.NEEDS_PERMISSION) {
            controller.requestPermission(REQ_SHIZUKU)
        }
    }

    override fun onResume() {
        super.onResume()
        // Coming back from the overlay-permission page: finish what was asked for
        // instead of making the user find the button again.
        if (pendingOverlay && canDrawOverlays()) {
            pendingOverlay = false
            controller.setOverlayVisible(true)
        }
        controller.refreshShizuku()
    }

    override fun onDestroy() {
        super.onDestroy()
        Shizuku.removeRequestPermissionResultListener(permissionListener)
        Shizuku.removeBinderReceivedListener(binderReceived)
        Shizuku.removeBinderDeadListener(binderDead)
        controller.unbind()
    }

    /** @return whether the overlay is showing afterwards. */
    private fun toggleOverlay(): Boolean {
        if (OverlayService.isShowing) {
            controller.setOverlayVisible(false)
            return false
        }
        if (!canDrawOverlays()) {
            pendingOverlay = true
            toast("请先允许「显示在其他应用上层」")
            try {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                )
            } catch (t: Throwable) {
                pendingOverlay = false
                toast("无法打开权限页: ${t.message}")
            }
            return false
        }
        controller.setOverlayVisible(true)
        return true
    }

    private fun canDrawOverlays(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) Settings.canDrawOverlays(this) else true

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
}
