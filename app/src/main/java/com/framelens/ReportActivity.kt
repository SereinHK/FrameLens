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
import com.framelens.ui.AppNames
import com.framelens.ui.ReportScreen
import com.framelens.ui.FrameLensTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Shows a report inside the app.
 *
 * The session directories to include arrive as string extras, so this activity
 * stays independent of how the list screen stores its state.
 */
class ReportActivity : ComponentActivity() {

    companion object {
        const val EXTRA_DIRS = "dirs"

        /** Kept here so callers share one spelling of the extra. */
        fun intent(context: android.content.Context, dirs: List<String>): Intent =
            Intent(context, ReportActivity::class.java).putStringArrayListExtra(
                EXTRA_DIRS,
                ArrayList(dirs)
            )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val dirs = intent.getStringArrayListExtra(EXTRA_DIRS).orEmpty()

        setContent {
            FrameLensTheme {
                var doc by remember { mutableStateOf<ReportModel.Doc?>(null) }
                var empty by remember { mutableStateOf(false) }

                LaunchedEffect(Unit) {
                    val appCtx = this@ReportActivity
                    val loaded = withContext(Dispatchers.IO) {
                        val sessions = dirs.map { File(it) }
                            .filter { it.isDirectory }
                            .mapNotNull { SessionStats.load(it) }
                        if (sessions.isEmpty()) null
                        // App context captured above the withContext block: inside it,
                        // `this` is the CoroutineScope, not the Activity.
                        else ReportModel.build(sessions) { AppNames.resolve(appCtx, it)?.label ?: it }
                    }
                    if (loaded == null) empty = true else doc = loaded
                }

                if (empty) {
                    // A report with nothing in it is not worth a screen.
                    LaunchedEffect(Unit) {
                        toast("没有可显示的会话")
                        finish()
                    }
                    return@FrameLensTheme
                }

                ReportScreen(doc = doc, onExport = { doc?.let { export(it) } })
            }
        }
    }

    private fun export(doc: ReportModel.Doc) {
        lifecycleScope.launch {
            val out = withContext(Dispatchers.IO) {
                try {
                    val dir = getExternalFilesDir(null) ?: filesDir
                    val f = File(dir, "framelens_report_${System.currentTimeMillis()}.html")
                    ReportBuilder.write(f, doc)
                    f
                } catch (t: Throwable) {
                    null
                }
            }
            if (out == null) {
                toast("导出失败")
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
