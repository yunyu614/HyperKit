package com.hyperkit.module.xposed

import android.content.pm.ApplicationInfo
import android.os.Build
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.security.cert.Certificate

/**
 * 核心破解（CorePatch）— 对 Android 包管理服务的修改。
 * 所有 Hook 统一注册，并在回调内实时读取 HookPrefs，修改开关后无需重启系统即可立即生效。
 */
object CorePatchHooks {
    private lateinit var cl: ClassLoader

    fun apply(lpparam: LoadPackageParam) {
        cl = lpparam.classLoader
        safely("ApkSignatureVerifierHook") { hookApkSignatureVerifier() }
        safely("ApkSigningBlockUtilsHook") { hookApkSigningBlockUtils() }
        safely("SigningDetailsHook") { hookSigningDetails() }
        safely("PackageManagerServiceUtilsHook") { hookPackageManagerServiceUtils() }
        safely("ReconcilePackageUtilsHook") { hookReconcilePackageUtils() }
        safely("StrictJarVerifierHook") { hookStrictJarVerifier() }
        safely("ScanPackageUtilsHook") { hookScanPackageUtils() }
        safely("KeySetManagerServiceHook") { hookKeySetManagerService() }
        safely("SharedUserSettingHook") { hookSharedUserSetting() }
        safely("ApplicationInfoHook") { hookApplicationInfo() }
        safely("AssetManagerHook") { hookAssetManager() }
        safely("ParsingPackageUtilsHook") { hookMinSdk() }
        safely("DowngradeHook") { hookDowngrade() }
        safely("VerificationHook") { hookVerification() }
        safely("DeveloperVerificationHook") { hookDeveloperVerification() }
        safely("HyperosAdbHook") { hookHyperosAdb() }
        safely("NtConfigHook") { hookNothingBlock() }
        safely("SharedUserSignatureHook") { hookSharedUserSignatureMatch() }
        XLog.i("CorePatch hooks registered (dynamic prefs)")
    }

    private fun anySigBypassEnabled(): Boolean =
        HookPrefs.cpBypassVerification || HookPrefs.cpBypassDigest || HookPrefs.cpUsePreviousSignatures ||
            HookPrefs.cpBypassExactSigMatch || HookPrefs.cpBypassSharedUser

    // ---------- 1. APK 签名验证（严格对齐上游 CorePatch：仅在开启高危 cpBypassVerification 时介入，绝不拦截正常的 v3→v2 回退） ----------
    private fun hookApkSignatureVerifier() {
        val verifier = findClassOrNull("android.util.apk.ApkSignatureVerifier", cl) ?: return
        if (Build.VERSION.SDK_INT >= 30) {
            hook(
                findMethod(verifier, "getMinimumSignatureSchemeVersionForTargetSdk", Int::class.javaPrimitiveType!!),
                { param -> if (HookPrefs.cpBypassVerification) param.result = 0 },
                before = true,
            )
        }
        val signingDetailsClass = signingDetailsClass() ?: return
        // 仅 Hook verifyV1Signature（绝不 Hook verifyV2/V3/V4，避免拦截正常的签名方案回退导致 system_server 崩溃）
        verifier.declaredMethods.filter { it.name == "verifyV1Signature" }.forEach { m ->
            hook(m, { param ->
                if (!HookPrefs.cpBypassVerification) return@hook
                val result = param.result
                val err = param.throwable
                val hasError = err != null || isErrorParseResult(result)
                if (!hasError) return@hook
                val apkPath = param.args.firstOrNull { it is String } as? String
                val fallback = buildFallbackSigningDetails(signingDetailsClass, apkPath, wrapWithDigests = false)
                if (fallback != null) {
                    param.throwable = null
                    if (isParseResult(result)) {
                        val rebuilt = rebuildParseResultSuccess(result!!, fallback)
                        if (rebuilt != null) param.result = rebuilt
                    } else {
                        param.result = fallback
                    }
                }
            })
        }
    }

    private fun signingDetailsClass(): Class<*>? =
        if (Build.VERSION.SDK_INT >= 33) findClassOrNull("android.content.pm.SigningDetails", cl)
        else findClassOrNull("android.content.pm.PackageParser\$SigningDetails", cl)

