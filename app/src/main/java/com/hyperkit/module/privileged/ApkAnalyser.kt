package com.hyperkit.module.privileged

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import com.hyperkit.module.App
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.jar.JarFile
import java.util.zip.ZipFile

/** 待安装的单个 APK 文件（已解析） */
data class ApkEntry(
    val file: File,
    val displayName: String,
    val splitName: String?,
    val isBase: Boolean,
    val info: PackageInfo?,
    val sizeBytes: Long,
    val sha256: String?,
    val certDigests: Set<String>,
    val signerSubjects: List<String>,
    val signatureSchemes: List<String>,
    val verificationError: String? = null,
) {
    val label: String? get() = info?.applicationInfo?.loadLabel(App.instance.packageManager)?.toString()
    val packageName: String? get() = info?.packageName
    val versionName: String? get() = info?.versionName
    @Suppress("DEPRECATION")
    val longVersionCode: Long get() = if (Build.VERSION.SDK_INT >= 28) info?.longVersionCode ?: 0 else (info?.versionCode ?: 0).toLong()
}

data class MagiskModuleInfo(
    val id: String,
    val name: String,
    val version: String,
    val author: String,
    val description: String,
    val zipFile: File,
)

/** 解析结果：一组待安装文件 */
data class AnalyseResult(
    val entries: List<ApkEntry>,
    val module: MagiskModuleInfo?,
    val unsupported: List<String>,
    val errors: List<String>,
) {
    val baseEntries: List<ApkEntry> get() = entries.filter { it.isBase }
    val packageName: String? get() = baseEntries.firstOrNull()?.packageName ?: entries.firstOrNull()?.packageName
}

object ApkAnalyser {
    private val pm: PackageManager get() = App.instance.packageManager

