package com.benton.izukijs.ui.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteEntryVisibilityTest {

    @Test
    fun hidesEntryWhenLockedAndRemoteDisabled() {
        assertFalse(RemoteEntryVisibility.showInDeveloperPage(unlocked = false))
        assertFalse(
            RemoteEntryVisibility.showFallbackInSettings(unlocked = false, remoteEnabled = false),
        )
        assertFalse(RemoteEntryVisibility.isSearchable(unlocked = false, remoteEnabled = false))
    }

    @Test
    fun unlocksEntryFromDeveloperPage() {
        assertTrue(RemoteEntryVisibility.showInDeveloperPage(unlocked = true))
        assertFalse(
            RemoteEntryVisibility.showFallbackInSettings(unlocked = true, remoteEnabled = false),
        )
        assertTrue(RemoteEntryVisibility.isSearchable(unlocked = true, remoteEnabled = false))
    }

    @Test
    fun keepsFallbackWhenRemoteAlreadyEnabled() {
        assertTrue(
            RemoteEntryVisibility.showFallbackInSettings(unlocked = false, remoteEnabled = true),
        )
        assertTrue(RemoteEntryVisibility.isSearchable(unlocked = false, remoteEnabled = true))
    }

    @Test
    fun avoidsDuplicateFallbackWhenDeveloperUnlocked() {
        assertFalse(
            RemoteEntryVisibility.showFallbackInSettings(unlocked = true, remoteEnabled = true),
        )
    }
}
