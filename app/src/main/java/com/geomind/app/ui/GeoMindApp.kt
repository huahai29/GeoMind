package com.geomind.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.geomind.app.data.entity.CaptureLogEntity
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.SourceType
import com.geomind.app.data.entity.TaskCategory
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.data.entity.TaskRevisionEntity
import java.util.UUID
import androidx.compose.foundation.verticalScroll
import com.geomind.app.engine.AppGroup
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.NotificationWhitelistConfig
import com.geomind.app.engine.OcrBatchLimitPolicy
import com.geomind.app.engine.ParsedProposalItem
import com.geomind.app.engine.ProposalAction
import com.geomind.app.engine.canChooseDeadline
import com.geomind.app.engine.reviewSummary
import com.geomind.app.service.NotificationCloudSettings
import com.geomind.app.engine.canCreateDelivery
import com.geomind.app.engine.TaskUpdateEngine
import com.geomind.app.engine.deadlineGroup
import com.geomind.app.engine.RouteDistanceSource
import com.geomind.app.engine.RoutePlanResult
import com.geomind.app.engine.TaskAppGroupClassifier
import com.geomind.app.service.IncompleteNotificationCard
import com.geomind.app.service.AmapStatus
import com.geomind.app.service.NotificationCaptureStore
import com.geomind.app.service.NotificationSourceMetrics
import com.geomind.app.service.TaskReminderScheduler
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandAmberSoft
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandBlueSoft
import com.geomind.app.ui.theme.BrandGreen
import com.geomind.app.ui.theme.BrandGreenSoft
import com.geomind.app.ui.theme.BrandRed
import com.geomind.app.ui.theme.BrandRedSoft
import com.geomind.app.ui.theme.SurfaceBg
import com.geomind.app.viewmodel.GeoMindViewModel
import com.geomind.app.viewmodel.PrivacyToggleState
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GeoMindApp(viewModel: GeoMindViewModel, lockEnabled: Boolean, onChangeLock: (Boolean) -> Unit) {
    val tasks by viewModel.tasks.collectAsState()
    val pendingReminderIds by viewModel.pendingReminderIds.collectAsState()
    val places by viewModel.places.collectAsState()
    val revisions by viewModel.recentRevisions.collectAsState()
    val logs by viewModel.captureLogs.collectAsState()
    val proposals by viewModel.pendingProposals.collectAsState()
    val isConfirming by viewModel.isConfirming.collectAsState()
    val selectedTaskIds by viewModel.selectedTaskIds.collectAsState()
    val selectedDestId by viewModel.selectedDestinationId.collectAsState()
    val routePlan by viewModel.routePlan.collectAsState()
    val privacyState by viewModel.privacyState.collectAsState()
    val whitelistConfig by viewModel.whitelistConfig.collectAsState()
    val incompleteNotifications by viewModel.incompleteNotifications.collectAsState()
    val notificationMetrics by viewModel.notificationMetrics.collectAsState()
    val notificationRelay by viewModel.notificationRelay.collectAsState()
    val toastMsg by viewModel.toastMessage.collectAsState()
    val isParsing by viewModel.isParsing.collectAsState()
    val isOcrImportActive by viewModel.isOcrImportActive.collectAsState()
    val parsingStatusText by viewModel.parsingStatusText.collectAsState()
    val isRefreshingRoute by viewModel.isRefreshingRoute.collectAsState()
    val routeNotice by viewModel.routeNotice.collectAsState()
    val amapStatus by viewModel.amapStatus.collectAsState()
    val isLocating by viewModel.isLocating.collectAsState()
    val currentLocation by viewModel.currentLocation.collectAsState()

    var currentTab by remember { mutableIntStateOf(0) }
    var showAddDialog by viewModel.addDialogOpen
    var openPasteTab by rememberSaveable { mutableStateOf(false) }
    val savingManual by viewModel.savingManual.collectAsState()
    var editingTask by remember { mutableStateOf<TaskEntity?>(null) }
    var editingTaskId by rememberSaveable { mutableStateOf<Long?>(null) }
    val editStateHolder = rememberSaveableStateHolder()
    val closeEdit = {
        editingTaskId?.let(editStateHolder::removeState)
        editingTaskId = null
        editingTask = null
    }
    LaunchedEffect(editingTaskId) {
        val id = editingTaskId ?: return@LaunchedEffect
        viewModel.observeEditTarget(id).collect { latest ->
            if (editingTaskId == id) {
                if (latest == null) {
                    closeEdit()
                    viewModel.shareEditTargetDeleted()
                } else {
                    editingTask = latest
                }
            }
        }
    }
    var confirmCompleteTask by remember { mutableStateOf<TaskEntity?>(null) }
    var confirmDeleteTask by remember { mutableStateOf<TaskEntity?>(null) }
    var showPlacePickerDialog by remember { mutableStateOf(false) }
    val routeMapHost = rememberRouteMapHost(amapStatus, currentTab == 1 && !showPlacePickerDialog)
    var showAmapConsent by rememberSaveable { mutableStateOf(false) }
    var placePickerTargetTask by remember { mutableStateOf<TaskEntity?>(null) }
    var placeToCorrect by remember { mutableStateOf<PlaceEntity?>(null) }
    var creatingDestination by remember { mutableStateOf(false) }
    var managingPlaces by remember { mutableStateOf(false) }
    var placeToDelete by remember { mutableStateOf<PlaceEntity?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val appContext = LocalContext.current
    val importConsent by NotificationCloudSettings.imports.collectAsState()
    if (notificationRelay != null && importConsent == null) {
        fun decide(allowed: Boolean) {
            NotificationCloudSettings.setImportConsent(appContext, allowed)
        }
        AlertDialog(onDismissRequest = { decide(false) },
            title = { Text("允许粘贴和截图使用云解析？") },
            text = { Text("截图在本机识字。允许后，未识别的脱敏文字片段会经已启用的代理交给模型处理，不发送原图和已有待办。可在隐私中心关闭云解析。") },
            confirmButton = { TextButton(onClick = { decide(true) }) { Text("允许") } },
            dismissButton = { TextButton(onClick = { decide(false) }) { Text("仅通知使用") } })
    }

    val reminderPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (!granted) {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("请在「隐私与感知」开启提醒通知，闹钟到点才能提醒。")
            }
        }
    }
    val exactNeeded by TaskReminderScheduler.needsExactPermission.collectAsState()
    var dismissedExact by remember(exactNeeded) { mutableStateOf(false) }
    if (exactNeeded && !dismissedExact && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        AlertDialog(onDismissRequest = { dismissedExact = true },
            title = { Text("请开启精确闹钟") },
            text = { Text("此提醒尚未调度。请开启精确闹钟，或明确允许在未授权时使用可能延迟的普通提醒。") },
            confirmButton = { TextButton(onClick = {
                dismissedExact = true
                appContext.openSystemSettings(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                    Uri.fromParts("package", appContext.packageName, null)))
            }) { Text("去开启") } },
            dismissButton = { TextButton(onClick = {
                TaskReminderScheduler.acceptOrdinary(appContext)
                viewModel.rescheduleAllRemindersNow()
            }) { Text("允许普通提醒") } })
    }
    val requestReminderPermission: (Long?) -> Unit = { remindAt ->
        if (remindAt != null) dismissedExact = false
        if (remindAt != null && remindAt > System.currentTimeMillis() &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            reminderPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (granted) {
            viewModel.refreshCurrentGpsLocation()
        } else {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("未授予定位权限，将继续使用默认/模拟校园起点")
            }
        }
    }
    val requestLocateMe: () -> Unit = {
        val hasFine = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val hasCoarse = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (hasFine || hasCoarse) {
            viewModel.refreshCurrentGpsLocation()
        } else {
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        }
    }

    LaunchedEffect(currentTab) {
        if (currentTab == 1) {
            viewModel.refreshWalkingRoadNetwork(silent = true)
        }
    }

    // 兼容全机型及无 Google Play 服务的安卓模拟器：优先通用 GetMultipleContents，兜底 OpenMultipleDocuments
    val openDocumentsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.analyzeScreenshotUris(uris, "相册截屏OCR")
        }
    }
    val screenshotPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.analyzeScreenshotUris(uris, "相册截屏OCR")
        }
    }
    val launchScreenshotPicker: () -> Unit = {
        runCatching {
            screenshotPickerLauncher.launch("image/*")
        }.recoverCatching {
            openDocumentsLauncher.launch(arrayOf("image/*"))
        }.onFailure {
            coroutineScope.launch {
                snackbarHostState.showSnackbar("当前设备未检测到系统图库/文件选择器，请先将截图放入相册或直接粘贴文本")
            }
        }
    }

    LaunchedEffect(toastMsg) {
        toastMsg?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeToast()
        }
    }

    Scaffold(
        containerColor = SurfaceBg,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = when (currentTab) {
                                0 -> "知途 · 事项清单"
                                1 -> "知途 · 顺路路线规划"
                                else -> "知途 · 隐私与感知中心"
                            },
                            fontWeight = FontWeight.Bold,
                            fontSize = 19.sp
                        )
                        Text(
                            text = if (isParsing) {
                                parsingStatusText ?: "正在端侧解析…"
                            } else {
                                if (currentTab == 2) "白名单精细管控 · 隐私本地优先"
                                else "端侧 OCR 与文本解析"
                            },
                            fontSize = 11.sp,
                            color = if (isParsing) BrandBlue else MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (isOcrImportActive) {
                        TextButton(onClick = viewModel::cancelScreenshotImport) { Text("取消识字") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.White)
            )
        },
        floatingActionButton = {
            if (currentTab == 0) {
                FloatingActionButton(
                    onClick = {
                        openPasteTab = false
                        showAddDialog = true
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
                    selected = currentTab == 0,
                    onClick = { currentTab = 0 },
                    icon = { Icon(Icons.Rounded.Checklist, contentDescription = null) },
                    label = { Text("清单") }
                )
                NavigationBarItem(
                    selected = currentTab == 1,
                    onClick = { currentTab = 1 },
                    icon = { Icon(Icons.Rounded.Route, contentDescription = null) },
                    label = { Text("顺路路线") }
                )
                NavigationBarItem(
                    selected = currentTab == 2,
                    onClick = { currentTab = 2 },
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
            when (currentTab) {
                0 -> TaskListScreen(
                    tasks = tasks,
                    pendingReminderIds = pendingReminderIds,
                    revisions = revisions,
                    incompleteNotifications = incompleteNotifications,
                    formatTime = viewModel::formatTime,
                    onToggleComplete = { task ->
                        if (!task.isCompleted) {
                            // 未完成 -> 弹出防误触二次确认
                            confirmCompleteTask = task
                        } else {
                            // 已完成 -> 直接允许恢复为未完成
                            viewModel.toggleTaskCompleted(task)
                        }
                    },
                    onEdit = { task ->
                        editingTaskId = task.id
                        editingTask = task
                    },
                    onDelete = { confirmDeleteTask = it },
                    onOpenImport = {
                        openPasteTab = true
                        showAddDialog = true
                    },
                    onPickScreenshots = launchScreenshotPicker,
                    onDismissIncomplete = viewModel::dismissIncompleteNotification
                )

                1 -> GeoRouteScreen(
                    boundTasks = tasks.filter { !it.isCompleted && it.placeId != null },
                    unboundPlaceTasks = tasks.filter { !it.isCompleted && it.placeId == null && !it.placeKeyword.isNullOrBlank() },
                    places = places,
                    selectedTaskIds = selectedTaskIds,
                    selectedDestId = selectedDestId,
                    routePlan = routePlan,
                    currentLocation = currentLocation,
                    routeMapHost = routeMapHost,
                    isRefreshingRoute = isRefreshingRoute,
                    routeNotice = routeNotice,
                    isLocating = isLocating,
                    showNativeMap = !showPlacePickerDialog,
                    amapStatus = amapStatus,
                    onEnableAmap = { showAmapConsent = true },
                    onRevokeAmap = { viewModel.setAmapConsent(false) },
                    onToggleSelectTask = viewModel::toggleSelectTaskForRoute,
                    onSelectDestination = viewModel::selectDestination,
                    onLocateMe = requestLocateMe,
                    onRefreshRoadNet = { viewModel.refreshWalkingRoadNetwork(silent = false) },
                    onPickPlaceForTask = { task ->
                        placePickerTargetTask = task
                        showPlacePickerDialog = true
                    },
                    onAddNewCampusPlace = {
                        placePickerTargetTask = null
                        showPlacePickerDialog = true
                    },
                    onAddDestination = {
                        creatingDestination = true
                        showPlacePickerDialog = true
                    },
                    onManagePlaces = { managingPlaces = true },
                    onSimulateArrive = viewModel::simulateArriveAtPlace,
                    onLoadCampusDemo = viewModel::loadCampusDemo
                )

                else -> PrivacyCenterScreen(
                    lockEnabled = lockEnabled,
                    onChangeLock = onChangeLock,
                    whitelistConfig = whitelistConfig,
                    notificationMetrics = notificationMetrics,
                    notificationRelay = notificationRelay,
                    onEnableRelay = viewModel::enableNotificationRelay,
                    onConfigureRelay = viewModel::configureNotificationRelay,
                    onDisableRelay = viewModel::disableNotificationRelay,
                    logs = logs,
                    traces = viewModel.reminderTraces.collectAsState(initial = emptyList()).value,
                    tasks = tasks,
                    onClearAudit = viewModel::clearAudit,
                    onClearTraces = viewModel::clearReminderTraces,
                    onRemoved = { appId, entry ->
                        val removedAt = NotificationCaptureStore.generation
                        coroutineScope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            val undo = kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                                snackbarHostState.showSnackbar("已移出「" + entry.name + "」", "撤销",
                                    duration = SnackbarDuration.Indefinite)
                            }
                            if (undo == SnackbarResult.ActionPerformed) viewModel.updateWhitelistConfig { current ->
                                current.restoreRemoval(appId, entry, removedAt, NotificationCaptureStore.generation)
                            }
                        }
                    },
                    onUpdateWhitelist = viewModel::updateWhitelistConfig,
                    onClearMetrics = viewModel::clearNotificationMetrics,
                    onRescheduleReminders = viewModel::rescheduleAllRemindersNow,
                    onClearAll = {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        viewModel.clearAllLocalData()
                    }
                )
            }
        }
    }

    if (showAmapConsent) {
        val uriHandler = LocalUriHandler.current
        AlertDialog(
            onDismissRequest = { showAmapConsent = false },
            title = { Text("启用高德地图服务") },
            text = {
                Column {
                    Text("知途使用北京高德图强科技有限公司提供的地图、定位和搜索 SDK 来显示底图、获取当前位置和查询步行路线。启用后，高德可能处理位置、设备和网络信息。步行查询会发送起终点坐标。你可以在路线页撤回授权。")
                    TextButton(onClick = {
                        runCatching { uriHandler.openUri("https://lbs.amap.com/pages/privacy/") }
                            .onFailure { coroutineScope.launch { snackbarHostState.showSnackbar("无法打开高德隐私政策页面") } }
                    }) { Text("高德地图开放平台隐私权政策") }
                }
            },
            confirmButton = {
                Button(onClick = {
                    showAmapConsent = false
                    viewModel.setAmapConsent(true)
                }) { Text("同意并启用") }
            },
            dismissButton = {
                TextButton(onClick = { showAmapConsent = false }) { Text("继续使用文字路线") }
            }
        )
    }

    // 弹窗：高德地图一键选点建档（解决「新地点待选点」并立即重算顺路路线）
    if (managingPlaces && placeToDelete == null) {
        AlertDialog(
            onDismissRequest = { managingPlaces = false },
            title = { Text("管理地点") },
            text = {
                if (places.isEmpty()) {
                    Text("暂无已保存地点")
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                        items(places, key = { it.id }) { place ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(place.name, modifier = Modifier.weight(1f))
                                TextButton(onClick = {
                                    managingPlaces = false
                                    placeToCorrect = place
                                    showPlacePickerDialog = true
                                }) { Text("校正") }
                                TextButton(onClick = { placeToDelete = place }) { Text("删除") }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { managingPlaces = false }) { Text("关闭") }
            }
        )
    }

    placeToDelete?.let { place ->
        AlertDialog(
            onDismissRequest = { placeToDelete = null },
            title = { Text("删除「${place.name}」？") },
            text = {
                if (tasks.any { it.placeId == place.id }) {
                    Text("删除后，相关待办会保留地点名称，但无法再用该地点参与路线计算。")
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    placeToDelete = null
                    viewModel.deleteSavedPlace(place)
                }) { Text("删除") }
            },
            dismissButton = {
                TextButton(onClick = { placeToDelete = null }) { Text("取消") }
            }
        )
    }

    if (showPlacePickerDialog) {
        val savedPlace = placeToCorrect
        val operationId = remember { UUID.randomUUID().toString() }
        val initialPlaceName = remember { savedPlace?.name ?: placePickerTargetTask?.placeKeyword.orEmpty() }
        var targetChanged by remember { mutableStateOf(false) }
        var savingPlace by remember { mutableStateOf(false) }
        val closePicker = {
            showPlacePickerDialog = false
            placePickerTargetTask = null
            placeToCorrect = null
            creatingDestination = false
        }
        AmapPlacePickerDialog(
            initialPlaceName = initialPlaceName,
            initialCenter = savedPlace?.let { GeoPoint(it.name, it.latitude, it.longitude) } ?: currentLocation,
            editCoordinatesOnly = savedPlace != null,
            createDestination = creatingDestination,
            amapStatus = amapStatus,
            saving = savingPlace,
            saveNotice = placePickerTargetTask?.takeIf { targetChanged }?.let {
                "事项已更新为 v${it.version}，当前地点 ${it.placeKeyword ?: "未指定"}。请核对选点后再保存。"
            },
            onDismiss = closePicker,
            onConfirm = { name, lat, lng, closeH, isCommonDest ->
                if (savedPlace != null) {
                    viewModel.updateSavedPlaceCoordinates(savedPlace, lat, lng)
                    closePicker()
                } else {
                    savingPlace = true
                    viewModel.savePickedPlaceAndBindTask(
                        targetTask = placePickerTargetTask,
                        placeName = name,
                        latitude = lat,
                        longitude = lng,
                        closeHour = closeH,
                        isCommonDestination = isCommonDest,
                        operationId = operationId,
                        onConflict = { latest ->
                            if (showPlacePickerDialog && placePickerTargetTask?.id == latest.id) {
                                placePickerTargetTask = latest
                                targetChanged = true
                            }
                        },
                        onSaved = closePicker,
                        onFinished = { savingPlace = false },
                        selectAsDestination = creatingDestination
                    )
                }
            }
        )
    }

    // 弹窗 1：手动建清单 / 粘贴消息或选截屏（最多 9 张）离线 OCR 解析
    if (showAddDialog) {
        AddOrParseDialog(
            openPasteTab = openPasteTab,
            saving = savingManual,
            places = places,
            formatTime = viewModel::formatTime,
            onDismiss = { showAddDialog = false },
            onAddManual = { title, detail, cat, placeId, customPlace, hours, remindMillis ->
                viewModel.addManualTask(
                    title = title,
                    detail = detail,
                    category = cat,
                    placeId = placeId,
                    placeKeywordOverride = customPlace,
                    deadlineHoursFromNow = hours,
                    customRemindAtMillis = remindMillis,
                    onSaved = { requestReminderPermission(remindMillis) }
                )
            },
            onAnalyzeText = { text, source, ts ->
                viewModel.analyzeIncomingText(text, source, ts)
                showAddDialog = false
            },
            onPickScreenshots = {
                showAddDialog = false
                launchScreenshotPicker()
            }
        )
    }

    // 弹窗 1.5：手动编辑事项（默认保留原状态，支持月历+滚轮自由设置/编辑/关闭闹钟）
    editingTask?.takeIf { it.id == editingTaskId }?.let { target ->
        editStateHolder.SaveableStateProvider(target.id) {
        val operationId = rememberSaveable { UUID.randomUUID().toString() }
        var savingEdit by remember(target.id) { mutableStateOf(false) }
        EditTaskDialog(
            task = target,
            saving = savingEdit,
            places = places,
            formatTime = viewModel::formatTime,
            onDismiss = closeEdit,
            onSave = { title, detail, placeKw, explicitPlaceId, newRemindAtMillis ->
                savingEdit = true
                viewModel.editTask(
                    task = target,
                    newTitle = title,
                    newDetail = detail,
                    newPlaceKeyword = placeKw,
                    explicitPlaceId = explicitPlaceId,
                    newRemindAtMillis = newRemindAtMillis,
                    operationId = operationId,
                    onFinished = { savingEdit = false },
                    onConflict = { latest -> if (editingTask?.id == latest.id) editingTask = latest },
                    onSaved = {
                        requestReminderPermission(newRemindAtMillis)
                        if (editingTaskId == target.id) closeEdit()
                    }
                )
            }
        )
        }
    }

    // 弹窗 2：变更 Diff 并排确认弹窗（默认不擅自设闹钟，支持按需点选闹钟时间）
    val currentProposal = proposals.firstOrNull()
    if (currentProposal != null) {
        ProposalDiffConfirmDialog(
            proposal = currentProposal,
            active = tasks.filterNot { it.isCompleted },
            places = places,
            remainingCount = proposals.size,
            saving = isConfirming,
            formatTime = viewModel::formatTime,
            onSelect = { viewModel.selectCandidate(currentProposal, it) },
            onSelectDeadline = { viewModel.selectProposalDeadline(currentProposal, it) },
            onCreateDelivery = { viewModel.createDeliveryFromProposal(currentProposal) },
            onConfirm = { chosenRemindMillis, hasExplicitChoice, selectedPlaceId ->
                viewModel.confirmProposal(
                    proposal = currentProposal,
                    chosenRemindAtMillis = chosenRemindMillis,
                    hasExplicitRemindChoice = hasExplicitChoice,
                    selectedPlaceId = selectedPlaceId,
                    onSaved = requestReminderPermission
                )
            },
            onDismiss = { viewModel.dismissProposal(currentProposal) }
        )
    }

    // 弹窗 3：防误触确认已解决（确认后移入「已解决」文件夹，底部附带 5 秒「撤销」按钮）
    confirmCompleteTask?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmCompleteTask = null },
            title = { Text("是否已解决？", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = buildString {
                        append("确认后「${target.title}」将移入「📂 已解决」文件夹。")
                        if (target.remindAtMillis != null) {
                            append("\n同时会自动撤销该事项的定时闹钟提醒（误点可在底部撤销恢复）。")
                        }
                    },
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmCompleteTask = null
                        viewModel.toggleTaskCompleted(target) { completed ->
                            coroutineScope.launch {
                                val result = snackbarHostState.showSnackbar(
                                    message = "已移入「已解决」文件夹",
                                    actionLabel = "撤销",
                                    duration = SnackbarDuration.Short
                                )
                                if (result == SnackbarResult.ActionPerformed) {
                                    viewModel.toggleTaskCompleted(completed)
                                }
                            }
                        }
                    }
                ) {
                    Text("已解决")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmCompleteTask = null }) { Text("暂未解决") }
            }
        )
    }

    // 弹窗 4：防误触确认删除
    confirmDeleteTask?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmDeleteTask = null },
            title = { Text("确认删除该事项？", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    text = "删除「${target.title}」后无法恢复，对应定时闹钟也会一并撤销。",
                    fontSize = 13.sp
                )
            },
            confirmButton = {
                Button(
                    colors = ButtonDefaults.buttonColors(containerColor = BrandRed),
                    onClick = {
                        confirmDeleteTask = null
                        viewModel.deleteTask(target)
                    }
                ) {
                    Text("确认删除")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDeleteTask = null }) { Text("取消") }
            }
        )
    }
}

