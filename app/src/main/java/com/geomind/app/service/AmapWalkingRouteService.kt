package com.geomind.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import com.amap.api.location.AMapLocation
import com.amap.api.location.AMapLocationClient
import com.amap.api.location.AMapLocationClientOption
import com.amap.api.location.CoordinateConverter
import com.amap.api.location.DPoint
import com.amap.api.services.core.AMapException
import com.amap.api.services.core.LatLonPoint
import com.amap.api.services.route.BusRouteResultV2
import com.amap.api.services.route.DriveRouteResultV2
import com.amap.api.services.route.RideRouteResultV2
import com.amap.api.services.route.RouteSearchV2
import com.amap.api.services.route.WalkRouteResultV2
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.LocationSample
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.WalkLegMetrics
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import com.geomind.app.engine.WalkLegCache
import kotlin.coroutines.resume
import kotlin.math.roundToInt

data class WalkMatrixResult(
    val legs: Map<String, WalkLegMetrics>,
    val requestedLegs: Int,
    val errorCodes: Set<Int>
) {
    fun failureHint(): String? = when {
        1001 in errorCodes || 1008 in errorCodes ->
            "高德签名校验失败，请核对 APK 签名 SHA-1 和包名"
        errorCodes.any { it in setOf(1002, 1003, 1009, 1012, 1013) } ->
            "当前高德 Android Key 无法调用步行服务"
        errorCodes.any { it in setOf(1004, 1005, 1010) } ->
            "高德步行接口已限流，请稍后重试"
        3003 in errorCodes -> "有路段超过高德步行算路范围，请核对起终点"
        3001 in errorCodes -> "地点附近无可用步行道路，请将落针校正到出入口附近"
        errorCodes.any { it in setOf(1102, 1103, 1802, 1804, 1806) } ->
            "高德步行服务网络异常或超时"
        3002 in errorCodes -> "高德未返回完整步行轨迹"
        errorCodes.isNotEmpty() -> "高德步行查询失败"
        else -> null
    }?.let { "$it（${errorCodes.sorted().joinToString("、")}）" }
}


/**
 * Phase 3A 高德单校区北斗/GNSS 定位 + 真实步行路网服务：
 * 1. 所有高德客户端（AMapLocationClient / RouteSearch）均在主线程 Looper 安全创建，异步销毁，绝不触发子线程 Handler 崩溃；
 * 2. 若高德定位因签名/网络/模拟器原因失败，自动降级至 Android 原生北斗/GPS LocationManager（兼容模拟器虚拟定位）；
 * 3. 查询高德真实步行路径规划（绕行校园围墙/校门），内置内存缓存，失败自动降级回离线估算。
 */
class AmapWalkingRouteService(private val access: AmapAccess) {

    private val walkLegCache = WalkLegCache()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun clearCache() = walkLegCache.clear()

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    /**
     * 获取单次北斗/GNSS 定位：优先高德融合定位（带 POI 名称），失败则自动降级至 Android 原生 LocationManager
     */
    suspend fun fetchCurrentLocation(
        context: Context,
        timeoutMillis: Long = 7000L
    ): Result<LocationSample> {
        if (!hasLocationPermission(context)) {
            return Result.failure(SecurityException("尚未授予定位权限"))
        }
        val appContext = context.applicationContext

        // 1. 若配置了高德 Key，优先在 Main 线程安全尝试高德单次定位
        if (access.status.value == AmapStatus.READY) {
            val amapResult = tryAmapSingleLocation(appContext, timeoutMillis)
            if (amapResult.isSuccess) {
                return amapResult
            }
            // 高德定位失败（如模拟器 SHA1/网络问题）时，尝试原生北斗/GPS 兜底
            val nativeFallback = tryNativeLocation(appContext)
            if (nativeFallback != null) {
                return Result.success(nativeFallback)
            }
            return amapResult
        }

        // 2. 未配高德 Key 时直接走 Android 原生北斗/GPS 离线定位
        val nativeLoc = tryNativeLocation(appContext)
        return if (nativeLoc != null) {
            Result.success(nativeLoc)
        } else {
            Result.failure(IllegalStateException("暂未获取到定位，请开启系统定位或在模拟器中设置虚拟定位"))
        }
    }

