package com.framelens.ui

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/**
 * Turning package names into something a person recognises.
 *
 * A package name is an implementation detail. "com.example.puzzle" means nothing
 * to the person who installed the app; the icon and a readable name mean everything.
 * Both the target picker and the session list need this, so it lives here rather
 * than in either screen.
 *
 * Note the manifest declares QUERY_ALL_PACKAGES. Without it every call here throws
 * NameNotFoundException on API 30+, and because the callers treat a failure as
 * "not installed" the whole feature degrades silently to showing raw package names -
 * which is exactly the unreadable state this exists to fix.
 */
object AppNames {

    /** A resolved app: what to show, and what to record. */
    class Entry(val packageName: String, val label: String, val icon: ImageBitmap?)

    private val cache = HashMap<String, Entry?>()

    /**
     * Everything the user could plausibly want to measure.
     *
     * Filtered to apps with a launcher entry: the list is a target picker, and a
     * background service package cannot be one. Sorted by label so the order matches
     * how someone scans a list, not how the system happens to enumerate it.
     */
    fun launchable(ctx: Context): List<Entry> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved: List<ResolveInfo> = try {
            pm.queryIntentActivities(intent, 0)
        } catch (_: Throwable) {
            emptyList()
        }
        val seen = HashSet<String>(resolved.size)
        val out = ArrayList<Entry>(resolved.size)
        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            if (!seen.add(pkg)) continue
            val e = resolve(ctx, pkg) ?: continue
            out.add(e)
        }
        out.sortBy { it.label.lowercase() }
        return out
    }

    /**
     * Label and icon for one package.
     *
     * Cached because the session list asks for the same handful of packages once per
     * row on every recomposition, and PackageManager plus icon rasterisation is far
     * too costly for that. A null result is cached too - a session can outlive the
     * app it measured, and re-querying a missing package on every frame would be
     * worse than the missed lookup.
     */
    fun resolve(ctx: Context, pkg: String): Entry? {
        if (pkg.isEmpty()) return null
        cache[pkg]?.let { return it }
        val entry = try {
            val pm = ctx.packageManager
            val info = pm.getApplicationInfo(pkg, 0)
            Entry(pkg, pm.getApplicationLabel(info).toString(), drawableToBitmap(pm.getApplicationIcon(info)))
        } catch (_: Throwable) {
            null
        }
        cache[pkg] = entry
        return entry
    }

    /**
     * Rasterise a Drawable into an ImageBitmap.
     *
     * Compose cannot draw an android.graphics.drawable.Drawable directly. The
     * intrinsic size is respected with a 96px ceiling, so a large adaptive icon does
     * not allocate far more bitmap than a small row needs.
     */
    fun drawableToBitmap(d: android.graphics.drawable.Drawable): ImageBitmap? = try {
        val w = if (d.intrinsicWidth > 0) d.intrinsicWidth.coerceAtMost(96) else 48
        val h = if (d.intrinsicHeight > 0) d.intrinsicHeight.coerceAtMost(96) else 48
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        d.setBounds(0, 0, canvas.width, canvas.height)
        d.draw(canvas)
        bmp.asImageBitmap()
    } catch (_: Throwable) {
        null
    }
}
