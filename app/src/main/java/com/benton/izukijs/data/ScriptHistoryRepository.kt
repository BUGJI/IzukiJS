package com.benton.izukijs.data

import android.content.Context
import com.benton.izukijs.core.storage.AtomicFile
import java.io.File
import java.io.IOException

/** 一条脚本历史版本。 */
data class ScriptVersion(
    val file: File,
    val timestamp: Long,
    val size: Long,
)

/**
 * 脚本版本历史。每次落盘前把旧内容留档到应用私有目录，便于误删 / 改坏后恢复。
 *
 * 自动保存较频繁，因此默认做时间节流（[MIN_INTERVAL_MS]），只在内容变化且距离上一条
 * 历史超过该间隔时记录；手动恢复前会调用 [record] 的 force 参数强制留档。
 * 每个脚本最多保留 [MAX_VERSIONS] 条。
 */
class ScriptHistoryRepository internal constructor(filesDir: File) {

    constructor(context: Context) : this(context.filesDir)

    private val root = File(filesDir, HISTORY_DIR)

    /** 留档失败返回 false，恢复版本前必须检查。正常节流或已有相同快照视为成功。 */
    @Synchronized
    fun record(scriptId: String, content: String, force: Boolean = false): Boolean {
        if (content.isEmpty() || !force && content.isBlank()) return true
        return try {
            val dir = dirFor(scriptId)
            val latest = listVersions(dir).firstOrNull()
            var stamp = System.currentTimeMillis()
            if (latest != null) {
                // 自动保存的常见路径无需读取上一份完整脚本。
                if (!force && stamp - latest.timestamp < MIN_INTERVAL_MS) return true
                if (readOrNull(latest) == content) return true
                // 时钟回拨或同毫秒连续留档时，新备份仍须排在最前，避免立即被容量清理。
                if (stamp <= latest.timestamp) {
                    if (latest.timestamp == Long.MAX_VALUE) return false
                    stamp = latest.timestamp + 1
                }
            }
            while (File(dir, "$stamp.js").exists()) {
                if (stamp == Long.MAX_VALUE) return false
                stamp++
            }
            AtomicFile.writeText(File(dir, "$stamp.js"), content)
            trim(dir)
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    fun list(scriptId: String): List<ScriptVersion> = listVersions(dirFor(scriptId))

    fun read(version: ScriptVersion): String = readOrNull(version).orEmpty()

    /** 读取失败返回 null，与“合法的空文件”区分开。 */
    fun readOrNull(version: ScriptVersion): String? =
        runCatching { version.file.readText() }.getOrNull()

    /** 历史对话框只显示首行开头。避免为每个版本分配整个文件或超长首行。 */
    internal fun readPreview(version: ScriptVersion): String = try {
        version.file.bufferedReader().use { reader ->
            buildString(PREVIEW_LENGTH) {
                while (length < PREVIEW_LENGTH) {
                    val next = reader.read()
                    if (next == -1 || next == '\r'.code || next == '\n'.code) break
                    append(next.toChar())
                }
                if (lastOrNull()?.isHighSurrogate() == true) deleteCharAt(lastIndex)
            }
        }
    } catch (_: IOException) {
        ""
    } catch (_: SecurityException) {
        ""
    }

    @Synchronized
    fun deleteFor(scriptId: String) {
        runCatching { dirFor(scriptId).deleteRecursively() }
    }

    @Synchronized
    fun move(oldId: String, newId: String) {
        val from = dirFor(oldId)
        if (!from.exists()) return
        val to = dirFor(newId)
        // 同一脚本不需要迁移。
        if (from == to) return
        runCatching {
            to.parentFile?.mkdirs()
            if (to.exists()) to.deleteRecursively()
            from.renameTo(to)
        }
    }

    // 旧版把中文、路径分隔符等都换成下划线，因而连原本带下划线的名字也无法唯一归属。
    // 仅原样复用没有歧义的目录。其余用完整 id 的摘要限长，前缀不在旧版字符集中。
    private fun dirFor(scriptId: String): File {
        val key = if (scriptId != "." && scriptId != ".." && UNAMBIGUOUS_ID.matches(scriptId)) {
            scriptId
        } else {
            "~" + ScriptRepository.sha256(scriptId)
        }
        return File(root, key)
    }

    /** 旧版共享记录只供显式查看和恢复，不参与节流、修剪、迁移和删除。 */
    internal fun sharedLegacyVersions(scriptId: String): List<ScriptVersion> {
        val key = scriptId.replace(LEGACY_REPLACEMENT, "_")
        if ('_' !in key || key.length > 255) return emptyList()
        return listVersions(File(root, key))
    }

    private fun listVersions(dir: File): List<ScriptVersion> = dir
        .listFiles { file -> file.isFile && file.name.endsWith(".js") && file.length() > 0L }
        .orEmpty()
        .map { file ->
            ScriptVersion(
                file = file,
                timestamp = file.nameWithoutExtension.toLongOrNull() ?: file.lastModified(),
                size = file.length(),
            )
        }
        .sortedByDescending { it.timestamp }

    private fun trim(dir: File) {
        listVersions(dir).drop(MAX_VERSIONS).forEach { runCatching { it.file.delete() } }
    }

    private companion object {
        val UNAMBIGUOUS_ID = Regex("[A-Za-z0-9.-]{1,255}")
        val LEGACY_REPLACEMENT = Regex("[^A-Za-z0-9._-]")
        const val HISTORY_DIR = "script_history"
        const val PREVIEW_LENGTH = 80
        const val MAX_VERSIONS = 20

        /** 自动保存的留档间隔：10 分钟。 */
        const val MIN_INTERVAL_MS = 10L * 60L * 1000L
    }
}
