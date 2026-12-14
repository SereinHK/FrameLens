package com.framelens

import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import com.framelens.service.ThermalZones
import com.framelens.ui.OverlayPanel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import java.io.File
import kotlin.math.abs

/**
 * Floating frame-rate readout drawn over whatever is on screen.
 *
 * It binds to Shizuku independently of MainActivity: once capture has been
 * started, the user switches to the game and the activity is no longer visible,
 * so the overlay cannot rely on the activity staying alive. Both this service and
 * the activity talk to the same Shizuku UserService instance.
 *
 * The panel is built from plain views, NOT Compose. That is a deliberate reversal:
 * a Compose version was written and behaved correctly in every inspectable way -
 * the poll loop logged the right values, sessions were written, the binding was
 * live - while the panel never repainted, because a TYPE_APPLICATION_OVERLAY
 * window has no Activity to drive a frame clock. See ui/OverlayPanel for the full
 * account.
 *
 * Four things here are load-bearing, each fixed after a real failure:
 *
 *  - FOREGROUND, or the process is reclaimed as soon as the app is backgrounded,
 *    which is the entire time the overlay is in use. The window vanished with the
 *    process, no crash was logged, and the button appeared dead because it no
 *    longer existed.
 *  - NO FLAG_LAYOUT_NO_LIMITS. That flag lifts the window-bounds clamp, and with
 *    an unclamped drag the panel could be pushed off the right edge and the
 *    position was then saved, so every later launch restored an invisible window.
 *  - Bounds for clamping are read fresh on every drag and on rotation. Caching
 *    them meant that after a game switched to landscape the clamp still believed
 *    the screen was portrait-width, so the panel could not reach the right side.
 *  - The binding is retried from the poll loop. Reinstalling the app drops the
 *    UserService binding while the overlay keeps running, and without a retry the
 *    panel stays alive but its capture button silently does nothing.
 */
class OverlayService : Service() {

    companion object {
        const val ACTION_SHOW = "com.framelens.overlay.SHOW"
        const val ACTION_HIDE = "com.framelens.overlay.HIDE"

        private const val TAG = "FrameLens-Overlay"

        /** Window placement; separate from the shared target prefs. */
        private const val PREFS = "overlay"
        private const val KEY_X = "x"
        private const val KEY_Y = "y"
        private const val KEY_COMPACT = "compact"

        /**
         * Bumped when the stock position changes, so an install that previously
         * saved a position drops it instead of restoring one that may sit on top
         * of the activity's own text.
         */
        private const val KEY_VERSION = "placement_version"
        private const val PLACEMENT_VERSION = 5

        /** Pointer travel that separates a drag from a tap. */
        private const val DRAG_SLOP = 12f

        /** Fallback panel size before the first layout pass. */
        private const val VIEW_W_GUESS = 380
        private const val VIEW_H_GUESS = 170

        /**
         * How long another app must hold the foreground before a capture ends.
         *
         * A single poll is far too twitchy: permission dialogs, the notification
         * shade and the recents gesture all take the foreground for a moment without
         * the user having left. Five seconds is longer than those and much shorter
         * than a real app switch.
         */
        private const val LEAVE_GRACE_MS = 5_000L

        /** Polls between leave checks, at a 500ms poll: four ticks is two seconds. */
        private const val LEAVE_CHECK_TICKS = 4

        /**
         * Foreground packages that do not mean the user left the target.
         *
         * System UI surfaces are transient by nature and the user is still in the
         * game behind them, so they must not end a session. Anything not in this list
         * - a launcher, another game, a chat app - is a genuine switch.
         */
        private val TRANSIENT_PACKAGES = setOf(
            "com.android.systemui",
            "android",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.settings",
            "com.android.packageinstaller"
        )

        @Volatile
        var isShowing: Boolean = false
            private set
    }

    /** Everything the panel draws. */
    private data class Readout(
        val fps: Double = 0.0,
        val frameMs: Double = 0.0,
        val refreshHz: Double = 0.0,
        val frames: Int = 0,
        val inWindow: Int = 0,
        val capturing: Boolean = false,
        val temps: String = "",
        val markers: Int = 0,
        /**
         * Percentage of recent frames that missed their deadline.
         *
         * Carried alongside the rate because the rate cannot express a stutter: one
         * dropped frame in 120 shifts the average by about 1 fps, which is invisible
         * on a readout, while that frame stays on screen twice as long and is obvious
         * to the player. Without this the panel reports a steady "121" straight
         * through the stutter being complained about.
         */
        val jank: Double = 0.0
    )

