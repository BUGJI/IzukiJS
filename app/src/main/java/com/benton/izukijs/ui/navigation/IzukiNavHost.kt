package com.benton.izukijs.ui.navigation

import android.net.Uri
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.navigation
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.benton.izukijs.R
import com.benton.izukijs.core.navigation.AppRoutes
import com.benton.izukijs.ui.adb.AdbSetupScreen
import com.benton.izukijs.ui.ai.AiAgentScreen
import com.benton.izukijs.ui.common.IzukiPageScaffold
import com.benton.izukijs.ui.common.LocalSnackbarController
import com.benton.izukijs.ui.common.PageColumn
import com.benton.izukijs.ui.common.SnackbarController
import com.benton.izukijs.ui.common.findActivity
import com.benton.izukijs.ui.editor.EditorScreen
import com.benton.izukijs.ui.flow.FlowEditScreen
import com.benton.izukijs.ui.flow.FlowScreen
import com.benton.izukijs.ui.hid.HidSetupScreen
import com.benton.izukijs.ui.logs.LogsScreen
import com.benton.izukijs.ui.mcp.McpServerScreen
import com.benton.izukijs.ui.permission.PermissionScreen
import com.benton.izukijs.ui.run.RunScreen
import com.benton.izukijs.ui.schedule.ScheduleScreen
import com.benton.izukijs.ui.scriptedit.ScriptEditScreen
import com.benton.izukijs.ui.scripts.ScriptsScreen
import com.benton.izukijs.ui.settings.NotificationChannelPage
import com.benton.izukijs.ui.settings.RecordingDetailPage
import com.benton.izukijs.ui.settings.SettingsCategory
import com.benton.izukijs.ui.settings.SettingsDetailScreen
import com.benton.izukijs.ui.settings.SettingsScreen
import com.benton.izukijs.ui.update.UpdatePromptHost
import com.benton.izukijs.ui.remote.RemoteConnectionScreen
import com.benton.izukijs.ui.remote.RemoteGrantsScreen
import com.benton.izukijs.ui.remote.RemoteOverviewScreen
import com.benton.izukijs.ui.virtualscreen.VirtualScreenScreen
import kotlinx.coroutines.launch

object Routes {
    const val ARG_SCRIPT_ID = "scriptId"
    const val ARG_SETTINGS_CATEGORY = "category"
    const val ARG_FLOW_ID = "flowId"
    const val ARG_RECORDING_ID = "recordingId"
    const val ARG_CHANNEL_ID = "channelId"

    /** 主界面占位路由：四个底部标签由 [HorizontalPager] 承载，此路由只作为详情页的返回落点。 */
    const val MAIN = AppRoutes.MAIN

    /** 通知点击后的主界面标签路由；由 [IzukiNavHost] 切换 pager 处理。 */
    const val TAB_RUN = AppRoutes.TAB_RUN
    const val TAB_SCRIPTS = AppRoutes.TAB_SCRIPTS
    const val TAB_LOGS = AppRoutes.TAB_LOGS
    const val TAB_SETTINGS = AppRoutes.TAB_SETTINGS

    const val SETTINGS_DETAIL = "settings/{$ARG_SETTINGS_CATEGORY}"
    const val RECORDING_DETAIL = "recording/{$ARG_RECORDING_ID}"
    const val NOTIFY_CHANNEL_NEW = "notify_channel_new"
    const val NOTIFY_CHANNEL_EDIT = "notify_channel/{$ARG_CHANNEL_ID}"
    const val EDITOR = "editor/{$ARG_SCRIPT_ID}"
    const val SCRIPT_EDIT = "script_edit/{$ARG_SCRIPT_ID}"
    const val SETUP = AppRoutes.SETUP
    const val SCHEDULE = AppRoutes.SCHEDULE
    const val FLOWS = AppRoutes.FLOWS
    const val FLOW_NEW = "flow_new"
    const val FLOW_EDIT = "flow_edit/{$ARG_FLOW_ID}"
    const val HID = AppRoutes.HID
    const val ADB = AppRoutes.ADB
    const val AI = AppRoutes.AI
    const val MCP = AppRoutes.MCP
    const val REMOTE = AppRoutes.REMOTE
    const val REMOTE_CONNECTION = "remote/connection"
    const val REMOTE_GRANTS = "remote/grants"
    const val VIRTUAL_SCREEN = AppRoutes.VIRTUAL_SCREEN

