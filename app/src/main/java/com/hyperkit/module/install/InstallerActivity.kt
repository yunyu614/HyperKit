package com.hyperkit.module.install

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hyperkit.module.App
import com.hyperkit.module.R
import com.hyperkit.module.data.Authorizer
import com.hyperkit.module.data.BiometricMode
import com.hyperkit.module.data.Profile
import com.hyperkit.module.privileged.AnalyseResult
import com.hyperkit.module.privileged.ApkAnalyser
import com.hyperkit.module.privileged.ApkEntry
import com.hyperkit.module.privileged.AuthorizerManager
import com.hyperkit.module.privileged.InstallOutcome
import com.hyperkit.module.privileged.InstallRequest
import com.hyperkit.module.privileged.SignatureComparison
import com.hyperkit.module.privileged.permissionLabels
import com.hyperkit.module.ui.HyperKitTheme
import com.hyperkit.module.ui.components.AppIcon
import com.hyperkit.module.ui.components.PreferenceSwitch
import com.hyperkit.module.ui.components.SectionCard
import com.hyperkit.module.ui.components.StatusPill
import com.hyperkit.module.ui.components.WarningCallout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.HorizontalDivider
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.File

sealed class InstallUiState {
    object Resolving : InstallUiState()
    data class Ready(
        val result: AnalyseResult,
        val selected: List<ApkEntry>,
        val profile: Profile,
        val initiator: String?,
    ) : InstallUiState()

    data class Installing(val message: String) : InstallUiState()
    data class Done(val success: Boolean, val message: String, val packageName: String?, val code: String?) : InstallUiState()
    data class Failed(val message: String) : InstallUiState()
}

