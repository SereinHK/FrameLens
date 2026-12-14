package com.framelens.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import com.framelens.BuildConfig
import com.framelens.ISamplerService
import com.framelens.OverlayService
import com.framelens.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku

/**
 * Everything the main screen needs to know, as observable state.
 *
 * The measurement itself is unchanged: this class only wraps the Shizuku
 * UserService binding and the scalar polling that were already validated on
 * device, so the Compose screens have something to render. No sampling logic
 * lives here - it still runs in the UserService process.
 */
class SamplerController(
    private val context: Context,
    private val scope: CoroutineScope
) {

    /** A snapshot of the live readout. */
    data class Live(
        val connected: Boolean = false,
        val uid: Int? = null,
        val running: Boolean = false,
        val fps: Double = 0.0,
        val frameMs: Double = 0.0,
        val refreshHz: Double = 0.0,
        val frames: Int = 0,
        val samples: Int = 0,
        val layer: String = "",
        val error: String = "",
        /** Frames in the last completed second; 0 while the screen is static. */
        val inWindow: Int = 0
    )

    private val _live = MutableStateFlow(Live())
    val live: StateFlow<Live> = _live.asStateFlow()

    /** Last start() failure, shown under the buttons. */
    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message.asStateFlow()

    private val _shizukuState = MutableStateFlow(ShizukuState.UNKNOWN)
    val shizukuState: StateFlow<ShizukuState> = _shizukuState.asStateFlow()

    enum class ShizukuState { UNKNOWN, NOT_RUNNING, NEEDS_PERMISSION, READY }

    companion object {
        /** The manager's package name, and the legacy one some builds used. */
        private val SHIZUKU_PACKAGES = listOf(
            "moe.shizuku.privileged.api",
            "moe.shizuku.redirect"
        )
    }

    private var service: ISamplerService? = null
    private var pollJob: Job? = null

    private val args: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, com.framelens.service.SamplerUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("sampler")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            service = if (binder != null && binder.pingBinder()) {
                ISamplerService.Stub.asInterface(binder)
            } else null
            val uid = try { service?.uid } catch (_: Throwable) { null }
            _live.value = _live.value.copy(connected = service != null, uid = uid)
            startPolling()
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
            stopPolling()
            _live.value = _live.value.copy(connected = false, running = false)
        }
    }

    // ---------------- Shizuku ----------------

    fun refreshShizuku() {
        _shizukuState.value = when {
            !pingOk() -> ShizukuState.NOT_RUNNING
            !hasPermission() -> ShizukuState.NEEDS_PERMISSION
            else -> ShizukuState.READY
        }
        if (_shizukuState.value == ShizukuState.READY) bind()
    }

    private fun pingOk(): Boolean = try {
        Shizuku.pingBinder() && Shizuku.getVersion() >= 11
    } catch (_: Throwable) {
        false
    }

    fun hasPermission(): Boolean = try {
        Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun requestPermission(code: Int) {
        try {
            Shizuku.requestPermission(code)
        } catch (t: Throwable) {
            _message.value = "请求授权失败: ${t.message}"
        }
    }

    /**
     * Open the Shizuku app.
     *
     * Shizuku stops when the device reboots and can only be started from its own
     * UI, so the app cannot fix a missing Shizuku itself - the useful thing it can
     * do is take the user to the screen where the button is.
     */
    fun openShizukuApp() {
        for (pkg in SHIZUKU_PACKAGES) {
            val intent = context.packageManager.getLaunchIntentForPackage(pkg)
            if (intent != null) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try {
                    context.startActivity(intent)
                    return
                } catch (_: Throwable) {
                }
            }
        }
        _message.value = "未找到 Shizuku 应用"
    }

    private fun bind() {
        if (!pingOk() || !hasPermission()) return
        try {
            Shizuku.bindUserService(args, connection)
        } catch (t: Throwable) {
            _message.value = "绑定失败: ${t.message}"
        }
    }

    fun unbind() {
        try {
            Shizuku.unbindUserService(args, connection, true)
        } catch (_: Throwable) {
        }
        service = null
        stopPolling()
    }

    // ---------------- capture ----------------
    //
    // No start/stop here. Starting a capture from the activity cannot work: the
    // activity coming forward backgrounds the game, the game stops rendering, and the
    // layer reports an empty ring buffer - so the call always failed. Capture is
    // controlled from the overlay, which floats above the game and has its own Shizuku
    // binding for exactly that reason. These methods were left over from the removed
    // in-app button and had no callers.

    fun setOverlayVisible(visible: Boolean) {
        val action = if (visible) OverlayService.ACTION_SHOW else OverlayService.ACTION_HIDE
        context.startService(Intent(context, OverlayService::class.java).setAction(action))
    }

    /**
     * Ask the UserService which frame-rate sources this device actually exposes.
     *
     * Runs off the main thread: the probe shells out to `service call` and touches
     * a dozen sysfs nodes, several of which block briefly when denied.
     */
    fun probeSources(onResult: (String) -> Unit) {
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                try {
                    service?.probeSources() ?: "未连接：先授权 Shizuku"
                } catch (t: Throwable) {
                    "调用失败: ${t.message}"
                }
            }
            onResult(text)
        }
    }

    fun rememberPackage(pkg: String) {
        context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
            .edit().putString(Prefs.KEY_PACKAGE, pkg.trim()).apply()
    }

    fun savedPackage(): String =
        context.getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
            .getString(Prefs.KEY_PACKAGE, "").orEmpty()

    // ---------------- polling ----------------

    private fun startPolling() {
        if (pollJob != null) return
        pollJob = scope.launch {
            while (isActive) {
                val svc = service
                if (svc != null) {
                    val snap = withContext(Dispatchers.IO) {
                        try {
                            Live(
                                connected = true,
                                uid = svc.uid,
                                running = svc.isRunning,
                                fps = svc.fps,
                                frameMs = svc.frameTimeMs,
                                refreshHz = svc.refreshRate,
                                frames = svc.frameCount,
                                samples = svc.sampleCount,
                                layer = svc.layer,
                                error = svc.lastError,
                                inWindow = svc.framesInWindow
                            )
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    if (snap != null) _live.value = snap
                }
                delay(1000)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }
}
