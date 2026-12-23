package com.hyperkit.module.install

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.hyperkit.module.App
import com.hyperkit.module.R
import com.hyperkit.module.privileged.AuthorizerManager
import com.hyperkit.module.privileged.InstallOutcome
import com.hyperkit.module.privileged.PrivilegedInstaller
import com.hyperkit.module.privileged.SessionInstaller
import com.hyperkit.module.privileged.Shell
import com.hyperkit.module.ui.HyperKitTheme
import com.hyperkit.module.ui.MainActivity
import com.hyperkit.module.ui.components.PreferenceSwitch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.InfiniteProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

/** 卸载器：处理 DELETE / UNINSTALL_PACKAGE 意图，支持 Miuix 手动输入包名 */
class UninstallerActivity : androidx.activity.ComponentActivity() {
    private val packageName = mutableStateOf("")
    private val inputPkg = mutableStateOf("")
    private val label = mutableStateOf("")
    private val keepData = mutableStateOf(false)
    private val allUsers = mutableStateOf(false)
    private val systemApp = mutableStateOf(false)
    private val busy = mutableStateOf<String?>(null)
    private val done = mutableStateOf<String?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = App.instance.settings.snapshot()
        keepData.value = settings.uninstallKeepData
        allUsers.value = settings.uninstallAllUsers
        systemApp.value = settings.uninstallDeleteSystemApp
        resolvePackage(intent)
        setContent {
            HyperKitTheme(App.instance.settings.snapshot()) {
                val pkg = packageName.value
                val title = when {
                    pkg.isBlank() -> "卸载应用"
                    label.value.isNotBlank() -> label.value
                    else -> pkg
                }
                BackHandler(enabled = busy.value == null) { finish() }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.48f))
                        .clickable(remember { MutableInteractionSource() }, null) { if (busy.value == null) finish() },
                    contentAlignment = Alignment.Center,
                ) {
                    Card(
                        modifier = Modifier
                            .padding(horizontal = 24.dp)
                            .widthIn(max = 420.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(28.dp))
                            .clickable(remember { MutableInteractionSource() }, null) {},
                    ) {
                        Column(Modifier.fillMaxWidth().padding(22.dp)) {
                            Text(title, style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(10.dp))
                            val b = busy.value
                            val d = done.value
                            when {
                                pkg.isBlank() -> {
                                    Text("输入要卸载的应用包名", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                    Spacer(Modifier.height(10.dp))
                                    TextField(
                                        value = inputPkg.value,
                                        onValueChange = { inputPkg.value = it },
                                        label = "例如 com.example.app",
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    Spacer(Modifier.height(16.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        TextButton(text = "取消", onClick = { finish() }, modifier = Modifier.weight(1f))
                                        Button(
                                            onClick = {
                                                val trimmed = inputPkg.value.trim()
                                                if (trimmed.isNotBlank()) {
                                                    packageName.value = trimmed
                                                    label.value = runCatching {
                                                        packageManager.getApplicationLabel(packageManager.getApplicationInfo(trimmed, 0)).toString()
                                                    }.getOrDefault("")
                                                }
                                            },
                                            enabled = inputPkg.value.isNotBlank(),
                                            colors = ButtonDefaults.buttonColorsPrimary(),
                                            modifier = Modifier.weight(1f),
                                        ) { Text("下一步", color = MiuixTheme.colorScheme.onPrimary) }
                                    }
                                }
                                b != null -> Row(Modifier.padding(vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                                    InfiniteProgressIndicator()
                                    Spacer(Modifier.width(14.dp))
                                    Text(b)
                                }
                                d != null -> {
                                    Text(d, style = MiuixTheme.textStyles.body1)
                                    Spacer(Modifier.height(16.dp))
                                    Button(
                                        onClick = { finish() },
                                        colors = ButtonDefaults.buttonColorsPrimary(),
                                        modifier = Modifier.fillMaxWidth(),
                                    ) { Text("完成", color = MiuixTheme.colorScheme.onPrimary) }
                                }
                                else -> {
                                    Text("包名：$pkg", style = MiuixTheme.textStyles.footnote1, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                                    Spacer(Modifier.height(10.dp))
                                    PreferenceSwitch("保留数据", "卸载时保留应用数据与缓存", keepData.value) { keepData.value = it }
                                    PreferenceSwitch("为所有用户卸载", "为设备上的所有用户卸载", allUsers.value) { allUsers.value = it }
                                    PreferenceSwitch("卸载系统应用", "仅对当前用户卸载（可恢复）", systemApp.value) { systemApp.value = it }
                                    Spacer(Modifier.height(16.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        TextButton(text = "取消", onClick = { finish() }, modifier = Modifier.weight(1f))
                                        Button(
                                            onClick = { uninstall() },
                                            colors = ButtonDefaults.buttonColorsPrimary(),
                                            modifier = Modifier.weight(1f),
                                        ) { Text("卸载", color = MiuixTheme.colorScheme.onPrimary) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun resolvePackage(intent: Intent) {
        val data = intent.data
        var pkg = data?.schemeSpecificPart?.takeIf { data.scheme == "package" }
        if (pkg == null) pkg = intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME) ?: intent.getStringExtra("package")
        if (pkg == null) pkg = intent.getStringExtra("android.content.pm.extra.PACKAGE_NAME")
        if (!pkg.isNullOrBlank()) {
            packageName.value = pkg
            label.value = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
            } catch (_: Exception) {
                ""
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun uninstall() {
        val settings = App.instance.settings.snapshot()
        if (settings.uninstallerBiometric) {
            startActivityForResult(Intent(this, BiometricActivity::class.java).putExtra("title", "卸载前请认证"), 200)
            return
        }
        runUninstall()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 200 && resultCode == RESULT_OK) runUninstall()
        else if (requestCode == 200) finish()
    }

    private fun runUninstall() {
        busy.value = "正在卸载…"
        scope.launch(Dispatchers.IO) {
            val settings = App.instance.settings.snapshot()
            val profile = App.instance.settings.snapshotProfiles().first()
            val shell: Shell? = AuthorizerManager.resolve(this@UninstallerActivity, App.instance.settings, settings.authorizer)
            val r = InstallController.uninstall(
                this@UninstallerActivity,
                packageName.value,
                label.value,
                keepData.value,
                allUsers.value,
                systemApp.value,
                settings,
                profile,
                shell,
            )
            busy.value = null
            done.value = if (r is InstallOutcome.Success) "卸载成功" else "卸载失败：${(r as InstallOutcome.Failure).message}"
        }
    }
}

/** 取消归档（Android 15 归档应用恢复） */
class UnarchiveActivity : androidx.activity.ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("android.content.pm.extra.PACKAGE_NAME")
            ?: intent.getStringExtra(Intent.EXTRA_PACKAGE_NAME)
            ?: intent.data?.schemeSpecificPart
        if (pkg.isNullOrBlank()) {
            finish()
            return
        }
        val settings = App.instance.settings.snapshot()
        setContent {
            HyperKitTheme(settings) {
                BackHandler { finish() }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.48f))
                        .clickable(remember { MutableInteractionSource() }, null) { finish() },
                    contentAlignment = Alignment.Center,
                ) {
                    Card(
                        modifier = Modifier
                            .padding(horizontal = 24.dp)
                            .widthIn(max = 420.dp)
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(28.dp))
                            .clickable(remember { MutableInteractionSource() }, null) {},
                    ) {
                        Column(Modifier.fillMaxWidth().padding(22.dp)) {
                            Text("恢复已归档应用", style = MiuixTheme.textStyles.title3, fontWeight = FontWeight.SemiBold)
                            Spacer(Modifier.height(8.dp))
                            Text("将尝试恢复 $pkg", style = MiuixTheme.textStyles.body2)
                            Spacer(Modifier.height(16.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                TextButton(text = "取消", onClick = { finish() }, modifier = Modifier.weight(1f))
                                Button(
                                    onClick = { restore(pkg) },
                                    colors = ButtonDefaults.buttonColorsPrimary(),
                                    modifier = Modifier.weight(1f),
                                ) { Text("恢复", color = MiuixTheme.colorScheme.onPrimary) }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun restore(pkg: String) {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        scope.launch(Dispatchers.IO) {
            val settings = App.instance.settings.snapshot()
            val shell = AuthorizerManager.resolve(this@UnarchiveActivity, App.instance.settings, settings.authorizer)
            val r = if (shell != null) PrivilegedInstaller(shell).unarchive(pkg)
            else SessionInstaller(this@UnarchiveActivity).unarchive(pkg)
            withContext(Dispatchers.Main) {
                Toast.makeText(
                    this@UnarchiveActivity,
                    if (r is InstallOutcome.Success) "已请求恢复 $pkg" else (r as InstallOutcome.Failure).message,
                    Toast.LENGTH_SHORT,
                ).show()
                finish()
            }
        }
    }
}

/** 生物识别认证（安装/卸载前），兼容设备凭据与取消按钮 */
class BiometricActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val title = intent.getStringExtra("title") ?: "请认证以确认此操作"
        if (Build.VERSION.SDK_INT < 28) {
            setResult(RESULT_OK)
            finish()
            return
        }
        try {
            val executor = ContextCompat.getMainExecutor(this)
            val builder = BiometricPrompt.Builder(this)
                .setTitle(getString(R.string.app_name))
                .setSubtitle(title)
            if (Build.VERSION.SDK_INT >= 30) {
                builder.setAllowedAuthenticators(
                    BiometricManager.Authenticators.BIOMETRIC_WEAK or BiometricManager.Authenticators.DEVICE_CREDENTIAL,
                )
            } else {
                builder.setNegativeButton("取消", executor) { _, _ ->
                    setResult(RESULT_CANCELED)
                    finish()
                }
            }
            builder.build().authenticate(
                CancellationSignal(),
                executor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        setResult(RESULT_OK)
                        finish()
                    }

                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                        setResult(RESULT_CANCELED)
                        finish()
                    }
                },
            )
        } catch (_: Throwable) {
            setResult(RESULT_OK)
            finish()
        }
    }
}

/** 拨号暗码 *#*#46789#*#* 打开设置 */
class SecretCodeReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == "android.provider.Telephony.SECRET_CODE" || intent.action == "android.telephony.action.SECRET_CODE") {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

/** 快捷设置磁贴 */
class SettingsTileService : android.service.quicksettings.TileService() {
    override fun onClick() {
        super.onClick()
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(
                android.app.PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
        } else {
            val i = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            @Suppress("DEPRECATION")
            try { startActivityAndCollapse(i) } catch (_: Throwable) { startActivity(i) }
        }
    }

    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            label = getString(R.string.app_name)
            state = android.service.quicksettings.Tile.STATE_INACTIVE
            updateTile()
        }
    }
}
