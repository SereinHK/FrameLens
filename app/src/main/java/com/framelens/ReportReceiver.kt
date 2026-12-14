package com.framelens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.framelens.ui.AppNames
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/**
 * Debug-only hook that builds a report from every recorded session.
 *
 * Generating a report normally takes several taps in the UI, which makes it
 * awkward to verify from a host during development. This receiver allows
 *
 *   adb shell am broadcast -n com.framelens/.ReportReceiver \
 *       -a com.framelens.DEBUG_REPORT
 *
 * and is registered with android:enabled set from BuildConfig.DEBUG, so it does
 * not exist in a release build. It writes to the app's external files directory,
 * the same place the UI writes, and logs the path.
 */
class ReportReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "FrameLens-Report"
        const val ACTION = "com.framelens.DEBUG_REPORT"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION) return
        val app = context.applicationContext
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val root = File("/data/local/tmp/framelens")
                val sessions = (root.listFiles() ?: emptyArray())
                    .filter { it.isDirectory }
                    .sortedByDescending { it.name }
                    .mapNotNull { SessionStats.load(it) }

                val out = File(app.getExternalFilesDir(null) ?: app.filesDir, "report_debug.html")
                ReportBuilder.write(
                    out,
                    ReportModel.build(sessions) { AppNames.resolve(app, it)?.label ?: it }
                )
                Log.i(TAG, "wrote ${out.absolutePath} (${sessions.size} sessions, ${out.length()} bytes)")
            } catch (t: Throwable) {
                Log.e(TAG, "report failed", t)
            } finally {
                pending.finish()
            }
        }
    }
}
