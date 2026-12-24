package com.hyperkit.module.ui

import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.hyperkit.module.App
import com.hyperkit.module.BuildConfig
import com.hyperkit.module.data.AppJson
import com.hyperkit.module.data.AppSettings
import com.hyperkit.module.data.Authorizer
import com.hyperkit.module.data.BackupEnvelope
import com.hyperkit.module.data.BiometricMode
import com.hyperkit.module.data.CorePatchSettings
import com.hyperkit.module.data.DexoptMode
import com.hyperkit.module.data.HttpProfile
import com.hyperkit.module.data.InstallMode
import com.hyperkit.module.data.InstallReason
import com.hyperkit.module.data.InstallerMode
import com.hyperkit.module.data.NamedPackage
import com.hyperkit.module.data.NetworkSourceMode
import com.hyperkit.module.data.PackageSource
import com.hyperkit.module.data.Profile
import com.hyperkit.module.data.RootImplementation
import com.hyperkit.module.data.SettingsStore
import com.hyperkit.module.data.SharedUid
import com.hyperkit.module.data.ThemeMode
import com.hyperkit.module.privileged.AuthorizerManager
import com.hyperkit.module.privileged.DefaultInstallerLock
import com.hyperkit.module.privileged.PrivilegedInstaller
import com.hyperkit.module.privileged.ShizukuBridge
import com.hyperkit.module.ui.components.MiuixConfirmDialog
import com.hyperkit.module.ui.components.MiuixInputDialog
import com.hyperkit.module.ui.components.PreferenceDropdown
import com.hyperkit.module.ui.components.PreferenceItem
import com.hyperkit.module.ui.components.PreferenceSwitch
import com.hyperkit.module.ui.components.SectionCard
import com.hyperkit.module.ui.components.SettingGroup
import com.hyperkit.module.ui.components.StatusPill
import com.hyperkit.module.ui.components.WarningCallout
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.TabRow
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.RadioButtonPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val boolKey = { k: String -> booleanPreferencesKey(k) }
private val strKey = { k: String -> stringPreferencesKey(k) }
private val intKey = { k: String -> intPreferencesKey(k) }

// ---------------- 安装器设置 ----------------
@Composable
fun InstallerSettingsScreen(s: AppSettings) {
    val st = App.instance.settings
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("授权与签名") {
                PreferenceSwitch("安装成功后自动删除安装包", "默认开启后，安装完成将自动删除原 APK 文件", s.autoDeleteAfterInstall) { v ->
                    st.update { it[boolKey("auto_delete_after_install")] = v }
                }
                HorizontalDivider()
                PreferenceSwitch("智能授权回退", "主授权方式不可用时依次尝试候选方式", s.tryMultipleAuthorizers) { v ->
                    st.update { it[boolKey("try_multiple_authorizers_on_install")] = v }
                }
                PreferenceSwitch("系统安装器始终使用 ROOT", "模块刷写、删除文件等特权操作", s.alwaysUseRootInSystem) { v ->
                    st.update { it[boolKey("always_use_root_in_system")] = v }
                }
                HorizontalDivider()
                PreferenceSwitch("安装前检查应用签名", "与已安装应用对比证书摘要", s.checkAppSignature) { v ->
                    st.update { it[boolKey("check_app_signature")] = v }
                }
                PreferenceSwitch("分析分包签名一致性", "检查 APKS/XAPK 内每个分包签名", s.checkSplitPackageSignatures) { v ->
                    st.update { it[boolKey("check_split_package_signatures")] = v }
                }
                PreferenceSwitch("签名一致时也显示提示", null, s.showSignatureInfoOnMatch) { v ->
                    st.update { it[boolKey("show_signature_info_on_match")] = v }
                }
                PreferenceSwitch("显示签名详情", "展示算法、证书主体与 SHA-256", s.showSignatureDetails) { v ->
                    st.update { it[boolKey("show_signature_details")] = v }
                }
            }
        }
        item {
            SettingGroup("Xposed 与认证") {
                PreferenceSwitch("识别 Xposed 模块", "解析模块最低 API 与说明", s.detectXposedModule) { v ->
                    st.update { it[boolKey("detect_xposed_module")] = v }
                }
                PreferenceSwitch("安装完成后快捷打开 LSPosed", null, s.quickOpenLsposed) { v ->
                    st.update { it[boolKey("quick_open_lsposed")] = v }
                }
                PreferenceDropdown(
                    title = "安装需要生物认证",
                    items = BiometricMode.entries,
                    selected = s.installerBiometricMode,
                    label = {
                        when (it) {
                            BiometricMode.DISABLE -> "关闭"
                            BiometricMode.ENABLE -> "始终要求"
                            BiometricMode.FOLLOW_CONFIG -> "跟随配置文件"
                        }
                    },
                ) { v ->
                    st.update { it[strKey("installer_require_biometric_auth_mode")] = v.name }
                }
            }
        }
        item {
            SettingGroup("系统与通知") {
                PreferenceSwitch("停用系统安装验证", "安装时临时关闭 verifier_verify_adb_installs", s.disableAdbInstallVerify) { v ->
                    st.update { it[boolKey("disable_adb_install_verify")] = v }
                }
                PreferenceSwitch("无需确认即可安装", "无特权会话尝试跳过系统确认（部分 OEM 可能无效）", s.installWithoutUserAction) { v ->
                    st.update(syncXposed = true) { it[boolKey("lab_install_without_user_action")] = v }
                }
                PreferenceSwitch("5 秒后自动清除成功通知", "关闭后通知将保留至手动清除", s.notificationSuccessAutoClearSeconds > 0) { v ->
                    st.update { it[intKey("notification_success_auto_clear_seconds")] = if (v) 5 else 0 }
                }
                PreferenceSwitch("忽略电池优化", "防止后台安装通知被系统回收", s.ignoreBatteryOptimizations) { v ->
                    st.update { it[boolKey("ignore_battery_optimizations")] = v }
                    if (v) requestIgnoreBattery()
                }
                PreferenceSwitch("锁定为默认安装器（ROOT / Dhizuku）", "通过 IPackageManager 持久锁定默认安装器，立即生效", s.lockDefaultInstaller) { v ->
                    st.update { it[boolKey("lock_default_installer")] = v }
                    lockInstaller(v)
                }
            }
        }
    }
}

private fun requestIgnoreBattery() {
    runCatching {
        val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${App.packageName}"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        App.instance.startActivity(i)
    }
}

