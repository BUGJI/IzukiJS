package com.benton.izukijs.vision

import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.developer.DeveloperTuning
import java.io.File
import org.opencv.core.Mat
import org.opencv.imgcodecs.Imgcodecs
import org.opencv.imgproc.Imgproc

/**
 * 进程级模板缓存：`images.findImage*` 与统一识别共用，避免同一模板被解码两次。
 *
 * 调用方通过 [acquire] 批量租用模板，并在使用结束后调用 [release]。租用期间即使
 * 缓存被淘汰 / 清空，[Mat] 也不会被释放，避免多模板匹配时出现 use-after-free。
 * 容量从开发者选项读取，按访问顺序淘汰。
 */
internal object TemplateImageCache {

    /** 变体键分隔符：文件路径中不会出现 NUL。 */
    private const val VARIANT_SEPARATOR = "\u0000"

    private val lock = Any()
    private val entries = LinkedHashMap<String, Entry>(16, 0.75f, true)

    /**
     * 临时容量下限：`images.matchBatch` 一批模板数超过开发者选项容量时（例如 0–9 十张数字），
     * 按容量淘汰会让每轮都重新读盘 + 预处理。批量入口按本批需要的条目数抬高下限，
     * 超过 [reserveTtlNanos] 没有再次续期就失效、下次 trim 时回落到原容量，不会永久占内存。
     */
    private var reservedEntries = 0
    private var reservedUntilNanos = 0L

    internal class Entry(val lastModified: Long, val mat: Mat) {
        var refs: Int = 0
        var retired: Boolean = false

        /** 模板是否纯色（零方差）的缓存结果；null 表示尚未计算。Mat 不变，算一次即可。 */
        @Volatile
        var constant: Boolean? = null
    }

    /** 一次批量取用的租约；使用完必须调用 [release]。 */
    class Lease internal constructor(
        val mats: List<Mat>,
        internal val entries: List<Entry>,
    )

    fun acquire(paths: List<String>, logBus: LogBus, label: String = "模板"): Lease = synchronized(lock) {
        val mats = ArrayList<Mat>(paths.size)
        val leased = ArrayList<Entry>(paths.size)
        for (path in paths) {
            val entry = getOrLoad(path, logBus)
            if (entry == null) {
                logBus.warn("$label 模板不存在或无法读取：$path")
                continue
            }
            entry.refs++
            mats.add(entry.mat)
            leased.add(entry)
        }
        trim()
        Lease(mats, leased)
    }

    /**
     * 租用模板的派生变体（例如按分辨率缩放 + 灰度 / 二值化后的 Mat），只在首次使用时生成一次。
     *
     * 变体与原图共用文件 mtime 校验；[derive] 在缓存锁内执行，返回新分配的 Mat（不得返回入参本身）。
     * 生成失败时返回空租约，调用方仍需 [release]。
     */
    fun acquireVariant(
        path: String,
        variant: String,
        logBus: LogBus,
        label: String = "模板",
        derive: (Mat) -> Mat,
    ): Lease = synchronized(lock) {
        if (variant.isEmpty()) return acquire(listOf(path), logBus, label)
        val key = "$path$VARIANT_SEPARATOR$variant"
        val modified = File(path).lastModified()
        val stale = entries[key]
        if (stale != null && stale.lastModified != modified) {
            entries.remove(key)
            if (stale.refs == 0) {
                runCatching { stale.mat.release() }
            } else {
                stale.retired = true
            }
        }
        val entry = entries[key] ?: run {
            // 原图只为派生而加载时，派生后不留在缓存里：否则每个带 options 的模板占
            // 原图 + 预处理 + 粗搜三格，三个模板就挤爆默认 8 格，每轮都要重新读盘、重新预处理。
            val baseWasCached = entries[path]?.lastModified == modified
            val base = getOrLoad(path, logBus)
            if (base == null) {
                logBus.warn("$label 模板不存在或无法读取：$path")
                return Lease(emptyList(), emptyList())
            }
            val derived = try {
                derive(base.mat)
            } catch (t: Throwable) {
                logBus.error("$label 模板预处理失败 $path: ${t.message}")
                null
            }
            if (derived == null || derived.empty() || derived === base.mat) {
                if (derived != null && derived !== base.mat) runCatching { derived.release() }
                return Lease(emptyList(), emptyList())
            }
            if (!baseWasCached && base.refs == 0 && entries[path] === base) {
                entries.remove(path)
                runCatching { base.mat.release() }
            }
            Entry(modified, derived).also { entries[key] = it }
        }
        entry.refs++
        trim()
        Lease(listOf(entry.mat), listOf(entry))
    }

