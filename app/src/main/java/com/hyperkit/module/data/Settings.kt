package com.hyperkit.module.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")
val AppJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }

// ---------- 枚举 ----------
enum class Authorizer {
    GLOBAL, NONE, ROOT, SHIZUKU, DHIZUKU, CUSTOMIZE;
    companion object {
        fun of(s: String?) = entries.firstOrNull { it.name.equals(s, true) } ?: GLOBAL
    }
}
enum class InstallMode { DIALOG, AUTO_DIALOG, NOTIFICATION, AUTO_NOTIFICATION, IGNORE }
enum class ToastMode(val value: Int) { DISABLE(0), ALWAYS(1), BACKGROUND_ONLY(2) }
enum class InstallReason(val value: Int) { UNKNOWN(0), POLICY(1), DEVICE_RESTORE(2), DEVICE_SETUP(3), USER(4) }
enum class PackageSource(val value: Int) { UNSPECIFIED(0), OTHER(1), STORE(2), LOCAL_FILE(3), DOWNLOADED_FILE(4) }
enum class InstallRequesterMode(val value: Int) { DISABLE(0), INITIATOR(1), CUSTOM(2) }
enum class InstallerMode(val value: Int) { SELF(0), INITIATOR(1), CUSTOM(2) }
enum class DexoptMode(val arg: String) { VERIFY("verify"), SPEED_PROFILE("speed-profile"), SPEED("speed"), EVERYTHING("everything") }
enum class BiometricMode { DISABLE, ENABLE, FOLLOW_CONFIG }
enum class ThemeMode { LIGHT, DARK, SYSTEM }
enum class NetworkSourceMode { CACHE, SMART, LOW_STORAGE }
enum class RootImplementation { DEFAULT, MAGISK, KERNELSU, APATCH }
enum class HttpProfile { ALLOW_ALL, ALLOW_LOCAL, ALLOW_SECURE }

// ---------- 配置文件 ----------
@Serializable
data class Profile(
    val id: Long = 0,
    val name: String = "默认配置",
    val description: String = "",
    val authorizer: String = "global",
    val customizeAuthorizer: String = "",
    val installMode: String = "dialog",
    val autoApproveSession: Boolean = false,
    val toastMode: Int = 0,
    val enableCustomizeInstallReason: Boolean = false,
    val installReason: Int = 0,
    val enableCustomizePackageSource: Boolean = false,
    val packageSource: Int = 1,
    val installRequesterMode: Int = 0,
    val installRequester: String? = null,
    val installerMode: Int = 0,
    val installer: String? = null,
    val enableCustomizeUser: Boolean = false,
    val targetUserId: Int = 0,
    val enableManualDexopt: Boolean = false,
    val forceDexopt: Boolean = false,
    val dexoptMode: String = "speed-profile",
    val autoDelete: Boolean = false,
    val autoDeleteZip: Boolean = false,
    val displaySize: Boolean = true,
    val displaySdk: Boolean = true,
    val forAllUser: Boolean = false,
    val allowTestOnly: Boolean = false,
    val allowDowngrade: Boolean = false,
    val bypassLowTargetSdk: Boolean = false,
    val allowAllRequestedPermissions: Boolean = false,
    /** 开启后拦截签名不匹配的应用 */
    val blockSigMismatch: Boolean = false,
    /** 开启后拦截签名未知的应用 */
    val blockSigUnknown: Boolean = false,
    val requestUpdateOwnership: Boolean = false,
    val splitChooseAll: Boolean = false,
    val apkChooseAll: Boolean = false,
    val requireBiometricAuth: Boolean = false,
    val createdAt: Long = System.currentTimeMillis(),
    val modifiedAt: Long = System.currentTimeMillis(),
    val scopes: List<String> = emptyList(),
) {
    val isDefault: Boolean get() = id == 0L
    fun effectiveAuthorizer(global: Authorizer): Authorizer =
        if (Authorizer.of(authorizer) == Authorizer.GLOBAL) global else Authorizer.of(authorizer)
}

