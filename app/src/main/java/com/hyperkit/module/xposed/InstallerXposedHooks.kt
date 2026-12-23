package com.hyperkit.module.xposed

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.lang.reflect.Modifier

/**
 * Xposed 接管安装器：
 *  - 强制把系统的安装确认（CONFIRM_INSTALL / INSTALL_PACKAGE / VIEW apk）解析到本模块的 InstallerActivity
 *  - 对作用域内应用发起的安装会话自动批准（无需用户操作）
 *  - 用户黑名单：禁止安装指定包名
 */
object InstallerXposedHooks {
    private const val MODULE_PKG = HookPrefs.MODULE_PKG
    private const val INSTALLER_ACTIVITY = "$MODULE_PKG.install.InstallerActivity"
    private const val INSTALL_REQUIRE_USER_ACTION = 0x400
    private const val INSTALL_FROM_ADB = 0x400000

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
        safely("ForceDefaultInstaller") { hookResolveIntent(cl) }
        safely("AutoApproveSession") {
            hookCreateSession(cl)
            hookCommit(cl)
        }
        XLog.i("InstallerXposedHooks registered")
    }

    private fun resolveOurInstaller(): ResolveInfo? {
        cachedResolveInfo?.let { return it }
        val pm = systemContext()?.packageManager ?: return null
        val target = Intent(Intent.ACTION_INSTALL_PACKAGE).setComponent(ComponentName(MODULE_PKG, INSTALLER_ACTIVITY))
        val ri = try {
            pm.resolveActivity(target, PackageManager.MATCH_DIRECT_BOOT_AWARE or PackageManager.MATCH_DIRECT_BOOT_UNAWARE)
        } catch (_: Throwable) {
            null
        }
        if (ri != null) cachedResolveInfo = ri
        return ri
    }

    /** 让系统把安装意图解析到本模块（延迟解析 ResolveInfo，避免启动早期 PMS 未就绪） */
    private fun hookResolveIntent(cl: ClassLoader) {
        val pms = findClassOrNull("com.android.server.pm.PackageManagerService", cl) ?: return
        pms.declaredMethods.filter {
            it.name == "resolveIntent" && it.parameterTypes.firstOrNull() == Intent::class.java && Modifier.isPublic(it.modifiers)
        }.forEach { m ->
            hook(m, { param ->
                if (!HookPrefs.xposedForceInstaller) return@hook
                val intent = param.args.firstOrNull() as? Intent ?: return@hook
                val action = intent.action ?: return@hook
                if (action !in installActions && !(action == Intent.ACTION_VIEW && intent.type == "application/vnd.android.package-archive")) return@hook
                if (intent.component != null) return@hook
                val result = param.result
                val rp = result?.let { r ->
                    runCatching { XposedHelpers.getObjectField(r, "activityInfo") as? android.content.pm.ActivityInfo }.getOrNull()
                }
                if (rp?.packageName == MODULE_PKG) return@hook
                val ourInfo = resolveOurInstaller() ?: return@hook
                param.result = ourInfo
            })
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
