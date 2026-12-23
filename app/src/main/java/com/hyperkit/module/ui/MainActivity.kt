package com.hyperkit.module.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.datastore.preferences.core.booleanPreferencesKey
import com.hyperkit.module.App
import com.hyperkit.module.BuildConfig
import com.hyperkit.module.data.AppSettings
import com.hyperkit.module.data.Authorizer
import com.hyperkit.module.install.InstallerActivity
import com.hyperkit.module.install.UninstallerActivity
import com.hyperkit.module.privileged.AuthorizerManager
import com.hyperkit.module.privileged.DefaultInstallerLock
import com.hyperkit.module.ui.components.HyperIcons
import com.hyperkit.module.ui.components.PreferenceItem
import com.hyperkit.module.ui.components.PreferenceSwitch
import com.hyperkit.module.ui.components.SectionCard
import com.hyperkit.module.ui.components.SettingGroup
import com.hyperkit.module.ui.components.StatusPill
import com.hyperkit.module.ui.components.WarningCallout
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 模块激活状态检测（由 XposedInit Hook isHookedByXposed 返回 true） */
object ModuleStatus {
    @JvmStatic
    fun isHookedByXposed(): Boolean = false

    fun isActive(userOverride: Boolean = false): Boolean {
        if (isHookedByXposed() || userOverride) return true
        return try {
            Class.forName("de.robv.android.xposed.XposedBridge", false, ModuleStatus::class.java.classLoader)
            true
        } catch (_: Throwable) {
            false
        }
    }
}

enum class SubScreen(val title: String) {
    COREPATCH("核心破解"),
    THEMECRACK("主题破解"),
    TAKEOVER("安装接管与黑名单"),
    PRIVILEGE("授权与特权"),
    PROFILES("配置文件"),
    PROFILE_EDIT("编辑配置"),
    INSTALLER("安装器偏好"),
    UNINSTALLER("卸载器偏好"),
    DIALOG("弹窗与显示"),
    DANGER("高危功能区"),
    THEME("外观与主题"),
    HISTORY("安装记录"),
    BACKUP("备份与还原"),
    ABOUT("关于 HyperKit"),
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val settings by App.instance.settings.settings.collectAsState(initial = App.instance.settings.snapshot())
            HyperKitTheme(settings) {
                MainShell(settings)
            }
        }
    }
}

@Composable
fun MainShell(settings: AppSettings) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val subStack = remember { mutableStateListOf<SubScreen>() }
    val currentSub = subStack.lastOrNull()
    val xposedActive = remember(settings.userSetLsposedActive) { ModuleStatus.isActive(settings.userSetLsposedActive) }
    val rootReady = remember { AuthorizerManager.isRootAvailable() }

    BackHandler(enabled = subStack.isNotEmpty()) {
        subStack.removeAt(subStack.lastIndex)
    }

    val tabTitles = listOf("HyperKit", "进阶", "设置")
    val scrollBehavior = MiuixScrollBehavior()

    Scaffold(
        topBar = {
            if (currentSub == null) {
                TopAppBar(
                    title = tabTitles[selectedTab],
                    scrollBehavior = scrollBehavior,
                )
            } else {
                SmallTopAppBar(
                    title = currentSub.title,
                    navigationIcon = {
                        IconButton(onClick = { if (subStack.isNotEmpty()) subStack.removeAt(subStack.lastIndex) }) {
                            Icon(
                                imageVector = HyperIcons.Back,
                                contentDescription = "返回",
                                tint = MiuixTheme.colorScheme.onBackground,
                            )
                        }
                    },
                )
            }
        },
        bottomBar = {
            if (currentSub == null) {
                NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = HyperIcons.Dashboard,
                        label = "首页",
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = HyperIcons.Modules,
                        label = "进阶",
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = HyperIcons.Settings,
                        label = "设置",
                    )
                }
            }
        },
    ) { padding ->
        val contentModifier = if (currentSub == null) {
            Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection).padding(padding)
        } else {
            Modifier.fillMaxSize().padding(PaddingValues(top = padding.calculateTopPadding()))
        }
        Box(contentModifier) {
            if (currentSub == null) {
                when (selectedTab) {
                    0 -> HomeTab(settings, xposedActive, rootReady) { subStack.add(it) }
                    1 -> AdvancedTab(settings) { subStack.add(it) }
                    2 -> SettingsTab(settings) { subStack.add(it) }
                }
            } else {
                when (currentSub) {
                    SubScreen.COREPATCH -> CorePatchScreen(settings, xposedActive)
                    SubScreen.THEMECRACK -> ThemeCrackScreen(settings, xposedActive)
                    SubScreen.TAKEOVER -> TakeoverScreen(settings)
                    SubScreen.PRIVILEGE -> PrivilegeScreen(settings)
                    SubScreen.PROFILES -> ProfilesScreen { subStack.add(SubScreen.PROFILE_EDIT) }
                    SubScreen.PROFILE_EDIT -> ProfileEditScreen(settings) {
                        if (subStack.isNotEmpty()) subStack.removeAt(subStack.lastIndex)
                    }
                    SubScreen.INSTALLER -> InstallerSettingsScreen(settings)
                    SubScreen.UNINSTALLER -> UninstallerSettingsScreen(settings)
                    SubScreen.DIALOG -> DialogSettingsScreen(settings)
                    SubScreen.DANGER -> DangerZoneScreen(settings)
                    SubScreen.THEME -> ThemeScreen(settings)
                    SubScreen.HISTORY -> HistoryScreen(settings)
                    SubScreen.BACKUP -> BackupScreen()
                    SubScreen.ABOUT -> AboutScreen()
                }
            }
        }
    }
}

