package com.hyperkit.module.privileged

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder

/**
 * 通过 `su -c "CLASSPATH=<apk> app_process /system/bin com.hyperkit.module.privileged.RootInstallerLockMain <lock|unlock> <pkg> <activity> [userId]"`
 * 以 ROOT 身份直接调用 IPackageManager（与 InstallerX-Revived 的 DefaultPrivilegedService.setDefaultInstaller 相同原理）：
 *   1. 清除自身与所有竞争安装器（含 com.miui.packageinstaller / com.android.packageinstaller）的 Preferred & PersistentPreferred 记录
 *   2. 针对 ACTION_VIEW + ACTION_INSTALL_PACKAGE (application/vnd.android.package-archive) 注册 addPreferredActivity 与 addPersistentPreferredActivity
 *
 * 无需 Hook system_server 路由，零重启、零安全模式风险，立即生效！
 */
object RootInstallerLockMain {
    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 3) {
            System.err.println("Usage: RootInstallerLockMain <lock|unlock> <pkg> <activity> [userId]")
            kotlin.system.exitProcess(2)
        }
        val enable = args[0].equals("lock", ignoreCase = true)
        val pkg = args[1]
        val activity = args[2]
        val userId = args.getOrNull(3)?.toIntOrNull() ?: 0
        val component = ComponentName(pkg, activity)

        try {
            val sm = Class.forName("android.os.ServiceManager")
            val binder = sm.getMethod("getService", String::class.java).invoke(null, "package") as? IBinder
                ?: error("ServiceManager.getService(package) returned null")
            val stub = Class.forName("android.content.pm.IPackageManager\$Stub")
            val ipm = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)
                ?: error("IPackageManager.Stub.asInterface returned null")

            // 1. 先清除自身状态
            clearPackageActivities(ipm, pkg, userId)
            if (!enable) {
                println("UNLOCKED:$pkg")
                kotlin.system.exitProcess(0)
            }

            // 2. 分别处理 ACTION_VIEW 与 ACTION_INSTALL_PACKAGE（与 InstallerX-Revived 一致）
            @Suppress("DEPRECATION")
            val actions = arrayOf(Intent.ACTION_VIEW, Intent.ACTION_INSTALL_PACKAGE)
            val mime = "application/vnd.android.package-archive"
            val match = IntentFilter.MATCH_CATEGORY_TYPE or IntentFilter.MATCH_ADJUSTMENT_MASK

            for (action in actions) {
                val queryIntent = Intent(action).apply {
                    addCategory(Intent.CATEGORY_DEFAULT)
                    setDataAndType(Uri.parse("content://storage/emulated/0/test.apk"), mime)
                }
                val list = queryIntentActivities(ipm, queryIntent, mime, PackageManager.MATCH_DEFAULT_ONLY, userId)
                val names = ArrayList<ComponentName>()
                for (ri in list) {
                    val infoPkg = ri.activityInfo?.packageName ?: continue
                    val infoCls = ri.activityInfo?.name ?: continue
                    if (infoPkg != pkg && infoPkg != "android") {
                        clearPackageActivities(ipm, infoPkg, userId)
                    }
                    names += ComponentName(infoPkg, infoCls)
                }
                // 额外确保常见系统安装器也被清理
                for (sysPkg in listOf("com.miui.packageinstaller", "com.android.packageinstaller", "com.google.android.packageinstaller")) {
                    if (sysPkg != pkg) clearPackageActivities(ipm, sysPkg, userId)
                }

                val filter = IntentFilter().apply {
                    addAction(action)
                    addCategory(Intent.CATEGORY_DEFAULT)
                    addDataType(mime)
                }
                addPreferredAndPersistent(ipm, filter, match, names.toTypedArray(), component, userId)
            }

            println("LOCKED:${component.flattenToShortString()}")
            kotlin.system.exitProcess(0)
        } catch (t: Throwable) {
            t.printStackTrace(System.err)
            kotlin.system.exitProcess(1)
        }
    }

    private fun clearPackageActivities(ipm: Any, packageName: String, userId: Int) {
        runCatching {
            ipm.javaClass.getMethod("clearPackagePreferredActivities", String::class.java)
                .invoke(ipm, packageName)
        }
        runCatching {
            ipm.javaClass.getMethod("clearPackagePersistentPreferredActivities", String::class.java, Int::class.javaPrimitiveType)
                .invoke(ipm, packageName, userId)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun queryIntentActivities(
        ipm: Any,
        intent: Intent,
        resolvedType: String,
        flags: Int,
        userId: Int,
    ): List<ResolveInfo> {
        val parceled = try {
            if (Build.VERSION.SDK_INT >= 33) {
                ipm.javaClass.getMethod(
                    "queryIntentActivities",
                    Intent::class.java,
                    String::class.java,
                    Long::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                ).invoke(ipm, intent, resolvedType, flags.toLong(), userId)
            } else {
                ipm.javaClass.getMethod(
                    "queryIntentActivities",
                    Intent::class.java,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                ).invoke(ipm, intent, resolvedType, flags, userId)
            }
        } catch (_: Throwable) {
            null
        } ?: return emptyList()
        return runCatching {
            parceled.javaClass.getMethod("getList").invoke(parceled) as? List<ResolveInfo>
        }.getOrNull() ?: emptyList()
    }

    private fun addPreferredAndPersistent(
        ipm: Any,
        filter: IntentFilter,
        match: Int,
        names: Array<ComponentName>,
        component: ComponentName,
        userId: Int,
    ) {
        // 1. addPreferredActivity (Android 13+ 有 6 参数重载，旧版 5 参数)
        val addedPref = runCatching {
            ipm.javaClass.getMethod(
                "addPreferredActivity",
                IntentFilter::class.java,
                Int::class.javaPrimitiveType,
                Array<ComponentName>::class.java,
                ComponentName::class.java,
                Int::class.javaPrimitiveType,
                Boolean::class.javaPrimitiveType,
            ).invoke(ipm, filter, match, names, component, userId, true)
            true
        }.getOrElse {
            runCatching {
                ipm.javaClass.getMethod(
                    "addPreferredActivity",
                    IntentFilter::class.java,
                    Int::class.javaPrimitiveType,
                    Array<ComponentName>::class.java,
                    ComponentName::class.java,
                    Int::class.javaPrimitiveType,
                ).invoke(ipm, filter, match, names, component, userId)
                true
            }.getOrDefault(false)
        }
        // 2. addPersistentPreferredActivity（持久锁定，跨重启有效）
        val addedPersist = runCatching {
            ipm.javaClass.getMethod(
                "addPersistentPreferredActivity",
                IntentFilter::class.java,
                ComponentName::class.java,
                Int::class.javaPrimitiveType,
            ).invoke(ipm, filter, component, userId)
            true
        }.getOrDefault(false)
        if (!addedPref && !addedPersist) {
            error("Both addPreferredActivity and addPersistentPreferredActivity failed")
        }
    }
}