// ---------- 历史记录 ----------
@Serializable
data class HistoryEntry(
    val id: Long = System.currentTimeMillis(),
    val operationType: String,
    val status: String,
    val packageName: String,
    val appLabel: String? = null,
    val timestamp: Long = System.currentTimeMillis(),
    val isFreshInstall: Boolean? = null,
    val versionChange: String = "",
    val oldVersionName: String? = null,
    val oldVersionCode: Long? = null,
    val newVersionName: String? = null,
    val newVersionCode: Long? = null,
    val sourcePaths: List<String> = emptyList(),
    val initiatorPackageName: String? = null,
    val installerPackageName: String? = null,
    val installMethod: String = "",
    val authorizer: String = "",
    val installMode: String = "",
    val errorSummary: String? = null,
    val errorType: String? = null,
)

@Serializable
data class NamedPackage(val name: String, val packageName: String)
@Serializable
data class SharedUid(val uidName: String, val uidValue: String)

@Serializable
data class BackupEnvelope(
    val formatVersion: Int = 1,
    val appVersion: String = "1.1.0",
    val createdAt: Long = System.currentTimeMillis(),
    val profiles: List<Profile> = emptyList(),
    val settings: Map<String, String> = emptyMap(),
    val history: List<HistoryEntry> = emptyList(),
    val blacklistPackages: List<NamedPackage> = emptyList(),
    val blacklistSharedUids: List<SharedUid> = emptyList(),
    val sharedUidExempted: List<NamedPackage> = emptyList(),
)

// ---------- 全局设置（安装后三大核心能力默认开启，ROOT 为首选授权并自动回退） ----------
data class AppSettings(
    val authorizer: Authorizer = Authorizer.ROOT,
    val customizeAuthorizer: String = "",
    val tryMultipleAuthorizers: Boolean = true,
    val smartAuthorizerCandidates: List<Authorizer> = listOf(Authorizer.ROOT, Authorizer.SHIZUKU, Authorizer.DHIZUKU),
    val alwaysUseRootInSystem: Boolean = false,
    val uninstallFlags: Int = 0,
    val managedPackagesList: List<NamedPackage> = listOf(NamedPackage("Google Play Store", "com.android.vending"), NamedPackage("Shell", "com.android.shell")),
    val blacklistPackages: List<NamedPackage> = emptyList(),
    val blacklistSharedUids: List<SharedUid> = emptyList(),
    val sharedUidExempted: List<NamedPackage> = emptyList(),
    // 对话框
    val hideIdenticalComparisons: Boolean = true,
    val versionCompareSingleLine: Boolean = false,
    val sdkCompareMultiLine: Boolean = false,
    val closeSessionCountdown: Int = 3,
    val showExtendedMenu: Boolean = false,
    val expandTemporarySettings: Boolean = false,
    val showIntelligentSuggestion: Boolean = true,
    val disableNotificationOnDismiss: Boolean = false,
    val autoSilentInstall: Boolean = false,
    val longClickBackgroundInstall: Boolean = true,
    val autoBackgroundInstall: Boolean = false,
    val showDialogWhenPressingNotification: Boolean = true,
    val notificationSuccessAutoClearSeconds: Int = 0,
    val showOppoSpecial: Boolean = false,
    val checkAppSignature: Boolean = true,
    val autoDeleteAfterInstall: Boolean = false,
    val checkSplitPackageSignatures: Boolean = false,
    val showSignatureInfoOnMatch: Boolean = false,
    val showSignatureDetails: Boolean = false,
    val detectXposedModule: Boolean = true,
    val quickOpenLsposed: Boolean = true,
    val installerBiometricMode: BiometricMode = BiometricMode.DISABLE,
    val uninstallerBiometric: Boolean = false,
    val uninstallAllUsers: Boolean = false,
    val uninstallKeepData: Boolean = false,
    val uninstallDeleteSystemApp: Boolean = false,
    val showApkPath: Boolean = false,
    val showInstallInitiator: Boolean = false,
    val tapIconToShare: Boolean = false,
    // 特权/实验室
    val enableModuleFlash: Boolean = false,
    val moduleFlashShowArt: Boolean = true,
    val rootImplementation: RootImplementation = RootImplementation.DEFAULT,
    val httpProfile: HttpProfile = HttpProfile.ALLOW_SECURE,
    val installWithoutUserAction: Boolean = false,
    val disableAdbInstallVerify: Boolean = false,
    val miIslandBypassRestriction: Boolean = false,
    val miIslandCountdown: Int = 100,
    val miIslandOuterGlow: Boolean = true,
    val allowInternetAccess: Boolean = true,
    val networkSourceMode: NetworkSourceMode = NetworkSourceMode.CACHE,
    val enableFileLogging: Boolean = true,
    val ignoreBatteryOptimizations: Boolean = false,
    val lockDefaultInstaller: Boolean = false,
    // 外观
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val themeUseDynamicColor: Boolean = true,
    val themeSeedColor: Int = 0xFF3482FF.toInt(),
    val uiUseBlur: Boolean = false,
    val showLauncherIcon: Boolean = true,
    // 历史
    val historyEnabled: Boolean = true,
    val historyIndicators: Boolean = true,
    // CorePatch 开关
    val corePatch: CorePatchSettings = CorePatchSettings(),
    // 主题破解开关
    val themeCrack: ThemeCrackSettings = ThemeCrackSettings(),
    // Xposed 接管安装
    val xposedForceDefaultInstaller: Boolean = true,
    val xposedAutoApproveSessions: Boolean = true,
    val userSetLsposedActive: Boolean = false,
)

