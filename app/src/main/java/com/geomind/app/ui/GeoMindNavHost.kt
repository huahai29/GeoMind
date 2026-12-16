package com.geomind.app.ui

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.SurfaceBg
import com.geomind.app.viewmodel.ImportViewModel

internal enum class Destination { TASKS, ROUTE, PRIVACY }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GeoMindNavHost(
    controller: NavHostController,
    currentTab: Destination,
    importVm: ImportViewModel,
    taskDialogs: TaskDialogs,
    snackbarHostState: SnackbarHostState,
    tasks: @Composable () -> Unit,
    route: @Composable () -> Unit,
    privacy: @Composable () -> Unit
) {
    fun select(tab: Destination) {
        if (tab == currentTab) return
        controller.navigate(tab.name) {
            popUpTo(Destination.TASKS.name) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val isParsing by importVm.isParsing.collectAsState()
    val isOcrImportActive by importVm.isOcrImportActive.collectAsState()
    val parsingStatusText by importVm.parsingStatusText.collectAsState()
    Scaffold(
        containerColor = SurfaceBg,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = when (currentTab) {
                                Destination.TASKS -> "知途 · 事项清单"
                                Destination.ROUTE -> "知途 · 顺路路线规划"
                                else -> "知途 · 隐私与感知中心"
                            },
                            fontWeight = FontWeight.Bold,
                            fontSize = 19.sp
                        )
                        Text(
                            text = if (isParsing) {
                                parsingStatusText ?: "正在端侧解析…"
                            } else {
                                if (currentTab == Destination.PRIVACY) "白名单精细管控 · 隐私本地优先"
                                else "端侧 OCR 与文本解析"
                            },
                            fontSize = 11.sp,
                            color = if (isParsing) BrandBlue else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (isOcrImportActive) {
                        TextButton(onClick = importVm::cancelScreenshotImport) { Text("取消识字") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
            )
        },
        floatingActionButton = {
            if (currentTab == Destination.TASKS) {
                FloatingActionButton(
                    onClick = {
                        taskDialogs.openPasteTab = false
                        taskDialogs.showAddDialog = true
                    },
                    containerColor = BrandBlue,
                    contentColor = Color.White
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = "新建或解析通知")
                }
            }
        },
        bottomBar = {
            NavigationBar(containerColor = Color.White) {
                NavigationBarItem(
                    selected = currentTab == Destination.TASKS,
                    onClick = { select(Destination.TASKS) },
                    icon = { Icon(Icons.Rounded.Checklist, contentDescription = null) },
                    label = { Text("清单") }
                )
                NavigationBarItem(
                    selected = currentTab == Destination.ROUTE,
                    onClick = { select(Destination.ROUTE) },
                    icon = { Icon(Icons.Rounded.Route, contentDescription = null) },
                    label = { Text("顺路路线") }
                )
                NavigationBarItem(
                    selected = currentTab == Destination.PRIVACY,
                    onClick = { select(Destination.PRIVACY) },
                    icon = { Icon(Icons.Rounded.Shield, contentDescription = null) },
                    label = { Text("隐私感知") }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            NavHost(
                navController = controller,
                startDestination = Destination.TASKS.name,
                enterTransition = { EnterTransition.None },
                exitTransition = { ExitTransition.None }
            ) {
                composable(Destination.TASKS.name) { tasks() }
                composable(Destination.ROUTE.name) { route() }
                composable(Destination.PRIVACY.name) { privacy() }
            }
        }
    }
}
