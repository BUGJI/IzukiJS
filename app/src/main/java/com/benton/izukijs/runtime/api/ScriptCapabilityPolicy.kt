package com.benton.izukijs.runtime.api

import com.benton.izukijs.runtime.ScriptNeeds

/**
 * 脚本能力风险分级（详见 docs/CAPABILITY_SECURITY.md）。
 *
 * 这是权限门控的策略元数据，不是 JS 沙箱：QuickJS 本身不隔离进程、文件系统或网络，
 * 真正的高危操作仍依赖 Kotlin 侧应用权限、后端就绪检测与用户开关。
 */
enum class ScriptRiskTier(val displayName: String) {
    /** 只读观察：设备信息、屏幕图像、OCR、状态查询。 */
    OBSERVE("读取"),

    /** 普通交互：坐标输入、选择器、悬浮窗、录制、流水线。 */
    INTERACT("操作"),

    /** 敏感能力：文件、网络、剪贴板、通知监听、存储、AI 外部请求。 */
    SENSITIVE("敏感"),

    /** 高危能力：Shell、Root / 虚拟屏特权显示、锁屏等受保护动作。 */
    PRIVILEGED("高危"),
}

/** 单个命名空间的风险分级与声明要求。 */
data class NamespaceCapabilityPolicy(
    val namespace: String,
    val riskTier: ScriptRiskTier,
    val requiredNeed: String?,
    val alwaysOn: Boolean,
)

/** 能力调用被策略拒绝的原因；可在日志与诊断中结构化输出。 */
enum class CapabilityDenial(val code: String, val message: String) {
    UNKNOWN_NAMESPACE("unknown_namespace", "未登记的脚本命名空间"),
    DECLARATION_REQUIRED("declaration_required", "非可信脚本必须显式声明 @need 能力"),
    NOT_DECLARED("not_declared", "未在 @need 中声明该能力"),
    NOT_GRANTED("not_granted", "该能力未获授权或已被撤销"),
    RUN_INACTIVE("run_inactive", "脚本已停止或执行已结束，拒绝残留回调"),
}

/**
 * 统一能力策略（单一事实源之一，与 [ScriptApiCatalog] 联动）。
 *
 * - 命名空间的风险等级在此集中声明；新增命名空间时 `ScriptCapabilityPolicyTest`
 *   会要求补齐映射，避免漏标高危能力。
 * - 个别高危方法可在命名空间分级上叠加（例如 `input.lockScreen`）。
 */
object ScriptCapabilityPolicy {

    /** 风险等级覆盖：未列出的命名空间按目录中的 `@need` 必填关系回退。 */
    private val tiers: Map<String, ScriptRiskTier> = mapOf(
        // 全局
        "global" to ScriptRiskTier.OBSERVE,
        "input" to ScriptRiskTier.INTERACT,
        // 观察类
        "device" to ScriptRiskTier.OBSERVE,
        "console" to ScriptRiskTier.OBSERVE,
        "permissions" to ScriptRiskTier.OBSERVE,
        "env" to ScriptRiskTier.OBSERVE,
        "state" to ScriptRiskTier.OBSERVE,
        "modules" to ScriptRiskTier.OBSERVE,
        "sensors" to ScriptRiskTier.OBSERVE,
        "images" to ScriptRiskTier.OBSERVE,
        "ocr" to ScriptRiskTier.OBSERVE,
        // 普通交互
        "selector" to ScriptRiskTier.INTERACT,
        "floaty" to ScriptRiskTier.INTERACT,
        "pipeline" to ScriptRiskTier.INTERACT,
        "record" to ScriptRiskTier.INTERACT,
        "dialogs" to ScriptRiskTier.INTERACT,
        // 敏感
        "app" to ScriptRiskTier.SENSITIVE,
        "events" to ScriptRiskTier.SENSITIVE,
        "notify" to ScriptRiskTier.SENSITIVE,
        "push" to ScriptRiskTier.SENSITIVE,
        "clipboard" to ScriptRiskTier.SENSITIVE,
        "storages" to ScriptRiskTier.SENSITIVE,
        "fs" to ScriptRiskTier.SENSITIVE,
        "http" to ScriptRiskTier.SENSITIVE,
        "ai" to ScriptRiskTier.SENSITIVE,
        // 高危
        "shell" to ScriptRiskTier.PRIVILEGED,
        "virtualScreen" to ScriptRiskTier.PRIVILEGED,
    )