class InstallerActivity : androidx.activity.ComponentActivity() {
    private val state = mutableStateOf<InstallUiState>(InstallUiState.Resolving)
    private val overrides = mutableStateOf<Map<String, Boolean>>(emptyMap())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var lastReady: InstallUiState.Ready? = null
    private var cachedUris: List<Uri> = emptyList()
    private var pendingInstall: InstallRequest? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = App.instance.settings.snapshot()
        val uris = collectUris(intent)
        if (uris.isEmpty()) {
            finish()
            return
        }
        setContent {
            HyperKitTheme(settings) {
                WindowDialog(
                    show = true,
                    title = getString(R.string.app_name),
                    onDismissRequest = {
                        if (state.value !is InstallUiState.Installing) {
                            toastCancel()
                            finish()
                        }
                    },
                    content = {
                        InstallDialogContent(
                            state = state.value,
                            overrides = overrides.value,
                            onOverride = { k, v -> overrides.value = overrides.value + (k to v) },
                            actions = actions(),
                        )
                    },
                )
            }
        }
        resolve(uris)
    }

    private fun actions() = InstallerActions(
        install = { background -> install(background) },
        cancel = { toastCancel(); finish() },
        toggleSelect = { e ->
            (state.value as? InstallUiState.Ready)?.let { cur ->
                val next = if (e in cur.selected) cur.selected - e else cur.selected + e
                val updated = cur.copy(selected = next)
                lastReady = updated
                state.value = updated
            }
        },
        retry = { state.value = InstallUiState.Resolving; resolve(cachedUris) },
        openApp = { pkg -> openApp(pkg) },
        openLsposed = { openLsposed() },
        uninstallFirst = { keepData -> uninstallFirst(keepData) },
        openSettings = { pkg ->
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            finish()
        },
        share = { share() },
        applySuggestion = { key -> applySuggestion(key) },
        backgroundService = { startBackgroundInstall() },
    )

    @Suppress("DEPRECATION")
    private fun collectUris(intent: Intent): List<Uri> {
        val out = ArrayList<Uri>()
        intent.data?.let { out += it }
        val streamList = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM)
        }
        streamList?.let { out += it }
        val singleStream = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            intent.getParcelableExtra(Intent.EXTRA_STREAM)
        }
        singleStream?.let { out += it }
        intent.clipData?.let { cd -> for (i in 0 until cd.itemCount) cd.getItemAt(i).uri?.let { out += it } }
        intent.getStringExtra("android.content.pm.extra.INSTALL_PATH")?.let { out += Uri.fromFile(File(it)) }
        return out.distinct().also { cachedUris = it }
    }

    private fun initiatorPackage(): String? = try {
        callingPackage ?: referrer?.host ?: intent.getStringExtra("com.hyperkit.module.EXTRA_INITIATOR")
    } catch (_: Throwable) {
        null
    }

    private fun resolve(uris: List<Uri>) {
        state.value = InstallUiState.Resolving
        scope.launch(Dispatchers.IO) {
            val settings = App.instance.settings.snapshot()
            val profiles = App.instance.settings.snapshotProfiles()
            val initiator = initiatorPackage()
            val profile = InstallController.profileFor(settings, profiles, initiator)
            val cache = File(cacheDir, "install_${System.currentTimeMillis()}").apply { mkdirs() }
            val files = ApkAnalyser.materialize(this@InstallerActivity, uris, cache)
            if (files.isEmpty()) {
                state.value = InstallUiState.Failed("URI 解析失败：无法读取所选文件")
                return@launch
            }
            val result = ApkAnalyser.analyse(files, File(cache, "extracted"))
            if (result.module != null && result.entries.isEmpty()) {
                val m = result.module
                state.value = InstallUiState.Failed("MODULE:${m.id}|${m.name}|${m.version}|${m.author}|${m.zipFile.absolutePath}")
                return@launch
            }
            if (result.entries.isEmpty()) {
                state.value = InstallUiState.Failed(
                    "不支持的文件格式" + if (result.errors.isNotEmpty()) "\n${result.errors.joinToString()}" else "",
                )
                return@launch
            }
            val base = result.entries.firstOrNull { it.isBase } ?: result.entries.first()
            @Suppress("DEPRECATION")
            val blocked = InstallController.blockedReason(settings, base.packageName ?: "", base.info?.sharedUserId)
            if (blocked != null && overrides.value["bypass_blacklist"] != true) {
                state.value = InstallUiState.Failed(blocked)
                return@launch
            }
            val selected = if (result.entries.size == 1 || profile.apkChooseAll || profile.splitChooseAll || result.baseEntries.size > 1) {
                result.entries.toList()
            } else {
                result.entries.filter { it.isBase }.ifEmpty { listOf(base) }
            }
            val ready = InstallUiState.Ready(result, selected, profile, initiator)
            lastReady = ready
            state.value = ready

            withContext(Dispatchers.Main) {
                when {
                    profile.installMode == "ignore" -> finish()
                    profile.installMode == "auto_notification" || settings.autoBackgroundInstall -> startBackgroundInstall()
                    profile.installMode == "auto_dialog" || settings.autoSilentInstall -> install(false)
                }
            }
        }
    }

    private fun buildRequest(): InstallRequest? {
        val st = (state.value as? InstallUiState.Ready) ?: lastReady ?: return null
        val settings = App.instance.settings.snapshot()
        val o = overrides.value
        return InstallRequest(
            entries = st.selected,
            profile = st.profile,
            settings = settings,
            initiatorPackage = st.initiator,
            forAllUsers = o["for_all_users"] ?: st.profile.forAllUser,
            fromAdb = o["from_adb"] ?: false,
            dryRun = o["dry_run"] ?: false,
            disableVerification = o["disable_verification"] ?: settings.disableAdbInstallVerify,
            temporaryOverrides = o,
        )
    }

    private fun startBackgroundInstall() {
        val req = buildRequest() ?: return
        InstallerService.start(
            this,
            InstallerService.buildIntent(this).putStringArrayListExtra("entries", ArrayList(req.entries.map { it.file.absolutePath })),
            req,
        )
        toastBackground()
        finish()
    }

    @Suppress("DEPRECATION")
    private fun install(background: Boolean) {
        val req = buildRequest() ?: return
        val settings = req.settings
        if (background || settings.autoBackgroundInstall) {
            startBackgroundInstall()
            return
        }
        val biometric = when (settings.installerBiometricMode) {
            BiometricMode.ENABLE -> true
            BiometricMode.FOLLOW_CONFIG -> req.profile.requireBiometricAuth
            else -> false
        }
        if (biometric) {
            pendingInstall = req
            startActivityForResult(Intent(this, BiometricActivity::class.java).putExtra("title", getString(R.string.auth_to_continue)), 100)
            return
        }
        runInstall(req)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 100) {
            val req = pendingInstall ?: return
            pendingInstall = null
            if (resultCode == RESULT_OK) runInstall(req)
        }
    }

    private fun runInstall(req: InstallRequest) {
        state.value = InstallUiState.Installing("正在安装…")
        scope.launch(Dispatchers.IO) {
            val shell = AuthorizerManager.resolve(
                this@InstallerActivity,
                App.instance.settings,
                req.profile.effectiveAuthorizer(req.settings.authorizer),
            )
            val outcome = InstallController.install(
                this@InstallerActivity,
                req,
                shell,
                object : InstallController.Listener {
                    override fun onProgress(stage: String) {
                        state.value = InstallUiState.Installing(stage)
                    }
                },
                background = false,
            )
            state.value = when (outcome) {
                is InstallOutcome.Success -> InstallUiState.Done(true, "安装成功", outcome.packageName, null)
                is InstallOutcome.Failure -> InstallUiState.Done(false, outcome.message, null, outcome.code)
            }
        }
    }

    private fun uninstallFirst(keepData: Boolean) {
        val st = lastReady ?: return
        val pkg = st.result.packageName ?: return
        state.value = InstallUiState.Installing("正在卸载旧版本…")
        scope.launch(Dispatchers.IO) {
            val settings = App.instance.settings.snapshot()
            val shell = AuthorizerManager.resolve(
                this@InstallerActivity,
                App.instance.settings,
                st.profile.effectiveAuthorizer(settings.authorizer),
            )
            val r = InstallController.uninstall(
                this@InstallerActivity,
                pkg,
                st.result.baseEntries.firstOrNull()?.label,
                keepData,
                false,
                false,
                settings,
                st.profile,
                shell,
            )
            if (r is InstallOutcome.Success) {
                val req = buildRequest() ?: return@launch
                val outcome = InstallController.install(this@InstallerActivity, req, shell, null, background = false)
                state.value = when (outcome) {
                    is InstallOutcome.Success -> InstallUiState.Done(true, "安装成功", outcome.packageName, null)
                    is InstallOutcome.Failure -> InstallUiState.Done(false, outcome.message, null, outcome.code)
                }
            } else {
                val fail = r as InstallOutcome.Failure
                state.value = InstallUiState.Done(false, "卸载失败：${fail.message}", null, fail.code)
            }
        }
    }

    private fun applySuggestion(key: String) {
        when (key) {
            "suggestion_allow_downgrade" -> { overrides.value = overrides.value + ("allow_downgrade" to true); retryInstall() }
            "suggestion_allow_test_app" -> { overrides.value = overrides.value + ("allow_test" to true); retryInstall() }
            "suggestion_bypass_low_target_sdk" -> { overrides.value = overrides.value + ("bypass_low_target_sdk" to true); retryInstall() }
            "suggestion_uninstall_and_retry" -> uninstallFirst(false)
            "suggestion_uninstall_and_retry_keep_data" -> uninstallFirst(true)
            "suggestion_allow_unknown_source", "suggestion_user_restricted" -> startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            "suggestion_bypass_blacklist" -> { overrides.value = overrides.value + ("bypass_blacklist" to true); resolve(cachedUris) }
            "suggestion_mi_isolation", "suggestion_shizuku_isolation" -> { overrides.value = overrides.value + ("use_valid_installer" to true); retryInstall() }
            else -> retryInstall()
        }
    }

    private fun retryInstall() {
        val st = lastReady ?: return
        state.value = st
        runInstall(buildRequest() ?: return)
    }

    private fun openApp(pkg: String?) {
        pkg ?: return
        packageManager.getLaunchIntentForPackage(pkg)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        finish()
    }

    private fun openLsposed() {
        val pkgs = listOf("org.meowcat.edxposed.manager", "org.lsposed.manager", "org.lsposed.manager.paradb")
        for (p in pkgs) {
            val launch = packageManager.getLaunchIntentForPackage(p)
            if (launch != null) {
                startActivity(launch)
                finish()
                return
            }
        }
        try {
            startActivity(Intent("android.intent.action.MAIN").setClassName("org.lsposed.manager", "org.lsposed.manager.ui.activity.MainActivity"))
            finish()
        } catch (_: Throwable) {
            Toast.makeText(this, "未找到 LSPosed 管理器", Toast.LENGTH_SHORT).show()
        }
    }

    private fun share() {
        val st = lastReady ?: return
        val file = st.result.baseEntries.firstOrNull()?.file ?: st.result.entries.firstOrNull()?.file ?: return
        val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND)
                    .setType("application/vnd.android.package-archive")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                "分享安装包",
            ),
        )
    }

    private fun toastCancel() = Toast.makeText(this, "已取消", Toast.LENGTH_SHORT).show()
    private fun toastBackground() = Toast.makeText(this, "已转入后台安装", Toast.LENGTH_SHORT).show()
}

