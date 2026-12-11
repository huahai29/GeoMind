package com.geomind.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Handler
import android.os.Looper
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Phase 3A 高德单校区北斗/GNSS 定位 + 真实步行路网服务：
 * 1. 所有高德客户端（AMapLocationClient / RouteSearch）均在主线程 Looper 安全创建，异步销毁，绝不触发子线程 Handler 崩溃；
 * 2. 若高德定位因签名/网络/模拟器原因失败，自动降级至 Android 原生北斗/GPS LocationManager（兼容模拟器虚拟定位）；
 * 3. 查询高德真实步行路径规划（绕行校园围墙/校门），内置内存缓存，失败自动降级回离线估算。
 */
class AmapWalkingRouteService {

    private val walkLegCache = ConcurrentHashMap<String, WalkLegMetrics>()
    private val mainHandler = Handler(Looper.getMainLooper())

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
     * 获取单次北斗/GNSS 定位：优先高德融合定位（带 POI 名称），失败则自动降级至 Android 原生 LocationManager
     */
    suspend fun fetchCurrentLocation(
        context: Context,
        timeoutMillis: Long = 7000L
    ): Result<GeoPoint> {
        if (!hasLocationPermission(context)) {
            return Result.failure(SecurityException("尚未授予定位权限"))
        }
        val appContext = context.applicationContext

        // 1. 若配置了高德 Key，优先在 Main 线程安全尝试高德单次定位
        if (isApiKeyConfigured) {
            val amapResult = tryAmapSingleLocation(appContext, timeoutMillis)
            if (amapResult.isSuccess) {
                return amapResult
            }
            // 高德定位失败（如模拟器 SHA1/网络问题）时，尝试原生北斗/GPS 兜底
            val nativeFallback = tryNativeLastKnownLocation(appContext)
            if (nativeFallback != null) {
                return Result.success(nativeFallback)
            }
            return amapResult
        }

        // 2. 未配高德 Key 时直接走 Android 原生北斗/GPS 离线定位
        val nativeLoc = tryNativeLastKnownLocation(appContext)
        return if (nativeLoc != null) {
            Result.success(nativeLoc)
        } else {
            Result.failure(IllegalStateException("暂未获取到定位，请开启系统定位或在模拟器中设置虚拟定位"))
        }
    }

    private suspend fun tryAmapSingleLocation(
        appContext: Context,
        timeoutMillis: Long
    ): Result<GeoPoint> = withContext(Dispatchers.Main.immediate) {
        val located = withTimeoutOrNull(timeoutMillis) {
            suspendCancellableCoroutine<Result<GeoPoint>> { cont ->
                var client: AMapLocationClient? = null
                fun safeDestroy() {
                    val target = client ?: return
                    client = null
                    mainHandler.post {
                        runCatching { target.stopLocation() }
                        runCatching { target.onDestroy() }
                    }
                }

                try {
                    AMapLocationClient.updatePrivacyShow(appContext, true, true)
                    AMapLocationClient.updatePrivacyAgree(appContext, true)
                    client = AMapLocationClient(appContext)
                    val option = AMapLocationClientOption().apply {
                        locationMode = AMapLocationClientOption.AMapLocationMode.Hight_Accuracy
                        isOnceLocation = true
                        isOnceLocationLatest = true
                        isNeedAddress = true
                        httpTimeOut = timeoutMillis
                    }
                    client?.setLocationOption(option)
                    client?.setLocationListener { loc ->
                        val active = cont.isActive
                        safeDestroy()
                        if (!active) return@setLocationListener
                        if (loc != null && loc.errorCode == 0 && (loc.latitude != 0.0 || loc.longitude != 0.0)) {
                            val label = loc.poiName?.takeIf { it.isNotBlank() }
                                ?: loc.aoiName?.takeIf { it.isNotBlank() }
                                ?: loc.street?.takeIf { it.isNotBlank() }
                                ?: String.format(Locale.US, "%.4f,%.4f", loc.latitude, loc.longitude)
                            cont.resume(Result.success(GeoPoint("当前位置 · $label", loc.latitude, loc.longitude)))
                        } else {
                            val err = loc?.let { "高德定位失败(${it.errorCode}): ${it.errorInfo}" } ?: "定位返回空"
                            cont.resume(Result.failure(IllegalStateException(err)))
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
    private fun tryNativeLastKnownLocation(appContext: Context): GeoPoint? {
        return runCatching {
            val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
            val providers = listOf(
                LocationManager.GPS_PROVIDER,
                LocationManager.NETWORK_PROVIDER,
                LocationManager.PASSIVE_PROVIDER
            )
            var best: Location? = null
            for (provider in providers) {
                val loc = runCatching { lm.getLastKnownLocation(provider) }.getOrNull() ?: continue
                if (loc.latitude == 0.0 && loc.longitude == 0.0) continue
                if (best == null || loc.accuracy < best.accuracy) {
                    best = loc
                }
            }
            best?.let {
                GeoPoint(
                    name = String.format(Locale.US, "当前定位(系统GNSS %.4f,%.4f)", it.latitude, it.longitude),
                    latitude = it.latitude,
                    longitude = it.longitude
                )
            }
        }.getOrNull()
    }

    /**
     * 为当前选中的校园待办与下一站批量查询高德真实步行路网矩阵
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

    /**
     * 在主线程安全构造 RouteSearch（内部 calculateWalkRouteAsyn 为异步请求，不阻塞 UI）
     */
    private suspend fun querySingleWalkLeg(
        context: Context,
        from: GeoPoint,
        to: GeoPoint,
        timeoutMillis: Long = 4500L
    ): WalkLegMetrics? = withContext(Dispatchers.Main.immediate) {
        withTimeoutOrNull(timeoutMillis) {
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
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }
}
