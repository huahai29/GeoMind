package com.geomind.app.ui

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.geomind.app.engine.HomeOpportunity
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.geomind.app.viewmodel.AppViewModel
import com.geomind.app.viewmodel.ImportViewModel
import com.geomind.app.viewmodel.PlaceViewModel
import com.geomind.app.viewmodel.PasteIntentExperimentViewModel
import com.geomind.app.viewmodel.PrivacyViewModel
import com.geomind.app.viewmodel.ProposalViewModel
import com.geomind.app.viewmodel.RouteViewModel
import com.geomind.app.viewmodel.TaskViewModel
import kotlinx.coroutines.launch
import com.geomind.app.service.NotificationCaptureStore

@Composable
internal fun GeoMindApp(
    appVm: AppViewModel,
    taskVm: TaskViewModel,
    importVm: ImportViewModel,
    proposalVm: ProposalViewModel,
    privacyVm: PrivacyViewModel,
    routeVm: RouteViewModel,
    placeVm: PlaceViewModel,
    pasteExperimentVm: PasteIntentExperimentViewModel,
    lockEnabled: Boolean, onChangeLock: (Boolean) -> Unit) {
    val tasks by appVm.tasks.collectAsState()
    val places by appVm.places.collectAsState()
    val toastMsg by appVm.toastMessage.collectAsState()
    val amapStatus by routeVm.amapStatus.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val undoScope = rememberCoroutineScope()
    val showAddDialogState = taskVm.addDialogOpen
    val openPasteTabState = rememberSaveable { mutableStateOf(false) }
    val editingTaskIdState = rememberSaveable { mutableStateOf<Long?>(null) }
    val taskDialogs = remember { TaskDialogs(showAddDialogState, openPasteTabState, editingTaskIdState) }
    val showAmapConsentState = rememberSaveable { mutableStateOf(false) }
    val placeDialogs = remember { PlaceDialogs(showAmapConsentState) }

    val controller = rememberNavController()
    val entry by controller.currentBackStackEntryAsState()
    val currentTab = Destination.entries.firstOrNull { it.name == entry?.destination?.route } ?: Destination.TASKS
    val routeMapHost = rememberRouteMapHost(amapStatus, currentTab == Destination.ROUTE && !placeDialogs.showPlacePickerDialog)
    LaunchedEffect(currentTab) {
        if (currentTab == Destination.ROUTE) {
            routeVm.refreshWalkingRoadNetwork(silent = true)
        }
    }

    val requestReminderPermission = rememberReminderPermission(importVm, privacyVm, snackbarHostState)
    val requestLocateMe = rememberLocationRequest(routeVm, snackbarHostState)
    val launchScreenshotPicker = rememberScreenshotPicker(importVm, snackbarHostState)
    LaunchedEffect(toastMsg) {
        toastMsg?.let {
            snackbarHostState.showSnackbar(it)
            appVm.consumeToast()
        }
    }

    GeoMindNavHost(
        controller, currentTab, importVm, taskDialogs, snackbarHostState,
        tasks = {
            val revisions by taskVm.recentRevisions.collectAsState()
            val incompleteNotifications by privacyVm.incompleteNotifications.collectAsState()
            val lifecycle = LocalLifecycleOwner.current.lifecycle
            val opportunity = remember(routeVm) { mutableStateOf<HomeOpportunity?>(null) }
            LaunchedEffect(lifecycle, routeVm) {
                lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    try {
                        routeVm.homeOpportunity.collect { opportunity.value = it }
                    } finally {
                        opportunity.value = null
                    }
                }
            }
            TaskListScreen(
                opportunity = opportunity.value,
                onPreparation = routeVm::selectPreparation,
                tasks = tasks,
                pendingReminderIds = taskVm.pendingReminderIds.collectAsState().value,
                revisions = revisions,
                incompleteNotifications = incompleteNotifications,
                formatTime = appVm::formatTime,
                onToggleComplete = { task ->
                    if (!task.isCompleted) {
                        // 未完成 -> 弹出防误触二次确认
                        taskDialogs.confirmCompleteTask = task
                    } else {
                        // 已完成 -> 直接允许恢复为未完成
                        taskVm.toggleTaskCompleted(task)
                    }
                },
                onEdit = { task ->
                    taskDialogs.editingTaskId = task.id
                    taskDialogs.editingTask = task
                },
                onDelete = { taskDialogs.confirmDeleteTask = it },
                onOpenImport = {
                    taskDialogs.openPasteTab = true
                    taskDialogs.showAddDialog = true
                },
                onPickScreenshots = launchScreenshotPicker,
                onDismissIncomplete = privacyVm::dismissIncompleteNotification
            )
        },
        route = {
            val selectedTaskIds by routeVm.selectedTaskIds.collectAsState()
            val destination by routeVm.routeDestination.collectAsState()
            val routePlan by routeVm.routePlan.collectAsState()
            val isRefreshingRoute by routeVm.isRefreshingRoute.collectAsState()
            val routeNotice by routeVm.routeNotice.collectAsState()
            val isLocating by routeVm.isLocating.collectAsState()
            val currentLocation by routeVm.currentLocation.collectAsState()
            GeoRouteScreen(
                boundTasks = tasks.filter { !it.isCompleted && it.placeId != null },
                unboundPlaceTasks = tasks.filter { !it.isCompleted && it.placeId == null && !it.placeKeyword.isNullOrBlank() },
                places = places,
                selectedTaskIds = selectedTaskIds,
                selectedDestId = destination?.placeId,
                destinationTaskId = destination?.taskId,
                onSelectDestinationTask = routeVm::selectDestinationTask,
                routePlan = routePlan,
                currentLocation = currentLocation,
                routeMapHost = routeMapHost,
                isRefreshingRoute = isRefreshingRoute,
                routeNotice = routeNotice,
                isLocating = isLocating,
                showNativeMap = !placeDialogs.showPlacePickerDialog,
                amapStatus = amapStatus,
                onEnableAmap = { placeDialogs.showAmapConsent = true },
                onRevokeAmap = { routeVm.setAmapConsent(false) },
                onToggleSelectTask = routeVm::toggleSelectTaskForRoute,
                onSelectDestination = routeVm::selectDestination,
                onLocateMe = requestLocateMe,
                onRefreshRoadNet = { routeVm.refreshWalkingRoadNetwork(silent = false) },
                onPickPlaceForTask = { task ->
                    placeDialogs.placePickerTargetTask = task
                    placeDialogs.showPlacePickerDialog = true
                },
                onAddNewCampusPlace = {
                    placeDialogs.placePickerTargetTask = null
                    placeDialogs.showPlacePickerDialog = true
                },
                onAddDestination = {
                    placeDialogs.creatingDestination = true
                    placeDialogs.showPlacePickerDialog = true
                },
                onManagePlaces = { placeDialogs.managingPlaces = true },
                onSimulateArrive = routeVm::simulateArriveAtPlace,
                onLoadCampusDemo = taskVm::loadCampusDemo
            )
        },
        privacy = {
            val logs by privacyVm.captureLogs.collectAsState()
            val whitelistConfig by privacyVm.whitelistConfig.collectAsState()
            val notificationMetrics by privacyVm.notificationMetrics.collectAsState()
            val notificationRelay by privacyVm.notificationRelay.collectAsState()
            PrivacyCenterScreen(
                onManualImport = {
                    taskDialogs.openPasteTab = true
                    taskDialogs.showAddDialog = true
                },
                diagnostics = privacyVm.diagnostics,
                flowDiagnostics = privacyVm.flowDiagnostics,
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
                    val removedAt = NotificationCaptureStore.generation
                    undoScope.launch {
                        snackbarHostState.currentSnackbarData?.dismiss()
                        val undo = kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                            snackbarHostState.showSnackbar("已移出「" + entry.name + "」", "撤销",
                                duration = SnackbarDuration.Indefinite)
                        }
                        if (undo == SnackbarResult.ActionPerformed) privacyVm.updateWhitelistConfig { current ->
                            current.restoreRemoval(appId, entry, removedAt, NotificationCaptureStore.generation)
                        }
                    }
                },
                onUpdateWhitelist = privacyVm::updateWhitelistConfig,
                onClearMetrics = privacyVm::clearNotificationMetrics,
                onRescheduleReminders = importVm::rescheduleAllRemindersNow,
                onClearAll = {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    privacyVm.clearAllLocalData()
                }
            )
        }
    )
    placeDialogs.Render(appVm, routeVm, placeVm, snackbarHostState)
    taskDialogs.Render(appVm, taskVm, importVm, proposalVm, pasteExperimentVm, snackbarHostState,
        requestReminderPermission, launchScreenshotPicker)
}