@Composable
private fun TaskListScreen(
    tasks: List<TaskEntity>,
    pendingReminderIds: Set<Long>,
    revisions: List<TaskRevisionEntity>,
    incompleteNotifications: List<IncompleteNotificationCard>,
    formatTime: (Long?) -> String,
    onToggleComplete: (TaskEntity) -> Unit,
    onEdit: (TaskEntity) -> Unit,
    onDelete: (TaskEntity) -> Unit,
    onOpenImport: () -> Unit,
    onPickScreenshots: () -> Unit,
    onDismissIncomplete: (Long) -> Unit
) {
    var selectedFilter by remember { mutableStateOf("ACTIVE") }
    var collapsedGroups by remember { mutableStateOf(setOf<AppGroup>()) }
    val activeTasks = remember(tasks) { tasks.filter { !it.isCompleted } }
    val activeCount = activeTasks.size
    val resolvedCount = tasks.count { it.isCompleted }
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(60_000)
            now = System.currentTimeMillis()
        }
    }
    val filtered = remember(tasks, selectedFilter, now) {
        when (selectedFilter) {
            "DATED" -> activeTasks.filter { it.deadlineMillis != null }
            "OVERDUE", "URGENT", "WEEK", "FUTURE" -> activeTasks.filter { deadlineGroup(it.deadlineMillis, now) == selectedFilter }
            "PLACE" -> tasks.filter { !it.isCompleted && it.placeKeyword != null }
            "DONE" -> tasks.filter { it.isCompleted }
            else -> tasks.filter { !it.isCompleted }
        }
    }
    val groupedByApp = remember(activeTasks) {
        AppGroup.entries.mapNotNull { group ->
            val items = activeTasks.filter { TaskAppGroupClassifier.classify(it) == group }
            if (items.isEmpty()) null else group to items
        }
    }
    var revisionsExpanded by rememberSaveable { mutableStateOf(false) }
    val urgentCount = tasks.count { !it.isCompleted && it.deadlineMillis != null }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 防漏横条
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = BrandBlueSoft),
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "防漏守护中 · $urgentCount 项带截止时间",
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF1E3A8A),
                            fontSize = 14.sp
                        )
                        Text(
                            text = "可批量选最多 9 张截屏端侧离线识字，或直接分享图片到知途",
                            fontSize = 12.sp,
                            color = Color(0xFF3B82F6)
                        )
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        TextButton(onClick = onPickScreenshots) {
                            Text("选截屏(≤9)", fontWeight = FontWeight.Bold)
                        }
                        TextButton(onClick = onOpenImport) {
                            Text("粘贴文本", fontSize = 12.sp)
                        }
                    }
                }
            }
        }

        // 残缺/被截断通知优雅引导补全卡片（绝不瞎编，一键打开原群或选截屏补全）
        if (incompleteNotifications.isNotEmpty()) {
            items(incompleteNotifications, key = { "incomplete_${it.id}" }) { card ->
                var showBody by remember(card.id) { mutableStateOf(false) }
                Card(
                    colors = CardDefaults.cardColors(containerColor = BrandAmberSoft),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = when {
                                card.truncated -> "${card.sourceLabel} 的通知正文被截断 · 待补全"
                                card.manualReview -> "${card.sourceLabel} 的通知需要人工核对"
                                card.hiddenMessages -> "${card.sourceLabel} 有折叠消息待补全"
                                else -> "${card.sourceLabel} 的通知待补全"
                            },
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = BrandAmber
                        )
                        if (card.snippet.isNotBlank()) {
                            Text(
                                text = card.snippet, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                fontSize = 12.sp, color = Color(0xFF78350F)
                            )
                            TextButton(onClick = { showBody = true }) { Text("查看通知正文") }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (card.contentIntent != null) {
                                OutlinedButton(onClick = {
                                    runCatching { card.contentIntent.send() }
                                }) {
                                    Text("打开原消息", fontSize = 11.sp)
                                }
                            }
                            Button(onClick = onPickScreenshots) {
                                Text("截屏补全", fontSize = 11.sp)
                            }
                            TextButton(onClick = { onDismissIncomplete(card.id) }) {
                                Text("忽略", fontSize = 11.sp)
                            }
                        }
                        TextButton(onClick = onOpenImport) { Text("粘贴原文补全", fontSize = 11.sp) }
                    }
                }
                if (showBody) {
                    AlertDialog(
                        onDismissRequest = { showBody = false },
                        title = { Text(if (card.truncated || card.hiddenMessages) "通知正文 · 待补全" else "通知正文") },
                        text = {
                            Column(Modifier.verticalScroll(rememberScrollState())) {
                                ExpandableNotificationBody(card.snippet)
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showBody = false }) { Text("关闭") }
                        }
                    )
                }
            }
        }

        // 筛选条（含 Phase 3B「按 App 分组」5 组折叠视角）
        item {
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                listOf(
                    "ACTIVE" to "待办中 ($activeCount)",
                    "APP_GROUP" to "按 App 分组",
                    "DATED" to "有截止时间",
                    "OVERDUE" to "已逾期",
                    "URGENT" to "24 小时内",
                    "WEEK" to "1 至 7 天",
                    "FUTURE" to "7 天后",
                    "PLACE" to "带顺路地点",
                    "DONE" to "📂 已解决 ($resolvedCount)"
                ).forEach { (key, label) ->
                    FilterChip(
                        selected = selectedFilter == key,
                        onClick = { selectedFilter = key },
                        label = { Text(label, fontSize = 12.sp) }
                    )
                }
            }
        }

        if (selectedFilter == "APP_GROUP") {
            groupedByApp.forEach { (group, groupTasks) ->
                val isCollapsed = group in collapsedGroups
                item(key = "group_header_${group.name}") {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = Color(0xFFF1F5F9)),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                collapsedGroups = if (isCollapsed) collapsedGroups - group else collapsedGroups + group
                            }
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${group.displayTitle}（${groupTasks.size}）",
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                color = Color(0xFF0F172A)
                            )
                            Text(
                                text = if (isCollapsed) "展开 ▾" else "收起 ▴",
                                fontSize = 11.sp,
                                color = BrandBlue
                            )
                        }
                    }
                }
                if (!isCollapsed) {
                    items(groupTasks, key = { "grp_${group.name}_${it.id}" }) { task ->
                        TaskCard(
                            task = task,
                            pendingReminder = task.id in pendingReminderIds,
                            formatTime = formatTime,
                            onToggle = { onToggleComplete(task) },
                            onEdit = { onEdit(task) },
                            onDelete = { onDelete(task) }
                        )
                    }
                }
            }
        } else {
            items(filtered, key = { "task_${it.id}" }) { task ->
                TaskCard(
                    task = task,
                    pendingReminder = task.id in pendingReminderIds,
                    formatTime = formatTime,
                    onToggle = { onToggleComplete(task) },
                    onEdit = { onEdit(task) },
                    onDelete = { onDelete(task) }
                )
            }
        }

        // 最近变更历史记录卡片
        if (revisions.isNotEmpty()) {
            item {
                Spacer(Modifier.height(6.dp))
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clickable { revisionsExpanded = !revisionsExpanded },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Rounded.History, contentDescription = null, tint = BrandBlue, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "最近变更审计记录（已撤旧闹钟）",
                        modifier = Modifier.weight(1f),
                        fontWeight = FontWeight.Bold,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(if (revisionsExpanded) "收起" else "展开", color = BrandBlue, fontSize = 13.sp)
                }
            }
            items(if (revisionsExpanded) revisions.take(5) else emptyList(), key = { "revision_${it.id}" }) { rev ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "v${rev.version} · ${rev.changeSummary}",
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                            color = BrandBlue
                        )
                        Text(text = "旧：${rev.oldSnapshotJson}", fontSize = 11.sp, color = Color.Gray)
                        Text(text = "新：${rev.newSnapshotJson}", fontSize = 11.sp, color = BrandGreen)
                        Text(text = "证据[${rev.sourceApp}]：「${rev.evidenceQuote}」", fontSize = 11.sp, color = Color(0xFF475569))
                    }
                }
            }
        }

        item { Spacer(Modifier.height(72.dp)) }
    }
}

