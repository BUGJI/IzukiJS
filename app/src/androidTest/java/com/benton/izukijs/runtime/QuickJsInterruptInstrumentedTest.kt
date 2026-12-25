package com.benton.izukijs.runtime

import android.webkit.JavascriptInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.quickjs.JSContext
import com.quickjs.QuickJS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * 真机 / 模拟器上的 QuickJS 中断与清理回归。
 *
 * JVM 单测无法加载 `libquickjs.so` 和 JNI 中断垫片，这里直接对真实运行时验证：
 * 纯 JS 死循环可被停止请求打断、阻塞中的 native 调用返回后不会继续执行后续语句、
 * 模块 / 脚本加载抛异常后仍可正常关闭并重新创建运行时。
 */
@RunWith(AndroidJUnit4::class)
class QuickJsInterruptInstrumentedTest {

    @Test
    fun pureJsInfiniteLoopIsInterruptedWithinTimeout() {
        val ready = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val interruptRef = AtomicReference<QuickJsInterrupt?>()
        val setupFailure = AtomicReference<Throwable?>()
        var completedNormally = false

        val worker = Thread({
            var runtime: QuickJS? = null
            var context: JSContext? = null
            var interrupt: QuickJsInterrupt? = null
            try {
                runtime = QuickJS.createRuntimeWithEventQueue()
                interrupt = QuickJsInterrupt.install(runtime)
                    ?: throw AssertionError("QuickJsInterrupt 安装失败：JNI 垫片或 libquickjs.so 不可用")
                interruptRef.set(interrupt)
                context = runtime.createContext()
                ready.countDown()
                context.executeVoidScript("while (true) {}", "infinite_loop.js")
                completedNormally = true
            } catch (t: Throwable) {
                if (interruptRef.get() == null) setupFailure.set(t)
            } finally {
                runCatching { context?.close() }
                runCatching { interrupt?.close() }
                runCatching { runtime?.close() }
                finished.countDown()
            }
        }, "izuki-quickjs-loop-test").apply { isDaemon = true }

        worker.start()
        assertTrue("QuickJS 运行时创建超时", ready.await(5, TimeUnit.SECONDS))
        setupFailure.get()?.let { throw AssertionError(it.message, it) }
        assertNotNull("中断句柄未创建", interruptRef.get())

        // 让解释器真正进入死循环后再请求停止。
        Thread.sleep(100)
        interruptRef.get()!!.stop()

        assertTrue("纯 JS 死循环未在 5 秒内被中断", finished.await(5, TimeUnit.SECONDS))
        assertFalse("死循环脚本不应正常返回", completedNormally)
    }

    @Test
    fun cancelDuringNativeCallStopsInterpreterOnceCallReturns() {
        val ready = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val interruptRef = AtomicReference<QuickJsInterrupt?>()
        val setupFailure = AtomicReference<Throwable?>()
        var executedNormally = false

        val blockingApi = object {
            @JavascriptInterface
            fun block() {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }
        }

        val worker = Thread({
            var runtime: QuickJS? = null
            var context: JSContext? = null
            var interrupt: QuickJsInterrupt? = null
            try {
                runtime = QuickJS.createRuntimeWithEventQueue()
                interrupt = QuickJsInterrupt.install(runtime)
                    ?: throw AssertionError("QuickJsInterrupt 安装失败：JNI 垫片或 libquickjs.so 不可用")
                interruptRef.set(interrupt)
                context = runtime.createContext()
                QuickJsBridge().addNamespace(context, blockingApi, "test")
                ready.countDown()
                try {
                    // Native 调用阻塞期间收到停止请求；返回后进入循环，QuickJS 在下一个
                    // 中断检查点退出，不执行后续循环体 / 语句。
                    context.executeVoidScript("test.block(); while (true) {}", "blocking_call.js")
                    executedNormally = true
                } catch (_: Throwable) {
                    // 预期：native 返回后 QuickJS 中断退出。
                }
            } catch (t: Throwable) {
                if (interruptRef.get() == null) setupFailure.set(t)
            } finally {
                runCatching { context?.close() }
                runCatching { interrupt?.close() }
                runCatching { runtime?.close() }
                finished.countDown()
            }
        }, "izuki-quickjs-native-cancel-test").apply { isDaemon = true }

        worker.start()
        assertTrue("QuickJS 运行时创建超时", ready.await(5, TimeUnit.SECONDS))
        setupFailure.get()?.let { throw AssertionError(it.message, it) }
        assertTrue("脚本未进入阻塞 native 调用", entered.await(5, TimeUnit.SECONDS))

        interruptRef.get()!!.stop()
        release.countDown()

        assertTrue("取消后脚本未在 5 秒内退出", finished.await(5, TimeUnit.SECONDS))
        assertFalse("阻塞调用返回后死循环未被中断", executedNormally)
    }