    private fun isParseResult(r: Any?): Boolean {
        if (r == null) return false
        val name = r.javaClass.name
        return name == "android.content.pm.parsing.result.ParseTypeImpl" ||
            r.javaClass.interfaces.any { it.name == "android.content.pm.parsing.result.ParseResult" }
    }

    private fun isErrorParseResult(r: Any?): Boolean {
        if (!isParseResult(r)) return false
        return try {
            XposedHelpers.callMethod(r, "isError") as Boolean
        } catch (_: Throwable) {
            false
        }
    }

    private fun rebuildParseResultSuccess(parseResult: Any, value: Any): Any? = try {
        XposedHelpers.callMethod(parseResult, "reset")
        XposedHelpers.callMethod(parseResult, "success", value)
    } catch (t: Throwable) {
        XLog.d("rebuildParseResultSuccess failed: $t")
        null
    }

    private fun buildFallbackSigningDetails(sdClass: Class<*>, apkPath: String?, wrapWithDigests: Boolean = false): Any? {
        val sigs: Array<android.content.pm.Signature> = when {
            HookPrefs.cpBypassDigest && HookPrefs.cpUsePreviousSignatures -> previousSignatures(apkPath) ?: platformSignatures()
            HookPrefs.cpBypassDigest -> certFromApk(apkPath) ?: platformSignatures()
            else -> platformSignatures()
        } ?: return null

        val details = try {
            val c = sdClass.getConstructor(Array<android.content.pm.Signature>::class.java, Int::class.javaPrimitiveType)
            c.newInstance(sigs, 1)
        } catch (_: Throwable) {
            null
        } ?: return null

        if (wrapWithDigests) {
            try {
                val wrapper = findClassOrNull("android.util.apk.ApkSignatureVerifier\$SigningDetailsWithDigests", cl)
                val wc = wrapper?.getDeclaredConstructor(sdClass, Map::class.java)
                if (wc != null) {
                    wc.isAccessible = true
                    return wc.newInstance(details, null)
                }
            } catch (_: Throwable) {
            }
        }
        return details
    }