fun authorizerLabel(a: Authorizer): String = when (a) {
    Authorizer.NONE -> "无特权"
    Authorizer.ROOT -> "ROOT"
    Authorizer.SHIZUKU -> "Shizuku"
    Authorizer.DHIZUKU -> "Dhizuku"
    Authorizer.CUSTOMIZE -> "自定义"
    Authorizer.GLOBAL -> "跟随全局"
}

// ==================== Tab 0：极简首页（新人开箱即用） ====================
@Composable
private fun HomeTab(
    settings: AppSettings,
    xposedActive: Boolean,
    rootReady: Boolean,
    navigate: (SubScreen) -> Unit,
) {
    val context = LocalContext.current
    val st = App.instance.settings
    val scope = rememberCoroutineScope()
    var installerLocked by remember { mutableStateOf(DefaultInstallerLock.isLocked(context)) }
    val allReady = xposedActive && rootReady

    val apkPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNullOrEmpty()) return@rememberLauncherForActivityResult
        val intent = Intent(context, InstallerActivity::class.java).apply {
            action = Intent.ACTION_SEND_MULTIPLE
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        // 1. 环境状态与必要条件提醒（LSPosed + ROOT）
        item {
            SectionCard {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            if (allReady) "HyperKit 已就绪" else "请先完成运行环境配置",
                            style = MiuixTheme.textStyles.title3,
                            fontWeight = FontWeight.Bold,
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            "本工具需搭配 LSPosed 框架与 ROOT 权限使用",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    StatusPill(if (allReady) "正常" else "需配置", positive = allReady)
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(if (xposedActive) "LSPosed 已激活" else "LSPosed 未激活", positive = xposedActive)
                    StatusPill(if (rootReady) "ROOT 已就绪" else "未检测到 ROOT", positive = rootReady)
                }
                if (!allReady) {
                    Spacer(Modifier.height(10.dp))
                    WarningCallout(
                        "新手配置 3 步：\n" +
                            "1. 在 LSPosed 中启用 HyperKit，并保持默认推荐作用域（含系统框架与系统安装器）\n" +
                            "2. 在 Magisk / KernelSU / APatch 中授予 HyperKit 的 ROOT 权限\n" +
                            "3. 重启手机后，三大核心功能即自动生效",
                    )
                }
            }
        }

        // 2. 三大核心功能（安装后默认全开，一屏直达）
        item {
            SettingGroup("核心功能（默认已启用常用项）") {
                PreferenceSwitch(
                    title = "接管系统安装器",
                    summary = if (installerLocked) "已锁定为默认安装器（点击安装包即由 HyperKit 接管）" else "需 ROOT 权限，开启后立即生效（无需重启）",
                    checked = installerLocked,
                ) { v ->
                    scope.launch(Dispatchers.IO) {
                        val r = if (v) DefaultInstallerLock.lock(context) else DefaultInstallerLock.unlock(context)
                        val nowLocked = DefaultInstallerLock.isLocked(context)
                        st.update(syncXposed = true) { it[booleanPreferencesKey("xposed_force_default_installer")] = nowLocked }
                        withContext(Dispatchers.Main) {
                            installerLocked = nowLocked
                            val msg = when {
                                v && nowLocked -> "已接管系统安装器，立即生效！"
                                !v && !nowLocked -> "已恢复系统默认安装器"
                                else -> "操作失败：${r.stderr.ifBlank { r.stdout }.take(120)}"
                            }
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                HorizontalDivider()
                PreferenceSwitch(
                    title = "HyperOS 主题破解",
                    summary = "免费应用付费主题、字体、大图标与桌面小组件",
                    checked = settings.themeCrack.enabled,
                ) { v ->
                    st.saveThemeCrack(settings.themeCrack.copy(enabled = v))
                }
                HorizontalDivider()
                PreferenceItem(
                    title = "核心破解（CorePatch）",
                    summary = "已启用 ${settings.corePatch.activeCount} 项（默认已开降级 / 签名覆盖 / HyperOS ADB）",
                    endActions = { StatusPill("${settings.corePatch.activeCount} 项", positive = settings.corePatch.activeCount > 0) },
                    onClick = { navigate(SubScreen.COREPATCH) },
                )
            }
        }

        // 3. 快捷操作
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { apkPicker.launch(arrayOf("*/*")) },
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) { Text("选择 APK 安装", color = MiuixTheme.colorScheme.onPrimary) }
                TextButton(
                    text = "卸载应用",
                    onClick = { context.startActivity(Intent(context, UninstallerActivity::class.java)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 4. 细分入口（不杂乱，按需点进）
        item {
            SettingGroup("详细设置") {
                PreferenceItem("主题破解子项", "主题商店、大图标、负一屏、桌面、系统 DRM") { navigate(SubScreen.THEMECRACK) }
                HorizontalDivider()
                PreferenceItem("安装接管与黑名单", "自动批准会话、包名 / SharedUID 拦截") { navigate(SubScreen.TAKEOVER) }
                HorizontalDivider()
                PreferenceItem("查看安装与卸载记录", "支持按类型筛选") { navigate(SubScreen.HISTORY) }
            }
        }
    }
}

// ==================== Tab 1：进阶与高危功能区 ====================
@Composable
private fun AdvancedTab(settings: AppSettings, navigate: (SubScreen) -> Unit) {
    val profiles by App.instance.settings.profiles.collectAsState(initial = App.instance.settings.snapshotProfiles())
    val dangerCount = settings.corePatch.dangerActiveCount + if (settings.enableModuleFlash) 1 else 0

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("安装器进阶") {
                PreferenceItem("授权与特权", "当前：${authorizerLabel(settings.authorizer)}（自动回退已${if (settings.tryMultipleAuthorizers) "开启" else "关闭"}）") {
                    navigate(SubScreen.PRIVILEGE)
                }
                HorizontalDivider()
                PreferenceItem("配置文件与作用域", "共 ${profiles.size} 个配置，按发起应用自动切换") {
                    navigate(SubScreen.PROFILES)
                }
                HorizontalDivider()
                PreferenceItem("安装器偏好", "签名比对、Xposed 检测、生物认证、默认锁定") { navigate(SubScreen.INSTALLER) }
                HorizontalDivider()
                PreferenceItem("弹窗与显示", "版本对比、展开选项、静默/后台安装") { navigate(SubScreen.DIALOG) }
                HorizontalDivider()
                PreferenceItem("卸载器偏好", "保留数据、所有用户、系统应用") { navigate(SubScreen.UNINSTALLER) }
            }
        }

        // 高危功能独立收纳入口（特殊红色/橙色标注）
        item {
            SettingGroup("⚠️ 高危功能区（新手慎入）") {
                WarningCallout(
                    "以下收纳了可能降低系统安全性或触发重启的高危开关，普通用户保持默认即可，切勿随意开启。",
                    tone = "bad",
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                )
                PreferenceItem(
                    title = "进入高危功能收纳区",
                    summary = "核心破解高危签名项、Root 模块刷写、隐藏图标、重启菜单",
                    endActions = {
                        StatusPill(
                            text = if (dangerCount > 0) "已开 $dangerCount 项" else "高风险",
                            positive = false,
                        )
                    },
                    onClick = { navigate(SubScreen.DANGER) },
                )
            }
        }
    }
}

// ==================== Tab 2：设置 ====================
@Composable
private fun SettingsTab(settings: AppSettings, navigate: (SubScreen) -> Unit) {
    val context = LocalContext.current
    var showScopes by remember { mutableStateOf(false) }
    val scopes = listOf(
        "android" to "系统框架（必选：核心破解、DRM 放行、会话增强）",
        "com.android.thememanager" to "主题壁纸（主题、字体、大图标）",
        "com.miui.personalassistant" to "智能助理 / 负一屏（小组件）",
        "com.miui.home" to "系统桌面（小组件自动下载）",
    )

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("通用") {
                PreferenceItem("外观与主题", "深浅模式、Monet 动态取色、主题强调色") { navigate(SubScreen.THEME) }
                HorizontalDivider()
                PreferenceItem("备份与还原", "导出或导入全部 JSON 设置与历史") { navigate(SubScreen.BACKUP) }
                HorizontalDivider()
                PreferenceItem("关于 HyperKit", "v${BuildConfig.VERSION_NAME} · GitHub 仓库与致谢") { navigate(SubScreen.ABOUT) }
            }
        }
        item {
            SettingGroup("LSPosed 推荐作用域") {
                PreferenceItem(
                    title = if (showScopes) "收起推荐作用域列表" else "查看推荐作用域（共 ${scopes.size} 项）",
                    summary = "在 LSPosed 勾选以下作用域后重启即可生效",
                ) { showScopes = !showScopes }
                if (showScopes) {
                    HorizontalDivider()
                    scopes.forEachIndexed { idx, (pkg, desc) ->
                        PreferenceItem(pkg, desc) {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("scope", pkg))
                            Toast.makeText(context, "已复制 $pkg", Toast.LENGTH_SHORT).show()
                        }
                        if (idx < scopes.lastIndex) HorizontalDivider()
                    }
                }
            }
        }
    }
}
