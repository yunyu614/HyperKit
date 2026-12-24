package com.hyperkit.module.xposed

import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.io.File

/**
 * HyperOS 主题破解：完整对齐原版 HyperOSTheme 逻辑（主题 / 字体 / 大图标 / 小组件）。
 * 作用域：android（DRM）、com.android.thememanager、com.miui.personalassistant、com.miui.home
 */
object ThemeCrackHooks {

    // ---------- android（system_server）：主题校验时 DRM 直接放行（线程安全 ThreadLocal） ----------
    fun applySystem(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        safely("ThemeReceiverHook") {
            val receiver = findClassOrNull("miui.drm.ThemeReceiver", cl) ?: return@safely
            val drm = findClassOrNull("miui.drm.DrmManager", cl) ?: return@safely
            val success = drm.classes.firstOrNull { it.simpleName == "DrmResult" }
                ?.enumConstants?.firstOrNull { it.toString().contains("SUCCESS") }

            val inValidateTheme = ThreadLocal<Boolean>()
            hookAll(receiver, "validateTheme", before = true) {
                if (HookPrefs.tcEnabled && HookPrefs.tcSystemDrm) inValidateTheme.set(true)
            }
            hookAll(receiver, "validateTheme", before = false) {
                inValidateTheme.remove()
            }
            drm.declaredMethods.filter { it.name == "isLegal" }.forEach { m ->
                hook(m, { param ->
                    if (inValidateTheme.get() == true && HookPrefs.tcEnabled && HookPrefs.tcSystemDrm && success != null) {
                        param.result = success
                    }
                }, before = true)
            }
        }
    }

    // ---------- 主题商店（com.android.thememanager） ----------
    fun applyThemeStore(lpparam: LoadPackageParam) {
        if (!HookPrefs.tcEnabled || !HookPrefs.tcThemeStore) return
        val cl = lpparam.classLoader
        val apkPath = lpparam.appInfo?.sourceDir
        safely("ThemeStoreHooks") {
            // 1. OnlineResourceDetail.toResource：标记 bought = true（对齐原版 afterHook）
            findClassOrNull("com.android.thememanager.detail.theme.model.OnlineResourceDetail", cl)
                ?.declaredMethods?.filter { it.name == "toResource" }?.forEach { m ->
                    hook(m, { param ->
                        if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) {
                            runCatching { XposedHelpers.setObjectField(param.thisObject, "bought", true) }
                        }
                    }, before = false)
                }

            // 2. DiscountPriceView：(int, int) -> void 将 args[1] 置 0（原版逻辑）
            findClassOrNull("com.android.thememanager.basemodule.views.DiscountPriceView", cl)?.declaredMethods
                ?.filter {
                    it.parameterTypes.size == 2 &&
                        it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                        it.returnType == Void.TYPE
                }?.forEach { m ->
                    hook(m, { param ->
                        if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) param.args[1] = 0
                    }, before = true)
                }

