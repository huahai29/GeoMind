package com.geomind.app.ui

import android.graphics.Color as AndroidColor
import android.os.Bundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapView
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.LatLngBounds
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.PolylineOptions
import com.geomind.app.BuildConfig
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.RouteDistanceSource
import com.geomind.app.engine.RoutePlanResult
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandAmberSoft
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandGreen
import com.geomind.app.ui.theme.BrandGreenSoft
import java.util.Locale

/**
 * Phase 3A 高德单校区主动顺路底图卡片：
 * - 完整绑定 Compose Lifecycle，防止切后台黑屏或内存泄漏；
 * - 绘制起点、顺序待办点（1..N）、下一站终点及步行路线（真实步行路网用实线蓝，离线降级估算用虚线橙）。
 */
@Composable
fun AmapRouteMapCard(
    routePlan: RoutePlanResult,
    isRefreshingRoadNet: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    if (BuildConfig.AMAP_API_KEY.isBlank()) {
        Card(
            modifier = modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(containerColor = BrandAmberSoft),
            shape = RoundedCornerShape(16.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("高德底图未配置 Key（当前使用纯离线估算）", fontWeight = FontWeight.Bold, color = BrandAmber, fontSize = 13.sp)
                Text("请在本地 secrets.properties 中配置 AMAP_API_KEY 后重新编译。", fontSize = 12.sp, color = Color(0xFF78350F))
            }
        }
        return
    }

    val mapView = remember {
        MapView(context).apply {
            onCreate(Bundle())
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { mapView.onDestroy() }
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(240.dp)
                .clip(RoundedCornerShape(18.dp))
        ) {
            AndroidView(
                factory = {
                    mapView.apply {
                        map.uiSettings.apply {
                            isZoomControlsEnabled = true
                            isCompassEnabled = true
                            isScaleControlsEnabled = true
                        }
                    }
                },
                update = { mv ->
                    renderRouteOnMap(mv.map, routePlan)
                },
                modifier = Modifier.fillMaxSize()
            )

            // 右上角诚实来源徽标：高德步行路网 vs 离线直线估算
            val isRoadNet = routePlan.distanceSource == RouteDistanceSource.AMAP_WALK_ROADNET
            Surface(
                color = if (isRoadNet) BrandGreenSoft.copy(alpha = 0.94f) else BrandAmberSoft.copy(alpha = 0.94f),
                shape = RoundedCornerShape(99.dp),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
            ) {
                Text(
                    text = when {
                        isRefreshingRoadNet -> "高德步行路网计算中..."
                        isRoadNet -> "✓ 高德步行路网"
                        else -> "⚠ 离线直线估算"
                    },
                    color = if (isRoadNet) BrandGreen else BrandAmber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }
}

private fun renderRouteOnMap(aMap: AMap, routePlan: RoutePlanResult) {
    aMap.clear()

    val boundsBuilder = LatLngBounds.Builder()
    var pointCount = 0

    // 1. 起点
    val startLatLng = LatLng(routePlan.startPoint.latitude, routePlan.startPoint.longitude)
    aMap.addMarker(
        MarkerOptions()
            .position(startLatLng)
            .title("起点：${routePlan.startPoint.name}")
            .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE))
    )
    boundsBuilder.include(startLatLng)
    pointCount++

    // 2. 推荐顺路待办点（1..N）
    routePlan.stops.forEachIndexed { idx, stop ->
        val pos = LatLng(stop.place.latitude, stop.place.longitude)
        aMap.addMarker(
            MarkerOptions()
                .position(pos)
                .title("${idx + 1}. ${stop.place.name}")
                .snippet("${stop.task.title} · 步行约 ${stop.legWalkMinutes} 分钟")
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_ORANGE))
        )
        boundsBuilder.include(pos)
        pointCount++
    }

    // 3. 下一站终点
    routePlan.destination?.let { dest ->
        val destLatLng = LatLng(dest.latitude, dest.longitude)
        aMap.addMarker(
            MarkerOptions()
                .position(destLatLng)
                .title("下一站终点：${dest.name}")
                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_GREEN))
        )
        boundsBuilder.include(destLatLng)
        pointCount++
    }

    // 4. 绘制步行轨迹（真实路网用蓝色实线；无路网估算用琥珀虚线）
    val polyPoints = routePlan.routePolyline.map { LatLng(it.latitude, it.longitude) }
    if (polyPoints.size >= 2) {
        val isRoadNet = routePlan.distanceSource == RouteDistanceSource.AMAP_WALK_ROADNET
        aMap.addPolyline(
            PolylineOptions()
                .addAll(polyPoints)
                .width(if (isRoadNet) 14f else 10f)
                .color(if (isRoadNet) AndroidColor.parseColor("#2563EB") else AndroidColor.parseColor("#D97706"))
                .setDottedLine(!isRoadNet)
        )
        polyPoints.forEach { boundsBuilder.include(it) }
    }

    // 5. 自动缩放视野覆盖整条校园路线
    runCatching {
        if (pointCount >= 2) {
            aMap.moveCamera(CameraUpdateFactory.newLatLngBounds(boundsBuilder.build(), 90))
        } else {
            aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(startLatLng, 16.5f))
        }
    }
}

