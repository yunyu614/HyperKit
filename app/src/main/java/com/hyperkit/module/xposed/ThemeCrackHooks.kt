package com.hyperkit.module.xposed

import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.io.File

/**
 * HyperOS 主题破解：免费使用付费主题 / 字体 / 大图标 / 小组件。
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
                    if (inValidateTheme.get() == true && HookPrefs.tcEnabled && HookPrefs.tcSystemDrm) {
                        param.result = success
                    }
                }, before = true)
            }
        }
    }

    // ---------- 主题商店 ----------
    fun applyThemeStore(lpparam: LoadPackageParam) {
        if (!HookPrefs.tcEnabled || !HookPrefs.tcThemeStore) return
        val cl = lpparam.classLoader
        val apkPath = lpparam.appInfo?.sourceDir
        safely("ThemeStoreHooks") {
            // 1. 在线资源详情：在 toResource() 执行前标记为已购买
            findClassOrNull("com.android.thememanager.detail.theme.model.OnlineResourceDetail", cl)
                ?.declaredMethods?.filter { it.name == "toResource" }?.forEach { m ->
                    hook(m, { param ->
                        if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) {
                            runCatching { XposedHelpers.setObjectField(param.thisObject, "bought", true) }
                        }
                    }, before = true)
                }

            // 2. 折扣价视图：价格参数置 0（免费）
            findClassOrNull("com.android.thememanager.basemodule.views.DiscountPriceView", cl)?.declaredMethods
                ?.filter {
                    it.parameterTypes.size == 2 &&
                        it.parameterTypes[0] == Int::class.javaPrimitiveType &&
                        it.parameterTypes[1] == Int::class.javaPrimitiveType &&
                        it.returnType == Void.TYPE
                }?.forEach { m ->
                    hook(m, { param ->
                        if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) param.args[0] = 0
                    }, before = true)
                }

            // 3. 付费小组件支持开关 → false
            findClassOrNull("com.miui.maml.widget.edit.MamlutilKt", cl)?.let {
                hookAll(it, "themeManagerSupportPaidWidget", before = true) { p ->
                    if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) p.result = false
                }
            }

            // 4. 所有 DrmManager.isLegal 调用 → DRM_SUCCESS
            val drm = findClassOrNull("miui.drm.DrmManager", cl)
            val success = drm?.classes?.firstOrNull { it.simpleName == "DrmResult" }
                ?.enumConstants?.firstOrNull { it.toString().contains("SUCCESS") }
            drm?.declaredMethods?.filter { it.name == "isLegal" }?.forEach { m ->
                if (success != null) {
                    hook(m, { param ->
                        if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) param.result = success
                    }, before = true)
                }
            }

            // 5. 大图标授权：定位大图标相关方法，在调用前写入 .mra 授权文件
            if (HookPrefs.tcLargeIcon && apkPath != null) {
                val refs = DexStringFinder.findMethods(
                    apkPath,
                    setOf(
                        "LargeIcon",
                        "/data/system/theme/large_icons/",
                        "default_large_icon_product_id",
                        "largeicons",
                        "relativePackageList is empty",
                    ),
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
