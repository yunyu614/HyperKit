package com.hyperkit.module

import com.hyperkit.module.data.AppSettings
import com.hyperkit.module.data.BackupEnvelope
import com.hyperkit.module.data.CorePatchSettings
import com.hyperkit.module.data.NamedPackage
import com.hyperkit.module.data.Profile
import com.hyperkit.module.data.SettingsStore
import com.hyperkit.module.data.SharedUid
import com.hyperkit.module.data.ThemeCrackSettings
import com.hyperkit.module.install.InstallController
import com.hyperkit.module.privileged.ApkAnalyser
import com.hyperkit.module.privileged.PrivilegedInstaller
import com.hyperkit.module.privileged.SignatureComparison
import com.hyperkit.module.xposed.DexStringFinder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class HyperKitUnitTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private fun createZip(name: String, entries: List<String>): File {
        val f = tmp.newFile(name)
        ZipOutputStream(f.outputStream()).use { zos ->
            entries.forEach { e ->
                zos.putNextEntry(ZipEntry(e))
                zos.write("test".toByteArray())
                zos.closeEntry()
            }
        }
        return f
    }

    @Test
    fun classifyArchive_distinguishesApkBundleModuleAndPlainFile() {
        val apk = createZip("app-release.apk", listOf("AndroidManifest.xml", "classes.dex"))
        val bundle = createZip("app.apks", listOf("base.apk", "split_config.arm64_v8a.apk"))
        val module = createZip("magisk-mod.zip", listOf("module.prop", "META-INF/com/google/android/update-binary"))
        val randomZip = createZip("archive.zip", listOf("readme.txt"))
        val plain = tmp.newFile("note.txt").apply { writeText("hello") }

        assertEquals(ApkAnalyser.ArchiveKind.APK, ApkAnalyser.classifyArchive(apk))
        assertEquals(ApkAnalyser.ArchiveKind.APK_BUNDLE, ApkAnalyser.classifyArchive(bundle))
        assertEquals(ApkAnalyser.ArchiveKind.MAGISK_MODULE, ApkAnalyser.classifyArchive(module))
        assertEquals(ApkAnalyser.ArchiveKind.UNSUPPORTED, ApkAnalyser.classifyArchive(randomZip))
        assertEquals(ApkAnalyser.ArchiveKind.UNSUPPORTED, ApkAnalyser.classifyArchive(plain))
    }

    @Test
    fun inferSplitName_treatsStandaloneApkAsBase() {
        assertNull(ApkAnalyser.inferSplitName("123456_MyApp_v1.0.apk", fromBundle = false))
        assertNull(ApkAnalyser.inferSplitName("base.apk", fromBundle = true))
        assertNull(ApkAnalyser.inferSplitName("base-master.apk", fromBundle = true))
        assertEquals("split_config.arm64_v8a", ApkAnalyser.inferSplitName("split_config.arm64_v8a.apk", fromBundle = true))
        assertEquals("config.zh", ApkAnalyser.inferSplitName("config.zh.apk", fromBundle = true))
    }

    @Test
    fun signatureBlocked_respectsNonInvertedFlags() {
        val allowAll = Profile(blockSigMismatch = false, blockSigUnknown = false)
        assertNull(InstallController.signatureBlocked(allowAll, SignatureComparison.MISMATCH))
        assertNull(InstallController.signatureBlocked(allowAll, SignatureComparison.UNKNOWN))

        val strict = Profile(blockSigMismatch = true, blockSigUnknown = true)
        assertNotNull(InstallController.signatureBlocked(strict, SignatureComparison.MISMATCH))
        assertNotNull(InstallController.signatureBlocked(strict, SignatureComparison.UNKNOWN))
        assertNull(InstallController.signatureBlocked(strict, SignatureComparison.MATCH))
        assertNull(InstallController.signatureBlocked(strict, SignatureComparison.ROTATION))
    }

    @Test
    fun blockedReason_checksPackagesAndExemptedSharedUids() {
        val settings = AppSettings(
            blacklistPackages = listOf(NamedPackage("Bad", "com.bad.app")),
            blacklistSharedUids = listOf(SharedUid("System", "android.uid.system")),
            sharedUidExempted = listOf(NamedPackage("Safe", "com.safe.sys")),
        )
        assertNotNull(InstallController.blockedReason(settings, "com.bad.app", null))
        assertNotNull(InstallController.blockedReason(settings, "com.other.sys", "android.uid.system"))
        assertNull(InstallController.blockedReason(settings, "com.safe.sys", "android.uid.system"))
        assertNull(InstallController.blockedReason(settings, "com.normal.app", null))
    }

    @Test
    fun profileFor_selectsMatchingScopeOrDefault() {
        val def = Profile(id = 0, name = "Default")
        val browser = Profile(id = 2, name = "Browser", scopes = listOf("com.android.chrome"))
        val list = listOf(browser, def)
        assertEquals(browser, InstallController.profileFor(AppSettings(), list, "com.android.chrome"))
        assertEquals(def, InstallController.profileFor(AppSettings(), list, "com.other.app"))
        assertEquals(def, InstallController.profileFor(AppSettings(), list, null))
    }

    @Test
    fun parseErrorCodeAndMessage_recognizesPmFailure() {
        val raw = "Failure [INSTALL_FAILED_VERSION_DOWNGRADE: Downgrade detected]"
        assertEquals("INSTALL_FAILED_VERSION_DOWNGRADE", PrivilegedInstaller.parseErrorCode("Failure [INSTALL_FAILED_VERSION_DOWNGRADE]"))
        assertEquals("应用降级失败，请开启允许降级或先卸载后再安装", PrivilegedInstaller.parseErrorMessage("Failure [INSTALL_FAILED_VERSION_DOWNGRADE]"))
        assertNotNull(PrivilegedInstaller.parseErrorMessage(raw))
    }

    @Test
    fun countsAndBackupValidation_workCorrectly() {
        assertEquals(5, CorePatchSettings().activeCount)
        assertEquals(0, CorePatchSettings().dangerActiveCount)
        assertEquals(6, CorePatchSettings(bypassVerification = true).activeCount)
        assertEquals(1, CorePatchSettings(bypassVerification = true).dangerActiveCount)
        assertEquals(5, ThemeCrackSettings(enabled = true).activeSubCount)
        assertEquals(0, ThemeCrackSettings(enabled = false).activeSubCount)

        assertNotNull(SettingsStore.validateBackup(BackupEnvelope(formatVersion = 2)))
        assertNotNull(SettingsStore.validateBackup(BackupEnvelope()))
        assertNull(SettingsStore.validateBackup(BackupEnvelope(profiles = listOf(Profile(id = 0)))))
    }

    @Test
    fun dexStringFinder_findsRealMethodBySubstringInCompiledApk() {
        val apk = File("/root/workspace/output/HyperKit-v1.2.6-debug.apk")
        if (!apk.exists()) return
        val refs = DexStringFinder.findMethods(
            apk.absolutePath,
            setOf("theme", "ThemeManager", "/system", "check rights"),
            requireAll = true,
        )
        assertTrue(
            "Expected ThemeCrackHooks.applyThemeStore in $refs",
            refs.any { it.className.endsWith("ThemeCrackHooks") && it.methodName == "applyThemeStore" },
        )
    }
}