@Composable
private fun TaskCard(
    task: TaskEntity,
    pendingReminder: Boolean,
    formatTime: (Long?) -> String,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = Color.White),
        shape = RoundedCornerShape(16.dp),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = onToggle, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = if (task.isCompleted) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        contentDescription = null,
                        tint = if (task.isCompleted) BrandGreen else BrandBlue
                    )
                }
                Spacer(Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = task.title,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp,
                        maxLines = 2,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        textDecoration = if (task.isCompleted) TextDecoration.LineThrough else TextDecoration.None,
                        color = if (task.isCompleted) Color.Gray else Color(0xFF0F172A)
                    )
                    if (task.detail.isNotBlank()) {
                        Text(text = task.detail, fontSize = 13.sp, color = Color(0xFF334155))
                    }
                }
                IconButton(onClick = onEdit, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.Edit, contentDescription = "编辑/改期/改教室", tint = BrandBlue)
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(28.dp)) {
                    Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除", tint = Color(0xFF94A3B8))
                }
            }

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                BadgePill(task.category.label, Color(0xFFF1F5F9), Color(0xFF475569))
                if (task.version > 1) BadgePill("已更新 v${task.version}", BrandAmberSoft, BrandAmber)
                task.placeKeyword?.let {
                    if (task.placeId != null) {
                        BadgePill("📍 $it", BrandGreenSoft, BrandGreen)
                    } else {
                        BadgePill("📍 $it · 新地点待选点", BrandAmberSoft, BrandAmber)
                    }
                }
                task.remindAtMillis?.takeIf { !task.isCompleted }?.let {
                    when (task.reminderResolution) {
                        com.geomind.app.data.entity.ReminderResolution.MISSED ->
                            BadgePill("已错过提醒 ${formatTime(it)}", BrandAmberSoft, BrandAmber)
                        com.geomind.app.data.entity.ReminderResolution.SUBMITTED ->
                            BadgePill("通知已提交 ${formatTime(it)}", BrandBlueSoft, BrandBlue)
                        null -> if (pendingReminder) BadgePill("提醒待同步 ${formatTime(it)}", BrandAmberSoft, BrandAmber)
                            else BadgePill("🔔 提醒 ${formatTime(it)}", BrandBlueSoft, BrandBlue)
                    }
                }
                task.deadlineMillis?.let {
                    BadgePill("⏰ 截止 ${formatTime(it)}", BrandAmberSoft, BrandAmber)
                }
                task.sourceApp?.let {
                    BadgePill("来源: $it", BrandBlueSoft, BrandBlue)
                }
            }

            task.sourceQuote?.takeIf { it.isNotBlank() }?.let { quote ->
                Text(
                    text = "原文：「$quote」",
                    fontSize = 11.sp,
                    color = Color(0xFF64748B)
                )
            }
        }
    }
}

