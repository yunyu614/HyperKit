package com.hyperkit.module.privileged

import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import androidx.core.content.ContextCompat
import com.hyperkit.module.App
import com.hyperkit.module.data.AppSettings
import com.hyperkit.module.data.DexoptMode
import com.hyperkit.module.data.InstallReason
import com.hyperkit.module.data.Profile
import java.io.File

sealed class InstallOutcome {
    data class Success(val message: String, val packageName: String?) : InstallOutcome()
    data class Failure(val code: String, val message: String, val raw: String) : InstallOutcome()
}

/** 安装请求（已解析） */
data class InstallRequest(
    val entries: List<ApkEntry>,
    val profile: Profile,
    val settings: AppSettings,
    val initiatorPackage: String?,
    val forAllUsers: Boolean = false,
    val keepData: Boolean = false,
    val fromAdb: Boolean = false,
    val dryRun: Boolean = false,
    val disableVerification: Boolean = false,
    val autoDelete: Boolean = false,
    val sourceUris: List<Uri> = emptyList(),
    val temporaryOverrides: Map<String, Boolean> = emptyMap(),
)

/** 特权安装：root / shizuku / dhizuku / 自定义 su */
class PrivilegedInstaller(private val shell: Shell) {

    fun install(req: InstallRequest): InstallOutcome {
        val p = req.profile
        val base = req.entries.filter { it.isBase }
        if (base.isEmpty()) return InstallOutcome.Failure("no_base", "缺少主包（base.apk）", "")
        if (base.size > 1) return InstallOutcome.Failure("multiple_base", "只能选择一个主包", "")
        val pkg = base.first().packageName ?: return InstallOutcome.Failure("invalid_apk", "无法读取包名", "")
        val sdk = Build.VERSION.SDK_INT
        val flags = ArrayList<String>()
        flags += "-r"
        val allowDowngrade = req.temporaryOverrides["allow_downgrade"] ?: p.allowDowngrade
        val allowTest = req.temporaryOverrides["allow_test"] ?: p.allowTestOnly
        val bypassLowSdk = req.temporaryOverrides["bypass_low_target_sdk"] ?: p.bypassLowTargetSdk
        if (allowDowngrade) flags += "-d"
        if (allowTest) flags += "-t"
        if (p.allowAllRequestedPermissions) flags += "-g"
        if (req.forAllUsers || p.forAllUser) {
            flags += "--user"
            flags += "all"
        } else if (p.enableCustomizeUser) {
            flags += "--user"
            flags += p.targetUserId.toString()
        }
        if (sdk >= 29 && p.enableCustomizeInstallReason) {
            flags += "--install-reason"
            flags += (InstallReason.entries.firstOrNull { v -> v.value == p.installReason } ?: InstallReason.USER).name.lowercase()
        }
        if (sdk >= 34 && bypassLowSdk) flags += "--bypass-low-target-sdk-block"
        if (sdk >= 34 && p.requestUpdateOwnership) flags += "--request-update-ownership"
        if (req.fromAdb && sdk >= 30) flags += "--from-adb"
        if (sdk >= 31) flags += "--force-queryable"
        if (req.disableVerification && sdk >= 33) flags += "--skip-verification"
        val installer = resolveInstaller(p, req.initiatorPackage, req.temporaryOverrides["use_valid_installer"] == true)
        flags += "-i"
        flags += installer

        if (req.entries.size == 1) {
            val apk = req.entries.first()
            val escapedPath = apk.file.absolutePath.replace("'", "'\\''")
            val cmd = buildString {
                append("cat '").append(escapedPath).append("' | pm install -S ").append(apk.sizeBytes)
                flags.forEach { append(" '").append(it.replace("'", "'\\''")).append("'") }
            }
            return runInstall(cmd, pkg, req)
        }

        // 分包：使用 install-create / install-write（stdin 流式写入，绕过 SELinux 文件访问限制）/ install-commit
        val totalSize = req.entries.sumOf { it.sizeBytes }
        val create = buildString {
            append("pm install-create -S ").append(totalSize)
            flags.forEach { append(" '").append(it.replace("'", "'\\''")).append("'") }
        }
        val created = shell.exec(create, 60_000)
        if (!created.isSuccess) return InstallOutcome.Failure("install_create_failed", "创建安装会话失败", created.toString())
        val sessionId = Regex("\\[(\\d+)\\]").find(created.stdout)?.groupValues?.get(1)
            ?: created.stdout.trim().substringAfterLast("[").substringBefore("]")
        if (sessionId.isBlank() || sessionId.toIntOrNull() == null) {
            return InstallOutcome.Failure("install_create_failed", "无法解析会话 ID", created.toString())
        }
        for ((i, e) in req.entries.withIndex()) {
            val name = if (e.isBase) "base.apk" else (e.splitName ?: "split_$i").removeSuffix(".apk") + ".apk"
            val escapedPath = e.file.absolutePath.replace("'", "'\\''")
            val write = "cat '$escapedPath' | pm install-write -S ${e.sizeBytes} $sessionId '$name' -"
            val w = shell.exec(write, 180_000)
            if (!w.isSuccess) {
                shell.exec("pm install-abandon $sessionId")
                return InstallOutcome.Failure("install_write_failed", "写入 $name 失败", w.toString())
            }
        }
        return runInstall("pm install-commit $sessionId", pkg, req)
    }

