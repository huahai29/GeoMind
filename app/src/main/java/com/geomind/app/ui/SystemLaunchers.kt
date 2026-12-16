package com.geomind.app.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.geomind.app.service.NotificationCloudSettings
import com.geomind.app.service.TaskReminderScheduler
import com.geomind.app.viewmodel.ImportViewModel
import com.geomind.app.viewmodel.PrivacyViewModel
import com.geomind.app.viewmodel.RouteViewModel
import kotlinx.coroutines.launch

@Composable
internal fun rememberReminderPermission(importVm: ImportViewModel, privacyVm: PrivacyViewModel, snackbarHostState: SnackbarHostState): (Long?) -> Unit {
    val notificationRelay by privacyVm.notificationRelay.collectAsState()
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

    return requestReminderPermission
}

@Composable
internal fun rememberLocationRequest(routeVm: RouteViewModel, snackbarHostState: SnackbarHostState): () -> Unit {
    val coroutineScope = rememberCoroutineScope()
    val appContext = LocalContext.current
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

    return requestLocateMe
}

@Composable
internal fun rememberScreenshotPicker(importVm: ImportViewModel, snackbarHostState: SnackbarHostState): () -> Unit {
    val coroutineScope = rememberCoroutineScope()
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

    return launchScreenshotPicker
}
