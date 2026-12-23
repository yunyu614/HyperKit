package com.hyperkit.module.privileged

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import com.hyperkit.module.BuildConfig
import com.hyperkit.module.IPrivilegedService
import kotlinx.coroutines.delay
import rikka.shizuku.Shizuku
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Shizuku UserService 桥接：在 Shizuku（shell uid）进程里执行命令 */
object ShizukuBridge {
    private val service = AtomicReference<IPrivilegedService?>(null)
    private var userServiceArgs: Shizuku.UserServiceArgs? = null
    private var connection: ServiceConnection? = null

    fun isBound(): Boolean = service.get()?.asBinder()?.isBinderAlive == true

    fun available(context: Context): Boolean = try {
        Shizuku.pingBinder() && Shizuku.checkSelfPermission() == android.content.pm.PackageManager.PERMISSION_GRANTED
    } catch (_: Throwable) {
        false
    }

    fun requestPermission(listener: (Int) -> Unit) {
        lateinit var l: Shizuku.OnRequestPermissionResultListener
        l = Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == 1001) {
                Shizuku.removeRequestPermissionResultListener(l)
                listener(grantResult)
            }
        }
        Shizuku.addRequestPermissionResultListener(l)
        Shizuku.requestPermission(1001)
    }

    private fun args(context: Context) = Shizuku.UserServiceArgs(
        ComponentName(context.packageName, PrivilegedUserService::class.java.name),
    ).daemon(false).processNameSuffix("service").debuggable(BuildConfig.DEBUG).version(BuildConfig.VERSION_CODE)

    @Synchronized
    fun bind(context: Context): Boolean {
        if (isBound()) return true
        if (!available(context)) return false
        val latch = CountDownLatch(1)
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                service.set(IPrivilegedService.Stub.asInterface(binder))
                latch.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName) {
                service.set(null)
            }
        }
        connection = conn
        val a = args(context)
        userServiceArgs = a
        try {
            Shizuku.bindUserService(a, conn)
        } catch (_: Throwable) {
            return false
        }
        if (Thread.currentThread().name.startsWith("Shizuku") || Thread.currentThread().name.contains("Binder")) return false
        latch.await(8, TimeUnit.SECONDS)
        return isBound()
    }

    fun unbind(context: Context) {
        val args = userServiceArgs ?: return
        val conn = connection
        try {
            if (conn != null) Shizuku.unbindUserService(args, conn, true)
        } catch (_: Throwable) {
        }
        service.set(null)
    }

    fun exec(command: String, timeoutMs: Long): ShellResult {
        val s = service.get() ?: return ShellResult(-3, "", "Shizuku service not bound")
        return try {
            val r = s.exec(command, timeoutMs)
            ShellResult(r.code, r.stdout, r.stderr)
        } catch (_: android.os.DeadObjectException) {
            service.set(null)
            ShellResult(-3, "", "Shizuku service died")
        } catch (e: Exception) {
            ShellResult(-2, "", e.message ?: e.toString())
        }
    }

    suspend fun awaitBound(context: Context, attempts: Int = 10): Boolean {
        repeat(attempts) {
            if (isBound()) return true
            bind(context)
            if (isBound()) return true
            delay(500)
        }
        return isBound()
    }
}
