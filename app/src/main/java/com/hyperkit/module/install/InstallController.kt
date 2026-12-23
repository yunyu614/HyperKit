package com.hyperkit.module.install

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.hyperkit.module.App
import com.hyperkit.module.R
import com.hyperkit.module.data.AppSettings
import com.hyperkit.module.data.Authorizer
import com.hyperkit.module.data.HistoryEntry
import com.hyperkit.module.data.Profile
import com.hyperkit.module.privileged.ApkAnalyser
import com.hyperkit.module.privileged.InstallOutcome
import com.hyperkit.module.privileged.InstallRequest
import com.hyperkit.module.privileged.PrivilegedInstaller
import com.hyperkit.module.privileged.SessionInstaller
import com.hyperkit.module.privileged.Shell
import com.hyperkit.module.privileged.SignatureComparison
import com.hyperkit.module.ui.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 安装会话结果回调（无特权模式） */
class InstallerResultReceiver : BroadcastReceiver() {
    @Suppress("DEPRECATION")
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirmIntent = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
            } else {
                intent.getParcelableExtra(Intent.EXTRA_INTENT)
            }
            if (confirmIntent != null) {
                confirmIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirmIntent) }
            }
            return
        }
        val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: ""
        val pkg = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME) ?: ""
        InstallController.onSessionResult(context, pkg, status, msg, intent.getStringExtra("op") ?: "install")
    }
}

/** 安装/卸载统一控制器：Activity 与后台服务共用 */
object InstallController {
    interface Listener {
        fun onProgress(stage: String) {}
        fun onComplete(outcome: InstallOutcome, packageName: String?, label: String?) {}
    }

    fun pendingIntent(context: Context, op: String): PendingIntent {
        val intent = Intent(context, InstallerResultReceiver::class.java)
            .setAction("com.hyperkit.module.RESULT")
            .putExtra("op", op)
        val flags = PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        return PendingIntent.getBroadcast(context, op.hashCode(), intent, flags)
    }

    private val waiting = ConcurrentHashMap<String, (Int, String) -> Unit>()

    fun onSessionResult(context: Context, pkg: String, status: Int, msg: String, op: String) {
        val cb = waiting.remove(op)
        cb?.invoke(status, msg)
        if (cb == null) {
            val ok = status == PackageInstaller.STATUS_SUCCESS
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(
                op.hashCode(),
                resultNotification(context, pkg, ok, if (ok) "操作成功" else messageFor(status, msg)),
            )
        }
    }

    fun messageFor(status: Int, msg: String): String = when (status) {
        PackageInstaller.STATUS_SUCCESS -> "Success"
        PackageInstaller.STATUS_PENDING_USER_ACTION -> "需要用户确认"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "安装被系统阻止"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "与已安装应用冲突"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "与系统不兼容"
        PackageInstaller.STATUS_FAILURE_INVALID -> "安装包无效"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "存储空间不足"
        PackageInstaller.STATUS_FAILURE_TIMEOUT -> "安装超时"
        PackageInstaller.STATUS_FAILURE_ABORTED -> "安装被取消"
        else -> msg.ifBlank { "安装失败（$status）" }
    }