private fun lockInstaller(lock: Boolean) {
    val ctx = App.instance
    Thread {
        val r = if (lock) DefaultInstallerLock.lock(ctx) else DefaultInstallerLock.unlock(ctx)
        val msg = if (lock) {
            if (r.isSuccess) "锁定默认安装器成功，立即生效" else "锁定失败：${r.stderr}${r.stdout}"
        } else {
            if (r.isSuccess) "已解除默认安装器锁定" else "解除失败：${r.stderr}"
        }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
        }
    }.start()
}

// ---------------- 卸载器设置 ----------------
@Composable
fun UninstallerSettingsScreen(s: AppSettings) {
    val st = App.instance.settings
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("默认卸载选项") {
                PreferenceSwitch("卸载前需要生物认证", "防止误操作卸载重要应用", s.uninstallerBiometric) { v ->
                    st.update { it[boolKey("uninstaller_require_biometric_auth")] = v }
                }
                PreferenceSwitch("默认保留应用数据", "卸载时默认勾选 -k", s.uninstallKeepData) { v ->
                    st.update { it[boolKey("uninstall_keep_data")] = v }
                }
                PreferenceSwitch("默认为所有用户卸载", "包含分身/工作资料", s.uninstallAllUsers) { v ->
                    st.update { it[boolKey("uninstall_all_users")] = v }
                }
                PreferenceSwitch("允许卸载系统应用", "仅对当前用户卸载，可用 install-existing 恢复", s.uninstallDeleteSystemApp) { v ->
                    st.update { it[boolKey("uninstall_delete_system_app")] = v }
                }
            }
        }
    }
}

// ---------------- 对话框设置 ----------------
@Composable
fun DialogSettingsScreen(s: AppSettings) {
    val st = App.instance.settings
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("信息展示") {
                PreferenceSwitch("隐藏相同的版本对比", "同版本覆盖安装时精简展示", s.hideIdenticalComparisons) { v ->
                    st.update { it[boolKey("hide_identical_install_comparisons")] = v }
                }
                PreferenceSwitch("版本对比单行显示", "以「旧版本 → 新版本」单行展示", s.versionCompareSingleLine) { v ->
                    st.update { it[boolKey("show_dialog_version_compare_single_line")] = v }
                }
                PreferenceSwitch("SDK 信息多行显示", null, s.sdkCompareMultiLine) { v ->
                    st.update { it[boolKey("show_dialog_sdk_compare_multi_line")] = v }
                }
                PreferenceSwitch("显示 APK 本地路径", null, s.showApkPath) { v ->
                    st.update { it[boolKey("lab_show_file_path")] = v }
                }
                PreferenceSwitch("显示安装发起方包名", null, s.showInstallInitiator) { v ->
                    st.update { it[boolKey("lab_show_install_initiator")] = v }
                }
                PreferenceSwitch("点击图标分享安装包", null, s.tapIconToShare) { v ->
                    st.update { it[boolKey("lab_tap_icon_to_share")] = v }
                }
            }
        }
        item {
            SettingGroup("交互行为") {
                PreferenceSwitch("默认展开临时安装选项", null, s.expandTemporarySettings) { v ->
                    st.update { it[boolKey("expand_dialog_temporary_settings_by_default")] = v }
                }
                PreferenceSwitch("显示扩展操作菜单", "卸载重装、分享、转后台、打开设置等", s.showExtendedMenu) { v ->
                    st.update { it[boolKey("show_dialog_install_extended_menu")] = v }
                }
                PreferenceSwitch("失败时显示智能修复建议", "降级、测试包、低 SDK、签名冲突一键重试", s.showIntelligentSuggestion) { v ->
                    st.update { it[boolKey("show_dialog_install_intelligent_suggestion")] = v }
                }
                PreferenceSwitch("自动静默确认安装", "打开对话框后自动开始安装", s.autoSilentInstall) { v ->
                    st.update { it[boolKey("auto_silent_install")] = v }
                }
                PreferenceSwitch("打开后自动转入后台安装", "通过通知栏执行并关闭对话框", s.autoBackgroundInstall) { v ->
                    st.update { it[boolKey("auto_background_install")] = v }
                }
                PreferenceSwitch("关闭对话框即取消安装", null, s.disableNotificationOnDismiss) { v ->
                    st.update { it[boolKey("show_disable_notification_for_dialog_install")] = v }
                }
            }
        }
    }
}