@Composable
private fun GeoRouteScreen(
    boundTasks: List<TaskEntity>,
    unboundPlaceTasks: List<TaskEntity>,
    places: List<PlaceEntity>,
    selectedTaskIds: Set<Long>,
    selectedDestId: Long?,
    routePlan: RoutePlanResult,
    currentLocation: GeoPoint,
    routeMapHost: RouteMapHost?,
    isRefreshingRoute: Boolean,
    routeNotice: String?,
    isLocating: Boolean,
    showNativeMap: Boolean,
    amapStatus: AmapStatus,
    onEnableAmap: () -> Unit,
    onRevokeAmap: () -> Unit,
    onToggleSelectTask: (Long) -> Unit,
    onSelectDestination: (Long?) -> Unit,
    onLocateMe: () -> Unit,
    onRefreshRoadNet: () -> Unit,
    onPickPlaceForTask: (TaskEntity) -> Unit,
    onAddNewCampusPlace: () -> Unit,
    onAddDestination: () -> Unit,
    onManagePlaces: () -> Unit,
    onSimulateArrive: (PlaceEntity) -> Unit,
    onLoadCampusDemo: () -> Unit
) {
    val isRoadNet = routePlan.distanceSource == RouteDistanceSource.AMAP_WALK_ROADNET
    val hasRoadLeg = routePlan.routeLegs.any { it.isRoadNetwork && it.distanceMeters > 0 }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 0. Phase 3A 高德单校区实景底图与步行轨迹
        item {
            Column {
                AmapRouteMapCard(
                    routePlan = routePlan,
                    currentLocation = currentLocation,
                    isRefreshingRoadNet = isRefreshingRoute,
                    showNativeMap = showNativeMap,
                    amapStatus = amapStatus,
                    host = routeMapHost
                )
                if (amapStatus == AmapStatus.NEEDS_CONSENT || amapStatus == AmapStatus.FAILED) {
                    TextButton(onClick = onEnableAmap) {
                        Text(if (amapStatus == AmapStatus.FAILED) "重试高德服务" else "启用高德地图服务")
                    }
                }
                if (amapStatus == AmapStatus.READY || amapStatus == AmapStatus.FAILED) {
                    TextButton(onClick = onRevokeAmap) { Text("撤回高德授权") }
                }
            }
        }

        // 1. 路线汇总与绕行代价卡（诚实区分高德真实步行路网 vs 离线直线估算）
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = when {
                            isRoadNet -> "高德步行路网"
                            hasRoadLeg -> "高德步行路网与直线估算"
                            routePlan.routeLegs.isNotEmpty() -> "直线估算"
                            else -> "选择地点规划步行路线"
                        },
                        color = if (isRoadNet) Color(0xFF34D399) else Color(0xFF93C5FD),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "起点：${routePlan.startPoint.name}",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(
                            text = if (isRoadNet) {
                                "总步行：${routePlan.totalDistanceMeters}m / 约 ${routePlan.totalWalkMinutes} 分钟"
                            } else {
                                "总步行估算：${routePlan.totalDistanceMeters}m / 约 ${routePlan.totalWalkMinutes} 分钟"
                            },
                            color = Color(0xFFE2E8F0),
                            fontSize = 13.sp
                        )
                    }
                    routePlan.detourMinutes?.let { detour ->
                        val destName = routePlan.destination?.name ?: "下一站"
                        val prefix = if (isRoadNet) "多绕行约" else "估算多绕行约"
                        Text(
                            text = "相对直接去「$destName」$prefix $detour 分钟 · ${if (routePlan.isAllFeasible) "时间充裕 ✓" else "预计迟到或已闭馆 ⚠"}",
                            color = if (routePlan.isAllFeasible) Color(0xFF34D399) else Color(0xFFFBBF24),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onLocateMe,
                            enabled = !isLocating,
                            colors = ButtonDefaults.buttonColors(containerColor = BrandBlue)
                        ) {
                            Text(if (isLocating) "定位中..." else "📍 实时定位", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onRefreshRoadNet,
                            enabled = !isRefreshingRoute,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Text(if (isRefreshingRoute) "路网计算中..." else "🛣 路网重算", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onAddNewCampusPlace,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF93C5FD))
                        ) {
                            Text("+ 地图选点", fontSize = 12.sp)
                        }
                    }
                    routeNotice?.let { message ->
                        Text(message, color = Color(0xFFE2E8F0), fontSize = 12.sp)
                    }
                }
            }
        }

        // 未建档新地点提醒（支持一键在地图上落针建档并立即重算顺路路线）
        if (unboundPlaceTasks.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = BrandAmberSoft),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "⚠ 以下 ${unboundPlaceTasks.size} 项待办为「新地点待选点」（已移出旧坐标）",
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = BrandAmber
                        )
                        unboundPlaceTasks.forEach { t ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "• ${t.title} → ${t.placeKeyword}",
                                    fontSize = 12.sp,
                                    color = Color(0xFF78350F),
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { onPickPlaceForTask(t) }) {
                                    Text("去地图选点", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. 选择“我的下一站”终点
        item {
            Text("① 选择本次终点「我的下一站」（用于算绕行代价）", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedDestId == null,
                    onClick = { onSelectDestination(null) },
                    label = { Text("不限终点") }
                )
                OutlinedButton(onClick = onAddDestination) { Text("＋ 新建地点") }
                places.filter { it.isCommonDestination || it.name.contains("宿舍") || it.name.contains("教") }.forEach { place ->
                    FilterChip(
                        selected = selectedDestId == place.id,
                        onClick = { onSelectDestination(place.id) },
                        label = { Text(place.name) }
                    )
                }
            }
        }

        if (places.isNotEmpty()) {
            item {
                TextButton(onClick = onManagePlaces) { Text("管理地点") }
            }
        }

        // 3. 自由勾选本次想一起办的几个待办
        item {
            Text("② 勾选本次出门想顺手办的待办（已选 ${selectedTaskIds.size} 项）", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }

        items(boundTasks, key = { it.id }) { task ->
            val checked = task.id in selectedTaskIds
            Card(
                colors = CardDefaults.cardColors(containerColor = if (checked) BrandBlueSoft.copy(alpha = 0.45f) else Color.White),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.clickable { onToggleSelectTask(task.id) }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = checked, onCheckedChange = { onToggleSelectTask(task.id) })
                    Column(modifier = Modifier.weight(1f)) {
                        Text(task.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            text = "📍 ${task.placeKeyword ?: "未绑定"} ${if (task.detail.isNotBlank()) "· ${task.detail}" else ""}",
                            fontSize = 12.sp,
                            color = Color(0xFF475569)
                        )
                    }
                }
            }
        }

        // 4. 排出的顺路顺序卡片
        if (routePlan.stops.isNotEmpty()) {
            item {
                Spacer(Modifier.height(4.dp))
                Text("③ 推荐顺路办事顺序（结合距离与关门时间）", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            items(routePlan.stops.size) { index ->
                val stop = routePlan.stops[index]
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(BrandBlue),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("${index + 1}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${stop.place.name} · ${stop.task.title}", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                text = "步行 ${stop.legDistanceMeters} 米（约 ${stop.legWalkMinutes} 分钟）" +
                                    (stop.place.closeHour?.let { " · ${it}:00 关门" } ?: ""),
                                fontSize = 12.sp,
                                color = Color(0xFF64748B)
                            )
                            stop.closeWarning?.let { warn ->
                                Text(text = "⚠ $warn", fontSize = 11.sp, color = BrandRed, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
            routePlan.destination?.let { dest ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = BrandGreenSoft),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.LocationOn, contentDescription = null, tint = BrandGreen)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "终点：${dest.name}（最后一段步行 ${routePlan.finalLegMeters}m / 约 ${routePlan.finalLegMinutes} 分钟）",
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF065F46),
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }

        // 5. Phase 1 顺路地理围栏模拟演示条
        item {
            Spacer(Modifier.height(4.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("🧪 演示/验收模拟（模拟走到 100m 围栏内触发系统通知）", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    if (places.isEmpty()) {
                        OutlinedButton(onClick = onLoadCampusDemo) { Text("加载厦大翔安校区演示数据") }
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        places.filter { !it.isCommonDestination }.forEach { place ->
                            OutlinedButton(onClick = { onSimulateArrive(place) }) {
                                Text("模拟走到 ${place.name}", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PrivacyCenterScreen(
    lockEnabled: Boolean,
    onChangeLock: (Boolean) -> Unit,
    whitelistConfig: NotificationWhitelistConfig,
    notificationMetrics: List<NotificationSourceMetrics>,
    notificationRelay: String?,
    onEnableRelay: ((String?) -> Unit) -> Unit,
    onConfigureRelay: (String, String, (String?) -> Unit) -> Unit,
    onDisableRelay: () -> Unit,
    logs: List<CaptureLogEntity>,
    tasks: List<TaskEntity>,
    traces: List<com.geomind.app.data.ReminderTrace>,
    onClearAudit: () -> Unit,
    onClearTraces: () -> Unit,
    onRemoved: (String, com.geomind.app.engine.FollowedConversation) -> Unit,
    onUpdateWhitelist: ((NotificationWhitelistConfig) -> NotificationWhitelistConfig) -> Unit,
    onClearMetrics: () -> Unit,
    onRescheduleReminders: () -> Unit,
    onClearAll: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val reconnect by NotificationCaptureStore.needsReconnect.collectAsState()
    val notifEnabled by NotificationCaptureStore.hasSystemAccess.collectAsState()
    var permissions by remember(context) { mutableStateOf(TaskReminderScheduler.capabilities(context)) }
    DisposableEffect(lifecycleOwner, context) {
        // Lifecycle 注册后若已在前台也会收到 ON_RESUME，即进入 Tab 3 和返回均检查。
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                NotificationCaptureStore.requestConnection(context)
                val previous = permissions
                permissions = TaskReminderScheduler.capabilities(context)
                if (permissions.exact != previous.exact) onRescheduleReminders()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val reminderEnabled = permissions.canPost && permissions.sound
    val fullScreenAlarmAllowed = permissions.fullScreen
    val exactAlarmAllowed = permissions.exact
    val connected by NotificationCaptureStore.isListenerConnected.collectAsState()
    val grants = listOf(notifEnabled, reminderEnabled, fullScreenAlarmAllowed, exactAlarmAllowed)
    val ready = permissionsReady(grants, connected)
    var hidden by remember(lockEnabled) { mutableStateOf(com.geomind.app.PrivacySettings.hidden(context)) }
    var confirm by remember { mutableStateOf<ClearTarget?>(null) }
    confirm?.let { selection ->
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text("清空${selection.label}？") },
            text = { Text(selection.warning) },
            confirmButton = { TextButton(onClick = {
                confirm = null
                when (selection) {
                    ClearTarget.ALL -> onClearAll()
                    ClearTarget.REMINDERS -> onClearTraces()
                    ClearTarget.PRIVACY -> onClearMetrics()
                    ClearTarget.AUDIT -> onClearAudit()
                }
            }) { Text("确认清空", color = BrandRed) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } })
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            key(grants, connected, reconnect) {
                Disclosure(if (ready) "系统权限已全部就绪（4/4）" else
                "系统权限（" + grants.count { it } + "/4）" + if (!connected) " · 监听未连接" else "",
                    initiallyOpen = !ready, ready = ready) {
                    if (notifEnabled && !connected && reconnect) {
                        Text("系统连接已断开，请点「去管理」将知途开关关闭再重新打开即可恢复", color = BrandAmber)
                        TextButton(onClick = { context.openSystemSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                            Text("去管理")
                        }
                    }
                    PermissionRow(
                        title = "通知使用权",
                        granted = notifEnabled,
                        status = when {
                            !notifEnabled -> "未授权，不会接收通知"
                            !connected -> "已授权，等待系统连接"
                            else -> "已连接 ✓"
                        },
                        onAction = {
                            context.openSystemSettings(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                        }
                    )
                    HorizontalDivider()
                    PermissionRow(
                        title = "本应用的提醒通知与铃声",
                        granted = reminderEnabled,
                        status = when {
                            !permissions.notifications -> "通知总开关已关闭"
                            !permissions.channel -> "闹钟通知渠道已关闭"
                            !permissions.sound -> "闹钟渠道静音或重要程度过低"
                            else -> "通知与渠道铃声已开启 ✓"
                        },
                        onAction = {
                            val manageReminder = Intent(
                                if (permissions.notifications) {
                                    Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS
                                } else {
                                    Settings.ACTION_APP_NOTIFICATION_SETTINGS
                                }
                            ).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                                .putExtra(Settings.EXTRA_CHANNEL_ID, TaskReminderScheduler.CHANNEL_REMINDER)
                            context.openSystemSettings(manageReminder)
                        }
                    )
                    HorizontalDivider()
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                        PermissionRow(
                            title = "锁屏全屏闹钟",
                            granted = fullScreenAlarmAllowed,
                            status = if (fullScreenAlarmAllowed) "已授权 ✓" else "不影响精确调度，到点可通过闹钟通知提醒",
                            onAction = {
                                val settingsIntent = Intent(
                                    Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                                    Uri.fromParts("package", context.packageName, null)
                                )
                                context.openSystemSettings(settingsIntent)
                            }
                        )
                    } else {
                        PermissionRow("锁屏全屏闹钟", true, "此版本无需单独授权", null)
                    }
                    HorizontalDivider()
                    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                        PermissionRow("Android 精确闹钟权限", true, "此版本无需单独授权", null)
                    } else PermissionRow(
                        title = "Android 精确闹钟权限（防漏定时提醒）",
                        granted = exactAlarmAllowed,
                        onAction = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                context.openSystemSettings(
                                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM,
                                        Uri.fromParts("package", context.packageName, null))
                                )
                            }
                        }
                    )
                }
            }
        }
        item { NotificationWhitelistCard(whitelistConfig, onRemoved, onUpdateWhitelist) }
        item {
            Card(colors = CardDefaults.cardColors(containerColor = Color.White), shape = RoundedCornerShape(16.dp)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("智能解析与隐私保护", fontWeight = FontWeight.Bold)
                    NotificationRelayCard(notificationRelay, onEnableRelay, onConfigureRelay, onDisableRelay)
                    HorizontalDivider()
                    ToggleRow("应用锁", lockEnabled, onChangeLock)
                    if (lockEnabled) Text("应用锁已隐藏提醒详情，返回应用时需要身份验证", fontSize = 12.sp)
                    else ToggleRow("隐藏提醒详情", hidden) {
                        com.geomind.app.PrivacySettings.setHidden(context, it)
                        hidden = it
                    }
                }
            }
        }
        item {
            Text("合规说明与实测诊断", fontWeight = FontWeight.SemiBold, color = Color(0xFF475569), fontSize = 13.sp)
        }
        item { PrivacyRecords { confirm = ClearTarget.PRIVACY } }
        item {
            ReminderRecords(traces, tasks, hidden, onCheck = {
                context.openSystemSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)))
            }, onClear = { confirm = ClearTarget.REMINDERS })
        }
        item {
            Disclosure("隐私边界与数据存储说明") {
                Text("事项、地点、变更历史、待核对消息和审计日志保存在本机，数据库未单独加密。已确认事项可能保留原文和取件码。")
                Text("QQ、微信和钉钉只处理明确授权的系统会话，不按群名或关键词放行。部分应用或旧版 Android 不提供可核验会话，可手动粘贴或导入截图。其他应用可按 App 授权，加入会话后仅监听所选；移出最后一条不恢复整 App 接收。候选资料仅暂存内存。")
                Text("截图在本机识字。云解析需另行授权。高德授权后地图、定位和路网查询可能发送位置与路线坐标。")
            }
        }
        item {
            Disclosure("实测诊断与解析审计 · ${logs.size} 条") {
                RelayDiagnostics(onEnableRelay, onConfigureRelay)
                Text("当前设备 · " + NotificationCaptureStore.currentDeviceLabel, fontSize = 12.sp)
                notificationMetrics.forEach { m ->
                    Text("• ${m.sourceName} · 完整正文 ${m.completeBodyCount}/${m.receivedCount} · 空壳 ${m.emptyShellCount} · 残缺 ${m.truncatedCount} · 平均 ${m.avgLatencyMs}ms · 队列满 ${m.queueFullCount}", fontSize = 12.sp)
                }
                logs.groupingBy { Triple(it.sourcePkg, it.routeLayer, it.userAction) }.eachCount().forEach { (key, count) ->
                    Text("[${key.second}] ${key.first} · ${key.third.name} · $count 条", fontSize = 12.sp)
                }
                TextButton(onClick = { confirm = ClearTarget.AUDIT }) { Text("清空解析审计") }
            }
        }
        item {
            Disclosure("后台提醒设置与排查") {
                Text(backgroundGuide(Build.MANUFACTURER), fontSize = 13.sp)
                Text("系统设置中强行停止应用后闹钟无法触发。各机型设置名称可能不同。", color = BrandAmber, fontSize = 12.sp)
                Row {
                    TextButton(onClick = { context.openSystemSettings(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }) {
                        Text("忽略电池优化")
                    }
                    TextButton(onClick = { context.openSystemSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null))) }) { Text("应用详情设置") }
                }
            }
        }
        item {
            OutlinedButton(onClick = { confirm = ClearTarget.ALL }, modifier = Modifier.fillMaxWidth()) {
                Text("清空本机全部数据", color = BrandRed)
            }
        }
    }
}

