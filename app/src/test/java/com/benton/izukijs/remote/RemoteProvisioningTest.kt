package com.benton.izukijs.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteProvisioningTest {

    private val provisioning = RemoteProvisioning(
        serverUrl = "wss://control.example.com/v1/device",
        enrollToken = "enroll_short_lived",
        preset = RemoteGrantPreset.STANDARD,
        name = "Pixel 8",
    )

    @Test
    fun compressedCodeRoundTrips() {
        val code = RemoteProvisioningCodec.encode(provisioning)
        assertTrue(code.startsWith("IZUKI1:"))

        val decoded = RemoteProvisioningCodec.decode(code)
        assertTrue(decoded is RemoteProvisioningCodec.Result.Ok)
        val value = (decoded as RemoteProvisioningCodec.Result.Ok).provisioning
        assertEquals(provisioning.serverUrl, value.serverUrl)
        assertEquals(provisioning.enrollToken, value.enrollToken)
        assertEquals(RemoteGrantPreset.STANDARD, value.preset)
        assertEquals("Pixel 8", value.name)
    }

    @Test
    fun deepLinkAndRawJsonAreAccepted() {
        val deepLink = RemoteProvisioningCodec.encodeDeepLink(provisioning)
        assertTrue(deepLink.startsWith("izukijs://pair?code="))
        val fromLink = RemoteProvisioningCodec.decode(deepLink)
        assertTrue(fromLink is RemoteProvisioningCodec.Result.Ok)

        val json = RemoteProvisioningCodec.encodeJson(provisioning)
        val fromJson = RemoteProvisioningCodec.decode(json)
        assertTrue(fromJson is RemoteProvisioningCodec.Result.Ok)
    }

    @Test
    fun preIssuedSecretNeedsDeviceIdAndIsMarkedLongTerm() {
        val value = RemoteProvisioning(
            serverUrl = "wss://control.example.com/v1/device",
            deviceId = "dev_123",
            deviceSecret = "long-term-secret",
            grants = setOf(RemoteGrant.OBSERVE, RemoteGrant.INPUT),
        )
        val decoded = RemoteProvisioningCodec.decode(RemoteProvisioningCodec.encode(value))
        val result = (decoded as RemoteProvisioningCodec.Result.Ok).provisioning
        assertEquals("dev_123", result.deviceId)
        assertTrue(result.hasLongTermSecret)
        assertEquals(setOf(RemoteGrant.OBSERVE, RemoteGrant.INPUT), result.effectiveGrants)
    }

    @Test
    fun fullPresetExpandsToAllGrants() {
        val result = RemoteProvisioning(
            serverUrl = "wss://control.example.com/v1/device",
            enrollToken = "t",
            preset = RemoteGrantPreset.FULL,
        )
        assertEquals(RemoteGrant.entries.toSet(), result.effectiveGrants)
    }

    @Test
    fun invalidConfigsAreRejected() {
        listOf(
            """{"v":1}""",
            """{"v":1,"server":"wss://x/v1/device"}""",
            """{"v":2,"server":"wss://x/v1/device","enroll":"t"}""",
            """{"v":1,"server":"wss://x/v1/device","enroll":"t","preset":"unknown"}""",
            """{"v":1,"server":"wss://x/v1/device","enroll":"t","grants":["nope"]}""",
            """{"v":1,"server":"wss://x/v1/device","secret":"s"}""",
        ).forEach { raw ->
            assertTrue(raw, RemoteProvisioningCodec.decode(raw) is RemoteProvisioningCodec.Result.Error)
        }
    }
}
