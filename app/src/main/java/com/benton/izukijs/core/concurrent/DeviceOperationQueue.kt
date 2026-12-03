package com.benton.izukijs.core.concurrent

import java.util.concurrent.Callable
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * 全局单线程设备操作队列。
 *
 * MCP 与远程控制共用同一个队列：手势、OCR、控件树等操作不能互相打断，否则会出现
 * 「远程点一下、AI 也在点」的竞态。队列随应用进程存活，单个服务停止时**不能**关闭它；
 * 服务只停止自己的监听 / 会话。
 */
class DeviceOperationQueue {

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "izuki-device-ops").apply { isDaemon = true }
    }

    val executorService: ExecutorService get() = executor

    fun <T> submit(task: Callable<T>): Future<T> = executor.submit(task)
}
