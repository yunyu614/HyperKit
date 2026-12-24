package com.hyperkit.module.xposed

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile

/**
 * 轻量 DEX 扫描器：在 APK 的 dex 文件中找出使用了指定字符串常量的方法（类名 + 方法名）。
 * 用于定位混淆后的主题商店大图标授权方法。
 */
object DexStringFinder {
    data class MethodRef(val className: String, val methodName: String)

    fun findMethods(apkPath: String, strings: Set<String>, requireAll: Boolean = false): List<MethodRef> {
        val dexFiles = ArrayList<ByteArray>()
        try {
            ZipFile(File(apkPath)).use { zip ->
                var i = 1
                while (true) {
                    val name = if (i == 1) "classes.dex" else "classes$i.dex"
                    val e = zip.getEntry(name) ?: break
                    dexFiles += zip.getInputStream(e).readBytes()
                    i++
                }
            }
        } catch (_: Exception) {
            return emptyList()
        }
        return dexFiles.flatMap { scanDex(it, strings, requireAll) }
    }

    internal fun scanDex(dex: ByteArray, targets: Set<String>, requireAll: Boolean): List<MethodRef> {
        if (dex.size < 112) return emptyList()
        val buf = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN)
        val stringIdsSize = buf.getInt(56)
        val stringIdsOff = buf.getInt(60)
        val typeIdsOff = buf.getInt(68)
        val methodIdsOff = buf.getInt(92)
        val classDefsSize = buf.getInt(96)
        val classDefsOff = buf.getInt(100)
        fun u32(pos: Int) = buf.getInt(pos)
        fun u16(pos: Int) = buf.getShort(pos).toInt() and 0xFFFF

        // 1. 建立目标字符串索引
        val targetIdx = HashSet<Int>()
        for (i in 0 until stringIdsSize) {
            val off = u32(stringIdsOff + i * 4)
            val s = readString(dex, off) ?: continue
            if (s in targets) targetIdx += i
        }
        if (targetIdx.isEmpty()) return emptyList()
        if (requireAll && targetIdx.size < targets.size) return emptyList()

        fun typeName(typeIdx: Int): String {
            val strIdx = u32(typeIdsOff + typeIdx * 4)
            return (readString(dex, u32(stringIdsOff + strIdx * 4)) ?: "?").let {
                if (it.startsWith("L")) it.trim('L', ';').replace('/', '.') else it
            }
        }

        fun methodName(methodIdx: Int): String {
            val nameIdx = u32(methodIdsOff + methodIdx * 8 + 4)
            return readString(dex, u32(stringIdsOff + nameIdx * 4)) ?: "?"
        }

