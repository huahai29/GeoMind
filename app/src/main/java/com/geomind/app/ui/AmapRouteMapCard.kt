package com.geomind.app.ui

import android.graphics.Color as AndroidColor
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.MapsInitializer
import com.amap.api.maps.TextureMapView
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.LatLngBounds
import com.amap.api.maps.model.Marker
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
import kotlin.math.cos

@Composable
private fun rememberAmapView(onFailure: () -> Unit): TextureMapView? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var view by remember(context, lifecycle) { mutableStateOf<TextureMapView?>(null) }

    DisposableEffect(context, lifecycle) {
        fun reportFailure(error: Throwable) {
            Log.w("GeoMindMap", "AMap view unavailable", error)
            onFailure()
        }

        var mapView: TextureMapView? = null
        var resumed = false

        fun resumeIfAttached() {
            val current = mapView ?: return
            if (!resumed && current.isAttachedToWindow && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                runCatching { current.onResume() }
                    .onSuccess { resumed = true }
                    .onFailure(::reportFailure)
            }
        }

        fun pause() {
            if (resumed) {
                resumed = false
                runCatching { mapView?.onPause() }.onFailure(::reportFailure)
            }
        }

        val attachListener = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) = resumeIfAttached()
            override fun onViewDetachedFromWindow(view: View) = pause()
        }

        fun release() {
            pause()
            val current = mapView
            mapView = null
            current?.removeOnAttachStateChangeListener(attachListener)
            runCatching { current?.onDestroy() }
                .onFailure { Log.w("GeoMindMap", "Could not release AMap view", it) }
        }

        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumeIfAttached()
                Lifecycle.Event.ON_PAUSE -> pause()
                Lifecycle.Event.ON_DESTROY -> release()
                else -> Unit
            }
        }

        runCatching {
            check(lifecycle.currentState != Lifecycle.State.DESTROYED)
            check(Build.SUPPORTED_ABIS.any { it == "arm64-v8a" || it == "armeabi-v7a" }) {
                "AMap has no renderer for this device ABI"
            }
            MapsInitializer.updatePrivacyShow(context, true, true)
            MapsInitializer.updatePrivacyAgree(context, true)
            val current = TextureMapView(context)
            mapView = current
            current.onCreate(Bundle())
            current.addOnAttachStateChangeListener(attachListener)
            view = current
            lifecycle.addObserver(observer)
        }.onFailure(::reportFailure)

        onDispose {
            lifecycle.removeObserver(observer)
            release()
        }
    }

    return view
}

/**
 * Phase 3A 高德单校区主动顺路底图卡片：
 * - 使用 TextureMapView 替代 GLSurfaceView 形式的 MapView，适配 LazyColumn 与圆角裁切；
 * - 设备架构不支持或地图 SDK 调用失败时，展示 Compose 校园路线示意图。
 */