/**
 * 校园高德地图一键选点建档弹窗（点击「新地点待选点」或「新增校园地点」唤起）
 */
@Composable
fun AmapPlacePickerDialog(
    initialPlaceName: String,
    initialCenter: GeoPoint,
    onDismiss: () -> Unit,
    onConfirm: (name: String, lat: Double, lng: Double, closeHour: Int?, isCommonDestination: Boolean) -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var placeName by remember(initialPlaceName) { mutableStateOf(initialPlaceName) }
    var closeHourText by remember { mutableStateOf("22") }
    var isCommonDest by remember { mutableStateOf(false) }
    var pickedLatLng by remember(initialCenter) {
        mutableStateOf(LatLng(initialCenter.latitude, initialCenter.longitude))
    }

    val mapView = remember {
        MapView(context).apply { onCreate(Bundle()) }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_DESTROY -> mapView.onDestroy()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            runCatching { mapView.onDestroy() }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "地图选点建档（点地图落针）",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(200.dp)
                        .clip(RoundedCornerShape(12.dp))
                ) {
                    AndroidView(
                        factory = {
                            mapView.apply {
                                val aMap = map
                                aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(pickedLatLng, 16.5f))
                                aMap.setOnMapClickListener { latLng ->
                                    pickedLatLng = latLng
                                }
                            }
                        },
                        update = { mv ->
                            val aMap = mv.map
                            aMap.clear()
                            aMap.addMarker(
                                MarkerOptions()
                                    .position(pickedLatLng)
                                    .title(placeName.ifBlank { "已选位置" })
                                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
                            )
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                }

                Text(
                    text = String.format(
                        Locale.US,
                        "已选坐标(GCJ-02)：%.5f, %.5f（点击地图可微调）",
                        pickedLatLng.latitude,
                        pickedLatLng.longitude
                    ),
                    fontSize = 11.sp,
                    color = BrandBlue
                )

                OutlinedTextField(
                    value = placeName,
                    onValueChange = { placeName = it },
                    label = { Text("校园地点名称（如 新建创新楼502）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = closeHourText,
                    onValueChange = { closeHourText = it },
                    label = { Text("闭馆/关门小时（0-23，留空不限）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("设为常用「下一站」快捷终点", fontSize = 12.sp)
                    Switch(checked = isCommonDest, onCheckedChange = { isCommonDest = it })
                }
            }
        },
        confirmButton = {
            Button(
                enabled = placeName.isNotBlank(),
                onClick = {
                    val closeH = closeHourText.toIntOrNull()?.takeIf { it in 0..23 }
                    onConfirm(
                        placeName.trim(),
                        pickedLatLng.latitude,
                        pickedLatLng.longitude,
                        closeH,
                        isCommonDest
                    )
                }
            ) {
                Text("保存坐标并重算路线")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