    private suspend fun tryAmapSingleLocation(
        appContext: Context,
        timeoutMillis: Long
    ): Result<LocationSample> = withContext(Dispatchers.Main.immediate) {
        val located = withTimeoutOrNull(timeoutMillis) {
            suspendCancellableCoroutine<Result<LocationSample>> { cont ->
                var client: AMapLocationClient? = null
                fun safeDestroy() {
                    mainHandler.post {
                        val target = client ?: return@post
                        client = null
                        runCatching { target.stopLocation() }
                        runCatching { target.onDestroy() }
                    }
                }

                try {
                    client = AMapLocationClient(appContext)
                    val option = AMapLocationClientOption().apply {
                        locationMode = AMapLocationClientOption.AMapLocationMode.Hight_Accuracy
                        isOnceLocation = true
                        isOnceLocationLatest = true
                        isNeedAddress = true
                        setOffset(true)
                        setLocationCacheEnable(false)
                        httpTimeOut = timeoutMillis
                    }
                    client?.setLocationOption(option)
                    client?.setLocationListener { loc ->
                        mainHandler.post {
                            if (!cont.isActive) return@post
                            safeDestroy()
                            if (loc != null && loc.errorCode == 0 && hasValidCoordinates(loc) &&
                                System.currentTimeMillis() - loc.time in -10_000L..120_000L
                            ) {
                                val label = loc.poiName?.takeIf { it.isNotBlank() }
                                    ?: loc.aoiName?.takeIf { it.isNotBlank() }
                                    ?: loc.street?.takeIf { it.isNotBlank() }
                                    ?: String.format(Locale.US, "%.4f,%.4f", loc.latitude, loc.longitude)
                                val point = if (loc.coordType == AMapLocation.COORD_TYPE_WGS84) {
                                    toMapPoint(appContext, loc, "当前位置 · $label")
                                } else {
                                    GeoPoint("当前位置 · $label", loc.latitude, loc.longitude)
                                }
                                cont.resume(
                                    point?.let {
                                        val age = (System.currentTimeMillis() - loc.time).coerceAtLeast(0L)
                                        Result.success(LocationSample(it, SystemClock.elapsedRealtime() - age, loc.accuracy))
                                    }
                                        ?: Result.failure(IllegalStateException("定位坐标转换失败"))
                                )
                            } else {
                                val err = loc?.let { "高德定位失败(${it.errorCode}): ${it.errorInfo}" } ?: "定位返回空"
                                cont.resume(Result.failure(IllegalStateException(err)))
                            }
                        }
                    }
                    cont.invokeOnCancellation { safeDestroy() }
                    client?.startLocation()
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    safeDestroy()
                    if (cont.isActive) {
                        cont.resume(Result.failure(IllegalStateException("高德定位初始化异常(${t.javaClass.simpleName}): ${t.message}")))
                    }
                }
            }
        }
        located ?: Result.failure(IllegalStateException("定位超时，请移至室外或在模拟器中设置虚拟位置后重试"))
    }

    /**
     * Android 系统原生北斗/GPS 离线兜底定位（0 依赖，兼容 MuMu 等模拟器虚拟定位）
     */
    @SuppressLint("MissingPermission")
    private suspend fun tryNativeLocation(appContext: Context): LocationSample? {
        val manager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val fine = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val providers = if (fine) {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
        } else {
            listOf(LocationManager.NETWORK_PROVIDER)
        }
        val activeProvider = providers.firstOrNull { runCatching { manager.isProviderEnabled(it) }.getOrDefault(false) }
            ?: return null
        val fresh = withTimeoutOrNull(5_000L) {
            suspendCancellableCoroutine<Location?> { continuation ->
                val signal = CancellationSignal()
                continuation.invokeOnCancellation { signal.cancel() }
                try {
                    LocationManagerCompat.getCurrentLocation(
                        manager, activeProvider, signal, ContextCompat.getMainExecutor(appContext)
                    ) { continuation.resume(it) }
                } catch (_: SecurityException) {
                    continuation.resume(null)
                } catch (_: IllegalArgumentException) {
                    continuation.resume(null)
                }
            }
        }
        val location = fresh?.takeIf(::isUsableLocation)
            ?: providers.mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .filter(::isUsableLocation)
                .minByOrNull { if (it.hasAccuracy()) it.accuracy else Float.MAX_VALUE }
            ?: return null
        val label = if (location == fresh) "当前位置 · 系统定位" else "近期位置 · 系统定位"
        return toMapPoint(appContext, location, label)?.let {
            LocationSample(it, location.elapsedRealtimeNanos / 1_000_000L, location.accuracy)
        }
    }

