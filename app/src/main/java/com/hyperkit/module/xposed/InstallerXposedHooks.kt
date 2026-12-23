package com.hyperkit.module.xposed

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.os.Bundle
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

/**
 * Xposed 接管安装器（全版本兼容 Android 9 ~ 16 & HyperOS）：
 *  1. System Server 路由拦截：Hook ResolveIntentHelper / ComputerEngine / PackageManagerService / ActivityStarter
 *  2. 系统安装器进程兜底重定向：Hook com.miui.packageinstaller / com.android.packageinstaller / com.google.android.packageinstaller 的 Activity.onCreate
 *  3. 自动批准会话 & 黑名单拦截
 */
object InstallerXposedHooks {
    private const val MODULE_PKG = HookPrefs.MODULE_PKG
    private const val INSTALLER_ACTIVITY = "$MODULE_PKG.install.InstallerActivity"
    private const val INSTALL_REQUIRE_USER_ACTION = 0x400
    private const val INSTALL_FROM_ADB = 0x400000

    private val systemInstallerPkgs = setOf(
        "com.miui.packageinstaller",
        "com.android.packageinstaller",
        "com.google.android.packageinstaller",
    )

    @Suppress("DEPRECATION")
    private val installActions = setOf(
        Intent.ACTION_INSTALL_PACKAGE,
        "android.content.pm.action.CONFIRM_INSTALL",
        "android.content.pm.action.CONFIRM_PERMISSIONS",
        "android.content.pm.action.CONFIRM_PRE_APPROVAL",
    )

    @Volatile
    private var cachedResolveInfo: ResolveInfo? = null

    fun apply(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        safely("ForceDefaultInstaller") {
            hookResolveIntent(cl)
            hookActivityStarter(cl)
        }
        safely("AutoApproveSession") {
            hookCreateSession(cl)
            hookCommit(cl)
        }
        XLog.i("InstallerXposedHooks registered (Android 9-16 + HyperOS)")
    }

    /** 判断一个 Intent 是否为 APK 安装请求（排除卸载与自身） */
    private fun isApkInstallIntent(intent: Intent?): Boolean {
        intent ?: return false
        if (intent.component?.packageName == MODULE_PKG) return false
        val action = intent.action ?: ""
        if (action == Intent.ACTION_DELETE || action == "android.intent.action.UNINSTALL_PACKAGE") return false
        if (action in installActions) return true
        if (action == Intent.ACTION_VIEW) {
            val type = intent.type?.lowercase() ?: ""
            val dataStr = intent.data?.toString()?.lowercase() ?: ""
            if (type == "application/vnd.android.package-archive") return true
            if (dataStr.endsWith(".apk") || dataStr.contains(".apk?")) return true
        }
        // HyperOS 内部直接拉起系统安装器携带 APK URI 的场景
        val targetPkg = intent.component?.packageName ?: intent.`package`
        if (targetPkg in systemInstallerPkgs) {
            val dataStr = intent.data?.toString()?.lowercase() ?: ""
            val type = intent.type?.lowercase() ?: ""
            if (type == "application/vnd.android.package-archive" || dataStr.endsWith(".apk") || intent.hasExtra("android.content.pm.extra.SESSION_ID")) {
                return true
            }
        }
        return false
    }

    private fun resolveOurInstaller(): ResolveInfo? {
        cachedResolveInfo?.let { return it }
        val pm = systemContext()?.packageManager ?: return null
        @Suppress("DEPRECATION")
        val target = Intent(Intent.ACTION_INSTALL_PACKAGE).setComponent(ComponentName(MODULE_PKG, INSTALLER_ACTIVITY))
        val ri = try {
            pm.resolveActivity(target, PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE)
        } catch (_: Throwable) {
            null
        }
        if (ri != null) cachedResolveInfo = ri
        return ri
    }

    /** Layer 1：Hook Android 13-16 的 ResolveIntentHelper / ComputerEngine 与旧版 PMS */
    private fun hookResolveIntent(cl: ClassLoader) {
        val resolveTargets = listOf(
            "com.android.server.pm.ResolveIntentHelper" to "resolveIntentInternal",
            "com.android.server.pm.ComputerEngine" to "resolveIntentInternal",
            "com.android.server.pm.PackageManagerService" to "resolveIntent",
            "com.android.server.pm.PackageManagerService" to "resolveIntentInternal",
        )
        var hookedCount = 0
        for ((clsName, methodName) in resolveTargets) {
            val cls = findClassOrNull(clsName, cl) ?: continue
            cls.declaredMethods.filter { it.name == methodName }.forEach { m ->
                hook(m, { param ->
                    if (!HookPrefs.xposedForceInstaller) return@hook
                    val intent = param.args.firstOrNull { it is Intent } as? Intent ?: return@hook
                    if (!isApkInstallIntent(intent)) return@hook
                    // 若显式指定了非系统安装器组件，不强行劫持
                    val compPkg = intent.component?.packageName
                    if (compPkg != null && compPkg !in systemInstallerPkgs) return@hook
                    val res = param.result
                    val resPkg = res?.let { r ->
                        runCatching { XposedHelpers.getObjectField(r, "activityInfo") as? android.content.pm.ActivityInfo }.getOrNull()?.packageName
                    }
                    if (resPkg == MODULE_PKG) return@hook
                    val ourInfo = resolveOurInstaller() ?: return@hook
                    param.result = ourInfo
                })
                hookedCount++
            }
        }
        XLog.i("hookResolveIntent attached to $hookedCount methods")
    }

