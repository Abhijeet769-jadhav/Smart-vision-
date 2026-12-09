package com.smartvision.app.navigation

import com.smartvision.app.BuildConfig
import com.smartvision.app.domain.models.DestinationCandidate
import com.smartvision.app.domain.models.GeoPoint
import com.smartvision.app.domain.models.RouteStep
import com.smartvision.app.domain.models.WalkingRoute
import com.smartvision.app.domain.repositories.NavigationRouteProvider
import okhttp3.OkHttpClient
import okhttp3.logging.HttpLoggingInterceptor
import org.json.JSONArray
import org.json.JSONObject
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.Header
import retrofit2.http.POST
import retrofit2.http.Query
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

interface OpenRouteServiceApi {
    @GET("geocode/search")
    suspend fun geocodeSearch(
        @Query("api_key") apiKey: String,
        @Query("text") text: String,
        @Query("focus.point.lat") focusLat: Double?,
        @Query("focus.point.lon") focusLon: Double?,
        @Query("size") size: Int = 5
    ): okhttp3.ResponseBody

    @POST("v2/directions/foot-walking/geojson")
    suspend fun walkingDirections(
        @Header("Authorization") apiKey: String,
        @Body body: Map<String, @JvmSuppressWildcards Any>
    ): okhttp3.ResponseBody
}

/**
 * OpenRouteService pedestrian routing and Pelias geocoding client.
 * Requires ORS_API_KEY configured via local.properties; never commits keys into source.
 */
@Singleton
class OpenRouteServiceClient @Inject constructor() : NavigationRouteProvider {

    override val providerName: String = "OpenRouteService (foot-walking)"
    override val isSimulatedDemo: Boolean = false

    private val api: OpenRouteServiceApi by lazy {
        val logging = HttpLoggingInterceptor().apply {
            level = HttpLoggingInterceptor.Level.BASIC
        }
        val client = OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .addInterceptor(logging)
            .build()

        Retrofit.Builder()
            .baseUrl("https://api.openrouteservice.org/")
            .client(client)
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(OpenRouteServiceApi::class.java)
    }

    fun hasApiKey(): Boolean = BuildConfig.ORS_API_KEY.isNotBlank()

    override suspend fun searchDestinations(
        query: String,
        near: GeoPoint?
    ): Result<List<DestinationCandidate>> = runCatching {
        val key = BuildConfig.ORS_API_KEY
        require(key.isNotBlank()) { "ORS_API_KEY is not configured in local.properties" }

        val raw = api.geocodeSearch(
            apiKey = key,
            text = query,
            focusLat = near?.latitude,
            focusLon = near?.longitude
        ).string()
        parseGeocodeResponse(raw)
    }

    override suspend fun buildWalkingRoute(
        origin: GeoPoint,
        destination: GeoPoint,
        destinationName: String
    ): Result<WalkingRoute> = runCatching {
        val key = BuildConfig.ORS_API_KEY
        require(key.isNotBlank()) { "ORS_API_KEY is not configured in local.properties" }

        val payload = mapOf(
            "coordinates" to listOf(
                listOf(origin.longitude, origin.latitude),
                listOf(destination.longitude, destination.latitude)
            ),
            "instructions" to true,
            "units" to "m"
        )
        val raw = api.walkingDirections(apiKey = key, body = payload).string()
        parseDirectionsGeoJson(raw, destinationName, destination)
    }

    internal fun parseGeocodeResponse(rawJson: String): List<DestinationCandidate> {
        val root = JSONObject(rawJson)
        val features = root.optJSONArray("features") ?: JSONArray()
        val list = mutableListOf<DestinationCandidate>()
        for (i in 0 until features.length()) {
            val feat = features.getJSONObject(i)
            val props = feat.optJSONObject("properties") ?: JSONObject()
            val geom = feat.optJSONObject("geometry") ?: continue
            val coords = geom.optJSONArray("coordinates") ?: continue
            if (coords.length() < 2) continue
            val lon = coords.getDouble(0)
            val lat = coords.getDouble(1)
            val name = props.optString("name").ifBlank { props.optString("label", "Destination") }
            val subtitle = props.optString("label", "")
            val id = props.optString("id", "ors_$i")
            list.add(
                DestinationCandidate(
                    id = id,
                    name = name,
                    subtitle = subtitle,
                    location = GeoPoint(lat, lon),
                    isDemo = false
                )
            )
        }
        return list
    }

    internal fun parseDirectionsGeoJson(
        rawJson: String,
        destinationName: String,
        destinationPoint: GeoPoint
    ): WalkingRoute {
        val root = JSONObject(rawJson)
        val features = root.getJSONArray("features")
        val feature = features.getJSONObject(0)
        val coordsArray = feature.getJSONObject("geometry").getJSONArray("coordinates")
        val polyline = mutableListOf<GeoPoint>()
        for (i in 0 until coordsArray.length()) {
            val pt = coordsArray.getJSONArray(i)
            polyline.add(GeoPoint(latitude = pt.getDouble(1), longitude = pt.getDouble(0)))
        }

        val props = feature.getJSONObject("properties")
        val summary = props.optJSONObject("summary") ?: JSONObject()
        val totalDistance = summary.optDouble("distance", 0.0)
        val totalDuration = summary.optDouble("duration", 0.0)

        val steps = mutableListOf<RouteStep>()
        val segments = props.optJSONArray("segments")
        if (segments != null && segments.length() > 0) {
            val segSteps = segments.getJSONObject(0).optJSONArray("steps") ?: JSONArray()
            for (i in 0 until segSteps.length()) {
                val st = segSteps.getJSONObject(i)
                val wayPoints = st.optJSONArray("way_points")
                val endIdx = if (wayPoints != null && wayPoints.length() >= 2) {
                    wayPoints.getInt(1).coerceIn(0, (polyline.size - 1).coerceAtLeast(0))
                } else 0
                val target = polyline.getOrElse(endIdx) { destinationPoint }
                steps.add(
                    RouteStep(
                        index = i,
                        instruction = st.optString("instruction", "Continue walking"),
                        distanceMeters = st.optDouble("distance", 0.0),
                        durationSeconds = st.optDouble("duration", 0.0),
                        targetPoint = target,
                        maneuverType = st.optInt("type", 0).toString()
                    )
                )
            }
        }

        return WalkingRoute(
            destinationName = destinationName,
            destinationPoint = destinationPoint,
            polyline = polyline,
            steps = steps,
            totalDistanceMeters = totalDistance,
            estimatedDurationSeconds = totalDuration,
            isSimulatedDemo = false,
            providerName = providerName
        )
    }
}