    private fun runInstall(cmd: String, pkg: String, req: InstallRequest): InstallOutcome {
        if (req.dryRun) return InstallOutcome.Success("试运行通过（未实际安装）", pkg)
        var restore: String? = null
        if (req.disableVerification) {
            restore = shell.exec("settings get global verifier_verify_adb_installs").stdout.trim()
            shell.exec("settings put global verifier_verify_adb_installs 0")
        }
        try {
            val r = shell.exec(cmd, 300_000)
            val out = r.toString()
            return if (r.isSuccess && !out.contains("Failure", true)) {
                if (req.profile.enableManualDexopt) {
                    dexopt(
                        pkg,
                        DexoptMode.entries.firstOrNull { it.arg == req.profile.dexoptMode } ?: DexoptMode.SPEED_PROFILE,
                        req.profile.forceDexopt,
                    )
                }
                InstallOutcome.Success("Success", pkg)
            } else {
                InstallOutcome.Failure(parseErrorCode(out), parseErrorMessage(out), out)
            }
        } finally {
            restore?.let {
                if (it.isNotBlank() && it != "null") shell.exec("settings put global verifier_verify_adb_installs $it")
                else shell.exec("settings delete global verifier_verify_adb_installs")
            }
        }
    }

    private fun resolveInstaller(p: Profile, initiator: String?, forceValid: Boolean): String {
        if (forceValid) return "com.android.shell"
        val self = App.packageName
        val customized = p.installer?.takeIf { it.isNotBlank() }
        return when (p.installerMode) {
            1 -> initiator ?: self
            2 -> customized ?: self
            else -> self
        }
    }

    fun uninstall(packageName: String, keepData: Boolean, allUsers: Boolean, asSystemApp: Boolean, userId: Int = 0): InstallOutcome {
        val cmd = buildString {
            append("pm uninstall")
            if (keepData) append(" -k")
            append(" --user ").append(if (allUsers && !asSystemApp) "all" else userId)
            append(" '").append(packageName.replace("'", "'\\''")).append("'")
        }
        val r = shell.exec(cmd, 120_000)
        val out = r.toString()
        return if (r.isSuccess && out.contains("Success", true)) InstallOutcome.Success("Success", packageName)
        else InstallOutcome.Failure(parseErrorCode(out), parseErrorMessage(out), out)
    }

    fun dexopt(packageName: String, mode: DexoptMode, force: Boolean): ShellResult =
        shell.exec("cmd package compile -m ${mode.arg}${if (force) " -f" else ""} '$packageName'", 600_000)

    fun bgDexopt(): ShellResult = shell.exec("cmd package bg-dexopt-job", 1_800_000)

    fun flashModule(zip: File, impl: RootImpl? = null): InstallOutcome {
        val candidates = when (impl ?: AuthorizerManager.detectRootImplementation()) {
            RootImpl.KERNELSU -> listOf("ksud module install", "magisk --install-module", "apd module install")
            RootImpl.APATCH -> listOf("apd module install", "magisk --install-module", "ksud module install")
            else -> listOf("magisk --install-module", "ksud module install", "apd module install")
        }
        val path = "'" + zip.absolutePath.replace("'", "'\\''") + "'"
        val env = "export PATH=\$PATH:/data/adb/magisk/bin:/data/adb/ksu/bin:/data/adb/ap/bin; "
        val outputs = ArrayList<String>()
        for (c in candidates) {
            val r = shell.exec(env + "$c $path", 300_000)
            outputs += "[$c] exit=${r.exitCode}\n${r.stdout}${r.stderr}"
            if (r.isSuccess && !r.stdout.contains("not found", true) && !r.stderr.contains("not found", true)) {
                return InstallOutcome.Success("模块安装成功", null)
            }
        }
        return InstallOutcome.Failure("module_install_failed", "模块安装失败", outputs.joinToString("\n\n"))
    }

