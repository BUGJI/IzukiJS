package com.benton.izukijs.mcp

import com.benton.izukijs.mcp.core.McpConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [McpConfig.isPackageBlocked] 的黑名单匹配测试。 */
class McpConfigTest {

    private val config = McpConfig(
        blockedPackages = listOf("com.example.bank", "com.pay.*", "  "),
    )

    @Test
    fun exactMatchIsCaseInsensitive() {
        assertTrue(config.isPackageBlocked("com.example.bank"))
        assertTrue(config.isPackageBlocked("COM.EXAMPLE.BANK"))
    }

    @Test
    fun wildcardMatchesPrefix() {
        assertTrue(config.isPackageBlocked("com.pay.wallet"))
        assertFalse(config.isPackageBlocked("com.pay"))
    }

    @Test
    fun unrelatedOrBlankIsNotBlocked() {
        assertFalse(config.isPackageBlocked("com.other.app"))
        assertFalse(config.isPackageBlocked(""))
        assertFalse(config.isPackageBlocked("   "))
    }

    @Test
    fun emptyListBlocksNothing() {
        assertFalse(McpConfig().isPackageBlocked("com.anything"))
    }

    @Test
    fun unlockFlagsDefaultOff() {
        val defaults = McpConfig()
        assertFalse(defaults.allowUnlock)
        assertFalse(defaults.autoUnlock)
    }

    @Test
    fun highRiskAndNetworkDefaultsAreConservative() {
        val defaults = McpConfig()

        assertEquals("仅本机", defaults.bindMode.displayName)
        assertFalse(defaults.allowShell)
        assertFalse(defaults.allowScripts)
        assertFalse(defaults.allowRecording)
        assertFalse(defaults.allowDangerousShell)
        assertFalse(defaults.isConfigured)
        assertTrue(defaults.blockedPackages.isEmpty())
    }

    @Test
    fun generatedTokensAreLongRandomAndNonBlank() {
        val first = McpConfig.newToken()
        val second = McpConfig.newToken()

        assertTrue(first.length >= 32)
        assertTrue(second.length >= 32)
        assertTrue(first != second)
        assertFalse(first.contains("="))
    }
}
