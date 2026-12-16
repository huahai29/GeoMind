package com.geomind.app.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.viewmodel.AppViewModel
import com.geomind.app.viewmodel.PlaceViewModel
import com.geomind.app.viewmodel.RouteViewModel
import java.util.UUID
import kotlinx.coroutines.launch

internal class PlaceDialogs(
    showAmapConsentState: MutableState<Boolean>
) {
    var showPlacePickerDialog by mutableStateOf(false)
    var showAmapConsent by showAmapConsentState
    var placePickerTargetTask by mutableStateOf<TaskEntity?>(null)
    var placeToCorrect by mutableStateOf<PlaceEntity?>(null)
    var creatingDestination by mutableStateOf(false)
    var managingPlaces by mutableStateOf(false)
    var placeToDelete by mutableStateOf<PlaceEntity?>(null)
}

@Composable
internal fun PlaceDialogs.Render(
    appVm: AppViewModel,
    routeVm: RouteViewModel,
    placeVm: PlaceViewModel,
    snackbarHostState: SnackbarHostState
) {
    val tasks by appVm.session.tasks.collectAsState()
    val places by appVm.session.places.collectAsState()
    val amapStatus by routeVm.amapStatus.collectAsState()
    val currentLocation by routeVm.currentLocation.collectAsState()
    val coroutineScope = rememberCoroutineScope()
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
}
