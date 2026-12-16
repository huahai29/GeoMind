package com.geomind.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.service.NotificationCloudSettings
import com.geomind.app.service.TaskReminderScheduler
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandRed
import com.geomind.app.ui.theme.SurfaceBg
import com.geomind.app.viewmodel.AppViewModel
import com.geomind.app.viewmodel.TaskViewModel
import com.geomind.app.viewmodel.ImportViewModel
import com.geomind.app.viewmodel.ProposalViewModel
import com.geomind.app.viewmodel.PrivacyViewModel
import com.geomind.app.viewmodel.RouteViewModel
import com.geomind.app.viewmodel.PlaceViewModel
import java.util.UUID
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GeoMindApp(
    appVm: AppViewModel,
    taskVm: TaskViewModel,
    importVm: ImportViewModel,
    proposalVm: ProposalViewModel,
    privacyVm: PrivacyViewModel,
    routeVm: RouteViewModel,
    placeVm: PlaceViewModel,
    lockEnabled: Boolean, onChangeLock: (Boolean) -> Unit) {
    val tasks by appVm.session.tasks.collectAsState()
    val places by appVm.session.places.collectAsState()
    val revisions by taskVm.recentRevisions.collectAsState()
    val logs by privacyVm.captureLogs.collectAsState()
    val proposals by proposalVm.pendingProposals.collectAsState()
    val isConfirming by proposalVm.isConfirming.collectAsState()
    val selectedTaskIds by routeVm.selectedTaskIds.collectAsState()
    val selectedDestId by routeVm.selectedDestinationId.collectAsState()
    val routePlan by routeVm.routePlan.collectAsState()
    val privacyState by privacyVm.privacyState.collectAsState()
    val whitelistConfig by privacyVm.whitelistConfig.collectAsState()
    val incompleteNotifications by privacyVm.incompleteNotifications.collectAsState()
    val notificationMetrics by privacyVm.notificationMetrics.collectAsState()
    val notificationRelay by privacyVm.notificationRelay.collectAsState()
    val toastMsg by appVm.toastMessage.collectAsState()
    val isParsing by importVm.isParsing.collectAsState()
    val isOcrImportActive by importVm.isOcrImportActive.collectAsState()
    val parsingStatusText by importVm.parsingStatusText.collectAsState()
    val isRefreshingRoute by routeVm.isRefreshingRoute.collectAsState()
    val routeNotice by routeVm.routeNotice.collectAsState()
    val amapStatus by routeVm.amapStatus.collectAsState()
    val isLocating by routeVm.isLocating.collectAsState()
    val currentLocation by routeVm.currentLocation.collectAsState()

    var currentTab by remember { mutableIntStateOf(0) }
    var showAddDialog by taskVm.addDialogOpen
    var openPasteTab by rememberSaveable { mutableStateOf(false) }
    val savingManual by taskVm.savingManual.collectAsState()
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
        taskVm.observeEditTarget(id).collect { latest ->
            if (editingTaskId == id) {
                if (latest == null) {
                    closeEdit()
                    taskVm.shareEditTargetDeleted()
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
    var askImportConsent by remember(notificationRelay) {
        mutableStateOf(notificationRelay != null && NotificationCloudSettings.importConsent(appContext) == null)
    }
    if (askImportConsent) {
        fun decide(allowed: Boolean) {
            NotificationCloudSettings.setImportConsent(appContext, allowed)
            askImportConsent = false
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
                importVm.rescheduleAllRemindersNow()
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
            routeVm.refreshCurrentGpsLocation()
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
            routeVm.refreshCurrentGpsLocation()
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
            routeVm.refreshWalkingRoadNetwork(silent = true)
        }
    }

    // 兼容全机型及无 Google Play 服务的安卓模拟器：优先通用 GetMultipleContents，兜底 OpenMultipleDocuments
    val openDocumentsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            importVm.analyzeScreenshotUris(uris, "相册截屏OCR")
        }
    }
    val screenshotPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris ->
        if (uris.isNotEmpty()) {
            importVm.analyzeScreenshotUris(uris, "相册截屏OCR")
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
            appVm.consumeToast()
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
                        TextButton(onClick = importVm::cancelScreenshotImport) { Text("取消识字") }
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
                    revisions = revisions,
                    incompleteNotifications = incompleteNotifications,
                    formatTime = appVm::formatTime,
                    onToggleComplete = { task ->
                        if (!task.isCompleted) {
                            // 未完成 -> 弹出防误触二次确认
                            confirmCompleteTask = task
                        } else {
                            // 已完成 -> 直接允许恢复为未完成
                            taskVm.toggleTaskCompleted(task)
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
                    onDismissIncomplete = privacyVm::dismissIncompleteNotification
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
                    onRevokeAmap = { routeVm.setAmapConsent(false) },
                    onToggleSelectTask = routeVm::toggleSelectTaskForRoute,
                    onSelectDestination = routeVm::selectDestination,
                    onLocateMe = requestLocateMe,
                    onRefreshRoadNet = { routeVm.refreshWalkingRoadNetwork(silent = false) },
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
                    onSimulateArrive = routeVm::simulateArriveAtPlace,
                    onLoadCampusDemo = taskVm::loadCampusDemo
                )

                else -> PrivacyCenterScreen(
                    lockEnabled = lockEnabled,
                    onChangeLock = onChangeLock,
                    whitelistConfig = whitelistConfig,
                    notificationMetrics = notificationMetrics,
                    notificationRelay = notificationRelay,
                    onEnableRelay = privacyVm::enableNotificationRelay,
                    onConfigureRelay = privacyVm::configureNotificationRelay,
                    onDisableRelay = privacyVm::disableNotificationRelay,
                    logs = logs,
                    traces = privacyVm.reminderTraces.collectAsState(initial = emptyList()).value,
                    tasks = tasks,
                    onClearAudit = privacyVm::clearAudit,
                    onClearTraces = privacyVm::clearReminderTraces,
                    onRemoved = { appId, entry ->
                        coroutineScope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            val undo = kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                                snackbarHostState.showSnackbar("已移出「" + entry.name + "」", "撤销",
                                    duration = SnackbarDuration.Indefinite)
                            }
                            if (undo == SnackbarResult.ActionPerformed) privacyVm.updateWhitelistConfig { current ->
                                if (current.allApps().none { it.id == appId }) current
                                else current.withAppConversations(appId, current.conversationsForApp(appId) + entry)
                            }
                        }
                    },
                    onUpdateWhitelist = privacyVm::updateWhitelistConfig,
                    onClearMetrics = privacyVm::clearNotificationMetrics,
                    onRescheduleReminders = importVm::rescheduleAllRemindersNow,
                    onClearAll = privacyVm::clearAllLocalData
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
                    routeVm.setAmapConsent(true)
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
                    placeVm.deleteSavedPlace(place)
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
                    placeVm.updateSavedPlaceCoordinates(savedPlace, lat, lng)
                    closePicker()
                } else {
                    savingPlace = true
                    placeVm.savePickedPlaceAndBindTask(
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
            formatTime = appVm::formatTime,
            onDismiss = { showAddDialog = false },
            onAddManual = { title, detail, cat, placeId, customPlace, hours, remindMillis ->
                taskVm.addManualTask(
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
                importVm.analyzeIncomingText(text, source, ts)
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
            formatTime = appVm::formatTime,
            onDismiss = closeEdit,
            onSave = { title, detail, placeKw, explicitPlaceId, newRemindAtMillis ->
                savingEdit = true
                taskVm.editTask(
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
            formatTime = appVm::formatTime,
            onSelect = { proposalVm.selectCandidate(currentProposal, it) },
            onSelectDeadline = { proposalVm.selectProposalDeadline(currentProposal, it) },
            onCreateDelivery = { proposalVm.createDeliveryFromProposal(currentProposal) },
            onConfirm = { chosenRemindMillis, hasExplicitChoice, selectedPlaceId ->
                proposalVm.confirmProposal(
                    proposal = currentProposal,
                    chosenRemindAtMillis = chosenRemindMillis,
                    hasExplicitRemindChoice = hasExplicitChoice,
                    selectedPlaceId = selectedPlaceId,
                    onSaved = requestReminderPermission
                )
            },
            onDismiss = { proposalVm.dismissProposal(currentProposal) }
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
                        taskVm.toggleTaskCompleted(target) { completed ->
                            coroutineScope.launch {
                                val result = snackbarHostState.showSnackbar(
                                    message = "已移入「已解决」文件夹",
                                    actionLabel = "撤销",
                                    duration = SnackbarDuration.Short
                                )
                                if (result == SnackbarResult.ActionPerformed) {
                                    taskVm.toggleTaskCompleted(completed)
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
                        taskVm.deleteTask(target)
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
