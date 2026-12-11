package com.dji.fireops.data

import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.DictItem
import com.dji.fireops.domain.model.EndOrderRequest
import com.dji.fireops.domain.model.FireTarget
import com.dji.fireops.domain.model.OrderStatus
import com.dji.fireops.domain.model.PeakInfo
import com.dji.fireops.domain.model.RouteDetail
import com.dji.fireops.domain.model.TaskOrder
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.domain.port.OrderGatewayPort
import com.dji.fireops.domain.port.PreferencesPort
import com.dji.fireops.network.http.AddAlarmRequestDto
import com.dji.fireops.network.http.AddTargetRequestDto
import com.dji.fireops.network.http.ApiResponseDto
import com.dji.fireops.network.http.DomainMappers
import com.dji.fireops.network.http.NewFlightRequestDto
import com.dji.fireops.network.http.OpenApiService
import com.dji.fireops.network.http.UpdateOrderStatusRequestDto
import com.dji.fireops.network.http.UpdatePilotRequestDto
import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import retrofit2.HttpException
import timber.log.Timber
import java.io.File
import java.io.IOException
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLException

/**
 * Unified repository routing REST calls either to real Retrofit OpenApiService
 * or the local DemoOrderDataSource when Demo mode is active.
 */
@Singleton
class OrderRepository @Inject constructor(
    private val api: OpenApiService,
    private val demoDataSource: DemoOrderDataSource,
    private val preferences: PreferencesPort
) : OrderGatewayPort {
    private val isDemo: Boolean
        get() = preferences.config.value.demoModeEnabled

    override suspend fun getTaskOrderList(rcSn: String): AppResult<List<TaskOrder>> = safeCall("getTaskOrderList") {
        if (isDemo) {
            return@safeCall demoDataSource.getOrders()
        }
        val resp = api.getTaskOrderList(rcSn)
        unwrapBusinessData(resp).orEmpty().mapNotNull { DomainMappers.mapTaskOrder(it) }
    }

    override suspend fun getRouteById(routeId: String): AppResult<RouteDetail> = safeCall("getRouteById") {
        if (isDemo) {
            return@safeCall demoDataSource.getRouteById(routeId)
                ?: throw BusinessException(404, "本地模拟航线 $routeId 不存在")
        }
        val dto = unwrapBusinessData(api.getRouteById(routeId))
            ?: throw BusinessException(null, "服务端未返回航线数据")
        DomainMappers.mapRouteDetail(dto)
            ?: throw BusinessException(null, "航线 GeoJSON 数据缺失")
    }

    override suspend fun updatePilotInfo(orderId: String, pilotId: String): AppResult<Unit> = safeCall("updatePilotInfo") {
        if (isDemo) {
            demoDataSource.updatePilot(orderId, pilotId)
            return@safeCall Unit
        }
        // Must send pilotIds as List<String>
        val resp = api.updatePilotInfo(UpdatePilotRequestDto(id = orderId, pilotIds = listOf(pilotId)))
        ensureBusinessSuccess(resp)
    }

    override suspend fun markOrderExecuting(orderId: String): AppResult<Unit> = safeCall("markOrderExecuting") {
        if (isDemo) {
            demoDataSource.updateOrderStatus(orderId, OrderStatus.EXECUTING)
            return@safeCall Unit
        }
        val resp = api.updateOrderStatus(
            UpdateOrderStatusRequestDto(id = orderId, status = OrderStatus.EXECUTING.raw)
        )
        ensureBusinessSuccess(resp)
    }

    override suspend fun endOrder(request: EndOrderRequest, simulateOfflineFailure: Boolean): AppResult<Unit> =
        safeCall("endOrder") {
            if (simulateOfflineFailure) {
                throw IOException("模拟断网：结单请求暂存本地待同步队列")
            }
            if (isDemo) {
                demoDataSource.updateOrderStatus(request.orderId, OrderStatus.ENDED, request)
                return@safeCall Unit
            }
            val resp = api.updateOrderStatus(
                UpdateOrderStatusRequestDto(
                    id = request.orderId,
                    status = OrderStatus.ENDED.raw,
                    endStatus = request.endStatus,
                    endAnomalousReason = request.endAnomalousReason?.takeIf { it.isNotBlank() },
                    fireballCount = request.fireballCount?.takeIf { it.isNotBlank() },
                    waterBagCount = request.waterBagCount?.takeIf { it.isNotBlank() }
                )
            )
            ensureBusinessSuccess(resp)
        }

    override suspend fun newFlight(
        orderId: String,
        firePoint: Wgs84Point?,
        flightSpeedMps: Double?,
        peakInfo: PeakInfo?
    ): AppResult<Unit> = safeCall("newFlight") {
        if (isDemo) {
            demoDataSource.newFlight(orderId)
            return@safeCall Unit
        }
        val resp = api.newFlight(
            NewFlightRequestDto(
                orderId = orderId,
                firePointLongitude = firePoint?.longitude?.toString().orEmpty(),
                firePointLatitude = firePoint?.latitude?.toString().orEmpty(),
                flightSpeed = flightSpeedMps?.toString().orEmpty(),
                maxAltitude = peakInfo?.peakAltitudeAsl?.meters?.toString().orEmpty(),
                peakLatitude = peakInfo?.location?.latitude?.toString().orEmpty(),
                peakLongitude = peakInfo?.location?.longitude?.toString().orEmpty()
            )
        )
        ensureBusinessSuccess(resp)
    }

    override suspend fun getTargets(orderId: String): AppResult<List<FireTarget>> = safeCall("getTargets") {
        if (isDemo) {
            return@safeCall demoDataSource.getTargets(orderId)
        }
        val resp = api.getTargets(orderId)
        unwrapBusinessData(resp).orEmpty().mapNotNull { DomainMappers.mapFireTarget(it) }
    }

    override suspend fun addTarget(orderId: String, point: Wgs84Point): AppResult<Unit> = safeCall("addTarget") {
        if (isDemo) {
            demoDataSource.addTarget(orderId, point)
            return@safeCall Unit
        }
        val resp = api.addTarget(
            AddTargetRequestDto(
                orderId = orderId,
                longitude = String.format(Locale.US, "%.8f", point.longitude),
                latitude = String.format(Locale.US, "%.8f", point.latitude)
            )
        )
        ensureBusinessSuccess(resp)
    }

    override suspend fun getDictData(dictType: String): AppResult<List<DictItem>> = safeCall("getDictData:$dictType") {
        if (isDemo) {
            return@safeCall demoDataSource.getDict(dictType)
        }
        val resp = api.getDictData(dictType)
        unwrapBusinessData(resp).orEmpty().mapNotNull { DomainMappers.mapDictItem(it) }
    }

    override suspend fun uploadAlarmImageAndSubmit(
        imageFile: File,
        orderId: String,
        manualTypeValue: String,
        targetPoint: Wgs84Point
    ): AppResult<Unit> = safeCall("submitManualAlarm") {
        if (isDemo) {
            demoDataSource.uploadAlarmImage()
            demoDataSource.addAlarm()
            return@safeCall Unit
        }
        val mimeType = if (imageFile.name.endsWith(".jpg", ignoreCase = true) ||
            imageFile.name.endsWith(".jpeg", ignoreCase = true)
        ) {
            "image/jpeg"
        } else {
            "image/png"
        }
        val body = imageFile.asRequestBody(mimeType.toMediaType())
        // Must use plural part name "files"
        val part = MultipartBody.Part.createFormData("files", imageFile.name, body)
        val uploadResp = api.uploadAlarmFiles(part)
        val fileId = unwrapBusinessData(uploadResp)?.firstOrNull()?.id
            ?.takeIf { it.isNotBlank() }
            ?: throw BusinessException(null, "图片上传成功但未返回 fileId")

        val alarmResp = api.addAlarm(
            AddAlarmRequestDto(
                orderId = orderId,
                manualType = manualTypeValue,
                alarmImage = fileId,
                longitude = String.format(Locale.US, "%.8f", targetPoint.longitude),
                latitude = String.format(Locale.US, "%.8f", targetPoint.latitude)
            )
        )
        ensureBusinessSuccess(alarmResp)
    }

    override suspend fun uploadKmlRoute(
        kmlFile: File,
        routeName: String,
        orderId: String,
        waypointsForDemo: List<Wgs84Point>
    ): AppResult<Unit> = safeCall("rcUploadRoute") {
        if (isDemo) {
            demoDataSource.uploadKmlRoute(orderId, routeName, waypointsForDemo)
            return@safeCall Unit
        }
        val fileBody = kmlFile.asRequestBody("application/vnd.google-earth.kml+xml".toMediaType())
        // Must use singular part name "file"
        val filePart = MultipartBody.Part.createFormData("file", kmlFile.name, fileBody)
        val textType = "text/plain".toMediaType()
        val resp = api.rcUploadRoute(
            file = filePart,
            routeName = routeName.toRequestBody(textType),
            orderId = orderId.toRequestBody(textType)
        )
        ensureBusinessSuccess(resp)
    }

    private fun <T> unwrapBusinessData(resp: ApiResponseDto<T>): T? {
        if (resp.code != 200) {
            throw BusinessException(resp.code, resp.msg ?: "业务接口返回错误 (code=${resp.code})")
        }
        return resp.data
    }

    private fun ensureBusinessSuccess(resp: ApiResponseDto<*>) {
        if (resp.code != 200) {
            throw BusinessException(resp.code, resp.msg ?: "业务接口返回错误 (code=${resp.code})")
        }
    }

    private suspend inline fun <T> safeCall(opName: String, crossinline block: suspend () -> T): AppResult<T> {
        return try {
            AppResult.Success(block())
        } catch (ex: BusinessException) {
            Timber.w("HTTP business failure [%s]: code=%s msg=%s", opName, ex.code, ex.message)
            AppResult.Failure(AppError.Business(ex.code, ex.message ?: "业务失败"))
        } catch (ex: SSLException) {
            Timber.e(ex, "TLS failure [%s]", opName)
            AppResult.Failure(AppError.Tls("内网 TLS 证书校验失败：${ex.message}", ex))
        } catch (ex: HttpException) {
            Timber.e(ex, "HTTP %d failure [%s]", ex.code(), opName)
            AppResult.Failure(AppError.Http(ex.code(), "HTTP ${ex.code()}: ${ex.message()}", ex))
        } catch (ex: SerializationException) {
            Timber.e(ex, "JSON parse failure [%s]", opName)
            AppResult.Failure(AppError.Serialization("服务端响应 JSON 解析失败", ex))
        } catch (ex: IOException) {
            Timber.e(ex, "Network IO failure [%s]", opName)
            AppResult.Failure(AppError.Network("网络连接失败：${ex.message ?: "请检查网络或切换演示模式"}", ex))
        } catch (ex: Throwable) {
            Timber.e(ex, "Unexpected failure [%s]", opName)
            AppResult.Failure(AppError.Unknown(ex.message ?: "未知错误", ex))
        }
    }

    private class BusinessException(val code: Int?, message: String) : Exception(message)
}
