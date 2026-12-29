package com.benton.izukijs.ui.editor

import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.benton.izukijs.R
import com.benton.izukijs.di.appContainer
import com.benton.izukijs.model.ScriptInfo
import com.benton.izukijs.ui.common.LocalSnackbarController
import com.benton.izukijs.ui.common.SnackbarController
import com.benton.izukijs.ui.theme.IzukiJSTheme
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** 使用独立测试数据，从实际编辑器菜单进入版本历史。无需执行脚本或启用任何控制后端。 */
@RunWith(AndroidJUnit4::class)
class EditorVersionHistoryTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val prefix = "history-${UUID.randomUUID()}-"
    private val scripts get() = compose.activity.appContainer.scriptRepository
    private val created = mutableListOf<ScriptInfo>()
    private val notices = SnackbarHostState()

    @After
    fun cleanup() {
        scripts.deleteAll(created)
    }

    @Test
    fun restoreAndUndoAreIsolatedBetweenTwoScripts() {
        val draft = create("草稿", "draftBefore")
        val sample = create("示例", "sampleBefore")
        scripts.write(draft, "draftNow")
        scripts.write(sample, "sampleNow")
        openEditor(sample, "sampleNow")
        menu(R.string.editor_history)
        waitForText("sampleBefore")
        compose.onNodeWithText("draftBefore").assertDoesNotExist()
        restore()
        waitForEditor("sampleBefore")
        assertEquals("sampleBefore", scripts.read(sample))
        assertEquals("draftNow", scripts.read(draft))
        assertEquals("sampleNow", scripts.history.read(scripts.history.list(sample.id).first()))
        menu(R.string.editor_undo)
        waitForEditor("sampleNow")
    }

    @Test
    fun legacyHistoryRequiresOptInAndFailedBackupLeavesTextIntact() {
        val script = create("草稿", "currentDraft")
        val history = scripts.history
        history.record(script.id, "ownVersion")
        val ownDir = requireNotNull(history.list(script.id).single().file.parentFile)
        val legacy = File(ownDir.parentFile, "${prefix}__")
        check(legacy.mkdir())
        try {
            File(legacy, "100.js").writeText("legacyVersion")
            openEditor(script, "currentDraft")
            menu(R.string.editor_history)
            waitForText("ownVersion")
            compose.onNodeWithText("legacyVersion").assertDoesNotExist()
            compose.onNodeWithText(label(R.string.editor_history_legacy)).performClick()
            waitForText("legacyVersion")
            compose.onNodeWithText(label(R.string.editor_history_legacy_hint)).assertExists()

            // 仅让本测试创建的脚本无法留档，旧版文件仍可读。
            history.deleteFor(script.id)
            check(ownDir.createNewFile())
            restore()
            val failure = label(R.string.editor_history_backup_failed)
            compose.waitUntil(timeoutMillis = 10_000) { notices.currentSnackbarData?.visuals?.message == failure }
            waitForEditor("currentDraft")
            assertEquals("currentDraft", scripts.read(script))
            assertTrue(File(legacy, "100.js").isFile)
        } finally {
            legacy.deleteRecursively()
        }
    }

    @Test
    fun projectEntryUsesItsOriginalHistoryAfterSwitchingFiles() {
        val projectId = prefix + "project"
        val root = File(scripts.storageRoot(), "projects/$projectId")
        check(root.mkdirs())
        try {
            File(root, "main.js").writeText("projectBefore")
            File(root, "helper.js").writeText("helperText")
            val entry = requireNotNull(scripts.find(projectId))
            created += entry
            scripts.write(entry, "projectNow")
            openEditor(entry, "projectNow")
            switchTo("helper.js")
            waitForEditor("helperText")
            switchTo("main.js")
            waitForEditor("projectNow")
            menu(R.string.editor_history)
            waitForText("projectBefore")
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun lostModuleDraftCannotBeSavedOverProjectEntry() {
        val entry = projectWithMatchingFiles()
        val module = requireNotNull(entry.projectRoot).resolve("helper.js")
        val state = openEditor(entry, "same")
        switchTo("helper.js")
        waitForText("helper.js")
        check(module.delete())
        compose.onNode(hasSetTextAction()).performTextReplacement("moduleDraft")
        state.emulateSavedInstanceStateRestore()
        assertRecoveryInsteadOfOverwrite(entry.file)
        back()
        waitForText(label(R.string.script_edit_discard_title))
        compose.onNodeWithText(label(R.string.common_cancel)).performClick()
        compose.onNodeWithText(label(R.string.editor_conflict_save_copy)).performClick()
        compose.waitUntil(timeoutMillis = 10_000) {
            scripts.list().any { it.id.startsWith(prefix) && !it.isProjectEntry }
        }
        val copy = scripts.list().single { it.id.startsWith(prefix) && !it.isProjectEntry }
        created += copy
        assertEquals("moduleDraft", scripts.read(copy))
        assertEquals("same", scripts.read(entry))
    }

    @Test
    fun replacementProjectEntryDoesNotInheritDraftAndRetryKeepsIt() {
        val entry = projectWithMatchingFiles()
        val alternate = requireNotNull(entry.projectRoot).resolve("helper.js")
        val state = openEditor(entry, "same")
        check(entry.file.delete())
        compose.onNode(hasSetTextAction()).performTextReplacement("mainDraft")
        state.emulateSavedInstanceStateRestore()
        assertRecoveryInsteadOfOverwrite(alternate)
        entry.file.writeText("same")
        compose.onNodeWithText(label(R.string.common_retry)).performClick()
        waitForEditor("mainDraft")
        back()
        compose.waitUntil(timeoutMillis = 10_000) { entry.file.readText() == "mainDraft" }
        assertEquals("same", alternate.readText())
    }

    @Test
    fun vanishedProjectFileDoesNotOpenAsAnEmptyEditor() {
        val entry = projectWithMatchingFiles()
        openEditor(entry, "same")
        menu(R.string.editor_project_files)
        waitForText("helper.js")
        check(requireNotNull(entry.projectRoot).resolve("helper.js").delete())
        compose.onNodeWithText("helper.js").performClick()
        assertReadFailureKeeps("same")
    }

    @Test
    fun deletedConflictSourceDoesNotClearDraftOnReload() {
        val script = create("draft", "before")
        openEditor(script, "before")
        script.file.writeText("external")
        compose.onNode(hasSetTextAction()).performTextReplacement("localDraft")
        back()
        waitForText(label(R.string.editor_conflict_reload))
        check(script.file.delete())
        compose.onNodeWithText(label(R.string.editor_conflict_reload)).performClick()
        assertReadFailureKeeps("localDraft")
    }

    private fun projectWithMatchingFiles(): ScriptInfo {
        val id = prefix + "project"
        val root = File(scripts.storageRoot(), "projects/$id")
        check(root.mkdirs())
        root.resolve("main.js").writeText("same")
        root.resolve("helper.js").writeText("same")
        return requireNotNull(scripts.find(id)).also { created += it }
    }

    private fun assertRecoveryInsteadOfOverwrite(other: File) {
        val retry = hasText(label(R.string.common_retry))
        compose.waitUntil(timeoutMillis = 10_000) {
            other.readText() != "same" || compose.onAllNodes(retry).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("same", other.readText())
        compose.onNode(retry).assertExists()
    }

    private fun assertReadFailureKeeps(text: String) {
        val failure = label(R.string.editor_load_failed)
        compose.waitUntil(timeoutMillis = 10_000) {
            notices.currentSnackbarData?.visuals?.message == failure ||
                compose.onAllNodes(hasSetTextAction() and hasText("")).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction() and hasText(text)).assertExists()
    }

    @Test
    fun undoThenRepeatedBackWaitsForAutosaveAndLeavesOnce() {
        val script = create("pending", "before")
        val exits = AtomicInteger()
        openEditor(script, "before") { exits.incrementAndGet() }
        // 在真实留档前暂停 IO，主线程仍可正常响应撤销和返回。
        synchronized(scripts.history) {
            compose.onNode(hasSetTextAction()).performTextReplacement("pending")
            waitForText(label(R.string.editor_saving))
            menu(R.string.editor_undo)
            waitForEditor("before")
            repeat(2) { back() }
            assertEquals(0, exits.get())
        }
        compose.waitUntil(timeoutMillis = 10_000) { exits.get() > 0 }
        compose.waitForIdle()
        assertEquals(1, exits.get())
        assertEquals("before", scripts.read(script))
    }

    @Test
    fun typingDuringBackSaveKeepsTheNewDraftOpen() {
        val script = create("typing", "before")
        val exits = AtomicInteger()
        openEditor(script, "before") { exits.incrementAndGet() }
        synchronized(scripts.history) {
            compose.onNode(hasSetTextAction()).performTextReplacement("submitted")
            back()
            waitForText(label(R.string.editor_saving))
            compose.onNode(hasSetTextAction()).performTextReplacement("newer")
        }
        val busy = hasText(label(R.string.editor_saving))
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodes(busy).fetchSemanticsNodes().isEmpty() }
        waitForEditor("newer")
        assertEquals(0, exits.get())
        back()
        compose.waitUntil(timeoutMillis = 10_000) { exits.get() == 1 }
        assertEquals("newer", scripts.read(script))
    }

    @Test
    fun closingPickerCancelsReadAndKeepsNewTypingInOriginalDocument() {
        val entry = projectWithMatchingFiles()
        val exits = AtomicInteger()
        openEditor(entry, "same") { exits.incrementAndGet() }
        menu(R.string.editor_project_files)
        waitForText("helper.js")
        // 在仓库锁内保持内容原样，直到用户关闭选择器并输入新文字。
        scripts.update(entry) { original ->
            compose.onNodeWithText("helper.js").performClick()
            compose.onNodeWithText(label(R.string.common_close)).performClick()
            compose.onNode(hasSetTextAction()).performTextReplacement("stillEditingEntry")
            original
        }
        back()
        compose.waitUntil(timeoutMillis = 10_000) { exits.get() == 1 }
        assertEquals("stillEditingEntry", scripts.read(entry))
        assertEquals("same", requireNotNull(entry.projectRoot).resolve("helper.js").readText())
    }

    @Test
    fun savingAnOldDocumentDoesNotChangeTheActiveBaseline() = runBlocking {
        val first = create("first", "initial")
        val next = create("next", "other")
        val model = EditorViewModel(compose.activity.appContainer)
        model.bindDocument(first.id, "initial")
        val pending = synchronized(scripts.history) {
            val write = async(start = CoroutineStart.UNDISPATCHED) { model.persist(first, "saved") }
            model.bindDocument(next.id, "other")
            write
        }
        assertEquals(PersistOutcome.Saved("saved"), pending.await())
        assertEquals("saved", scripts.read(first))
        assertEquals("other", model.savedContent.value)
    }

    private fun back() {
        compose.onNodeWithContentDescription(label(R.string.common_back)).performClick()
    }

    @Test
    fun failedRenameKeepsHistoryWithTheOriginalId() {
        val script = create("draft", "entryBefore")
        scripts.write(script, "entryNow")
        check(script.file.delete())
        val result = runCatching { scripts.rename(script, prefix + "renamed") }
        assertTrue(result.isFailure)
        assertEquals("entryBefore", scripts.history.read(scripts.history.list(script.id).single()))
    }

    @Test
    fun renamingAModuleCannotReplaceAnotherFile() {
        val projectId = prefix + "modules"
        val root = File(scripts.storageRoot(), "projects/$projectId")
        check(root.mkdirs())
        try {
            File(root, "main.js").writeText("entry")
            val first = File(root, "first.js").apply { writeText("first") }
            val other = File(root, "other.js").apply { writeText("other") }
            val module = scripts.projectFiles(projectId).single { it.file == first }
            assertTrue(runCatching { scripts.rename(module, other.name) }.isFailure)
            assertEquals("first", first.readText())
            assertEquals("other", other.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    private fun switchTo(file: String) {
        menu(R.string.editor_project_files)
        waitForText(file)
        compose.onNodeWithText(file).performClick()
        val title = hasText(label(R.string.editor_project_files))
        compose.waitUntil(timeoutMillis = 10_000) { compose.onAllNodes(title).fetchSemanticsNodes().isEmpty() }
    }

    private fun create(name: String, code: String): ScriptInfo =
        scripts.create(prefix + name, code).also { created += it }

    private fun openEditor(
        script: ScriptInfo,
        text: String,
        onBack: () -> Unit = {},
    ): StateRestorationTester {
        val snackbar = SnackbarController(notices)
        val state = StateRestorationTester(compose)
        state.setContent {
            IzukiJSTheme(dynamicColor = false) {
                CompositionLocalProvider(LocalSnackbarController provides snackbar) {
                    EditorScreen(script.id, onBack = onBack)
                }
            }
        }
        waitForEditor(text)
        return state
    }

    private fun label(resId: Int) = compose.activity.getString(resId)

    private fun menu(item: Int) {
        compose.onNodeWithContentDescription(label(R.string.common_more)).performClick()
        compose.onNodeWithText(label(item)).performClick()
    }

    private fun restore() {
        compose.onNodeWithText(label(R.string.editor_history_restore)).performClick()
        waitForText(label(R.string.editor_restore_confirm_title))
        compose.onNodeWithText(label(R.string.editor_history_restore)).performClick()
    }

    private fun waitForEditor(text: String) {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(hasSetTextAction() and hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        compose.waitUntil(timeoutMillis = 10_000) {
            compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