    private var panel: OverlayPanel? = null
    private var panelView: View? = null
    private var windowManager: WindowManager? = null
    private var params: WindowManager.LayoutParams? = null
    private var prefs: SharedPreferences? = null
    private var compact = false

    /** Screen size as of the last check, used to rescale on rotation. */
    private var lastW = 0
    private var lastH = 0

    /** Target of the running capture, for the leave-detection check. */
    @Volatile private var targetPackage: String = ""

    /** When a foreign app was first seen in the foreground, or 0 when none is. */
    @Volatile private var foreignSinceMs: Long = 0L

    /** Poll counter for the slower leave-detection cadence. */
    private var leaveTick = 0

    private var service: ISamplerService? = null
    private var pollJob: Job? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** For hopping to the main thread from callers that have no Looper. */
    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            bound = false
            service = if (binder != null && binder.pingBinder()) {
                ISamplerService.Stub.asInterface(binder)
            } else null
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            service = null
        }
    }

    /** True between bindUserService() and its callback, to avoid binding twice. */
    @Volatile private var bound = false

    private val userServiceArgs: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, com.framelens.service.SamplerUserService::class.java.name)
        )
            .daemon(false)
            .processNameSuffix("sampler")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_HIDE -> {
                hide()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> show()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        hide()
        scope.cancel()
        super.onDestroy()
    }

    // ---------------- window ----------------

    private fun show() {
        if (panelView != null) return

        if (!canDrawOverlays()) {
            toast("请先授予「显示在其他应用之上」权限")
            stopSelf()
            return
        }

        val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // Stock position: top right, below the status bar. Raw pixels rather than
        // a screen fraction, because the panel is a fixed-size box.
        screenBounds().let {
            lastW = it[0]
            lastH = it[1]
        }
        val stockX = (lastW - VIEW_W_GUESS - 24).coerceAtLeast(16)
        val stockY = 150
        if (prefs?.getInt(KEY_VERSION, 0) != PLACEMENT_VERSION) {
            prefs?.edit()
                ?.putInt(KEY_X, stockX)
                ?.putInt(KEY_Y, stockY)
                ?.putInt(KEY_VERSION, PLACEMENT_VERSION)
                ?.apply()
        }

        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // Clamped on the way in as well as on the way out: a position saved by
            // an older build, or on a larger screen, must not be restored blind.
            val c = clampToScreen(
                prefs?.getInt(KEY_X, stockX) ?: stockX,
                prefs?.getInt(KEY_Y, stockY) ?: stockY,
                VIEW_W_GUESS,
                VIEW_H_GUESS
            )
            x = c[0]
            y = c[1]
        }

        val newPanel = OverlayPanel(this)
        val view = newPanel.root
        // Default to the minimal pill: a first run shows what the overlay is for
        // without covering a quarter of the screen. The expanded reading is opt-in
        // and remembered.
        compact = prefs?.getBoolean(KEY_COMPACT, true) != false

        attachTouch(view, newPanel, p, wm)

        try {
            wm.addView(view, p)
        } catch (t: Throwable) {
            toast("悬浮窗创建失败: ${t.message}")
            stopSelf()
            return
        }

        // Re-clamp once the real panel size is known: a no-op when the position is
        // already reachable, so a panel the user placed deliberately stays put.
        view.post {
            val w = if (view.width > 0) view.width else VIEW_W_GUESS
            val h = if (view.height > 0) view.height else VIEW_H_GUESS
            // Logged because the window's layout params are not the panel's
            // on-screen rectangle: with a wrap-content window the content can sit
            // inside it with an offset, so x/y alone cannot tell a reader - or a
            // test - where the panel actually is.
            val loc = IntArray(2)
            view.getLocationOnScreen(loc)
            // The pill's rectangle is logged because it is the control: a test that
            // wants to press "start" needs the on-screen position, and that cannot be
            // derived from the layout params.
            val ploc = IntArray(2)
            newPanel.pill.getLocationOnScreen(ploc)
            android.util.Log.i(
                TAG,
                "panel params=(${p.x},${p.y}) onScreen=(${loc[0]},${loc[1]}) size=${w}x${h} " +
                    "pill=(${ploc[0]},${ploc[1]}) ${newPanel.pill.width}x${newPanel.pill.height}"
            )
            val c = clampToScreen(p.x, p.y, w, h)
            if (c[0] != p.x || c[1] != p.y) {
                p.x = c[0]
                p.y = c[1]
                try {
                    wm.updateViewLayout(view, p)
                } catch (_: Throwable) {
                }
                prefs?.edit()?.putInt(KEY_X, c[0])?.putInt(KEY_Y, c[1])?.apply()
            }
        }

        panel = newPanel
        panelView = view
        windowManager = wm
        params = p
        isShowing = true

        // Foreground, or the process is reclaimed the moment the app is
        // backgrounded - which is the whole time the overlay is in use.
        OverlayNotification.ensureChannel(this)
        startForeground(OverlayNotification.NOTIFICATION_ID, OverlayNotification.build(this))

        // The poll loop, not the connection callback, drives reconnection: it runs
        // whether or not the binding exists and calls bindSampler() while the
        // service is missing. Starting it here means a failed first bind is
        // retried instead of leaving the panel permanently inert.
        startPolling()
        bindSampler()

        // One-shot self-check. Leave-detection is invisible until it fires, so if the
        // foreground lookup is broken there is nothing to observe: the check simply
        // never triggers and the capture runs to its full length with no indication
        // why. Reporting the lookup once at startup makes that failure visible
        // immediately rather than only in hindsight.
        scope.launch {
            delay(3000)
            val svc = service ?: return@launch
            val fg = withContext(Dispatchers.IO) {
                try {
                    svc.foregroundPackage.orEmpty()
                } catch (_: Throwable) {
                    ""
                }
            }
            android.util.Log.i(TAG, "self-check: foreground='$fg' (leave-detection ${if (fg.isEmpty()) "UNAVAILABLE" else "ready"})")
        }
    }

    private fun hide() {
        isShowing = false
        stopPolling()
        unbindSampler()
        val v = panelView ?: return
        try {
            windowManager?.removeView(v)
        } catch (_: Throwable) {
        }
        panel = null
        panelView = null
        windowManager = null
        params = null
    }

    /**
     * Touch routing for the whole panel, decided by where the press lands.
     *
     * A press that starts over the capture button toggles the capture; one that
     * never travels and starts anywhere else collapses the panel; travel means a
     * drag. Doing the hit-test here rather than on the button is what makes the
     * whole button rectangle pressable - and it avoids stacking a tap detector and
     * a drag detector on one view, which is how the button previously ended up
     * swallowing its own clicks.
     */
    private fun attachTouch(
        view: View,
        panel: OverlayPanel,
        p: WindowManager.LayoutParams,
        wm: WindowManager
    ) {
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var onPill = false
        var onChevron = false
        var onMarker = false

        /**
         * Is the press inside this view?
         *
         * Every target is hit-tested here rather than given its own touch listener,
         * because stacked detectors swallow each other's events - the reason an
         * earlier capture button appeared dead.
         */
        fun hits(v: View, rawX: Float, rawY: Float): Boolean {
            if (v.width == 0 || v.visibility != View.VISIBLE) return false
            val loc = IntArray(2)
            v.getLocationOnScreen(loc)
            return rawX >= loc[0] && rawX <= loc[0] + v.width &&
                rawY >= loc[1] && rawY <= loc[1] + v.height
        }

        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = p.x
                    startY = p.y
                    dragging = false
                    // Most specific region first. The chevron sits inside the pill, so
                    // testing the pill's bounds first would swallow it.
                    onMarker = hits(panel.marker, e.rawX, e.rawY)
                    onChevron = !onMarker && hits(panel.chevron, e.rawX, e.rawY)
                    onPill = !onMarker && !onChevron && hits(panel.pill, e.rawX, e.rawY)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > DRAG_SLOP || abs(dy) > DRAG_SLOP)) dragging = true
                    if (dragging) {
                        // Bounds are read per move, not cached: the game may have
                        // switched the display to landscape since, and a stale
                        // portrait width is what previously stopped the panel short
                        // of the right-hand edge.
                        val c = clampToScreen(
                            startX + dx.toInt(),
                            startY + dy.toInt(),
                            view.width,
                            view.height
                        )
                        p.x = c[0]
                        p.y = c[1]
                        try {
                            wm.updateViewLayout(view, p)
                        } catch (_: Throwable) {
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) {
                        prefs?.edit()?.putInt(KEY_X, p.x)?.putInt(KEY_Y, p.y)?.apply()
                    } else if (onMarker) {
                        markEvent()
                    } else if (onChevron) {
                        toggleExpanded()
                    } else if (onPill || !compact) {
                        // The pill's rate area starts and stops a capture - the action
                        // taken dozens of times a session, so it gets the large target.
                        // A press anywhere else in the expanded block also toggles,
                        // which keeps the previous behaviour discoverable.
                        toggleCapture()
                    }
                    dragging = false
                    onPill = false
                    onChevron = false
                    onMarker = false
                    true
                }
                else -> true
            }
        }
    }

    /** Show or hide the detailed readout, and remember the choice. */
    private fun toggleExpanded() {
        compact = !compact
        prefs?.edit()?.putBoolean(KEY_COMPACT, compact)?.apply()
        pushReadout()
    }

    // ---------------- clamping ----------------

    /**
     * Re-place the panel when the screen dimensions change.
     *
     * This is not optional. A game that switches to landscape and back leaves the
     * window parameters holding a position that was legal in the previous
     * orientation: a panel created in landscape at x=2288 is entirely off-screen
     * once the display returns to a 1240px-wide portrait, and nothing else
     * re-clamps it, so the overlay is simply gone.
     *
     * The position is carried over proportionally rather than clamped in place - a
     * panel parked near the right edge in landscape should stay near the right edge
     * in portrait, not jump to the left.
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)

        val v = panelView ?: return
        val p = params ?: return
        val wm = windowManager ?: return

        val w = if (v.width > 0) v.width else VIEW_W_GUESS
        val h = if (v.height > 0) v.height else VIEW_H_GUESS

        val bounds = screenBounds()
        val newW = bounds[0]
        val newH = bounds[1]

        val nx = if (lastW > 0) (p.x.toFloat() / lastW * newW).toInt() else p.x
        val ny = if (lastH > 0) (p.y.toFloat() / lastH * newH).toInt() else p.y

        lastW = newW
        lastH = newH

        val c = clampToScreen(nx, ny, w, h)
        if (c[0] == p.x && c[1] == p.y) return
        p.x = c[0]
        p.y = c[1]
        try {
            wm.updateViewLayout(v, p)
        } catch (_: Throwable) {
        }
        prefs?.edit()?.putInt(KEY_X, p.x)?.putInt(KEY_Y, p.y)?.apply()
    }

    /**
     * Screen size for clamping, read fresh every time.
     *
     * getCurrentWindowMetrics reflects the current rotation and includes the
     * cutout; resources.displayMetrics is the fallback for older releases.
     */
    private fun screenBounds(): IntArray {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
                val b = wm.currentWindowMetrics.bounds
                return intArrayOf(b.width(), b.height())
            } catch (_: Throwable) {
            }
        }
        val m = resources.displayMetrics
        return intArrayOf(m.widthPixels, m.heightPixels)
    }

    /**
     * Nudge the panel back into view if it has drifted out of bounds.
     *
     * Returns the values unchanged when they are already reachable, so this does
     * not fight the user.
     */
    private fun clampToScreen(x: Int, y: Int, w: Int, h: Int): IntArray {
        val b = screenBounds()
        val maxX = (b[0] - w).coerceAtLeast(0)
        val maxY = (b[1] - h).coerceAtLeast(0)
        return intArrayOf(x.coerceIn(0, maxX), y.coerceIn(0, maxY))
    }

    private fun canDrawOverlays(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            android.provider.Settings.canDrawOverlays(this)
        } else {
            true
        }

    // ---------------- Shizuku ----------------

    private fun shizukuReady(): Boolean =
        try {
            Shizuku.pingBinder() && Shizuku.getVersion() >= 11 &&
                Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
        } catch (_: Throwable) {
            false
        }

    private fun bindSampler() {
        if (!shizukuReady()) {
            // The overlay outlives the activity that started it, so it has to be
            // able to recover on its own rather than only at show() time.
            return
        }
        if (service != null || bound) return
        bound = true
        try {
            Shizuku.bindUserService(userServiceArgs, connection)
        } catch (t: Throwable) {
            bound = false
        }
    }

    private fun unbindSampler() {
        try {
            Shizuku.unbindUserService(userServiceArgs, connection, true)
        } catch (_: Throwable) {
        }
        bound = false
        service = null
    }

    // ---------------- capture control ----------------

    /**
     * Start or stop a capture without leaving the current app.
     *
     * This is the whole reason the button sits on the overlay: tapping "start" in
     * the activity brings the activity to the front, which pushes the game to the
     * background, which stops it rendering - and a layer that is not rendering
     * reports an empty ring buffer, so layer resolution fails. Controlling the
     * capture from a window that floats above the game is what makes the
     * measurement possible at all.
     */
    private fun toggleCapture() {
        val svc = service
        if (svc == null) {
            toast("Shizuku 未连接")
            return
        }

        val running = try { svc.isRunning } catch (_: Throwable) { false }
        if (running) {
            try { svc.stop() } catch (_: Throwable) {}
            toast("已停止")
            return
        }

        val pkg = getSharedPreferences(Prefs.NAME, Context.MODE_PRIVATE)
            .getString(Prefs.KEY_PACKAGE, "").orEmpty()
        if (pkg.isEmpty()) {
            toast("请先在 FrameLens 里填写目标包名")
            return
        }

        val err = try {
            svc.start(pkg, 1000)
        } catch (t: Throwable) {
            "调用失败: ${t.message}"
        }
        if (!err.isNullOrEmpty()) {
            // A refusal is expected when the target is not currently rendering,
            // and saying so is more useful than a panel that looks unchanged.
            toast(err)
            return
        }
        // Remembered so the poll loop can tell whether the user is still in the app
        // being measured.
        targetPackage = pkg
        foreignSinceMs = 0L
        toast("开始采集")
    }

    /**
     * End the capture if the user has moved to another app.
     *
     * This is not cosmetic. The frame reader follows a layer owned by the target; once
     * that app is backgrounded the layer stops producing frames while the session
     * keeps running, so the tail of the file describes whatever is on screen instead
     * and the session's averages silently absorb it. Ending the session at the moment
     * of the switch keeps the recording honest without the user having to notice.
     *
     * Deliberately conservative: a single observation is not enough, because
     * permission dialogs, the notification shade and the recents gesture all take the
     * foreground briefly while the user is still in the game.
     */
    private fun checkStillInTarget(svc: ISamplerService) {
        if (targetPackage.isEmpty()) return

        val fg = try {
            svc.foregroundPackage.orEmpty()
        } catch (_: Throwable) {
            ""
        }

        // An unreadable foreground is not evidence of anything.
        if (fg.isEmpty()) {
            foreignSinceMs = 0L
            return
        }
        if (fg == targetPackage || fg in TRANSIENT_PACKAGES) {
            foreignSinceMs = 0L
            return
        }

        val now = System.currentTimeMillis()
        if (foreignSinceMs == 0L) {
            foreignSinceMs = now
            return
        }
        if (now - foreignSinceMs < LEAVE_GRACE_MS) return

        // Sustained: the user really did leave.
        foreignSinceMs = 0L
        try {
            svc.stop()
        } catch (_: Throwable) {
        }
        val left = fg
        targetPackage = ""
        toast("已离开目标应用（$left），录制已结束")
    }

    /**
     * Put a marker on the timeline at the moment the user pressed the strip.
     *
     * The value is that the user is the only witness to what the frame rate was
     * doing and why. A dip during a firefight and a dip while running across open
     * ground look identical in the numbers, and this session's own data contains a
     * stutter that peaks in the first minute while the device is coldest - a
     * pattern no thermal explanation covers.
     */
    private fun markEvent() {
        val svc = service
        if (svc == null) {
            toast("Shizuku 未连接")
            return
        }
        val n = try {
            svc.markEvent()
        } catch (t: Throwable) {
            -1
        }
        if (n < 0) {
            toast("标记失败：未在采集中")
            return
        }
        // Refreshed immediately rather than waiting for the next poll, so the count
        // on the strip confirms the press registered - the strip is used without
        // looking at it, and silent failure is indistinguishable from a missed tap.
        lastReadout = lastReadout.copy(markers = n)
        pushReadout()
        toast("已标记 #$n")
    }

    /** Repaint the panel from the last reading. Safe to call at any time. */
    private fun pushReadout() {
        val p = panel ?: return
        val r = lastReadout
        p.update(
            r.fps, r.frameMs, r.refreshHz, r.frames, r.inWindow,
            r.capturing, r.temps, compact, r.markers, r.jank
        )
        // Recording is signalled by fading the panel rather than by a caption. It is
        // the cheapest state change there is - no extra view, no extra width - and it
        // also reduces the overlay's visual weight exactly while the user is playing.
        panelView?.alpha = if (r.capturing) 0.55f else 1f
    }

    // ---------------- values ----------------

    private var lastReadout = Readout()

    private fun startPolling() {
        if (pollJob != null) return
        pollJob = scope.launch {
            // Resolving the thermal zones walks ~200 sysfs entries, so it happens
            // once on the IO dispatcher; afterwards only three files are read.
            withContext(Dispatchers.IO) { ThermalZones.resolve() }
            while (isActive) {
                val svc = service
                if (svc == null) {
                    // Recover the binding if it was lost while the overlay stayed up.
                    bindSampler()
                } else {
                    val snap = withContext(Dispatchers.IO) {
                        try {
                            Readout(
                                fps = svc.fps,
                                frameMs = svc.frameTimeMs,
                                refreshHz = svc.refreshRate,
                                frames = svc.frameCount,
                                inWindow = svc.framesInWindow,
                                capturing = svc.isRunning,
                                temps = readTemps(),
                                markers = svc.markerCount,
                                jank = svc.jankPercent
                            )
                        } catch (_: Throwable) {
                            null
                        }
                    }
                    if (snap != null) {
                        lastReadout = snap
                        pushReadout()

                        // Leave-detection runs on its own slower cadence. It shells
                        // out to dumpsys, which costs far more than reading three
                        // sysfs files, and a switch does not need sub-second
                        // precision when the grace period is five seconds.
                        if (snap.capturing) {
                            if (++leaveTick >= LEAVE_CHECK_TICKS) {
                                leaveTick = 0
                                withContext(Dispatchers.IO) { checkStillInTarget(svc) }
                            }
                        } else {
                            leaveTick = 0
                        }
                    }
                }
                delay(500)
            }
        }
    }

    private fun stopPolling() {
        pollJob?.cancel()
        pollJob = null
    }

    /**
     * "CPU 41° GPU 39° 壳 38°", with unreadable zones simply left out.
     *
     * The app reads these files directly instead of asking the sampler: they are world
     * readable, so this needs neither the Shizuku connection nor a binder round trip.
     * The paths come from ThermalZones, shared with the sampler's telemetry, so the
     * overlay and the recording cannot disagree about which sensor is "the CPU".
     */
    private fun readTemps(): String {
        if (!ThermalZones.resolved()) return ""
        val parts = ArrayList<String>(3)
        for ((col, label) in listOf(
            "CpuTemp" to "CPU",
            "GpuTemp" to "GPU",
            "SkinTemp" to "壳"
        )) {
            val path = ThermalZones.pathOf(col) ?: continue
            val c = ThermalZones.readCelsius(path)
            if (c == 0.0) continue
            parts.add("$label ${String.format("%.0f", c)}°")
        }
        return parts.joinToString(" ")
    }

    /**
     * Show a short message.
     *
     * Always posted to the main looper rather than shown inline. Toast requires a
     * prepared Looper, and several callers run on Dispatchers.IO where there is none -
     * the leave-detection check in particular, which crashed the app the moment it
     * fired. Routing every call through here means a caller never has to know which
     * thread it is on.
     */
    private fun toast(msg: String) {
        mainHandler.post {
            try {
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
        }
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping the app away should not leave a window with no way to reach it.
        hide()
        stopSelf()
        super.onTaskRemoved(rootIntent)
    }
}
