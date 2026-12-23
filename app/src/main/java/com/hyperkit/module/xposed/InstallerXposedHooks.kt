package com.hyperkit.module.xposed

import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

/**
 * Xposed 安装会话增强（安全、轻量，不 Hook ResolveIntent/ActivityStarter，彻底杜绝 system_server 递归崩溃）：
 *  - 对作用域内应用发起的安装会话自动批准（无需用户操作）
 *  - 用户黑名单：禁止安装指定包名
 *
 * 注意：默认安装器接管采用与 InstallerX-Revived 相同的 ROOT IPackageManager.addPersistentPreferredActivity 机制，
 * 无需重启且永不触发 LSPosed 安全模式。
 */
object InstallerXposedHooks {
    private const val MODULE_PKG = HookPrefs.MODULE_PKG
    private const val INSTALL_REQUIRE_USER_ACTION = 0x400
    private const val INSTALL_FROM_ADB = 0x400000

    fun apply(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        safely("AutoApproveSession") {
            hookCreateSession(cl)
            hookCommit(cl)
        }
        XLog.i("InstallerXposedHooks registered (safe mode free)")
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
            val blacklist = HookPrefs.blacklistPackages
            if (blacklist.isNotEmpty()) {
                val params = param.args.firstOrNull()
                val pkg = params?.let { runCatching { XposedHelpers.callMethod(it, "getAppPackageName") as? String }.getOrNull() }
                if (pkg != null && pkg in blacklist) {
                    param.throwable = IllegalStateException("INSTALL_FAILED_BLOCKED_BY_PROFILE: $pkg is blocked by HyperKit blacklist")
                    return@hook
                }
            }
            if (!HookPrefs.xposedAutoApprove) return@hook
            val scopes = HookPrefs.autoApproveScopes
            if (scopes.isEmpty()) return@hook
            val caller = callerPackage() ?: return@hook
            if (caller !in scopes) return@hook
            val params = param.args.firstOrNull() ?: return@hook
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
            val blacklist = HookPrefs.blacklistPackages
            if (blacklist.isNotEmpty()) {
                val installer = runCatching { XposedHelpers.getObjectField(self, "mInstallerPackageName") as? String }.getOrNull()
                val appPkg = runCatching { XposedHelpers.getObjectField(self, "mAppPackageName") as? String }.getOrNull()
                if (appPkg != null && appPkg in blacklist && installer != MODULE_PKG) {
                    param.throwable = IllegalStateException("INSTALL_FAILED_BLOCKED_BY_PROFILE: $appPkg is blocked by HyperKit blacklist")
                    return@hookAll
                }
            }
            if (!HookPrefs.xposedAutoApprove) return@hookAll
            val scopes = HookPrefs.autoApproveScopes
            if (scopes.isEmpty()) return@hookAll
            val installer = runCatching { XposedHelpers.getObjectField(self, "mInstallerPackageName") as? String }.getOrNull()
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