data class InstallerActions(
    val install: (Boolean) -> Unit,
    val cancel: () -> Unit,
    val toggleSelect: (ApkEntry) -> Unit,
    val retry: () -> Unit,
    val openApp: (String?) -> Unit,
    val openLsposed: () -> Unit,
    val uninstallFirst: (Boolean) -> Unit,
    val openSettings: (String) -> Unit,
    val share: () -> Unit,
    val applySuggestion: (String) -> Unit,
    val backgroundService: () -> Unit,
)

@Composable
fun InstallDialogContent(
    state: InstallUiState,
    overrides: Map<String, Boolean>,
    onOverride: (String, Boolean) -> Unit,
    actions: InstallerActions,
) {
    val context = LocalContext.current
    when (state) {
        is InstallUiState.Resolving -> LoadingView("正在解析安装包…")
        is InstallUiState.Installing -> LoadingView(state.message)
        is InstallUiState.Failed -> FailedView(state.message, actions)
        is InstallUiState.Done -> DoneView(state, actions)
        is InstallUiState.Ready -> ReadyView(state, overrides, onOverride, actions, context)
    }
}

@Composable
private fun LoadingView(text: String) {
    Row(Modifier.fillMaxWidth().padding(24.dp), verticalAlignment = Alignment.CenterVertically) {
        InfiniteProgressIndicator(Modifier.size(28.dp))
        Spacer(Modifier.width(16.dp))
        Text(text, style = MiuixTheme.textStyles.body1)
    }
}