data class CorePatchSettings(
    // 常用安全项（默认开启）
    val downgrade: Boolean = true,
    val bypassMinSdk: Boolean = true,
    val bypassDigest: Boolean = true,
    val disableVerificationAgent: Boolean = true,
    val disableHyperosAdbInstallRestrictions: Boolean = true,
    // 进阶 / 高危项（默认关闭，收纳在高危功能区）
    val bypassVerification: Boolean = false,
    val bypassResourceArscRestrictions: Boolean = false,
    val bypassExactSigMatch: Boolean = false,
    val usePreviousSignatures: Boolean = false,
    val allowHiddenApisForSystemApps: Boolean = false,
    val bypassSharedUser: Boolean = false,
    val disableDeveloperVerification: Boolean = false,
    val bypassBlock: Boolean = false,
) {
    val activeCount: Int
        get() = listOf(
            downgrade, bypassMinSdk, bypassVerification, bypassResourceArscRestrictions,
            bypassDigest, bypassExactSigMatch, usePreviousSignatures, allowHiddenApisForSystemApps,
            bypassSharedUser, disableVerificationAgent, disableDeveloperVerification,
            disableHyperosAdbInstallRestrictions, bypassBlock,
        ).count { it }

    val dangerActiveCount: Int
        get() = listOf(
            bypassVerification, usePreviousSignatures, bypassExactSigMatch,
            bypassSharedUser, allowHiddenApisForSystemApps,
        ).count { it }
}

data class ThemeCrackSettings(
    val enabled: Boolean = true,
    val themeStore: Boolean = true,
    val personalAssistant: Boolean = true,
    val launcher: Boolean = true,
    val systemDrm: Boolean = true,
    val largeIconRights: Boolean = true,
) {
    val activeSubCount: Int
        get() = if (!enabled) 0 else listOf(themeStore, personalAssistant, launcher, systemDrm, largeIconRights).count { it }
}