    /** Layer 2：Hook ActivityStarter，直接改写 HyperOS 显式发往 com.miui.packageinstaller 的 Intent */
    private fun hookActivityStarter(cl: ClassLoader) {
        val starter = findClassOrNull("com.android.server.wm.ActivityStarter", cl) ?: return
        starter.declaredMethods.filter { it.name == "executeRequest" }.forEach { m ->
            hook(m, { param ->
                if (!HookPrefs.xposedForceInstaller) return@hook
                val req = param.args.firstOrNull() ?: return@hook
                val intent = runCatching { XposedHelpers.getObjectField(req, "intent") as? Intent }.getOrNull() ?: return@hook
                if (!isApkInstallIntent(intent)) return@hook
                val targetPkg = intent.component?.packageName ?: intent.`package`
                if (targetPkg != null && targetPkg !in systemInstallerPkgs) return@hook
                if (resolveOurInstaller() == null) return@hook
                intent.component = ComponentName(MODULE_PKG, INSTALLER_ACTIVITY)
                intent.`package` = MODULE_PKG
            }, before = true)
        }
    }

    /** Layer 3：在系统安装器进程内兜底重定向到 HyperKit */
    fun applySystemInstallerRedirect(lpparam: LoadPackageParam) {
        safely("SystemInstallerRedirect:${lpparam.packageName}") {
            val onCreate = findMethod(Activity::class.java, "onCreate", Bundle::class.java) ?: return@safely
            hook(onCreate, { param ->
                if (!HookPrefs.xposedForceInstaller) return@hook
                val act = param.thisObject as? Activity ?: return@hook
                val actName = act.javaClass.name
                // 仅拦截安装入口页面，不拦截卸载/权限管理页
                if (actName.contains("Uninstall", true) || actName.contains("Permission", true)) return@hook
                val intent = act.intent ?: return@hook
                if (!isApkInstallIntent(intent)) return@hook
                val forward = Intent(intent).apply {
                    component = ComponentName(MODULE_PKG, INSTALLER_ACTIVITY)
                    `package` = MODULE_PKG
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val ok = runCatching { act.startActivity(forward); true }.getOrDefault(false)
                if (ok) {
                    act.finish()
                }
            }, before = false)
        }
    }

    private fun callerPackage(): String? = try {
        val uid = android.os.Binder.getCallingUid()
        systemContext()?.packageManager?.getPackagesForUid(uid)?.firstOrNull()
    } catch (_: Throwable) {
        null
    }

    private fun hookCreateSession(cl: ClassLoader) {
        val svc = findClassOrNull("com.android.server.pm.PackageInstallerService", cl) ?: return
        val paramsClass = findClassOrNull("android.content.pm.PackageInstaller\$SessionParams", cl) ?: return
        val create = svc.declaredMethods.firstOrNull { it.name == "createSession" && it.parameterTypes.firstOrNull() == paramsClass } ?: return
        hook(create, { param ->
            val params = param.args.firstOrNull() ?: return@hook
            val pkg = runCatching { XposedHelpers.callMethod(params, "getAppPackageName") as? String }.getOrNull()
            if (pkg != null && pkg in HookPrefs.blacklistPackages) {
                param.throwable = IllegalStateException("INSTALL_FAILED_BLOCKED_BY_PROFILE: $pkg is blocked by HyperKit blacklist")
                return@hook
            }
            if (!HookPrefs.xposedAutoApprove) return@hook
            val caller = callerPackage() ?: return@hook
            if (caller !in HookPrefs.autoApproveScopes) return@hook
            try {
                val f = paramsClass.getDeclaredField("installFlags").apply { isAccessible = true }
                var flags = f.getInt(params)
                flags = flags and INSTALL_REQUIRE_USER_ACTION.inv()
                if (caller == "com.android.shell") flags = flags or INSTALL_FROM_ADB
                f.setInt(params, flags)
                XposedHelpers.callMethod(params, "setInstallerPackageName", MODULE_PKG)
            } catch (t: Throwable) {
                XLog.d("auto approve flags failed: $t")
            }
        }, before = true)
    }

    private fun hookCommit(cl: ClassLoader) {
        val session = findClassOrNull("com.android.server.pm.PackageInstallerSession", cl) ?: return
        hookAll(session, "commit", before = true) { param ->
            val self = param.thisObject ?: return@hookAll
            val installer = runCatching { XposedHelpers.getObjectField(self, "mInstallerPackageName") as? String }.getOrNull()
            val appPkg = runCatching { XposedHelpers.getObjectField(self, "mAppPackageName") as? String }.getOrNull()
            if (appPkg != null && appPkg in HookPrefs.blacklistPackages && installer != MODULE_PKG) {
                param.throwable = IllegalStateException("INSTALL_FAILED_BLOCKED_BY_PROFILE: $appPkg is blocked by HyperKit blacklist")
                return@hookAll
            }
            if (!HookPrefs.xposedAutoApprove) return@hookAll
            val scopes = HookPrefs.autoApproveScopes
            if (installer == null || installer !in scopes) return@hookAll
            runCatching { session.getDeclaredField("mPermissionsManuallyAccepted").apply { isAccessible = true }.setBoolean(self, true) }
            runCatching { session.getDeclaredField("mUserActionRequired").apply { isAccessible = true }.setBoolean(self, false) }
            runCatching {
                val f = session.getDeclaredField("mInstallFlags").apply { isAccessible = true }
                f.setInt(self, f.getInt(self) and INSTALL_REQUIRE_USER_ACTION.inv())
            }
        }
    }
}