@Composable
private fun AddOrParseDialog(
    openPasteTab: Boolean,
    places: List<PlaceEntity>,
    formatTime: (Long?) -> String,
    onDismiss: () -> Unit,
    saving: Boolean,
    onAddManual: (String, String, TaskCategory, Long?, String?, Int?, Long?) -> Unit,
    onAnalyzeText: (String, String, Long?) -> Unit,
    onPickScreenshots: () -> Unit
) {
    var modeTab by rememberSaveable { mutableIntStateOf(if (openPasteTab) 1 else 0) }
    var title by rememberSaveable { mutableStateOf("") }
    var detail by rememberSaveable { mutableStateOf("") }
    var selectedPlaceId by rememberSaveable { mutableStateOf<Long?>(null) }
    var customPlaceKeyword by rememberSaveable { mutableStateOf("") }
    var deadlineHours by rememberSaveable { mutableStateOf("") }
    // 默认不设闹钟，用户点击按钮通过月历+双滚轮自选时间
    var selectedRemindAtMillis by rememberSaveable { mutableStateOf<Long?>(null) }
    var showAlarmPicker by rememberSaveable { mutableStateOf(false) }

    var inputText by rememberSaveable { mutableStateOf("") }
    var sourceName by rememberSaveable { mutableStateOf("QQ · 软件2301通知群") }
    var simulateStaleOldMsg by rememberSaveable { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = {
            TabRow(selectedTabIndex = modeTab) {
                Tab(enabled = !saving, selected = modeTab == 0, onClick = { modeTab = 0 }, text = { Text("手动建清单") })
                Tab(enabled = !saving, selected = modeTab == 1, onClick = { modeTab = 1 }, text = { Text("解析通知/截屏") })
            }
        },
        text = {
            if (modeTab == 0) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = title, onValueChange = { title = it }, label = { Text("事项标题") }, singleLine = true,
                        isError = title.isBlank(), supportingText = { if (title.isBlank()) Text("请填写事项标题") })
                    OutlinedTextField(value = detail, onValueChange = { detail = it }, label = { Text("备注（取件码/必带物品）") })
                    OutlinedTextField(
                        value = deadlineHours,
                        onValueChange = { deadlineHours = it },
                        label = { Text("几小时后截止（可选，仅记录不自动响铃）") },
                        singleLine = true
                    )

                    // 可选闹钟设置区（默认未设置）
                    AlarmPickerControlRow(
                        remindAtMillis = selectedRemindAtMillis,
                        formatTime = formatTime,
                        onOpenPicker = { showAlarmPicker = true },
                        onClear = { selectedRemindAtMillis = null }
                    )

                    Text("绑定顺路地点（或下方输入未建档新地点）：", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        FilterChip(
                            selected = selectedPlaceId == null,
                            onClick = { selectedPlaceId = null },
                            label = { Text("不选/自定义", fontSize = 11.sp) }
                        )
                        places.forEach { p ->
                            FilterChip(
                                selected = selectedPlaceId == p.id,
                                onClick = {
                                    selectedPlaceId = p.id
                                    customPlaceKeyword = ""
                                },
                                label = { Text(p.name, fontSize = 11.sp) }
                            )
                        }
                    }
                    if (selectedPlaceId == null) {
                        OutlinedTextField(
                            value = customPlaceKeyword,
                            onValueChange = { customPlaceKeyword = it },
                            label = { Text("自定义地点（未建档楼会标“新地点待选点”）") },
                            singleLine = true
                        )
                    }
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onPickScreenshots,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("🖼️ 选择截屏图片离线识字（最多 ${OcrBatchLimitPolicy.MAX_BATCH_IMAGES} 张）", fontSize = 13.sp)
                    }
                    Text("或粘贴文本 / 一键填入校园验收样例：", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = BrandBlue)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = {
                            sourceName = "QQ · 软件2301通知群"
                            simulateStaleOldMsg = false
                            inputText = "明天上午的大物实验改到实验楼B301，预习报告照常带；另外体测补测明天下午4点在南区操场，必带校园卡"
                        }) { Text("① 换教室+体测", fontSize = 11.sp) }

                        OutlinedButton(onClick = {
                            sourceName = "短信 · 丰巢快递柜"
                            simulateStaleOldMsg = false
                            inputText = "【丰巢】您的包裹已转放5号楼丰巢柜，新取件码884210，超18小时开始收费，联系13812345678"
                        }) { Text("② 快递换柜+脱敏", fontSize = 11.sp) }

                        OutlinedButton(onClick = {
                            sourceName = "相册旧截屏 (2天前)"
                            simulateStaleOldMsg = true
                            inputText = "通知：大物实验课仍在三教204上课"
                        }) { Text("③ 旧截屏防倒覆盖", fontSize = 11.sp) }
                    }
                    OutlinedTextField(
                        value = inputText,
                        onValueChange = {
                            inputText = it
                            simulateStaleOldMsg = false
                        },
                        label = { Text("粘贴 QQ/微信/短信 或分享的 OCR 文本") },
                        minLines = 3
                    )
                    if (simulateStaleOldMsg) {
                        Text("样例消息模拟于 48 小时前发送", fontSize = 11.sp, color = BrandAmber)
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = !saving && (if (modeTab == 0) title.isNotBlank() else inputText.isNotBlank()), onClick = {
                if (modeTab == 0) {
                    onAddManual(
                        title,
                        detail,
                        TaskCategory.LIFE,
                        selectedPlaceId,
                        customPlaceKeyword.takeIf { it.isNotBlank() },
                        deadlineHours.toIntOrNull(),
                        selectedRemindAtMillis
                    )
                } else {
                    val ts = if (simulateStaleOldMsg) System.currentTimeMillis() - 48L * 3600_000L else null
                    onAnalyzeText(inputText, sourceName, ts)
                }
            }) {
                Text(
                    when {
                        modeTab == 1 -> "开始解析"
                        selectedRemindAtMillis != null -> "保存并设闹钟"
                        else -> "保存事项"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("取消") }
        }
    )

    if (showAlarmPicker) {
        DateTimeWheelPickerDialog(
            initialMillis = selectedRemindAtMillis,
            onDismiss = { showAlarmPicker = false },
            onConfirm = { millis ->
                selectedRemindAtMillis = millis
                showAlarmPicker = false
            }
        )
    }
}