class SettingsStore(context: Context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val store = context.dataStore
    private val json = AppJson

    private object K {
        val authorizer = stringPreferencesKey("authorizer")
        val customizeAuthorizer = stringPreferencesKey("customize_authorizer")
        val tryMultiple = booleanPreferencesKey("try_multiple_authorizers_on_install")
        val smartCandidates = stringPreferencesKey("smart_authorizer_candidates")
        val alwaysRootInSystem = booleanPreferencesKey("always_use_root_in_system")
        val uninstallFlags = intPreferencesKey("uninstall_flags")
        val managedPackages = stringPreferencesKey("managed_packages_list")
        val blacklistPackages = stringPreferencesKey("managed_blacklist_packages_list")
        val blacklistSharedUids = stringPreferencesKey("managed_shared_user_id_blacklist")
        val sharedUidExempted = stringPreferencesKey("managed_shared_user_id_blacklist_exempted_packages_list")
        val hideIdentical = booleanPreferencesKey("hide_identical_install_comparisons")
        val versionSingleLine = booleanPreferencesKey("show_dialog_version_compare_single_line")
        val sdkMultiLine = booleanPreferencesKey("show_dialog_sdk_compare_multi_line")
        val closeCountdown = intPreferencesKey("show_dhizuku_auto_close_count_down_menu")
        val showExtendedMenu = booleanPreferencesKey("show_dialog_install_extended_menu")
        val expandTemp = booleanPreferencesKey("expand_dialog_temporary_settings_by_default")
        val showSuggestion = booleanPreferencesKey("show_dialog_install_intelligent_suggestion")
        val disableNotificationOnDismiss = booleanPreferencesKey("show_disable_notification_for_dialog_install")
        val autoSilentInstall = booleanPreferencesKey("auto_silent_install")
        val longClickBackground = booleanPreferencesKey("long_click_background_install")
        val autoBackgroundInstall = booleanPreferencesKey("auto_background_install")
        val showDialogOnNotification = booleanPreferencesKey("show_dialog_when_pressing_notification")
        val successAutoClear = intPreferencesKey("notification_success_auto_clear_seconds")
        val showOppo = booleanPreferencesKey("show_oppo_special")
        val checkSignature = booleanPreferencesKey("check_app_signature")
        val autoDeleteAfterInstall = booleanPreferencesKey("auto_delete_after_install")
        val checkSplitSignature = booleanPreferencesKey("check_split_package_signatures")
        val showSignatureOnMatch = booleanPreferencesKey("show_signature_info_on_match")
        val showSignatureDetails = booleanPreferencesKey("show_signature_details")
        val detectXposed = booleanPreferencesKey("detect_xposed_module")
        val quickOpenLsposed = booleanPreferencesKey("quick_open_lsposed")
        val installerBiometric = stringPreferencesKey("installer_require_biometric_auth_mode")
        val uninstallerBiometric = booleanPreferencesKey("uninstaller_require_biometric_auth")
        val uninstallAllUsers = booleanPreferencesKey("uninstall_all_users")
        val uninstallKeepData = booleanPreferencesKey("uninstall_keep_data")
        val uninstallSystemApp = booleanPreferencesKey("uninstall_delete_system_app")
        val showApkPath = booleanPreferencesKey("lab_show_file_path")
        val showInitiator = booleanPreferencesKey("lab_show_install_initiator")
        val tapIconToShare = booleanPreferencesKey("lab_tap_icon_to_share")
        val enableModuleFlash = booleanPreferencesKey("enable_module_flash")
        val moduleFlashArt = booleanPreferencesKey("module_flash_show_art")
        val rootImpl = stringPreferencesKey("lab_root_implementation")
        val httpProfile = stringPreferencesKey("lab_http_profile")
        val installWithoutUserAction = booleanPreferencesKey("lab_install_without_user_action")
        val disableAdbVerify = booleanPreferencesKey("disable_adb_install_verify")
        val islandBypass = booleanPreferencesKey("lab_mi_island_bypass_restriction")
        val islandCountdown = intPreferencesKey("show_mi_island_blocking_interval")
        val islandGlow = booleanPreferencesKey("show_mi_island_outer_glow")
        val internetAccess = booleanPreferencesKey("allow_internet_access")
        val networkSourceMode = stringPreferencesKey("network_source_mode")
        val fileLogging = booleanPreferencesKey("enable_file_logging")
        val ignoreBattery = booleanPreferencesKey("ignore_battery_optimizations")
        val lockDefaultInstaller = booleanPreferencesKey("lock_default_installer")
        val themeMode = stringPreferencesKey("theme_mode")
        val dynamicColor = booleanPreferencesKey("theme_use_dynamic_color")
        val seedColor = intPreferencesKey("theme_seed_color")
        val useBlur = booleanPreferencesKey("ui_use_blur")
        val showLauncherIcon = booleanPreferencesKey("show_launcher_icon")
        val historyEnabled = booleanPreferencesKey("operation_history_enabled")
        val historyIndicators = booleanPreferencesKey("operation_history_indicators_enabled")
        val profiles = stringPreferencesKey("profiles_json")
        val history = stringPreferencesKey("history_json")
        val xposedForceInstaller = booleanPreferencesKey("xposed_force_default_installer")
        val xposedAutoApprove = booleanPreferencesKey("xposed_auto_approve_sessions")
        val lsposedActive = booleanPreferencesKey("is_lsposed_active")
        val corePatchPrefix = "cp_"
        val themeCrackPrefix = "tc_"
    }

    private fun Preferences.b(k: Preferences.Key<Boolean>, d: Boolean) = this[k] ?: d
    private fun Preferences.i(k: Preferences.Key<Int>, d: Int) = this[k] ?: d
    private fun Preferences.s(k: Preferences.Key<String>, d: String) = this[k] ?: d
    private inline fun <reified E : Enum<E>> Preferences.e(k: Preferences.Key<String>, d: E): E =
        enumValues<E>().firstOrNull { it.name.equals(this[k], true) } ?: d

    private inline fun <reified T> safeDecode(raw: String, fallback: T): T =
        runCatching { json.decodeFromString<T>(raw) }.getOrDefault(fallback)

    val settings: Flow<AppSettings> = store.data.map { p ->
        AppSettings(
            authorizer = p.e(K.authorizer, Authorizer.ROOT),
            customizeAuthorizer = p.s(K.customizeAuthorizer, ""),
            tryMultipleAuthorizers = p.b(K.tryMultiple, true),
            smartAuthorizerCandidates = safeDecode<List<String>>(
                p.s(K.smartCandidates, """["ROOT","SHIZUKU","DHIZUKU"]"""),
                listOf("ROOT", "SHIZUKU", "DHIZUKU"),
            ).mapNotNull { Authorizer.of(it).takeIf { a -> a != Authorizer.GLOBAL } },
            alwaysUseRootInSystem = p.b(K.alwaysRootInSystem, false),
            uninstallFlags = p.i(K.uninstallFlags, 0),
            managedPackagesList = safeDecode(
                p.s(K.managedPackages, """[{"name":"Google Play Store","packageName":"com.android.vending"},{"name":"Shell","packageName":"com.android.shell"}]"""),
                emptyList(),
            ),
            blacklistPackages = safeDecode(p.s(K.blacklistPackages, "[]"), emptyList()),
            blacklistSharedUids = safeDecode(p.s(K.blacklistSharedUids, "[]"), emptyList()),
            sharedUidExempted = safeDecode(p.s(K.sharedUidExempted, "[]"), emptyList()),
            hideIdenticalComparisons = p.b(K.hideIdentical, true),
            versionCompareSingleLine = p.b(K.versionSingleLine, false),
            sdkCompareMultiLine = p.b(K.sdkMultiLine, false),
            closeSessionCountdown = p.i(K.closeCountdown, 3),
            showExtendedMenu = p.b(K.showExtendedMenu, false),
            expandTemporarySettings = p.b(K.expandTemp, false),
            showIntelligentSuggestion = p.b(K.showSuggestion, true),
            disableNotificationOnDismiss = p.b(K.disableNotificationOnDismiss, false),
            autoSilentInstall = p.b(K.autoSilentInstall, false),
            longClickBackgroundInstall = p.b(K.longClickBackground, true),
            autoBackgroundInstall = p.b(K.autoBackgroundInstall, false),
            showDialogWhenPressingNotification = p.b(K.showDialogOnNotification, true),
            notificationSuccessAutoClearSeconds = p.i(K.successAutoClear, 0),
            showOppoSpecial = p.b(K.showOppo, false),
            checkAppSignature = p.b(K.checkSignature, true),
            autoDeleteAfterInstall = p.b(K.autoDeleteAfterInstall, false),
            checkSplitPackageSignatures = p.b(K.checkSplitSignature, false),
            showSignatureInfoOnMatch = p.b(K.showSignatureOnMatch, false),
            showSignatureDetails = p.b(K.showSignatureDetails, false),
            detectXposedModule = p.b(K.detectXposed, true),
            quickOpenLsposed = p.b(K.quickOpenLsposed, true),
            installerBiometricMode = p.e(K.installerBiometric, BiometricMode.DISABLE),
            uninstallerBiometric = p.b(K.uninstallerBiometric, false),
            uninstallAllUsers = p.b(K.uninstallAllUsers, false),
            uninstallKeepData = p.b(K.uninstallKeepData, false),
            uninstallDeleteSystemApp = p.b(K.uninstallSystemApp, false),
            showApkPath = p.b(K.showApkPath, false),
            showInstallInitiator = p.b(K.showInitiator, false),
            tapIconToShare = p.b(K.tapIconToShare, false),
            enableModuleFlash = p.b(K.enableModuleFlash, false),
            moduleFlashShowArt = p.b(K.moduleFlashArt, true),
            rootImplementation = p.e(K.rootImpl, RootImplementation.DEFAULT),
            httpProfile = p.e(K.httpProfile, HttpProfile.ALLOW_SECURE),
            installWithoutUserAction = p.b(K.installWithoutUserAction, false),
            disableAdbInstallVerify = p.b(K.disableAdbVerify, false),
            miIslandBypassRestriction = p.b(K.islandBypass, false),
            miIslandCountdown = p.i(K.islandCountdown, 100),
            miIslandOuterGlow = p.b(K.islandGlow, true),
            allowInternetAccess = p.b(K.internetAccess, true),
            networkSourceMode = p.e(K.networkSourceMode, NetworkSourceMode.CACHE),
            enableFileLogging = p.b(K.fileLogging, true),
            ignoreBatteryOptimizations = p.b(K.ignoreBattery, false),
            lockDefaultInstaller = p.b(K.lockDefaultInstaller, false),
            themeMode = p.e(K.themeMode, ThemeMode.SYSTEM),
            themeUseDynamicColor = p.b(K.dynamicColor, true),
            themeSeedColor = p.i(K.seedColor, 0xFF3482FF.toInt()),
            uiUseBlur = p.b(K.useBlur, false),
            showLauncherIcon = p.b(K.showLauncherIcon, true),
            historyEnabled = p.b(K.historyEnabled, true),
            historyIndicators = p.b(K.historyIndicators, true),
            corePatch = CorePatchSettings(
                downgrade = p.b(booleanPreferencesKey(K.corePatchPrefix + "downgrade"), true),
                bypassMinSdk = p.b(booleanPreferencesKey(K.corePatchPrefix + "bypass_min_sdk"), true),
                bypassVerification = p.b(booleanPreferencesKey(K.corePatchPrefix + "bypass_verification"), false),
                bypassResourceArscRestrictions = p.b(booleanPreferencesKey(K.corePatchPrefix + "bypass_resource_arsc_restrictions"), false),
                bypassDigest = p.b(booleanPreferencesKey(K.corePatchPrefix + "bypass_digest"), true),
                bypassExactSigMatch = p.b(booleanPreferencesKey(K.corePatchPrefix + "bypass_exact_sig_match"), false),
                usePreviousSignatures = p.b(booleanPreferencesKey(K.corePatchPrefix + "use_previous_signatures"), false),
                allowHiddenApisForSystemApps = p.b(booleanPreferencesKey(K.corePatchPrefix + "allow_hidden_apis_for_system_apps"), false),
                bypassSharedUser = p.b(booleanPreferencesKey(K.corePatchPrefix + "bypass_shared_user"), false),
                disableVerificationAgent = p.b(booleanPreferencesKey(K.corePatchPrefix + "disable_verification_agent"), true),
                disableDeveloperVerification = p.b(booleanPreferencesKey(K.corePatchPrefix + "disable_developer_verification"), false),
                disableHyperosAdbInstallRestrictions = p.b(booleanPreferencesKey(K.corePatchPrefix + "disable_hyperos_adb_install_restrictions"), true),
                bypassBlock = p.b(booleanPreferencesKey(K.corePatchPrefix + "bypass_block"), false),
            ),
            themeCrack = ThemeCrackSettings(
                enabled = p.b(booleanPreferencesKey(K.themeCrackPrefix + "enabled"), true),
                themeStore = p.b(booleanPreferencesKey(K.themeCrackPrefix + "theme_store"), true),
                personalAssistant = p.b(booleanPreferencesKey(K.themeCrackPrefix + "personal_assistant"), true),
                launcher = p.b(booleanPreferencesKey(K.themeCrackPrefix + "launcher"), true),
                systemDrm = p.b(booleanPreferencesKey(K.themeCrackPrefix + "system_drm"), true),
                largeIconRights = p.b(booleanPreferencesKey(K.themeCrackPrefix + "large_icon_rights"), true),
            ),
            xposedForceDefaultInstaller = p.b(K.xposedForceInstaller, true),
            xposedAutoApproveSessions = p.b(K.xposedAutoApprove, true),
            userSetLsposedActive = p.b(K.lsposedActive, false),
        )
    }

    val profiles: Flow<List<Profile>> = store.data.map { p ->
        val decoded = safeDecode<List<Profile>>(p.s(K.profiles, "[]"), emptyList())
        if (decoded.isEmpty()) listOf(Profile()) else decoded
    }
    val history: Flow<List<HistoryEntry>> = store.data.map { p -> safeDecode(p.s(K.history, "[]"), emptyList()) }

    fun snapshot(): AppSettings = runBlocking { settings.first() }
    fun snapshotProfiles(): List<Profile> = runBlocking { profiles.first() }.ifEmpty { listOf(Profile()) }
    fun snapshotHistory(): List<HistoryEntry> = runBlocking { history.first() }

    /** 更新 DataStore；当 syncXposed = true 时，在提交完成后再同步到 XposedPrefs（避免读取旧快照或竞态） */
    fun update(syncXposed: Boolean = false, block: (MutablePreferences) -> Unit) {
        scope.launch {
            store.edit { block(it) }
            if (syncXposed) {
                XposedPrefs.writeSnapshot(settings.first(), profiles.first())
            }
        }
    }

    fun saveProfiles(list: List<Profile>) = update(syncXposed = true) { it[K.profiles] = json.encodeToString(list) }

    fun saveHistory(list: List<HistoryEntry>) = update { it[K.history] = json.encodeToString(list.take(500)) }

    fun addHistory(entry: HistoryEntry) {
        scope.launch {
            if (!settings.first().historyEnabled) return@launch
            val cur = history.first()
            store.edit { it[K.history] = json.encodeToString((listOf(entry) + cur).take(500)) }
        }
    }

    fun saveCorePatch(cp: CorePatchSettings) = update(syncXposed = true) { p ->
        p[booleanPreferencesKey(K.corePatchPrefix + "downgrade")] = cp.downgrade
        p[booleanPreferencesKey(K.corePatchPrefix + "bypass_min_sdk")] = cp.bypassMinSdk
        p[booleanPreferencesKey(K.corePatchPrefix + "bypass_verification")] = cp.bypassVerification
        p[booleanPreferencesKey(K.corePatchPrefix + "bypass_resource_arsc_restrictions")] = cp.bypassResourceArscRestrictions
        p[booleanPreferencesKey(K.corePatchPrefix + "bypass_digest")] = cp.bypassDigest
        p[booleanPreferencesKey(K.corePatchPrefix + "bypass_exact_sig_match")] = cp.bypassExactSigMatch
        p[booleanPreferencesKey(K.corePatchPrefix + "use_previous_signatures")] = cp.usePreviousSignatures
        p[booleanPreferencesKey(K.corePatchPrefix + "allow_hidden_apis_for_system_apps")] = cp.allowHiddenApisForSystemApps
        p[booleanPreferencesKey(K.corePatchPrefix + "bypass_shared_user")] = cp.bypassSharedUser
        p[booleanPreferencesKey(K.corePatchPrefix + "disable_verification_agent")] = cp.disableVerificationAgent
        p[booleanPreferencesKey(K.corePatchPrefix + "disable_developer_verification")] = cp.disableDeveloperVerification
        p[booleanPreferencesKey(K.corePatchPrefix + "disable_hyperos_adb_install_restrictions")] = cp.disableHyperosAdbInstallRestrictions
        p[booleanPreferencesKey(K.corePatchPrefix + "bypass_block")] = cp.bypassBlock
    }

    fun saveThemeCrack(tc: ThemeCrackSettings) = update(syncXposed = true) { p ->
        p[booleanPreferencesKey(K.themeCrackPrefix + "enabled")] = tc.enabled
        p[booleanPreferencesKey(K.themeCrackPrefix + "theme_store")] = tc.themeStore
        p[booleanPreferencesKey(K.themeCrackPrefix + "personal_assistant")] = tc.personalAssistant
        p[booleanPreferencesKey(K.themeCrackPrefix + "launcher")] = tc.launcher
        p[booleanPreferencesKey(K.themeCrackPrefix + "system_drm")] = tc.systemDrm
        p[booleanPreferencesKey(K.themeCrackPrefix + "large_icon_rights")] = tc.largeIconRights
    }

    fun toggleLauncherIcon(show: Boolean) = update { it[K.showLauncherIcon] = show }

    // ---- 备份与还原 ----
    suspend fun exportBackup(): BackupEnvelope {
        val p = store.data.first()
        val s = settings.first()
        val entries = p.asMap().filterKeys { it != K.history && it != K.profiles }.entries.associate { it.key.name to it.value.toString() }
        return BackupEnvelope(
            profiles = profiles.first(),
            settings = entries,
            history = history.first(),
            blacklistPackages = s.blacklistPackages,
            blacklistSharedUids = s.blacklistSharedUids,
            sharedUidExempted = s.sharedUidExempted,
        )
    }

    suspend fun importBackup(backup: BackupEnvelope): Int {
        var ignored = 0
        val allowed = setOf(
            "authorizer", "customize_authorizer", "try_multiple_authorizers_on_install", "smart_authorizer_candidates",
            "always_use_root_in_system", "uninstall_flags", "managed_packages_list", "managed_blacklist_packages_list",
            "managed_shared_user_id_blacklist", "managed_shared_user_id_blacklist_exempted_packages_list",
            "hide_identical_install_comparisons", "show_dialog_version_compare_single_line", "show_dialog_sdk_compare_multi_line",
            "show_dhizuku_auto_close_count_down_menu", "show_dialog_install_extended_menu", "expand_dialog_temporary_settings_by_default",
            "show_dialog_install_intelligent_suggestion", "show_disable_notification_for_dialog_install", "auto_silent_install",
            "long_click_background_install", "auto_background_install", "show_dialog_when_pressing_notification",
            "notification_success_auto_clear_seconds", "show_oppo_special", "check_app_signature", "auto_delete_after_install", "check_split_package_signatures",
            "show_signature_info_on_match", "show_signature_details", "detect_xposed_module", "quick_open_lsposed",
            "installer_require_biometric_auth_mode", "uninstaller_require_biometric_auth", "uninstall_all_users", "uninstall_keep_data",
            "uninstall_delete_system_app", "lab_show_file_path", "lab_show_install_initiator", "lab_tap_icon_to_share",
            "enable_module_flash", "module_flash_show_art", "lab_root_implementation", "lab_http_profile",
            "lab_install_without_user_action", "disable_adb_install_verify", "lab_mi_island_bypass_restriction",
            "show_mi_island_blocking_interval", "show_mi_island_outer_glow", "allow_internet_access", "network_source_mode",
            "enable_file_logging", "ignore_battery_optimizations", "lock_default_installer", "theme_mode", "theme_use_dynamic_color",
            "theme_seed_color", "ui_use_blur", "show_launcher_icon", "operation_history_enabled", "operation_history_indicators_enabled",
            "xposed_force_default_installer", "xposed_auto_approve_sessions",
            // CorePatch & ThemeCrack keys
            "cp_downgrade", "cp_bypass_min_sdk", "cp_bypass_verification", "cp_bypass_resource_arsc_restrictions",
            "cp_bypass_digest", "cp_bypass_exact_sig_match", "cp_use_previous_signatures",
            "cp_allow_hidden_apis_for_system_apps", "cp_bypass_shared_user", "cp_disable_verification_agent",
            "cp_disable_developer_verification", "cp_disable_hyperos_adb_install_restrictions", "cp_bypass_block",
            "tc_enabled", "tc_theme_store", "tc_personal_assistant", "tc_launcher", "tc_system_drm", "tc_large_icon_rights",
        )
        store.edit { p ->
            for ((k, v) in backup.settings) {
                if (k !in allowed) { ignored++; continue }
                when {
                    v == "true" || v == "false" -> p[booleanPreferencesKey(k)] = v.toBoolean()
                    v.toIntOrNull() != null -> p[intPreferencesKey(k)] = v.toInt()
                    else -> p[stringPreferencesKey(k)] = v
                }
            }
            if (backup.profiles.isNotEmpty()) p[K.profiles] = json.encodeToString(backup.profiles)
            if (backup.history.isNotEmpty()) p[K.history] = json.encodeToString(backup.history)
        }
        XposedPrefs.writeSnapshot(settings.first(), profiles.first())
        return ignored
    }

    companion object {
        fun validateBackup(backup: BackupEnvelope): String? = when {
            backup.formatVersion > 1 -> "不支持备份格式版本 ${backup.formatVersion}"
            backup.profiles.isEmpty() && backup.settings.isEmpty() && backup.history.isEmpty() -> "备份不包含配置文件、作用域、设置或历史记录"
            backup.profiles.map { it.id }.toSet().size != backup.profiles.size -> "配置文件 ID 重复"
            else -> null
        }
    }
}
