package com.hyperkit.module.xposed

import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import org.luckypray.dexkit.DexKitBridge
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger

/**
 * HyperOS 主题破解：1:1 对齐原版 HyperOSTheme 实现（集成原版同款 C++ DexKit 引擎）。
 * 作用域：android（DRM）、com.android.thememanager、com.miui.personalassistant、com.miui.home
 */
object ThemeCrackHooks {

    private fun findMethodsInHierarchy(cls: Class<*>, name: String): List<Method> {
        val out = ArrayList<Method>()
        var cur: Class<*>? = cls
        while (cur != null && cur != Any::class.java) {
            cur.declaredMethods.filter { it.name == name }.forEach { out += it }
            cur = cur.superclass
        }
        return out
    }

    // ---------- android（system_server）：主题校验时 DRM 直接放行 ----------
    fun applySystem(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        safely("ThemeReceiverHook") {
            val receiver = findClassOrNull("miui.drm.ThemeReceiver", cl) ?: return@safely
            val drm = findClassOrNull("miui.drm.DrmManager", cl) ?: return@safely
            val drmResultClass = findClassOrNull("miui.drm.DrmManager\$DrmResult", cl)
                ?: drm.declaredClasses.firstOrNull { it.simpleName == "DrmResult" }
            val success = drmResultClass?.enumConstants?.firstOrNull { it.toString().contains("SUCCESS") } ?: return@safely

            val validateDepth = AtomicInteger(0)
            findMethodsInHierarchy(receiver, "validateTheme").forEach { m ->
                hook(m, { if (HookPrefs.tcEnabled && HookPrefs.tcSystemDrm) validateDepth.incrementAndGet() }, before = true)
                hook(m, { validateDepth.updateAndGet { cur -> if (cur > 0) cur - 1 else 0 } }, before = false)
            }
            drm.declaredMethods.filter { it.name == "isLegal" }.forEach { m ->
                hook(m, { param ->
                    if (validateDepth.get() > 0 && HookPrefs.tcEnabled && HookPrefs.tcSystemDrm) {
                        param.result = success
                    }
                }, before = true)
            }
            XLog.i("ThemeCrack applySystem hooked")
        }
    }

    // ---------- 主题商店（com.android.thememanager）：1:1 复刻原版 DexKit 定位 ----------
    fun applyThemeStore(lpparam: LoadPackageParam) {
        if (!HookPrefs.tcEnabled || !HookPrefs.tcThemeStore) return
        val cl = lpparam.classLoader
        val apkPath = lpparam.appInfo?.sourceDir

        safely("ThemeStoreOnlineDetail") {
            // 1. OnlineResourceDetail.toResource：标记 bought = true（afterHook）
            findClassOrNull("com.android.thememanager.detail.theme.model.OnlineResourceDetail", cl)
                ?.declaredMethods?.filter { it.name == "toResource" }?.forEach { m ->
                    hook(m, { param ->
                        if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) {
                            runCatching { XposedHelpers.setObjectField(param.thisObject, "bought", true) }
                        }
                    }, before = false)
                }
        }

        safely("ThemeStoreDiscountPrice") {
            // 2. DiscountPriceView：(int, int) -> void 将 args[1] 置 0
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
        }