private fun placeChoiceLabel(place: PlaceEntity, choices: List<PlaceEntity>): String =
    if (choices.count { it.name == place.name } <= 1) place.name
    else String.format(java.util.Locale.ROOT, "%s · %.5f, %.5f", place.name, place.latitude, place.longitude)

@Composable
private fun EditTaskDialog(
    task: TaskEntity,
    saving: Boolean,
    places: List<PlaceEntity>,
    formatTime: (Long?) -> String,
    onDismiss: () -> Unit,
    onSave: (String, String, String?, Long?, Long?) -> Unit
) {
    var draft by rememberSaveable(stateSaver = Saver(
        save = { it.pack() }, restore = EditTaskDraft::unpack
    )) { mutableStateOf(EditTaskDraft(task)) }
    val (title, detail, placeKeyword, selectedPlaceId, selectedRemindAtMillis) = draft.current
    var showAlarmPicker by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(task) { draft = draft.rebase(task) }
    val ambiguousPlace = placeKeyword != task.placeKeyword.orEmpty() && selectedPlaceId == null &&
        TaskUpdateEngine.placeCandidates(placeKeyword, places).size > 1

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("编辑事项（当前 v${task.version}）", fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (draft.conflict) {
                    Text("已保留你的修改。请对照 v${task.version} 后再保存。", color = BrandAmber)
                    Text("当前版本 · ${task.title}\n地点 ${task.placeKeyword ?: "未指定"} · 闹钟 ${formatTime(task.remindAtMillis)}\n备注 ${task.detail.ifBlank { "无" }}",
                        fontSize = 12.sp)
                }
                OutlinedTextField(value = title, enabled = !saving,
                        onValueChange = { draft = draft.copy(current = draft.current.copy(title = it)) }, label = { Text("事项标题") }, singleLine = true,
                        isError = title.isBlank(), supportingText = { if (title.isBlank()) Text("请填写事项标题") })
                OutlinedTextField(value = detail, enabled = !saving,
                    onValueChange = { draft = draft.copy(current = draft.current.copy(detail = it)) }, label = { Text("备注/必带物品") })
                OutlinedTextField(
                    value = placeKeyword,
                    enabled = !saving,
                    onValueChange = {
                        draft = draft.copy(current = draft.current.copy(place = it, placeId = null))
                    },
                    label = { Text("地点/教室（改未建档楼会清旧绑定）") },
                    singleLine = true
                )
                Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    places.forEach { p ->
                        FilterChip(
                            selected = selectedPlaceId == p.id,
                            enabled = !saving,
                            onClick = {
                                draft = draft.copy(current = draft.current.copy(place = p.name, placeId = p.id))
                            },
                            label = { Text(placeChoiceLabel(p, places), fontSize = 11.sp) }
                        )
                    }
                }
                HorizontalDivider()
                if (ambiguousPlace) Text("有多个同名地点，请选择具体地点。", color = BrandAmber)
                AlarmPickerControlRow(
                    remindAtMillis = selectedRemindAtMillis,
                    formatTime = formatTime,
                    onOpenPicker = { showAlarmPicker = true },
                    onClear = { draft = draft.copy(current = draft.current.copy(reminder = null)) }
                )
            }
        },
        confirmButton = {
            Button(enabled = !saving && title.isNotBlank() && !ambiguousPlace && !draft.needsRebase(task), onClick = {
                onSave(
                    title,
                    detail,
                    placeKeyword.takeIf { it.isNotBlank() },
                    selectedPlaceId,
                    selectedRemindAtMillis
                )
            }) {
                Text(
                    when {
                        saving -> "正在保存…"
                        selectedRemindAtMillis != null && selectedRemindAtMillis == task.remindAtMillis -> "保存并重挂闹钟"
                        selectedRemindAtMillis != null -> "保存并设闹钟"
                        task.remindAtMillis != null -> "保存并关闭闹钟"
                        else -> "保存修改"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("取消") }
        }
    )

    if (showAlarmPicker) {
        DateTimeWheelPickerDialog(
            initialMillis = selectedRemindAtMillis,
            onDismiss = { showAlarmPicker = false },
            onConfirm = { millis ->
                draft = draft.copy(current = draft.current.copy(reminder = millis))
                showAlarmPicker = false
            }
        )
    }
}