    fun setInstallerPackage(packageName: String, installer: String): ShellResult =
        shell.exec("cmd package set-installer '$packageName' '$installer'", 60_000)

    fun disableAdbInstallVerify(): ShellResult =
        shell.exec("settings put global verifier_verify_adb_installs 0; settings put global package_verifier_user_consent -1", 30_000)

    fun allowUnknownSources(packageName: String): ShellResult =
        shell.exec("appops set '$packageName' REQUEST_INSTALL_PACKAGES allow", 30_000)

    fun unarchive(packageName: String, userId: Int = 0): InstallOutcome {
        val r = shell.exec("pm unarchive --user $userId '$packageName'", 300_000)
        if (r.isSuccess) return InstallOutcome.Success("Success", packageName)
        val r2 = shell.exec("pm install-existing --user $userId '$packageName'", 300_000)
        return if (r2.isSuccess) InstallOutcome.Success("Success", packageName)
        else InstallOutcome.Failure("unarchive_failed", r2.toString(), r2.toString())
    }

    fun reboot(mode: String?): ShellResult = shell.exec(if (mode.isNullOrBlank()) "reboot" else "reboot $mode", 10_000)
    fun softReboot(): ShellResult = shell.exec("killall system_server", 10_000)
    fun userspaceRestart(): ShellResult = shell.exec("setprop ctl.restart zygote", 10_000)

    fun ignoreBatteryOptimizations(packageName: String): ShellResult =
        shell.exec("dumpsys deviceidle whitelist +'$packageName'", 30_000)

    fun grantRuntimePermissions(packageName: String, permissions: List<String>): ShellResult =
        shell.exec(permissions.joinToString("; ") { "pm grant '$packageName' '$it'" }, 60_000)

    fun installExisting(packageName: String, user: Int): ShellResult =
        shell.exec("pm install-existing --user $user '$packageName'", 120_000)

    fun hideSystemApp(packageName: String, user: Int): ShellResult =
        shell.exec("pm uninstall --user $user '$packageName'", 120_000)

    fun relaxHyperosInstallRestrictions(): ShellResult = shell.exec(
        "settings put secure install_restrict 0 2>/dev/null; settings put global verifier_verify_adb_installs 0; settings put global hidden_api_policy 1",
        30_000,
    )

