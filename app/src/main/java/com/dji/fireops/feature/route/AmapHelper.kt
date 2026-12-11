package com.dji.fireops.feature.route

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Color
import com.amap.api.location.AMapLocationClient
import com.amap.api.location.AMapLocationClientOption
import com.amap.api.maps.AMap
import com.amap.api.maps.CameraUpdateFactory
import com.amap.api.maps.model.BitmapDescriptorFactory
import com.amap.api.maps.model.LatLng
import com.amap.api.maps.model.Marker
import com.amap.api.maps.model.MarkerOptions
import com.amap.api.maps.model.PolylineOptions
import com.amap.api.services.core.AMapException
import com.amap.api.services.poisearch.PoiResult
import com.amap.api.services.poisearch.PoiSearch
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.CoordinateConverter.toGcj02
import com.dji.fireops.domain.model.CoordinateConverter.toWgs84
import com.dji.fireops.domain.model.Gcj02Point
import com.dji.fireops.domain.model.Wgs84Point
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

data class PoiCandidate(
    val name: String,
    val address: String,
    val wgs84Point: Wgs84Point
)

/**
 * Encapsulates AMap 3D map rendering, high-accuracy AMap location, and POI search with strict
 * GCJ02 display <-> WGS84 business separation, plus seamless sandbox fallback when AMap key is placeholder.
 */
object AmapHelper {

    fun isRealAmapKeyConfigured(context: Context): Boolean {
        val key = runCatching {
            val ai = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
            ai.metaData?.getString("com.amap.api.v2.apikey").orEmpty().trim()
        }.getOrDefault("")
        return key.isNotEmpty() && !key.equals("REPLACE_WITH_AMAP_KEY", ignoreCase = true)
    }

    suspend fun searchPoi(context: Context, rawQuery: String): AppResult<List<PoiCandidate>> {
        val query = rawQuery.trim()
        if (query.isEmpty()) {
            return AppResult.Failure(AppError.Validation("POI_EMPTY", "请输入 POI 关键字"))
        }
        if (!isRealAmapKeyConfigured(context)) {
            val hits = demoPoiIndex.filter {
                it.name.contains(query, ignoreCase = true) || it.address.contains(query, ignoreCase = true)
            }
            return AppResult.Success(if (hits.isNotEmpty()) hits else demoPoiIndex.take(4))
        }

        val result = withTimeoutOrNull(8_000L) {
            suspendCancellableCoroutine<AppResult<List<PoiCandidate>>> { cont ->
                runCatching {
                    val searchQuery = PoiSearch.Query(query, "", "")
                    searchQuery.pageSize = 6
                    searchQuery.pageNum = 1
                    val poiSearch = PoiSearch(context.applicationContext, searchQuery)
                    poiSearch.setOnPoiSearchListener(object : PoiSearch.OnPoiSearchListener {
                        override fun onPoiSearched(result: PoiResult?, rCode: Int) {
                            if (!cont.isActive) return
                            if (rCode == AMapException.CODE_AMAP_SUCCESS && result != null) {
                                val mapped = result.pois.orEmpty().mapNotNull { item ->
                                    val ll = item.latLonPoint ?: return@mapNotNull null
                                    val wgs = Gcj02Point(ll.latitude, ll.longitude).toWgs84()
                                    PoiCandidate(
                                        name = item.title.orEmpty().ifBlank { query },
                                        address = item.snippet.orEmpty(),
                                        wgs84Point = wgs
                                    )
                                }
                                cont.resume(AppResult.Success(mapped))
                            } else {
                                cont.resume(AppResult.Failure(AppError.Network("高德 POI 搜索失败 (code=$rCode)")))
                            }
                        }

                        override fun onPoiItemSearched(
                            item: com.amap.api.services.core.PoiItem?,
                            rCode: Int
                        ) = Unit
                    })
                    poiSearch.searchPOIAsyn()
                }.onFailure { ex ->
                    if (cont.isActive) {
                        cont.resume(AppResult.Failure(AppError.Unknown("POI 搜索初始化失败: ${ex.message}", ex)))
                    }
                }
            }
        }
        return result ?: AppResult.Failure(AppError.Timeout("高德 POI 搜索超时"))
    }