    private fun isUsableLocation(location: Location): Boolean {
        val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        return age in 0..120_000_000_000L && hasValidCoordinates(location)
    }

    private fun hasValidCoordinates(location: Location): Boolean =
        location.latitude in -90.0..90.0 &&
            location.longitude in -180.0..180.0 &&
            (location.latitude != 0.0 || location.longitude != 0.0)

    private fun toMapPoint(context: Context, location: Location, label: String): GeoPoint? = runCatching {
        if (access.status.value != AmapStatus.READY) {
            return GeoPoint(label, location.latitude, location.longitude)
        }
        val gps = DPoint(location.latitude, location.longitude)
        val point = if (CoordinateConverter.isAMapDataAvailable(gps.latitude, gps.longitude)) {
            CoordinateConverter(context).from(CoordinateConverter.CoordType.GPS).coord(gps).convert()
        } else {
            gps
        }
        if (point.latitude !in -90.0..90.0 || point.longitude !in -180.0..180.0) return null
        GeoPoint(label, point.latitude, point.longitude)
    }.getOrNull()

    /** 少量地点查询双向矩阵，较多地点只查询规划顺序所需的路段。 */
    suspend fun fetchWalkMatrixForPlan(
        context: Context,
        start: GeoPoint,
        stopPlaces: List<PlaceEntity>,
        destination: PlaceEntity?,
        forceRefresh: Boolean
    ): WalkMatrixResult = coroutineScope {
        val uniqueStops = stopPlaces.distinctBy { it.id }
        val destPoint = destination?.let { GeoPoint(it.name, it.latitude, it.longitude) }
        val requests = linkedMapOf<String, Pair<GeoPoint, GeoPoint>>()

        fun addLeg(from: GeoPoint, to: GeoPoint) {
            if (from.latitude == to.latitude && from.longitude == to.longitude) return
            val key = RouteDetourEngine.legKey(from.latitude, from.longitude, to.latitude, to.longitude)
            requests.putIfAbsent(key, Pair(from, to))
        }

        // 优先查询已规划路线实际经过的路段，再补充用于比较顺序的候选路段。
        val orderedStops = stopPlaces.map { GeoPoint(it.name, it.latitude, it.longitude) }
        val waypoints = listOf(start) + orderedStops + listOfNotNull(destPoint)
        waypoints.zipWithNext().forEach { (from, to) -> addLeg(from, to) }
        destPoint?.let { addLeg(start, it) }
        if (uniqueStops.size <= RouteDetourEngine.MAX_MATRIX_STOPS) {
            val stopPoints = uniqueStops.map { GeoPoint(it.name, it.latitude, it.longitude) }
            stopPoints.forEach { from ->
                addLeg(start, from)
                destPoint?.let { addLeg(from, it) }
                stopPoints.forEach { to -> addLeg(from, to) }
            }
        }

        val result = mutableMapOf<String, WalkLegMetrics>()
        val errors = mutableSetOf<Int>()
        for (key in requests.keys) {
            walkLegCache[key]?.let { result[key] = it }
        }
        val pending = requests.filterKeys { forceRefresh || it !in result }
        val appContext = context.applicationContext
        val completed = withTimeoutOrNull(20_000L) {
            for (batch in pending.entries.chunked(3)) {
                val responses = batch.map { (key, pair) ->
                    async { key to querySingleWalkLeg(appContext, pair.first, pair.second) }
                }.awaitAll()
                for ((key, response) in responses) {
                    response.leg?.let {
                        walkLegCache[key] = it
                        result[key] = it
                    }
                    response.errorCode?.let { errors.add(it) }
                }
                if (errors.any { it in 1001..1005 || it in 1008..1013 }) break
            }
            true
        }
        if (completed == null) errors.add(AMapException.CODE_AMAP_CLIENT_SOCKET_TIMEOUT_EXCEPTION)
        if (errors.isNotEmpty()) Log.w("GeoMindRoute", "Walking route error codes: $errors")
        WalkMatrixResult(result, requests.size, errors)
    }