            // 3. 付费小组件支持开关 → false
            findClassOrNull("com.miui.maml.widget.edit.MamlutilKt", cl)?.let {
                hookAll(it, "themeManagerSupportPaidWidget", before = true) { p ->
                    if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) p.result = false
                }
            }

            // 4. 关键：通过 DEX 字符串精确查找 ThemeManager 内部的 "check rights isLegal:" 鉴权方法并返回 DRM_SUCCESS（字体/主题应用核心）
            val drm = findClassOrNull("miui.drm.DrmManager", cl)
            val success = drm?.classes?.firstOrNull { it.simpleName == "DrmResult" }
                ?.enumConstants?.firstOrNull { it.toString().contains("SUCCESS") }

            if (success != null && apkPath != null) {
                var drmRefs = DexStringFinder.findMethods(
                    apkPath,
                    setOf("theme", "ThemeManagerTag", "/system", "check rights isLegal:"),
                    requireAll = true,
                )
                if (drmRefs.isEmpty()) {
                    drmRefs = DexStringFinder.findMethods(
                        apkPath,
                        setOf("check rights isLegal:"),
                        requireAll = true,
                    )
                }
                drmRefs.forEach { ref ->
                    val cls = findClassOrNull(ref.className, cl) ?: return@forEach
                    cls.declaredMethods.filter { it.name == ref.methodName }.forEach { m ->
                        hook(m, { param ->
                            if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) {
                                param.result = success
                            }
                        }, before = false)
                    }
                }
                XLog.i("ThemeStore DrmResult hooked ${drmRefs.size} method(s)")
            }

            // 兜底：DrmManager.isLegal 也返回 DRM_SUCCESS
            drm?.declaredMethods?.filter { it.name == "isLegal" }?.forEach { m ->
                if (success != null) {
                    hook(m, { param ->
                        if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) param.result = success
                    }, before = true)
                }
            }

            // 5. 大图标授权：精确匹配（requireAll = true，避免误 Hook 主题/字体应用流程）
            if (HookPrefs.tcLargeIcon && apkPath != null) {
                val refs = DexStringFinder.findMethods(
                    apkPath,
                    setOf(
                        "apply failed",
                        "/data/system/theme/large_icons/",
                        "default_large_icon_product_id",
                        "largeicons",
                        "relativePackageList is empty",
                    ),
                    requireAll = true,
                )
                refs.forEach { ref ->
                    val cls = findClassOrNull(ref.className, cl) ?: return@forEach
                    cls.declaredMethods.filter { it.name == ref.methodName }.forEach { m ->
                        hook(m, { param ->
                            if (HookPrefs.tcEnabled && HookPrefs.tcLargeIcon) {
                                writeLargeIconRights(cl, param.thisObject)
                            }
                        }, before = true)
                    }
                }
                XLog.i("ThemeStore LargeIcon hooked ${refs.size} method(s)")
            }
        }
    }

    private fun writeLargeIconRights(cl: ClassLoader, thisObject: Any?) {
        thisObject ?: return
        runCatching {
            val resourceCls = findClassOrNull("com.android.thememanager.basemodule.resource.model.Resource", cl) ?: return
            val resource = thisObject.javaClass.declaredFields.firstOrNull { it.type == resourceCls }
                ?.apply { isAccessible = true }?.get(thisObject) ?: return
            val productId = XposedHelpers.callMethod(resource, "getProductId")?.toString()?.takeIf { it.isNotBlank() } ?: return
            val dir = "/storage/emulated/0/Android/data/com.android.thememanager/files/MIUI/theme/.data/rights/theme/"
            val f = File(dir, "$productId-largeicons.mra")
            f.parentFile?.mkdirs()
            if (!f.exists()) f.createNewFile()
        }
    }

    // ---------- 负一屏 / 小组件详情 ----------
    fun applyPersonalAssistant(lpparam: LoadPackageParam) {
        if (!HookPrefs.tcEnabled || !HookPrefs.tcPersonalAssistant) return
        val cl = lpparam.classLoader
        safely("PersonalAssistantHooks") {
            val vm = findClassOrNull("com.miui.personalassistant.picker.business.detail.PickerDetailViewModel", cl)
            val response = findClassOrNull("com.miui.personalassistant.picker.business.detail.bean.PickerDetailResponse", cl)
            val wrapper = findClassOrNull("com.miui.personalassistant.picker.business.detail.bean.PickerDetailResponseWrapper", cl)
            val downloadMgr = findClassOrNull("com.miui.personalassistant.picker.business.detail.utils.PickerDetailDownloadManager\$Companion", cl)
            val util = findClassOrNull("com.miui.personalassistant.picker.business.detail.utils.PickerDetailUtil", cl)
            val maml = findClassOrNull("com.miui.maml.widget.edit.MamlutilKt", cl)
            maml?.let { hookAll(it, "themeManagerSupportPaidWidget", before = true) { p -> p.result = false } }
            vm?.let {
                hookAll(it, "themeManagerSupportPaidWidget", before = true) { p -> p.result = false }
                hookAll(it, "isCanDirectAddMaMl", before = true) { p -> p.result = true }
                hookAll(it, "isBought", before = true) { p -> p.result = true }
                hookAll(it, "isPay", before = true) { p -> p.result = false }
                hookAll(it, "shouldCheckMamlBoughtState", before = true) { p -> p.result = false }
                hookAll(it, "isTargetPositionMamlPayAndDownloading", before = true) { p -> p.result = false }
                hookAll(it, "checkIsIndependentProcessWidgetForPosition", before = true) { p -> p.result = true }
            }
            downloadMgr?.let { hookAll(it, "isCanDownload", before = true) { p -> p.result = true } }
            util?.let { hookAll(it, "isCanAutoDownloadMaMl", before = true) { p -> p.result = true } }
            response?.let {
                hookAll(it, "isBought", before = true) { p -> p.result = true }
                hookAll(it, "isPay", before = true) { p -> p.result = false }
            }
            wrapper?.let {
                hookAll(it, "isBought", before = true) { p -> p.result = true }
                hookAll(it, "isPay", before = true) { p -> p.result = false }
            }
        }
    }

    // ---------- 桌面 ----------
    fun applyLauncher(lpparam: LoadPackageParam) {
        if (!HookPrefs.tcEnabled || !HookPrefs.tcLauncher) return
        val cl = lpparam.classLoader
        safely("LauncherHooks") {
            findClassOrNull("com.miui.maml.widget.edit.MamlutilKt", cl)?.let {
                hookAll(it, "themeManagerSupportPaidWidget", before = true) { p -> p.result = false }
            }
            findClassOrNull("com.miui.home.launcher.gadget.MaMlPendingHostView", cl)?.let {
                hookAll(it, "isCanAutoStartDownload", before = true) { p -> p.result = true }
            }
        }
    }
}
