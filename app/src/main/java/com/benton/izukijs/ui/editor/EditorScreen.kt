package com.benton.izukijs.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.benton.izukijs.R
import com.benton.izukijs.data.ScriptVersion
import com.benton.izukijs.model.ScriptInfo
import com.benton.izukijs.core.log.LogEntry
import com.benton.izukijs.runtime.CompatMode
import com.benton.izukijs.ui.appViewModel
import com.benton.izukijs.ui.common.ConfirmDialog
import com.benton.izukijs.ui.common.IzukiPageScaffold
import com.benton.izukijs.ui.common.LocalSnackbarController
import com.benton.izukijs.ui.common.ScriptEnvDialog
import com.benton.izukijs.ui.common.formatDateTime
import com.benton.izukijs.ui.common.stableTopAppBarColors
import com.benton.izukijs.ui.common.rememberAppHaptics
import com.benton.izukijs.ui.console.ConsolePanel
import com.benton.izukijs.ui.rememberAppContainer
import com.benton.izukijs.ui.theme.LocalIzukiDarkTheme
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(scriptId: String, onBack: () -> Unit) {
    val container = rememberAppContainer()
    val viewModel: EditorViewModel = appViewModel { EditorViewModel(it) }
    val history by viewModel.history.collectAsStateWithLifecycle()
    val runPrompt by viewModel.runPrompt.collectAsStateWithLifecycle()
    val persistedContent by viewModel.savedContent.collectAsStateWithLifecycle()
    val saving by viewModel.saving.collectAsStateWithLifecycle()
    val conflict by viewModel.conflict.collectAsStateWithLifecycle()
    val canUndo by viewModel.canUndo.collectAsStateWithLifecycle()
    val canRedo by viewModel.canRedo.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val resources = LocalResources.current
    val snackbar = LocalSnackbarController.current
    val haptics = rememberAppHaptics()

    var script by remember(scriptId) { mutableStateOf<ScriptInfo?>(null) }
    // 项目入口与项目内文件共用同一个编辑器路由；activeFile 只影响当前编辑的文档。
    var activeFile by remember(scriptId) { mutableStateOf<ScriptInfo?>(null) }
    var activeFileId by rememberSaveable(scriptId) { mutableStateOf<String?>(null) }
    var switchingFile by remember(scriptId) { mutableStateOf<Job?>(null) }
    var projectFilesOpen by remember(scriptId) { mutableStateOf(false) }
    var projectFiles by remember(scriptId) { mutableStateOf(emptyList<ScriptInfo>()) }
    var notFound by remember(scriptId) { mutableStateOf(false) }
    var loadError by remember(scriptId) { mutableStateOf(false) }
    var reloadToken by remember(scriptId) { mutableStateOf(0) }
    // 编辑内容与查找条件用 rememberSaveable：旋转 / 折叠屏 / 进程回收后不丢失未落盘的改动。
    var editorValue by rememberSaveable(scriptId, stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(""))
    }
    var savedCode by rememberSaveable(scriptId) { mutableStateOf("") }
    // 项目 id 不变时，main.js 删除后仍可能解析到另一个入口。恢复草稿前核对原文件。
    var loadedPath by rememberSaveable(scriptId) { mutableStateOf<String?>(null) }
    var consoleCollapsed by rememberSaveable(scriptId) { mutableStateOf(true) }

    // 版本历史 / 运行参数由 ViewModel 承载；这里只保留弹窗开关。
    var historyMenuOpen by remember(scriptId) { mutableStateOf(false) }
    var variablesOpen by remember(scriptId) { mutableStateOf(false) }

    // 查找 / 替换
    var findVisible by rememberSaveable(scriptId) { mutableStateOf(false) }
    var query by rememberSaveable(scriptId) { mutableStateOf("") }
    var replacement by rememberSaveable(scriptId) { mutableStateOf("") }
    var showReplaceAllConfirm by rememberSaveable(scriptId) { mutableStateOf(false) }
    var pendingRestore by remember(scriptId) { mutableStateOf<ScriptVersion?>(null) }
    var restoring by remember(scriptId) { mutableStateOf(false) }
    var activeMatch by remember(scriptId) { mutableStateOf(0) }
    var editorFocused by remember(scriptId) { mutableStateOf(false) }

    val focusRequester = remember(scriptId) { FocusRequester() }
    val findFocus = remember(scriptId) { FocusRequester() }

    val running by container.scriptExecutionManager.running.collectAsStateWithLifecycle()
    // 保留 State 而非解包：日志在子组件内读取，避免每次日志刷新都重组整个编辑器（含文本框排版）。
    val logsState = container.logBus.entries.collectAsStateWithLifecycle()
    val editorSettings by container.editorSettingsRepository.settings.collectAsStateWithLifecycle()
    // 变量弹窗直接观察仓库，运行中 state.set() 的变化也能实时刷新。
    val envData by container.scriptEnvRepository.data.collectAsStateWithLifecycle()
    val isDark = LocalIzukiDarkTheme.current
    val highlighter = remember(isDark) {
        JsSyntaxHighlighter(
            if (isDark) JsSyntaxHighlighter.Palette.dark() else JsSyntaxHighlighter.Palette.light(),
        )
    }

    LaunchedEffect(scriptId, reloadToken) {
        loadError = false
        notFound = false
        try {
            val found = container.scriptRepository.findAsync(scriptId)
            val targetId = activeFileId ?: scriptId
            val target = if (targetId == scriptId) found else container.scriptRepository.findAsync(targetId)
            if (found == null || target == null || (loadedPath != null && loadedPath != target.file.absolutePath)) {
                notFound = true
                return@LaunchedEffect
            }
            // 恢复失败时保留原草稿。只在首次打开时从磁盘初始化编辑区。
            if (loadedPath == null) {
                val text = container.scriptRepository.readForEditorAsync(target)
                if (text == null) {
                    loadError = true
                    return@LaunchedEffect
                }
                editorValue = TextFieldValue(text)
                savedCode = text
                loadedPath = target.file.absolutePath
                viewModel.clearHistory()
            }
            viewModel.bindDocument(target.editorDocument(found).id, savedCode)
            script = found
            activeFileId = target.id
            activeFile = target
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            loadError = true
        }
    }

    val current = activeFile
    if (current == null) {
        val hasDraft = loadedPath != null && editorValue.text != savedCode
        var copying by remember { mutableStateOf(false) }
        var copyName by rememberSaveable(scriptId) { mutableStateOf<String?>(null) }
        var confirmDiscard by remember { mutableStateOf(false) }
        fun leave() {
            if (copying) return
            if (hasDraft && copyName == null) confirmDiscard = true else onBack()
        }
        BackHandler(enabled = hasDraft) { leave() }
        if (confirmDiscard) {
            ConfirmDialog(
                title = stringResource(R.string.script_edit_discard_title),
                message = stringResource(R.string.script_edit_discard_message),
                confirmLabel = stringResource(R.string.script_edit_discard),
                destructive = true,
                onConfirm = onBack,
                onDismiss = { confirmDiscard = false },
            )
        }
        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(R.string.editor_title)) },
                    colors = stableTopAppBarColors(),
                    navigationIcon = {
                        IconButton(onClick = { leave() }, enabled = !copying) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.common_back),
                            )
                        }
                    },
                )
            },
        ) { padding ->
            Box(
                modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    notFound || loadError -> Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val id = activeFileId ?: scriptId
                        Text(
                            if (notFound) {
                                stringResource(R.string.editor_not_found, id)
                            } else {
                                stringResource(R.string.editor_load_failed)
                            },
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(8.dp))
                        val copy = copyName
                        if (copy != null) {
                            Text(stringResource(R.string.editor_conflict_copy_created, copy))
                        } else if (hasDraft) {
                            Text(stringResource(R.string.editor_recover_draft))
                            TextButton(enabled = !copying, onClick = {
                                if (copying) return@TextButton
                                copying = true
                                scope.launch {
                                    // 为文件扩展名、副本后缀和重名序号预留空间。
                                    val name = id.take(64).trimEnd { it.isHighSurrogate() }
                                    val desired = resources.getString(R.string.editor_conflict_copy_name, name)
                                    try {
                                        copyName = container.scriptRepository.createAsync(desired, editorValue.text).name
                                    } catch (e: kotlinx.coroutines.CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        copyName = null
                                    } finally {
                                        copying = false
                                    }
                                    if (copyName == null) {
                                        snackbar.show(resources.getString(R.string.editor_conflict_copy_failed))
                                    }
                                }
                            }) {
                                Text(stringResource(R.string.editor_conflict_save_copy))
                            }
                        }
                        TextButton(enabled = !copying, onClick = { reloadToken++ }) {
                            Text(stringResource(R.string.common_retry))
                        }
                    }

                    else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator()
                        Spacer(Modifier.height(12.dp))
                        Text(
                            stringResource(R.string.editor_loading),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        return
    }

    LaunchedEffect(persistedContent) {
        persistedContent?.let { savedCode = it }
    }

    // 项目入口既能从脚本中心打开，也能从项目文件列表返回。保存和版本历史共用同一份归档。
    val document = current.editorDocument(script)
    val text = editorValue.text
    // 兼容提示只读分析源码，不改变编辑器内容；用户忽略后本次编辑会话不再打扰。
    // 分析会复制整份源码并跑多条正则，输入期间防抖到默认线程，避免大文件打字卡顿。
    var compatAnalysis by remember(current.id) { mutableStateOf<CompatMode.Analysis?>(null) }
    LaunchedEffect(current.id, text) {
        val snapshot = text
        delay(COMPAT_ANALYZE_DELAY_MS)
        // 已启用兼容的脚本不再需要迁移提示，analyze 会跳过整份源码扫描。
        compatAnalysis = withContext(Dispatchers.Default) { CompatMode.analyzeForEditor(snapshot) }
    }
    var compatHintDismissed by rememberSaveable(current.id) { mutableStateOf(false) }
    // ViewModel 的保存基准优先于本地镜像，避免并发保存完成顺序造成误判。
    val effectiveSaved = persistedContent ?: savedCode
    val dirty = text != effectiveSaved

    val completionToken = if (editorFocused && !findVisible && editorValue.selection.collapsed) {
        ApiSuggestions.tokenAt(text, editorValue.selection.start)
    } else {
        null
    }
    val completions = remember(completionToken) {
        completionToken?.let { ApiSuggestions.suggestions(it) } ?: emptyList()
    }

    val effectiveQuery = if (findVisible) query else ""
    val matches = remember(text, effectiveQuery) {
        if (effectiveQuery.isEmpty()) emptyList() else findAllMatches(text, effectiveQuery)
    }
    val activeIndex = if (matches.isEmpty()) -1 else activeMatch.coerceIn(0, matches.lastIndex)
    val activeRange = matches.getOrNull(activeIndex)
    LaunchedEffect(query) { activeMatch = 0 }
    // 打开查找时聚焦查找框，省去一次点击。
    LaunchedEffect(findVisible) { if (findVisible) findFocus.requestFocus() }

    val matchColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.3f)
    val activeMatchColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.6f)
    val visualTransformation = remember(highlighter, matches, activeRange, matchColor, activeMatchColor) {
        MatchHighlightTransformation(highlighter, matches, matchColor, activeMatchColor, activeRange)
    }

    fun snapshot() = EditorTextState(
        text = editorValue.text,
        selectionStart = editorValue.selection.start,
        selectionEnd = editorValue.selection.end,
    )

    fun valueOf(state: EditorTextState) = TextFieldValue(
        text = state.text,
        selection = TextRange(state.selectionStart, state.selectionEnd),
    )

    fun applyCompletion(suggestion: ApiSuggestion) {
        val cursor = editorValue.selection.start
        val start = ApiSuggestions.tokenStart(text, cursor)
        // 光标位于 token 中间时把后缀一起替换，避免补全后出现 "selector.x.x" 之类的重复。
        val end = ApiSuggestions.tokenEnd(text, cursor)
        val inserted = suggestion.text
        val newText = text.substring(0, start) + inserted + text.substring(end)
        viewModel.recordEdit(snapshot(), force = true)
        editorValue = TextFieldValue(
            text = newText,
            selection = TextRange(start + inserted.length),
        )
        focusRequester.requestFocus()
    }

    // 程序化编辑（替换等），始终单独占一格历史；并重置合并窗口，
    // 避免紧随其后的输入被并入同一步撤销。
    fun applyEdit(newText: String, newSelection: TextRange) {
        if (newText == editorValue.text) return
        viewModel.recordEdit(snapshot(), force = true)
        viewModel.resetEditCoalescing()
        editorValue = TextFieldValue(newText, newSelection)
    }

    fun undo() {
        val state = viewModel.undo(snapshot()) ?: return
        editorValue = valueOf(state)
    }

    fun redo() {
        val state = viewModel.redo(snapshot()) ?: return
        editorValue = valueOf(state)
    }

    fun focusMatch(index: Int) {
        val range = matches.getOrNull(index) ?: return
        activeMatch = index
        editorValue = editorValue.copy(selection = TextRange(range.first, range.last + 1))
        focusRequester.requestFocus()
    }

    fun findNext() {
        val index = EditorTextOps.nextMatch(activeIndex, matches.size)
        if (index >= 0) focusMatch(index)
    }

    fun findPrev() {
        val index = EditorTextOps.previousMatch(activeIndex, matches.size)
        if (index >= 0) focusMatch(index)
    }

    fun replaceCurrent() {
        val range = matches.getOrNull(activeIndex) ?: return
        val newText = EditorTextOps.replaceRange(text, range, replacement)
        applyEdit(newText, TextRange(range.first + replacement.length))
    }

    fun replaceAllMatches() {
        if (effectiveQuery.isEmpty()) return
        val newText = text.replace(effectiveQuery, replacement)
        if (newText == text) return
        showReplaceAllConfirm = true
    }

    fun performReplaceAll() {
        if (effectiveQuery.isEmpty()) return
        val newText = text.replace(effectiveQuery, replacement)
        if (newText == text) return
        applyEdit(newText, TextRange(editorValue.selection.start.coerceAtMost(newText.length)))
    }

    fun handleShortcut(event: KeyEvent): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        if (event.key == Key.Escape && findVisible) {
            findVisible = false
            focusRequester.requestFocus()
            return true
        }
        if (!event.isCtrlPressed) return false
        return when (event.key) {
            Key.Z -> {
                if (event.isShiftPressed) redo() else undo()
                true
            }

            Key.Y -> {
                redo()
                true
            }

            Key.F -> {
                findVisible = true
                true
            }

            else -> false
        }
    }

    // 串行写盘与保存基准都由 ViewModel 负责；这里只根据结果决定是否继续后续动作。
    suspend fun persist(content: String, force: Boolean = false): PersistOutcome =
        viewModel.persist(document, content, force = force)

    fun openHistory() {
        viewModel.openHistory(document)
    }

    fun restoreVersion(version: ScriptVersion) {
        if (restoring) return
        restoring = true
        val before = snapshot()
        scope.launch {
            val message = try {
                val content = viewModel.readVersion(version)
                when {
                    content == null -> R.string.editor_history_restore_failed
                    !viewModel.recordCurrent(document.id, before.text) -> R.string.editor_history_backup_failed
                    else -> when (val outcome = persist(content)) {
                        is PersistOutcome.Saved -> {
                            editorValue = TextFieldValue(outcome.content)
                            viewModel.recordEdit(before, force = true)
                            R.string.editor_history_restored
                        }
                        is PersistOutcome.Conflict -> null
                        is PersistOutcome.Failed -> R.string.editor_save_failed
                    }
                }
            } finally {
                restoring = false
            }
            message?.let { snackbar.show(resources.getString(it)) }
        }
    }

    // 自动保存：停止输入片刻后静默落盘，避免只依赖返回时写盘导致丢失。
    // 写盘用 NonCancellable 包裹，防止下一次按键取消协程时写到一半被中断。
    // 冲突未解决时暂停自动保存，避免每次输入都重复失败。
    LaunchedEffect(text, editorSettings.autoSave, effectiveSaved, restoring) {
        if (restoring || !editorSettings.autoSave) return@LaunchedEffect
        if (conflict != null) return@LaunchedEffect
        if (text == effectiveSaved) return@LaunchedEffect
        delay(AUTOSAVE_DELAY_MS)
        when (persist(text)) {
            is PersistOutcome.Failed ->
                snackbar.show(resources.getString(R.string.editor_save_failed))

            else -> Unit
        }
    }

    // 即使撤销到了保存基准，较早的自动保存仍可能正在写盘。最后的编辑结果必须排在它之后。
    var savingForBack by remember(current.id) { mutableStateOf(false) }
    fun saveAndThen(action: () -> Unit) {
        if (savingForBack) return
        val content = editorValue.text
        if (!viewModel.saving.value && content == viewModel.savedContent.value) {
            action()
            return
        }
        savingForBack = true
        scope.launch {
            val outcome = try {
                persist(content)
            } finally {
                savingForBack = false
            }
            // 写盘可在页面离开后完成，但旧页面不能再次导航或带走用户刚输入的内容。
            if (!isActive || activeFile != current) return@launch
            when (outcome) {
                is PersistOutcome.Saved -> if (editorValue.text == content && outcome.content == content) action()
                is PersistOutcome.Conflict -> Unit
                is PersistOutcome.Failed ->
                    snackbar.show(resources.getString(R.string.editor_save_failed))
            }
        }
    }

    /** 查找栏打开时优先关闭查找，而不是直接保存退出编辑器。 */
    fun requestBack() {
        if (conflict != null) return
        if (findVisible) {
            findVisible = false
        } else {
            saveAndThen(onBack)
        }
    }

    fun startRun(runText: String, message: Int? = null) {
        haptics.tap()
        val fullText = editorValue.text
        scope.launch {
            val outcome = if (fullText == effectiveSaved) {
                PersistOutcome.Saved(fullText)
            } else {
                persist(fullText)
            }
            when (outcome) {
                is PersistOutcome.Saved -> {
                    message?.let {
                        // 提示异步展示，不能挡住真正的运行请求。
                        scope.launch { snackbar.show(resources.getString(it)) }
                    }
                    viewModel.requestRun(current, runText)
                }

                is PersistOutcome.Conflict -> Unit
                is PersistOutcome.Failed ->
                    snackbar.show(resources.getString(R.string.editor_save_failed))
            }
        }
    }

    fun closeProjectFiles() {
        switchingFile?.cancel()
        switchingFile = null
        projectFilesOpen = false
    }

    fun openProjectFile(file: ScriptInfo) {
        if (file.id == current.id) {
            closeProjectFiles()
            return
        }
        // 只接受最后一次选择。关闭弹窗也要取消在途读取，防止覆盖随后输入的文字。
        switchingFile?.cancel()
        switchingFile = scope.launch {
            val draft = editorValue.text
            if (viewModel.saving.value || draft != viewModel.savedContent.value) {
                val outcome = persist(draft)
                if (!isActive) return@launch
                when (outcome) {
                    is PersistOutcome.Saved -> if (outcome.content != draft) return@launch
                    is PersistOutcome.Conflict -> {
                        projectFilesOpen = false
                        return@launch
                    }
                    is PersistOutcome.Failed -> {
                        projectFilesOpen = false
                        snackbar.show(resources.getString(R.string.editor_save_failed))
                        return@launch
                    }
                }
            }
            val content = container.scriptRepository.readForEditorAsync(file)
            if (!isActive || activeFile != current || editorValue.text != draft) return@launch
            if (content == null) {
                projectFilesOpen = false
                snackbar.show(resources.getString(R.string.editor_load_failed))
                return@launch
            }
            activeFile = file
            activeFileId = file.id
            loadedPath = file.file.absolutePath
            viewModel.bindDocument(file.editorDocument(script).id, content)
            viewModel.clearHistory()
            editorValue = TextFieldValue(content)
            savedCode = content
            projectFilesOpen = false
        }
    }

    BackHandler { requestBack() }

    IzukiPageScaffold(
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    current.name,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (saving) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.editor_saving),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else if (dirty) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.editor_unsaved),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        onBack = { requestBack() },
        actions = {
                    IconButton(onClick = { findVisible = !findVisible }) {
                        Icon(
                            Icons.Filled.Search,
                            contentDescription = stringResource(R.string.editor_find),
                        )
                    }
                    Box {
                        IconButton(onClick = { historyMenuOpen = true }) {
                            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.common_more))
                        }
                        DropdownMenu(
                            expanded = historyMenuOpen,
                            onDismissRequest = { historyMenuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_undo)) },
                                enabled = canUndo,
                                onClick = {
                                    historyMenuOpen = false
                                    undo()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_redo)) },
                                enabled = canRedo,
                                onClick = {
                                    historyMenuOpen = false
                                    redo()
                                },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_history)) },
                                onClick = {
                                    historyMenuOpen = false
                                    openHistory()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_run_from_cursor)) },
                                onClick = {
                                    historyMenuOpen = false
                                    startRun(
                                        EditorTextOps.codeFromCursor(
                                            editorValue.text,
                                            editorValue.selection.min,
                                        ),
                                        R.string.editor_run_from_cursor_hint,
                                    )
                                },
                            )
                            if (!editorValue.selection.collapsed) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_run_selection)) },
                                    onClick = {
                                        historyMenuOpen = false
                                        val selection = editorValue.selection
                                        startRun(
                                            runText = editorValue.text.substring(selection.min, selection.max),
                                            message = R.string.editor_run_selection,
                                        )
                                    },
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.editor_variables)) },
                                onClick = {
                                    historyMenuOpen = false
                                    variablesOpen = true
                                },
                            )
                            if (current.projectRoot != null) {
                                HorizontalDivider()
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.editor_project_files)) },
                                    onClick = {
                                        historyMenuOpen = false
                                        scope.launch {
                                            projectFiles = withContext(Dispatchers.IO) {
                                                container.scriptRepository.projectFiles(
                                                    current.projectRoot.name,
                                                )
                                            }
                                            projectFilesOpen = true
                                        }
                                    },
                                )
                            }
                        }
                    }
                    if (running) {
                        IconButton(onClick = {
                            haptics.reject()
                            container.scriptExecutionManager.requestStop()
                        }) {
                            Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.common_stop))
                        }
                    } else {
                        IconButton(onClick = {
                            // 主运行按钮始终运行完整脚本；只运行选区必须从溢出菜单显式选择。
                            startRun(runText = editorValue.text)
                        }) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = stringResource(R.string.common_run))
                        }
                    }
        },
    ) { padding ->
        BoxWithConstraints(modifier = Modifier.fillMaxSize().padding(padding).imePadding()) {
            val density = LocalDensity.current
            val minExpanded = 140.dp
            val maxExpanded = (maxHeight * 0.8f).coerceAtLeast(minExpanded)
            var consoleHeight by remember(scriptId) { mutableStateOf(editorSettings.consoleHeightDp.dp) }
            // 设置里改动控制台高度、或配置异步载入后，同步一次；拖动保存回同值时无副作用。
            LaunchedEffect(editorSettings.consoleHeightDp) {
                consoleHeight = editorSettings.consoleHeightDp.dp
            }
            val drawerHeight = consoleHeight.coerceIn(minExpanded, maxExpanded)

            Column(modifier = Modifier.fillMaxSize()) {
                if (findVisible) {
                    FindReplacePanel(
                        query = query,
                        queryFocus = findFocus,
                        onQueryChange = { query = it },
                        replacement = replacement,
                        onReplacementChange = { replacement = it },
                        matchCount = matches.size,
                        activePosition = if (activeIndex >= 0) activeIndex + 1 else 0,
                        onPrev = { findPrev() },
                        onNext = { findNext() },
                        onReplace = { replaceCurrent() },
                        onReplaceAll = { replaceAllMatches() },
                        onClose = {
                            findVisible = false
                            focusRequester.requestFocus()
                        },
                    )
                }

                val analysis = compatAnalysis
                if (analysis != null && !analysis.enabled && !compatHintDismissed &&
                    analysis.signals.isNotEmpty()
                ) {
                    CompatHintBanner(
                        signals = analysis.signals,
                        uiUnsupported = analysis.signals.any { it.code == "ui-mode" },
                        onEnable = {
                            val header = CompatMode.HEADER + "\n"
                            val selection = editorValue.selection
                            applyEdit(
                                header + editorValue.text,
                                TextRange(
                                    selection.start + header.length,
                                    selection.end + header.length,
                                ),
                            )
                            compatHintDismissed = true
                        },
                        onDismiss = { compatHintDismissed = true },
                    )
                }

                val baseStyle = LocalTextStyle.current
                val editorColor = MaterialTheme.colorScheme.onSurface
                val editorStyle = remember(baseStyle, editorSettings.fontSizeSp, editorColor) {
                    baseStyle.copy(
                        color = editorColor,
                        fontFamily = FontFamily.Monospace,
                        fontSize = editorSettings.fontSizeSp.sp,
                        lineHeight = (editorSettings.fontSizeSp * LINE_HEIGHT_RATIO).sp,
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(8.dp)
                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                        .padding(12.dp),
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        BasicTextField(
                            value = editorValue,
                            onValueChange = { newValue ->
                                if (newValue.text != editorValue.text) {
                                    viewModel.recordEdit(snapshot(), force = false)
                                }
                                editorValue = newValue
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f)
                                .focusRequester(focusRequester)
                                .onFocusChanged { editorFocused = it.isFocused }
                                .onPreviewKeyEvent { event -> handleShortcut(event) },
                            textStyle = editorStyle,
                            visualTransformation = visualTransformation,
                            keyboardOptions = KeyboardOptions(
                                capitalization = KeyboardCapitalization.None,
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Ascii,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            decorationBox = { inner ->
                                if (text.isEmpty()) {
                                    Text(
                                        stringResource(R.string.editor_placeholder),
                                        style = editorStyle,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                inner()
                            },
                        )
                        if (completions.isNotEmpty()) {
                            HorizontalDivider(modifier = Modifier.padding(top = 6.dp))
                            LazyRow(
                                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                items(completions) { suggestion ->
                                    SuggestionChip(
                                        onClick = { applyCompletion(suggestion) },
                                        label = { Text(suggestion.text) },
                                    )
                                }
                            }
                        }
                    }
                }
                HorizontalDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .draggable(
                            orientation = Orientation.Vertical,
                            state = rememberDraggableState { dy ->
                                val dyDp = with(density) { dy.toDp() }
                                consoleHeight = (consoleHeight - dyDp).coerceIn(minExpanded, maxExpanded)
                                if (consoleCollapsed && dy < 0f) consoleCollapsed = false
                            },
                            onDragStopped = {
                                val clamped = consoleHeight.coerceIn(minExpanded, maxExpanded)
                                consoleHeight = clamped
                                container.editorSettingsRepository.save(
                                    editorSettings.copy(consoleHeightDp = clamped.value.roundToInt()),
                                )
                            },
                        )
                        .clickable {
                            if (consoleCollapsed) {
                                consoleHeight = consoleHeight.coerceAtLeast(minExpanded)
                                consoleCollapsed = false
                            } else {
                                consoleCollapsed = true
                            }
                        }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.editor_console), style = MaterialTheme.typography.titleSmall)
                    LogCountBadge(logsState)
                    Spacer(Modifier.weight(1f))
                    Icon(
                        if (consoleCollapsed) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown,
                        contentDescription = stringResource(
                            if (consoleCollapsed) R.string.editor_expand_console else R.string.editor_collapse_console,
                        ),
                        modifier = Modifier.size(20.dp),
                    )
                }
                if (!consoleCollapsed) {
                    EditorConsolePanel(
                        logsState = logsState,
                        onClear = { container.logBus.clear() },
                        modifier = Modifier.fillMaxWidth().height(drawerHeight),
                    )
                }
            }
        }
    }

    if (variablesOpen) {
        val entry = envData[current.id]
        EditorVariablesDialog(
            env = entry?.values.orEmpty(),
            state = entry?.state.orEmpty(),
            onDismiss = { variablesOpen = false },
        )
    }

    if (projectFilesOpen) {
        AlertDialog(
            onDismissRequest = { closeProjectFiles() },
            title = { Text(stringResource(R.string.editor_project_files)) },
            text = {
                if (projectFiles.isEmpty()) {
                    Text(stringResource(R.string.editor_project_files_empty))
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                        items(projectFiles, key = { it.id }) { file ->
                            TextButton(
                                onClick = { openProjectFile(file) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    file.relativePath ?: file.name,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { closeProjectFiles() }) {
                    Text(stringResource(R.string.common_close))
                }
            },
        )
    }

    if (history.open) {
        EditorHistoryDialog(
            history = history,
            onSwitchHistory = { viewModel.openHistory(document, sharedLegacy = it) },
            onDismiss = { viewModel.closeHistory() },
            onRestore = {
                pendingRestore = it
                viewModel.closeHistory()
            },
        )
    }

    pendingRestore?.let { version ->
        ConfirmDialog(
            title = stringResource(R.string.editor_restore_confirm_title),
            message = stringResource(R.string.editor_restore_confirm_message),
            confirmLabel = stringResource(R.string.editor_history_restore),
            destructive = true,
            onConfirm = {
                pendingRestore = null
                restoreVersion(version)
            },
            onDismiss = { pendingRestore = null },
        )
    }

    // 保持模态直到读取、备份和写盘全部结束，避免迟到的恢复结果覆盖新输入。
    if (restoring) {
        Dialog(onDismissRequest = {}) { CircularProgressIndicator() }
    }

    if (showReplaceAllConfirm) {
        ConfirmDialog(
            title = stringResource(R.string.editor_replace_all_confirm_title),
            message = stringResource(R.string.editor_replace_all_confirm_message),
            confirmLabel = stringResource(R.string.editor_replace_all),
            destructive = true,
            onConfirm = {
                showReplaceAllConfirm = false
                performReplaceAll()
            },
            onDismiss = { showReplaceAllConfirm = false },
        )
    }

    runPrompt?.let { prompt ->
        ScriptEnvDialog(
            scriptName = current.name,
            fields = prompt.fields,
            initial = prompt.initial,
            onDismiss = { viewModel.dismissRun() },
            onConfirm = { values -> viewModel.confirmRun(current, values) },
        )
    }

    if (conflict != null) {
        EditorConflictDialog(
            scriptName = current.name,
            onReload = {
                scope.launch {
                    val disk = container.scriptRepository.readForEditorAsync(current)
                    if (disk == null) {
                        snackbar.show(resources.getString(R.string.editor_load_failed))
                        return@launch
                    }
                    val before = snapshot()
                    viewModel.recordEdit(before, force = true)
                    editorValue = TextFieldValue(disk)
                    viewModel.resetSavedContent(document.id, disk)
                }
            },
            onOverwrite = {
                scope.launch {
                    when (val outcome = persist(editorValue.text, force = true)) {
                        is PersistOutcome.Saved -> {
                            scope.launch {
                                snackbar.show(resources.getString(R.string.editor_conflict_overwritten))
                            }
                        }

                        is PersistOutcome.Conflict -> Unit
                        is PersistOutcome.Failed ->
                            snackbar.show(resources.getString(R.string.editor_save_failed))
                    }
                }
            },
            onSaveCopy = {
                scope.launch {
                    val copyName = resources.getString(R.string.editor_conflict_copy_name, current.name)
                    val created = runCatching {
                        container.scriptRepository.createAsync(copyName, editorValue.text)
                    }.getOrNull()
                    if (created == null) {
                        snackbar.show(resources.getString(R.string.editor_conflict_copy_failed))
                        return@launch
                    }
                    // 本地内容已经安全保存到副本，原脚本重新加载磁盘版本退出冲突。
                    val disk = container.scriptRepository.readForEditorAsync(current)
                    if (disk != null) {
                        val before = snapshot()
                        viewModel.recordEdit(before, force = true)
                        editorValue = TextFieldValue(disk)
                        viewModel.resetSavedContent(document.id, disk)
                    } else {
                        viewModel.clearConflict()
                    }
                    scope.launch {
                        snackbar.show(
                            resources.getString(R.string.editor_conflict_copy_created, created.name),
                        )
                    }
                }
            },
            onDismiss = { viewModel.clearConflict() },
        )
    }
}

@Composable
private fun CompatHintBanner(
    signals: List<CompatMode.Signal>,
    uiUnsupported: Boolean,
    onEnable: () -> Unit,
    onDismiss: () -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.editor_compat_hint_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    stringResource(
                        R.string.editor_compat_hint_detail,
                        signals.take(3).joinToString(" / ") { it.label },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
                if (uiUnsupported) {
                    Text(
                        stringResource(R.string.editor_compat_ui_unsupported),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            // "ui" / Node 引擎指令即使写入标记也会在运行时被拒绝，直接禁用避免误导。
            TextButton(onClick = onEnable, enabled = !uiUnsupported) {
                Text(stringResource(R.string.editor_compat_enable))
            }
            IconButton(onClick = onDismiss) {
                Icon(
                    Icons.Filled.Close,
                    contentDescription = stringResource(R.string.editor_compat_dismiss),
                )
            }
        }
    }
}

private const val AUTOSAVE_DELAY_MS = 800L
private const val COMPAT_ANALYZE_DELAY_MS = 300L
private const val LINE_HEIGHT_RATIO = 1.4f

