package com.geomind.app.ui

import android.graphics.Color as AndroidColor
import android.graphics.Point
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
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
import androidx.compose.ui.graphics.Color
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
import kotlin.math.roundToInt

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

/** 高德路线底图。底图不可用时显示状态，路线摘要和站点由路线页展示。 */
@Composable
fun AmapRouteMapCard(
    routePlan: RoutePlanResult,
    isRefreshingRoadNet: Boolean,
    showNativeMap: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current

    if (BuildConfig.AMAP_API_KEY.isBlank()) {
        RouteMapStatus(
            message = "高德底图未配置，可查看下方路线摘要和站点。",
            modifier = modifier
        )
        return
    }

    var mapFailed by remember(context) { mutableStateOf(false) }
    var satellite by rememberSaveable { mutableStateOf(false) }
    val mapView = if (mapFailed || !showNativeMap) null else rememberAmapView { mapFailed = true }

    if (mapView == null) {
        RouteMapStatus(
            message = when {
                !showNativeMap -> "正在选点，关闭选点后恢复地图。"
                mapFailed -> "高德底图暂不可用，可查看下方路线摘要和站点。"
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

@Composable
private fun RouteMapStatus(message: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = BrandAmberSoft
    ) {
        Text(
            text = message,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            fontSize = 13.sp,
            color = Color(0xFF78350F)
        )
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

private fun AMap.listenForPlaceSelection(
    view: View,
    onPointSelected: (LatLng) -> Unit,
    onTapPending: (Boolean) -> Unit,
    onTapUnavailable: () -> Unit
) {
    var reportedBySdk = false
    var tappedCoordinate: LatLng? = null
    var gestureStartTime = 0L

    fun selectFromSdk(point: LatLng) {
        if (!view.isAttachedToWindow) return
        reportedBySdk = true
        onPointSelected(point)
    }

    setOnMapClickListener { selectFromSdk(it) }
    setOnPOIClickListener { poi -> poi.coordinate?.let(::selectFromSdk) }

    // 在抬手时读取投影，防止确认单击前的地图移动改变该屏幕位置对应的坐标。
    val detector = GestureDetector(view.context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(event: MotionEvent): Boolean {
            gestureStartTime = event.downTime
            reportedBySdk = false
            tappedCoordinate = null
            onTapPending(false)
            return true
        }

        override fun onSingleTapUp(event: MotionEvent): Boolean {
            if (!reportedBySdk && view.isAttachedToWindow) {
                val pixel = Point(event.x.roundToInt(), event.y.roundToInt())
                tappedCoordinate = runCatching { projection?.fromScreenLocation(pixel) }.getOrNull()
                onTapPending(true)
            }
            return true
        }

        override fun onSingleTapConfirmed(event: MotionEvent): Boolean {
            if (view.isAttachedToWindow && event.downTime == gestureStartTime && !reportedBySdk) {
                onTapPending(false)
                val point = tappedCoordinate
                if (point != null) onPointSelected(point) else onTapUnavailable()
            }
            return true
        }
    })
    setOnMapTouchListener { event -> detector.onTouchEvent(event) }
}

/** 支持地图点选、地图中心和手动经纬度输入的地点编辑弹窗。 */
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
    var latInput by rememberSaveable { mutableStateOf(initialCenter.latitude.toString()) }
    var lngInput by rememberSaveable { mutableStateOf(initialCenter.longitude.toString()) }
    var hasPickedPoint by rememberSaveable { mutableStateOf(false) }
    var showManualCoordinates by rememberSaveable { mutableStateOf(false) }
    var tapPending by remember { mutableStateOf(false) }
    var selectionError by remember { mutableStateOf<String?>(null) }
    val latitude = latInput.toDoubleOrNull()?.takeIf { it in -90.0..90.0 }
    val longitude = lngInput.toDoubleOrNull()?.takeIf { it in -180.0..180.0 }
    val coordinatesChanged = latitude != initialCenter.latitude || longitude != initialCenter.longitude
    val selectPoint: (LatLng) -> Unit = { point ->
        latInput = point.latitude.toString()
        lngInput = point.longitude.toString()
        hasPickedPoint = true
        tapPending = false
        selectionError = null
    }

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
                    Text("点地图或地点图标选点，也可以拖动后使用地图中心。", fontSize = 12.sp)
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
                                        val center = LatLng(
                                            latitude ?: initialCenter.latitude,
                                            longitude ?: initialCenter.longitude
                                        )
                                        aMap.showBuildings(true)
                                        aMap.showMapText(true)
                                        aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(center, 18f))
                                        aMap.listenForPlaceSelection(
                                            view = this,
                                            onPointSelected = selectPoint,
                                            onTapPending = { tapPending = it },
                                            onTapUnavailable = {
                                                selectionError = "暂未读到点击位置，请重试或使用地图中心。"
                                            }
                                        )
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
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(onClick = {
                            val target = runCatching { mapView.map?.cameraPosition?.target }.getOrNull()
                            if (target != null) {
                                selectPoint(target)
                            } else {
                                selectionError = "地图中心暂不可用，请稍后重试或手动输入。"
                            }
                        }) {
                            Text("使用地图中心")
                        }
                        TextButton(onClick = { showManualCoordinates = !showManualCoordinates }) {
                            Text(if (showManualCoordinates) "收起坐标" else "手动输入坐标")
                        }
                    }
                    selectionError?.let {
                        Text(it, fontSize = 12.sp)
                    }
                } else {
                    Surface(color = BrandAmberSoft, shape = RoundedCornerShape(10.dp)) {
                        Text(
                            text = "底图暂不可用，可手动输入 GCJ-02 坐标。",
                            fontSize = 11.sp,
                            color = Color(0xFF78350F),
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }
                if (mapView == null || showManualCoordinates) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(
                            value = latInput,
                            onValueChange = {
                                latInput = it
                                hasPickedPoint = true
                                tapPending = false
                                selectionError = null
                            },
                            isError = latitude == null,
                            label = { Text("纬度", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = lngInput,
                            onValueChange = {
                                lngInput = it
                                hasPickedPoint = true
                                tapPending = false
                                selectionError = null
                            },
                            isError = longitude == null,
                            label = { Text("经度", fontSize = 11.sp) },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                Text(
                    text = if (tapPending) {
                        "正在读取点选坐标…"
                    } else if (latitude != null && longitude != null) {
                        val label = when {
                            hasPickedPoint && (!editCoordinatesOnly || coordinatesChanged) -> "已选坐标"
                            editCoordinatesOnly -> "原坐标"
                            else -> "初始位置"
                        }
                        String.format(Locale.US, "%s（GCJ-02） %.5f, %.5f", label, latitude, longitude)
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
                enabled = placeName.isNotBlank() && latitude != null && longitude != null &&
                    hasPickedPoint && !tapPending && selectionError == null &&
                    (!editCoordinatesOnly || coordinatesChanged),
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
