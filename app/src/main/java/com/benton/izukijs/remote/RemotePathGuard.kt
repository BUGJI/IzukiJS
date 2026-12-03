package com.benton.izukijs.remote

import java.io.File

/**
 * 文件路径解析与越界防护。
 *
 * 只允许落在预先登记的 scope 根目录内；通过 canonicalPath 处理 `..` 与符号链接逃逸，
 * 并拒绝应用配置 / 凭据 / 审计文件，避免文件 API 绕过 settings 或 scripts 授权。
 */
class RemotePathGuard(private val roots: Map<String, File>) {

    sealed interface Result {
        data class Ok(val scope: String, val file: File) : Result
        data class Error(val code: String, val message: String) : Result
    }

    fun resolve(scopeRaw: String?, pathRaw: String?): Result {
        val raw = pathRaw?.trim().orEmpty()
        if (raw.contains('\u0000')) return denied("路径包含非法字符")
        if (raw.length > MAX_PATH) return denied("路径过长")

        val requestedScope = scopeRaw?.trim()?.takeIf { it.isNotEmpty() }
        val rootEntry: Pair<String, File> = if (requestedScope != null) {
            val root = roots[requestedScope]
                ?: return Result.Error("invalid_argument", "未知文件作用域：$requestedScope")
            requestedScope to root
        } else {
            if (raw.isEmpty() || !File(raw).isAbsolute) {
                return Result.Error("invalid_argument", "相对路径需要 scope")
            }
            val absolute = runCatching { File(raw).canonicalFile }.getOrNull()
                ?: return denied("路径无法解析")
            roots.entries
                .map { it.key to it.value.canonicalFile }
                .filter { (_, root) -> contains(root, absolute) }
                .maxByOrNull { (_, root) -> root.path.length }
                ?: return denied("路径不在允许的作用域内")
        }

        val root = runCatching { rootEntry.second.canonicalFile }.getOrNull()
            ?: return Result.Error("unavailable", "作用域根目录不可用")
        val target = runCatching {
            if (File(raw).isAbsolute) File(raw).canonicalFile else File(root, raw).canonicalFile
        }.getOrNull() ?: return denied("路径无法解析")

        if (!contains(root, target)) return denied("路径越界")
        val relative = runCatching { target.relativeTo(root) }.getOrNull()
            ?: return denied("路径无法解析")
        if (denied(rootEntry.first, relative)) {
            return denied("路径命中受保护文件")
        }
        return Result.Ok(rootEntry.first, target)
    }

    fun root(scope: String): File? = roots[scope]

    fun isDenied(scope: String, file: File): Boolean {
        val root = roots[scope]?.canonicalFile ?: return true
        val canonical = runCatching { file.canonicalFile }.getOrNull() ?: return true
        if (!contains(root, canonical)) return true
        return denied(scope, canonical.relativeTo(root))
    }

    private fun contains(root: File, target: File): Boolean =
        target == root || target.path.startsWith(root.path + File.separator)

    private fun denied(scope: String, relative: File): Boolean {
        if (relative.path.isBlank()) return false
        val segments = relative.path.split(File.separatorChar).filter { it.isNotEmpty() }
        if (segments.any { it in DENIED_SEGMENTS }) return true
        val name = segments.lastOrNull().orEmpty()
        if (name in DENIED_FILES) return true
        if (name.startsWith("izuki_remote")) return true
        if (name.startsWith(".izuki-upload-")) return true
        if (DENIED_SUFFIXES.any { name.endsWith(it, ignoreCase = true) }) return true
        // app 作用域额外保护配置与脚本索引；scripts/projects 只按通用规则。
        if (scope == "app" && name in APP_DENIED_FILES) return true
        // scripts / projects 必须走独立作用域，否则 files.write 可以绕过 scripts 授权直接删改脚本。
        if (scope == "app" && segments.firstOrNull() in APP_PROTECTED_DIRS) return true
        return false
    }

    private fun denied(message: String): Result =
        Result.Error("path_denied", message)

    private companion object {
        const val MAX_PATH = 4096
        val DENIED_SEGMENTS = setOf("shared_prefs", "databases")
        val DENIED_FILES = setOf("adb_identity.enc")
        val APP_PROTECTED_DIRS = setOf("scripts", "projects")
        val APP_DENIED_FILES = setOf(
            "global_env.json",
            "script_env.json",
            "schedules.json",
            "flows.json",
            "subscriptions.json",
            "mcp_audit.jsonl",
            "remote_audit.jsonl",
        )
        val DENIED_SUFFIXES = listOf(".key", ".p12", ".pem")
    }
}