// ---------------- 特权方式 ----------------
@Composable
fun PrivilegeScreen(s: AppSettings) {
    val context = LocalContext.current
    val st = App.instance.settings
    var available by remember { mutableStateOf(AuthorizerManager.availableAuthorizers(context)) }
    var shizukuBound by remember { mutableStateOf(ShizukuBridge.isBound()) }
    var detectedRoot by remember { mutableStateOf<String?>(null) }
    var showCustomCmdDialog by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    MiuixInputDialog(
        show = showCustomCmdDialog,
        title = "自定义提权命令",
        placeholder = "例如 /data/adb/ksu/bin/su",
        initial = s.customizeAuthorizer,
        onDismiss = { showCustomCmdDialog = false },
        onConfirm = { v -> st.update { it[strKey("customize_authorizer")] = v } },
    )

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SectionCard {
                Text("全局默认授权方式", style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "用于本应用自身的安装、卸载、模块刷写与系统维护操作；各配置文件可跟随全局或单独覆写。",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
        }
        item {
            SettingGroup("选择授权方式") {
                Authorizer.entries.filter { it != Authorizer.GLOBAL }.forEach { a ->
                    val ok = a in available || a == Authorizer.NONE || (a == Authorizer.CUSTOMIZE && s.customizeAuthorizer.isNotBlank())
                    val summary = when (a) {
                        Authorizer.ROOT -> if (ok) "已检测到 su" else "未检测到 su"
                        Authorizer.SHIZUKU -> if (ok) (if (shizukuBound) "已授权并绑定服务" else "已授权（点击下方测试绑定）") else "请启动 Shizuku 并授权"
                        Authorizer.DHIZUKU -> if (ok) "已授权设备所有者" else "请激活 Dhizuku 并授权"
                        Authorizer.CUSTOMIZE -> s.customizeAuthorizer.ifBlank { "未配置自定义命令" }
                        else -> "使用系统 PackageInstaller 会话（需人工确认）"
                    }
                    RadioButtonPreference(
                        title = authorizerLabel(a),
                        summary = summary,
                        selected = s.authorizer == a,
                        onClick = {
                            st.update { it[strKey("authorizer")] = a.name }
                            if (a == Authorizer.SHIZUKU && !AuthorizerManager.isShizukuAvailable(context)) {
                                runCatching {
                                    ShizukuBridge.requestPermission {
                                        available = AuthorizerManager.availableAuthorizers(context)
                                    }
                                }
                            }
                            available = AuthorizerManager.availableAuthorizers(context)
                        },
                    )
                }
            }
        }
        item {
            SettingGroup("诊断与自定义") {
                PreferenceItem(
                    title = "重新检测并绑定 Shizuku 服务",
                    summary = if (shizukuBound) "UserService 已就绪" else "点击在后台线程检测并绑定",
                ) {
                    scope.launch(Dispatchers.IO) {
                        val bound = ShizukuBridge.bind(context)
                        val avail = AuthorizerManager.availableAuthorizers(context)
                        withContext(Dispatchers.Main) {
                            shizukuBound = bound
                            available = avail
                            Toast.makeText(context, if (bound) "Shizuku 服务已绑定" else "Shizuku 未就绪", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                HorizontalDivider()
                PreferenceItem(
                    title = "检测 Root 实现",
                    summary = detectedRoot ?: "当前配置：${s.rootImplementation.name}（点击自动检测）",
                ) {
                    scope.launch(Dispatchers.IO) {
                        val impl = AuthorizerManager.detectRootImplementation()
                        withContext(Dispatchers.Main) {
                            detectedRoot = "检测到：${impl.name}"
                            Toast.makeText(context, "Root 实现：${impl.name}", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                HorizontalDivider()
                PreferenceItem(
                    title = "自定义提权命令",
                    summary = s.customizeAuthorizer.ifBlank { "例如 /data/adb/ksu/bin/su" },
                ) { showCustomCmdDialog = true }
            }
        }
        item {
            SettingGroup("智能回退候选（按勾选顺序尝试）") {
                Authorizer.entries.filter { it != Authorizer.GLOBAL && it != Authorizer.NONE }.forEach { a ->
                    PreferenceSwitch(authorizerLabel(a), null, a in s.smartAuthorizerCandidates) { v ->
                        val list = if (v) (s.smartAuthorizerCandidates + a).distinct() else s.smartAuthorizerCandidates - a
                        st.update { it[strKey("smart_authorizer_candidates")] = AppJson.encodeToString(list.map { item -> item.name }) }
                    }
                }
            }
        }
    }
}

// ---------------- 配置文件 ----------------
private var editingProfileId: Long? = null

@Composable
fun ProfilesScreen(onEdit: () -> Unit) {
    val profiles by App.instance.settings.profiles.collectAsState(initial = App.instance.settings.snapshotProfiles())
    val scope = rememberCoroutineScope()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
        item {
            Text(
                "默认配置对所有未命中作用域的安装生效。新增配置可绑定发起安装的应用包名，自动应用对应策略。",
                style = MiuixTheme.textStyles.footnote1,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp),
            )
        }
        items(profiles, key = { it.id }) { p ->
            Card(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(p.name, style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.SemiBold)
                        if (p.isDefault) StatusPill("默认", positive = true)
                    }
                    if (p.description.isNotBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(p.description, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "授权：${authorizerLabel(Authorizer.of(p.authorizer))} · 模式：${p.installMode} · 作用域：${p.scopes.size}",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    Spacer(Modifier.height(10.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(text = "编辑", onClick = { editingProfileId = p.id; onEdit() })
                        TextButton(
                            text = "复制",
                            onClick = {
                                scope.launch {
                                    App.instance.settings.saveProfiles(
                                        profiles + p.copy(
                                            id = System.currentTimeMillis(),
                                            name = p.name + " 副本",
                                            createdAt = System.currentTimeMillis(),
                                        ),
                                    )
                                }
                            },
                        )
                        if (!p.isDefault) {
                            TextButton(text = "删除", onClick = { scope.launch { App.instance.settings.saveProfiles(profiles - p) } })
                        }
                    }
                }
            }
        }
        item {
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = {
                    val np = Profile(id = System.currentTimeMillis(), name = "配置 ${profiles.size}", authorizer = "global", installMode = "dialog")
                    scope.launch { App.instance.settings.saveProfiles(profiles + np) }
                    editingProfileId = np.id
                    onEdit()
                },
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier.fillMaxWidth(),
            ) { Text("新增配置文件", color = MiuixTheme.colorScheme.onPrimary) }
        }
    }
}

@Composable
fun ProfileEditScreen(settings: AppSettings, onBack: () -> Unit) {
    val profiles by App.instance.settings.profiles.collectAsState(initial = App.instance.settings.snapshotProfiles())
    val targetId = remember { editingProfileId ?: profiles.firstOrNull()?.id ?: 0L }
    var p by remember(targetId) { mutableStateOf(profiles.firstOrNull { it.id == targetId } ?: Profile()) }
    val scope = rememberCoroutineScope()

    fun save(np: Profile) {
        p = np
        scope.launch {
            val updated = if (profiles.any { it.id == np.id }) {
                profiles.map { if (it.id == np.id) np else it }
            } else {
                profiles + np
            }
            App.instance.settings.saveProfiles(updated)
        }
    }

    val installed = remember {
        App.instance.packageManager.getInstalledApplications(0)
            .map { it.packageName to it.loadLabel(App.instance.packageManager).toString() }
            .sortedBy { it.second }
    }
    var showPicker by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SectionCard {
                TextField(value = p.name, onValueChange = { save(p.copy(name = it)) }, label = "配置名称", modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                TextField(value = p.description, onValueChange = { save(p.copy(description = it)) }, label = "描述", modifier = Modifier.fillMaxWidth())
            }
        }
        item {
            SettingGroup("核心策略") {
                PreferenceDropdown(
                    title = "安装方式",
                    items = InstallMode.entries,
                    selected = InstallMode.entries.firstOrNull { it.name.lowercase() == p.installMode } ?: InstallMode.DIALOG,
                    label = {
                        when (it) {
                            InstallMode.AUTO_DIALOG -> "对话框自动"
                            InstallMode.AUTO_NOTIFICATION -> "通知栏自动"
                            InstallMode.NOTIFICATION -> "通知栏"
                            InstallMode.IGNORE -> "忽略"
                            else -> "对话框"
                        }
                    },
                ) { save(p.copy(installMode = it.name.lowercase())) }
                PreferenceDropdown(
                    title = "授权方式",
                    items = Authorizer.entries,
                    selected = Authorizer.of(p.authorizer),
                    label = { authorizerLabel(it) },
                ) { save(p.copy(authorizer = it.name.lowercase())) }
                PreferenceSwitch("自动批准安装会话", "静默批准作用域内应用发起的会话安装（需 Xposed）", p.autoApproveSession) {
                    save(p.copy(autoApproveSession = it))
                }
                PreferenceDropdown(
                    title = "Toast 提示",
                    items = listOf(0, 1, 2),
                    selected = p.toastMode,
                    label = { when (it) { 1 -> "始终显示"; 2 -> "仅后台安装时"; else -> "从不显示" } },
                ) { save(p.copy(toastMode = it)) }
            }
        }
        item {
            SettingGroup("安装参数与安全") {
                PreferenceDropdown(
                    title = "安装原因",
                    items = InstallReason.entries,
                    selected = InstallReason.entries.firstOrNull { it.value == p.installReason } ?: InstallReason.UNKNOWN,
                    label = { it.name.lowercase().replace('_', ' ') },
                ) { save(p.copy(installReason = it.value)) }
                PreferenceSwitch("启用自定义安装原因", null, p.enableCustomizeInstallReason) { save(p.copy(enableCustomizeInstallReason = it)) }
                PreferenceDropdown(
                    title = "软件包来源",
                    items = PackageSource.entries,
                    selected = PackageSource.entries.firstOrNull { it.value == p.packageSource } ?: PackageSource.OTHER,
                    label = {
                        when (it) {
                            PackageSource.STORE -> "应用商店"
                            PackageSource.LOCAL_FILE -> "本地文件"
                            PackageSource.DOWNLOADED_FILE -> "已下载的文件"
                            PackageSource.UNSPECIFIED -> "未指定"
                            else -> "其他"
                        }
                    },
                ) { save(p.copy(packageSource = it.value)) }
                PreferenceSwitch("启用自定义软件包来源", null, p.enableCustomizePackageSource) { save(p.copy(enableCustomizePackageSource = it)) }
                PreferenceDropdown(
                    title = "安装者（Installer）",
                    items = InstallerMode.entries,
                    selected = InstallerMode.entries.firstOrNull { it.value == p.installerMode } ?: InstallerMode.SELF,
                    label = {
                        when (it) {
                            InstallerMode.INITIATOR -> "发起安装的应用"
                            InstallerMode.CUSTOM -> "自定义"
                            else -> "默认（本应用）"
                        }
                    },
                ) { save(p.copy(installerMode = it.value)) }
                if (p.installerMode == 2) {
                    TextField(
                        value = p.installer ?: "",
                        onValueChange = { save(p.copy(installer = it)) },
                        label = "安装者包名",
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                    )
                }
                PreferenceSwitch("为所有用户安装", null, p.forAllUser) { save(p.copy(forAllUser = it)) }
                PreferenceSwitch("允许降级安装", "Android 15+ 需要 ROOT 或 CorePatch", p.allowDowngrade) { save(p.copy(allowDowngrade = it)) }
                PreferenceSwitch("允许测试包", null, p.allowTestOnly) { save(p.copy(allowTestOnly = it)) }
                PreferenceSwitch("绕过低目标 SDK 限制", null, p.bypassLowTargetSdk) { save(p.copy(bypassLowTargetSdk = it)) }
                PreferenceSwitch("授予所有请求权限", "仅运行时权限", p.allowAllRequestedPermissions) { save(p.copy(allowAllRequestedPermissions = it)) }
                PreferenceSwitch("拦截签名不一致的应用", "开启后签名不同的应用将禁止安装", p.blockSigMismatch) { save(p.copy(blockSigMismatch = it)) }
                PreferenceSwitch("拦截签名未知的应用", "开启后无法验证签名的应用将禁止安装", p.blockSigUnknown) { save(p.copy(blockSigUnknown = it)) }
                PreferenceSwitch("请求更新所有权", null, p.requestUpdateOwnership) { save(p.copy(requestUpdateOwnership = it)) }
                PreferenceSwitch("安装需要生物认证", null, p.requireBiometricAuth) { save(p.copy(requireBiometricAuth = it)) }
            }
        }
        item {
            SettingGroup("Dexopt 与清理") {
                PreferenceSwitch("安装后手动 Dex 优化", "调用 cmd package compile", p.enableManualDexopt) { save(p.copy(enableManualDexopt = it)) }
                PreferenceSwitch("强制重新编译", null, p.forceDexopt) { save(p.copy(forceDexopt = it)) }
                PreferenceDropdown(
                    title = "优化模式",
                    items = DexoptMode.entries,
                    selected = DexoptMode.entries.firstOrNull { it.arg == p.dexoptMode } ?: DexoptMode.SPEED_PROFILE,
                    label = { it.arg },
                ) { save(p.copy(dexoptMode = it.arg)) }
                PreferenceSwitch("安装成功后自动删除安装包", null, p.autoDelete) { save(p.copy(autoDelete = it)) }
                PreferenceSwitch("同时删除压缩包", null, p.autoDeleteZip) { save(p.copy(autoDeleteZip = it)) }
                PreferenceSwitch("显示安装包大小", null, p.displaySize) { save(p.copy(displaySize = it)) }
                PreferenceSwitch("显示 SDK 信息", null, p.displaySdk) { save(p.copy(displaySdk = it)) }
                PreferenceSwitch("默认选择所有 APK / 分包", null, p.splitChooseAll) { save(p.copy(splitChooseAll = it, apkChooseAll = it)) }
            }
        }
        item {
            SettingGroup("作用域（发起安装的应用包名）") {
                if (p.scopes.isEmpty()) {
                    Text(
                        "尚未添加作用域应用",
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(16.dp),
                    )
                } else {
                    p.scopes.forEach { pkg ->
                        PreferenceItem(pkg, "点击移除") { save(p.copy(scopes = p.scopes - pkg)) }
                    }
                }
                HorizontalDivider()
                PreferenceItem(if (showPicker) "收起应用列表" else "添加作用域应用", "从已安装应用中搜索选择") {
                    showPicker = !showPicker
                }
                if (showPicker) {
                    TextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = "搜索应用名称或包名",
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                    val filtered = installed.filter { (pkg, lbl) ->
                        searchQuery.isBlank() || pkg.contains(searchQuery, true) || lbl.contains(searchQuery, true)
                    }.take(60)
                    filtered.forEach { (pkg, lbl) ->
                        PreferenceItem(lbl, pkg) {
                            save(p.copy(scopes = (p.scopes + pkg).distinct()))
                            showPicker = false
                            searchQuery = ""
                        }
                    }
                }
            }
        }
    }
}

// ---------------- 核心破解（常用项前置，高危项折叠并特殊标注） ----------------
@Composable
fun CorePatchScreen(settings: AppSettings, xposedActive: Boolean) {
    val cp = settings.corePatch
    val st = App.instance.settings
    var showDanger by remember { mutableStateOf(cp.dangerActiveCount > 0) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("核心破解 N（CorePatch）", style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "需在 LSPosed 勾选「系统框架 android」。常用项默认已开启，修改立即生效。",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    StatusPill("${cp.activeCount}/13", positive = cp.activeCount > 0, neutral = cp.activeCount == 0)
                }
                if (!xposedActive) {
                    Spacer(Modifier.height(8.dp))
                    WarningCallout("LSPosed 未激活，核心破解当前不会生效")
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(text = "恢复推荐默认", onClick = { st.saveCorePatch(CorePatchSettings()) })
                    TextButton(
                        text = "全部关闭",
                        onClick = {
                            st.saveCorePatch(
                                CorePatchSettings(
                                    downgrade = false, bypassMinSdk = false, bypassDigest = false,
                                    disableVerificationAgent = false, disableHyperosAdbInstallRestrictions = false,
                                ),
                            )
                        },
                    )
                }
            }
        }
        item {
            SettingGroup("常用功能（推荐保持开启）") {
                PreferenceSwitch("允许降级安装应用", "直接覆盖安装旧版本应用", cp.downgrade) { st.saveCorePatch(cp.copy(downgrade = it)) }
                PreferenceSwitch("禁用 APK 签名验证", "允许不同签名直接覆盖安装（不校验旧签名）", cp.bypassDigest) { st.saveCorePatch(cp.copy(bypassDigest = it)) }
                PreferenceSwitch("绕过最低 SDK 版本限制", "允许安装 minSdk 高于当前系统的 APK", cp.bypassMinSdk) { st.saveCorePatch(cp.copy(bypassMinSdk = it)) }
                PreferenceSwitch("禁用安装包验证代理", "跳过 Play Protect 等安装验证服务", cp.disableVerificationAgent) { st.saveCorePatch(cp.copy(disableVerificationAgent = it)) }
                PreferenceSwitch("禁用 HyperOS ADB 安装限制", "跳过 HyperOS 对 ADB / Shell 安装的拦截", cp.disableHyperosAdbInstallRestrictions) { st.saveCorePatch(cp.copy(disableHyperosAdbInstallRestrictions = it)) }
            }
        }
        item {
            SettingGroup("兼容性选项（按需开启）") {
                PreferenceSwitch("绕过 resources.arsc 对齐限制", "允许安装未 4 字节对齐的旧 APK", cp.bypassResourceArscRestrictions) { st.saveCorePatch(cp.copy(bypassResourceArscRestrictions = it)) }
                PreferenceSwitch("禁用 Android 开发者验证", "Android 15+ 跳过开发者身份校验", cp.disableDeveloperVerification) { st.saveCorePatch(cp.copy(disableDeveloperVerification = it)) }
                PreferenceSwitch("绕过设备安装黑名单", "绕过 Nothing Phone 等 OEM 黑名单", cp.bypassBlock) { st.saveCorePatch(cp.copy(bypassBlock = it)) }
            }
        }
        item {
            SettingGroup("⚠️ 高危签名选项（默认收纳 · 谨慎开启）") {
                PreferenceItem(
                    title = if (showDanger) "收起高危选项" else "展开高危选项（${cp.dangerActiveCount}/5 已开启）",
                    summary = "降低系统安全校验级别，非必要请勿开启",
                    endActions = { StatusPill("高风险", positive = false) },
                ) { showDanger = !showDanger }
                if (showDanger) {
                    HorizontalDivider()
                    WarningCallout(
                        "以下选项会放宽 APK 完整性与签名隔离保护，仅在明确知道用途时临时开启，用完建议关闭！",
                        tone = "bad",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    )
                    PreferenceSwitch("【高危】禁用软件包管理器签名验证", "允许安装被修改/未重签名的 APK", cp.bypassVerification) { st.saveCorePatch(cp.copy(bypassVerification = it)) }
                    PreferenceSwitch("【极高危】始终使用已装 APP 签名", "任意恶意安装包都可覆盖已装应用！", cp.usePreviousSignatures) { st.saveCorePatch(cp.copy(usePreviousSignatures = it)) }
                    PreferenceSwitch("【高危】禁用唯一签名匹配", "允许分包使用不同签名", cp.bypassExactSigMatch) { st.saveCorePatch(cp.copy(bypassExactSigMatch = it)) }
                    PreferenceSwitch("【高危】绕过共享用户签名验证", "允许不同签名共享同一 SharedUID", cp.bypassSharedUser) { st.saveCorePatch(cp.copy(bypassSharedUser = it)) }
                    PreferenceSwitch("【高危】允许系统应用使用隐藏 API", "放行非平台签名系统应用的隐藏 API", cp.allowHiddenApisForSystemApps) { st.saveCorePatch(cp.copy(allowHiddenApisForSystemApps = it)) }
                }
            }
        }
    }
}

// ---------------- 主题破解 ----------------
@Composable
fun ThemeCrackScreen(settings: AppSettings, xposedActive: Boolean) {
    val tc = settings.themeCrack
    val st = App.instance.settings
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("HyperOS 主题破解", style = MiuixTheme.textStyles.title4, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "免费应用付费主题、字体、大图标与桌面/负一屏小组件。修改子开关后建议强行停止对应应用。",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    StatusPill(if (tc.enabled) "已开启" else "已关闭", positive = tc.enabled, neutral = !tc.enabled)
                }
                if (!xposedActive) {
                    Spacer(Modifier.height(8.dp))
                    WarningCallout("Xposed 未激活，主题破解当前不会生效")
                }
            }
        }
        item {
            SettingGroup("总控与作用域模块") {
                PreferenceSwitch("启用主题破解", "总开关", tc.enabled) { st.saveThemeCrack(tc.copy(enabled = it)) }
                HorizontalDivider()
                PreferenceSwitch("主题商店（com.android.thememanager）", "已购买标记、折扣价归零、DRM 放行、付费小组件", tc.themeStore, enabled = tc.enabled) {
                    st.saveThemeCrack(tc.copy(themeStore = it))
                }
                PreferenceSwitch("大图标授权文件", "自动写入 .mra 授权文件免费应用大图标", tc.largeIconRights, enabled = tc.enabled && tc.themeStore) {
                    st.saveThemeCrack(tc.copy(largeIconRights = it))
                }
                PreferenceSwitch("负一屏 / 智能助理", "小组件已购买标记与直接添加下载", tc.personalAssistant, enabled = tc.enabled) {
                    st.saveThemeCrack(tc.copy(personalAssistant = it))
                }
                PreferenceSwitch("系统桌面（com.miui.home）", "付费小组件与自动下载", tc.launcher, enabled = tc.enabled) {
                    st.saveThemeCrack(tc.copy(launcher = it))
                }
                PreferenceSwitch("系统框架 DRM 放行（android）", "主题校验期间 DrmManager.isLegal 直接成功", tc.systemDrm, enabled = tc.enabled) {
                    st.saveThemeCrack(tc.copy(systemDrm = it))
                }
            }
        }
    }
}