    @Test
    fun staleCallbackAfterStopIsRejectedByBridgeGuard() {
        val ready = CountDownLatch(1)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val interruptRef = AtomicReference<QuickJsInterrupt?>()
        val setupFailure = AtomicReference<Throwable?>()
        val secondCalls = AtomicInteger(0)
        val accepting = AtomicBoolean(true)

        val blockingApi = object {
            @JavascriptInterface
            fun block() {
                entered.countDown()
                release.await(5, TimeUnit.SECONDS)
            }

            @JavascriptInterface
            fun second() {
                secondCalls.incrementAndGet()
            }
        }

        val worker = Thread({
            var runtime: QuickJS? = null
            var context: JSContext? = null
            var interrupt: QuickJsInterrupt? = null
            try {
                runtime = QuickJS.createRuntimeWithEventQueue()
                interrupt = QuickJsInterrupt.install(runtime)
                    ?: throw AssertionError("QuickJsInterrupt 安装失败：JNI 垫片或 libquickjs.so 不可用")
                interruptRef.set(interrupt)
                context = runtime.createContext()
                val guard = QuickJsBridge.JsCallGuard { accepting.get() }
                QuickJsBridge().addNamespace(context, blockingApi, "test", guard)
                ready.countDown()
                runCatching {
                    context.executeVoidScript("test.block(); test.second();", "stale_callback.js")
                }
            } catch (t: Throwable) {
                if (interruptRef.get() == null) setupFailure.set(t)
            } finally {
                runCatching { context?.close() }
                runCatching { interrupt?.close() }
                runCatching { runtime?.close() }
                finished.countDown()
            }
        }, "izuki-quickjs-stale-callback-test").apply { isDaemon = true }

        worker.start()
        assertTrue("QuickJS 运行时创建超时", ready.await(5, TimeUnit.SECONDS))
        setupFailure.get()?.let { throw AssertionError(it.message, it) }
        assertTrue("脚本未进入阻塞 native 调用", entered.await(5, TimeUnit.SECONDS))

        // 模拟生命周期进入 STOPPING：闸门关闭后，native 调用返回后的下一次 JS→Kotlin
        // 调用必须在桥接边界被拒绝，即使 QuickJS 还没在下一个中断点退出。
        accepting.set(false)
        interruptRef.get()!!.stop()
        release.countDown()

        assertTrue("取消后脚本未在 5 秒内结束", finished.await(5, TimeUnit.SECONDS))
        assertEquals("停止后残留回调仍触碰了 Kotlin 方法", 0, secondCalls.get())
    }

    @Test
    fun failedScriptLoadStillClosesAndAllowsFreshRuntime() {
        val first = QuickJS.createRuntimeWithEventQueue()
        runCatching {
            val context = first.createContext()
            try {
                context.executeVoidScript("throw new Error('module load boom')", "broken.js")
            } finally {
                context.close()
            }
        }.onSuccess { throw AssertionError("脚本异常应向上传播") }
        first.close()

        val second = QuickJS.createRuntimeWithEventQueue()
        val context = second.createContext()
        try {
            val ok = context.executeBooleanScript("1 + 1 === 2", "fresh.js")
            assertTrue("失败脚本清理后新的运行时无法执行", ok)
        } finally {
            context.close()
            second.close()
        }
    }
}
