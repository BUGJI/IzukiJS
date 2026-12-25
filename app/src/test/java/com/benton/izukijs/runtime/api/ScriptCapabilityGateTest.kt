package com.benton.izukijs.runtime.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScriptCapabilityGateTest {

    @Test
    fun policyMapsEveryCatalogEntryExactlyOnce() {
        val catalogNames = ScriptApiCatalog.all.map { it.name }.toSet()
        val mapped = ScriptCapabilityPolicy.allNamespaces()
        assertEquals(catalogNames, mapped)
        assertEquals(catalogNames.size, ScriptCapabilityPolicy.mappedTierCount())
        for (name in catalogNames) {
            assertTrue("缺少风险分级映射: $name", ScriptCapabilityPolicy.isTierExplicitlyMapped(name))
            val policy = ScriptCapabilityPolicy.policyFor(name)
            assertNotNull("policyFor 未返回: $name", policy)
            assertEquals(name, policy!!.requiredNeed, ScriptApiCatalog.findEntry(name)?.need)
            assertEquals(ScriptApiCatalog.findEntry(name)?.need == null, policy.alwaysOn)
        }
        assertNull(ScriptCapabilityPolicy.policyFor("not_a_namespace"))
        assertNull(ScriptCapabilityPolicy.riskTier("not_a_namespace"))
    }

    @Test
    fun methodOverridesRaiseRiskWithoutChangingNamespaceBase() {
        assertEquals(ScriptRiskTier.INTERACT, ScriptCapabilityPolicy.riskTier("input"))
        assertEquals(ScriptRiskTier.PRIVILEGED, ScriptCapabilityPolicy.riskTier("input", "lockScreen"))
        assertEquals(ScriptRiskTier.INTERACT, ScriptCapabilityPolicy.riskTier("input", "click"))
        assertEquals(ScriptRiskTier.SENSITIVE, ScriptCapabilityPolicy.riskTier("fs"))
        assertEquals(ScriptRiskTier.PRIVILEGED, ScriptCapabilityPolicy.riskTier("fs", "delete"))
        assertEquals(ScriptRiskTier.PRIVILEGED, ScriptCapabilityPolicy.riskTier("shell"))
        assertEquals(ScriptRiskTier.OBSERVE, ScriptCapabilityPolicy.riskTier("device"))
    }

    @Test
    fun trustedLegacyScriptWithoutNeedKeepsExistingExposureUntilStopped() {
        val alive = booleanArrayOf(true)
        val gate = ScriptCapabilityGate(
            declaredNeeds = null,
            grantedNeeds = { ScriptApiCatalog.needKeys },
            trustedLocal = true,
            isAlive = { alive[0] },
        )

        assertNull(gate.check("shell", "exec"))
        assertNull(gate.check("http", "requestRaw"))
        assertNull(gate.check("device", "width"))

        alive[0] = false
        assertEquals(CapabilityDenial.RUN_INACTIVE, gate.check("shell", "exec"))
        assertEquals(CapabilityDenial.RUN_INACTIVE, gate.check("device", "width"))
        assertFalse(gate.allows("global", "log"))
    }

    @Test
    fun declaredNeedsExposeOnlyDeclaredOptionalNamespaces() {
        val declared = setOf("images", "fs")
        val gate = ScriptCapabilityGate(
            declaredNeeds = declared,
            grantedNeeds = { ScriptApiCatalog.needKeys },
        )

        assertNull(gate.check("images", "findImage"))
        assertNull(gate.check("fs", "readText"))
        // always-on 命名空间不受 @need 影响，与目录约定一致。
        assertNull(gate.check("device", "width"))
        assertNull(gate.check("input", "click"))
        // 未声明的可选能力在可信边界被拒绝，即使命名空间意外被注册。
        assertEquals(CapabilityDenial.NOT_DECLARED, gate.check("shell", "exec"))
        assertEquals(CapabilityDenial.NOT_DECLARED, gate.check("http", "requestRaw"))
        assertEquals(CapabilityDenial.UNKNOWN_NAMESPACE, gate.check("no_such_ns", "x"))
    }

    @Test
    fun revokedGrantImmediatelyDeniesFollowingCalls() {
        val grants = mutableSetOf("shell", "images")
        val gate = ScriptCapabilityGate(
            declaredNeeds = setOf("shell", "images"),
            grantedNeeds = { grants },
        )
        assertNull(gate.check("shell", "exec"))
        assertNull(gate.check("images", "findImage"))

        grants.remove("shell")

        assertEquals(CapabilityDenial.NOT_GRANTED, gate.check("shell", "exec"))
        assertEquals(CapabilityDenial.NOT_GRANTED, gate.check("shell", "available"))
        assertNull(gate.check("images", "findImage"))
    }

    @Test
    fun untrustedScriptsCannotUseImplicitLegacyExposure() {
        val gateWithoutDeclaration = ScriptCapabilityGate(
            declaredNeeds = null,
            grantedNeeds = { ScriptApiCatalog.needKeys },
            trustedLocal = false,
        )
        assertEquals(CapabilityDenial.DECLARATION_REQUIRED, gateWithoutDeclaration.check("shell", "exec"))
        assertEquals(CapabilityDenial.DECLARATION_REQUIRED, gateWithoutDeclaration.check("http", "requestRaw"))
        // 核心命名空间仍允许调用（底层能力 / 权限检查仍在各 API 内）。
        assertNull(gateWithoutDeclaration.check("device", "width"))

        val gateWithDeclaration = ScriptCapabilityGate(
            declaredNeeds = setOf("shell"),
            grantedNeeds = { setOf("shell") },
            trustedLocal = false,
        )
        assertNull(gateWithDeclaration.check("shell", "exec"))
        assertEquals(CapabilityDenial.NOT_DECLARED, gateWithDeclaration.check("images", "findImage"))

        val gateUndeclaredGrant = ScriptCapabilityGate(
            declaredNeeds = setOf("images"),
            grantedNeeds = { setOf("shell") },
            trustedLocal = false,
        )
        assertEquals(CapabilityDenial.NOT_GRANTED, gateUndeclaredGrant.check("images", "findImage"))
    }

    @Test
    fun denialCodesAndMessagesAreCompleteAndDistinct() {
        val denials = CapabilityDenial.entries
        assertEquals(denials.size, denials.map { it.code }.distinct().size)
        assertTrue(denials.all { it.code.isNotBlank() && it.message.isNotBlank() })
    }
}
