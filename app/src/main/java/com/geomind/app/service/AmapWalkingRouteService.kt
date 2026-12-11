package com.geomind.app.service

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import com.amap.api.location.AMapLocationClient
import com.amap.api.location.AMapLocationClientOption
import com.amap.api.services.core.AMapException
import com.amap.api.services.core.LatLonPoint
import com.amap.api.services.route.BusRouteResult
import com.amap.api.services.route.DriveRouteResult
import com.amap.api.services.route.RideRouteResult
import com.amap.api.services.route.RouteSearch
import com.amap.api.services.route.WalkRouteResult
import com.geomind.app.BuildConfig
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.WalkLegMetrics
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Phase 3A 高德单校区北斗/GNSS 定位 + 真实步行路网服务：
 * 1. 单次高精度定位获取当前真实校园坐标（权限未开或定位失败时安全返回 null，不崩溃）；
 * 2. 查询高德真实步行路径规划（绕行校园围墙/校门），内置坐标对内存缓存，断网或超配额时自动降级回离线估算。
 */
class AmapWalkingRouteService {

    private val walkLegCache = ConcurrentHashMap<String, WalkLegMetrics>()

    val isApiKeyConfigured: Boolean
        get() = BuildConfig.AMAP_API_KEY.isNotBlank()

    fun hasLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    /**
     * 获取单次高德北斗/GNSS 融合定位
     */
    suspend fun fetchCurrentLocation(
        context: Context,
        timeoutMillis: Long = 8000L
    ): Result<GeoPoint> {
        if (!isApiKeyConfigured) {
            return Result.failure(IllegalStateException("未配置高德 API Key"))
        }
        if (!hasLocationPermission(context)) {
            return Result.failure(SecurityException("尚未授予定位权限"))
        }

        val appContext = context.applicationContext
        val located = withTimeoutOrNull(timeoutMillis) {
            suspendCancellableCoroutine<Result<GeoPoint>> { cont ->
                var client: AMapLocationClient? = null
                try {
                    client = AMapLocationClient(appContext)
                    val option = AMapLocationClientOption().apply {
                        locationMode = AMapLocationClientOption.AMapLocationMode.Hight_Accuracy
                        isOnceLocation = true
                        isOnceLocationLatest = true
                        isNeedAddress = true
                        httpTimeOut = timeoutMillis
                    }
                    client.setLocationOption(option)
                    client.setLocationListener { loc ->
                        client?.stopLocation()
                        client?.onDestroy()
                        if (!cont.isActive) return@setLocationListener
                        if (loc != null && loc.errorCode == 0 && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
                            val label = loc.poiName?.takeIf { it.isNotBlank() }
                                ?: loc.aoiName?.takeIf { it.isNotBlank() }
                                ?: loc.street?.takeIf { it.isNotBlank() }
                                ?: "当前定位"
                            cont.resume(Result.success(GeoPoint("当前位置 · $label", loc.latitude, loc.longitude)))
                        } else {
                            val err = loc?.let { "高德定位失败(${it.errorCode}): ${it.errorInfo}" } ?: "定位返回空"
                            cont.resume(Result.failure(IllegalStateException(err)))
                        }
                    }
                    cont.invokeOnCancellation {
                        runCatching {
                            client?.stopLocation()
                            client?.onDestroy()
                        }
                    }
                    client.startLocation()
                } catch (e: Exception) {
                    runCatching { client?.onDestroy() }
                    if (cont.isActive) cont.resume(Result.failure(e))
                }
            }
        }
        return located ?: Result.failure(IllegalStateException("定位超时，请移至室外或开阔处重试"))
    }