    suspend fun locateSingleWgs84(context: Context, aircraftFallback: Wgs84Point?): AppResult<Wgs84Point> {
        if (!isRealAmapKeyConfigured(context)) {
            return if (aircraftFallback != null && aircraftFallback.isValid()) {
                AppResult.Success(aircraftFallback)
            } else {
                AppResult.Success(Wgs84Point(34.2007035, 108.8206850))
            }
        }

        val res = withTimeoutOrNull(6_000L) {
            suspendCancellableCoroutine<AppResult<Wgs84Point>> { cont ->
                var client: AMapLocationClient? = null
                runCatching {
                    client = AMapLocationClient(context.applicationContext).apply {
                        setLocationOption(
                            AMapLocationClientOption().apply {
                                locationMode = AMapLocationClientOption.AMapLocationMode.Hight_Accuracy
                                isOnceLocation = true
                                isOnceLocationLatest = true
                            }
                        )
                        setLocationListener { loc ->
                            if (!cont.isActive) return@setLocationListener
                            if (loc != null && loc.errorCode == 0) {
                                val wgs = Gcj02Point(loc.latitude, loc.longitude).toWgs84()
                                cont.resume(AppResult.Success(wgs))
                            } else {
                                if (aircraftFallback != null && aircraftFallback.isValid()) {
                                    cont.resume(AppResult.Success(aircraftFallback))
                                } else {
                                    cont.resume(AppResult.Failure(AppError.Network("定位失败: ${loc?.errorInfo ?: "未知"}")))
                                }
                            }
                            stopLocation()
                            onDestroy()
                        }
                        startLocation()
                    }
                }.onFailure { ex ->
                    if (cont.isActive) {
                        cont.resume(AppResult.Failure(AppError.Unknown("高德定位失败: ${ex.message}", ex)))
                    }
                }
                cont.invokeOnCancellation {
                    runCatching {
                        client?.stopLocation()
                        client?.onDestroy()
                    }
                }
            }
        }
        return res ?: if (aircraftFallback != null && aircraftFallback.isValid()) {
            AppResult.Success(aircraftFallback)
        } else {
            AppResult.Failure(AppError.Timeout("高德定位超时"))
        }
    }

