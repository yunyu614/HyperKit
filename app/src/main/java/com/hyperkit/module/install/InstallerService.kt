package com.hyperkit.module.install

import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import com.hyperkit.module.App
import com.hyperkit.module.privileged.ApkAnalyser
import com.hyperkit.module.privileged.AuthorizerManager
import com.hyperkit.module.privileged.InstallOutcome
import com.hyperkit.module.privileged.InstallRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** 通知栏安装：后台执行安装并以通知展示进度/结果 */
class InstallerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        val paths = intent?.getStringArrayListExtra("entries") ?: emptyList()
        val req = decodeRequest(intent, paths)
        if (req == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        startForegroundCompat()
        scope.launch {
            var result: InstallOutcome? = null
            try {
                val shell = AuthorizerManager.resolve(
                    this@InstallerService,
                    App.instance.settings,
                    req.profile.effectiveAuthorizer(req.settings.authorizer),
                )
                val baseLabel = req.entries.firstOrNull { it.isBase }?.label ?: req.entries.firstOrNull()?.displayName ?: ""
                notifyProgress("正在安装 $baseLabel…")
                result = InstallController.install(
                    this@InstallerService,
                    req,
                    shell,
                    object : InstallController.Listener {
                        override fun onProgress(stage: String) {
                            notifyProgress(stage)
                        }
                    },
                    background = true,
                )
            } catch (e: Exception) {
                result = InstallOutcome.Failure("exception", e.message ?: e.toString(), "")
            } finally {
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            val r = result
            val ok = r is InstallOutcome.Success && r.message != "pending"
            val base = req.entries.firstOrNull { it.isBase } ?: req.entries.firstOrNull()
            val pkg = base?.packageName ?: ""
            val title = base?.label ?: pkg
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val notifId = (pkg.hashCode().takeIf { it != 0 } ?: 100)
            nm.notify(
                notifId,
                InstallController.resultNotification(
                    this@InstallerService,
                    pkg,
                    ok,
                    if (ok) "$title 安装成功" else (r as? InstallOutcome.Failure)?.message ?: "安装失败",
                ),
            )
            val clear = App.instance.settings.snapshot().notificationSuccessAutoClearSeconds
            if (ok && clear > 0) {
                delay(clear * 1000L)
                nm.cancel(notifId)
            }
            stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun decodeRequest(intent: Intent?, paths: List<String>): InstallRequest? {
        if (paths.isEmpty()) return null
        val settings = App.instance.settings.snapshot()
        val profiles = App.instance.settings.snapshotProfiles()
        val profileId = intent?.getLongExtra("profileId", -1L) ?: -1L
        val profile = profiles.firstOrNull { it.id == profileId } ?: profiles.first()
        val multi = paths.size > 1
        val entries = paths.map { ApkAnalyser.parseApk(File(it), fromBundle = multi) }
        if (entries.isEmpty()) return null
        val autoDelete = intent?.getBooleanExtra("autoDelete", settings.autoDeleteAfterInstall || profile.autoDelete)
            ?: (settings.autoDeleteAfterInstall || profile.autoDelete)
        val sourceUris = intent?.getStringArrayListExtra("sourceUris")?.mapNotNull { runCatching { android.net.Uri.parse(it) }.getOrNull() } ?: emptyList()
        return InstallRequest(
            entries = entries,
            profile = profile,
            settings = settings,
            initiatorPackage = intent?.getStringExtra("initiator"),
            autoDelete = autoDelete,
            sourceUris = sourceUris,
        )
    }

    private fun startForegroundCompat() {
        val n = InstallController.progressNotification(this, "准备安装…")
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, n, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, n)
        }
    }

    private fun notifyProgress(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(1, InstallController.progressNotification(this, text))
    }

    companion object {
        const val ACTION_STOP = "com.hyperkit.module.STOP"
        fun buildIntent(context: Context): Intent = Intent(context, InstallerService::class.java)
        fun start(context: Context, intent: Intent, req: InstallRequest) {
            intent.putExtra("profileId", req.profile.id)
            intent.putExtra("initiator", req.initiatorPackage)
            intent.putExtra("autoDelete", req.autoDelete)
            intent.putStringArrayListExtra("sourceUris", ArrayList(req.sourceUris.map { it.toString() }))
            try {
                context.startForegroundService(intent)
            } catch (_: Exception) {
                context.startService(intent)
            }
        }
    }
}