    private data class WalkLegResponse(val leg: WalkLegMetrics? = null, val errorCode: Int? = null)

    private suspend fun querySingleWalkLeg(context: Context, from: GeoPoint, to: GeoPoint): WalkLegResponse =
        withContext(Dispatchers.Main.immediate) {
            withTimeoutOrNull(8_000L) {
                suspendCancellableCoroutine<WalkLegResponse> { cont ->
                    try {
                        val routeSearch = RouteSearchV2(context)
                        routeSearch.setRouteSearchListener(object : RouteSearchV2.OnRouteSearchListener {
                            override fun onWalkRouteSearched(result: WalkRouteResultV2?, errorCode: Int) {
                                mainHandler.post {
                                    if (!cont.isActive) return@post
                                    val response = if (errorCode == AMapException.CODE_AMAP_SUCCESS) {
                                        val leg = runCatching { readWalkLeg(result) }.getOrNull()
                                        if (leg == null) {
                                            WalkLegResponse(errorCode = AMapException.CODE_AMAP_ROUTE_FAIL)
                                        } else {
                                            WalkLegResponse(leg = leg)
                                        }
                                    } else {
                                        WalkLegResponse(errorCode = errorCode)
                                    }
                                    cont.resume(response)
                                }
                            }

                            override fun onBusRouteSearched(result: BusRouteResultV2?, errorCode: Int) = Unit
                            override fun onDriveRouteSearched(result: DriveRouteResultV2?, errorCode: Int) = Unit
                            override fun onRideRouteSearched(result: RideRouteResultV2?, errorCode: Int) = Unit
                        })
                        val fromAndTo = RouteSearchV2.FromAndTo(
                            LatLonPoint(from.latitude, from.longitude),
                            LatLonPoint(to.latitude, to.longitude)
                        )
                        val query = RouteSearchV2.WalkRouteQuery(fromAndTo).apply {
                            showFields = RouteSearchV2.ShowFields.COST or RouteSearchV2.ShowFields.POLINE
                        }
                        routeSearch.calculateWalkRouteAsyn(query)
                    } catch (t: Exception) {
                        if (t is CancellationException) throw t
                        val code = (t as? AMapException)?.errorCode ?: AMapException.CODE_AMAP_CLIENT_UNKNOWN_ERROR
                        if (cont.isActive) cont.resume(WalkLegResponse(errorCode = code))
                    }
                }
            } ?: WalkLegResponse(errorCode = AMapException.CODE_AMAP_CLIENT_SOCKET_TIMEOUT_EXCEPTION)
        }

    private fun readWalkLeg(result: WalkRouteResultV2?): WalkLegMetrics? {
        val path = result?.paths?.firstOrNull() ?: return null
        val distance = path.distance.takeIf { it.isFinite() && it >= 0 } ?: return null
        val distanceMeters = distance.roundToInt()
        val minimumMinutes = if (distanceMeters <= 15) 0 else 1
        val points = path.polyline.orEmpty().ifEmpty {
            path.steps.orEmpty().flatMap { it?.polyline.orEmpty() }
        }.mapNotNull { point ->
            if (point == null || point.latitude !in -90.0..90.0 || point.longitude !in -180.0..180.0) {
                null
            } else {
                GeoPoint("", point.latitude, point.longitude)
            }
        }
        if (points.size < 2 || points.none { it != points.first() }) return null
        return WalkLegMetrics(
            distanceMeters = distanceMeters,
            durationMinutes = (path.duration / 60.0).roundToInt().coerceAtLeast(minimumMinutes),
            polylinePoints = points,
            isRoadNetwork = true
        )
    }
}
