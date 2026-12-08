package com.benton.izukijs.remote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import androidx.core.content.ContextCompat
import com.benton.izukijs.data.ScriptStorageRepository
import com.benton.izukijs.runtime.api.ShellApi
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Semaphore
import org.json.JSONArray
import org.json.JSONObject

/**
 * 远程文件管理。
 *
 * 支持 app / scripts / projects / sdcard 四个作用域；路径先经 [RemotePathGuard] 规范化，
 * 上传 / 下载使用 16 字节头的二进制分块（64 KiB）。大文件不经过 JSON/base64，
 * 避免内存翻倍。
 */
class RemoteFileService(
    private val context: Context,
    private val scriptStorage: ScriptStorageRepository,
    private val shellApi: ShellApi,
    private val grantsProvider: () -> Set<RemoteGrant>,
    private val sendBinary: (ByteArray) -> Boolean,
    private val notifySink: (JSONObject) -> Unit,
    private val scope: CoroutineScope,
) {

    private val guard = RemotePathGuard(
        mapOf(
            "app" to context.filesDir,
            "scripts" to scriptStorage.scriptsDir(),
            "projects" to scriptStorage.projectsDir(),
            "sdcard" to externalStorageRoot(),
        ),
    )

    private val uploads = ConcurrentHashMap<Int, UploadState>()
    private val downloads = ConcurrentHashMap<Int, DownloadState>()
    private val nextId = AtomicInteger(1)

    fun handle(method: String, params: JSONObject): JSONObject = when (method) {
        "file.ack" -> onAck(params)
        "file.list" -> list(params)
        "file.stat" -> stat(params)
        "file.read" -> read(params)
        "file.write" -> write(params)
        "file.mkdir" -> mkdir(params)
        "file.rename" -> rename(params)
        "file.copy" -> copyOrMove(params, move = false)
        "file.move" -> copyOrMove(params, move = true)
        "file.delete" -> delete(params)
        "file.upload.init" -> uploadInit(params)
        "file.upload.commit" -> uploadCommit(params)
        "file.download.init" -> downloadInit(params)
        "file.cancel" -> cancel(params)
        "app.install" -> install(params)
        "app.uninstall" -> uninstall(params)
        else -> errorResult("unsupported", "未知文件方法：$method")
    }

    fun onBinary(frame: RemoteBinary.Frame) {
        if (frame.type != RemoteBinary.TYPE_FILE_CHUNK) return
        val state = uploads[frame.channel] ?: return
        synchronized(state) {
            if (frame.seq < state.nextSeq) return // 重传块直接忽略
            if (frame.seq > state.nextSeq) {
                notifyError(state.transferId, "upload", "分块序号不连续：期望 ${state.nextSeq}")
                return
            }
            val nextSize = state.received + frame.payload.size
            if (state.expectedSize > 0 && nextSize > state.expectedSize) {
                cleanupUpload(state)
                notifyError(state.transferId, "upload", "写入超过声明的文件大小")
                return
            }
            val ok = runCatching {
                FileOutputStream(state.temp, true).use { it.write(frame.payload) }
            }.isSuccess
            if (!ok) {
                cleanupUpload(state)
                notifyError(state.transferId, "upload", "写入临时文件失败")
                return
            }
            state.received = nextSize
            state.nextSeq++
            val last = frame.flags and RemoteBinary.FLAG_LAST != 0
            if (state.nextSeq % UPLOAD_ACK_EVERY == 0 || last) {
                notifyAck(state.transferId, state.nextSeq - 1, UPLOAD_ACK_EVERY, "upload")
            }
        }
    }

    fun cancelAll(reason: String) {
        uploads.values.forEach { state ->
            cleanupUpload(state)
        }
        downloads.values.forEach { state ->
            state.job?.cancel()
        }
        uploads.clear()
        downloads.clear()
    }

    // ---- 小文件 / 目录 ----

    private fun list(params: JSONObject): JSONObject {
        val resolved = resolve(params) ?: return lastError
        val result = resolved as RemotePathGuard.Result.Ok
        if (!ensureReadable(result.scope)) return lastError
        val dir = result.file
        if (!dir.isDirectory) return errorResult("not_found", "目录不存在：${dir.absolutePath}")
        val children = dir.listFiles().orEmpty()
            .filterNot { guard.isDenied(result.scope, it) }
            .sortedBy { it.name }
        val array = JSONArray()
        children.take(MAX_LIST_ENTRIES).forEach { child ->
            array.put(
                JSONObject()
                    .put("name", child.name)
                    .put("path", child.absolutePath)
                    .put("dir", child.isDirectory)
                    .put("size", if (child.isDirectory) 0L else child.length())
                    .put("mtime", child.lastModified()),
            )
        }
        return ok()
            .put("path", dir.absolutePath)
            .put("entries", array)
            .put("truncated", children.size > MAX_LIST_ENTRIES)
    }

    private fun stat(params: JSONObject): JSONObject {
        val resolved = resolve(params) ?: return lastError
        val result = resolved as? RemotePathGuard.Result.Ok ?: return lastError
        if (!ensureReadable(result.scope)) return lastError
        val file = result.file
        if (!file.exists()) return errorResult("not_found", "文件不存在：${file.absolutePath}")
        val json = ok()
            .put("path", file.absolutePath)
            .put("dir", file.isDirectory)
            .put("size", if (file.isDirectory) 0L else file.length())
            .put("mtime", file.lastModified())
        if (!file.isDirectory && params.optBoolean("sha256", false)) {
            json.put("sha256", sha256(file))
        }
        return json
    }

    private fun read(params: JSONObject): JSONObject {
        val resolved = resolve(params) ?: return lastError
        val result = resolved as? RemotePathGuard.Result.Ok ?: return lastError
        if (!ensureReadable(result.scope)) return lastError
        val file = result.file
        if (!file.isFile) return errorResult("not_found", "文件不存在或不是普通文件")
        val offset = params.optLong("offset", 0L).coerceAtLeast(0L)
        val length = params.optInt("length", MAX_SMALL_BYTES).coerceIn(1, MAX_SMALL_BYTES)
        val size = file.length()
        if (offset > size) return errorResult("invalid_argument", "offset 超过文件大小")
        val toRead = minOf(length.toLong(), size - offset).toInt()
        val bytes = ByteArray(toRead)
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(offset)
            raf.readFully(bytes)
        }
        val encoding = params.optString("encoding", "base64").lowercase()
        val data = if (encoding == "utf8" || encoding == "utf-8") {
            String(bytes, Charsets.UTF_8)
        } else {
            android.util.Base64.encodeToString(bytes, android.util.Base64.NO_WRAP)
        }
        return ok()
            .put("path", file.absolutePath)
            .put("encoding", if (encoding == "utf8" || encoding == "utf-8") "utf8" else "base64")
            .put("offset", offset)
            .put("read", toRead)
            .put("size", size)
            .put("eof", offset + toRead >= size)
            .put("data", data)
    }

    private fun write(params: JSONObject): JSONObject {
        val resolved = resolve(params) ?: return lastError
        val result = resolved as? RemotePathGuard.Result.Ok ?: return lastError
        if (!ensureWritable(result.scope)) return lastError
        val data = params.optString("data", "")
        if (data.length > MAX_SMALL_BYTES * 2) {
            return errorResult("too_large", "单次写入不能超过 1 MiB")
        }
        val encoding = params.optString("encoding", "base64").lowercase()
        val bytes = runCatching {
            if (encoding == "utf8" || encoding == "utf-8") {
                data.toByteArray(Charsets.UTF_8)
            } else {
                android.util.Base64.decode(data, android.util.Base64.DEFAULT)
            }
        }.getOrElse { return errorResult("invalid_argument", "data 编码不合法") }
        if (bytes.size > MAX_SMALL_BYTES) {
            return errorResult("too_large", "单次写入不能超过 1 MiB")
        }
        val file = result.file
        val expected = params.optString("expected_sha256", "").trim().lowercase()
        if (expected.isNotEmpty() && file.exists() && sha256(file) != expected) {
            return errorResult("stale", "文件已被修改，expected_sha256 不匹配")
        }
        file.parentFile?.mkdirs()
        val append = params.optBoolean("append", false)
        runCatching {
            if (append) {
                FileOutputStream(file, true).use { it.write(bytes) }
            } else {
                file.writeBytes(bytes)
            }
        }.getOrElse { return errorResult("internal", "写入失败：${it.message}", retriable = true) }
        return ok().put("path", file.absolutePath).put("size", file.length())
    }

    private fun mkdir(params: JSONObject): JSONObject {
        val resolved = resolve(params) ?: return lastError
        val result = resolved as? RemotePathGuard.Result.Ok ?: return lastError
        if (!ensureWritable(result.scope)) return lastError
        val file = result.file
        if (file.exists() && !file.isDirectory) {
            return errorResult("invalid_argument", "目标已存在且不是目录")
        }
        val ok = file.mkdirs() || file.isDirectory
        return if (ok) ok().put("path", file.absolutePath) else {
            errorResult("internal", "创建目录失败", retriable = true)
        }
    }

    private fun rename(params: JSONObject): JSONObject {
        val from = resolve(params, "from") ?: return lastError
        val to = resolve(params, "to", "to_scope", defaultScope(params)) ?: return lastError
        val fromPath = from as? RemotePathGuard.Result.Ok ?: return lastError
        val toPath = to as? RemotePathGuard.Result.Ok ?: return lastError
        if (!ensureWritable(fromPath.scope) || !ensureWritable(toPath.scope)) return lastError
        if (fromPath.scope != toPath.scope) {
            return errorResult("invalid_argument", "rename 不支持跨作用域，请使用 move")
        }
        if (isScopeRoot(fromPath.scope, fromPath.file) || isScopeRoot(toPath.scope, toPath.file)) {
            return errorResult("path_denied", "不能重命名作用域根目录")
        }
        if (fromPath.file.isDirectory) {
            val denied = fromPath.file.walkTopDown()
                .firstOrNull { guard.isDenied(fromPath.scope, it) }
            if (denied != null) {
                return errorResult("path_denied", "目录包含受保护文件：${denied.name}")
            }
        }
        val target = toPath.file
        if (target.exists() && !params.optBoolean("overwrite", false)) {
            return errorResult("invalid_argument", "目标已存在，需要 overwrite=true")
        }
        target.parentFile?.mkdirs()
        val moved = runCatching {
            if (target.exists()) target.deleteRecursively()
            fromPath.file.renameTo(target)
        }.getOrDefault(false)
        if (!moved) {
            return errorResult("internal", "重命名失败", retriable = true)
        }
        return ok().put("from", fromPath.file.absolutePath).put("to", target.absolutePath)
    }

    private fun copyOrMove(params: JSONObject, move: Boolean): JSONObject {
        val from = resolve(params, "from") ?: return lastError
        val to = resolve(params, "to", "to_scope", defaultScope(params)) ?: return lastError
        val fromPath = from as? RemotePathGuard.Result.Ok ?: return lastError
        val toPath = to as? RemotePathGuard.Result.Ok ?: return lastError
        if (!ensureReadable(fromPath.scope) || !ensureWritable(toPath.scope)) return lastError
        val source = fromPath.file
        val target = toPath.file
        if (!source.exists()) return errorResult("not_found", "源文件不存在")
        if (isScopeRoot(fromPath.scope, source) || isScopeRoot(toPath.scope, target)) {
            return errorResult("path_denied", "不能复制 / 移动作用域根目录")
        }
        if (source.isDirectory) {
            val denied = source.walkTopDown()
                .firstOrNull { guard.isDenied(fromPath.scope, it) }
            if (denied != null) {
                return errorResult("path_denied", "源目录包含受保护文件：${denied.name}")
            }
        }
        if (target.exists() && !params.optBoolean("overwrite", false)) {
            return errorResult("invalid_argument", "目标已存在，需要 overwrite=true")
        }
        val overwrite = params.optBoolean("overwrite", false)
        val copied = runCatching { copyRecursively(source, target, overwrite) }
            .getOrElse { return errorResult("internal", "复制失败：${it.message}", retriable = true) }
        if (!copied) return errorResult("too_large", "复制内容超过大小上限")
        if (move) {
            val deleted = runCatching { source.deleteRecursively() }.getOrDefault(false)
            if (!deleted) {
                return errorResult("internal", "已复制但删除源文件失败", retriable = true)
            }
        }
        return ok().put("from", source.absolutePath).put("to", target.absolutePath)
    }

    private fun copyRecursively(source: File, target: File, overwrite: Boolean): Boolean {
        if (source.isDirectory) {
            if (!target.exists() && !target.mkdirs()) return false
            var total = 0L
            source.listFiles().orEmpty().forEach { child ->
                val next = File(target, child.name)
                if (next.exists() && !overwrite) return false
                total += if (child.isDirectory) 0L else child.length()
                if (total > MAX_FILE_BYTES) return false
                if (!copyRecursively(child, next, overwrite)) return false
            }
            return true
        }
        target.parentFile?.mkdirs()
        if (target.exists() && !overwrite) return false
        source.copyTo(target, overwrite = true)
        return true
    }

    private fun delete(params: JSONObject): JSONObject {
        val resolved = resolve(params) ?: return lastError
        val result = resolved as? RemotePathGuard.Result.Ok ?: return lastError
        if (!ensureWritable(result.scope)) return lastError
        val file = result.file
        if (!file.exists()) return errorResult("not_found", "文件不存在")
        if (isScopeRoot(result.scope, file)) {
            return errorResult("path_denied", "不能删除作用域根目录")
        }
        if (file.isDirectory) {
            val children = file.listFiles().orEmpty()
            if (children.isNotEmpty() && !params.optBoolean("recursive", false)) {
                return errorResult("invalid_argument", "目录非空，需要 recursive=true")
            }
        }
        val deleted = runCatching { file.deleteRecursively() }.getOrDefault(false)
        return if (deleted) ok().put("deleted", true) else {
            errorResult("internal", "删除失败", retriable = true)
        }
    }

    // ---- 上传 / 下载 ----

    private fun uploadInit(params: JSONObject): JSONObject {
        val resolved = resolve(params) ?: return lastError
        val result = resolved as? RemotePathGuard.Result.Ok ?: return lastError
        if (!ensureWritable(result.scope)) return lastError
        val target = result.file
        if (target.isDirectory) return errorResult("invalid_argument", "目标是目录")
        val size = params.optLong("size", -1L)
        if (size < 0 || size > MAX_FILE_BYTES) {
            return errorResult("too_large", "文件大小超出 2 GiB 上限")
        }
        val overwrite = params.optBoolean("overwrite", false)
        if (target.exists() && !overwrite) {
            return errorResult("invalid_argument", "目标已存在，需要 overwrite=true")
        }
        val offset = params.optLong("offset", 0L).coerceAtLeast(0L)
        val id = newTransferId()
        val temp = File(target.parentFile, ".izuki-upload-$id.part")
        if (offset == 0L) {
            runCatching { temp.delete() }
        } else if (!temp.exists() || temp.length() != offset) {
            return errorResult("stale", "断点偏移与临时文件不一致，请从 0 开始")
        }
        target.parentFile?.mkdirs()
        val state = UploadState(
            transferId = id,
            channelId = id,
            scope = result.scope,
            target = target,
            temp = temp,
            expectedSize = size,
            expectedSha = params.optString("sha256", "").trim().lowercase(),
            overwrite = overwrite,
            received = offset,
        )
        uploads[id] = state
        return ok()
            .put("transfer_id", id)
            .put("channel_id", id)
            .put("chunk_size", CHUNK_SIZE)
            .put("offset", offset)
    }

    private fun uploadCommit(params: JSONObject): JSONObject {
        val id = params.optInt("transfer_id", -1)
        val state = uploads[id] ?: return errorResult("not_found", "上传任务不存在或已过期")
        if (state.expectedSize > 0 && state.received != state.expectedSize) {
            return errorResult("stale", "上传未完成：${state.received}/${state.expectedSize}")
        }
        val actualSha = runCatching { sha256(state.temp) }.getOrNull()
            ?: return errorResult("internal", "读取临时文件失败", retriable = true)
        if (state.expectedSha.isNotEmpty() && actualSha != state.expectedSha) {
            cleanupUpload(state)
            return errorResult("stale", "sha256 校验失败")
        }
        if (state.target.exists() && !state.overwrite) {
            cleanupUpload(state)
            return errorResult("invalid_argument", "目标已存在")
        }
        val moved = runCatching {
            state.target.parentFile?.mkdirs()
            Files.move(
                state.temp.toPath(),
                state.target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        }.recoverCatching {
            Files.move(
                state.temp.toPath(),
                state.target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }.isSuccess
        uploads.remove(id)
        if (!moved) {
            runCatching { state.temp.delete() }
            return errorResult("internal", "提交文件失败", retriable = true)
        }
        return ok()
            .put("path", state.target.absolutePath)
            .put("size", state.target.length())
            .put("sha256", actualSha)
    }

    private fun downloadInit(params: JSONObject): JSONObject {
        val resolved = resolve(params) ?: return lastError
        val result = resolved as? RemotePathGuard.Result.Ok ?: return lastError
        if (!ensureReadable(result.scope)) return lastError
        val file = result.file
        if (!file.isFile) return errorResult("not_found", "文件不存在")
        val size = file.length()
        if (size > MAX_FILE_BYTES) return errorResult("too_large", "文件超过 2 GiB 上限")
        val offset = params.optLong("offset", 0L).coerceIn(0L, size)
        val digest = sha256(file)
        val id = newTransferId()
        val state = DownloadState(
            transferId = id,
            channelId = id,
            file = file,
            size = size,
            sha256 = digest,
        )
        downloads[id] = state
        state.job = scope.launch(Dispatchers.IO) {
            // 等 init 响应先写回，避免二进制块跑在 JSON 响应之前让服务端来不及登记 transfer。
            delay(200)
            streamDownload(state, offset)
        }
        return ok()
            .put("transfer_id", id)
            .put("channel_id", id)
            .put("size", size)
            .put("sha256", digest)
            .put("chunk_size", CHUNK_SIZE)
    }

    private suspend fun streamDownload(state: DownloadState, offset: Long) {
        try {
            RandomAccessFile(state.file, "r").use { raf ->
                raf.seek(offset)
                var seq = 0
                val buffer = ByteArray(CHUNK_SIZE)
                while (true) {
                    val read = raf.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    val last = raf.filePointer >= state.size
                    val acquired = withTimeoutOrNull(DOWNLOAD_ACK_TIMEOUT_MS) {
                        state.semaphore.acquire()
                        true
                    } ?: false
                    if (!acquired) {
                        notifyError(state.transferId, "download", "等待 ack 超时")
                        return
                    }
                    val frame = RemoteBinary.build(
                        type = RemoteBinary.TYPE_FILE_CHUNK,
                        flags = if (last) RemoteBinary.FLAG_LAST else 0,
                        channel = state.channelId,
                        seq = seq,
                        payload = buffer.copyOf(read),
                    )
                    if (!sendBinary(frame)) {
                        notifyError(state.transferId, "download", "发送分块失败")
                        return
                    }
                    seq++
                    if (last) break
                }
            }
            notifySink(
                JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("method", "file.download.done")
                    .put(
                        "params",
                        JSONObject()
                            .put("transfer_id", state.transferId)
                            .put("size", state.size)
                            .put("sha256", state.sha256),
                    ),
            )
        } catch (_: CancellationException) {
            // 服务停止或客户端取消：静默清理。
        } catch (t: Throwable) {
            notifyError(state.transferId, "download", t.message ?: "下载失败")
        } finally {
            downloads.remove(state.transferId)
        }
    }

    private fun onAck(params: JSONObject): JSONObject {
        val id = params.optInt("transfer_id", -1)
        val state = downloads[id] ?: return ok().put("ignored", true)
        val ackSeq = params.optInt("ack_seq", -1)
        if (ackSeq < 0) return ok().put("ignored", true)
        synchronized(state) {
            val delta = ackSeq - state.lastAckSeq
            if (delta > 0) {
                state.lastAckSeq = ackSeq
                repeat(delta) { state.semaphore.release() }
            }
        }
        return ok().put("ack_seq", ackSeq)
    }

    private fun cancel(params: JSONObject): JSONObject {
        val id = params.optInt("transfer_id", -1)
        val direction = params.optString("direction", "").lowercase()
        uploads[id]?.let { state ->
            cleanupUpload(state)
            return ok().put("cancelled", true)
        }
        downloads[id]?.let { state ->
            state.job?.cancel()
            downloads.remove(id)
            return ok().put("cancelled", true)
        }
        return ok().put("cancelled", false).put("direction", direction)
    }

    private fun install(params: JSONObject): JSONObject {
        val resolved = resolve(params) ?: return lastError
        val result = resolved as? RemotePathGuard.Result.Ok ?: return lastError
        if (result.scope != "sdcard") {
            return errorResult("unavailable", "Shell 安装要求 APK 位于 sdcard 作用域")
        }
        if (!shellApi.available()) {
            return errorResult("unavailable", "安装需要 Shizuku / 无线调试 / Root 后端")
        }
        val path = result.file
        if (!path.isFile || !path.name.endsWith(".apk", ignoreCase = true)) {
            return errorResult("invalid_argument", "目标不是 APK")
        }
        val command = "pm install -r -t ${shellQuote(path.absolutePath)}"
        val shell = shellApi.run(command)
            ?: return errorResult("unavailable", "Shell 执行失败")
        return shellResult(shell.exitCode, shell.stdout, shell.stderr)
    }

    private fun uninstall(params: JSONObject): JSONObject {
        val pkg = params.optString("package", "").trim()
        if (!PACKAGE_REGEX.matches(pkg)) return errorResult("invalid_argument", "非法包名")
        if (!shellApi.available()) {
            return errorResult("unavailable", "卸载需要 Shizuku / 无线调试 / Root 后端")
        }
        val shell = shellApi.run("pm uninstall $pkg")
            ?: return errorResult("unavailable", "Shell 执行失败")
        return shellResult(shell.exitCode, shell.stdout, shell.stderr)
    }

    // ---- 权限 / 路径 / 工具 ----

    private var lastError: JSONObject = JSONObject().put("ok", false)

    private fun resolve(
        params: JSONObject,
        pathKey: String = "path",
        scopeKey: String = "scope",
        defaultScope: String = "app",
    ): RemotePathGuard.Result? {
        val scope = params.optString(scopeKey, defaultScope).trim().ifEmpty { defaultScope }
        if (scope == "root") {
            lastError = errorResult("unsupported", "Root 文件访问待后续阶段提供")
            return null
        }
        val result = guard.resolve(scope, params.optString(pathKey, ""))
        if (result is RemotePathGuard.Result.Error) {
            lastError = errorResult(result.code, result.message)
            return null
        }
        lastError = JSONObject().put("ok", false)
        return result
    }

    private fun defaultScope(params: JSONObject): String =
        params.optString("scope", "app").trim().ifEmpty { "app" }

    private fun isScopeRoot(scope: String, file: File): Boolean {
        val root = guard.root(scope)?.canonicalFile ?: return false
        return file.canonicalFile == root
    }

    private fun ensureReadable(scope: String): Boolean {
        if (RemoteGrant.FILES_READ !in grantsProvider()) {
            lastError = errorResult("grant_required", "缺少 files.read 授权")
            return false
        }
        return ensureStorageAccess(scope)
    }

    private fun ensureWritable(scope: String): Boolean {
        if (RemoteGrant.FILES_WRITE !in grantsProvider()) {
            lastError = errorResult("grant_required", "缺少 files.write 授权")
            return false
        }
        if (scope == "scripts" || scope == "projects") {
            if (RemoteGrant.SCRIPTS !in grantsProvider()) {
                lastError = errorResult(
                    "grant_required",
                    "写入脚本 / 项目需要 scripts 授权，避免绕过脚本权限",
                )
                return false
            }
        }
        return ensureStorageAccess(scope)
    }

    private fun ensureStorageAccess(scope: String): Boolean {
        if (scope != "sdcard") return true
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.WRITE_EXTERNAL_STORAGE,
            ) == PackageManager.PERMISSION_GRANTED
        }
        if (!granted) {
            lastError = errorResult(
                "grant_required",
                "访问共享存储需要「全部文件访问」权限",
            )
            return false
        }
        return true
    }

    private fun newTransferId(): Int {
        while (true) {
            val id = nextId.getAndIncrement()
            if (id <= 0 || id > 0xFFFF) {
                nextId.set(1)
                continue
            }
            if (!uploads.containsKey(id) && !downloads.containsKey(id)) return id
        }
    }

    private fun notifyAck(transferId: Int, ackSeq: Int, window: Int, direction: String) {
        notifySink(
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", "file.ack")
                .put(
                    "params",
                    JSONObject()
                        .put("transfer_id", transferId)
                        .put("ack_seq", ackSeq)
                        .put("window", window)
                        .put("direction", direction),
                ),
        )
    }

    private fun notifyError(transferId: Int, direction: String, message: String) {
        notifySink(
            JSONObject()
                .put("jsonrpc", "2.0")
                .put("method", "file.error")
                .put(
                    "params",
                    JSONObject()
                        .put("transfer_id", transferId)
                        .put("direction", direction)
                        .put("message", message),
                ),
        )
    }

    private fun cleanupUpload(state: UploadState) {
        uploads.remove(state.transferId)
        runCatching { state.temp.delete() }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    private fun shellResult(exitCode: Int, stdout: String, stderr: String): JSONObject =
        ok().put("exit_code", exitCode)
            .put("stdout", stdout.take(MAX_SHELL_OUTPUT))
            .put("stderr", stderr.take(MAX_SHELL_OUTPUT))
            .put("success", exitCode == 0)

    @Suppress("DEPRECATION")
    private fun externalStorageRoot(): File = Environment.getExternalStorageDirectory()

    private fun ok(): JSONObject = JSONObject().put("ok", true)

    private fun errorResult(
        code: String,
        message: String,
        retriable: Boolean = false,
    ): JSONObject = JSONObject().put("ok", false).put(
        "error",
        JSONObject().put("code", code).put("message", message).put("retriable", retriable),
    )

    private data class UploadState(
        val transferId: Int,
        val channelId: Int,
        val scope: String,
        val target: File,
        val temp: File,
        val expectedSize: Long,
        val expectedSha: String,
        val overwrite: Boolean,
        var received: Long = 0L,
        var nextSeq: Int = 0,
    )

    private data class DownloadState(
        val transferId: Int,
        val channelId: Int,
        val file: File,
        val size: Long,
        val sha256: String,
        val semaphore: Semaphore = Semaphore(DOWNLOAD_WINDOW),
        var lastAckSeq: Int = -1,
        var job: Job? = null,
    )

    private companion object {
        const val CHUNK_SIZE = 64 * 1024
        // 小文件走 JSON + base64；512 KiB 原文件编码后约 683 KiB，低于 1 MiB 文本帧上限。
        const val MAX_SMALL_BYTES = 512 * 1024
        const val MAX_FILE_BYTES = 2L * 1024 * 1024 * 1024
        const val MAX_LIST_ENTRIES = 5000
        const val UPLOAD_ACK_EVERY = 16
        const val DOWNLOAD_WINDOW = 8
        const val DOWNLOAD_ACK_TIMEOUT_MS = 30_000L
        const val MAX_SHELL_OUTPUT = 8000
        val PACKAGE_REGEX = Regex("^[A-Za-z0-9_][A-Za-z0-9_.]*$")
    }
}