    /** 把输入 Uri 解析成本地文件（复制到缓存目录） */
    fun materialize(context: Context, uris: List<Uri>, cacheDir: File): List<File> {
        cacheDir.mkdirs()
        return uris.mapNotNull { uri ->
            try {
                val name = queryDisplayName(context, uri) ?: "install_${System.currentTimeMillis()}.apk"
                var safe = name.replace(Regex("[/\\\\:*?\"<>|\\s]+"), "_")
                val lower = safe.lowercase()
                if (!lower.endsWith(".apk") && !lower.endsWith(".apks") && !lower.endsWith(".xapk") && !lower.endsWith(".apkm") && !lower.endsWith(".zip")) {
                    safe += ".apk"
                }
                val out = File(cacheDir, "${System.nanoTime()}_$safe")
                if (uri.scheme == "file") {
                    val src = File(uri.path ?: return@mapNotNull null)
                    if (src.exists()) src.copyTo(out, overwrite = true) else return@mapNotNull null
                } else {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        out.outputStream().use { input.copyTo(it) }
                    } ?: return@mapNotNull null
                }
                out
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun queryDisplayName(context: Context, uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    } catch (_: Exception) {
        null
    }

    /** 尝试将 content:// 或 file:// Uri 还原为真实本地文件路径，供“安装后删除安装包”使用 */
    fun resolveRealPath(context: Context, uri: Uri): String? {
        if (uri.scheme == "file") return uri.path
        // 1. 查询 MediaStore _data 列
        try {
            context.contentResolver.query(uri, arrayOf("_data"), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex("_data")
                    if (idx >= 0) {
                        val p = c.getString(idx)
                        if (!p.isNullOrBlank() && p.startsWith("/")) return p
                    }
                }
            }
        } catch (_: Exception) {
        }
        // 2. 常见 FileProvider / ExternalStorage Documents Uri 路径解析
        val path = uri.path ?: return null
        val authority = uri.authority ?: ""
        if (authority == "com.android.externalstorage.documents") {
            val docId = runCatching { android.provider.DocumentsContract.getDocumentId(uri) }.getOrNull()
            if (docId != null && docId.startsWith("primary:")) {
                return "/storage/emulated/0/" + docId.removePrefix("primary:")
            }
        }
        // FileProvider 常见前缀：/external_files/... /root/... /storage/emulated/0/...
        val markers = listOf("/storage/emulated/", "/sdcard/")
        for (m in markers) {
            val idx = path.indexOf(m)
            if (idx >= 0) return path.substring(idx)
        }
        val providerPrefixes = listOf("/external_files/", "/external_storage_root/", "/external/", "/my_images/", "/download/", "/files_root/")
        for (prefix in providerPrefixes) {
            if (path.startsWith(prefix)) {
                val candidate = "/storage/emulated/0/" + path.removePrefix(prefix)
                if (File(candidate).exists()) return candidate
            }
        }
        return null
    }

    /**
     * 判断一个文件是单个 APK、APKS/XAPK/ZIP 组合包还是 Magisk 模块。
     * 注意：APK 本质也是 ZIP 文件，因此必须先判断是否为 APK（后缀 .apk 或包内含 AndroidManifest.xml）！
     */
    fun classifyArchive(file: File): ArchiveKind {
        if (!isZip(file)) return ArchiveKind.UNSUPPORTED
        return try {
            ZipFile(file).use { zip ->
                if (zip.getEntry("AndroidManifest.xml") != null) return ArchiveKind.APK
                if (zip.getEntry("module.prop") != null) return ArchiveKind.MAGISK_MODULE
                val hasNestedApks = zip.entries().asSequence().any { !it.isDirectory && it.name.endsWith(".apk", true) && !it.name.startsWith("META-INF/") }
                if (hasNestedApks) ArchiveKind.APK_BUNDLE else ArchiveKind.UNSUPPORTED
            }
        } catch (_: Exception) {
            if (file.name.endsWith(".apk", true)) ArchiveKind.APK else ArchiveKind.UNSUPPORTED
        }
    }

    enum class ArchiveKind { APK, APK_BUNDLE, MAGISK_MODULE, UNSUPPORTED }

    /** 解析文件列表：APK 直接解析；APKS/XAPK/APKM/ZIP 解包出 APK 或识别 Magisk 模块 */
    fun analyse(files: List<File>, workDir: File): AnalyseResult {
        val entries = ArrayList<ApkEntry>()
        val unsupported = ArrayList<String>()
        val errors = ArrayList<String>()
        var module: MagiskModuleInfo? = null
        val multiFile = files.size > 1
        for (f in files) {
            try {
                when (classifyArchive(f)) {
                    ArchiveKind.APK -> entries += parseApk(f, fromBundle = multiFile)
                    ArchiveKind.MAGISK_MODULE -> ZipFile(f).use { zip -> module = parseModule(f, zip) }
                    ArchiveKind.APK_BUNDLE -> ZipFile(f).use { zip ->
                        val apkNames = zip.entries().asSequence()
                            .filter { !it.isDirectory && it.name.endsWith(".apk", true) && !it.name.startsWith("META-INF/") }
                            .map { it.name }.toList()
                        workDir.mkdirs()
                        val extracted = apkNames.map { n -> extract(zip, n, File(workDir, sanitize(n))) }
                        val parsed = extracted.map { parseApk(it, fromBundle = true) }
                        // 如果 bundle 里没有任何一个被标为 base，选体积最大或含 applicationInfo 的作为主包
                        if (parsed.isNotEmpty() && parsed.none { it.isBase }) {
                            val best = parsed.maxByOrNull { it.sizeBytes }!!
                            entries += parsed.map { if (it === best) it.copy(isBase = true, splitName = null) else it }
                        } else {
                            entries += parsed
                        }
                    }
                    ArchiveKind.UNSUPPORTED -> unsupported += f.name
                }
            } catch (e: Exception) {
                errors += "${f.name}: ${e.message}"
            }
        }
        // 多文件直接传入且均未被识别为 base 时，至少把首个/最大的标记为主包
        if (entries.isNotEmpty() && entries.none { it.isBase }) {
            val bestIdx = entries.indices.maxByOrNull { entries[it].sizeBytes } ?: 0
            entries[bestIdx] = entries[bestIdx].copy(isBase = true, splitName = null)
        }
        return AnalyseResult(entries, module, unsupported, errors)
    }

    fun isZip(f: File): Boolean = try {
        java.io.RandomAccessFile(f, "r").use { raf ->
            if (raf.length() < 4) return false
            val sig = ByteArray(4)
            raf.seek(0)
            raf.readFully(sig)
            sig[0] == 0x50.toByte() && sig[1] == 0x4B.toByte() &&
                (sig[2] == 0x03.toByte() || sig[2] == 0x05.toByte() || sig[2] == 0x07.toByte())
        }
    } catch (_: Exception) {
        false
    }

    private fun sanitize(n: String) = n.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")

    private fun extract(zip: ZipFile, name: String, out: File): File {
        zip.getInputStream(zip.getEntry(name)).use { input -> out.outputStream().use { input.copyTo(it) } }
        return out
    }

    private fun parseModule(f: File, zip: ZipFile): MagiskModuleInfo {
        val props = zip.getInputStream(zip.getEntry("module.prop")).bufferedReader().readLines()
            .mapNotNull { l -> l.split("=", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim() to it[1].trim() } }
            .toMap()
        return MagiskModuleInfo(
            props["id"] ?: f.nameWithoutExtension,
            props["name"] ?: f.nameWithoutExtension,
            props["version"] ?: "?",
            props["author"] ?: "?",
            props["description"] ?: "",
            f,
        )
    }

    /** 解析单个 APK：清单、签名、分包判定 */
    @Suppress("DEPRECATION")
    fun parseApk(file: File, fromBundle: Boolean = false): ApkEntry {
        val flags = PackageManager.GET_ACTIVITIES or PackageManager.GET_PERMISSIONS or PackageManager.GET_META_DATA or
            (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES)
        var info: PackageInfo? = null
        var error: String? = null
        try {
            info = pm.getPackageArchiveInfo(file.absolutePath, flags)
            info?.applicationInfo?.let { ai ->
                ai.sourceDir = file.absolutePath
                ai.publicSourceDir = file.absolutePath
            }
        } catch (e: Exception) {
            error = e.message
        }
        if (info == null) {
            info = try {
                pm.getPackageArchiveInfo(file.absolutePath, 0)?.also { pi ->
                    pi.applicationInfo?.let { ai ->
                        ai.sourceDir = file.absolutePath
                        ai.publicSourceDir = file.absolutePath
                    }
                }
            } catch (_: Exception) {
                null
            }
        }
        val sig = extractSignatures(file, info)
        val splitName = inferSplitName(file.name, fromBundle)
        val isBase = !fromBundle || splitName == null
        return ApkEntry(
            file = file,
            displayName = file.name,
            splitName = splitName,
            isBase = isBase,
            info = info,
            sizeBytes = file.length(),
            sha256 = null,
            certDigests = sig.first,
            signerSubjects = sig.second,
            signatureSchemes = sig.third,
            verificationError = error ?: sig.fourth,
        )
    }

    internal fun inferSplitName(fileName: String, fromBundle: Boolean): String? {
        if (!fromBundle) return null
        val lower = fileName.lowercase()
        if (lower == "base.apk" || lower == "base-master.apk") return null
        if (lower.startsWith("split_") || lower.startsWith("config.") || lower.contains(".config.") || lower.startsWith("base-")) {
            return fileName.substringBeforeLast(".apk", fileName)
        }
        return null
    }

    /** 提取签名证书摘要：优先 PackageManager SigningInfo，其次 JAR v1 证书 */
    @Suppress("DEPRECATION")
    private fun extractSignatures(file: File, info: PackageInfo?): Quad<Set<String>, List<String>, List<String>, String?> {
        val digests = LinkedHashSet<String>()
        val subjects = ArrayList<String>()
        val schemes = ArrayList<String>()
        var error: String? = null
        if (Build.VERSION.SDK_INT >= 28 && info?.signingInfo != null) {
            val si = info.signingInfo!!
            val sigs: Array<Signature> = if (si.hasMultipleSigners()) si.apkContentsSigners else (si.signingCertificateHistory ?: si.apkContentsSigners)
            sigs.forEach { s ->
                digests += sha256(s.toByteArray())
                subjects += subjectOf(s) ?: "signer"
            }
            schemes += "APK Signature Scheme v2/v3"
        } else if (info?.signatures != null) {
            val legacy = info.signatures ?: emptyArray()
            legacy.forEach {
                digests += sha256(it.toByteArray())
                subjects += subjectOf(it) ?: "signer"
            }
            schemes += "JAR signature"
        }
        // JAR v1 签名检查（无需 sun.security.pkcs）
        try {
            JarFile(file, true).use { jar ->
                val manifestEntry = jar.getJarEntry("AndroidManifest.xml")
                if (manifestEntry != null) {
                    jar.getInputStream(manifestEntry).use { it.readBytes() }
                    val certs = manifestEntry.certificates
                    if (!certs.isNullOrEmpty()) {
                        schemes += "JAR signature (v1)"
                        certs.forEach { c ->
                            digests += sha256(c.encoded)
                            if (c is X509Certificate) subjects += c.subjectX500Principal.name
                        }
                    }
                }
            }
        } catch (_: Exception) {
        }
        if (digests.isEmpty()) error = "证书缺失"
        return Quad(digests, subjects.distinct(), schemes.distinct(), error)
    }

    private fun subjectOf(sig: Signature): String? = try {
        val cf = java.security.cert.CertificateFactory.getInstance("X.509")
        val cert = cf.generateCertificate(sig.toByteArray().inputStream()) as X509Certificate
        cert.subjectX500Principal.name
    } catch (_: Throwable) {
        null
    }

    fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02X".format(it) }

    /** 已安装应用的签名摘要 */
    @Suppress("DEPRECATION")
    fun installedSignatures(packageName: String): Pair<Set<String>, PackageInfo?> = try {
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val pi = pm.getPackageInfo(packageName, flags)
        val sigs = if (Build.VERSION.SDK_INT >= 28) pi.signingInfo?.apkContentsSigners ?: emptyArray() else pi.signatures ?: emptyArray()
        sigs.map { sha256(it.toByteArray()) }.toSet() to pi
    } catch (_: Exception) {
        emptySet<String>() to null
    }

    fun installedHistory(packageName: String): Set<String> = try {
        if (Build.VERSION.SDK_INT >= 28) {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
                .signingInfo?.signingCertificateHistory?.map { sha256(it.toByteArray()) }?.toSet() ?: emptySet()
        } else {
            emptySet()
        }
    } catch (_: Exception) {
        emptySet()
    }

    fun loadIcon(info: PackageInfo?): Drawable? = try { info?.applicationInfo?.loadIcon(pm) } catch (_: Throwable) { null }
    fun loadInstalledIcon(packageName: String): Drawable? = try { pm.getApplicationIcon(packageName) } catch (_: Throwable) { null }
    fun isInstalled(packageName: String): PackageInfo? = try { pm.getPackageInfo(packageName, 0) } catch (_: Exception) { null }

    /** Xposed 模块检测 */
    fun xposedModuleInfo(info: PackageInfo?): Map<String, Any?>? {
        val md = info?.applicationInfo?.metaData ?: return null
        if (!md.containsKey("xposedmodule") || !md.getBoolean("xposedmodule", false)) return null
        return mapOf(
            "minVersion" to md.getInt("xposedminversion", -1),
            "description" to (md.getString("xposeddescription") ?: ""),
            "scope" to md.getInt("xposedscope", -1),
        )
    }

    /** 与已安装应用的签名比对 */
    fun compareSignature(apk: ApkEntry): SignatureComparison {
        val pkg = apk.packageName ?: return SignatureComparison.UNKNOWN
        val (installed, _) = installedSignatures(pkg)
        if (installed.isEmpty()) return SignatureComparison.NEW_INSTALL
        if (apk.certDigests.isEmpty()) return SignatureComparison.UNKNOWN
        if (apk.certDigests.all { it in installed }) return SignatureComparison.MATCH
        val history = installedHistory(pkg)
        if (history.isNotEmpty() && apk.certDigests.any { it in history }) return SignatureComparison.ROTATION
        return SignatureComparison.MISMATCH
    }

    fun sha256File(f: File): String = sha256(f.readBytes())

    /** 判断 APK 集合内签名是否一致（base 与 splits） */
    fun splitsMatch(entries: List<ApkEntry>): List<ApkEntry> {
        val base = entries.firstOrNull { it.isBase } ?: return emptyList()
        return entries.filter {
            !it.isBase && it.certDigests.isNotEmpty() && base.certDigests.isNotEmpty() &&
                it.certDigests.intersect(base.certDigests).isEmpty()
        }
    }

    data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)
}

enum class SignatureComparison { MATCH, MISMATCH, ROTATION, NEW_INSTALL, UNKNOWN }

/** 读取 APK 中声明的权限标签 */
fun permissionLabels(info: PackageInfo?): List<Pair<String, String>> {
    val requested = info?.requestedPermissions ?: return emptyList()
    val pm = App.instance.packageManager
    return requested.map { p ->
        val label = try { pm.getPermissionInfo(p, 0).loadLabel(pm).toString() } catch (_: Exception) { null }
        p to (label ?: p.substringAfterLast('.'))
    }
}

fun copyStream(input: InputStream, out: File) {
    out.outputStream().use { input.copyTo(it) }
}
