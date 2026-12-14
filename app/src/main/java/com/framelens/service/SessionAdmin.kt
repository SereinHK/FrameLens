package com.framelens.service

import android.content.ComponentName
import android.content.ServiceConnection
import android.os.IBinder
import com.framelens.BuildConfig
import com.framelens.ISamplerService
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Deletes session directories through the Shizuku UserService.
 *
 * The app cannot remove them itself even though the directories are 0777. They live in
 * /data/local/tmp/framelens so a world-readable path can be shared with the sampler,
 * and that path carries the shell_data_file SELinux label. An untrusted app may read
 * through it but not write, and deleting a file needs write on its parent - so the
 * app's own deleteRecursively() returns false, changes nothing, and used to report
 * success anyway.
 *
 * The sampler runs as shell or root and can do it, so deletion is delegated there.
 */
internal object SessionAdmin {

    private val args: Shizuku.UserServiceArgs by lazy {
        Shizuku.UserServiceArgs(
            ComponentName(BuildConfig.APPLICATION_ID, SamplerUserService::class.java.name)
        )
            .daemon(true)
            .processNameSuffix("sampler")
            .debuggable(BuildConfig.DEBUG)
            .version(BuildConfig.VERSION_CODE)
    }

    /**
     * Delete the named sessions, blocking until the service answers or times out.
     *
     * Blocking rather than suspending because the only caller runs it on the IO
     * dispatcher already, and the binder round trip is a few milliseconds. The timeout
     * exists so a Shizuku that is running but wedged cannot hang the screen forever.
     *
     * @return how many were actually confirmed gone
     */
    fun deleteBlocking(names: List<String>, timeoutSeconds: Long = 10): Int {
        if (names.isEmpty()) return 0

        var service: ISamplerService? = null
        val latch = CountDownLatch(1)
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                service = if (binder != null && binder.pingBinder()) {
                    ISamplerService.Stub.asInterface(binder)
                } else null
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                latch.countDown()
            }
        }

        return try {
            Shizuku.bindUserService(args, connection)
            if (!latch.await(timeoutSeconds, TimeUnit.SECONDS)) return 0
            val svc = service ?: return 0
            var gone = 0
            for (n in names) {
                val ok = try {
                    svc.deleteSession(n)
                } catch (_: Throwable) {
                    false
                }
                if (ok) gone++
            }
            gone
        } catch (_: Throwable) {
            0
        } finally {
            try {
                Shizuku.unbindUserService(args, connection, true)
            } catch (_: Throwable) {
            }
        }
    }
}