    /**
     * 为当前选中的校园待办与下一站批量查询高德真实步行路网矩阵：
     * - 当待办点数 <= 4 时查询完整起/停/终点两两步行路段，让本地引擎能真正绕开围墙与校门排出最优顺序；
     * - 当待办点数 > 4 时按离线初排顺序查询相邻路段 + 起点直达终点段，控制配额与延迟。
     */
    suspend fun fetchWalkMatrixForPlan(
        context: Context,
        start: GeoPoint,
        stopPlaces: List<PlaceEntity>,
        destination: PlaceEntity?
    ): Map<String, WalkLegMetrics> {
        if (!isApiKeyConfigured) return emptyMap()
        val uniqueStops = stopPlaces.distinctBy { it.id }
        val pairs = LinkedHashSet<Pair<GeoPoint, GeoPoint>>()

        val stopPoints = uniqueStops.map { GeoPoint(it.name, it.latitude, it.longitude) }
        val destPoint = destination?.let { GeoPoint(it.name, it.latitude, it.longitude) }

        if (destPoint != null) {
            pairs.add(start to destPoint)
        }

        if (stopPoints.size <= 4) {
            for (s in stopPoints) {
                pairs.add(start to s)
                if (destPoint != null) {
                    pairs.add(s to destPoint)
                }
            }
            for (i in stopPoints.indices) {
                for (j in stopPoints.indices) {
                    if (i != j) {
                        pairs.add(stopPoints[i] to stopPoints[j])
                    }
                }
            }
        } else {
            var prev = start
            for (s in stopPoints) {
                pairs.add(prev to s)
                prev = s
            }
            if (destPoint != null) {
                pairs.add(prev to destPoint)
            }
        }

        val result = HashMap<String, WalkLegMetrics>()
        val appContext = context.applicationContext
        for ((from, to) in pairs) {
            val key = RouteDetourEngine.legKey(from.latitude, from.longitude, to.latitude, to.longitude)
            val cached = walkLegCache[key]
            if (cached != null) {
                result[key] = cached
                continue
            }
            val queried = querySingleWalkLeg(appContext, from, to)
            if (queried != null) {
                walkLegCache[key] = queried
                result[key] = queried
            }
        }
        return result
    }

    private suspend fun querySingleWalkLeg(
        context: Context,
        from: GeoPoint,
        to: GeoPoint,
        timeoutMillis: Long = 4500L
    ): WalkLegMetrics? = withTimeoutOrNull(timeoutMillis) {
        suspendCancellableCoroutine { cont ->
            try {
                val routeSearch = RouteSearch(context)
                routeSearch.setRouteSearchListener(object : RouteSearch.OnRouteSearchListener {
                    override fun onWalkRouteSearched(result: WalkRouteResult?, errorCode: Int) {
                        if (!cont.isActive) return
                        if (errorCode == AMapException.CODE_AMAP_SUCCESS && result != null && !result.paths.isNullOrEmpty()) {
                            val best = result.paths.first()
                            val distanceMeters = best.distance.roundToInt().coerceAtLeast(0)
                            val durationMinutes = (best.duration / 60.0).roundToInt().coerceAtLeast(if (distanceMeters <= 15) 0 else 1)
                            val polyline = mutableListOf<GeoPoint>()
                            best.steps?.forEach { step ->
                                step.polyline?.forEach { pt ->
                                    polyline.add(GeoPoint("", pt.latitude, pt.longitude))
                                }
                            }
                            if (polyline.isEmpty()) {
                                polyline.add(from)
                                polyline.add(to)
                            }
                            cont.resume(
                                WalkLegMetrics(
                                    distanceMeters = distanceMeters,
                                    durationMinutes = durationMinutes,
                                    polylinePoints = polyline,
                                    isRoadNetwork = true
                                )
                            )
                        } else {
                            cont.resume(null)
                        }
                    }

                    override fun onBusRouteSearched(p0: BusRouteResult?, p1: Int) = Unit
                    override fun onDriveRouteSearched(p0: DriveRouteResult?, p1: Int) = Unit
                    override fun onRideRouteSearched(p0: RideRouteResult?, p2: Int) = Unit
                })
                val fromAndTo = RouteSearch.FromAndTo(
                    LatLonPoint(from.latitude, from.longitude),
                    LatLonPoint(to.latitude, to.longitude)
                )
                routeSearch.calculateWalkRouteAsyn(RouteSearch.WalkRouteQuery(fromAndTo))
            } catch (_: Exception) {
                if (cont.isActive) cont.resume(null)
            }
        }
    }
}