    fun renderOrderPreviewOnAmap(
        aMap: AMap,
        waypointsWgs84: List<Wgs84Point>,
        firePointWgs84: Wgs84Point?
    ) {
        aMap.clear()
        aMap.isTrafficEnabled = false
        val gcjPts = waypointsWgs84.filter { it.isValid() }.map { pt ->
            val gcj = pt.toGcj02()
            LatLng(gcj.latitude, gcj.longitude)
        }
        gcjPts.forEachIndexed { idx, ll ->
            aMap.addMarker(
                MarkerOptions()
                    .position(ll)
                    .title(if (idx == 0) "S 起点" else "WP${idx + 1}")
                    .icon(BitmapDescriptorFactory.defaultMarker(if (idx == 0) BitmapDescriptorFactory.HUE_GREEN else BitmapDescriptorFactory.HUE_AZURE))
            )
        }
        if (gcjPts.size >= 2) {
            aMap.addPolyline(PolylineOptions().apply { gcjPts.forEach { add(it) } }.width(8f).color(Color.parseColor("#00D3FF")))
        }
        val fireGcj = firePointWgs84?.takeIf { it.isValid() }?.toGcj02()?.let { LatLng(it.latitude, it.longitude) }
        if (fireGcj != null) {
            aMap.addMarker(
                MarkerOptions()
                    .position(fireGcj)
                    .title("火点 (WGS84)")
                    .snippet("${firePointWgs84.latitude}, ${firePointWgs84.longitude}")
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
            )?.showInfoWindow()
        }
        val focus = fireGcj ?: gcjPts.firstOrNull() ?: LatLng(34.2007, 108.8207)
        aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(focus, 15f))
    }

    fun renderFirePlanOnAmap(
        aMap: AMap,
        aircraftWgs84: Wgs84Point?,
        firePointWgs84: Wgs84Point?,
        peakPointWgs84: Wgs84Point?,
        peakAslMeters: Double?
    ) {
        aMap.clear()
        val acLl = aircraftWgs84?.takeIf { it.isValid() }?.toGcj02()?.let { LatLng(it.latitude, it.longitude) }
        val fireLl = firePointWgs84?.takeIf { it.isValid() }?.toGcj02()?.let { LatLng(it.latitude, it.longitude) }
        val peakLl = peakPointWgs84?.takeIf { it.isValid() }?.toGcj02()?.let { LatLng(it.latitude, it.longitude) }

        if (acLl != null) {
            aMap.addMarker(
                MarkerOptions()
                    .position(acLl)
                    .title("起飞点 / 飞机")
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_GREEN))
            )
        }
        if (fireLl != null) {
            aMap.addMarker(
                MarkerOptions()
                    .position(fireLl)
                    .title("灭火目标火点")
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_RED))
            )?.showInfoWindow()
        }
        if (peakLl != null) {
            val label = peakAslMeters?.let { String.format(Locale.US, "最高点海拔: %.1fm", it) } ?: "最高点"
            aMap.addMarker(
                MarkerOptions()
                    .position(peakLl)
                    .title(label)
                    .icon(BitmapDescriptorFactory.defaultMarker(BitmapDescriptorFactory.HUE_ORANGE))
            )
        }
        if (acLl != null && fireLl != null) {
            val linePts = listOfNotNull(acLl, peakLl, fireLl)
            aMap.addPolyline(PolylineOptions().apply { linePts.forEach { add(it) } }.width(6f).color(Color.parseColor("#FFCE54")))
        }
        val focus = fireLl ?: acLl ?: LatLng(34.2007, 108.8207)
        aMap.moveCamera(CameraUpdateFactory.newLatLngZoom(focus, 13.5f))
    }

    fun renderEditableWaypointsOnAmap(
        aMap: AMap,
        waypointsWgs84: List<Wgs84Point>,
        selectedIndex: Int
    ): List<Marker> {
        aMap.clear()
        val gcjPts = waypointsWgs84.map { it.toGcj02() }
        val markers = mutableListOf<Marker>()
        val latLngs = gcjPts.map { LatLng(it.latitude, it.longitude) }
        if (latLngs.size >= 2) {
            aMap.addPolyline(PolylineOptions().apply { latLngs.forEach { add(it) } }.width(7f).color(Color.parseColor("#00D3FF")))
        }
        latLngs.forEachIndexed { idx, ll ->
            val hue = when {
                idx == selectedIndex -> BitmapDescriptorFactory.HUE_YELLOW
                idx == 0 -> BitmapDescriptorFactory.HUE_GREEN
                else -> BitmapDescriptorFactory.HUE_AZURE
            }
            val m = aMap.addMarker(
                MarkerOptions()
                    .position(ll)
                    .title(if (idx == 0) "S" else "${idx + 1}")
                    .draggable(true)
                    .icon(BitmapDescriptorFactory.defaultMarker(hue))
            )
            if (m != null) {
                m.`object` = idx
                markers.add(m)
            }
        }
        return markers
    }

    private val demoPoiIndex = listOf(
        PoiCandidate("秦岭北麓林区瞭望塔", "陕西省西安市长安区滦镇", Wgs84Point(34.2007035, 108.8206850)),
        PoiCandidate("南五台国家森林公园", "西安市长安区南五台风景区", Wgs84Point(34.0085200, 108.9589100)),
        PoiCandidate("翠华山林场应急停机坪", "西安市长安区太乙宫翠华山", Wgs84Point(33.9721000, 109.0268000)),
        PoiCandidate("东沟林缘防火检查站", "秦岭北麓东沟山脚", Wgs84Point(34.2089100, 108.8312400)),
        PoiCandidate("太平国家森林公园管理局", "西安市鄠邑区太平峪", Wgs84Point(33.9125000, 108.6654000)),
        PoiCandidate("终南山消防应急前指", "秦岭终南山核心林区", Wgs84Point(34.0412000, 108.8842000))
    )
}
