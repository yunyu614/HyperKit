package com.hyperkit.module.privileged

import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import com.hyperkit.module.IPrivilegedService
import com.hyperkit.module.IShellResult
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * 运行在 Shizuku 启动的独立进程中（uid 2000 shell）。
 * 所有命令通过 sh 执行，因此拥有 shell 的 INSTALL_PACKAGES / DELETE_PACKAGES 权限。
 */
class PrivilegedUserService : IPrivilegedService.Stub() {
    private val executor = Executors.newCachedThreadPool()
    private val worker = HandlerThread("PrivilegedUserService")
    private val handler: Handler

    init {
        worker.start()
        handler = Handler(worker.looper)
    }

    internal class Result(private val exit: Int, private val stdout: String, private val stderr: String) : IShellResult.Stub() {
        override fun getCode(): Int = exit
        override fun getStdout(): String = stdout
        override fun getStderr(): String = stderr
    }

    private fun runShell(cmd: Array<String>, stdin: String?, timeoutMs: Long): Result {
        val future = executor.submit<Result> {
            try {
                val pb = ProcessBuilder(*cmd)
                pb.environment()["PATH"] = (pb.environment()["PATH"] ?: "") +
                    ":/system/xbin:/system/bin:/sbin:/product/bin:/data/adb/magisk/bin:/data/adb/ksu/bin:/data/adb/ap/bin"
                val p = pb.start()
                if (stdin != null) p.outputStream.bufferedWriter().use { it.write(stdin) } else p.outputStream.close()
                val out = StringBuilder()
                val err = StringBuilder()
                val t1 = Thread {
                    runCatching {
                        p.inputStream.bufferedReader().use { r ->
                            r.forEachLine { if (out.length < 400_000) out.append(it).append('\n') }
                        }
                    }
                }
                val t2 = Thread {
                    runCatching {
                        p.errorStream.bufferedReader().use { r ->
                            r.forEachLine { if (err.length < 400_000) err.append(it).append('\n') }
                        }
                    }
                }
                t1.isDaemon = true
                t2.isDaemon = true
                t1.start()
                t2.start()
                val done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
                if (!done) {
                    p.destroyForcibly()
                    t1.join(500)
                    t2.join(500)
                    Result(-1, out.toString(), "timeout")
                } else {
                    t1.join(2000)
                    t2.join(2000)
                    Result(p.exitValue(), out.toString(), err.toString())
                }
            } catch (e: Exception) {
                Result(-2, "", e.message ?: e.toString())
            }
        }
        return try {
            future.get(timeoutMs + 5_000, TimeUnit.MILLISECONDS)
        } catch (e: Exception) {
            Result(-1, "", e.message ?: "timeout")
        }
    }

    override fun exec(command: String, timeoutMs: Long): IShellResult = runShell(arrayOf("sh", "-c", command), null, timeoutMs)
    override fun execScript(script: String, timeoutMs: Long): IShellResult = runShell(arrayOf("sh"), script, timeoutMs)

    override fun destroy() {
        handler.post { Process.killProcess(Process.myPid()) }
        executor.shutdownNow()
    }

    override fun getUid(): Int = Process.myUid()
}
