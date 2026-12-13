package com.benton.izukijs.controller

/**
 * 当前线程的「脚本已请求停止」判断。脚本线程开始运行时绑定，需要中途取消的长动作
 * （例如老 OTG 固件 USB 板的长按 / 滑动）在执行中查询，停止时提前抬起。
 *
 * 按线程隔离：InputApi 由脚本与 MCP 共享，不能让某次脚本的停止标记误伤 MCP 调用。
 */
object InputCancellation {
    private val check = ThreadLocal<() -> Boolean>()

    /** 在脚本线程上调用。 */
    fun bind(exitRequested: () -> Boolean) {
        check.set(exitRequested)
    }

    /** 当前线程绑定的脚本是否已请求停止；未绑定（MCP 等）返回 false。 */
    fun requested(): Boolean = check.get()?.invoke() == true
}
