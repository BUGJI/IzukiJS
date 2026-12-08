package com.benton.izukijs.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteGrantGroupTest {

    @Test
    fun groupsCoverEveryGrantExactlyOnce() {
        val grouped = RemoteGrantGroup.entries.flatMap { it.grants }

        assertEquals(RemoteGrant.entries.size, grouped.size)
        assertEquals(RemoteGrant.entries.toSet(), grouped.toSet())
    }

    @Test
    fun defaultExpandedGroupsCoverOnlyLowRiskCapabilities() {
        assertEquals(
            setOf(RemoteGrantGroup.OBSERVE, RemoteGrantGroup.INTERACT),
            RemoteGrantGroup.DEFAULT_EXPANDED,
        )
        assertTrue(
            "默认展开组不应包含高危能力：${RemoteGrantGroup.DEFAULT_EXPANDED.flatMap { it.grants }}",
            RemoteGrantGroup.DEFAULT_EXPANDED
                .flatMap { it.grants }
                .none { it.dangerous },
        )
    }
}