@Composable
fun AmapRouteMapCard(
    routePlan: RoutePlanResult,
    isRefreshingRoadNet: Boolean,
    showNativeMap: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    if (BuildConfig.AMAP_API_KEY.isBlank()) {
        FallbackCampusTopologyCard(
            routePlan = routePlan,
            bannerTitle = "高德底图未配置 Key（当前使用纯离线估算）",
            bannerSubtitle = "请在本地 secrets.properties 中配置 AMAP_API_KEY 后重新编译。",
            modifier = modifier
        )
        return
    }

    var mapFailed by remember(context) { mutableStateOf(false) }
    var satellite by rememberSaveable { mutableStateOf(false) }
    val mapView = if (mapFailed || !showNativeMap) null else rememberAmapView { mapFailed = true }

    if (mapView == null) {
        FallbackCampusTopologyCard(
            routePlan = routePlan,
            bannerTitle = "校园路线示意图",
            bannerSubtitle = when {
                mapFailed -> "高德底图无法加载，仍可查看路线与地点。"
                !showNativeMap -> "正在选点，关闭选点后恢复地图。"
                else -> "正在加载高德底图。"
            },
            modifier = modifier
        )
        return
    }

    LaunchedEffect(mapView, satellite) {
        runCatching {
            mapView.map?.mapType = if (satellite) AMap.MAP_TYPE_SATELLITE else AMap.MAP_TYPE_NORMAL
        }.onFailure { Log.w("GeoMindMap", "Could not switch map layer", it) }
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
                .height(310.dp)
                .clip(RoundedCornerShape(18.dp))
        ) {
            AndroidView(
                factory = {
                    mapView.apply {
                        try {
                            val aMap = checkNotNull(map)
                            aMap.showBuildings(true)
                            aMap.showMapText(true)
                            aMap.uiSettings.apply {
                                isZoomControlsEnabled = true
                                isCompassEnabled = true
                                isScaleControlsEnabled = true
                            }
                        } catch (t: Throwable) {
                            Log.w("GeoMindMap", "Could not configure route map", t)
                            mapFailed = true
                        }
                    }
                },
                update = { mv ->
                    mv.doOnLayout {
                        if (it.isAttachedToWindow) {
                            runCatching { renderRouteOnMap(checkNotNull(mv.map), routePlan, it.width, it.height) }
                                .onFailure { error ->
                                    Log.w("GeoMindMap", "Could not render route map", error)
                                    mapFailed = true
                                }
                        }
                    }
                },
                modifier = Modifier.fillMaxSize()
            )

            Surface(
                color = Color.White.copy(alpha = 0.94f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
            ) {
                TextButton(onClick = { satellite = !satellite }) {
                    Text(if (satellite) "切换街道图" else "切换卫星图", fontSize = 12.sp)
                }
            }

            // 右上角诚实来源徽标：高德步行路网 vs 离线直线估算
            val isRoadNet = routePlan.distanceSource == RouteDistanceSource.AMAP_WALK_ROADNET
            val hasRoadLeg = routePlan.routeLegs.any { it.isRoadNetwork && it.distanceMeters > 0 }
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
                        hasRoadLeg -> "实线步行 · 虚线估算"
                        routePlan.routeLegs.isEmpty() -> "选择路线地点"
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

/**
 * 纯 Compose 轻量校园拓扑降级卡片（当模拟器不支持高德 3D OpenGL 或未配 Key 时自动展示）
 */
@Composable
private fun FallbackCampusTopologyCard(
    routePlan: RoutePlanResult,
    bannerTitle: String,
    bannerSubtitle: String,
    modifier: Modifier = Modifier
) {
    val allPoints = buildList {
        add(routePlan.startPoint.name to Pair(routePlan.startPoint.latitude, routePlan.startPoint.longitude))
        routePlan.stops.forEachIndexed { idx, s ->
            add("${idx + 1}.${s.place.name}" to Pair(s.place.latitude, s.place.longitude))
        }
        routePlan.destination?.let { d ->
            add("终:${d.name}" to Pair(d.latitude, d.longitude))
        }
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Surface(color = BrandAmberSoft, shape = RoundedCornerShape(10.dp)) {
                Column(modifier = Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(bannerTitle, fontWeight = FontWeight.Bold, color = BrandAmber, fontSize = 12.sp)
                    Text(bannerSubtitle, fontSize = 11.sp, color = Color(0xFF78350F))
                }
            }

            // 底图不可用时，仍按同一比例绘制路网轨迹与地点。
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xFFF1F5F9))
            ) {
                Canvas(modifier = Modifier.fillMaxSize().padding(20.dp)) {
                    val coordinates = allPoints.map { it.second } +
                        routePlan.routePolyline.map { it.latitude to it.longitude }
                    val minLat = coordinates.minOf { it.first }
                    val maxLat = coordinates.maxOf { it.first }
                    val minLng = coordinates.minOf { it.second }
                    val maxLng = coordinates.maxOf { it.second }
                    val centerLat = (minLat + maxLat) / 2
                    val centerLng = (minLng + maxLng) / 2
                    val lngScale = cos(Math.toRadians(centerLat)).coerceAtLeast(0.01)
                    val scale = minOf(
                        size.width / ((maxLng - minLng) * lngScale).coerceAtLeast(0.0001),
                        size.height / (maxLat - minLat).coerceAtLeast(0.0001)
                    )
                    fun project(lat: Double, lng: Double): Offset = Offset(
                        size.width / 2 + ((lng - centerLng) * lngScale * scale).toFloat(),
                        size.height / 2 - ((lat - centerLat) * scale).toFloat()
                    )

                    val estimated = PathEffect.dashPathEffect(floatArrayOf(14f, 8f), 0f)
                    routePlan.routeLegs.forEach { leg ->
                        leg.polylinePoints.zipWithNext().forEach { (from, to) ->
                            drawLine(
                                color = if (leg.isRoadNetwork) BrandBlue else BrandAmber,
                                start = project(from.latitude, from.longitude),
                                end = project(to.latitude, to.longitude),
                                strokeWidth = 6f,
                                pathEffect = if (leg.isRoadNetwork) null else estimated
                            )
                        }
                    }

                    allPoints.forEachIndexed { idx, (_, coord) ->
                        val pt = project(coord.first, coord.second)
                        val dotColor = when (idx) {
                            0 -> BrandBlue
                            allPoints.lastIndex -> BrandGreen
                            else -> BrandAmber
                        }
                        drawCircle(color = dotColor, radius = 12f, center = pt)
                        drawCircle(color = Color.White, radius = 5f, center = pt)
                    }
                }
                Text(
                    text = allPoints.joinToString(" → ") { it.first },
                    fontSize = 11.sp,
                    color = Color(0xFF334155),
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
    }
}

private fun renderRouteOnMap(aMap: AMap, routePlan: RoutePlanResult, width: Int, height: Int) {
    aMap.clear()

    val boundsBuilder = LatLngBounds.Builder()

    // 1. 起点
    val startLatLng = LatLng(routePlan.startPoint.latitude, routePlan.startPoint.longitude)
    aMap.addMarker(
        MarkerOptions()
            .position(startLatLng)
            .title("起点：${routePlan.startPoint.name}")
            .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_AZURE))
    )
    boundsBuilder.include(startLatLng)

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
    }

    // 保留每段实际轨迹，只有缺少高德结果的路段才使用虚线。
    for (leg in routePlan.routeLegs) {
        val points = leg.polylinePoints.map { LatLng(it.latitude, it.longitude) }
        if (points.size < 2 || points.all { it == points.first() }) continue
        val isRoadNet = leg.isRoadNetwork
        aMap.addPolyline(
            PolylineOptions()
                .addAll(points)
                .width(if (isRoadNet) 14f else 10f)
                .color(if (isRoadNet) AndroidColor.parseColor("#2563EB") else AndroidColor.parseColor("#D97706"))
                .setDottedLine(!isRoadNet)
        )
        points.forEach { boundsBuilder.include(it) }
    }

    // 地图布局完成后再计算视野，避免使用尚未测出的宽高。
    val bounds = boundsBuilder.build()
    if (bounds.southwest != bounds.northeast && width > 0 && height > 0) {
        val padding = (minOf(width, height) / 8).coerceAtMost(90)
        aMap.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, width, height, padding))
    } else {
        aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(startLatLng, 18f))
    }
}

