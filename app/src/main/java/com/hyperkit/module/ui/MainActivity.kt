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
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hyperkit.module.App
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
import com.hyperkit.module.ui.components.StatMetricCard
import com.hyperkit.module.ui.components.StatusPill
import com.hyperkit.module.ui.components.WarningCallout
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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
    INSTALLER("安装器设置"),
    UNINSTALLER("卸载器设置"),
    DIALOG("对话框设置"),
    PRIVILEGE("特权方式"),
    PROFILES("配置文件"),
    PROFILE_EDIT("编辑配置"),
    COREPATCH("核心破解"),
    THEMECRACK("主题破解"),
    TAKEOVER("安装接管"),
    LAB("实验室"),
    THEME("外观与主题"),
    HISTORY("操作记录"),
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

    BackHandler(enabled = subStack.isNotEmpty()) {
        subStack.removeAt(subStack.lastIndex)
    }

    val tabTitles = listOf("HyperKit", "模块", "安装器", "设置")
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
                        label = "概览",
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = HyperIcons.Modules,
                        label = "模块",
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = HyperIcons.Installer,
                        label = "安装器",
                    )
                    NavigationBarItem(
                        selected = selectedTab == 3,
                        onClick = { selectedTab = 3 },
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
                    0 -> DashboardTab(settings, xposedActive) { subStack.add(it) }
                    1 -> ModulesTab(settings, xposedActive) { subStack.add(it) }
                    2 -> InstallerTab(settings) { subStack.add(it) }
                    3 -> SettingsTab(settings) { subStack.add(it) }
                }
            } else {
                when (currentSub) {
                    SubScreen.INSTALLER -> InstallerSettingsScreen(settings)
                    SubScreen.UNINSTALLER -> UninstallerSettingsScreen(settings)
                    SubScreen.DIALOG -> DialogSettingsScreen(settings)
                    SubScreen.PRIVILEGE -> PrivilegeScreen(settings)
                    SubScreen.PROFILES -> ProfilesScreen { subStack.add(SubScreen.PROFILE_EDIT) }
                    SubScreen.PROFILE_EDIT -> ProfileEditScreen(settings) {
                        if (subStack.isNotEmpty()) subStack.removeAt(subStack.lastIndex)
                    }
                    SubScreen.COREPATCH -> CorePatchScreen(settings, xposedActive)
                    SubScreen.THEMECRACK -> ThemeCrackScreen(settings, xposedActive)
                    SubScreen.TAKEOVER -> TakeoverScreen(settings)
                    SubScreen.LAB -> LabScreen(settings)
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

// ==================== Tab 0：概览 ====================
@Composable
private fun DashboardTab(settings: AppSettings, xposedActive: Boolean, navigate: (SubScreen) -> Unit) {
    val context = LocalContext.current
    val st = App.instance.settings
    val authorizers = remember { AuthorizerManager.availableAuthorizers(context) }
    val locked = remember { DefaultInstallerLock.isLocked(context) }
    val history by st.history.collectAsState(initial = st.snapshotHistory())
    val fmt = remember { SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()) }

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
        // 顶部状态英雄卡片
        item {
            SectionCard {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Column {
                        Text("运行状态", style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(2.dp))
                        Text(
                            if (xposedActive) "LSPosed 模块已激活 · 全部能力就绪" else "未检测到 Xposed · 仅安装器功能可用",
                            style = MiuixTheme.textStyles.footnote1,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    StatusPill(if (xposedActive) "已激活" else "未激活", positive = xposedActive)
                }
                Spacer(Modifier.height(12.dp))
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("默认授权：${authorizerLabel(settings.authorizer)}", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Text(
                        "接管：" + when {
                            locked -> "Dhizuku 锁定"
                            settings.xposedForceDefaultInstaller && xposedActive -> "Xposed 接管"
                            else -> "未接管"
                        },
                        style = MiuixTheme.textStyles.footnote1,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    )
                }
            }
        }

        if (!xposedActive) {
            item {
                WarningCallout(
                    "核心破解、主题破解与安装接管需在 LSPosed 中勾选 HyperKit 与推荐作用域后重启生效。",
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }

        // 三宫格指标卡
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatMetricCard(
                    title = "核心破解",
                    value = "${settings.corePatch.activeCount}/13",
                    subtitle = "已启用规则",
                    modifier = Modifier.weight(1f),
                    onClick = { navigate(SubScreen.COREPATCH) },
                )
                StatMetricCard(
                    title = "主题破解",
                    value = if (settings.themeCrack.enabled) "${settings.themeCrack.activeSubCount}/5" else "已关闭",
                    subtitle = if (settings.themeCrack.enabled) "已开启子项" else "点击启用",
                    modifier = Modifier.weight(1f),
                    onClick = { navigate(SubScreen.THEMECRACK) },
                )
                StatMetricCard(
                    title = "可用特权",
                    value = "${authorizers.size}",
                    subtitle = if (authorizers.isEmpty()) "无特权" else authorizers.joinToString("/") { authorizerLabel(it) },
                    modifier = Modifier.weight(1f),
                    onClick = { navigate(SubScreen.PRIVILEGE) },
                )
            }
        }

        // 快捷操作按钮
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Button(
                    onClick = { apkPicker.launch(arrayOf("*/*")) },
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) { Text("安装 APK / 分包", color = MiuixTheme.colorScheme.onPrimary) }
                TextButton(
                    text = "卸载应用",
                    onClick = { context.startActivity(Intent(context, UninstallerActivity::class.java)) },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        // 常用快捷开关
        item {
            SettingGroup("快捷开关") {
                PreferenceSwitch("HyperOS 主题破解", "免费主题、字体、大图标与小组件", settings.themeCrack.enabled) {
                    st.saveThemeCrack(settings.themeCrack.copy(enabled = it))
                }
                HorizontalDivider()
                PreferenceSwitch("允许降级安装", "CorePatch · 直接覆盖安装旧版本", settings.corePatch.downgrade) {
                    st.saveCorePatch(settings.corePatch.copy(downgrade = it))
                }
                HorizontalDivider()
                PreferenceSwitch("禁用 APK 签名验证", "CorePatch · 允许不同签名覆盖安装", settings.corePatch.bypassDigest) {
                    st.saveCorePatch(settings.corePatch.copy(bypassDigest = it))
                }
                HorizontalDivider()
                PreferenceSwitch("Xposed 强制默认安装器", "拦截系统安装请求交由 HyperKit 处理", settings.xposedForceDefaultInstaller) { v ->
                    st.update(syncXposed = true) { p -> p[androidx.datastore.preferences.core.booleanPreferencesKey("xposed_force_default_installer")] = v }
                }
            }
        }

        // 最近操作记录预览
        if (history.isNotEmpty()) {
            item {
                Row(
                    Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = 8.dp, bottom = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("最近记录", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onBackgroundVariant)
                    TextButton(text = "查看全部", onClick = { navigate(SubScreen.HISTORY) })
                }
            }
            items(history.take(3), key = { it.id }) { h ->
                Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 3.dp)) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                "${if (h.operationType == "install") "安装" else "卸载"} · ${h.appLabel ?: h.packageName}",
                                style = MiuixTheme.textStyles.body2,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                "${fmt.format(Date(h.timestamp))} · ${h.authorizer}",
                                style = MiuixTheme.textStyles.footnote2,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        StatusPill(if (h.status == "success") "成功" else "失败", positive = h.status == "success")
                    }
                }
            }
        }
    }
}

