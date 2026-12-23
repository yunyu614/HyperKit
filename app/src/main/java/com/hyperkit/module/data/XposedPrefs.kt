package com.hyperkit.module.data

import android.content.Context
import android.content.SharedPreferences
import com.hyperkit.module.App
import java.io.File

/** Xposed 端读取的开关（配合 AndroidManifest 中的 xposedsharedprefs=true 使用 MODE_WORLD_READABLE） */
object XposedPrefs {
    const val FILE = "xposed_prefs"

    private fun prefs(): SharedPreferences = try {
        @Suppress("DEPRECATION")
        App.instance.getSharedPreferences(FILE, Context.MODE_WORLD_READABLE)
    } catch (_: SecurityException) {
        App.instance.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    fun write(store: SettingsStore) {
        val s = store.snapshot()
        val profiles = store.snapshotProfiles()
        writeSnapshot(s, profiles)
    }

    fun writeSnapshot(s: AppSettings, profiles: List<Profile>) {
        val p = prefs().edit()
        val cp = s.corePatch
        p.putBoolean("cp_downgrade", cp.downgrade)
        p.putBoolean("cp_bypass_min_sdk", cp.bypassMinSdk)
        p.putBoolean("cp_bypass_verification", cp.bypassVerification)
        p.putBoolean("cp_bypass_resource_arsc_restrictions", cp.bypassResourceArscRestrictions)
        p.putBoolean("cp_bypass_digest", cp.bypassDigest)
        p.putBoolean("cp_bypass_exact_sig_match", cp.bypassExactSigMatch)
        p.putBoolean("cp_use_previous_signatures", cp.usePreviousSignatures)
        p.putBoolean("cp_allow_hidden_apis_for_system_apps", cp.allowHiddenApisForSystemApps)
        p.putBoolean("cp_bypass_shared_user", cp.bypassSharedUser)
        p.putBoolean("cp_disable_verification_agent", cp.disableVerificationAgent)
        p.putBoolean("cp_disable_developer_verification", cp.disableDeveloperVerification)
        p.putBoolean("cp_disable_hyperos_adb_install_restrictions", cp.disableHyperosAdbInstallRestrictions)
        p.putBoolean("cp_bypass_block", cp.bypassBlock)

        val tc = s.themeCrack
        p.putBoolean("tc_enabled", tc.enabled)
        p.putBoolean("tc_theme_store", tc.themeStore)
        p.putBoolean("tc_personal_assistant", tc.personalAssistant)
        p.putBoolean("tc_launcher", tc.launcher)
        p.putBoolean("tc_system_drm", tc.systemDrm)
        p.putBoolean("tc_large_icon_rights", tc.largeIconRights)

        p.putBoolean("xposed_force_default_installer", s.xposedForceDefaultInstaller)
        p.putBoolean("xposed_auto_approve_sessions", s.xposedAutoApproveSessions)

        var scopes = profiles.filter { it.autoApproveSession }.flatMap { it.scopes }.toSet()
        if (s.installWithoutUserAction) scopes = scopes + App.instance.packageName
        p.putString("auto_approve_scopes", scopes.joinToString(","))
        p.putBoolean("blacklist_enabled", true)
        p.putString("blacklist_packages", s.blacklistPackages.joinToString(",") { it.packageName })
        p.putString("blacklist_shared_uids", s.blacklistSharedUids.joinToString(",") { it.uidValue })
        p.commit()

        try {
            val f = File(App.instance.applicationInfo.dataDir, "shared_prefs/$FILE.xml")
            f.setReadable(true, false)
            f.parentFile?.setExecutable(true, false)
            File(App.instance.applicationInfo.dataDir).setExecutable(true, false)
        } catch (_: Exception) {
        }
    }
}
