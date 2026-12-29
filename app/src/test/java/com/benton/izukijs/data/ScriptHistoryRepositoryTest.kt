package com.benton.izukijs.data

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScriptHistoryRepositoryTest {

    @get:Rule val folder = TemporaryFolder()

    private val history by lazy { ScriptHistoryRepository(folder.root) }

    private fun texts(id: String) = history.list(id).map { history.read(it) }

    @Test
    fun nonAsciiNamesHaveIndependentSaveWindows() {
        history.record("草稿", "first")
        history.record("示例", "second")
        assertEquals(listOf("first"), texts("草稿"))
        assertEquals(listOf("second"), texts("示例"))
    }

    @Test
    fun deletingAFlatScriptDoesNotRemoveAProjectFilesHistory() {
        history.record("demo/main.js", "project")
        history.record("demo_main.js", "flat", force = true)
        history.deleteFor("demo_main.js")
        assertEquals(listOf("project"), texts("demo/main.js"))
        assertTrue(texts("demo_main.js").isEmpty())
    }

    @Test
    fun renameOnlyMovesTheSelectedScriptsHistory() {
        history.record("草稿", "draft")
        history.record("示例", "sample", force = true)
        history.move("示例", "renamed")
        assertEquals(listOf("sample"), texts("renamed"))
        assertEquals(listOf("draft"), texts("草稿"))
        assertTrue(texts("示例").isEmpty())
    }

    @Test
    fun longProjectPathsCanStillBeArchived() {
        val id = "demo/" + "module/".repeat(40) + "main.js"
        history.record(id, "content")
        assertEquals(listOf("content"), texts(id))
    }

    @Test
    fun simpleNamesKeepExistingVersions() {
        val old = folder.newFolder("script_history", "hello-1.2")
        File(old, "100.js").writeText("existing")
        history.record("hello-1.2", "next")
        assertEquals(listOf("next", "existing"), texts("hello-1.2"))
        history.move("hello-1.2", "新名字")
        assertEquals(listOf("next", "existing"), texts("新名字"))
    }

    @Test
    fun ambiguousLegacyFilesAreNeverMovedTrimmedOrDeletedAsOneScriptsOwn() {
        val old = folder.newFolder("script_history", "__")
        val shared = File(old, "100.js").apply { writeText("legacy") }
        repeat(22) { history.record("草稿", "draft-$it", force = true) }
        assertEquals(20, history.list("草稿").size)
        history.move("草稿", "renamed")
        history.deleteFor("示例")
        history.deleteFor("__")
        assertTrue(shared.isFile)
        assertEquals("legacy", shared.readText())
    }

    @Test
    fun legacyFilesAreRecoverableSeparatelyEvenWhenTheLiteralNameContainsUnderscores() {
        val old = folder.newFolder("script_history", "__")
        File(old, "1.js").writeText("unattributed")
        for (id in listOf("草稿", "示例", "__")) {
            assertTrue(texts(id).isEmpty())
            assertEquals(listOf("unattributed"), history.sharedLegacyVersions(id).map(history::read))
            history.record(id, "new-$id")
            assertEquals(listOf("new-$id"), texts(id))
        }
        assertTrue(history.sharedLegacyVersions("hello-1.2").isEmpty())
    }

    @Test
    fun failedForcedBackupCanBeRetriedAndDuplicateBackupIsSafe() {
        val root = folder.newFolder("script_history")
        val blocker = File(root, "demo").apply { writeText("unavailable") }
        assertFalse(history.record("demo", "draft", force = true))
        assertTrue(blocker.delete())
        assertTrue(history.record("demo", "draft", force = true))
        assertTrue(history.record("demo", "draft", force = true))
        assertEquals(listOf("draft"), texts("demo"))
    }

    @Test
    fun forcedBackupDoesNotLoseWhitespaceAndIsNotThrottled() {
        history.record("demo", "first")
        history.record("demo", "throttled")
        assertEquals(listOf("first"), texts("demo"))
        assertTrue(history.record("demo", "  ", force = true))
        assertEquals(listOf("  ", "first"), texts("demo"))
    }

    @Test
    fun previewStopsAtFirstLineOrLimitAndHandlesMissingFiles() {
        val file = folder.newFile("version.js")
        val version = ScriptVersion(file, 1, 0)
        for (end in listOf("\n", "\r", "\r\n")) {
            file.writeText("第一行" + end + "next")
            assertEquals("第一行", history.readPreview(version))
        }
        file.writeText("\nsecond")
        assertEquals("", history.readPreview(version))
        file.writeText("长".repeat(90_000))
        assertEquals("长".repeat(80), history.readPreview(version))
        file.writeText("x".repeat(79) + "🌱")
        assertEquals("x".repeat(79), history.readPreview(version))
        assertTrue(file.delete())
        assertEquals("", history.readPreview(version))
    }

    @Test
    fun forcedBackupSurvivesClockRollbackAtCapacity() {
        val dir = folder.newFolder("script_history", "clock")
        val future = System.currentTimeMillis() + 86_400_000L
        repeat(20) { File(dir, "${future + it}.js").writeText("previous-$it") }
        assertTrue(history.record("clock", "unsaved", force = true))
        assertEquals(20, history.list("clock").size)
        assertEquals("unsaved", texts("clock").first())
    }

    @Test
    fun eachHistoryDirectoryIsADirectChildEvenForPunctuationOnlyNames() {
        val root = File(folder.root, "script_history")
        history.record(".", "dot")
        val parent = history.list(".").single().file.canonicalFile.parentFile
        assertEquals(root.canonicalFile, parent.parentFile)
    }
}