// ==================== Tab 1：Xposed 模块 ====================
@Composable
private fun ModulesTab(settings: AppSettings, xposedActive: Boolean, navigate: (SubScreen) -> Unit) {
    val context = LocalContext.current
    val scopes = listOf(
        "android" to "系统框架（核心破解、DRM 放行、安装接管）",
        "com.android.thememanager" to "主题壁纸（付费主题、字体、大图标）",
        "com.miui.personalassistant" to "智能助理 / 负一屏（小组件免费）",
        "com.miui.home" to "系统桌面（小组件自动下载）",
    )
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("核心能力") {
                PreferenceItem(
                    title = "核心破解（CorePatch N）",
                    summary = "已开启 ${settings.corePatch.activeCount} / 13 项 · 签名、降级、SDK、共享用户、HyperOS ADB",
                    endActions = { StatusPill("${settings.corePatch.activeCount} 项", positive = settings.corePatch.activeCount > 0, neutral = settings.corePatch.activeCount == 0) },
                    onClick = { navigate(SubScreen.COREPATCH) },
                )
                HorizontalDivider()
                PreferenceItem(
                    title = "HyperOS 主题破解",
                    summary = "主题商店、大图标授权、负一屏、桌面与系统 DRM 放行",
                    endActions = { StatusPill(if (settings.themeCrack.enabled) "已开启" else "已关闭", positive = settings.themeCrack.enabled, neutral = !settings.themeCrack.enabled) },
                    onClick = { navigate(SubScreen.THEMECRACK) },
                )
                HorizontalDivider()
                PreferenceItem(
                    title = "安装接管与黑名单",
                    summary = "强制默认安装器、自动批准会话、包名/SharedUID 拦截（${settings.blacklistPackages.size + settings.blacklistSharedUids.size} 条）",
                    onClick = { navigate(SubScreen.TAKEOVER) },
                )
            }
        }
        item {
            SettingGroup("推荐 LSPosed 作用域（点击复制包名）") {
                scopes.forEachIndexed { idx, (pkg, desc) ->
                    PreferenceItem(title = pkg, summary = desc) {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("scope", pkg))
                        Toast.makeText(context, "已复制 $pkg", Toast.LENGTH_SHORT).show()
                    }
                    if (idx < scopes.lastIndex) HorizontalDivider()
                }
            }
        }
        if (!xposedActive) {
            item {
                WarningCallout(
                    "当前未检测到 Xposed 环境。如使用第三方框架，可在「安装接管」中手动标记为已激活。",
                    modifier = Modifier.padding(horizontal = 12.dp),
                )
            }
        }
    }
}

