package com.dji.fireops

import com.dji.fireops.data.DemoOrderDataSource
import com.dji.fireops.data.OrderRepository
import com.dji.fireops.domain.model.AppConfig
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.AslAltitudeMeters
import com.dji.fireops.domain.model.EndOrderRequest
import com.dji.fireops.domain.model.PeakInfo
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.network.http.AddAlarmRequestDto
import com.dji.fireops.network.http.AddTargetRequestDto
import com.dji.fireops.network.http.ApiResponseDto
import com.dji.fireops.network.http.DictItemDto
import com.dji.fireops.network.http.DynamicBaseUrlInterceptor
import com.dji.fireops.network.http.FireTargetDto
import com.dji.fireops.network.http.NewFlightRequestDto
import com.dji.fireops.network.http.OpenApiService
import com.dji.fireops.network.http.RouteDetailDto
import com.dji.fireops.network.http.TaskOrderDto
import com.dji.fireops.network.http.UpdateOrderStatusRequestDto
import com.dji.fireops.network.http.UpdatePilotRequestDto
import com.dji.fireops.network.http.UploadFileItemDto
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Locale
import java.util.concurrent.TimeUnit

class OrderRepositoryAndInterceptorTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    @Test
    fun dynamicBaseUrlInterceptor_rewrites_only_placeholder_host_preserving_path_and_query() {
        val interceptor = DynamicBaseUrlInterceptor { "https://10.20.30.40:9443/prod-api" }
        var seenUrl: String? = null

        val apiReq = Request.Builder()
            .url("${DynamicBaseUrlInterceptor.PLACEHOLDER_BASE_URL}open/task/getTaskOrderList?controlId=RC-9")
            .build()
        interceptor.intercept(FakeChain(apiReq) { seenUrl = it.url.toString() })
        assertEquals(
            "https://10.20.30.40:9443/prod-api/open/task/getTaskOrderList?controlId=RC-9",
            seenUrl
        )

        val externalReq = Request.Builder()
            .url("https://cdn.example.com/images/alarm_01.jpg")
            .build()
        interceptor.intercept(FakeChain(externalReq) { seenUrl = it.url.toString() })
        assertEquals("https://cdn.example.com/images/alarm_01.jpg", seenUrl)
    }

    @Test
    fun orderRepository_contracts_unwrap_pilotIds_mime_and_us_locale() = runTest {
        val api = FakeOpenApiService(json)
        val prefs = FakePreferencesPort(AppConfig.DEFAULT.copy(demoModeEnabled = false))
        val repo = OrderRepository(api, DemoOrderDataSource(), prefs)

        // 1) Task list success vs business error code=500
        val okOrders = repo.getTaskOrderList("RC-01")
        assertTrue(okOrders is AppResult.Success)
        assertEquals("O-99", (okOrders as AppResult.Success).data.single().id)

        api.nextOrderListCode = 500
        val failedOrders = repo.getTaskOrderList("RC-01")
        assertTrue(failedOrders is AppResult.Failure)
        assertTrue((failedOrders as AppResult.Failure).error is AppError.Business)

        // 2) updatePilotInfo sends pilotIds as List<String>
        val pilotRes = repo.updatePilotInfo("O-99", "P-7")
        assertTrue(pilotRes is AppResult.Success)
        assertEquals(listOf("P-7"), api.lastPilotReq?.pilotIds)

        // 3) addTarget formats coordinates under Locale.US even when JVM locale uses decimal commas
        val prevLocale = Locale.getDefault()
        Locale.setDefault(Locale.FRANCE)
        val tempDir = Files.createTempDirectory("fireops-repo-test").toFile()
        try {
            val targetRes = repo.addTarget("O-99", Wgs84Point(34.20592, 108.82641))
            assertTrue(targetRes is AppResult.Success)
            assertEquals("108.82641000", api.lastTargetReq?.longitude)
            assertEquals("34.20592000", api.lastTargetReq?.latitude)

            // 4) newFlight formats numeric payloads properly
            val nfRes = repo.newFlight(
                "O-99",
                Wgs84Point(34.20592, 108.82641),
                11.5,
                PeakInfo(Wgs84Point(34.204, 108.825), AslAltitudeMeters(780.5))
            )
            assertTrue(nfRes is AppResult.Success)
            assertEquals("780.5", api.lastNewFlightReq?.maxAltitude)
            assertEquals("11.5", api.lastNewFlightReq?.flightSpeed)

            // 5) uploadAlarmImageAndSubmit sends JPG content-type & part "files", then addAlarm with returned fileId
            val jpg = tempDir.resolve("snap.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val alarmRes = repo.uploadAlarmImageAndSubmit(jpg, "O-99", "2", Wgs84Point(34.201, 108.821))
            assertTrue(alarmRes is AppResult.Success)
            assertEquals("FILE-777", api.lastAlarmReq?.alarmImage)
            assertEquals("image/jpeg", api.lastUploadedContentType)
            assertTrue(api.lastUploadPartDisposition?.contains("name=\"files\"") == true)
        } finally {
            Locale.setDefault(prevLocale)
            tempDir.deleteRecursively()
        }

        // 6) Offline end simulation fails cleanly with Network error
        val offlineEnd = repo.endOrder(EndOrderRequest("O-99", "0"), simulateOfflineFailure = true)
        assertTrue(offlineEnd is AppResult.Failure)
        assertTrue((offlineEnd as AppResult.Failure).error is AppError.Network)
    }

    private class FakeChain(
        private val req: Request,
        private val onProceed: (Request) -> Unit
    ) : Interceptor.Chain {
        private val dummyClient = OkHttpClient()
        override fun request(): Request = req
        override fun proceed(request: Request): Response {
            onProceed(request)
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("{}".toResponseBody("application/json".toMediaType()))
                .build()
        }

        override fun connection(): Connection? = null
        override fun call(): Call = dummyClient.newCall(req)
        override fun connectTimeoutMillis(): Int = 10_000
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun readTimeoutMillis(): Int = 10_000
        override fun withReadTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
        override fun writeTimeoutMillis(): Int = 10_000
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit): Interceptor.Chain = this
    }

    private class FakeOpenApiService(private val json: Json) : OpenApiService {
        var nextOrderListCode = 200
        var lastPilotReq: UpdatePilotRequestDto? = null
        var lastTargetReq: AddTargetRequestDto? = null
        var lastNewFlightReq: NewFlightRequestDto? = null
        var lastAlarmReq: AddAlarmRequestDto? = null
        var lastUploadedContentType: String? = null
        var lastUploadPartDisposition: String? = null

        override suspend fun getTaskOrderList(controlId: String): ApiResponseDto<List<TaskOrderDto>> {
            val dto = json.decodeFromString<TaskOrderDto>(
                """{"id":"O-99","code":"ORD-99","name":"真实巡检","status":"UNEXECUTED","droneCode":"D-9"}"""
            )
            return ApiResponseDto(code = nextOrderListCode, msg = "ok", data = listOf(dto))
        }

        override suspend fun getRouteById(routeId: String): ApiResponseDto<RouteDetailDto> {
            val dto = json.decodeFromString<RouteDetailDto>(
                """{"id":"$routeId","name":"R","geoJson":"{\"type\":\"Point\",\"coordinates\":[108.8,34.2]}"}"""
            )
            return ApiResponseDto(code = 200, msg = "ok", data = dto)
        }

        override suspend fun updatePilotInfo(body: UpdatePilotRequestDto): ApiResponseDto<JsonElement?> {
            lastPilotReq = body
            return ApiResponseDto(code = 200, msg = "ok", data = JsonNull)
        }

        override suspend fun updateOrderStatus(body: UpdateOrderStatusRequestDto): ApiResponseDto<JsonElement?> =
            ApiResponseDto(code = 200, msg = "ok", data = JsonNull)

        override suspend fun newFlight(body: NewFlightRequestDto): ApiResponseDto<JsonElement?> {
            lastNewFlightReq = body
            return ApiResponseDto(code = 200, msg = "ok", data = JsonNull)
        }

        override suspend fun getTargets(orderId: String): ApiResponseDto<List<FireTargetDto>> =
            ApiResponseDto(code = 200, msg = "ok", data = emptyList())

        override suspend fun addTarget(body: AddTargetRequestDto): ApiResponseDto<JsonElement?> {
            lastTargetReq = body
            return ApiResponseDto(code = 200, msg = "ok", data = JsonNull)
        }

        override suspend fun getDictData(dictType: String): ApiResponseDto<List<DictItemDto>> =
            ApiResponseDto(code = 200, msg = "ok", data = emptyList())

        override suspend fun uploadAlarmFiles(files: MultipartBody.Part): ApiResponseDto<List<UploadFileItemDto>> {
            lastUploadedContentType = files.body.contentType()?.toString()
            lastUploadPartDisposition = files.headers?.get("Content-Disposition")
            val item = json.decodeFromString<UploadFileItemDto>("""{"id":"FILE-777"}""")
            return ApiResponseDto(code = 200, msg = "ok", data = listOf(item))
        }

        override suspend fun addAlarm(body: AddAlarmRequestDto): ApiResponseDto<JsonElement?> {
            lastAlarmReq = body
            return ApiResponseDto(code = 200, msg = "ok", data = JsonNull)
        }

        override suspend fun rcUploadRoute(
            file: MultipartBody.Part,
            routeName: RequestBody,
            orderId: RequestBody
        ): ApiResponseDto<JsonElement?> = ApiResponseDto(code = 200, msg = "ok", data = JsonNull)
    }
}
