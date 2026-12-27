package com.routeguard.app.network

import okhttp3.RequestBody
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query
import retrofit2.http.Url

interface RouteGuardApi {
    @POST("api/v1/devices/register")
    suspend fun registerDevice(@Body body: RegisterDeviceRequest): RegisterDeviceResponse

    @GET("api/v1/places/search")
    suspend fun searchPlaces(@Query("q") query: String): PlaceSearchResponse

    @POST("api/v1/routes")
    suspend fun routes(@Body body: RouteRequest): RoutesResponse

    @POST("api/v1/trips")
    suspend fun createTrip(@Body body: CreateTripRequest): CreateTripResponse

    @POST("api/v1/trips/{tripId}/events")
    suspend fun sendEvent(@Path("tripId") tripId: String, @Body body: TripEventRequest): Response<Unit>

    @POST("api/v1/trips/{tripId}/alerts")
    suspend fun sendAlert(@Path("tripId") tripId: String, @Body body: AlertRequest): Response<Unit>

    @GET("api/v1/trips/{tripId}/alerts")
    suspend fun alertStatus(
        @Path("tripId") tripId: String,
        @Query("idempotencyKey") idempotencyKey: String,
    ): Response<AlertStatusResponse>

    @POST("api/v1/trips/{tripId}/evidence/presign")
    suspend fun presignEvidence(
        @Path("tripId") tripId: String,
        @Body body: EvidencePresignRequest,
    ): EvidencePresignResponse

    @PUT
    suspend fun uploadEvidence(
        @Url url: String,
        @Header("Content-Type") contentType: String,
        @Body body: RequestBody,
    ): Response<Unit>

    @DELETE("api/v1/evidence/{evidenceId}")
    suspend fun deleteEvidence(@Path("evidenceId") evidenceId: String): Response<Unit>
}