@Composable
private fun FailedView(message: String, actions: InstallerActions) {
    val context = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)) {
        if (message.startsWith("MODULE:")) {
            val parts = message.substringAfter("MODULE:").split("|")
            val name = parts.getOrNull(1) ?: "模块"
            val version = parts.getOrNull(2) ?: ""
            val author = parts.getOrNull(3) ?: ""
            val zip = parts.getOrNull(4) ?: ""
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(name, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold)
                StatusPill("Root 模块", positive = true)
            }
            Spacer(Modifier.height(6.dp))
            Text("ID：${parts.getOrNull(0)} · 版本：$version · 作者：$author", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Spacer(Modifier.height(12.dp))
            val settings = App.instance.settings.snapshot()
            if (!settings.enableModuleFlash) WarningCallout("模块刷写未启用：请在「设置 → 实验室」中开启「启用模块刷写」")
            val scope = rememberCoroutineScope()
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "取消", onClick = actions.cancel, modifier = Modifier.weight(1f))
                Button(
                    onClick = {
                        if (settings.enableModuleFlash) {
                            scope.launch(Dispatchers.IO) {
                                val shell = AuthorizerManager.resolve(context, App.instance.settings, Authorizer.ROOT)
                                    ?: AuthorizerManager.shellFor(Authorizer.SHIZUKU, context, App.instance.settings)
                                val r = ModuleFlash.flash(context, File(zip), shell)
                                withContext(Dispatchers.Main) {
                                    Toast.makeText(
                                        context,
                                        if (r is InstallOutcome.Success) "模块安装成功，重启后生效"
                                        else "模块安装失败：${(r as InstallOutcome.Failure).raw.take(240)}",
                                        Toast.LENGTH_LONG,
                                    ).show()
                                }
                            }
                        }
                    },
                    enabled = settings.enableModuleFlash,
                    colors = ButtonDefaults.buttonColorsPrimary(),
                    modifier = Modifier.weight(1f),
                ) { Text("刷入模块", color = MiuixTheme.colorScheme.onPrimary) }
            }
        } else {
            Text("无法继续", style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Text(message, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(text = "关闭", onClick = actions.cancel, modifier = Modifier.weight(1f))
                Button(onClick = actions.retry, colors = ButtonDefaults.buttonColorsPrimary(), modifier = Modifier.weight(1f)) {
                    Text("重试", color = MiuixTheme.colorScheme.onPrimary)
                }
            }
        }
    }
}

