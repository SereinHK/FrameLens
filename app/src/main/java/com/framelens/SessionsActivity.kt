package com.framelens

import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.framelens.service.SessionAdmin
import com.framelens.ui.AppNames
import com.framelens.ui.FrameLensTheme
import com.framelens.ui.SessionsScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Session history host.
 *
 * Parsing happens on the IO dispatcher: a ten-minute capture is tens of thousands
 * of rows and would otherwise stall the first frame.
 */
class SessionsActivity : ComponentActivity() {

    companion object {
        /** Root written by the sampler; must match service/SessionStore. */
        private const val ROOT = "/data/local/tmp/framelens"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            FrameLensTheme {
                var sessions by remember { mutableStateOf(emptyList<SessionStats.Session>()) }
                var picked by remember { mutableStateOf(emptySet<File>()) }
                var loading by remember { mutableStateOf(true) }
                var confirmingDelete by remember { mutableStateOf(false) }

                fun chosen(): List<SessionStats.Session> =
                    if (picked.isEmpty()) sessions else sessions.filter { picked.contains(it.dir) }

                fun load() {
                    loading = true
                    lifecycleScope.launch {
                        val loaded = withContext(Dispatchers.IO) {
                            val dirs = File(ROOT).listFiles() ?: return@withContext emptyList()
                            dirs.filter { it.isDirectory }
                                .sortedByDescending { it.name }
                                .mapNotNull { SessionStats.load(it) }
                        }
                        sessions = loaded
                        picked = picked.intersect(loaded.map { it.dir }.toSet())
                        loading = false
                    }
                }

                LaunchedEffect(Unit) { load() }

                SessionsScreen(
                    sessions = sessions,
                    picked = picked,
                    loading = loading,
                    confirmingDelete = confirmingDelete,
                    onTogglePick = { dir ->
                        picked = if (picked.contains(dir)) picked - dir else picked + dir
                    },
                    onRefresh = { load() },
                    onViewReport = {
                        val list = chosen()
                        if (list.isEmpty()) {
                            toast("没有可显示的会话")
                        } else {
                            // Only directories cross the intent boundary; the report
                            // screen loads them itself, so a large session is never
                            // parcelled.
                            startActivity(
                                ReportActivity.intent(this, list.map { it.dir.absolutePath })
                            )
                        }
                    },
                    onExportHtml = {
                        val target = chosen()
                        if (target.isEmpty()) toast("没有可导出的会话") else exportHtml(target)
                    },
                    onDeleteRequest = { confirmingDelete = true },
                    onDeleteCancel = { confirmingDelete = false },
                    onDeleteConfirm = {
                        confirmingDelete = false
                        val targets = picked.toList()
                        if (targets.isEmpty()) {
                            toast("先勾选要删除的会话")
                        } else {
                            picked = emptySet()
                            lifecycleScope.launch {
                                val result = withContext(Dispatchers.IO) {
                                    // The app cannot unlink these itself: the shared
                                    // directory carries the shell_data_file label, which
                                    // an untrusted app may read but not write, and deleting
                                    // needs write on the parent. So the Shizuku service
                                    // does it, and anything it could not reach is retried
                                    // directly - that covers a device where the path does
                                    // happen to be writable while Shizuku is down.
                                    var gone = SessionAdmin.deleteBlocking(targets.map { it.name })
                                    var failed = 0
                                    for (t in targets) {
                                        if (!t.exists()) {
                                            // Already removed by the service.
                                            continue
                                        }
                                        if (t.deleteRecursively()) gone++ else failed++
                                    }
                                    gone to failed
                                }
                                val (deleted, failed) = result
                                // Report what happened rather than what was attempted.
                                // The previous version announced success unconditionally,
                                // so a refused delete looked like a silent no-op.
                                toast(
                                    when {
                                        deleted == 0 && failed > 0 -> "删除失败：$failed 个无权限"
                                        deleted == 0 -> "删除失败"
                                        failed > 0 -> "已删除 $deleted 个，$failed 个失败"
                                        else -> "已删除 $deleted 个会话"
                                    }
                                )
                                load()
                            }
                        }
                    }
                )
            }
        }
    }

    private fun exportHtml(target: List<SessionStats.Session>) {
        // Captured here: inside withContext, `this` is the CoroutineScope.
        val appCtx = this
        lifecycleScope.launch {
            val out = withContext(Dispatchers.IO) {
                try {
                    val dir = getExternalFilesDir(null) ?: filesDir
                    val f = File(dir, "framelens_report_${System.currentTimeMillis()}.html")
                    ReportBuilder.write(f, ReportModel.build(target) { AppNames.resolve(appCtx, it)?.label ?: it })
                    f
                } catch (t: Throwable) {
                    null
                }
            }
            if (out == null) {
                toast("报表生成失败")
                return@launch
            }
            toast("已导出：${out.name}")
            share(out)
        }
    }

    /**
     * FileProvider is required: the file lives in this app's storage and a bare
     * file:// URI is refused by every modern receiver.
     */
    private fun share(file: File) {
        try {
            val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
            startActivity(
                Intent.createChooser(
                    Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, "text/html")
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    },
                    "打开报表"
                )
            )
        } catch (t: Throwable) {
            try {
                val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
                startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "text/html"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        },
                        "分享报表"
                    )
                )
            } catch (t2: Throwable) {
                toast("无法打开报表：${t2.message}")
            }
        }
    }

    private fun toast(m: String) = Toast.makeText(this, m, Toast.LENGTH_SHORT).show()
}
