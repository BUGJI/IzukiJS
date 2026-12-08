package com.benton.izukijs.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteGrantTest {

    @Test
    fun fullPresetContainsEveryGrant() {
        assertEquals(RemoteGrant.entries.toSet(), RemoteGrantPreset.FULL.grants)
    }

    @Test
    fun standardPresetDoesNotContainDangerousGrants() {
        val dangerous = RemoteGrantPreset.STANDARD.grants.filter { it.dangerous }
        assertTrue("standard preset must not grant dangerous capabilities: $dangerous", dangerous.isEmpty())
    }

    @Test
    fun observePresetIsReadOnly() {
        assertEquals(
            setOf(RemoteGrant.OBSERVE, RemoteGrant.FILES_READ),
            RemoteGrantPreset.OBSERVE.grants,
        )
    }

    @Test
    fun matchingReturnsNullForCustomCombination() {
        assertNull(RemoteGrantPreset.matching(setOf(RemoteGrant.OBSERVE)))
        assertEquals(
            RemoteGrantPreset.STANDARD,
            RemoteGrantPreset.matching(RemoteGrantPreset.STANDARD.grants),
        )
        assertEquals(
            RemoteGrantPreset.FULL,
            RemoteGrantPreset.matching(RemoteGrant.entries.toSet()),
        )
    }

    @Test
    fun wireNamesAreUnique() {
        val names = RemoteGrant.entries.map { it.wireName }
        assertEquals(names.size, names.toSet().size)
    }

    @Test
    fun parseWireNamesIgnoresUnknownAndWhitespace() {
        assertEquals(
            setOf(RemoteGrant.OBSERVE, RemoteGrant.FILES_WRITE),
            RemoteGrant.parseWireNames(" observe , files.write \nunknown "),
        )
    }

    @Test
    fun configNormalizesServerUrl() {
        val config = RemoteConfig(
            serverUrl = "  wss://control.example.com/v1/device/  ",
            deviceId = "dev_test",
            deviceSecret = "secret",
        ).normalized()

        assertEquals("wss://control.example.com/v1/device", config.serverUrl)
        assertTrue(config.isConfigured)
        assertFalse(config.copy(serverUrl = "").isConfigured)
    }

    @Test
    fun dangerousSetMatchesDocumentedList() {
        assertEquals(
            setOf(
                RemoteGrant.APP_DANGEROUS,
                RemoteGrant.SCRIPTS,
                RemoteGrant.SHELL,
                RemoteGrant.FILES_WRITE,
                RemoteGrant.FILES_ROOT,
                RemoteGrant.SETTINGS_DANGEROUS,
                RemoteGrant.UNLOCK,
                RemoteGrant.POWER_DANGEROUS,
            ),
            RemoteGrant.DANGEROUS,
        )
    }
}
