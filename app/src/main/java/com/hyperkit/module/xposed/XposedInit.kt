package com.hyperkit.module.xposed

import android.content.SharedPreferences
import android.os.SystemClock
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.lang.reflect.Member

/** Xposed 日志 */
object XLog {
    private const val TAG = "HyperKit"
    fun i(msg: String) = XposedBridge.log("[$TAG] $msg")
    fun d(msg: String) = XposedBridge.log("[$TAG][D] $msg")
    fun e(msg: String, t: Throwable? = null) {
        XposedBridge.log("[$TAG][E] $msg")
        t?.let { XposedBridge.log(it) }
    }
}

/** system_server 中获取 systemContext（ActivityThread 为隐藏 API，反射调用） */
fun systemContext(): android.content.Context? = try {
    val at = Class.forName("android.app.ActivityThread").getMethod("currentActivityThread").invoke(null)
    at.javaClass.getMethod("getSystemContext").invoke(at) as? android.content.Context
} catch (_: Throwable) {
    null
}

/**
 * 读取模块端的开关（world-readable prefs，带节流热重载，避免高频 I/O 拖慢 system_server）。
 */
object HookPrefs {
    const val MODULE_PKG = "io.github.yunyu614.hyperkit"
    private const val FILE = "xposed_prefs"

    @Volatile
    private var lastReloadMs = 0L

