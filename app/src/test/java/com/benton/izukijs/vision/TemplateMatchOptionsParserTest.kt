package com.benton.izukijs.vision

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TemplateMatchOptionsParserTest {

    private fun valid(json: String): TemplateMatchOptions {
        val parsed = TemplateMatchOptionsParser.parse(JSONObject(json))
        assertTrue("应为有效选项: $json -> $parsed", parsed is TemplateOptionsParse.Valid)
        return (parsed as TemplateOptionsParse.Valid).options
    }

    private fun invalid(json: String): String {
        val parsed = TemplateMatchOptionsParser.parse(JSONObject(json))
        assertTrue("应为无效选项: $json -> $parsed", parsed is TemplateOptionsParse.Invalid)
        return (parsed as TemplateOptionsParse.Invalid).message
    }

    @Test
    fun parseColorAcceptsCommonForms() {
        assertEquals(0xFF8800, TemplateColorFilter.parseColor("#FF8800"))
        assertEquals(0xFF8800, TemplateColorFilter.parseColor("0xff8800"))
        assertEquals(0xFF8800, TemplateColorFilter.parseColor(" ff8800 "))
        // 8 位按 AARRGGBB 处理，alpha 被忽略。
        assertEquals(0xFF8800, TemplateColorFilter.parseColor("#80FF8800"))
        assertEquals(0xFF8800, TemplateColorFilter.parseColor(0xFF8800))
        // JS 里 0xFFFF8800 | 0 是负数；大数以 Long / Double 到达。
        assertEquals(0xFF8800, TemplateColorFilter.parseColor(0xFFFF8800.toInt()))
        assertEquals(0xFF8800, TemplateColorFilter.parseColor(0xFFFF8800L))
        assertEquals(0xFF8800, TemplateColorFilter.parseColor(4294936576.0))
    }

    @Test
    fun parseColorRejectsGarbage() {
        assertNull(TemplateColorFilter.parseColor(null))
        assertNull(TemplateColorFilter.parseColor(JSONObject.NULL))
        assertNull(TemplateColorFilter.parseColor(""))
        assertNull(TemplateColorFilter.parseColor("#FFF"))
        assertNull(TemplateColorFilter.parseColor("#GG0000"))
        assertNull(TemplateColorFilter.parseColor("red"))
        assertNull(TemplateColorFilter.parseColor(1.5))
        assertNull(TemplateColorFilter.parseColor(true))
    }

    @Test
    fun toleranceFromSim() {
        assertEquals(0, TemplateColorFilter.toleranceFromSim(1.0))
        assertEquals(255, TemplateColorFilter.toleranceFromSim(0.0))
        assertEquals(26, TemplateColorFilter.toleranceFromSim(0.9))
        assertEquals(0, TemplateColorFilter.toleranceFromSim(2.0))
        assertNull(TemplateColorFilter.toleranceFromSim(Double.NaN))
    }

    @Test
    fun boundsClampPerChannel() {
        val (lower, upper) = TemplateColorFilter.bounds(0xF01005, 20)
        assertArrayEquals(intArrayOf(220, 0, 0), lower)
        assertArrayEquals(intArrayOf(255, 36, 25), upper)
    }

    @Test
    fun colorPreprocessDefaults() {
        val options = valid("""{"preprocess":"color","color":"#00FF00"}""")
        assertEquals(TemplatePreprocess.COLOR, options.preprocess)
        assertEquals(0x00FF00, options.color)
        assertEquals(TemplateColorFilter.DEFAULT_TOLERANCE, options.colorTolerance)
    }

    @Test
    fun colorToleranceWinsOverSim() {
        assertEquals(
            30,
            valid("""{"preprocess":"color","color":"#000000","colorTolerance":30,"colorSim":0.5}""").colorTolerance,
        )
        assertEquals(26, valid("""{"preprocess":"color","color":"#000000","colorSim":0.9}""").colorTolerance)
        assertEquals(255, valid("""{"preprocess":"color","color":"#000000","colorTolerance":999}""").colorTolerance)
        assertEquals(0, valid("""{"preprocess":"color","color":"#000000","colorTolerance":-5}""").colorTolerance)
    }

    @Test
    fun colorPreprocessRequiresValidColor() {
        assertTrue(invalid("""{"preprocess":"color"}""").contains("color"))
        invalid("""{"preprocess":"color","color":"nope"}""")
        invalid("""{"preprocess":"color","color":null}""")
        invalid("""{"preprocess":"color","color":"#FF0000","colorTolerance":"abc"}""")
        invalid("""{"preprocess":"color","color":"#FF0000","colorSim":"abc"}""")
    }

    @Test
    fun colorFieldsIgnoredForOtherPreprocess() {
        val options = valid("""{"preprocess":"gray","color":"nope"}""")
        assertEquals(TemplatePreprocess.GRAY, options.preprocess)
        assertEquals(0, options.color)
    }

    @Test
    fun unknownPreprocessListsValidNames() {
        val message = invalid("""{"preprocess":"inrange"}""")
        assertTrue(message, message.contains("color"))
        assertTrue(message, message.contains("binary"))
    }

    @Test
    fun legacyFieldsStillParsed() {
        val options = valid("""{"preprocess":"binary","binaryThreshold":300,"baseWidth":1080,"coarse":true}""")
        assertEquals(255, options.binaryThreshold)
        assertEquals(1080, options.baseWidth)
        assertTrue(options.coarse)
        assertTrue(valid("{}").isDefault)
        assertTrue(valid("""{"preprocess":null}""").isDefault)
    }

    @Test
    fun invalidMessagesNameFieldButNeverEchoValues() {
        val secret = "token-123456"
        for ((json, field) in listOf(
            """{"preprocess":"$secret"}""" to "preprocess",
            """{"preprocess":"color","color":"$secret"}""" to "color",
            """{"preprocess":"color","color":"#FFFFFF","colorTolerance":"$secret"}""" to "colorTolerance",
            """{"preprocess":"color","color":"#FFFFFF","colorSim":"$secret"}""" to "colorSim",
        )) {
            val parsed = TemplateMatchOptionsParser.parse(JSONObject(json)) as TemplateOptionsParse.Invalid
            assertEquals(field, parsed.field)
            assertTrue(parsed.message, !parsed.message.contains(secret))
        }
    }
}