    // 脚本 id 来自文件名，允许 # % 空格等字符；直接拼进路由会被当作 fragment/转义符。
    fun editor(scriptId: String) = "editor/${Uri.encode(scriptId)}"

    fun scriptEdit(scriptId: String) = "script_edit/${Uri.encode(scriptId)}"

    fun flowEdit(flowId: String) = "flow_edit/${Uri.encode(flowId)}"

    fun settingsDetail(category: SettingsCategory) = "settings/${category.key}"

    fun recordingDetail(id: String) = "recording/${Uri.encode(id)}"

    fun notifyChannelEdit(id: String) = "notify_channel/${Uri.encode(id)}"
}

/**
 * 底部导航的四个主标签。
 *
 * 标签名、图标、通知落点路由与 pager 页序集中在这里，新增标签不再需要同时改
 * `Routes.TAB_*`、ordinal 映射和 pager 分支。
 */
private enum class BottomItem(
    @StringRes val labelRes: Int,
    val tabRoute: String,
) {
    RUN(R.string.nav_run, Routes.TAB_RUN),
    SCRIPTS(R.string.nav_scripts, Routes.TAB_SCRIPTS),
    LOGS(R.string.nav_logs, Routes.TAB_LOGS),
    SETTINGS(R.string.nav_settings, Routes.TAB_SETTINGS),
    ;

    companion object {
        fun fromRoute(route: String?): BottomItem? =
            entries.firstOrNull { it.tabRoute == route }
    }
}

/** 通知 / 外部入口带来的路由可能已过期；先确认图中存在，避免非法路由直接崩溃。 */
private fun NavHostController.navigateIfKnown(route: String) {
    val known = runCatching { graph.findNode(route) != null }.getOrDefault(false)
    if (!known) return
    runCatching {
        navigate(route) { launchSingleTop = true }
    }
}

/** 底部导航图标；日志使用专用矢量图，避免与「菜单」图标语义混淆。 */
@Composable
private fun BottomItem.icon(): ImageVector = when (this) {
    BottomItem.RUN -> Icons.Filled.PlayArrow
    BottomItem.SCRIPTS -> Icons.AutoMirrored.Filled.List
    BottomItem.LOGS -> ImageVector.vectorResource(R.drawable.ic_nav_logs)
    BottomItem.SETTINGS -> Icons.Filled.Settings
}

/** 宽屏判定阈值：>= 600dp 时改用侧边 NavigationRail。 */
private val WIDE_LAYOUT_MIN_WIDTH = 600.dp

/** 详情页切换动画时长。压短到接近两帧节奏，减少切页时的拖沓感。 */
private const val NAV_ANIM_MS = 180

/** 纯容器型嵌套图：不作为页面打开，只用于按功能组织目的地。 */
private const val GRAPH_AUTOMATION = "graph:automation"
private const val GRAPH_CONNECTIVITY = "graph:connectivity"
private const val GRAPH_DEVELOPER = "graph:developer"

