package com.benton.izukijs.remote

/**
 * 远程方法的实现状态。
 *
 * 协议文档会把「已规划但尚未实现」的方法也列进接口表；把状态收敛到这里，
 * 避免 [RemoteDispatcher] 里的 `unsupported` stub 与 `docs/REMOTE_API.md`
 * 静默漂移。`RemoteApiDocTest` 会校验文档标记与这份清单一致。
 *
 * 实现某个方法后：从 [unimplemented] 移除，并同步更新文档里的状态标记。
 */
object RemoteMethodSupport {

    /** 当前版本仍返回 `unsupported` 的方法。 */
    val unimplemented: Set<String> = setOf(
        "session.env.set",
        "power.wake",
        "power.lock",
        "power.unlock",
        "power.reboot",
    )

    fun isUnimplemented(method: String): Boolean = method in unimplemented

    /** 未实现方法的统一提示；按功能域区分，避免调用方只看到笼统的 unsupported。 */
    fun reason(method: String): String = when {
        method == "session.env.set" -> "脚本环境变量写入将在设置管理阶段提供"
        method.startsWith("power.") -> "电源 / 解锁方法将在后续阶段提供"
        else -> "方法尚未实现：$method"
    }
}
