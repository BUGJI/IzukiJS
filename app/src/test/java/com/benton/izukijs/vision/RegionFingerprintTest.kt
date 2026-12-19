package com.benton.izukijs.vision

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class RegionFingerprintTest {

    private val width = 200
    private val height = 120
    private val full = FingerprintRegion(0, 0, width, height)

    private fun gray(v: Int): Int {
        val c = v.coerceIn(0, 255)
        return (0xFF shl 24) or (c shl 16) or (c shl 8) or c
    }

    /** 白底，左侧一块「文字」黑块。 */
    private fun textImage(blockLeft: Int, blockWidth: Int): IntArray = IntArray(width * height) { i ->
        val x = i % width
        val y = i / width
        if (x in blockLeft until blockLeft + blockWidth && y in 30 until 90) gray(20) else gray(240)
    }

    private fun withNoise(pixels: IntArray, amplitude: Int, seed: Long): IntArray {
        val random = Random(seed)
        return IntArray(pixels.size) { i ->
            val v = pixels[i] and 0xFF
            gray(v + random.nextInt(amplitude * 2 + 1) - amplitude)
        }
    }

    @Test
    fun identicalInputGivesSameHash() {
        val a = RegionFingerprint.compute(textImage(20, 60), width, full)
        val b = RegionFingerprint.compute(textImage(20, 60), width, full)
        assertEquals(a.hash, b.hash)
        assertEquals(a.mean, b.mean, 0.0)
        assertEquals(16, a.hex.length)
    }

    @Test
    fun smallNoiseKeepsHammingDistanceSmall() {
        val base = textImage(20, 60)
        val clean = RegionFingerprint.compute(base, width, full)
        val noisy = RegionFingerprint.compute(withNoise(base, 3, 42L), width, full)
        assertTrue(RegionFingerprint.hamming(clean.hash, noisy.hash) <= 2)
    }

    @Test
    fun flatNoisyRegionIsStable() {
        val flat = IntArray(width * height) { gray(128) }
        val a = RegionFingerprint.compute(withNoise(flat, 3, 1L), width, full)
        val b = RegionFingerprint.compute(withNoise(flat, 3, 2L), width, full)
        assertEquals(0L, a.hash)
        assertEquals(a.hash, b.hash)
    }

    @Test
    fun changedTextBlockGivesLargeDistance() {
        val before = RegionFingerprint.compute(textImage(20, 60), width, full)
        val after = RegionFingerprint.compute(textImage(120, 60), width, full)
        assertTrue(RegionFingerprint.hamming(before.hash, after.hash) >= 10)
    }

    @Test
    fun meanTracksBrightness() {
        val dark = RegionFingerprint.compute(IntArray(width * height) { gray(10) }, width, full)
        val bright = RegionFingerprint.compute(IntArray(width * height) { gray(250) }, width, full)
        assertEquals(10.0, dark.mean, 0.01)
        assertEquals(250.0, bright.mean, 0.01)
    }

    @Test
    fun subRegionOnlyReadsItsArea() {
        val pixels = textImage(20, 60)
        val region = FingerprintRegion(120, 0, 80, 120)
        val before = RegionFingerprint.compute(pixels, width, region)
        // 区域外的变化不影响指纹。
        val changedOutside = textImage(0, 100)
        val after = RegionFingerprint.compute(changedOutside, width, region)
        assertEquals(before.hash, after.hash)
    }

    @Test
    fun rowSourceReadsOnlySampleRows() {
        val pixels = textImage(20, 60)
        val rows = HashSet<Int>()
        RegionFingerprint.compute(
            { y, left, count, out ->
                rows.add(y)
                System.arraycopy(pixels, y * width + left, out, 0, count)
            },
            full,
        )
        assertEquals(16, rows.size)
    }

    @Test
    fun tinyRegionStillProducesHash() {
        val region = FingerprintRegion(5, 5, 1, 1)
        val hash = RegionFingerprint.compute(textImage(20, 60), width, region)
        assertEquals(0L, hash.hash)
    }

    @Test
    fun validateRejectsEmptyAndOutOfBounds() {
        assertNull(RegionFingerprint.validate(0, 0, 0, 10, width, height))
        assertNull(RegionFingerprint.validate(0, 0, 10, -1, width, height))
        assertNull(RegionFingerprint.validate(width, 0, 10, 10, width, height))
        assertNull(RegionFingerprint.validate(-20, -20, 10, 10, width, height))
        assertNull(RegionFingerprint.validate(0, 0, 10, 10, 0, 0))
    }

    @Test
    fun validateClampsPartialOverlap() {
        assertEquals(FingerprintRegion(0, 0, 10, 10), RegionFingerprint.validate(-5, -5, 15, 15, width, height))
        assertEquals(
            FingerprintRegion(190, 110, 10, 10),
            RegionFingerprint.validate(190, 110, Int.MAX_VALUE, Int.MAX_VALUE, width, height),
        )
        assertEquals(FingerprintRegion(10, 20, 30, 40), RegionFingerprint.validate(10, 20, 30, 40, width, height))
    }

    @Test
    fun hexIsZeroPaddedAndHammingCountsBits() {
        assertEquals("00000000000000ff", RegionHash.toHex(0xFFL))
        assertEquals("ffffffffffffffff", RegionHash.toHex(-1L))
        assertEquals(64, RegionFingerprint.hamming(0L, -1L))
        assertNotEquals(0, RegionFingerprint.hamming(1L, 3L))
    }
}
