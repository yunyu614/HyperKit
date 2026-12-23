package com.hyperkit.module.privileged

import android.content.Context
import android.os.Build
import com.hyperkit.module.data.Authorizer
import com.hyperkit.module.data.SettingsStore
import java.io.File
import java.util.concurrent.TimeUnit

/** 统一的特权命令执行结果 */
data class ShellResult(val exitCode: Int, val stdout: String, val stderr: String) {
    val isSuccess: Boolean get() = exitCode == 0
    override fun toString() = buildString {
        if (stdout.isNotBlank()) append(stdout.trim())
        if (stderr.isNotBlank()) {
            if (isNotEmpty()) append('\n')
            append(stderr.trim())
        }
    }
}

abstract class Shell {
    abstract fun exec(command: String, timeoutMs: Long = 120_000): ShellResult
    abstract val name: String

    companion object {
        fun readProcess(proc: Process, input: String? = null, timeoutMs: Long = 120_000): ShellResult {
            if (input != null) {
                proc.outputStream.bufferedWriter().use { it.write(input) }
            } else {
                runCatching { proc.outputStream.close() }
            }
            val out = StringBuilder()
            val err = StringBuilder()
            val t1 = Thread {
                runCatching {
                    proc.inputStream.bufferedReader().use { r ->
                        r.forEachLine { if (out.length < 400_000) out.append(it).append('\n') }
                    }
                }
            }
            val t2 = Thread {
                runCatching {
                    proc.errorStream.bufferedReader().use { r ->
                        r.forEachLine { if (err.length < 400_000) err.append(it).append('\n') }
                    }
                }
            }
            t1.isDaemon = true
            t2.isDaemon = true
            t1.start()
            t2.start()
            val finished = proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                t1.join(500)
                t2.join(500)
                return ShellResult(-1, out.toString(), "timeout")
            }
            t1.join(2000)
            t2.join(2000)
            return ShellResult(proc.exitValue(), out.toString(), err.toString())
        }

        fun runProcess(cmd: Array<String>, input: String? = null, env: Map<String, String> = emptyMap(), timeoutMs: Long = 120_000): ShellResult {
            return try {
                val pb = ProcessBuilder(*cmd).redirectErrorStream(false)
                pb.environment().putAll(env)
                readProcess(pb.start(), input, timeoutMs)
            } catch (e: Exception) {
                ShellResult(-2, "", e.message ?: e.toString())
            }
        }
    }
}

/** ROOT：通过 su 执行 */
class RootShell(private val suBinary: String = "su") : Shell() {
    override val name = "root"
    override fun exec(command: String, timeoutMs: Long): ShellResult =
        runProcess(arrayOf(suBinary, "-c", command), timeoutMs = timeoutMs)
}

/** Shizuku：UserService 进程内执行（自动按需绑定） */
class ShizukuShell(private val context: Context) : Shell() {
    override val name = "shizuku"
    override fun exec(command: String, timeoutMs: Long): ShellResult {
        if (!ShizukuBridge.isBound()) {
            ShizukuBridge.bind(context)
        }
        return ShizukuBridge.exec(command, timeoutMs)
    }
}

/** Dhizuku：Device Owner 身份执行（双线程并发读 stdout/stderr 避免阻塞） */
class DhizukuShell(private val context: Context) : Shell() {
    override val name = "dhizuku"
    override fun exec(command: String, timeoutMs: Long): ShellResult {
        return try {
            val clazz = Class.forName("com.rosan.dhizuku.api.Dhizuku")
            if (!(clazz.getMethod("init", Context::class.java).invoke(null, context) as Boolean)) {
                return ShellResult(-3, "", "Dhizuku not ready")
            }
            val proc = clazz.getMethod("newProcess", Array<String>::class.java, Array<String>::class.java, String::class.java)
                .invoke(null, arrayOf("sh", "-c", command), null, null) as Process
            readProcess(proc, null, timeoutMs)
        } catch (e: Exception) {
            ShellResult(-2, "", e.message ?: e.toString())
        }
    }
}

object AuthorizerManager {
    fun shellFor(authorizer: Authorizer, context: Context, settings: SettingsStore): Shell? = when (authorizer) {
        Authorizer.ROOT -> if (isRootAvailable()) RootShell() else null
        Authorizer.SHIZUKU -> if (isShizukuAvailable(context)) ShizukuShell(context) else null
        Authorizer.DHIZUKU -> if (isDhizukuAvailable(context)) DhizukuShell(context) else null
        Authorizer.CUSTOMIZE -> {
            val cmd = settings.snapshot().customizeAuthorizer.trim()
            if (cmd.isEmpty()) null else RootShell(cmd)
        }
        else -> null
    }

    fun isRootAvailable(): Boolean {
        val paths = listOf(
            "/system/bin/su", "/system/xbin/su", "/sbin/su", "/su/bin/su",
            "/data/adb/magisk/busybox", "/data/adb/ksu/bin/su", "/data/adb/ap/bin/su",
        )
        if (paths.any { File(it).exists() }) return true
        val r = Shell.runProcess(arrayOf("sh", "-c", "command -v su"), timeoutMs = 3000)
        return r.isSuccess && r.stdout.isNotBlank()
    }

    fun detectRootImplementation(): RootImpl {
        val r = Shell.runProcess(
            arrayOf("su", "-c", "export PATH=\$PATH:/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk/bin; echo K:$(ksud -V 2>/dev/null); echo M:$(magisk -v 2>/dev/null); echo A:$(apd -V 2>/dev/null)"),
            timeoutMs = 10_000,
        )
        val o = r.stdout
        return when {
            Regex("K:\\s*\\d").containsMatchIn(o) -> RootImpl.KERNELSU
            Regex("A:\\s*\\d").containsMatchIn(o) -> RootImpl.APATCH
            Regex("M:\\s*\\S").containsMatchIn(o) -> RootImpl.MAGISK
            else -> RootImpl.UNKNOWN
        }
    }

    fun isShizukuAvailable(context: Context): Boolean = try {
        ShizukuBridge.available(context)
    } catch (_: Throwable) {
        false
    }

    fun isDhizukuAvailable(context: Context): Boolean = try {
        val clazz = Class.forName("com.rosan.dhizuku.api.Dhizuku")
        clazz.getMethod("init", Context::class.java).invoke(null, context) as Boolean &&
            clazz.getMethod("isPermissionGranted").invoke(null) as Boolean
    } catch (_: Throwable) {
        false
    }

    fun availableAuthorizers(context: Context): List<Authorizer> = buildList {
        if (isRootAvailable()) add(Authorizer.ROOT)
        if (isShizukuAvailable(context)) add(Authorizer.SHIZUKU)
        if (isDhizukuAvailable(context)) add(Authorizer.DHIZUKU)
    }

    /** 智能授权：按候选顺序返回第一个可用的 Shell */
    fun resolve(context: Context, settings: SettingsStore, profileAuthorizer: Authorizer): Shell? {
        val s = settings.snapshot()
        val primary = if (profileAuthorizer == Authorizer.GLOBAL) s.authorizer else profileAuthorizer
        if (primary == Authorizer.NONE) return null
        shellFor(primary, context, settings)?.let { return it }
        if (!s.tryMultipleAuthorizers && primary != Authorizer.GLOBAL) return null
        for (c in s.smartAuthorizerCandidates) shellFor(c, context, settings)?.let { return it }
        return null
    }

    val sdk: Int get() = Build.VERSION.SDK_INT
}

enum class RootImpl { MAGISK, KERNELSU, APATCH, UNKNOWN }