@Composable
fun IzukiNavHost(
    requestedRoute: String? = null,
    onRequestedRouteHandled: () -> Unit = {},
    navController: NavHostController = rememberNavController(),
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    // 仅当停留在主界面（未打开任何详情页）时展示底部标签。
    val showNavBar = currentRoute == Routes.MAIN

    // 页序状态提升到导航层之外，切换详情页时保持不变。
    val pagerState = rememberPagerState(pageCount = { BottomItem.entries.size })
    val scope = rememberCoroutineScope()

    fun selectTab(index: Int) {
        if (pagerState.currentPage == index) return
        scope.launch { pagerState.animateScrollToPage(index) }
    }

    // 通知点击携带的目标路由：标签页切 pager，其余页面走 NavHost。
    LaunchedEffect(requestedRoute) {
        val route = requestedRoute ?: return@LaunchedEffect
        val tab = BottomItem.fromRoute(route)
        if (tab != null) {
            if (currentRoute != Routes.MAIN) navController.popBackStack(Routes.MAIN, inclusive = false)
            pagerState.scrollToPage(tab.ordinal)
        } else {
            navController.navigateIfKnown(route)
        }
        onRequestedRouteHandled()
    }

    // 全局唯一的 Snackbar 宿主：通过 CompositionLocal 提供给所有页面，替代零散的 Toast。
    val snackbarHostState = remember { SnackbarHostState() }
    val snackbarController = remember(snackbarHostState) { SnackbarController(snackbarHostState) }

    CompositionLocalProvider(LocalSnackbarController provides snackbarController) {
        UpdatePromptHost()
        BoxWithConstraints {
            val wide = maxWidth >= WIDE_LAYOUT_MIN_WIDTH
            if (wide) {
                // 宽屏：侧边 NavigationRail 参与布局，内容区不再预留底栏高度。
                // 无底栏，Snackbar 直接浮在内容区底部。
                Row(modifier = Modifier.fillMaxSize()) {
                    // 详情页显隐时用水平展开 / 收起过渡，避免 Rail 突然消失导致内容宽度跳变。
                    AnimatedVisibility(
                        visible = showNavBar,
                        enter = fadeIn(tween(NAV_ANIM_MS)) + expandHorizontally(tween(NAV_ANIM_MS)),
                        exit = fadeOut(tween(NAV_ANIM_MS)) + shrinkHorizontally(tween(NAV_ANIM_MS)),
                    ) {
                        MainNavigationRail(pagerState = pagerState, onSelectTab = ::selectTab)
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        MainTabsHost(
                            pagerState = pagerState,
                            navController = navController,
                            onSelectTab = ::selectTab,
                            // 有详情页覆盖时禁用 pager 滑动，避免横滑穿透到底层标签。
                            userScrollEnabled = showNavBar,
                            isMainVisible = showNavBar,
                        )
                        // 详情页覆盖在主界面之上，主界面 pager 保持组合以保留各标签状态。
                        DetailNavHost(
                            navController = navController,
                            modifier = Modifier.fillMaxSize(),
                        )
                        SnackbarHost(
                            hostState = snackbarHostState,
                            modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
                        )
                    }
                }
            } else {
                // 窄屏：使用标准 Scaffold.bottomBar，底栏参与布局与 inset 计算，
                // 内容不会被遮挡，也不再需要硬编码的预留高度。显隐时用位移 + 淡入淡出过渡，
                // 避免进入详情页时底栏生硬地瞬间消失 / 出现。
                // snackbarHost 交给 Scaffold，Snackbar 会自动浮在底栏之上。
                Scaffold(
                    bottomBar = {
                        AnimatedVisibility(
                            visible = showNavBar,
                            enter = slideInVertically(tween(NAV_ANIM_MS)) { it } + fadeIn(tween(NAV_ANIM_MS)),
                            exit = slideOutVertically(tween(NAV_ANIM_MS)) { it } + fadeOut(tween(NAV_ANIM_MS)),
                        ) {
                            MainNavigationBar(pagerState = pagerState, onSelectTab = ::selectTab)
                        }
                    },
                    snackbarHost = { SnackbarHost(snackbarHostState) },
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                            .consumeWindowInsets(innerPadding),
                    ) {
                        MainTabsHost(
                            pagerState = pagerState,
                            navController = navController,
                            onSelectTab = ::selectTab,
                            // 有详情页覆盖时禁用 pager 滑动，避免横滑穿透到底层标签。
                            userScrollEnabled = showNavBar,
                            isMainVisible = showNavBar,
                        )
                        DetailNavHost(
                            navController = navController,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }
    }
}

/**
 * 侧边导航栏。单独抽出，让 [PagerState.currentPage] 的读取只落在这一小块重组范围内，
 * 滑动切换标签时不再波及整个导航树。
 */
@Composable
private fun MainNavigationRail(pagerState: PagerState, onSelectTab: (Int) -> Unit) {
    NavigationRail {
        BottomItem.entries.forEachIndexed { index, item ->
            NavigationRailItem(
                selected = pagerState.currentPage == index,
                onClick = { onSelectTab(index) },
                icon = { Icon(item.icon(), contentDescription = null) },
                label = { Text(stringResource(item.labelRes)) },
            )
        }
    }
}

/** 底部导航栏，抽出的原因同 [MainNavigationRail]。 */
@Composable
private fun MainNavigationBar(pagerState: PagerState, onSelectTab: (Int) -> Unit) {
    NavigationBar {
        BottomItem.entries.forEachIndexed { index, item ->
            NavigationBarItem(
                selected = pagerState.currentPage == index,
                onClick = { onSelectTab(index) },
                icon = { Icon(item.icon(), contentDescription = null) },
                label = { Text(stringResource(item.labelRes)) },
            )
        }
    }
}

/** 把主界面各标签的跳转回调接到导航控制器上。 */
@Composable
private fun MainTabsHost(
    pagerState: PagerState,
    navController: NavHostController,
    onSelectTab: (Int) -> Unit,
    userScrollEnabled: Boolean,
    isMainVisible: Boolean,
) {
    // 统一用 launchSingleTop 打开详情页，避免快速连点把同一页压栈多次。
    fun open(route: String) = navController.navigate(route) { launchSingleTop = true }
    MainTabs(
        pagerState = pagerState,
        onOpenSetup = { open(Routes.SETUP) },
        onOpenScripts = { onSelectTab(BottomItem.SCRIPTS.ordinal) },
        onOpenScript = { id -> open(Routes.editor(id)) },
        onOpenScriptEdit = { id -> open(Routes.scriptEdit(id)) },
        onOpenSchedule = { open(Routes.SCHEDULE) },
        onOpenFlows = { open(Routes.FLOWS) },
        onOpenCategory = { category -> open(Routes.settingsDetail(category)) },
        onOpenAi = { open(Routes.AI) },
        onOpenMcp = { open(Routes.MCP) },
        onOpenRemote = { open(Routes.REMOTE) },
        onOpenVirtualScreen = { open(Routes.VIRTUAL_SCREEN) },
        userScrollEnabled = userScrollEnabled,
        isMainVisible = isMainVisible,
    )
}

/**
 * 四个底部标签的可滑动容器。用 [HorizontalPager] 承载，左右滑动或点击底栏即可切换。
 *
 * 不预组合离屏页（[beyondViewportPageCount] 为 0）：四个页面同时首帧组合会多花约 2.7s
 * 冷启动时间，改为按需组合；页面内可保存的状态由 Pager 按页恢复，切走再回来不受影响。
 * 日志页仍通过 `isActivePage` 在非当前页时停止订阅高频 LogBus，避免后台页反复重组。
 */
@Composable
private fun MainTabs(
    pagerState: PagerState,
    onOpenSetup: () -> Unit,
    onOpenScripts: () -> Unit,
    onOpenScript: (String) -> Unit,
    onOpenScriptEdit: (String) -> Unit,
    onOpenSchedule: () -> Unit,
    onOpenFlows: () -> Unit,
    onOpenCategory: (SettingsCategory) -> Unit,
    onOpenAi: () -> Unit,
    onOpenMcp: () -> Unit,
    onOpenRemote: () -> Unit,
    onOpenVirtualScreen: () -> Unit,
    userScrollEnabled: Boolean,
    isMainVisible: Boolean,
) {
    HorizontalPager(
        state = pagerState,
        modifier = Modifier.fillMaxSize(),
        beyondViewportPageCount = 0,
        userScrollEnabled = userScrollEnabled,
    ) { page ->
        when (BottomItem.entries[page]) {
            BottomItem.RUN -> RunScreen(
                onOpenSetup = onOpenSetup,
                onOpenScripts = onOpenScripts,
                isActivePage = isMainVisible && pagerState.settledPage == page,
            )

            BottomItem.SCRIPTS -> ScriptsScreen(
                onOpenScript = onOpenScript,
                onEditScript = onOpenScriptEdit,
                onOpenSchedule = onOpenSchedule,
                onOpenFlows = onOpenFlows,
            )

            BottomItem.LOGS -> LogsScreen(
                onOpenVirtualScreen = onOpenVirtualScreen,
                isActivePage = isMainVisible && pagerState.settledPage == page,
            )

            BottomItem.SETTINGS -> SettingsScreen(
                onOpenCategory = onOpenCategory,
                onOpenAi = onOpenAi,
                onOpenMcp = onOpenMcp,
                onOpenRemote = onOpenRemote,
                onOpenSetup = onOpenSetup,
            )
        }
    }
}

/** 前进从右进、返回从左进；退出方向与之相反。 */
private fun AnimatedContentTransitionScope<NavBackStackEntry>.sharedAxisEnter(forward: Boolean) =
    fadeIn(tween(NAV_ANIM_MS)) + slideIntoContainer(
        if (forward) {
            AnimatedContentTransitionScope.SlideDirection.Left
        } else {
            AnimatedContentTransitionScope.SlideDirection.Right
        },
        tween(NAV_ANIM_MS),
    )

private fun AnimatedContentTransitionScope<NavBackStackEntry>.sharedAxisExit(forward: Boolean) =
    fadeOut(tween(NAV_ANIM_MS)) + slideOutOfContainer(
        if (forward) {
            AnimatedContentTransitionScope.SlideDirection.Left
        } else {
            AnimatedContentTransitionScope.SlideDirection.Right
        },
        tween(NAV_ANIM_MS),
    )

/** 详情页之间统一单实例跳转。 */
private fun NavHostController.open(route: String) {
    navigate(route) { launchSingleTop = true }
}

/**
 * 设置二级页与渠道编辑页复用 Activity 的 ViewModelStore，
 * 避免每个路由各创建一份 SettingsViewModel。
 */
@Composable
private fun WithActivityViewModelStore(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val owner = remember(context) { context.findActivity() as? ViewModelStoreOwner }
    if (owner != null) {
        CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { content() }
    } else {
        content()
    }
}

/**
 * 详情页导航图。起始页为透明的 [Routes.MAIN] 占位，主界面 pager 常驻其下方；
 * 打开详情时新页面沿共享轴滑入覆盖，返回时回到占位页即露出主界面。
 */
@Composable
private fun DetailNavHost(
    navController: NavHostController,
    modifier: Modifier = Modifier,
) {
    NavHost(
        navController = navController,
        startDestination = Routes.MAIN,
        modifier = modifier,
        // 详情页使用 shared-axis：前进从右侧滑入、返回从左侧滑入，配合淡入淡出。
        enterTransition = { sharedAxisEnter(forward = true) },
        exitTransition = { sharedAxisExit(forward = true) },
        popEnterTransition = { sharedAxisEnter(forward = false) },
        popExitTransition = { sharedAxisExit(forward = false) },
        // 预测性返回（边缘拖拽）默认是缩放（scaleOut 0.7），与返回按钮的平移不一致；
        // 这里显式覆盖为与 pop 相同的共享轴平移，让拖拽过程中当前页随手势横移。
        predictivePopEnterTransition = { sharedAxisEnter(forward = false) },
        predictivePopExitTransition = { sharedAxisExit(forward = false) },
    ) {
        composable(Routes.MAIN) {
            // 透明占位：保持主界面 pager 可见 / 可交互。
        }
        settingsGraph(navController)
        editorGraph(navController)
        automationGraph(navController)
        connectivityGraph(navController)
        developerGraph(navController)
    }
}

/** 设置、录制与通知渠道：都复用 Activity 作用域的 SettingsViewModel。 */
private fun NavGraphBuilder.settingsGraph(navController: NavHostController) {
    composable(
        route = Routes.SETTINGS_DETAIL,
        arguments = listOf(
            navArgument(Routes.ARG_SETTINGS_CATEGORY) { type = NavType.StringType },
        ),
    ) { entry ->
        WithActivityViewModelStore {
            SettingsDetailScreen(
                categoryKey = entry.arguments?.getString(Routes.ARG_SETTINGS_CATEGORY).orEmpty(),
                onBack = { navController.popBackStack() },
                onOpenSetup = { navController.open(Routes.SETUP) },
                onOpenMcp = { navController.open(Routes.MCP) },
                onOpenRemote = { navController.open(Routes.REMOTE) },
                onOpenRecordingDetail = { id ->
                    navController.open(Routes.recordingDetail(id))
                },
                onOpenChannelEditor = { channelId ->
                    navController.open(
                        if (channelId == null) {
                            Routes.NOTIFY_CHANNEL_NEW
                        } else {
                            Routes.notifyChannelEdit(channelId)
                        },
                    )
                },
            )
        }
    }
    composable(
        route = Routes.RECORDING_DETAIL,
        arguments = listOf(navArgument(Routes.ARG_RECORDING_ID) { type = NavType.StringType }),
    ) { entry ->
        WithActivityViewModelStore {
            IzukiPageScaffold(
                title = { Text(stringResource(R.string.settings_record)) },
                onBack = { navController.popBackStack() },
            ) { padding ->
                PageColumn(
                    modifier = Modifier.padding(padding).padding(horizontal = 16.dp),
                ) {
                    RecordingDetailPage(
                        id = entry.arguments?.getString(Routes.ARG_RECORDING_ID).orEmpty(),
                        onBack = { navController.popBackStack() },
                    )
                }
            }
        }
    }
    composable(Routes.NOTIFY_CHANNEL_NEW) {
        NotificationChannelRoute(navController = navController, channelId = null)
    }
    composable(
        route = Routes.NOTIFY_CHANNEL_EDIT,
        arguments = listOf(navArgument(Routes.ARG_CHANNEL_ID) { type = NavType.StringType }),
    ) { entry ->
        NotificationChannelRoute(
            navController = navController,
            channelId = entry.arguments?.getString(Routes.ARG_CHANNEL_ID).orEmpty(),
        )
    }
}

/** 脚本编辑器与脚本属性页。 */
private fun NavGraphBuilder.editorGraph(navController: NavHostController) {
    composable(
        route = Routes.EDITOR,
        arguments = listOf(navArgument(Routes.ARG_SCRIPT_ID) { type = NavType.StringType }),
    ) { entry ->
        EditorScreen(
            scriptId = entry.arguments?.getString(Routes.ARG_SCRIPT_ID).orEmpty(),
            onBack = { navController.popBackStack() },
        )
    }
    composable(
        route = Routes.SCRIPT_EDIT,
        arguments = listOf(navArgument(Routes.ARG_SCRIPT_ID) { type = NavType.StringType }),
    ) { entry ->
        ScriptEditScreen(
            scriptId = entry.arguments?.getString(Routes.ARG_SCRIPT_ID).orEmpty(),
            onBack = { navController.popBackStack() },
        )
    }
}

/** 定时与流程。 */
private fun NavGraphBuilder.automationGraph(navController: NavHostController) {
    navigation(startDestination = Routes.SCHEDULE, route = GRAPH_AUTOMATION) {
    composable(Routes.SCHEDULE) {
        ScheduleScreen(onBack = { navController.popBackStack() })
    }
    composable(Routes.FLOWS) {
        FlowScreen(
            onBack = { navController.popBackStack() },
            onOpenFlowEdit = { flowId ->
                navController.open(if (flowId == null) Routes.FLOW_NEW else Routes.flowEdit(flowId))
            },
        )
    }
    composable(Routes.FLOW_NEW) {
        FlowEditScreen(flowId = null, onBack = { navController.popBackStack() })
    }
    composable(
        route = Routes.FLOW_EDIT,
        arguments = listOf(navArgument(Routes.ARG_FLOW_ID) { type = NavType.StringType }),
    ) { entry ->
        FlowEditScreen(
            flowId = entry.arguments?.getString(Routes.ARG_FLOW_ID),
            onBack = { navController.popBackStack() },
        )
    }
    }
}

/** 权限与连接方式设置。 */
private fun NavGraphBuilder.connectivityGraph(navController: NavHostController) {
    navigation(startDestination = Routes.SETUP, route = GRAPH_CONNECTIVITY) {
    composable(Routes.SETUP) {
        PermissionScreen(
            onBack = { navController.popBackStack() },
            onOpenHid = { navController.open(Routes.HID) },
            onOpenAdb = { navController.open(Routes.ADB) },
        )
    }
    composable(Routes.HID) {
        HidSetupScreen(onBack = { navController.popBackStack() })
    }
    composable(Routes.ADB) {
        AdbSetupScreen(onBack = { navController.popBackStack() })
    }
    }
}

/** AI、MCP 与虚拟屏。 */
private fun NavGraphBuilder.developerGraph(navController: NavHostController) {
    navigation(startDestination = Routes.AI, route = GRAPH_DEVELOPER) {
    composable(Routes.AI) {
        AiAgentScreen(
            onBack = { navController.popBackStack() },
            onOpenSetup = { navController.open(Routes.SETUP) },
        )
    }
    composable(Routes.MCP) {
        McpServerScreen(
            onBack = { navController.popBackStack() },
            onOpenSetup = { navController.open(Routes.SETUP) },
        )
    }
    composable(Routes.REMOTE) {
        RemoteOverviewScreen(
            onBack = { navController.popBackStack() },
            onOpenConnection = { navController.open(Routes.REMOTE_CONNECTION) },
            onOpenGrants = { navController.open(Routes.REMOTE_GRANTS) },
        )
    }
    composable(Routes.REMOTE_CONNECTION) {
        RemoteConnectionScreen(onBack = { navController.popBackStack() })
    }
    composable(Routes.REMOTE_GRANTS) {
        RemoteGrantsScreen(onBack = { navController.popBackStack() })
    }
    composable(Routes.VIRTUAL_SCREEN) {
        VirtualScreenScreen(
            onBack = { navController.popBackStack() },
            onOpenSettings = {
                navController.open(Routes.settingsDetail(SettingsCategory.DISPLAY))
            },
            onOpenSetup = { navController.open(Routes.SETUP) },
        )
    }
    }
}

/** 渠道编辑页复用 Activity 作用域的 SettingsViewModel，避免每个路由各建一份。 */
@Composable
private fun NotificationChannelRoute(
    navController: NavHostController,
    channelId: String?,
) {
    WithActivityViewModelStore {
        NotificationChannelPage(
            channelId = channelId,
            onBack = { navController.popBackStack() },
        )
    }
}