// ---------------- Xposed 安装接管 ----------------
@Composable
fun TakeoverScreen(settings: AppSettings) {
    val st = App.instance.settings
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var installerLocked by remember { mutableStateOf(DefaultInstallerLock.isLocked(ctx)) }
    var showAddPkg by remember { mutableStateOf(false) }
    var showAddUid by remember { mutableStateOf(false) }

    MiuixInputDialog(
        show = showAddPkg,
        title = "添加禁止安装的包名",
        placeholder = "例如 com.example.adware",
        onDismiss = { showAddPkg = false },
        onConfirm = { pkg ->
            if (pkg.isNotBlank() && settings.blacklistPackages.none { it.packageName == pkg }) {
                st.update(syncXposed = true) {
                    it[strKey("managed_blacklist_packages_list")] = AppJson.encodeToString(settings.blacklistPackages + NamedPackage(pkg, pkg))
                }
            }
        },
    )
    MiuixInputDialog(
        show = showAddUid,
        title = "添加禁止安装的 SharedUID",
        placeholder = "例如 android.uid.system",
        onDismiss = { showAddUid = false },
        onConfirm = { uid ->
            if (uid.isNotBlank() && settings.blacklistSharedUids.none { it.uidValue == uid }) {
                st.update(syncXposed = true) {
                    it[strKey("managed_shared_user_id_blacklist")] = AppJson.encodeToString(settings.blacklistSharedUids + SharedUid(uid, uid))
                }
            }
        },
    )

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("接管策略") {
                PreferenceSwitch(
                    "接管系统默认安装器（ROOT）",
                    if (installerLocked) "已锁定为默认安装器" else "通过 ROOT IPackageManager 持久锁定，立即生效",
                    installerLocked,
                ) { v ->
                    scope.launch(Dispatchers.IO) {
                        val r = if (v) DefaultInstallerLock.lock(ctx) else DefaultInstallerLock.unlock(ctx)
                        val nowLocked = DefaultInstallerLock.isLocked(ctx)
                        st.update(syncXposed = true) { it[boolKey("xposed_force_default_installer")] = nowLocked }
                        withContext(Dispatchers.Main) {
                            installerLocked = nowLocked
                            Toast.makeText(
                                ctx,
                                if (v && nowLocked) "已接管系统安装器" else if (!v && !nowLocked) "已恢复系统默认安装器" else "操作失败：${r.stderr.ifBlank { r.stdout }.take(100)}",
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }
                PreferenceSwitch("自动批准安装会话", "静默批准配置中开启「自动批准」的作用域应用", settings.xposedAutoApproveSessions) { v ->
                    st.update(syncXposed = true) { it[boolKey("xposed_auto_approve_sessions")] = v }
                }
                PreferenceSwitch("手动标记模块已激活", "仅在使用非标准 Xposed 框架无法自动检测时开启", settings.userSetLsposedActive) { v ->
                    st.update { it[boolKey("is_lsposed_active")] = v }
                }
            }
        }
        item {
            SettingGroup("包名黑名单（${settings.blacklistPackages.size}）") {
                if (settings.blacklistPackages.isEmpty()) {
                    Text("暂无禁止安装的包名", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(16.dp))
                } else {
                    settings.blacklistPackages.forEach { item ->
                        PreferenceItem(item.packageName, "点击移除") {
                            st.update(syncXposed = true) {
                                it[strKey("managed_blacklist_packages_list")] = AppJson.encodeToString(settings.blacklistPackages - item)
                            }
                        }
                    }
                }
                HorizontalDivider()
                PreferenceItem("添加包名黑名单", "禁止安装指定包名的应用") { showAddPkg = true }
            }
        }
        item {
            SettingGroup("SharedUID 黑名单（${settings.blacklistSharedUids.size}）") {
                if (settings.blacklistSharedUids.isEmpty()) {
                    Text("暂无禁止安装的 SharedUID", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(16.dp))
                } else {
                    settings.blacklistSharedUids.forEach { item ->
                        PreferenceItem(item.uidValue, "点击移除") {
                            st.update(syncXposed = true) {
                                it[strKey("managed_shared_user_id_blacklist")] = AppJson.encodeToString(settings.blacklistSharedUids - item)
                            }
                        }
                    }
                }
                HorizontalDivider()
                PreferenceItem("添加 SharedUID 黑名单", "禁止安装声明指定 sharedUserId 的应用") { showAddUid = true }
            }
        }
    }
}

// ---------------- 高危功能收纳区（集中管理所有高风险开关与电源操作） ----------------
@Composable
fun DangerZoneScreen(settings: AppSettings) {
    val st = App.instance.settings
    val cp = settings.corePatch
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingReboot by remember { mutableStateOf<Pair<String?, String>?>(null) }

    fun executeReboot(mode: String?) {
        scope.launch(Dispatchers.IO) {
            val shell = AuthorizerManager.resolve(ctx, st, Authorizer.ROOT)
            val r = when (mode) {
                null -> shell?.let { PrivilegedInstaller(it).reboot(null) }
                "soft" -> shell?.let { PrivilegedInstaller(it).softReboot() }
                else -> shell?.let { PrivilegedInstaller(it).reboot(mode) }
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(ctx, if (r == null) "需要 ROOT 权限" else "已执行：${r.stdout}${r.stderr}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    MiuixConfirmDialog(
        show = pendingReboot != null,
        title = "确认${pendingReboot?.second ?: "重启"}？",
        message = "此操作需要 ROOT 权限并会立即重启设备或系统服务，未保存的数据可能会丢失。",
        confirmText = "立即执行",
        onDismiss = { pendingReboot = null },
        onConfirm = { pendingReboot?.let { executeReboot(it.first) } },
    )

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            WarningCallout(
                "⚠️ 警告：本页面集中收纳了所有可能影响系统安全性、数据完整性或触发设备重启的高危功能。不了解原理请勿开启！",
                tone = "bad",
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        item {
            SettingGroup("⚠️ 核心破解高危签名项") {
                PreferenceSwitch("【高危】禁用软件包管理器签名验证", "允许安装被篡改的 APK", cp.bypassVerification) { st.saveCorePatch(cp.copy(bypassVerification = it)) }
                PreferenceSwitch("【极高危】始终使用已装 APP 签名", "任意安装包都可覆盖已装应用", cp.usePreviousSignatures) { st.saveCorePatch(cp.copy(usePreviousSignatures = it)) }
                PreferenceSwitch("【高危】禁用唯一签名匹配", "允许分包使用不同签名", cp.bypassExactSigMatch) { st.saveCorePatch(cp.copy(bypassExactSigMatch = it)) }
                PreferenceSwitch("【高危】绕过共享用户签名验证", "允许不同签名共享 SharedUID", cp.bypassSharedUser) { st.saveCorePatch(cp.copy(bypassSharedUser = it)) }
                PreferenceSwitch("【高危】允许系统应用使用隐藏 API", "放行非平台签名系统应用隐藏 API", cp.allowHiddenApisForSystemApps) { st.saveCorePatch(cp.copy(allowHiddenApisForSystemApps = it)) }
            }
        }
        item {
            SettingGroup("⚠️ 实验性与系统修改") {
                PreferenceSwitch("【高危】启用 Root 模块刷写", "直接刷入 Magisk / KernelSU / APatch ZIP 模块", settings.enableModuleFlash) { v ->
                    st.update { it[boolKey("enable_module_flash")] = v }
                }
                PreferenceDropdown(
                    title = "Root 实现方式",
                    items = RootImplementation.entries,
                    selected = settings.rootImplementation,
                    label = { it.name },
                ) { v -> st.update { it[strKey("lab_root_implementation")] = v.name } }
                PreferenceDropdown(
                    title = "HTTP 安全策略",
                    items = HttpProfile.entries,
                    selected = settings.httpProfile,
                    label = {
                        when (it) {
                            HttpProfile.ALLOW_ALL -> "允许所有（不安全）"
                            HttpProfile.ALLOW_LOCAL -> "允许本地明文"
                            else -> "仅允许 HTTPS"
                        }
                    },
                ) { v -> st.update { it[strKey("lab_http_profile")] = v.name } }
                PreferenceSwitch("【谨慎】隐藏桌面图标", "隐藏后仅可通过拨号 *#*#46789#*#* 或快捷磁贴打开", !settings.showLauncherIcon) { v ->
                    st.toggleLauncherIcon(!v)
                    setLauncherAlias(!v)
                }
            }
        }
        item {
            SettingGroup("⚠️ 电源与底层重启（需 ROOT）") {
                PreferenceItem("重启设备", "标准系统重启") { pendingReboot = null to "重启设备" }
                HorizontalDivider()
                PreferenceItem("软重启", "直接结束 system_server") { pendingReboot = "soft" to "软重启" }
                HorizontalDivider()
                PreferenceItem("重启到 Recovery") { pendingReboot = "recovery" to "重启到 Recovery" }
                HorizontalDivider()
                PreferenceItem("重启到 Bootloader") { pendingReboot = "bootloader" to "重启到 Bootloader" }
                HorizontalDivider()
                PreferenceItem("重启到 9008 (EDL)", "高通深度刷机模式，慎用") { pendingReboot = "edl" to "重启到 9008 (EDL)" }
            }
        }
    }
}

fun setLauncherAlias(show: Boolean) {
    runCatching {
        val ctx = App.instance
        val alias = ComponentName(ctx, "com.hyperkit.module.ui.LauncherAlias")
        ctx.packageManager.setComponentEnabledSetting(
            alias,
            if (show) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
    }
}

// ---------------- 外观与主题 ----------------
@Composable
fun ThemeScreen(settings: AppSettings) {
    val st = App.instance.settings
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("主题风格") {
                PreferenceDropdown(
                    title = "深浅模式",
                    items = ThemeMode.entries,
                    selected = settings.themeMode,
                    label = {
                        when (it) {
                            ThemeMode.LIGHT -> "浅色模式"
                            ThemeMode.DARK -> "深色模式"
                            else -> "跟随系统"
                        }
                    },
                ) { v -> st.update { it[strKey("theme_mode")] = v.name } }
                PreferenceSwitch("动态取色（Monet）", "Android 12+ 基于壁纸自动生成配色", settings.themeUseDynamicColor) { v ->
                    st.update { it[boolKey("theme_use_dynamic_color")] = v }
                }
                PreferenceSwitch("启用模糊效果", null, settings.uiUseBlur) { v ->
                    st.update { it[boolKey("ui_use_blur")] = v }
                }
            }
        }
        item {
            SettingGroup("强调色（关闭动态取色时生效）") {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    listOf(0xFF3482FF, 0xFF6750A4, 0xFFD32F2F, 0xFF2E7D32, 0xFFEF6C00, 0xFF00897B, 0xFF546E7A).forEach { c ->
                        val selected = settings.themeSeedColor == c.toInt()
                        Box(
                            Modifier
                                .height(34.dp)
                                .width(34.dp)
                                .background(Color(c), CircleShape)
                                .border(if (selected) 3.dp else 0.dp, MiuixTheme.colorScheme.onSurface, CircleShape)
                                .clickable { st.update { it[intKey("theme_seed_color")] = c.toInt() } },
                        )
                    }
                }
            }
        }
    }
}

// ---------------- 操作记录 ----------------
@Composable
fun HistoryScreen(settings: AppSettings) {
    val history by App.instance.settings.history.collectAsState(initial = App.instance.settings.snapshotHistory())
    val scope = rememberCoroutineScope()
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }
    var filterTab by remember { mutableStateOf(0) }
    var showClearConfirm by remember { mutableStateOf(false) }

    MiuixConfirmDialog(
        show = showClearConfirm,
        title = "清空全部操作记录？",
        message = "此操作不可撤销。",
        confirmText = "清空",
        onDismiss = { showClearConfirm = false },
        onConfirm = { scope.launch { App.instance.settings.saveHistory(emptyList()) } },
    )

    val filtered = remember(history, filterTab) {
        when (filterTab) {
            1 -> history.filter { it.operationType == "install" }
            2 -> history.filter { it.operationType == "uninstall" }
            3 -> history.filter { it.status != "success" }
            else -> history
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(12.dp)) {
        item {
            Card(Modifier.fillMaxWidth()) {
                Column {
                    PreferenceSwitch("启用历史记录", null, settings.historyEnabled) { v ->
                        App.instance.settings.update { it[boolKey("operation_history_enabled")] = v }
                    }
                    if (history.isNotEmpty()) {
                        HorizontalDivider()
                        PreferenceItem("清空记录", "当前共 ${history.size} 条") { showClearConfirm = true }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            TabRow(
                tabs = listOf("全部", "安装", "卸载", "失败"),
                selectedTabIndex = filterTab,
                onTabSelected = { filterTab = it },
            )
            Spacer(Modifier.height(8.dp))
        }
        if (filtered.isEmpty()) {
            item {
                Text(
                    "暂无匹配记录",
                    style = MiuixTheme.textStyles.footnote1,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
        items(filtered, key = { it.id }) { h ->
            Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            "${if (h.operationType == "install") "安装" else "卸载"} · ${h.appLabel ?: h.packageName}",
                            style = MiuixTheme.textStyles.body1,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.weight(1f),
                        )
                        StatusPill(if (h.status == "success") "成功" else "失败", positive = h.status == "success")
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(
                        "${fmt.format(Date(h.timestamp))} · ${h.packageName} · ${h.authorizer}",
                        style = MiuixTheme.textStyles.footnote2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                    if (h.oldVersionName != null || h.newVersionName != null) {
                        Text("${h.oldVersionName ?: "—"} → ${h.newVersionName ?: "—"}", style = MiuixTheme.textStyles.footnote1)
                    }
                    h.errorSummary?.let { Text(it, color = MiuixTheme.colorScheme.error, style = MiuixTheme.textStyles.footnote1) }
                }
            }
        }
    }
}

// ---------------- 备份与还原 ----------------
@Composable
fun BackupScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf("") }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val backup = App.instance.settings.exportBackup()
                context.contentResolver.openOutputStream(uri)?.use { it.write(AppJson.encodeToString(backup).toByteArray()) }
                status = "备份已成功导出（含核心破解、主题破解与安装器配置）"
            } catch (e: Exception) {
                status = "导出失败：${e.message}"
            }
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            try {
                val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: error("文件为空")
                val backup = AppJson.decodeFromString<BackupEnvelope>(text)
                val err = SettingsStore.validateBackup(backup)
                if (err != null) {
                    status = "备份无效：$err"
                    return@launch
                }
                val ignored = App.instance.settings.importBackup(backup)
                status = "还原成功" + if (ignored > 0) "（已忽略 $ignored 项不兼容键）" else ""
            } catch (e: Exception) {
                status = "还原失败：${e.message}"
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("JSON 备份") {
                PreferenceItem("导出全部设置", "导出配置文件、核心破解、主题破解、黑名单与历史") {
                    runCatching { exportLauncher.launch("hyperkit-backup.json") }
                        .onFailure { status = "无法打开系统文件选择器：${it.message}" }
                }
                HorizontalDivider()
                PreferenceItem("从备份文件还原", "导入 JSON 备份并同步至 Xposed 配置") {
                    runCatching { importLauncher.launch(arrayOf("application/json", "*/*")) }
                        .onFailure { status = "无法打开系统文件选择器：${it.message}" }
                }
            }
        }
        if (status.isNotBlank()) {
            item { WarningCallout(status, tone = if (status.contains("失败") || status.contains("无效")) "bad" else "good", modifier = Modifier.padding(horizontal = 12.dp)) }
        }
    }
}

// ---------------- 关于 ----------------
data class Credit(val name: String, val author: String, val url: String, val license: String, val role: String)

val credits = listOf(
    Credit("InstallerX Revived", "wxxsfxyzm", "https://github.com/wxxsfxyzm/InstallerX-Revived", "GPL-3.0", "安装器功能参考：安装模式、配置文件、作用域、签名比对、特权安装"),
    Credit("InstallerX", "iamr0s", "https://github.com/iamr0s/InstallerX", "GPL-3.0", "原始安装器项目；Dhizuku-API 来源"),
    Credit("CorePatch N（核心破解）", "LSPosed", "https://github.com/LSPosed/CorePatch", "GPL-2.0", "核心破解逻辑：降级 / 签名 / SDK / 共享用户等 13 项绕过"),
    Credit("HyperOS 主题破解", "社区模块", "https://github.com/LSPosed/LSPosed.github.io", "—", "主题 / 字体 / 大图标 / 小组件破解逻辑参考"),
    Credit("Miuix", "compose-miuix-ui", "https://github.com/compose-miuix-ui/miuix", "Apache-2.0", "全套 HyperOS 风格 Compose UI 组件库"),
    Credit("Shizuku", "RikkaApps", "https://github.com/RikkaApps/Shizuku", "Apache-2.0", "Shizuku UserService 特权执行"),
    Credit("Dhizuku", "iamr0s", "https://github.com/iamr0s/Dhizuku", "Apache-2.0", "设备所有者身份执行与默认安装器锁定"),
    Credit("KernelSU", "tiann", "https://github.com/tiann/KernelSU", "GPL-3.0", "ksud 模块刷写命令"),
    Credit("LSPosed / Xposed API", "LSPosed / rovo89", "https://github.com/LSPosed/LSPosed", "GPL-3.0", "Xposed 框架与 API"),
)

@Composable
fun AboutScreen() {
    val context = LocalContext.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text("HyperKit", style = MiuixTheme.textStyles.title1, fontWeight = FontWeight.Bold)
                    StatusPill("v${BuildConfig.VERSION_NAME}", positive = true)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    "三合一 LSPosed 工具套件：核心破解 N + HyperOS 主题破解 + InstallerX 风格安装器，全界面基于 Miuix 重构。",
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Spacer(Modifier.height(10.dp))
                TextButton(
                    text = "GitHub 仓库：yunyu614/HyperKit",
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/yunyu614/HyperKit")))
                        }
                    },
                )
            }
        }
        item { SmallTitle(text = "开源致谢") }
        items(credits) { c ->
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
                Column(Modifier.padding(14.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(c.name, style = MiuixTheme.textStyles.body1, fontWeight = FontWeight.SemiBold)
                        Text(c.license, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    }
                    Text("作者：${c.author}", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(Modifier.height(2.dp))
                    Text(c.role, style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(Modifier.height(4.dp))
                    TextButton(
                        text = c.url,
                        onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(c.url))) } },
                    )
                }
            }
        }
        item {
            Text(
                "以 GNU GPL v3 协议开源，仅供学习与研究使用。",
                style = MiuixTheme.textStyles.footnote2,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 14.dp),
            )
        }
    }
}