    /** 等待会话结果（无特权模式） */
    suspend fun awaitSession(op: String, timeoutMs: Long = 300_000): Pair<Int, String> = withContext(Dispatchers.IO) {
        val latch = CountDownLatch(1)
        var result = PackageInstaller.STATUS_FAILURE_TIMEOUT to "操作超时"
        waiting[op] = { s, m ->
            result = s to m
            latch.countDown()
        }
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            waiting.remove(op)
        }
        result
    }

    /** 执行安装（根据授权方式选择特权命令或系统会话） */
    suspend fun install(
        context: Context,
        req: InstallRequest,
        shell: Shell?,
        listener: Listener?,
        background: Boolean,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        val base = req.entries.firstOrNull { it.isBase } ?: req.entries.firstOrNull()
        val pkg = base?.packageName
        val label = base?.label
        val preInstalled = pkg?.let { ApkAnalyser.isInstalled(it) }
        withContext(Dispatchers.Main) { listener?.onProgress("正在安装…") }
        val outcome: InstallOutcome = if (shell != null) {
            PrivilegedInstaller(shell).install(req)
        } else {
            val opKey = "install_${System.nanoTime()}"
            val pi = pendingIntent(context, opKey)
            val installer = SessionInstaller(context)
            val r = installer.install(req, pi)
            if (r is InstallOutcome.Success) {
                val (status, msg) = awaitSession(opKey)
                if (status == PackageInstaller.STATUS_SUCCESS) InstallOutcome.Success("Success", pkg)
                else InstallOutcome.Failure("session_$status", messageFor(status, msg), msg)
            } else {
                r
            }
        }
        finishOutcome(context, outcome, pkg, label, req, preInstalled, background, shell)
        withContext(Dispatchers.Main) { listener?.onComplete(outcome, pkg, label) }
        outcome
    }

    @Suppress("DEPRECATION")
    private fun finishOutcome(
        context: Context,
        outcome: InstallOutcome,
        pkg: String?,
        label: String?,
        req: InstallRequest,
        preInstalled: android.content.pm.PackageInfo?,
        background: Boolean,
        shell: Shell?,
    ) {
        val usedShell = shell != null
        val settings = App.instance.settings.snapshot()
        val success = outcome is InstallOutcome.Success && outcome.message != "pending"
        if (settings.historyEnabled) {
            val base = req.entries.firstOrNull { it.isBase } ?: req.entries.firstOrNull()
            App.instance.settings.addHistory(
                HistoryEntry(
                    operationType = "install",
                    status = if (success) "success" else "failed",
                    packageName = pkg ?: "?",
                    appLabel = label,
                    isFreshInstall = preInstalled == null,
                    versionChange = if (preInstalled == null) "fresh_install" else "update",
                    oldVersionName = preInstalled?.versionName,
                    oldVersionCode = preInstalled?.let { if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong() },
                    newVersionName = base?.versionName,
                    newVersionCode = base?.longVersionCode,
                    sourcePaths = req.entries.map { it.file.absolutePath },
                    initiatorPackageName = req.initiatorPackage,
                    installerPackageName = context.packageName,
                    installMethod = if (!usedShell) "session" else "package_manager",
                    authorizer = req.profile.effectiveAuthorizer(req.settings.authorizer).name,
                    installMode = req.profile.installMode,
                    errorSummary = (outcome as? InstallOutcome.Failure)?.message,
                    errorType = (outcome as? InstallOutcome.Failure)?.code,
                ),
            )
        }
        if (success && req.autoDelete) {
            deleteSourceApks(context, req, shell)
        }
        // 清理本次临时缓存目录
        if (success) {
            req.entries.mapNotNull { it.file.parentFile }.distinct()
                .filter { it.name.startsWith("install_") || it.name.startsWith("session_") || it.name == "extracted" }
                .forEach { dir -> runCatching { dir.deleteRecursively() } }
        }
        val showToast = when (req.profile.toastMode) {
            1 -> true
            2 -> background
            else -> false
        }
        if (showToast) {
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(
                    context,
                    if (success) context.getString(R.string.install_success_toast, label ?: pkg ?: "")
                    else context.getString(R.string.install_failed_toast, (outcome as? InstallOutcome.Failure)?.message ?: ""),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    suspend fun uninstall(
        context: Context,
        packageName: String,
        label: String?,
        keepData: Boolean,
        allUsers: Boolean,
        systemApp: Boolean,
        settings: AppSettings,
        profile: Profile,
        shell: Shell?,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        val outcome = if (shell != null) {
            PrivilegedInstaller(shell).uninstall(packageName, keepData, allUsers, systemApp)
        } else {
            val opKey = "uninstall_${System.nanoTime()}"
            val pi = pendingIntent(context, opKey)
            val r = SessionInstaller(context).uninstall(packageName, keepData, allUsers, pi)
            if (r is InstallOutcome.Success) {
                val (status, msg) = awaitSession(opKey)
                if (status == PackageInstaller.STATUS_SUCCESS) InstallOutcome.Success("Success", packageName)
                else InstallOutcome.Failure("session_$status", messageFor(status, msg), msg)
            } else {
                r
            }
        }
        if (settings.historyEnabled) {
            App.instance.settings.addHistory(
                HistoryEntry(
                    operationType = "uninstall",
                    status = if (outcome is InstallOutcome.Success) "success" else "failed",
                    packageName = packageName,
                    appLabel = label,
                    versionChange = "uninstalled",
                    installerPackageName = context.packageName,
                    installMethod = if (shell == null) "session" else "package_manager",
                    authorizer = settings.authorizer.name,
                    installMode = profile.installMode,
                    errorSummary = (outcome as? InstallOutcome.Failure)?.message,
                    errorType = (outcome as? InstallOutcome.Failure)?.code,
                ),
            )
        }
        outcome
    }

    fun resultNotification(context: Context, pkg: String, ok: Boolean, message: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, App.CHANNEL_BACKGROUND) else Notification.Builder(context)
        val launch = if (pkg.isNotBlank()) context.packageManager.getLaunchIntentForPackage(pkg) else null
        val contentIntent = PendingIntent.getActivity(
            context,
            pkg.hashCode(),
            launch ?: Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        builder.setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(context.getString(if (ok) R.string.notif_success_title else R.string.notif_failed_title))
            .setContentText(message)
            .setContentIntent(contentIntent)
            .setAutoCancel(true)
            .setOngoing(false)
        return builder.build()
    }

    fun progressNotification(context: Context, text: String): Notification {
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(context, App.CHANNEL_INSTALL) else Notification.Builder(context)
        builder.setSmallIcon(R.drawable.ic_tile)
            .setContentTitle(context.getString(R.string.app_name))
            .setContentText(text)
            .setOngoing(true)
            .setProgress(0, 0, true)
        return builder.build()
    }

    /** 删除原始安装包（支持 DocumentsContract / ContentResolver / 本地 File / ROOT 或 Shizuku rm -f） */
    private fun deleteSourceApks(context: Context, req: InstallRequest, shell: Shell?) {
        val realPaths = LinkedHashSet<String>()
        for (uri in req.sourceUris) {
            val realPath = ApkAnalyser.resolveRealPath(context, uri)
            if (realPath != null) realPaths += realPath
            var deleted = false
            if (uri.scheme == "content") {
                deleted = runCatching {
                    android.provider.DocumentsContract.deleteDocument(context.contentResolver, uri)
                }.getOrDefault(false)
                if (!deleted) {
                    deleted = runCatching {
                        context.contentResolver.delete(uri, null, null) > 0
                    }.getOrDefault(false)
                }
            }
            if (!deleted && realPath != null) {
                val f = File(realPath)
                if (f.exists()) deleted = runCatching { f.delete() }.getOrDefault(false)
                if (!deleted && shell != null) {
                    val escaped = realPath.replace("'", "'\\''")
                    shell.exec("rm -f '$escaped'", 10_000)
                }
            }
        }
        // 同时清理非缓存目录的直接文件路径
        req.entries.map { it.file }.distinct().forEach { f ->
            val p = f.parentFile?.name ?: ""
            if (!p.startsWith("install_") && !p.startsWith("session_") && p != "extracted" && f.absolutePath !in realPaths) {
                if (!runCatching { f.delete() }.getOrDefault(false) && shell != null) {
                    shell.exec("rm -f '${f.absolutePath.replace("'", "'\\''")}'", 10_000)
                }
            }
        }
    }

    /** 选取适用于某发起方的配置 */
    fun profileFor(settings: AppSettings, profiles: List<Profile>, initiator: String?): Profile {
        if (profiles.isEmpty()) return Profile()
        if (initiator == null) return profiles.firstOrNull { it.isDefault } ?: profiles.first()
        return profiles.firstOrNull { p -> !p.isDefault && initiator in p.scopes }
            ?: profiles.firstOrNull { it.isDefault }
            ?: profiles.first()
    }

    /** 黑名单判定（支持 SharedUID 豁免名单） */
    fun blockedReason(settings: AppSettings, packageName: String, sharedUserId: String?): String? {
        if (settings.blacklistPackages.any { it.packageName == packageName }) return "黑名单已禁止安装该应用（$packageName）"
        if (sharedUserId != null && settings.blacklistSharedUids.any { it.uidValue == sharedUserId }) {
            val exempted = settings.sharedUidExempted.any { it.packageName == packageName }
            if (!exempted) return "黑名单已禁止安装该共享 UID（$sharedUserId）"
        }
        return null
    }

    /** 签名策略判定 */
    fun signatureBlocked(profile: Profile, comparison: SignatureComparison): String? = when (comparison) {
        SignatureComparison.MISMATCH -> if (profile.blockSigMismatch) "配置文件已禁止安装签名不一致的应用" else null
        SignatureComparison.UNKNOWN -> if (profile.blockSigUnknown) "配置文件已禁止安装签名未知的应用" else null
        else -> null
    }

    /** 智能建议 */
    fun suggestions(code: String): List<Pair<String, String>> = when {
        code.contains("VERSION_DOWNGRADE", true) -> listOf(
            "suggestion_allow_downgrade" to "临时允许降级并重试",
            "suggestion_uninstall_and_retry" to "卸载后重新安装",
            "suggestion_uninstall_and_retry_keep_data" to "保留数据卸载后重试",
        )
        code.contains("TEST_ONLY", true) -> listOf("suggestion_allow_test_app" to "允许测试包并重试")
        code.contains("OLDER_SDK", true) || code.contains("DEPRECATED_SDK", true) -> listOf("suggestion_bypass_low_target_sdk" to "绕过低目标 SDK 限制并重试")
        code.contains("USER_RESTRICTED", true) -> listOf("suggestion_user_restricted" to "前往设置允许此来源")
        code.contains("UPDATE_INCOMPATIBLE", true) || code.contains("SIGNATURE", true) -> listOf(
            "suggestion_uninstall_and_retry_keep_data" to "保留数据卸载后重试",
            "suggestion_uninstall_and_retry" to "卸载后重新安装",
        )
        code.contains("MISSING_INSTALL_PERMISSION", true) -> listOf("suggestion_allow_unknown_source" to "打开设置允许此来源")
        code.contains("HYPEROS_ISOLATION", true) -> listOf("suggestion_mi_isolation" to "使用有效安装者并重试")
        code.contains("BLOCKED_BY_PROFILE", true) -> listOf("suggestion_bypass_blacklist" to "本次允许安装")
        else -> listOf("suggestion_retry" to "重新尝试安装")
    }
}

/** 模块刷写 */
object ModuleFlash {
    suspend fun flash(context: Context, zip: File, shell: Shell?): InstallOutcome = withContext(Dispatchers.IO) {
        if (shell == null) return@withContext InstallOutcome.Failure("incompatible_authorizer", "模块安装需要 ROOT 授权方式", "")
        PrivilegedInstaller(shell).flashModule(zip)
    }
}