// ==================== Tab 2：安装器 ====================
@Composable
private fun InstallerTab(settings: AppSettings, navigate: (SubScreen) -> Unit) {
    val profiles by App.instance.settings.profiles.collectAsState(initial = App.instance.settings.snapshotProfiles())
    val history by App.instance.settings.history.collectAsState(initial = App.instance.settings.snapshotHistory())
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("授权与配置") {
                PreferenceItem(
                    title = "特权方式",
                    summary = "当前：${authorizerLabel(settings.authorizer)} · ROOT / Shizuku / Dhizuku / 智能回退",
                    onClick = { navigate(SubScreen.PRIVILEGE) },
                )
                HorizontalDivider()
                PreferenceItem(
                    title = "配置文件与作用域",
                    summary = "共 ${profiles.size} 个配置 · 按发起应用自动切换安装策略",
                    onClick = { navigate(SubScreen.PROFILES) },
                )
            }
        }
        item {
            SettingGroup("行为与界面") {
                PreferenceItem("安装器设置", "签名比对、Xposed 检测、生物认证、默认安装器锁定") { navigate(SubScreen.INSTALLER) }
                HorizontalDivider()
                PreferenceItem("对话框设置", "版本对比、扩展菜单、临时选项、静默/后台安装") { navigate(SubScreen.DIALOG) }
                HorizontalDivider()
                PreferenceItem("卸载器设置", "保留数据、所有用户、系统应用、生物认证") { navigate(SubScreen.UNINSTALLER) }
            }
        }
        item {
            SettingGroup("操作记录") {
                PreferenceItem(
                    title = "安装与卸载历史",
                    summary = "共 ${history.size} 条记录 · 支持筛选与清空",
                    onClick = { navigate(SubScreen.HISTORY) },
                )
            }
        }
    }
}

// ==================== Tab 3：设置 ====================
@Composable
private fun SettingsTab(settings: AppSettings, navigate: (SubScreen) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            SettingGroup("个性化") {
                PreferenceItem("外观与主题", "深浅模式、Monet 动态取色、主题强调色") { navigate(SubScreen.THEME) }
            }
        }
        item {
            SettingGroup("高级与数据") {
                PreferenceItem("实验室", "Magisk/KSU/APatch 模块刷写、HTTP 策略、隐藏图标、电源菜单") { navigate(SubScreen.LAB) }
                HorizontalDivider()
                PreferenceItem("备份与还原", "导出或导入 JSON 配置、核心破解、主题破解与历史") { navigate(SubScreen.BACKUP) }
            }
        }
        item {
            SettingGroup("关于") {
                PreferenceItem("关于 HyperKit", "v1.1.0 · GitHub 源码与开源致谢") { navigate(SubScreen.ABOUT) }
            }
        }
    }
}