@Composable
private fun AlarmPickerControlRow(
    remindAtMillis: Long?,
    formatTime: (Long?) -> String,
    onOpenPicker: () -> Unit,
    onClear: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (remindAtMillis != null) BrandBlueSoft.copy(alpha = 0.55f) else Color(0xFFF1F5F9)
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (remindAtMillis != null) "🔔 闹钟提醒已开启" else "🔕 闹钟提醒（默认未设置）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (remindAtMillis != null) BrandBlue else Color(0xFF334155)
                )
                Text(
                    text = if (remindAtMillis != null) "响铃时间：${formatTime(remindAtMillis)}" else "不主动响铃打扰，按需点击设置",
                    fontSize = 11.sp,
                    color = Color(0xFF64748B)
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (remindAtMillis != null) {
                    TextButton(onClick = onClear) {
                        Text("关闭", fontSize = 12.sp, color = BrandRed)
                    }
                }
                OutlinedButton(onClick = onOpenPicker) {
                    Text(if (remindAtMillis != null) "编辑闹钟" else "设置闹钟", fontSize = 12.sp)
                }
            }
        }
    }
}

@Composable
private fun ProposalDiffConfirmDialog(
    active: List<TaskEntity>,
    proposal: ParsedProposalItem,
    places: List<PlaceEntity>,
    remainingCount: Int,
    saving: Boolean,
    formatTime: (Long?) -> String,
    onSelect: (TaskEntity) -> Unit,
    onSelectDeadline: (Long) -> Unit,
    onCreateDelivery: () -> Unit,
    onConfirm: (Long?, Boolean, Long?) -> Unit,
    onDismiss: () -> Unit
) {
    // CREATE 默认不设闹钟；UPDATE 默认沿用原事项闹钟状态（原无则无）
    val reviewDate = remember { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.CHINA) }
    fun date(millis: Long?) = millis?.let { reviewDate.format(java.util.Date(it)) } ?: "未设"
    val defaultReminder = remember(proposal) {
        if (proposal.action == ProposalAction.UPDATE) proposal.targetTask?.let {
            TaskUpdateEngine.previewReminder(it, proposal.patch, System.currentTimeMillis())
        } else null
    }
    var explicitReminder by remember(proposal) { mutableStateOf<Long?>(null) }
    var hasExplicitChoice by remember(proposal) { mutableStateOf(false) }
    val chosenRemindAtMillis = if (hasExplicitChoice) explicitReminder else defaultReminder
    var selectedPlaceId by remember(proposal) { mutableStateOf<Long?>(null) }
    val placeChoices = if (proposal.action == ProposalAction.CREATE || proposal.action == ProposalAction.UPDATE) {
        TaskUpdateEngine.placeCandidates(proposal.patch.placeKeyword, places)
    } else emptyList()
    val validPlaceId = selectedPlaceId?.takeIf { id -> placeChoices.any { it.id == id } }
    var showAlarmPicker by remember(proposal) { mutableStateOf(false) }
    var showDeadlinePicker by remember(proposal) { mutableStateOf(false) }

    val badgeTitle = when (proposal.action) {
        ProposalAction.CREATE -> "✨ 发现新事项（共 $remainingCount 条待核对）"
        ProposalAction.UPDATE -> "🔄 检测到原事项变更（确认后自动撤旧闹钟）"
        ProposalAction.CANCEL -> "取消事项"
        ProposalAction.NEEDS_REVIEW -> "请人工核对"
        ProposalAction.DUPLICATE -> "♻ 跨来源重复通知（建议合并去重）"
        ProposalAction.STALE_SOURCE -> "🛡 拦截过时旧消息（防倒覆盖保护）"
        ProposalAction.IGNORE -> "忽略"
    }

    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        icon = {
            Icon(
                imageVector = if (proposal.action == ProposalAction.STALE_SOURCE) Icons.Rounded.WarningAmber else Icons.Rounded.NotificationsActive,
                contentDescription = null,
                tint = if (proposal.action == ProposalAction.STALE_SOURCE) BrandRed else BrandBlue
            )
        },
        title = { Text(badgeTitle, fontSize = 16.sp, fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (proposal.action == ProposalAction.UPDATE && proposal.targetTask != null) {
                    val old = proposal.targetTask
                    if (!old.isCompleted) {
                        val updated = remember(proposal, chosenRemindAtMillis, validPlaceId, places) {
                            TaskUpdateEngine.applyProposalUpdate(
                                old, proposal, places, System.currentTimeMillis(), chosenRemindAtMillis,
                                useOverrideRemindAt = true, selectedPlace = places.firstOrNull { it.id == validPlaceId }
                            ).updatedTask
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(old, updated).forEachIndexed { index, task ->
                                val prior = index == 0
                                Card(modifier = Modifier.weight(1f), colors = CardDefaults.cardColors(
                                    containerColor = if (prior) BrandRedSoft else BrandGreenSoft
                                )) {
                                    Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(if (prior) "原安排 v${task.version}" else "确认后 v${task.version}",
                                            fontSize = 12.sp, fontWeight = FontWeight.Bold, color = if (prior) BrandRed else BrandGreen)
                                        Text(task.title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                                        Text("时间：${date(task.deadlineMillis)}", fontSize = 12.sp)
                                        Text("地点：${task.placeKeyword ?: "未设"}", fontSize = 12.sp)
                                        Text("备注：${task.detail.ifBlank { "无" }}", fontSize = 12.sp)
                                        Text("提醒：${date(task.remindAtMillis)}", fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    } else Text("原事项已完成，不会再次修改。", color = BrandAmber)
                    proposal.changeSummary?.let { Text(it, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                    if (proposal.sourceTimestampMillis == null) {
                        Text("消息发送时间未知，请核对原文和时间。确认后保留原事项的来源时间。", fontSize = 11.sp, color = BrandAmber)
                    }
                    AlarmPickerControlRow(
                        remindAtMillis = chosenRemindAtMillis,
                        formatTime = formatTime,
                        onOpenPicker = { showAlarmPicker = true },
                        onClear = {
                            explicitReminder = null
                            hasExplicitChoice = true
                        }
                    )
                } else if (proposal.action == ProposalAction.CREATE) {
                    Text("标题：${proposal.patch.title ?: "-"}", fontWeight = FontWeight.Bold)
                    Text("细节：${proposal.patch.detailAppend ?: "无"}", fontSize = 13.sp)
                    Text("地点：${proposal.patch.placeKeyword ?: "未指定"}", fontSize = 13.sp)
                    Text(
                        text = "截止/开始：${date(proposal.patch.deadlineMillis)}" +
                            if (proposal.timeUncertain) "（时间待核对）" else "",
                        fontSize = 13.sp,
                        color = if (proposal.timeUncertain) BrandAmber else Color(0xFF0F172A)
                    )
                    AlarmPickerControlRow(
                        remindAtMillis = chosenRemindAtMillis,
                        formatTime = formatTime,
                        onOpenPicker = { showAlarmPicker = true },
                        onClear = {
                            explicitReminder = null
                            hasExplicitChoice = true
                        }
                    )
                } else {
                    Text(proposal.reviewSummary, fontSize = 13.sp, color = Color(0xFF334155))
                    if (proposal.action == ProposalAction.CANCEL) {
                        proposal.targetTask?.let { task ->
                            Text("将取消「${task.title}」· ${date(task.deadlineMillis)} · ${task.placeKeyword ?: "未设地点"}",
                                color = BrandRed, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (proposal.canChooseDeadline && proposal.patch.deadlineMillis != null) {
                        Text("待核对时间：${date(proposal.patch.deadlineMillis)}", color = BrandAmber)
                    }
                    var manualLink by remember(proposal) { mutableStateOf(false) }
                    if (proposal.pendingAction != null) {
                        TextButton(onClick = { manualLink = !manualLink }) {
                            Text(if (manualLink) "收起未完成清单" else "手动关联已有事项")
                        }
                        if (manualLink && active.isEmpty()) Text("当前没有未完成事项，可忽略此消息")
                    }
                    val candidates = proposal.candidates.filter { candidate -> active.any { it.id == candidate.id } }
                    (if (manualLink) active else candidates).forEach { task ->
                        TextButton(enabled = !saving, onClick = { onSelect(task) }) {
                            Text("${task.title} · ${task.placeKeyword.orEmpty()} · ${date(task.deadlineMillis)} · ${task.detail.take(40)}")
                        }
                    }
                    if (proposal.canCreateDelivery) {
                        TextButton(enabled = !saving, onClick = onCreateDelivery) { Text("作为新快递建卡") }
                    }
                }
                if (placeChoices.size > 1) {
                    Text("有多个同名地点，请选择具体地点。", color = BrandAmber)
                    placeChoices.forEach { place ->
                        FilterChip(selected = validPlaceId == place.id, enabled = !saving,
                            onClick = { selectedPlaceId = place.id }, label = { Text(placeChoiceLabel(place, placeChoices)) })
                    }
                }
                if (proposal.patch.deadlineMillis?.let { it <= System.currentTimeMillis() } == true) {
                    Text("解析出的时间已过，请核对后再确认。", color = BrandRed)
                } else if (proposal.action == ProposalAction.UPDATE && proposal.timeUncertain) {
                    Text("时间不确定，请对照原文核对。", color = BrandAmber)
                }

                HorizontalDivider()
                if (proposal.action == ProposalAction.CREATE && proposal.sourceTimestampMillis == null) {
                    Text("消息发送时间未知，请核对原文中的日期和时间。", fontSize = 11.sp, color = BrandAmber)
                }
                Text("来源：${proposal.sourceApp} · 引擎：${proposal.routeLayer}", fontSize = 11.sp, color = Color.Gray)
                val notificationBody = proposal.notificationBody
                if (proposal.sourceType == SourceType.NOTIFICATION) {
                    Text(if (notificationBody.isNullOrBlank()) "脱敏原文证据" else "通知正文", fontSize = 12.sp)
                    key(proposal.operationId) {
                        ExpandableNotificationBody(notificationBody?.takeIf(String::isNotBlank) ?: proposal.evidenceQuote)
                    }
                } else {
                    Text("原文证据：「${proposal.evidenceQuote}」", fontSize = 12.sp, color = Color(0xFF334155))
                }
                if (proposal.maskedPreview.isNotBlank()) {
                    key(proposal.operationId) {
                        var showPreview by remember(proposal.maskedPreview) { mutableStateOf(false) }
                        TextButton(onClick = { showPreview = !showPreview }) {
                            Text(if (showPreview) "收起隐私脱敏预览" else "查看隐私脱敏预览")
                            RotatingChevron(showPreview)
                        }
                        if (showPreview) Text(proposal.maskedPreview, fontSize = 12.sp, color = BrandBlue)
                    }
                }
            }
        },
        confirmButton = {
            Button(enabled = !saving && (placeChoices.size <= 1 || validPlaceId != null), onClick = {
                if (proposal.canChooseDeadline) showDeadlinePicker = true
                else onConfirm(chosenRemindAtMillis, hasExplicitChoice, validPlaceId)
            }) {
                Text(
                    if (saving) "正在保存…" else when (proposal.action) {
                        ProposalAction.UPDATE -> if (chosenRemindAtMillis != null) "确认更新并重挂闹钟" else "确认更新"
                        ProposalAction.CANCEL -> "确认取消并撤销提醒"
                        ProposalAction.NEEDS_REVIEW -> if (proposal.canChooseDeadline) "选择日期和时间" else "暂不修改"
                        ProposalAction.DUPLICATE -> "知道了，保留原事项"
                        ProposalAction.STALE_SOURCE -> "知道了（保留新安排）"
                        else -> if (chosenRemindAtMillis != null) "确认写入并设闹钟" else "确认写入清单"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("忽略此条") }
        }
    )

    if (showAlarmPicker) {
        DateTimeWheelPickerDialog(
            initialMillis = chosenRemindAtMillis,
            onDismiss = { showAlarmPicker = false },
            onConfirm = { millis ->
                explicitReminder = millis
                hasExplicitChoice = true
                showAlarmPicker = false
            }
        )
    }
    if (showDeadlinePicker) {
        DateTimeWheelPickerDialog(
            initialMillis = proposal.patch.deadlineMillis ?: proposal.targetTask?.deadlineMillis,
            title = "选择事项日期和时间",
            allowPast = true,
            onDismiss = { showDeadlinePicker = false },
            onConfirm = {
                showDeadlinePicker = false
                onSelectDeadline(it)
            }
        )
    }
}

@Composable
private fun BadgePill(text: String, bg: Color, fg: Color) {
    Surface(color = bg, shape = RoundedCornerShape(99.dp)) {
        Text(
            text = text,
            color = fg,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun PermissionRow(
    title: String, granted: Boolean,
    status: String = if (granted) "已授权 ✓" else "未授权，请前往开启",
    onAction: (() -> Unit)?
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(
                text = status,
                fontSize = 11.sp,
                color = if (granted) BrandGreen else BrandAmber
            )
        }
        if (onAction != null) TextButton(onClick = onAction) {
            Text(if (granted) "去管理" else "去开启")
        }
    }
}

private fun Context.openSystemSettings(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, "当前设备无法打开此页面，请从系统设置进入。", Toast.LENGTH_SHORT).show()
    } catch (_: SecurityException) {
        Toast.makeText(this, "当前设备限制打开此页面，请从系统设置进入。", Toast.LENGTH_SHORT).show()
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(label, fontSize = 13.sp, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