    /**
     * 在 [ttlMs] 内让缓存至少能容纳 [count] 个条目（上限 [MAX_RESERVED_ENTRIES]）；重复调用会续期。
     * 只抬高下限，不影响开发者选项本身。
     */
    fun reserve(count: Int, ttlMs: Long = DEFAULT_RESERVE_TTL_MS) {
        synchronized(lock) {
            val now = System.nanoTime()
            val active = reservedUntilNanos - now > 0
            val wanted = count.coerceIn(0, MAX_RESERVED_ENTRIES)
            reservedEntries = if (active) maxOf(reservedEntries, wanted) else wanted
            reservedUntilNanos = now + ttlMs.coerceAtLeast(0L) * 1_000_000L
        }
    }

    const val MAX_RESERVED_ENTRIES = 128
    const val DEFAULT_RESERVE_TTL_MS = 60_000L

    fun release(lease: Lease) {
        synchronized(lock) {
            for (entry in lease.entries) {
                entry.refs = (entry.refs - 1).coerceAtLeast(0)
                if (entry.refs == 0 && entry.retired) {
                    runCatching { entry.mat.release() }
                }
            }
            trim()
        }
    }

    fun clear() {
        synchronized(lock) {
            val iterator = entries.entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next().value
                iterator.remove()
                if (entry.refs == 0) {
                    runCatching { entry.mat.release() }
                } else {
                    entry.retired = true
                }
            }
        }
    }

    /** 淘汰未租用的最老条目；使用中的条目保留到 [release] 后再处理。 */
    private fun trim() {
        val reserved = if (reservedEntries > 0 && reservedUntilNanos - System.nanoTime() > 0) {
            reservedEntries
        } else {
            reservedEntries = 0
            0
        }
        val maxEntries = maxOf(DeveloperTuning.current.visionTemplateCacheEntries.coerceAtLeast(1), reserved)
        if (entries.size <= maxEntries) return
        val iterator = entries.entries.iterator()
        while (entries.size > maxEntries && iterator.hasNext()) {
            val entry = iterator.next().value
            if (entry.refs > 0) continue
            iterator.remove()
            runCatching { entry.mat.release() }
        }
    }

    private fun getOrLoad(path: String, logBus: LogBus): Entry? {
        val modified = File(path).lastModified()
        val existing = entries[path]
        if (existing != null) {
            if (existing.lastModified == modified) return existing
            entries.remove(path)
            if (existing.refs == 0) {
                runCatching { existing.mat.release() }
            } else {
                // 文件已变化但仍有调用方在使用旧 Mat：等租约释放后再回收。
                existing.retired = true
            }
        }

        val loaded = load(path, logBus) ?: return null
        return Entry(modified, loaded).also { entries[path] = it }
    }

    private fun load(path: String, logBus: LogBus): Mat? {
        var decoded: Mat? = null
        return try {
            decoded = Imgcodecs.imread(path, Imgcodecs.IMREAD_COLOR)
            if (decoded.empty()) {
                logBus.warn("模板解码为空：$path")
                null
            } else {
                Mat().also { Imgproc.cvtColor(decoded, it, Imgproc.COLOR_BGR2RGBA) }
            }
        } catch (t: Throwable) {
            logBus.error("模板加载失败 $path: ${t.message}")
            null
        } finally {
            runCatching { decoded?.release() }
        }
    }
}
