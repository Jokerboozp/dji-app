package com.dji.fireops.network.http

import kotlinx.serialization.json.JsonElement
import okhttp3.MultipartBody
import okhttp3.RequestBody
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Part
import retrofit2.http.Path
import retrofit2.http.Query

/**
 * Compatibility contract for all 11 retained HTTP REST / Multipart endpoints.
 * Real-time telemetry and remote flight control moved exclusively to EMQX MQTT 5.0.
 */
interface OpenApiService {

    @GET("open/task/getTaskOrderList")
    suspend fun getTaskOrderList(
        @Query("controlId") controlId: String
    ): ApiResponseDto<List<TaskOrderDto>>

    @GET("open/getRouteById/{routeId}")
    suspend fun getRouteById(
        @Path("routeId") routeId: String
    ): ApiResponseDto<RouteDetailDto>

    @PUT("open/updatePilotInfo")
    suspend fun updatePilotInfo(
        @Body body: UpdatePilotRequestDto
    ): ApiResponseDto<JsonElement?>

    @POST("open/task/updateStatus")
    suspend fun updateOrderStatus(
        @Body body: UpdateOrderStatusRequestDto
    ): ApiResponseDto<JsonElement?>

    @POST("open/task/newFlight")
    suspend fun newFlight(
        @Body body: NewFlightRequestDto
    ): ApiResponseDto<JsonElement?>

    @GET("open/targets")
    suspend fun getTargets(
        @Query("orderId") orderId: String
    ): ApiResponseDto<List<FireTargetDto>>

    @POST("open/task/addTarget")
    suspend fun addTarget(
        @Body body: AddTargetRequestDto
    ): ApiResponseDto<JsonElement?>

    @GET("open/dict/data/type/{dictType}")
    suspend fun getDictData(
        @Path("dictType") dictType: String
    ): ApiResponseDto<List<DictItemDto>>

    @Multipart
    @POST("open/uploadFile")
    suspend fun uploadAlarmFiles(
        @Part files: MultipartBody.Part
    ): ApiResponseDto<List<UploadFileItemDto>>

    @POST("open/addAlarm")
    suspend fun addAlarm(
        @Body body: AddAlarmRequestDto
    ): ApiResponseDto<JsonElement?>

    @Multipart
    @POST("open/rcUploadRoute")
    suspend fun rcUploadRoute(
        @Part file: MultipartBody.Part,
        @Part("routeName") routeName: RequestBody,
        @Part("orderId") orderId: RequestBody
    ): ApiResponseDto<JsonElement?>
}