    @Suppress("DEPRECATION")
    private fun previousSignatures(apkPath: String?): Array<android.content.pm.Signature>? {
        if (apkPath == null) return null
        return try {
            val pm = systemContext()?.packageManager ?: return null
            val info = pm.getPackageArchiveInfo(apkPath, 0) ?: return null
            val installed = pm.getPackageInfo(info.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
            val si = installed.signingInfo ?: return null
            si.signingCertificateHistory ?: si.apkContentsSigners
        } catch (_: Throwable) {
            null
        }
    }

    private fun certFromApk(apkPath: String?): Array<android.content.pm.Signature>? {
        if (apkPath == null) return null
        return try {
            val jar = java.util.jar.JarFile(apkPath)
            var cert: Certificate? = null
            jar.use {
                val entries = it.entries()
                while (entries.hasMoreElements() && cert == null) {
                    val e = entries.nextElement()
                    if (Regex("^META-INF/[^/]+\\.(RSA|DSA|EC)$", RegexOption.IGNORE_CASE).matches(e.name)) {
                        val cf = java.security.cert.CertificateFactory.getInstance("X.509")
                        cert = cf.generateCertificate(it.getInputStream(e))
                    }
                }
            }
            val c = cert ?: return null
            arrayOf(android.content.pm.Signature(c.encoded))
        } catch (_: Throwable) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun platformSignatures(): Array<android.content.pm.Signature>? = try {
        val platform = systemContext()?.packageManager
            ?.getPackageInfo("android", android.content.pm.PackageManager.GET_SIGNATURES)
            ?.signatures?.firstOrNull() ?: return null
        arrayOf(android.content.pm.Signature(platform.toByteArray()))
    } catch (_: Throwable) {
        null
    }

    // ---------- 2. ApkSigningBlockUtils ----------
    private fun hookApkSigningBlockUtils() {
        val cls = findClassOrNull("android.util.apk.ApkSigningBlockUtils", cl) ?: return
        hookAll(cls, "parseVerityDigestAndVerifySourceLength", before = true) { param ->
            if (HookPrefs.cpBypassVerification) param.result = null
        }
        hookAll(cls, "verifyIntegrityForVerityBasedAlgorithm", before = true) { param ->
            if (HookPrefs.cpBypassVerification) param.result = null
        }
        hookAll(cls, "verifyV1Signature", before = true) { param ->
            if (HookPrefs.cpBypassVerification) param.result = null
        }
    }

    // ---------- 3. SigningDetails 能力检查（精确匹配 (SigningDetails, int) 重载，零堆栈遍历开销） ----------
    private fun hookSigningDetails() {
        val sd = signingDetailsClass() ?: return
        val intType = Int::class.javaPrimitiveType!!
        fun flagsAllowed(param: XC_MethodHook.MethodHookParam): Boolean {
            val f = param.args.getOrNull(1) as? Int ?: return false
            return f != 4 && f != 16
        }
        findMethod(sd, "checkCapability", sd, intType)?.let { m ->
            hook(m, { param ->
                if (HookPrefs.cpBypassDigest && flagsAllowed(param)) {
                    param.result = true
                }
            }, before = true)
        }
        findMethod(sd, "checkCapabilityRecover", sd, intType)?.let { m ->
            hook(m, { param ->
                if (HookPrefs.cpBypassDigest && flagsAllowed(param)) {
                    param.result = true
                }
            }, before = true)
        }
        if (Build.VERSION.SDK_INT >= 30) {
            findMethod(sd, "hasCommonAncestor", sd)?.let { m ->
                hook(m, { param ->
                    if (HookPrefs.cpBypassDigest && HookPrefs.cpBypassSharedUser &&
                        Thread.currentThread().stackTrace.any { it.methodName == "verifySignatures" }
                    ) {
                        param.result = true
                    }
                }, before = true)
            }
        }
        findMethod(sd, "signaturesMatchExactly", sd)?.let { m ->
            hook(m, { param ->
                if (HookPrefs.cpBypassExactSigMatch) param.result = true
            }, before = true)
        }
    }

    private fun inInstallFlow(): Boolean = Thread.currentThread().stackTrace.any {
        it.methodName in setOf(
            "preparePackage", "reconcileInstallPackages", "preparePackageLI",
            "installPackageLI", "verifySignatures", "doesSignatureMatchForPermissions",
            "checkUpgradeKeySetLocked",
        )
    }

    private fun inApkSignatureVerification(): Boolean = Thread.currentThread().stackTrace.any {
        it.className.startsWith("android.util.jar.StrictJarVerifier") ||
            it.className.startsWith("android.util.apk.ApkSignatureVerifier") ||
            it.className.startsWith("android.util.apk.ApkSigningBlockUtils")
    }

    // ---------- 3b. PackageManagerServiceUtils：verifySignatures + deoptimize（防止 Android 13-17 ART 内联 checkCapability） ----------
    private fun hookPackageManagerServiceUtils() {
        val cls = findClassOrNull("com.android.server.pm.PackageManagerServiceUtils", cl) ?: return
        val boolType = Boolean::class.javaPrimitiveType!!
        cls.declaredMethods.filter { it.name == "verifySignatures" && it.returnType == boolType }.forEach { m ->
            val ok = deoptimize(m)
            XLog.i("verifySignatures deoptimize=$ok")
            hook(m, { param ->
                if (HookPrefs.cpBypassVerification) {
                    param.result = false
                }
            }, before = true)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            cls.declaredMethods.filter { it.name == "canJoinSharedUserId" }.forEach { m ->
                deoptimize(m)
            }
        }
    }

    // ---------- 3c. ReconcilePackageUtils：reconcilePackages deoptimize ----------
    private fun hookReconcilePackageUtils() {
        if (Build.VERSION.SDK_INT < 33) return
        val cls = findClassOrNull("com.android.server.pm.ReconcilePackageUtils", cl) ?: return
        cls.declaredMethods.filter { it.name == "reconcilePackages" }.forEach { m ->
            val ok = deoptimize(m)
            XLog.i("reconcilePackages deoptimize=$ok")
        }
        if (HookPrefs.cpBypassDigest && HookPrefs.cpBypassSharedUser) {
            runCatching {
                cls.declaredFields.firstOrNull { it.name == "ALLOW_NON_PRELOADS_SYSTEM_SHAREDUIDS" }?.apply {
                    isAccessible = true
                    setBoolean(null, true)
                }
            }
        }
    }

    // ---------- 4. StrictJarVerifier（JAR 签名） ----------
    private fun hookStrictJarVerifier() {
        val cls = findClassOrNull("android.util.jar.StrictJarVerifier", cl) ?: return
        val bool = Boolean::class.javaPrimitiveType!!
        cls.declaredMethods.filter { it.name == "verifyMessageDigest" && it.returnType == bool }.forEach { m ->
            hook(m, { param -> if (HookPrefs.cpBypassVerification) param.result = true }, before = true)
        }
        cls.declaredMethods.filter { it.name == "verify" && it.returnType == bool }.forEach { m ->
            hook(m, { param -> if (HookPrefs.cpBypassVerification) param.result = true }, before = true)
        }
        cls.declaredConstructors.firstOrNull()?.let { ctor ->
            val field = cls.declaredFields.firstOrNull { it.name == "signatureSchemeRollbackProtectionsEnforced" }
                ?.apply { isAccessible = true }
            if (field != null) {
                hook(ctor, { if (HookPrefs.cpBypassVerification) field.setBoolean(it.thisObject, false) })
            }
        }
    }

    // ---------- 5. MessageDigest.isEqual（仅限 APK 签名验证调用栈内放行，避免影响 TLS/Keystore/HMAC） ----------
    private fun hookMessageDigest() {
        val md = findClassOrNull("java.security.MessageDigest", cl) ?: return
        val m = findMethod(md, "isEqual", ByteArray::class.java, ByteArray::class.java) ?: return
        hook(m, { param ->
            if (HookPrefs.cpBypassVerification && param.result == false && inApkSignatureVerification()) {
                param.result = true
            }
        })
    }

    // ---------- 6. ScanPackageUtils.assertMinSignatureSchemeIsValid ----------
    private fun hookScanPackageUtils() {
        if (Build.VERSION.SDK_INT < 33) return
        val cls = findClassOrNull("com.android.server.pm.ScanPackageUtils", cl) ?: return
        hookAll(cls, "assertMinSignatureSchemeIsValid", before = true) { param ->
            if (HookPrefs.cpBypassVerification) param.result = null
        }
    }

    // ---------- 7. KeySetManagerService ----------
    private fun hookKeySetManagerService() {
        val cls = findClassOrNull("com.android.server.pm.KeySetManagerService", cl) ?: return
        hookAll(cls, "shouldCheckUpgradeKeySetLocked", before = true) { param ->
            if (HookPrefs.cpBypassDigest) param.result = false
        }
    }

    // ---------- 8. SharedUserSetting：合并签名谱系 ----------
    private fun hookSharedUserSetting() {
        if (Build.VERSION.SDK_INT < 30) return
        val cls = findClassOrNull("com.android.server.pm.SharedUserSetting", cl) ?: return
        val sd = signingDetailsClass() ?: return
        val mergeLineage = try {
            if (Build.VERSION.SDK_INT >= 33) sd.getDeclaredMethod("mergeLineageWith", sd, Int::class.javaPrimitiveType)
            else sd.getDeclaredMethod("mergeLineageWith", sd)
        } catch (_: Throwable) {
            return
        }
        val checkCap = try {
            sd.getDeclaredMethod("checkCapability", sd, Int::class.javaPrimitiveType)
        } catch (_: Throwable) {
            return
        }
        val packagesField = cls.declaredFields.firstOrNull { it.name == "packages" || it.name == "mPackages" }
            ?.apply { isAccessible = true } ?: return
        val pkgSigField = findClassOrNull("com.android.server.pm.PackageSignatures", cl)
            ?.getDeclaredField("mSigningDetails")?.apply { isAccessible = true } ?: return

        fun extractSigningDetails(pkgSetting: Any?): Any? {
            pkgSetting ?: return null
            val sigObj = runCatching { XposedHelpers.getObjectField(pkgSetting, "signatures") }.getOrNull()
                ?: runCatching { XposedHelpers.getObjectField(pkgSetting, "mSignatures") }.getOrNull()
                ?: return null
            return runCatching { pkgSigField.get(sigObj) }.getOrNull()
        }

        hookAll(cls, "addPackage") { param ->
            if (!(HookPrefs.cpBypassDigest && HookPrefs.cpBypassSharedUser)) return@hookAll
            val thisObj = param.thisObject ?: return@hookAll
            val newPkg = param.args.firstOrNull() ?: return@hookAll
            val newDetails = extractSigningDetails(newPkg) ?: return@hookAll
            val packages = packagesField.get(thisObj) as? Iterable<*> ?: return@hookAll
            for (other in packages) {
                if (other === newPkg) continue
                val od = extractSigningDetails(other) ?: continue
                val ok = try {
                    checkCap.invoke(od, newDetails, 0) as Boolean
                } catch (_: Throwable) {
                    false
                }
                if (!ok) try {
                    if (Build.VERSION.SDK_INT >= 33) mergeLineage.invoke(od, newDetails, 0)
                    else mergeLineage.invoke(od, newDetails)
                } catch (t: Throwable) {
                    XLog.d("mergeLineage: $t")
                }
            }
        }
    }

    // ---------- 9. 系统应用隐藏 API ----------
    private fun hookApplicationInfo() {
        val cls = findClassOrNull("android.content.pm.ApplicationInfo", cl) ?: return
        hookAll(cls, "isPackageWhitelistedForHiddenApis") { param ->
            if (!HookPrefs.cpAllowHiddenApis) return@hookAll
            val flags = (param.thisObject as ApplicationInfo).flags
            if (flags and ApplicationInfo.FLAG_SYSTEM != 0 || flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0) {
                param.result = true
            }
        }
    }

    // ---------- 10. resources.arsc 对齐 ----------
    private fun hookAssetManager() {
        if (Build.VERSION.SDK_INT < 30) return
        val cls = findClassOrNull("android.content.res.AssetManager", cl) ?: return
        hookAll(cls, "containsAllocatedTable", before = true) { param ->
            if (HookPrefs.cpBypassArsc) param.result = false
        }
    }

    // ---------- 11. 最低 SDK ----------
    private fun hookMinSdk() {
        val int = Int::class.javaPrimitiveType!!
        listOf(
            "android.content.pm.PackageParser",
            "android.content.pm.parsing.ParsingPackageUtils",
            "android.content.pm.parsing.FrameworkParsingPackageUtils",
        ).forEach { n ->
            val cls = findClassOrNull(n, cl) ?: return@forEach
            cls.declaredMethods.filter {
                it.name == "computeMinSdkVersion" && it.parameterTypes.size >= 3 &&
                    it.parameterTypes[0] == int && it.parameterTypes[1] == String::class.java
            }.forEach { m ->
                hook(m, { param ->
                    if (!HookPrefs.cpBypassMinSdk) return@hook
                    val min = param.args[0] as? Int ?: return@hook
                    val cur = param.args[2] as? Int ?: return@hook
                    if (min > cur) param.args[0] = cur
                }, before = true)
            }
        }
    }

    // ---------- 12. 降级安装 ----------
    private fun hookDowngrade() {
        if (Build.VERSION.SDK_INT <= 32) {
            val pms = findClassOrNull("com.android.server.pm.PackageManagerService", cl)
            pms?.declaredMethods?.filter { it.name == "checkDowngrade" && it.returnType == Void.TYPE }?.forEach { m ->
                hook(m, { param ->
                    if (!HookPrefs.cpDowngrade) return@hook
                    param.result = null
                }, before = true)
            }
            if (Build.VERSION.SDK_INT == 30 && try { Build::class.java.getMethod("hasSmartBar"); true } catch (_: Throwable) { false }) {
                pms?.declaredMethods?.filter { it.name == "checkDowngrade" && it.returnType == Boolean::class.javaPrimitiveType!! }?.forEach { m ->
                    hook(m, { param -> if (HookPrefs.cpDowngrade) param.result = true }, before = true)
                }
            }
        }
        if (Build.VERSION.SDK_INT >= 33) {
            val utils = findClassOrNull("com.android.server.pm.PackageManagerServiceUtils", cl)
            utils?.declaredMethods?.filter {
                it.name == "checkDowngrade" && it.returnType == Void.TYPE &&
                    it.parameterTypes.lastOrNull()?.name == "android.content.pm.PackageInfoLite"
            }?.forEach { m ->
                hook(m, { param -> if (HookPrefs.cpDowngrade) param.result = null }, before = true)
            }
        }
    }

    // ---------- 13. 验证代理 / 开发者验证 ----------
    private fun hookVerification() {
        val pms = findClassOrNull("com.android.server.pm.PackageManagerService", cl)
        pms?.let {
            hookAll(it, "isVerificationEnabled", before = true) { param ->
                if (HookPrefs.cpDisableVerificationAgent) param.result = false
            }
        }
        val session = findClassOrNull("com.android.server.pm.PackageInstallerSession", cl)
        session?.let {
            hookAll(it, "shouldUseVerificationService", before = true) { param ->
                if (HookPrefs.cpDisableVerificationAgent || HookPrefs.cpDisableDeveloperVerification) param.result = false
            }
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val vs = findClassOrNull("com.android.server.pm.VerifyingSession", cl) ?: return
            val flagsField = runCatching { vs.getDeclaredField("mInstallFlags").apply { isAccessible = true } }.getOrNull()
            if (flagsField != null) {
                hookAll(vs, "handleStartVerify", before = true) { param ->
                    if (!HookPrefs.cpDisableVerificationAgent) return@hookAll
                    val self = param.thisObject ?: return@hookAll
                    flagsField.setInt(self, flagsField.getInt(self) or 0x80000) // INSTALL_SKIP_VERIFICATION
                }
            }
            hookAll(vs, "isAdbVerificationEnabled", before = true) { param ->
                if (HookPrefs.cpDisableVerificationAgent) param.result = false
            }
        }
        if (Build.VERSION.SDK_INT == 33) {
            findClassOrNull("com.android.server.pm.VerificationParams", cl)?.let {
                hookAll(it, "isVerificationEnabled", before = true) { param ->
                    if (HookPrefs.cpDisableVerificationAgent) param.result = false
                }
            }
        }
    }

    private fun hookDeveloperVerification() {
        if (Build.VERSION.SDK_INT < 35) return
        val session = findClassOrNull("com.android.server.pm.PackageInstallerSession", cl) ?: return
        val m = session.declaredMethods.firstOrNull { it.name == "startDeveloperVerificationSession" }
        if (m != null) {
            deoptimize(m)
            hook(m, { param -> if (HookPrefs.cpDisableDeveloperVerification) param.result = null }, before = true)
        }
    }

    // ---------- 14. HyperOS ADB 安装限制 ----------
    private fun hookHyperosAdb() {
        listOf(
            "com.android.server.pm.PackageManagerServiceImpl" to "verifyInstallFromShell",
            "com.android.server.pm.InstallPackageHelper" to "validateInstaller",
            "com.android.server.pm.PackageManagerService" to "verifyInstallFromShell",
        ).forEach { (c, n) ->
            findClassOrNull(c, cl)?.let {
                hookAll(it, n, before = true) { param ->
                    if (HookPrefs.cpDisableHyperosAdb) param.result = null
                }
            }
        }
    }

    // ---------- 15. Nothing Phone 黑名单 ----------
    private fun hookNothingBlock() {
        val cls = findClassOrNull("com.nothing.server.ex.NtConfigListServiceImpl", cl) ?: return
        hookAll(cls, "isInstallingAppForbidden", before = true) { param ->
            if (HookPrefs.cpBypassBlock) param.result = false
        }
        hookAll(cls, "isStartingAppForbidden", before = true) { param ->
            if (HookPrefs.cpBypassBlock) param.result = false
        }
    }

    // ---------- 16. 共享用户签名匹配 ----------
    private fun hookSharedUserSignatureMatch() {
        val targetClass = when {
            Build.VERSION.SDK_INT >= 33 -> "com.android.server.pm.InstallPackageHelper"
            Build.VERSION.SDK_INT >= 31 -> "com.android.server.pm.PackageManagerService"
            else -> return
        }
        val cls = findClassOrNull(targetClass, cl) ?: return
        hookAll(cls, "doesSignatureMatchForPermissions") { param ->
            if ((HookPrefs.cpBypassDigest || HookPrefs.cpBypassVerification) && HookPrefs.cpBypassSharedUser) {
                param.result = true
            }
        }
    }
}