    companion object {
        private val errorMap = mapOf(
            "INSTALL_FAILED_ALREADY_EXISTS" to "应用已安装（包名相同、版本相同），请先卸载再安装",
            "INSTALL_FAILED_INVALID_APK" to "无效的 APK（安装包已损坏）",
            "INSTALL_FAILED_INVALID_URI" to "无效的 URI",
            "INSTALL_FAILED_INSUFFICIENT_STORAGE" to "存储空间不足",
            "INSTALL_FAILED_DUPLICATE_PACKAGE" to "设备上已存在相同包名的应用",
            "INSTALL_FAILED_NO_SHARED_USER" to "共享 UID 的程序不存在",
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE" to "更新失败（签名或其他原因），请卸载后安装",
            "INSTALL_FAILED_SHARED_USER_INCOMPATIBLE" to "与共享 UID 的程序签名不一致",
            "INSTALL_FAILED_MISSING_SHARED_LIBRARY" to "缺失共享库",
            "INSTALL_FAILED_REPLACE_COULDNT_DELETE" to "无效的共享库",
            "INSTALL_FAILED_DEXOPT" to "DEX 优化失败",
            "INSTALL_FAILED_OLDER_SDK" to "系统版本过旧，请先升级系统",
            "INSTALL_FAILED_CONFLICTING_PROVIDER" to "存在同名的 ContentProvider",
            "INSTALL_FAILED_NEWER_SDK" to "系统版本过新，安装包不支持当前系统",
            "INSTALL_FAILED_TEST_ONLY" to "用于测试的安装包，请打开允许测试包",
            "INSTALL_FAILED_CPU_ABI_INCOMPATIBLE" to "CPU 架构不受支持",
            "INSTALL_FAILED_MISSING_FEATURE" to "安装包使用了一个无效特性",
            "INSTALL_FAILED_CONTAINER_ERROR" to "SD 卡访问失败",
            "INSTALL_FAILED_INVALID_INSTALL_LOCATION" to "无效的安装路径",
            "INSTALL_FAILED_MEDIA_UNAVAILABLE" to "SD 卡不存在",
            "INSTALL_FAILED_VERIFICATION_TIMEOUT" to "无法安装，因为验证安装包超时",
            "INSTALL_FAILED_VERIFICATION_FAILURE" to "无法安装，因为验证安装包失败",
            "INSTALL_FAILED_PACKAGE_CHANGED" to "调用程序预期调用的包装改变了",
            "INSTALL_FAILED_UID_CHANGED" to "UID 发生改变，请先卸载后再安装",
            "INSTALL_FAILED_VERSION_DOWNGRADE" to "应用降级失败，请开启允许降级或先卸载后再安装",
            "INSTALL_FAILED_PERMISSION_MODEL_DOWNGRADE" to "不允许降级权限模型",
            "INSTALL_FAILED_DUPLICATE_PERMISSION" to "该包正在尝试重新声明其他安装包已声明的权限",
            "INSTALL_FAILED_NO_CERTIFICATES" to "证书缺失",
            "INSTALL_FAILED_BAD_PERMISSION_GROUP" to "权限组无效或证书不兼容",
            "INSTALL_FAILED_BAD_DEX_METADATA" to "DEX 元数据无效",
            "INSTALL_FAILED_BAD_SIGNATURE" to "签名无效",
            "INSTALL_FAILED_USER_RESTRICTED" to "系统限制 USB 安装，请启用它",
            "INSTALL_FAILED_UNAVAILABLE" to "安装服务不可用",
            "INSTALL_FAILED_OTHER_STAGED_SESSION_IN_PROGRESS" to "有其他阶段安装正在进行",
            "INSTALL_FAILED_APEX_SIGNATURE_MISMATCH" to "APEX 签名不匹配",
            "INSTALL_FAILED_SESSION_INVALID" to "安装会话无效",
            "INSTALL_PARSE_FAILED_NOT_APK" to "文件不是 APK",
            "INSTALL_PARSE_FAILED_BAD_MANIFEST" to "Manifest 损坏",
            "INSTALL_PARSE_FAILED_UNEXPECTED_EXCEPTION" to "解析失败",
            "INSTALL_PARSE_FAILED_NO_CERTIFICATES" to "证书缺失",
            "INSTALL_PARSE_FAILED_INCONSISTENT_CERTIFICATES" to "签名证书不一致",
            "INSTALL_PARSE_FAILED_CERTIFICATE_ENCODING" to "证书编码错误",
            "INSTALL_PARSE_FAILED_BAD_PACKAGE_NAME" to "包名无效",
            "INSTALL_PARSE_FAILED_BAD_SHARED_USER_ID" to "非预装应用禁止使用系统级 UID",
            "INSTALL_PARSE_FAILED_MANIFEST_EMPTY" to "Manifest 中没有 application 标签",
            "DELETE_FAILED_INTERNAL_ERROR" to "包管理服务内部错误",
            "DELETE_FAILED_DEVICE_POLICY_MANAGER" to "卸载操作被设备政策禁用",
            "DELETE_FAILED_USER_RESTRICTED" to "系统限制卸载",
            "DELETE_FAILED_OWNER_BLOCKED" to "卸载操作被所有者禁用",
            "DELETE_FAILED_APP_PINNED" to "卸载操作被阻止，因为该应用已固定",
            "DELETE_FAILED_USED_SHARED_LIBRARY" to "卸载操作被阻止，因为该应用正作为共享库使用",
        )

        fun parseErrorCode(raw: String): String {
            val m = Regex("\\[([-_A-Za-z0-9]+)\\]").find(raw)
                ?: return if (raw.contains("Success", true)) "success" else "unknown"
            return m.groupValues[1]
        }

        fun parseErrorMessage(raw: String): String {
            val code = parseErrorCode(raw)
            errorMap[code]?.let { return it }
            if (raw.contains("not installed", true)) return "应用未安装"
            if (raw.contains("Unknown package", true) || raw.contains("not found", true)) return "找不到对应包名的应用"
            if (raw.contains("Aborted", true)) return "操作被取消"
            if (raw.contains("denied", true) || raw.contains("Permission Denial", true)) return "权限不足，请检查授权方式"
            return raw.trim().lines().lastOrNull { it.isNotBlank() } ?: "未知错误"
        }
    }
}

