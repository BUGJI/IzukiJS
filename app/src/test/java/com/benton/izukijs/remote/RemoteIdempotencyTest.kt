package com.benton.izukijs.remote

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RemoteIdempotencyTest {

    @Test
    fun returnsDefensiveCopy() {
        val cache = RemoteIdempotency(now = { 1_000L })
        cache.put("op_1", JSONObject().put("ok", true).put("value", 1))

        val first = cache.get("op_1")!!
        assertEquals(1, first.getInt("value"))
        first.put("value", 2)

        assertEquals(1, cache.get("op_1")!!.getInt("value"))
    }

    @Test
    fun expiresAfterTtl() {
        var now = 1_000L
        val cache = RemoteIdempotency(ttlMs = 60_000L, now = { now })
        cache.put("op_1", JSONObject().put("ok", true))

        now += 60_001L
        assertNull(cache.get("op_1"))
    }

    @Test
    fun boundsEntryCount() {
        val cache = RemoteIdempotency(maxEntries = 2, now = { 1_000L })
        cache.put("a", JSONObject().put("ok", true))
        cache.put("b", JSONObject().put("ok", true))
        cache.put("c", JSONObject().put("ok", true))

        assertNull(cache.get("a"))
        assertEquals(true, cache.get("b")?.getBoolean("ok"))
        assertEquals(true, cache.get("c")?.getBoolean("ok"))
    }
}
