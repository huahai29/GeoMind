package com.geomind.app.ui

import android.graphics.Point
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.SideEffect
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.doOnLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.TextureMapView
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.LatLngBounds
import com.amap.api.maps.model.Marker
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.Polyline
import com.amap.api.maps.model.PolylineOptions
import com.geomind.app.service.AmapStatus
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.RouteDistanceSource
import com.geomind.app.engine.RoutePlanResult
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandAmberSoft
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandGreen
import com.geomind.app.ui.theme.BrandGreenSoft
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

@Composable
private fun rememberAmapView(trace: RouteMapTrace? = null, onFailure: () -> Unit): TextureMapView? {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var view by remember(context, lifecycle) { mutableStateOf<TextureMapView?>(null) }

    DisposableEffect(context, lifecycle) {
        fun reportFailure(error: Throwable) {
            trace?.failure("view", error) ?: Log.w("GeoMindMap", "AMap view unavailable: ${error.javaClass.simpleName}")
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
            override fun onViewAttachedToWindow(view: View) {
                trace?.attached()
                resumeIfAttached()
            }
            override fun onViewDetachedFromWindow(view: View) = pause()
        }

        fun release() {
            pause()
            val current = mapView
            mapView = null
            current?.removeOnAttachStateChangeListener(attachListener)
            runCatching { current?.onDestroy() }
                .onFailure { Log.w("GeoMindMap", "Could not release AMap view: ${it.javaClass.simpleName}") }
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
            val current = TextureMapView(context)
            mapView = current
            trace?.created()
            current.onCreate(Bundle())
            trace?.let { diagnostics ->
                checkNotNull(current.map).setOnMapLoadedListener { diagnostics.loaded() }
            }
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

internal class RouteMapTrace {
    private val startedAt = SystemClock.elapsedRealtime()
    private val attached = AtomicBoolean()
    private val laidOut = AtomicBoolean()
    private val loaded = AtomicBoolean()
    private val overlays = AtomicBoolean()

    fun created() = report("created")
    fun attached() = once(attached, "attached")
    fun laidOut() = once(laidOut, "first_layout")
    fun loaded() = once(loaded, "onMapLoaded")
    fun overlays() = once(overlays, "first_overlays")

    fun failure(stage: String, error: Throwable) {
        Log.w("GeoMindMap", "route_map ${elapsed()}ms stage=$stage error=${error.javaClass.simpleName}")
    }

    private fun once(flag: AtomicBoolean, stage: String) {
        if (flag.compareAndSet(false, true)) report(stage)
    }

    private fun report(stage: String) {
        Log.i("GeoMindMap", "route_map ${elapsed()}ms stage=$stage")
    }

    private fun elapsed() = SystemClock.elapsedRealtime() - startedAt
}

internal class RouteMapHost(
    val view: TextureMapView?,
    val overlays: RouteMapOverlays,
    val trace: RouteMapTrace?,
    val failed: Boolean,
    val onFailure: () -> Unit
)

// 地图由页面容器持有。离开路线页只卸载原生视图，撤回授权时释放 SDK 资源。
@Composable
internal fun rememberRouteMapHost(amapStatus: AmapStatus, visible: Boolean): RouteMapHost? {
    if (amapStatus != AmapStatus.READY) return null
    val context = LocalContext.current
    var opened by remember(context) { mutableStateOf(false) }
    var failed by remember(context) { mutableStateOf(false) }
    if (visible && !opened) SideEffect { opened = true }
    val trace = if (opened) remember(context) { RouteMapTrace() } else null
    val view = if (opened && !failed) rememberAmapView(trace) { failed = true } else null
    val overlays = remember(view) { RouteMapOverlays() }
    return RouteMapHost(view, overlays, trace, failed) { failed = true }
}

/** 高德路线底图。底图不可用时显示状态，路线摘要和站点由路线页展示。 */
@Composable
internal fun AmapRouteMapCard(
    routePlan: RoutePlanResult,
    currentLocation: GeoPoint,
    isRefreshingRoadNet: Boolean,
    showNativeMap: Boolean,
    amapStatus: AmapStatus,
    host: RouteMapHost?,
    modifier: Modifier = Modifier
) {

    val roadLabel = routeRoadLabel(routePlan, isRefreshingRoadNet)
    val unavailableMessage = unavailableRouteMapMessage(amapStatus, roadLabel)
    if (unavailableMessage != null) {
        RouteMapStatus(message = unavailableMessage, modifier = modifier)
        return
    }

    val mapView = host?.view
    if (mapView == null || !showNativeMap) {
        RouteMapStatus(
            message = (when {
                !showNativeMap -> "正在选点，关闭选点后恢复地图。"
                host?.failed == true -> "高德底图暂不可用，可查看下方路线摘要和站点。"
                else -> "正在加载高德底图。"
            }) + "\n路网 · $roadLabel",
            modifier = modifier
        )
        return
    }

    val overlays = host.overlays
    val overview = overlays.overview
    LaunchedEffect(mapView, overlays.satellite) {
        runCatching {
            val aMap = checkNotNull(mapView.map)
            overlays.configure(aMap)
            val mapType = if (overlays.satellite) AMap.MAP_TYPE_SATELLITE else AMap.MAP_TYPE_NORMAL
            if (aMap.mapType != mapType) aMap.mapType = mapType
        }.onFailure {
            host.trace?.failure("map_layer", it)
            host.onFailure()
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
                .height(310.dp)
                .clip(RoundedCornerShape(18.dp))
        ) {
            AndroidView(
                factory = { context ->
                    FrameLayout(context).apply {
                        (mapView.parent as? ViewGroup)?.removeView(mapView)
                        addView(mapView, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                    }
                },
                update = { container ->
                    container.doOnLayout {
                        if (it.isAttachedToWindow && mapView.parent === container) {
                            host.trace?.laidOut()
                            runCatching {
                                overlays.render(checkNotNull(mapView.map), routePlan, currentLocation, it.width, it.height, overview)
                                host.trace?.overlays()
                            }
                                .onFailure { error ->
                                    host.trace?.failure("overlays", error)
                                    host.onFailure()
                                }
                        }
                    }
                },
                onRelease = { it.removeAllViews() },
                modifier = Modifier.fillMaxSize()
            )

            Surface(
                color = Color.White.copy(alpha = 0.94f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.align(Alignment.TopStart).padding(8.dp)
            ) {
                TextButton(onClick = { overlays.satellite = !overlays.satellite }) {
                    Text(if (overlays.satellite) "切换街道图" else "切换卫星图", fontSize = 12.sp)
                }
            }
            Surface(
                color = Color.White.copy(alpha = 0.94f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.align(Alignment.BottomStart).padding(8.dp)
            ) {
                TextButton(onClick = { overlays.overview++ }) {
                    Text("全览", fontSize = 12.sp)
                }
            }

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
                    text = roadLabel,
                    color = if (isRoadNet) BrandGreen else BrandAmber,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                )
            }
        }
    }
}

internal fun unavailableRouteMapMessage(status: AmapStatus, roadLabel: String): String? =
    if (status == AmapStatus.READY) null else "${status.message}\n路网 · $roadLabel"

internal fun routeRoadLabel(plan: RoutePlanResult, refreshing: Boolean): String = when {
    refreshing -> "高德步行路网计算中..."
    plan.distanceSource == RouteDistanceSource.AMAP_WALK_ROADNET -> "✓ 高德步行路网"
    plan.routeLegs.any { it.isRoadNetwork && it.distanceMeters > 0 } -> "实线步行 · 虚线估算"
    plan.routeLegs.isEmpty() -> "选择路线地点"
    else -> "⚠ 离线直线估算"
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

internal class RouteMapOverlays {
    var satellite by mutableStateOf(false)
    var overview by mutableStateOf(0)

    private enum class Waypoint { START, STOP, DESTINATION }
    private data class MarkerKey(val waypoint: Waypoint, val id: Long = 0L)
    private data class MarkerSpec(val position: LatLng, val title: String, val hue: Float, val snippet: String? = null)
    private data class LegKey(val start: MarkerKey, val end: MarkerKey)
    private data class LineSpec(val points: List<LatLng>, val roadNetwork: Boolean) {
        val width: Float get() = if (roadNetwork) 14f else 10f
        val color: Int get() = if (roadNetwork) 0xFF2563EB.toInt() else 0xFFD97706.toInt()
    }

    private val markers = mutableMapOf<MarkerKey, Pair<Marker, MarkerSpec>>()
    private val lines = mutableMapOf<LegKey, Pair<Polyline, LineSpec>>()
    private var configured = false
    private val cameraFit = RouteCameraFit()

    fun configure(map: AMap) {
        if (configured) return
        map.showBuildings(true)
        map.showMapText(true)
        map.uiSettings.apply {
            isZoomControlsEnabled = true
            isCompassEnabled = true
            isScaleControlsEnabled = true
        }
        configured = true
    }

    fun render(map: AMap, plan: RoutePlanResult, location: GeoPoint, width: Int, height: Int, overview: Int) {
        val startKey = MarkerKey(Waypoint.START)
        val start = LatLng(plan.startPoint.latitude, plan.startPoint.longitude)
        val waypoints = linkedMapOf(startKey to start)
        val wantedMarkers = linkedMapOf(
            startKey to MarkerSpec(
                LatLng(location.latitude, location.longitude), "起点：${location.name}", BitmapDescriptorFactory.HUE_AZURE
            )
        )
        plan.stops.forEachIndexed { index, stop ->
            val key = MarkerKey(Waypoint.STOP, stop.task.id)
            val point = LatLng(stop.place.latitude, stop.place.longitude)
            waypoints[key] = point
            wantedMarkers[key] = MarkerSpec(point, "${index + 1}. ${stop.place.name}", BitmapDescriptorFactory.HUE_ORANGE,
                "${stop.task.title} · 步行约 ${stop.legWalkMinutes} 分钟")
        }
        plan.destination?.let { destination ->
            val key = MarkerKey(Waypoint.DESTINATION, destination.id)
            val point = LatLng(destination.latitude, destination.longitude)
            waypoints[key] = point
            wantedMarkers[key] = MarkerSpec(point, "下一站终点：${destination.name}", BitmapDescriptorFactory.HUE_GREEN)
        }
        syncMarkers(map, wantedMarkers)

        val legKeys = waypoints.keys.zipWithNext(::LegKey)
        val wantedLines = buildMap {
            plan.routeLegs.forEachIndexed { index, leg ->
                val key = legKeys.getOrNull(index) ?: return@forEachIndexed
                val points = leg.polylinePoints.map { LatLng(it.latitude, it.longitude) }
                if (points.size >= 2 && points.any { it != points.first() }) {
                    put(key, LineSpec(points, leg.isRoadNetwork))
                }
            }
        }
        syncLines(map, wantedLines)
        cameraFit.update(waypoints, width, height, overview) {
            fitCamera(map, waypoints.values, wantedLines.values, width, height)
        }
    }

    private fun syncMarkers(map: AMap, wanted: Map<MarkerKey, MarkerSpec>) {
        (markers.keys - wanted.keys).forEach { markers.remove(it)?.first?.remove() }
        for ((key, spec) in wanted) {
            val existing = markers[key]
            if (existing == null) {
                val created = checkNotNull(map.addMarker(
                    MarkerOptions().position(spec.position).title(spec.title).snippet(spec.snippet)
                        .icon(BitmapDescriptorFactory.defaultMarker(spec.hue))
                ))
                markers[key] = created to spec
                continue
            }
            val (marker, previous) = existing
            if (previous.position != spec.position) marker.position = spec.position
            if (previous.title != spec.title) marker.title = spec.title
            if (previous.snippet != spec.snippet) marker.snippet = spec.snippet
            if (previous != spec) markers[key] = marker to spec
        }
    }

    private fun syncLines(map: AMap, wanted: Map<LegKey, LineSpec>) {
        (lines.keys - wanted.keys).forEach { lines.remove(it)?.first?.remove() }
        for ((key, spec) in wanted) {
            val existing = lines[key]
            if (existing == null) {
                val created = checkNotNull(map.addPolyline(
                    PolylineOptions().addAll(spec.points).width(spec.width).color(spec.color)
                        .setDottedLine(!spec.roadNetwork)
                ))
                lines[key] = created to spec
            } else {
                val (line, previous) = existing
                if (previous.points != spec.points) line.points = spec.points
                if (previous.roadNetwork != spec.roadNetwork) {
                    line.width = spec.width
                    line.color = spec.color
                    line.setDottedLine(!spec.roadNetwork)
                }
                if (previous != spec) lines[key] = line to spec
            }
        }
    }

    private fun fitCamera(map: AMap, waypoints: Collection<LatLng>, lines: Collection<LineSpec>, width: Int, height: Int) {
        val bounds = LatLngBounds.Builder().apply {
            waypoints.forEach { include(it) }
            lines.forEach { line -> line.points.forEach { include(it) } }
        }.build()
        val update = if (bounds.southwest != bounds.northeast) {
            val padding = (minOf(width, height) / 8).coerceAtMost(90)
            CameraUpdateFactory.newLatLngBounds(bounds, width, height, padding)
        } else {
            CameraUpdateFactory.newLatLngZoom(waypoints.first(), 18f)
        }
        map.moveCamera(update)
    }
}

private fun AMap.listenForPlaceSelection(
    view: View,
    onPointSelected: (LatLng) -> Unit,
    onPoiSelected: (String?) -> Unit,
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
    setOnPOIClickListener { poi ->
        if (view.isAttachedToWindow) poi.coordinate?.let {
            selectFromSdk(it)
            onPoiSelected(poi.name)
        }
    }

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
    amapStatus: AmapStatus,
    onDismiss: () -> Unit,
    onConfirm: (name: String, lat: Double, lng: Double, closeHour: Int?, isCommonDestination: Boolean) -> Unit,
    saveNotice: String? = null,
    saving: Boolean = false,
    createDestination: Boolean = false
) {
    val context = LocalContext.current

    var placeName by rememberSaveable(initialPlaceName) { mutableStateOf(initialPlaceName) }
    var nameEdited by rememberSaveable(initialPlaceName) { mutableStateOf(false) }
    var closeHourText by rememberSaveable { mutableStateOf("22") }
    var isCommonDest by rememberSaveable(createDestination) { mutableStateOf(createDestination) }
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
    val mapView = if (amapStatus != AmapStatus.READY || mapFailed) {
        null
    } else {
        rememberAmapView { mapFailed = true }
    }
    var marker by remember(mapView) { mutableStateOf<Marker?>(null) }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = {
            Text(
                text = when {
                    editCoordinatesOnly -> "校正「$initialPlaceName」的位置"
                    createDestination -> "新建终点地点"
                    else -> "地图选点建档"
                },
                fontWeight = FontWeight.Bold,
                fontSize = 16.sp
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                saveNotice?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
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
                                            onPoiSelected = { name ->
                                                if (!editCoordinatesOnly) {
                                                    placeName = suggestPlaceName(placeName, nameEdited, name)
                                                }
                                            },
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
                    Text(
                        if (nameEdited) "已保留手动名称。清空后点选地图地点可重新填入。"
                        else "点选地图上的地点标注可自动填入名称，也可以自己填写。",
                        fontSize = 12.sp
                    )
                    OutlinedTextField(
                        value = placeName,
                        onValueChange = { placeName = it; nameEdited = it.isNotBlank() },
                        label = { Text("校园地点名称 * 必填") },
                        isError = placeName.isBlank(),
                        supportingText = if (placeName.isBlank()) ({ Text("请填写校园地点名称后保存") }) else null,
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = closeHourText,
                        onValueChange = { closeHourText = it },
                        label = { Text("闭馆小时") }, supportingText = { Text("0–23，留空表示不限") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("设为常用「下一站」快捷终点", Modifier.weight(1f), fontSize = 13.sp)
                        Switch(checked = isCommonDest, onCheckedChange = { isCommonDest = it })
                    }
                }
            }
        },
        confirmButton = {
            Button(
                enabled = !saving && placeName.isNotBlank() && latitude != null && longitude != null &&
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
                Text(if (saving) "正在保存…" else if (editCoordinatesOnly) "保存校正" else "保存坐标并重算路线")
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("取消") }
        }
    )
}