    /** 单个方法的额外风险覆盖；键为 `namespace.method`。 */
    private val methodTierOverrides: Map<String, ScriptRiskTier> = mapOf(
        "input.lockScreen" to ScriptRiskTier.PRIVILEGED,
        "fs.delete" to ScriptRiskTier.PRIVILEGED,
    )

    fun policyFor(namespace: String): NamespaceCapabilityPolicy? {
        val entry = ScriptApiCatalog.findEntry(namespace) ?: return null
        val tier = tiers[namespace]
            ?: if (entry.need == null) ScriptRiskTier.OBSERVE else ScriptRiskTier.SENSITIVE
        return NamespaceCapabilityPolicy(
            namespace = namespace,
            riskTier = tier,
            requiredNeed = entry.need,
            alwaysOn = entry.need == null,
        )
    }

    fun riskTier(namespace: String, method: String? = null): ScriptRiskTier? {
        val policy = policyFor(namespace) ?: return null
        if (method != null) {
            methodTierOverrides["$namespace.$method"]?.let { return it }
        }
        return policy.riskTier
    }

    /** 需要显式授权声明（`@need`）的命名空间风险等级；always-on 返回 null。 */
    fun requiredNeed(namespace: String): String? = ScriptApiCatalog.findEntry(namespace)?.need

    fun allNamespaces(): Set<String> = ScriptApiCatalog.all.map { it.name }.toSet()

    internal fun mappedTierCount(): Int = tiers.size

    internal fun isTierExplicitlyMapped(namespace: String): Boolean = namespace in tiers
}

/**
 * 运行时能力闸门：由可信 Kotlin 边界（[ScriptApiEnvironment] + QuickJS 桥接）
 * 在注册和每次 JS→Kotlin 调用前校验，不依赖 `prelude.js` 包装。
 *
 * 语义：
 * - `@need` 存在时只允许声明过的可选命名空间；
 * - [trustedLocal] 为 false（远程 / 不可信脚本）时必须显式声明，不能走旧脚本的
 *   “不写 @need 即全部开放”兼容路径；
 * - [grantedNeeds] 每次调用动态读取，支持运行中撤销后立即拒绝后续调用；
 * - [isAlive] 返回 false（停止 / 结束 / 关闭）后拒绝一切调用，防止残留句柄操作设备；
 * - always-on 命名空间（`input` / `device` 等）只受运行存活校验约束，与目录一致。
 */
class ScriptCapabilityGate(
    private val declaredNeeds: Set<String>?,
    private val grantedNeeds: () -> Set<String> = { ScriptNeeds.KNOWN },
    private val trustedLocal: Boolean = true,
    private val isAlive: () -> Boolean = { true },
) {

    fun check(namespace: String, method: String? = null): CapabilityDenial? {
        if (!isAlive()) return CapabilityDenial.RUN_INACTIVE
        val entry = ScriptApiCatalog.findEntry(namespace)
            ?: return CapabilityDenial.UNKNOWN_NAMESPACE
        val need = entry.need ?: return null
        if (!trustedLocal && declaredNeeds == null) {
            return CapabilityDenial.DECLARATION_REQUIRED
        }
        if (declaredNeeds != null && need !in declaredNeeds) {
            return CapabilityDenial.NOT_DECLARED
        }
        if (need !in grantedNeeds()) {
            return CapabilityDenial.NOT_GRANTED
        }
        return null
    }

    fun allows(namespace: String, method: String? = null): Boolean =
        check(namespace, method) == null

    fun denial(namespace: String, method: String? = null): CapabilityDenial? =
        check(namespace, method)
}