/** 无特权安装：系统 PackageInstaller 会话 + 用户确认 */
class SessionInstaller(private val context: Context) {
    private val pm = context.packageManager
    private val installer: PackageInstaller get() = pm.packageInstaller

    fun install(req: InstallRequest, intentSender: android.app.PendingIntent): InstallOutcome {
        val base = req.entries.filter { it.isBase }
        if (base.isEmpty()) return InstallOutcome.Failure("no_base", "缺少主包", "")
        val p = req.profile
        // 包含主包时（无论是单 APK 还是多 APK 分包）均必须使用 MODE_FULL_INSTALL
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        val pkg = base.first().packageName
        if (pkg != null) params.setAppPackageName(pkg)
        params.setInstallReason(p.installReason)
        if (Build.VERSION.SDK_INT >= 33 && p.enableCustomizePackageSource) params.setPackageSource(p.packageSource)
        params.setInstallerPackageName(App.packageName)
        params.setSize(req.entries.sumOf { it.sizeBytes })
        if (p.requestUpdateOwnership && Build.VERSION.SDK_INT >= 34) params.setRequestUpdateOwnership(true)
        if (Build.VERSION.SDK_INT >= 31 && req.settings.installWithoutUserAction) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        if (p.allowTestOnly) params.setInstallFlagsReflect(0x1000000)
        return try {
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                for ((i, e) in req.entries.withIndex()) {
                    val name = if (e.isBase) "base.apk" else (e.splitName ?: "split_$i").removeSuffix(".apk") + ".apk"
                    session.openWrite(name, 0, e.sizeBytes).use { out ->
                        e.file.inputStream().use { it.copyTo(out) }
                        session.fsync(out)
                    }
                }
                session.commit(intentSender.intentSender)
            }
            InstallOutcome.Success("pending", pkg)
        } catch (e: Exception) {
            InstallOutcome.Failure("session_failed", e.message ?: e.toString(), e.toString())
        }
    }

    private fun PackageInstaller.SessionParams.setInstallFlagsReflect(bit: Int) {
        try {
            val f = PackageInstaller.SessionParams::class.java.getDeclaredField("installFlags").apply { isAccessible = true }
            f.setInt(this, f.getInt(this) or bit)
        } catch (_: Throwable) {
        }
    }

    fun uninstall(packageName: String, keepData: Boolean, allUsers: Boolean, intentSender: android.app.PendingIntent): InstallOutcome {
        return try {
            if (Build.VERSION.SDK_INT >= 34) {
                val flags = (if (keepData) 1 else 0) or (if (allUsers) 2 else 0)
                installer.uninstall(android.content.pm.VersionedPackage(packageName, -1), flags, intentSender.intentSender)
            } else {
                installer.uninstall(packageName, intentSender.intentSender)
            }
            InstallOutcome.Success("pending", packageName)
        } catch (e: Exception) {
            InstallOutcome.Failure("uninstall_failed", e.message ?: e.toString(), e.toString())
        }
    }

    fun unarchive(packageName: String): InstallOutcome {
        return try {
            val m = PackageManager::class.java.getMethod("restoreArchivedPackage", String::class.java)
            val r = m.invoke(pm, packageName) as Int
            if (r == 0) InstallOutcome.Success("pending", packageName)
            else InstallOutcome.Failure("unarchive_failed", "restoreArchivedPackage=$r", "")
        } catch (e: Exception) {
            InstallOutcome.Failure("unarchive_unsupported", "当前系统不支持取消归档（需要 Android 15+）", e.message ?: "")
        }
    }
}

/** 锁定/清除默认安装器（优先使用 ROOT app_process 调用 IPackageManager，与 InstallerX-Revived 同原理；备选 Dhizuku） */
object DefaultInstallerLock {
    private const val INSTALLER_CLS = "com.hyperkit.module.install.InstallerActivity"
    private const val LOCK_MAIN_CLS = "com.hyperkit.module.privileged.RootInstallerLockMain"

    fun installerIntent(context: Context): Intent = Intent("android.content.pm.action.CONFIRM_INSTALL")
        .setClassName(context.packageName, INSTALLER_CLS)