@Composable
private fun DoneView(state: InstallUiState.Done, actions: InstallerActions) {
    val settings = App.instance.settings.snapshot()
    Column(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (state.success) "安装完成" else "安装失败", style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold)
            StatusPill(if (state.success) "成功" else "失败", positive = state.success)
        }
        if (state.message.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(state.message, style = MiuixTheme.textStyles.body2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        if (!state.success && state.code != null && settings.showIntelligentSuggestion) {
            Spacer(Modifier.height(12.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                InstallController.suggestions(state.code).forEach { (key, label) ->
                    TextButton(text = label, onClick = { actions.applySuggestion(key) }, modifier = Modifier.fillMaxWidth())
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (state.success) {
                TextButton(text = "完成", onClick = actions.cancel, modifier = Modifier.weight(1f))
                if (settings.quickOpenLsposed && isXposedModule(state.packageName)) {
                    TextButton(text = "LSPosed", onClick = actions.openLsposed, modifier = Modifier.weight(1f))
                }
                Button(onClick = { actions.openApp(state.packageName) }, colors = ButtonDefaults.buttonColorsPrimary(), modifier = Modifier.weight(1f)) {
                    Text("打开", color = MiuixTheme.colorScheme.onPrimary)
                }
            } else {
                TextButton(text = "关闭", onClick = actions.cancel, modifier = Modifier.weight(1f))
                Button(onClick = actions.retry, colors = ButtonDefaults.buttonColorsPrimary(), modifier = Modifier.weight(1f)) {
                    Text("重试", color = MiuixTheme.colorScheme.onPrimary)
                }
            }
        }
    }
}

private fun isXposedModule(pkg: String?): Boolean {
    pkg ?: return false
    return try {
        val info = App.instance.packageManager.getPackageInfo(pkg, android.content.pm.PackageManager.GET_META_DATA)
        info.applicationInfo?.metaData?.getBoolean("xposedmodule", false) == true
    } catch (_: Exception) {
        false
    }
}

@Suppress("DEPRECATION")
@Composable
private fun ReadyView(
    state: InstallUiState.Ready,
    overrides: Map<String, Boolean>,
    onOverride: (String, Boolean) -> Unit,
    actions: InstallerActions,
    context: Context,
) {
    val settings = App.instance.settings.snapshot()
    val base = state.result.baseEntries.firstOrNull() ?: state.result.entries.first()
    val info = base.info
    val installed = base.packageName?.let { ApkAnalyser.isInstalled(it) }
    val label = base.label ?: info?.applicationInfo?.loadLabel(App.instance.packageManager)?.toString() ?: base.file.name
    val comparison = remember(base) { if (settings.checkAppSignature) ApkAnalyser.compareSignature(base) else SignatureComparison.UNKNOWN }
    val sigBlockMsg = remember(state.profile, comparison) { InstallController.signatureBlocked(state.profile, comparison) }
    val perms = remember(base) { permissionLabels(info) }
    val xposed = remember(base) { ApkAnalyser.xposedModuleInfo(info) }

    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        // 头部：图标 + 名称 + 包名 + 状态标签
        Row(verticalAlignment = Alignment.CenterVertically) {
            val icon: Drawable? = ApkAnalyser.loadIcon(info) ?: base.packageName?.let { ApkAnalyser.loadInstalledIcon(it) }
            AppIcon(icon, size = 54.dp, onClick = if (settings.tapIconToShare) ({ actions.share() }) else null)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(label, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold, maxLines = 2)
                Text(base.packageName ?: "?", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            }
        }
        Spacer(Modifier.height(10.dp))

        // 版本对比
        val newVer = "${base.versionName ?: "?"} (${base.longVersionCode})"
        if (installed != null) {
            val oldCode = if (Build.VERSION.SDK_INT >= 28) installed.longVersionCode else installed.versionCode.toLong()
            val oldVer = "${installed.versionName ?: "?"} ($oldCode)"
            val relation = when {
                base.longVersionCode > oldCode -> "升级"
                base.longVersionCode < oldCode -> "降级"
                else -> "同版本"
            }
            if (!(settings.hideIdenticalComparisons && relation == "同版本")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    StatusPill(relation, positive = relation == "升级")
                    if (settings.versionCompareSingleLine) {
                        Text("$oldVer → $newVer", style = MiuixTheme.textStyles.footnote1)
                    }
                }
                if (!settings.versionCompareSingleLine) {
                    Spacer(Modifier.height(4.dp))
                    Text("当前：$oldVer", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Text("安装：$newVer", style = MiuixTheme.textStyles.footnote1)
                }
            }
            if (relation == "降级") {
                Spacer(Modifier.height(4.dp))
                WarningCallout("这是一个降级操作，请开启「允许降级安装」或核心破解的降级开关")
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                StatusPill("新安装", positive = true)
                Text(newVer, style = MiuixTheme.textStyles.footnote1)
            }
        }

        // SDK / 大小
        val sdkLine = buildString {
            if (state.profile.displaySdk) {
                append("目标 SDK ").append(info?.applicationInfo?.targetSdkVersion ?: "?")
                append(if (settings.sdkCompareMultiLine) "\n" else " · ")
                append("最低 SDK ").append(info?.applicationInfo?.minSdkVersion ?: "?")
            }
            if (state.profile.displaySize) {
                if (isNotEmpty()) append("\n")
                append("大小 ").append(formatSize(state.selected.sumOf { it.sizeBytes }))
            }
        }
        if (sdkLine.isNotBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(sdkLine, style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        }
        if (settings.showApkPath) Text("路径：${base.file.absolutePath}", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        if (settings.showInstallInitiator && state.initiator != null) Text("发起方：${state.initiator}", style = MiuixTheme.textStyles.footnote2, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)

        // 架构提示
        val primaryAbi = info?.applicationInfo?.let { ai ->
            runCatching { android.content.pm.ApplicationInfo::class.java.getDeclaredField("primaryCpuAbi").apply { isAccessible = true }.get(ai) as? String }.getOrNull()
        }
        val deviceAbis = Build.SUPPORTED_ABIS.toList()
        if (primaryAbi != null && deviceAbis.isNotEmpty() && primaryAbi !in deviceAbis) {
            WarningCallout("应用架构（$primaryAbi）与本机（${deviceAbis.joinToString()}）不匹配")
        }

        // 签名状态
        val showSig = (comparison != SignatureComparison.MATCH && comparison != SignatureComparison.NEW_INSTALL) || settings.showSignatureInfoOnMatch
        if (settings.checkAppSignature && showSig) {
            Spacer(Modifier.height(6.dp))
            when (comparison) {
                SignatureComparison.MATCH -> WarningCallout("签名一致：与已安装应用使用相同签名", tone = "good")
                SignatureComparison.NEW_INSTALL -> Text("新安装：未检测到同包名已装应用", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                SignatureComparison.ROTATION -> WarningCallout("签名轮换兼容：证书在已安装应用的签名谱系中", tone = "good")
                SignatureComparison.MISMATCH -> WarningCallout("签名不一致！继续安装可能失败或需要核心破解", tone = "bad")
                SignatureComparison.UNKNOWN -> WarningCallout("无法验证应用签名")
            }
            sigBlockMsg?.let { WarningCallout(it, tone = "bad") }
            if (settings.showSignatureDetails) {
                Text("算法：${base.signatureSchemes.joinToString().ifBlank { "—" }}", style = MiuixTheme.textStyles.footnote2)
                Text("证书：${base.signerSubjects.firstOrNull() ?: "—"}", style = MiuixTheme.textStyles.footnote2, maxLines = 2)
                Text("SHA-256：${base.certDigests.firstOrNull()?.take(32) ?: "—"}…", style = MiuixTheme.textStyles.footnote2)
            }
            if (settings.checkSplitPackageSignatures && state.result.entries.size > 1) {
                val mismatch = ApkAnalyser.splitsMatch(state.result.entries)
                if (mismatch.isNotEmpty()) WarningCallout("分包签名不一致：${mismatch.joinToString { it.splitName ?: it.displayName }}", tone = "bad")
            }
        }

        // Xposed 模块信息
        if (settings.detectXposedModule && xposed != null) {
            Spacer(Modifier.height(6.dp))
            WarningCallout(
                "Xposed 模块 · 最低 API ${xposed["minVersion"]}" +
                    ((xposed["description"] as? String)?.takeIf { it.isNotBlank() }?.let { "\n$it" } ?: ""),
                tone = "good",
            )
        }

        // 权限列表
        if (perms.isNotEmpty()) {
            Spacer(Modifier.height(6.dp))
            var expanded by remember { mutableStateOf(false) }
            BasicComponent(
                title = "权限列表（${perms.size}）",
                summary = if (expanded) "点击收起" else perms.take(3).joinToString { it.second } + if (perms.size > 3) " …" else "",
                onClick = { expanded = !expanded },
            )
            if (expanded) {
                perms.forEach { Text("• ${it.second}", style = MiuixTheme.textStyles.footnote1, modifier = Modifier.padding(horizontal = 12.dp, vertical = 1.dp)) }
            }
        }

        // 多 APK / 分包选择
        if (state.result.entries.size > 1) {
            Spacer(Modifier.height(6.dp))
            SmallTitle(text = "选择要安装的分包（${state.selected.size}/${state.result.entries.size}）")
            state.result.entries.forEach { e ->
                val checked = e in state.selected
                BasicComponent(
                    title = (e.splitName ?: e.displayName) + if (e.isBase) "（主包）" else "",
                    summary = "${e.versionName ?: ""} · ${formatSize(e.sizeBytes)}",
                    endActions = { Switch(checked = checked, onCheckedChange = { actions.toggleSelect(e) }) },
                    onClick = { actions.toggleSelect(e) },
                )
            }
        }

        // 临时安装选项
        Spacer(Modifier.height(4.dp))
        var showOptions by remember { mutableStateOf(settings.expandTemporarySettings) }
        BasicComponent(title = "临时安装选项", summary = if (showOptions) "点击收起" else "多用户、降级、测试包、ADB 标记等", onClick = { showOptions = !showOptions })
        if (showOptions) {
            PreferenceSwitch("为所有用户安装", null, overrides["for_all_users"] ?: state.profile.forAllUser) { onOverride("for_all_users", it) }
            PreferenceSwitch("允许降级安装", null, overrides["allow_downgrade"] ?: state.profile.allowDowngrade) { onOverride("allow_downgrade", it) }
            PreferenceSwitch("允许测试包", null, overrides["allow_test"] ?: state.profile.allowTestOnly) { onOverride("allow_test", it) }
            PreferenceSwitch("绕过低目标 SDK 限制", null, overrides["bypass_low_target_sdk"] ?: state.profile.bypassLowTargetSdk) { onOverride("bypass_low_target_sdk", it) }
            PreferenceSwitch("来自 ADB 的安装请求", null, overrides["from_adb"] ?: false) { onOverride("from_adb", it) }
            PreferenceSwitch("停用安装验证", null, overrides["disable_verification"] ?: settings.disableAdbInstallVerify) { onOverride("disable_verification", it) }
            PreferenceSwitch("试运行", "仅验证不实际安装", overrides["dry_run"] ?: false) { onOverride("dry_run", it) }
        }

        // 扩展菜单
        if (settings.showExtendedMenu) {
            Spacer(Modifier.height(4.dp))
            SmallTitle(text = "更多操作")
            if (installed != null) {
                BasicComponent(title = "打开应用设置", onClick = { actions.openSettings(base.packageName ?: "") })
                BasicComponent(title = "卸载后重新安装", summary = "不保留数据", onClick = { actions.uninstallFirst(false) })
                BasicComponent(title = "保留数据卸载后重试", onClick = { actions.uninstallFirst(true) })
            }
            BasicComponent(title = "分享安装包", onClick = { actions.share() })
            if (xposed != null) BasicComponent(title = "打开 LSPosed", onClick = { actions.openLsposed() })
            BasicComponent(title = "转入后台安装", summary = "通过通知栏执行", onClick = { actions.backgroundService() })
        }

        Spacer(Modifier.height(14.dp))
        HorizontalDivider()
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(text = "取消", onClick = actions.cancel, modifier = Modifier.weight(1f))
            val canInstall = state.selected.isNotEmpty() && state.result.baseEntries.size <= 1 && sigBlockMsg == null
            Button(
                onClick = { actions.install(false) },
                enabled = canInstall,
                colors = ButtonDefaults.buttonColorsPrimary(),
                modifier = Modifier.weight(1f),
            ) {
                Text(if (installed != null) "更新" else "安装", color = MiuixTheme.colorScheme.onPrimary)
            }
        }
    }
}

fun formatSize(bytes: Long): String = when {
    bytes >= 1L shl 30 -> "%.1f GB".format(bytes.toDouble() / (1L shl 30))
    bytes >= 1L shl 20 -> "%.1f MB".format(bytes.toDouble() / (1L shl 20))
    bytes >= 1L shl 10 -> "%.1f KB".format(bytes.toDouble() / (1L shl 10))
    else -> "$bytes B"
}