    private val xsp: XSharedPreferences? by lazy {
        try {
            XSharedPreferences(MODULE_PKG, FILE).apply {
                makeWorldReadable()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun currentPrefs(): SharedPreferences {
        val x = xsp ?: return EmptyPrefs
        return try {
            val now = SystemClock.elapsedRealtime()
            if (now - lastReloadMs > 3000L) {
                lastReloadMs = now
                if (x.hasFileChanged()) x.reload()
            }
            if (x.file.canRead()) x else EmptyPrefs
        } catch (_: Throwable) {
            EmptyPrefs
        }
    }

    private object EmptyPrefs : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = mutableMapOf<String, Any?>()
        override fun getString(key: String?, defValue: String?): String? = defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = defValue
        override fun getLong(key: String?, defValue: Long): Long = defValue
        override fun getFloat(key: String?, defValue: Float): Float = defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = defValue
        override fun contains(key: String?): Boolean = false
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    fun bool(key: String, def: Boolean = false): Boolean = try {
        currentPrefs().getBoolean(key, def)
    } catch (_: Throwable) {
        def
    }

    fun string(key: String, def: String = ""): String = try {
        currentPrefs().getString(key, def) ?: def
    } catch (_: Throwable) {
        def
    }

    // 核心破解：常用安全项默认开启，高危项默认关闭
    val cpDowngrade get() = bool("cp_downgrade", true)
    val cpBypassMinSdk get() = bool("cp_bypass_min_sdk", true)
    val cpBypassVerification get() = bool("cp_bypass_verification", false)
    val cpBypassArsc get() = bool("cp_bypass_resource_arsc_restrictions", false)
    val cpBypassDigest get() = bool("cp_bypass_digest", true)
    val cpBypassExactSigMatch get() = bool("cp_bypass_exact_sig_match", false)
    val cpUsePreviousSignatures get() = bool("cp_use_previous_signatures", false)
    val cpAllowHiddenApis get() = bool("cp_allow_hidden_apis_for_system_apps", false)
    val cpBypassSharedUser get() = bool("cp_bypass_shared_user", false)
    val cpDisableVerificationAgent get() = bool("cp_disable_verification_agent", true)
    val cpDisableDeveloperVerification get() = bool("cp_disable_developer_verification", false)
    val cpDisableHyperosAdb get() = bool("cp_disable_hyperos_adb_install_restrictions", true)
    val cpBypassBlock get() = bool("cp_bypass_block", false)

    // 主题破解：默认全开
    val tcEnabled get() = bool("tc_enabled", true)
    val tcThemeStore get() = bool("tc_theme_store", true)
    val tcPersonalAssistant get() = bool("tc_personal_assistant", true)
    val tcLauncher get() = bool("tc_launcher", true)
    val tcSystemDrm get() = bool("tc_system_drm", true)
    val tcLargeIcon get() = bool("tc_large_icon_rights", true)

    // 安装接管（会话自动批准与黑名单）
    val xposedForceInstaller get() = bool("xposed_force_default_installer", true)
    val xposedAutoApprove get() = bool("xposed_auto_approve_sessions", true)
    val autoApproveScopes: Set<String> get() = string("auto_approve_scopes").split(',').filter { it.isNotBlank() }.toSet()
    val blacklistPackages: Set<String> get() = string("blacklist_packages").split(',').filter { it.isNotBlank() }.toSet()
    val blacklistSharedUids: Set<String> get() = string("blacklist_shared_uids").split(',').filter { it.isNotBlank() }.toSet()
}

// ---------- Hook 辅助 ----------
inline fun hook(
    method: Member?,
    crossinline body: (XC_MethodHook.MethodHookParam) -> Unit,
    before: Boolean = false,
): XC_MethodHook.Unhook? {
    if (method == null) return null
    return try {
        XposedBridge.hookMethod(method, object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                if (before) try {
                    body(param)
                } catch (t: Throwable) {
                    XLog.e("hook before ${method.name}", t)
                }
            }

            override fun afterHookedMethod(param: MethodHookParam) {
                if (!before) try {
                    body(param)
                } catch (t: Throwable) {
                    XLog.e("hook after ${method.name}", t)
                }
            }
        })
    } catch (t: Throwable) {
        XLog.e("hookMethod failed: ${method.name}", t)
        null
    }
}

inline fun hookAll(
    cls: Class<*>?,
    name: String,
    before: Boolean = false,
    crossinline body: (XC_MethodHook.MethodHookParam) -> Unit,
): Int {
    if (cls == null) return 0
    val methods = try {
        cls.declaredMethods.filter { it.name == name }
    } catch (_: Throwable) {
        return 0
    }
    methods.forEach { hook(it, body, before = before) }
    return methods.size
}

fun returnConstant(method: Member?, value: Any?): XC_MethodHook.Unhook? =
    hook(method, { it.result = value }, before = true)

fun findMethod(cls: Class<*>?, name: String, vararg params: Class<*>): Member? {
    if (cls == null) return null
    return try {
        XposedHelpers.findMethodExactIfExists(cls, name, *params)
    } catch (_: Throwable) {
        null
    }
}

fun findClassOrNull(name: String, cl: ClassLoader): Class<*>? = try {
    Class.forName(name, false, cl)
} catch (_: Throwable) {
    null
}

private val deoptimizeMethodHandle: java.lang.reflect.Method? by lazy {
    try {
        XposedBridge::class.java.getDeclaredMethod("deoptimizeMethod", Member::class.java).apply { isAccessible = true }
    } catch (_: Throwable) {
        null
    }
}

/** 调用 LSPosed 的 XposedBridge.deoptimizeMethod，防止 ART 内联导致被 Hook 的签名/校验方法失效 */
fun deoptimize(method: Member?): Boolean {
    if (method == null) return false
    return try {
        val m = deoptimizeMethodHandle ?: return false
        m.invoke(null, method)
        true
    } catch (t: Throwable) {
        XLog.e("deoptimize failed: ${method.name}", t)
        false
    }
}

inline fun safely(tag: String, body: () -> Unit) {
    try {
        body()
    } catch (t: Throwable) {
        XLog.e("[$tag] hook failed", t)
    }
}

/** 模块入口 */
class XposedInit : IXposedHookLoadPackage {
    override fun handleLoadPackage(lpparam: LoadPackageParam) {
        if (lpparam.packageName == HookPrefs.MODULE_PKG) {
            safely("SelfActive") {
                val cls = findClassOrNull("com.hyperkit.module.ui.ModuleStatus", lpparam.classLoader)
                returnConstant(findMethod(cls, "isHookedByXposed"), true)
            }
            return
        }
        when (lpparam.packageName) {
            "android" -> {
                CorePatchHooks.apply(lpparam)
                ThemeCrackHooks.applySystem(lpparam)
                InstallerXposedHooks.apply(lpparam)
            }
            "com.android.thememanager" -> ThemeCrackHooks.applyThemeStore(lpparam)
            "com.miui.personalassistant" -> ThemeCrackHooks.applyPersonalAssistant(lpparam)
            "com.miui.home" -> ThemeCrackHooks.applyLauncher(lpparam)
        }
    }
}