    private fun runViaRoot(context: Context, enable: Boolean): ShellResult {
        val apkPath = context.applicationInfo.sourceDir
        val userId = android.os.Process.myUid() / 100000
        val action = if (enable) "lock" else "unlock"
        val escapedApk = apkPath.replace("'", "'\\''")
        val cmd = "CLASSPATH='$escapedApk' app_process /system/bin $LOCK_MAIN_CLS $action '${context.packageName}' '$INSTALLER_CLS' $userId"
        return RootShell().exec(cmd, timeoutMs = 20_000)
    }

    private fun systemService(name: String): IBinder? = try {
        Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java).invoke(null, name) as? IBinder
    } catch (_: Throwable) {
        null
    }

    private fun devicePolicyManager(context: Context, binder: IBinder): DevicePolicyManager? = runCatching {
        DevicePolicyManager::class.java.constructors.firstOrNull {
            it.parameterTypes.size == 2 && it.parameterTypes[1] == IBinder::class.java
        }!!.newInstance(context, binder) as DevicePolicyManager
    }.getOrNull()

    fun lock(context: Context): ShellResult {
        if (AuthorizerManager.isRootAvailable()) {
            val r = runViaRoot(context, enable = true)
            if (r.isSuccess) return r
            // 若 ROOT 失败且 Dhizuku 可用则回退
            if (!AuthorizerManager.isDhizukuAvailable(context)) return r
        }
        return try {
            val clazz = Class.forName("com.rosan.dhizuku.api.Dhizuku")
            if (!(clazz.getMethod("init", Context::class.java).invoke(null, context) as Boolean)) {
                return ShellResult(-3, "", "需要 ROOT 权限或 Dhizuku 设备所有者权限")
            }
            val owner = clazz.getMethod("getOwnerComponent", Context::class.java).invoke(null, context) as ComponentName
            val binder = clazz.getMethod("binderWrapper", IBinder::class.java).invoke(null, systemService("device_policy")) as IBinder
            val dpm = devicePolicyManager(context, binder) ?: return ShellResult(-2, "", "DevicePolicyManager unavailable")
            val filter = android.content.IntentFilter().apply {
                addAction(Intent.ACTION_VIEW)
                addAction(Intent.ACTION_INSTALL_PACKAGE)
                addDataType("application/vnd.android.package-archive")
                addCategory(Intent.CATEGORY_DEFAULT)
                addDataScheme("content")
                addDataScheme("file")
            }
            DevicePolicyManager::class.java.getMethod(
                "addPersistentPreferredActivity",
                ComponentName::class.java,
                android.content.IntentFilter::class.java,
                ComponentName::class.java,
            ).invoke(dpm, owner, filter, installerIntent(context).component!!)
            ShellResult(0, "locked", "")
        } catch (e: Exception) {
            ShellResult(-2, "", e.message ?: e.toString())
        }
    }

    fun unlock(context: Context): ShellResult {
        if (AuthorizerManager.isRootAvailable()) {
            val r = runViaRoot(context, enable = false)
            if (r.isSuccess) return r
            if (!AuthorizerManager.isDhizukuAvailable(context)) return r
        }
        return try {
            val clazz = Class.forName("com.rosan.dhizuku.api.Dhizuku")
            if (!(clazz.getMethod("init", Context::class.java).invoke(null, context) as Boolean)) {
                return ShellResult(-3, "", "需要 ROOT 权限或 Dhizuku 设备所有者权限")
            }
            val owner = clazz.getMethod("getOwnerComponent", Context::class.java).invoke(null, context) as ComponentName
            val binder = clazz.getMethod("binderWrapper", IBinder::class.java).invoke(null, systemService("device_policy")) as IBinder
            val dpm = devicePolicyManager(context, binder) ?: return ShellResult(-2, "", "DevicePolicyManager unavailable")
            DevicePolicyManager::class.java.getMethod("clearPackagePersistentPreferredActivities", String::class.java).invoke(dpm, owner.packageName)
            ShellResult(0, "unlocked", "")
        } catch (e: Exception) {
            ShellResult(-2, "", e.message ?: e.toString())
        }
    }

    fun isLocked(context: Context): Boolean = try {
        val resolved = context.packageManager.resolveActivity(
            Intent(Intent.ACTION_VIEW)
                .addCategory(Intent.CATEGORY_DEFAULT)
                .setDataAndType(Uri.parse("content://storage/emulated/0/test.apk"), "application/vnd.android.package-archive"),
            PackageManager.MATCH_DEFAULT_ONLY,
        )
        resolved?.activityInfo?.packageName == context.packageName
    } catch (_: Exception) {
        false
    }
}
