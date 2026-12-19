package com.benton.izukijs.service

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.DisplayMetrics
import android.view.Display
import com.benton.izukijs.core.image.ImageToBitmapConverter
import com.benton.izukijs.core.log.LogBus
import com.benton.izukijs.core.perf.PerfMetrics
import com.benton.izukijs.developer.DeveloperTuning
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 基于 MediaProjection 的持续截图。用户授权一次后长期保持运行，
 * 后续截图无需弹窗，且没有无障碍 takeScreenshot 的频率/系统弹窗限制。
 *
 * 会在抓取时检测屏幕尺寸/方向变化（旋转/折叠），等旋转动画稳定后调整虚拟显示器。
 * 不立即 resize：动画期间的混合缓冲帧会把旧方向内容写进新尺寸缓冲区，表现为画面
 * 只占左上角、其余全黑。
 */
class ScreenCapture(private val logBus: LogBus) {

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var projection: MediaProjection? = null

    @Volatile
    private var virtualDisplay: VirtualDisplay? = null

    @Volatile
    private var imageReader: ImageReader? = null

    /** 当前虚拟显示器实际使用的几何；旋转/折叠后与 [pendingGeometry] 比较。 */
    @Volatile
    private var geometry: CaptureGeometry? = null

    /**
     * 已检测到但尚未应用的几何。
     *
     * 不立即 resize：屏幕旋转动画期间 SurfaceFlinger 仍会用旧方向的图层合成新尺寸的
     * 缓冲区，直接 resize 会缓存/保存出「内容只占左上角、其余全黑」的残帧。等旋转
     * 动画稳定后再调整虚拟显示器；窗口内返回空帧，由调用方回退到其它截图后端。
     */
    @Volatile
    private var pendingGeometry: CaptureGeometry? = null

    @Volatile
    private var pendingSinceElapsed = 0L

    /** 上一次主动读取屏幕几何的时间，用于在没有显示回调时兜底检测旋转。 */
    @Volatile
    private var lastGeometryCheckElapsed = 0L

    /**
     * 最近一帧：画面静止时 ImageReader 不会再产出帧，用它兜底避免重试 + 慢速回退。
     *
     * [capture] 写入的是返回值的副本；[readLatestFrame] 直接写入转换结果本身（零拷贝）。
     * 只在 [captureLock] 内读写 / recycle，绝不交给会 recycle 的调用方。
     */
    private var lastFrame: Bitmap? = null
    private val health = CaptureHealth()

    /** [lastFrame] 那一帧的 `Image.getTimestamp()`（纳秒）；没有或未知为 [FrameTime.UNAVAILABLE]。与 [lastFrame] 同锁读写。 */
    private var lastFrameTimestampNs: Long = FrameTime.UNAVAILABLE

    private data class CaptureGeometry(
        val width: Int,
        val height: Int,
        val density: Int,
        val rotation: Int,
    )

    /** 帧序号：取帧计数 + ImageReader 可用回调计数，见 [frameSeq]。 */
    private val seqTracker = FrameSeqTracker()

    /** 只计数不取图：画面静止时不会回调，供 [frameSeq] 无需转换即可得知有新帧。 */
    private val imageAvailableListener = ImageReader.OnImageAvailableListener {
        seqTracker.onImageAvailable()
    }

    /** 每次 resize / 重建自增；用于识别跨越 resize 的旧帧，避免把旧尺寸画面写回缓存。 */
    @Volatile
    private var geometryGeneration = 0L

    private val captureLock = Any()

    private val imageConverter = ImageToBitmapConverter()

    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var displayManager: DisplayManager? = null

    /** 屏幕旋转 / 折叠变化时延迟调整虚拟显示器，取代每帧查询屏幕尺寸。 */
    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit

        override fun onDisplayRemoved(displayId: Int) = Unit

        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY) return
            detectGeometryChange(force = true)
        }
    }

    /** 旋转动画结束后真正调整虚拟显示器；提前 / 重复触发都是安全的。 */
    private val applyPendingGeometry = Runnable { applyPendingGeometryIfDue() }

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    val isActive: Boolean get() = _active.value

    /** 系统撤销投影时回调；前台服务据此停止自身，避免残留“录屏中”通知。 */
    @Volatile
    var onProjectionStopped: (() -> Unit)? = null

    /** 返回是否真正启动成功；失败时调用方应停止对应的前台服务。 */
    fun start(context: Context, resultCode: Int, data: Intent): Boolean {
        stop()
        return runCatching {
            val appCtx = context.applicationContext
            val manager = appCtx.getSystemService(MediaProjectionManager::class.java)
            val mediaProjection = manager.getMediaProjection(resultCode, data)
                ?: return@runCatching false
            appContext = appCtx
            projection = mediaProjection

            val initial = currentGeometry(appCtx)
            mediaProjection.registerCallback(
                object : MediaProjection.Callback() {
                    override fun onStop() {
                        logBus.warn("录屏已由系统停止")
                        stop()
                        // 通知前台服务一起退出；否则通知栏会一直显示“录屏中”。
                        onProjectionStopped?.invoke()
                    }
                },
                Handler(Looper.getMainLooper()),
            )

            synchronized(captureLock) {
                createDisplayLocked(mediaProjection, initial)
            }

            displayManager = appCtx.getSystemService(DisplayManager::class.java)?.also {
                it.registerDisplayListener(displayListener, mainHandler)
            }

            _active.value = true
            logBus.success(
                "持续录屏已启动（${initial.width} x ${initial.height}，rotation=${initial.rotation}）",
            )
            true
        }.getOrElse {
            logBus.error("启动录屏失败: ${it.message}")
            stop()
            false
        }
    }

    /** 抓取最近一帧屏幕位图（调用方负责 recycle）。 */
    fun capture(): Bitmap? = capture(waitForNewFrame = false, waitTimeoutMs = 0L)

    /**
     * 抓取屏幕位图。
     *
     * [waitForNewFrame] 为 true 时在 [waitTimeoutMs] 内等待 ImageReader 产出一帧新画面，
     * 避免页面刚切换时直接返回上一页的缓存帧；超时后仍回退到缓存帧。
     */
    fun capture(waitForNewFrame: Boolean, waitTimeoutMs: Long): Bitmap? =
        captureTagged(waitForNewFrame, waitTimeoutMs)?.bitmap

    /**
     * 与 [capture] 相同，但同时返回这张位图对应的帧序号（语义见 [frameSeq]）。
     * 位图所有权转移给调用方，由调用方 recycle。
     */
    fun captureTagged(waitForNewFrame: Boolean, waitTimeoutMs: Long): CapturedFrame? =
        PerfMetrics.measure("capture.screen") {
            when (val acquired = acquireFrame(waitForNewFrame, waitTimeoutMs)) {
                AcquireResult.Unavailable -> null
                is AcquireResult.NoNewFrame -> {
                    PerfMetrics.count("capture.screen.cached")
                    synchronized(captureLock) {
                        if (acquired.generation != geometryGeneration) return@synchronized null
                        cachedCopy()?.let {
                            CapturedFrame(
                                it, seqTracker.seqFor(acquired.availableSnapshot), lastFrameTimestampNs,
                                health.age(SystemClock.elapsedRealtime()),
                            )
                        }
                    }
                }
                is AcquireResult.NewFrame -> {
                    val bitmap = acquired.bitmap
                    val seq = synchronized(captureLock) {
                        if (acquired.generation != geometryGeneration) {
                            null
                        } else {
                            seqTracker.onAcquired()
                            // 调用方会 recycle 返回值，这里保留一份副本供静态画面兜底。
                            updateCache(bitmap)
                            acceptedFrame()
                            lastFrameTimestampNs = acquired.timestampNs
                            seqTracker.seqFor(acquired.availableSnapshot)
                        }
                    }
                    if (seq != null) {
                        CapturedFrame(bitmap, seq, acquired.timestampNs)
                    } else {
                        // resize 在抓取期间发生：这张图属于旧几何，不能返回给调用方。
                        runCatching { bitmap.recycle() }
                        PerfMetrics.count("capture.screen.rotating")
                        null
                    }
                }
            }
        }

    /**
     * 零拷贝读帧：在截图锁内对最新一帧执行只读 [block]，返回结果与帧序号。
     *
     * 有新帧时只转换一次，并直接把这张位图作为缓存帧（不再额外复制）；没有新帧时直接读
     * 缓存帧。[block] 拿到的位图归缓存所有：**不得 recycle、不得修改、不得在 block 外保留引用**，
     * 且应尽快返回（持锁期间主线程的 stop / resize 会等待），也不能回调本类的任何方法。
     *
     * 返回 null 表示本次无法从持续录屏取帧（未启动、旋转稳定窗口、尺寸不符、尚无任何帧），
     * 调用方应回退到常规截图提供者。旋转 / 几何检查与 [capture] 完全一致。
     */
    internal fun <T> readLatestFrame(block: (Bitmap) -> T): FrameRead<T>? =
        PerfMetrics.measure("capture.screen.read") {
            when (val acquired = acquireFrame(waitForNewFrame = false, waitTimeoutMs = 0L)) {
                AcquireResult.Unavailable -> null
                is AcquireResult.NoNewFrame -> {
                    PerfMetrics.count("capture.screen.cached")
                    synchronized(captureLock) {
                        val frame = lastFrame?.takeIf { !it.isRecycled }
                        if (frame == null || acquired.generation != geometryGeneration) {
                            null
                        } else {
                            FrameRead(
                                value = block(frame),
                                seq = seqTracker.seqFor(acquired.availableSnapshot),
                                fresh = false,
                                timestampNs = lastFrameTimestampNs,
                                cacheAgeMs = health.age(SystemClock.elapsedRealtime()),
                            )
                        }
                    }
                }
                is AcquireResult.NewFrame -> {
                    val bitmap = acquired.bitmap
                    val read = synchronized(captureLock) {
                        if (acquired.generation != geometryGeneration) {
                            null
                        } else {
                            seqTracker.onAcquired()
                            // 新帧直接成为缓存帧：只有缓存持有它，因此无需再复制。
                            lastFrame?.recycle()
                            lastFrame = bitmap
                            acceptedFrame()
                            lastFrameTimestampNs = acquired.timestampNs
                            FrameRead(
                                value = block(bitmap),
                                seq = seqTracker.seqFor(acquired.availableSnapshot),
                                fresh = true,
                                timestampNs = acquired.timestampNs,
                            )
                        }
                    }
                    if (read == null) {
                        runCatching { bitmap.recycle() }
                        PerfMetrics.count("capture.screen.rotating")
                    }
                    read
                }
            }
        }

    /**
     * 当前帧序号；不可用时返回 [FrameSeqTracker.UNAVAILABLE]（-1）。
     *
     * - 任一调用方取到新帧、或 ImageReader 回调「有新帧可取」时都会变化；
     *   序号不变即表示自上次读取后 VirtualDisplay 没有产出新帧（画面未变化）。
     * - 录屏未运行、或处于旋转稳定窗口（尚未 resize）时返回 -1，调用方应按「已变化」处理。
     * - 计数器跨 stop / 重新授权保持单调。
     */
    fun frameSeq(): Long {
        if (!_active.value) return FrameSeqTracker.UNAVAILABLE
        detectGeometryChange(force = false)
        if (pendingGeometry != null) return FrameSeqTracker.UNAVAILABLE
        return seqTracker.value()
    }

    /**
     * [capture] / [readLatestFrame] 共用的取帧前半段：旋转检查、取图、尺寸校验、转换。
     * 位图转换与等待新帧都在锁外完成；generation 校验与写缓存由调用方在锁内完成。
     */
    private fun acquireFrame(waitForNewFrame: Boolean, waitTimeoutMs: Long): AcquireResult {
        // 兜底检测旋转（显示回调偶尔会读到旧尺寸或漏发）。
        detectGeometryChange(force = false)
        // 旋转动画期间不返回 MediaProjection 帧：SurfaceFlinger 仍会把旧方向的图层按
        // 1:1 写进新尺寸缓冲区，表现为画面只占一角、其余全黑。调用方会回退到
        // 无障碍 / Shell 截图，拿到完整画面；动画结束后再切回持续录屏。
        if (!ensureGeometryApplied()) {
            PerfMetrics.count("capture.screen.rotating")
            return AcquireResult.Unavailable
        }
        val (reader, generation, expected) = synchronized(captureLock) {
            Triple(imageReader, geometryGeneration, geometry)
        }
        if (reader == null) {
            PerfMetrics.count("capture.screen.rotating")
            return AcquireResult.Unavailable
        }
        // 缓存长时间未更新时才限频等一帧，正常静止页仍可使用。
        val waitForFirstFrame = synchronized(captureLock) { lastFrame == null }
        // 等待新帧的 retry-sleep 与位图转换都不在锁内，避免阻塞主线程的 stop()/resize()。
        val retries = if (waitForFirstFrame) DeveloperTuning.current.firstCaptureRetry else 1
        // 必须在取图前快照：取图后才到达的帧会让下一次序号不同，只会多处理、不会漏。
        val availableSnapshot = seqTracker.snapshotAvailable()
        val image = try {
            val first = acquireLatest(reader, retries, waitForNewFrame, waitTimeoutMs)
            if (first == null && !waitForNewFrame && synchronized(captureLock) {
                    lastFrame != null && health.shouldProbe(SystemClock.elapsedRealtime())
                }
            ) {
                acquireLatest(reader, 1, true, FRESH_FRAME_RETRY_MS)
            } else first
        } catch (e: Exception) {
            rejectCapture(reader, generation, e.javaClass.simpleName)
            return AcquireResult.Unavailable
        }
        if (image == null) {
            synchronized(captureLock) {
                if (generation != geometryGeneration) return AcquireResult.Unavailable
                val now = SystemClock.elapsedRealtime()
                val age = health.age(now)
                if (lastFrame != null && age != null && age >= CaptureHealth.STALE_MS && health.stale(now)) {
                    logBus.warn("录屏暂未更新，缓存帧龄 ${age}ms，可能为静止画面")
                }
            }
            return AcquireResult.NoNewFrame(availableSnapshot, generation)
        }
        // 帧时间戳（纳秒，单调时钟），在 close 之前读；读不到按无效处理
        val timestampNs = runCatching { image.timestamp }.getOrDefault(FrameTime.UNAVAILABLE).takeIf { it > 0L }
            ?: FrameTime.UNAVAILABLE
        // resize 期间可能拿到旧尺寸的缓冲；尺寸不匹配时丢弃，交给调用方回退截图。
        val imageMatches = expected != null &&
            image.width == expected.width && image.height == expected.height
        if (!imageMatches) {
            runCatching { image.close() }
            PerfMetrics.count("capture.screen.rotating")
            return AcquireResult.Unavailable
        }
        val bitmap = try {
            imageConverter.toBitmap(image)
        } catch (t: Throwable) {
            rejectCapture(reader, generation, "convert:${t.javaClass.simpleName}")
            return AcquireResult.Unavailable
        } finally {
            runCatching { image.close() }
        }
        return if (bitmap == null) {
            rejectCapture(reader, generation, "empty_plane")
            AcquireResult.Unavailable
        } else {
            AcquireResult.NewFrame(bitmap, generation, availableSnapshot, timestampNs)
        }
    }

    private sealed interface AcquireResult {
        /** 旋转 / 尺寸不符 / 无 reader：调用方返回 null 并回退。 */
        object Unavailable : AcquireResult

        /** 正常无更新：使用缓存帧。 */
        class NoNewFrame(val availableSnapshot: Long, val generation: Long) : AcquireResult

        /** 新帧已转换；所有权在调用方，尚未做 generation 校验。 */
        class NewFrame(
            val bitmap: Bitmap,
            val generation: Long,
            val availableSnapshot: Long,
            val timestampNs: Long,
        ) : AcquireResult
    }

    private fun updateCache(bitmap: Bitmap) {
        lastFrame?.recycle()
        lastFrame = runCatching { bitmap.copy(Bitmap.Config.ARGB_8888, false) }.getOrNull()
    }

    private fun cachedCopy(): Bitmap? = synchronized(captureLock) {
        lastFrame?.takeIf { !it.isRecycled }?.let { frame ->
            // 可写副本：保留悬浮窗模式要在上面涂黑，只读副本会被再整帧复制一次（约 10 MB）。
            runCatching { frame.copy(Bitmap.Config.ARGB_8888, true) }.getOrNull()
        }
    }

    fun stop() {
        mainHandler.removeCallbacks(applyPendingGeometry)
        synchronized(captureLock) {
            _active.value = false
            runCatching { displayManager?.unregisterDisplayListener(displayListener) }
            runCatching { virtualDisplay?.release() }
            runCatching { imageReader?.close() }
            runCatching { projection?.stop() }
            displayManager = null
            virtualDisplay = null
            imageReader = null
            projection = null
            appContext = null
            geometry = null
            pendingGeometry = null
            pendingSinceElapsed = 0L
            lastGeometryCheckElapsed = 0L
            lastFrame?.recycle()
            lastFrame = null
            lastFrameTimestampNs = FrameTime.UNAVAILABLE
            // 帧序号不清零：保持单调，避免脚本保存的旧序号与重启后的序号碰巧相等。
            geometryGeneration++
        }
        imageConverter.clear()
    }

    /** 首次创建；MediaProjection 同一个 token 只允许创建一次虚拟显示器。 */
    private fun createDisplayLocked(projection: MediaProjection, target: CaptureGeometry) {
        val reader = ImageReader.newInstance(
            target.width,
            target.height,
            PixelFormat.RGBA_8888,
            2,
        )
        val display = try {
            projection.createVirtualDisplay(
                "izuki-capture",
                target.width,
                target.height,
                target.density,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                reader.surface,
                null,
                null,
            )
        } catch (t: Throwable) {
            runCatching { reader.close() }
            throw t
        }
        reader.setOnImageAvailableListener(imageAvailableListener, mainHandler)
        imageReader = reader
        virtualDisplay = display
        geometry = target
        geometryGeneration++
        seqTracker.onGeometryChanged()
        pendingGeometry = null
        pendingSinceElapsed = 0L
    }

    /**
     * 按新几何调整已有的虚拟显示器。
     *
     * MediaProjection 在 Android 14+ 不允许对同一个 token 重复 `createVirtualDisplay`，
     * 因此只能 `resize`。为避免 resize 与 Surface 切换不是原子操作而产生的混合缓冲帧，
     * 先摘下 Surface，resize 完成后再挂上新尺寸的 ImageReader。
     */
    private fun resizeDisplayLocked(target: CaptureGeometry) {
        val display = virtualDisplay ?: return
        val oldReader = imageReader
        lastFrame?.recycle()
        lastFrame = null
        lastFrameTimestampNs = FrameTime.UNAVAILABLE

        // 先断开旧 Surface，确保 resize 期间不会再有旧尺寸的帧写入新缓冲区。
        runCatching { display.surface = null }
        val resizeFailure = runCatching {
            display.resize(target.width, target.height, target.density)
        }.exceptionOrNull()
        if (resizeFailure != null) {
            logBus.warn("录屏 resize 失败：${resizeFailure.message}")
            // 保留旧尺寸继续工作，稍后再重试，避免整个录屏链路断掉。
            runCatching { oldReader?.surface?.let { display.surface = it } }
            imageReader = oldReader
            return
        }

        val newReader = ImageReader.newInstance(
            target.width,
            target.height,
            PixelFormat.RGBA_8888,
            2,
        )
        newReader.setOnImageAvailableListener(imageAvailableListener, mainHandler)
        imageReader = newReader
        val attachFailure = runCatching { display.surface = newReader.surface }
            .exceptionOrNull()
        if (attachFailure != null) {
            logBus.warn("录屏重新挂载 Surface 失败：${attachFailure.message}")
            runCatching { newReader.close() }
            // 尽量恢复旧 Surface；若旧 reader 已关闭则保持空 Surface 等待下次重试。
            imageReader = oldReader
            runCatching { oldReader?.surface?.let { display.surface = it } }
            return
        }
        runCatching { oldReader?.close() }

        geometry = target
        geometryGeneration++
        seqTracker.onGeometryChanged()
        pendingGeometry = null
        pendingSinceElapsed = 0L
    }

    /**
     * 检测屏幕几何变化并安排旋转动画结束后的 resize。
     *
     * 显示回调可能读到旋转前的旧尺寸，而单纯依赖回调也可能漏事件；因此 [capture]
     * 会以较低频率主动兜底检测。重复通知在 [geometry] / [pendingGeometry] 处合并。
     */
    private fun detectGeometryChange(force: Boolean) {
        val context = appContext ?: return
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastGeometryCheckElapsed < GEOMETRY_CHECK_INTERVAL_MS) return
        lastGeometryCheckElapsed = now
        val latest = currentGeometry(context)
        synchronized(captureLock) {
            if (latest == geometry) return
            if (latest == pendingGeometry) return
            pendingGeometry = latest
            pendingSinceElapsed = now
        }
        mainHandler.removeCallbacks(applyPendingGeometry)
        mainHandler.postDelayed(applyPendingGeometry, ROTATION_SETTLE_MS)
    }

    /** 几何已应用返回 true；仍处于旋转稳定窗口内返回 false（调用方应回退截图）。 */
    private fun ensureGeometryApplied(): Boolean {
        val waitMs = synchronized(captureLock) {
            if (pendingGeometry == null) return true
            val dueAt = pendingSinceElapsed + ROTATION_SETTLE_MS
            dueAt - SystemClock.elapsedRealtime()
        }
        if (waitMs > 0L) return false
        applyPendingGeometryIfDue()
        return synchronized(captureLock) { pendingGeometry == null }
    }

    private fun applyPendingGeometryIfDue() {
        var applied: CaptureGeometry? = null
        var needsRetry = false
        synchronized(captureLock) {
            val pending = pendingGeometry ?: return
            if (!_active.value) return
            if (SystemClock.elapsedRealtime() < pendingSinceElapsed + ROTATION_SETTLE_MS) return
            if (virtualDisplay == null) {
                pendingGeometry = null
                return
            }
            runCatching { resizeDisplayLocked(pending) }
                .onFailure { logBus.warn("录屏调整尺寸失败：${it.message}") }
            lastGeometryCheckElapsed = SystemClock.elapsedRealtime()
            if (pendingGeometry == null) {
                applied = geometry
            } else {
                needsRetry = true
            }
        }
        // resize / 挂载失败时 pendingGeometry 仍保留，稍后自动重试。
        if (needsRetry) {
            mainHandler.removeCallbacks(applyPendingGeometry)
            mainHandler.postDelayed(applyPendingGeometry, ROTATION_RETRY_MS)
        }
        applied?.let {
            logBus.info(
                "录屏尺寸已更新为 ${it.width} x ${it.height}（rotation=${it.rotation}）",
            )
        }
    }

    private fun rejectCapture(reader: ImageReader, generation: Long, reason: String) {
        synchronized(captureLock) {
            if (reader !== imageReader || generation != geometryGeneration) return
            // 同时使仍在转换的旧帧失效，防止取图错误后的下一次读取重新命中旧缓存。
            geometryGeneration++
            lastFrame?.recycle()
            lastFrame = null
            lastFrameTimestampNs = FrameTime.UNAVAILABLE
            seqTracker.onGeometryChanged()
            PerfMetrics.count("capture.screen.error")
            if (health.failed(SystemClock.elapsedRealtime())) logBus.warn("录屏取帧失败，缓存已清除 ($reason)")
        }
    }

    private fun acceptedFrame() {
        if (health.accepted(SystemClock.elapsedRealtime())) logBus.info("录屏已收到新帧")
    }

    private fun acquireLatest(
        reader: ImageReader,
        retries: Int,
        waitForNewFrame: Boolean,
        waitTimeoutMs: Long,
    ): Image? {
        val deadline = if (waitForNewFrame && waitTimeoutMs > 0L) {
            SystemClock.elapsedRealtime() + waitTimeoutMs
        } else {
            0L
        }
        var attempt = 0
        while (true) {
            val image = reader.acquireLatestImage()
            if (image != null) return image
            if (deadline > 0L) {
                if (SystemClock.elapsedRealtime() >= deadline) return null
                runCatching { Thread.sleep(FRESH_FRAME_RETRY_MS) }
            } else {
                if (attempt >= retries - 1) return null
                attempt++
                runCatching {
                    Thread.sleep(DeveloperTuning.current.captureRetryDelayMs.toLong())
                }
            }
        }
    }

    private fun currentGeometry(context: Context): CaptureGeometry {
        val metrics = DisplayMetrics()
        val display = runCatching {
            context.getSystemService(DisplayManager::class.java)
                ?.getDisplay(Display.DEFAULT_DISPLAY)
        }.getOrNull()
        if (display != null) {
            @Suppress("DEPRECATION")
            display.getRealMetrics(metrics)
        } else {
            metrics.setTo(context.resources.displayMetrics)
        }
        return CaptureGeometry(
            width = metrics.widthPixels.coerceAtLeast(1),
            height = metrics.heightPixels.coerceAtLeast(1),
            density = metrics.densityDpi.coerceAtLeast(1),
            rotation = runCatching { display?.rotation ?: 0 }.getOrDefault(0),
        )
    }

    private companion object {
        /**
         * 旋转动画稳定窗口。旋转期间立即 resize 会拿到旧方向内容塞进新尺寸缓冲区的
         * 残帧；窗口内截图请求会返回空帧，由调用方回退到无障碍 / Shell 截图。
         */
        const val ROTATION_SETTLE_MS = 2500L

        /** resize / Surface 挂载失败时的重试间隔。 */
        const val ROTATION_RETRY_MS = 300L

        /** 无显示回调时，[capture] 主动兜底检测几何变化的最小间隔。 */
        const val GEOMETRY_CHECK_INTERVAL_MS = 400L

        /** 等待新画面时的重试间隔；约一帧时间，避免过度占用 CPU。 */
        const val FRESH_FRAME_RETRY_MS = 16L
    }
}

/** [ScreenCapture.captureTagged] 的结果：调用方持有并负责 recycle [bitmap]。 */
class CapturedFrame(val bitmap: Bitmap, val seq: Long, val timestampNs: Long = FrameTime.UNAVAILABLE, val cacheAgeMs: Long? = null)

/** [ScreenCapture.readLatestFrame] 的结果；[fresh] 表示本次取到了新帧（而非缓存帧）。 */
class FrameRead<T>(val value: T, val seq: Long, val fresh: Boolean, val timestampNs: Long = FrameTime.UNAVAILABLE, val cacheAgeMs: Long? = null)