/**
 * 校园高德地图一键选点建档弹窗（支持 TextureMapView + 模拟器降级坐标微调）
 */
@Composable
fun AmapPlacePickerDialog(
    initialPlaceName: String,
    initialCenter: GeoPoint,
    editCoordinatesOnly: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (name: String, lat: Double, lng: Double, closeHour: Int?, isCommonDestination: Boolean) -> Unit
) {
    val context = LocalContext.current

    var placeName by remember(initialPlaceName) { mutableStateOf(initialPlaceName) }
    var closeHourText by remember { mutableStateOf("22") }
    var isCommonDest by remember { mutableStateOf(false) }
    var latInput by remember(initialCenter) { mutableStateOf(initialCenter.latitude.toString()) }
    var lngInput by remember(initialCenter) { mutableStateOf(initialCenter.longitude.toString()) }
    val latitude = latInput.toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
    val longitude = lngInput.toDoubleOrNull()?.takeIf { it in -180.0..180.0 }

    var mapFailed by remember(context) { mutableStateOf(false) }
    val mapView = if (BuildConfig.AMAP_API_KEY.isBlank() || mapFailed) {
        null
    } else {
        rememberAmapView { mapFailed = true }
    }
    var marker by remember(mapView) { mutableStateOf<Marker?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (editCoordinatesOnly) "校正「$initialPlaceName」的位置" else "地图选点建档",
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (mapView != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(190.dp)
                            .clip(RoundedCornerShape(12.dp))
                    ) {
                        AndroidView(
                            factory = {
                                mapView.apply {
                                    runCatching {
                                        val aMap = checkNotNull(map)
                                        val center = LatLng(initialCenter.latitude, initialCenter.longitude)
                                        aMap.showBuildings(true)
                                        aMap.showMapText(true)
                                        aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(center, 18f))
                                        aMap.setOnMapClickListener { latLng ->
                                            latInput = latLng.latitude.toString()
                                            lngInput = latLng.longitude.toString()
                                        }
                                    }.onFailure {
                                        Log.w("GeoMindMap", "Place picker map unavailable", it)
                                        mapFailed = true
                                    }
                                }
                            },
                            update = { mv ->
                                runCatching {
                                    val aMap = checkNotNull(mv.map)
                                    if (latitude == null || longitude == null) return@runCatching
                                    val position = LatLng(latitude, longitude)
                                    val label = placeName.ifBlank { "已选位置" }
                                    val current = marker
                                    if (current != null) {
                                        current.position = position
                                        current.title = label
                                    } else {
                                        marker = aMap.addMarker(
                                            MarkerOptions()
                                                .position(position)
                                                .title(label)
                                                .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
                                        )
                                    }
                                }.onFailure {
                                    Log.w("GeoMindMap", "Place picker map unavailable", it)
                                    mapFailed = true
                                }
                            },
                            modifier = Modifier.fillMaxSize()
                        )
                    }
                } else {
                    Surface(color = BrandAmberSoft, shape = RoundedCornerShape(10.dp)) {
                        Text(
                            text = "可手动输入坐标建档",
                            fontSize = 11.sp,
                            color = Color(0xFF78350F),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = latInput,
                            onValueChange = { latInput = it },
                            isError = latitude == null,
                            label = { Text("纬度", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = lngInput,
                            onValueChange = { lngInput = it },
                            isError = longitude == null,
                            label = { Text("经度", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Text(
                    text = if (latitude != null && longitude != null) {
                        String.format(Locale.US, "已选坐标(GCJ-02)：%.5f, %.5f", latitude, longitude)
                    } else {
                        "请输入有效的纬度和经度"
                    },
                    fontSize = 11.sp,
                    color = BrandBlue
                )

                if (!editCoordinatesOnly) {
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
            }
        },
        confirmButton = {
            Button(
                enabled = placeName.isNotBlank() && latitude != null && longitude != null,
                onClick = {
                    val closeH = closeHourText.toIntOrNull()?.takeIf { it in 0..23 }
                    onConfirm(
                        placeName.trim(),
                        latitude ?: return@Button,
                        longitude ?: return@Button,
                        closeH,
                        isCommonDest
                    )
                }
            ) {
                Text(if (editCoordinatesOnly) "保存校正" else "保存坐标并重算路线")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