        safely("ThemeStorePaidWidget") {
            // 3. 付费小组件支持开关 → false
            findClassOrNull("com.miui.maml.widget.edit.MamlutilKt", cl)?.let {
                hookAll(it, "themeManagerSupportPaidWidget", before = true) { p ->
                    if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) p.result = false
                }
            }
        }

        safely("ThemeStoreDexKit") {
            val drm = findClassOrNull("miui.drm.DrmManager", cl)
            val drmResultClass = findClassOrNull("miui.drm.DrmManager\$DrmResult", cl)
                ?: drm?.declaredClasses?.firstOrNull { it.simpleName == "DrmResult" }
            val success = drmResultClass?.enumConstants?.firstOrNull { it.toString().contains("SUCCESS") }

            var hookedDrm = 0
            var hookedLargeIcon = 0

            if (apkPath != null) {
                // 优先使用原版同款 C++ DexKit（100% 兼容 Android 14–17 DEX 040/041）
                val dexKitOk = runCatching {
                    System.loadLibrary("dexkit")
                    DexKitBridge.create(apkPath).use { bridge ->
                        // 4. DrmResult：定位包含 "theme", "ThemeManagerTag", "/system", "check rights isLegal:" 的方法
                        if (success != null) {
                            var drmMethods = bridge.findMethod {
                                matcher {
                                    usingStrings("theme", "ThemeManagerTag", "/system", "check rights isLegal:")
                                }
                            }
                            if (drmMethods.isEmpty()) {
                                drmMethods = bridge.findMethod {
                                    matcher {
                                        usingStrings("check rights isLegal:")
                                    }
                                }
                            }
                            drmMethods.forEach { md ->
                                runCatching {
                                    val m = md.getMethodInstance(cl)
                                    hook(m, { param ->
                                        if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) {
                                            param.result = success
                                        }
                                    }, before = false)
                                    hookedDrm++
                                }
                            }
                        }

                        // 5. LargeIcon：定位大图标授权方法并在调用前写入 .mra
                        if (HookPrefs.tcLargeIcon) {
                            val iconMethods = bridge.findMethod {
                                matcher {
                                    usingStrings(
                                        "apply failed",
                                        "/data/system/theme/large_icons/",
                                        "default_large_icon_product_id",
                                        "largeicons",
                                        "relativePackageList is empty",
                                    )
                                }
                            }
                            iconMethods.forEach { md ->
                                runCatching {
                                    val m = md.getMethodInstance(cl)
                                    hook(m, { param ->
                                        if (HookPrefs.tcEnabled && HookPrefs.tcLargeIcon) {
                                            writeLargeIconRights(cl, param.thisObject)
                                        }
                                    }, before = true)
                                    hookedLargeIcon++
                                }
                            }
                        }
                    }
                    true
                }.onFailure { XLog.e("DexKit failed, falling back to DexStringFinder", it) }.getOrDefault(false)

                // DexKit 不可用时降级到自研 DexStringFinder
                if (!dexKitOk || (success != null && hookedDrm == 0)) {
                    val apkPaths = buildList {
                        add(apkPath)
                        lpparam.appInfo?.splitSourceDirs?.forEach { add(it) }
                    }
                    if (success != null && hookedDrm == 0) {
                        val drmRefs = DexStringFinder.findMethods(
                            apkPaths,
                            setOf("theme", "ThemeManagerTag", "/system", "check rights isLegal:"),
                            requireAll = true,
                        ).ifEmpty {
                            DexStringFinder.findMethods(apkPaths, setOf("check rights isLegal:"), requireAll = true)
                        }
                        drmRefs.forEach { ref ->
                            val cls = findClassOrNull(ref.className, cl) ?: return@forEach
                            cls.declaredMethods.filter { it.name == ref.methodName }.forEach { m ->
                                hook(m, { param ->
                                    if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) param.result = success
                                }, before = false)
                                hookedDrm++
                            }
                        }
                    }
                    if (HookPrefs.tcLargeIcon && hookedLargeIcon == 0) {
                        val iconRefs = DexStringFinder.findMethods(
                            apkPaths,
                            setOf(
                                "apply failed",
                                "/data/system/theme/large_icons/",
                                "default_large_icon_product_id",
                                "largeicons",
                                "relativePackageList is empty",
                            ),
                            requireAll = true,
                        )
                        iconRefs.forEach { ref ->
                            val cls = findClassOrNull(ref.className, cl) ?: return@forEach
                            cls.declaredMethods.filter { it.name == ref.methodName }.forEach { m ->
                                hook(m, { param ->
                                    if (HookPrefs.tcEnabled && HookPrefs.tcLargeIcon) {
                                        writeLargeIconRights(cl, param.thisObject)
                                    }
                                }, before = true)
                                hookedLargeIcon++
                            }
                        }
                    }
                }
            }

            // 仅当以上均未命中时兜底 Hook DrmManager.isLegal
            if (success != null && hookedDrm == 0) {
                drm?.declaredMethods?.filter { it.name == "isLegal" }?.forEach { m ->
                    hook(m, { param ->
                        if (HookPrefs.tcEnabled && HookPrefs.tcThemeStore) param.result = success
                    }, before = true)
                }
            }
            XLog.i("ThemeStore hooked: drm=$hookedDrm, largeIcon=$hookedLargeIcon")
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