        // 2. 遍历 class_def → class_data → direct_methods & virtual_methods（两组 methodIdx 均从 0 独立累加）
        val found = ArrayList<MethodRef>()
        var p = classDefsOff
        for (c in 0 until classDefsSize) {
            val classIdx = u32(p)
            val classDataOff = u32(p + 24)
            p += 32
            if (classDataOff == 0) continue
            var q = classDataOff
            val staticFields = readUleb(dex, q).also { q = it.second }.first
            val instanceFields = readUleb(dex, q).also { q = it.second }.first
            val directMethods = readUleb(dex, q).also { q = it.second }.first
            val virtualMethods = readUleb(dex, q).also { q = it.second }.first
            repeat(staticFields + instanceFields) {
                readUleb(dex, q).also { q = it.second }
                readUleb(dex, q).also { q = it.second }
            }

            fun scanMethodGroup(count: Int) {
                var methodIdx = 0
                for (m in 0 until count) {
                    val diff = readUleb(dex, q).also { q = it.second }.first
                    methodIdx += diff
                    readUleb(dex, q).also { q = it.second } // access_flags
                    val codeOff = readUleb(dex, q).also { q = it.second }.first
                    if (codeOff == 0 || codeOff + 16 > dex.size) continue
                    val insnsSize = u32(codeOff + 12)
                    val insnsStart = codeOff + 16
                    if (insnsSize <= 0 || insnsStart + insnsSize * 2 > dex.size) continue
                    val used = HashSet<Int>()
                    var pc = 0
                    while (pc < insnsSize) {
                        val unitPos = insnsStart + pc * 2
                        val unit = u16(unitPos)
                        val op = unit and 0xFF
                        when (op) {
                            0x1a -> if (pc + 1 < insnsSize) {
                                val idx = u16(unitPos + 2)
                                if (idx in targetIdx) used += idx
                            }
                            0x1b -> if (pc + 2 < insnsSize) {
                                val idx = u32(unitPos + 2)
                                if (idx in targetIdx) used += idx
                            }
                        }
                        val w = insnWidth(unit, dex, unitPos).coerceAtLeast(1)
                        pc += w
                    }
                    if (used.isNotEmpty() && (!requireAll || used.size == targets.size)) {
                        found += MethodRef(typeName(classIdx), methodName(methodIdx))
                    }
                }
            }

            scanMethodGroup(directMethods)
            scanMethodGroup(virtualMethods)
        }
        return found
    }

    private fun readString(dex: ByteArray, off: Int): String? = try {
        var p = off
        var shift = 0
        var b: Int
        do {
            b = dex[p++].toInt()
            shift += 7
        } while (b and 0x80 != 0)
        var end = p
        while (end < dex.size && dex[end].toInt() != 0) end++
        String(dex, p, end - p, Charsets.UTF_8)
    } catch (_: Throwable) {
        null
    }

    private fun readUleb(dex: ByteArray, start: Int): Pair<Int, Int> {
        var p = start
        var shift = 0
        var result = 0
        var b: Int
        do {
            b = dex[p++].toInt()
            result = result or ((b and 0x7f) shl shift)
            shift += 7
        } while (b and 0x80 != 0)
        return result to p
    }

    /** 指令长度（16 位单元数），按 Dalvik opcode 格式表计算 */
    private fun insnWidth(unit: Int, dex: ByteArray, pos: Int): Int {
        val op = unit and 0xFF
        if (op == 0x00) {
            return when (unit) {
                0x0100 -> if (pos + 4 <= dex.size) u16At(dex, pos + 2) * 2 + 4 else 1
                0x0200 -> if (pos + 4 <= dex.size) u16At(dex, pos + 2) * 4 + 2 else 1
                0x0300 -> if (pos + 8 <= dex.size) {
                    val ew = u16At(dex, pos + 2)
                    val size = u32At(dex, pos + 4)
                    (ew * size + 1) / 2 + 4
                } else 1
                else -> 1
            }
        }
        return when (op) {
            0x01, 0x04, 0x07, in 0x0a..0x12, 0x1d, 0x1e, 0x21, 0x27, 0x28, in 0x7b..0x8f, in 0xb0..0xcf -> 1
            0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1c, 0x1f, 0x20, 0x22, 0x23, 0x29 -> 2
            0x03, 0x06, 0x09, 0x14, 0x17, 0x1b, 0x24, 0x25, 0x26, 0x2a, 0x2b, 0x2c -> 3
            0x18 -> 5
            in 0x2d..0x3d -> 2
            in 0x44..0x6d -> 2
            in 0x6e..0x72, in 0x74..0x78 -> 3
            in 0x90..0xaf, in 0xd0..0xe2 -> 2
            0xfa, 0xfb -> 4
            0xfc, 0xfd -> 3
            0xfe, 0xff -> 2
            else -> 1
        }
    }

    private fun u16At(d: ByteArray, p: Int) = ((d[p + 1].toInt() and 0xFF) shl 8) or (d[p].toInt() and 0xFF)
    private fun u32At(d: ByteArray, p: Int) =
        (d[p].toInt() and 0xFF) or ((d[p + 1].toInt() and 0xFF) shl 8) or ((d[p + 2].toInt() and 0xFF) shl 16) or ((d[p + 3].toInt() and 0xFF) shl 24)
}
