package br.com.rotalivre.navigation

import android.content.Context
import br.com.rotalivre.engine.CandidateRoute
import br.com.rotalivre.engine.LatLng
import br.com.rotalivre.engine.RouteProvider
import br.com.rotalivre.engine.RouteRequest
import com.mapbox.api.directions.v5.models.Bearing
import com.mapbox.api.directions.v5.models.Exclude
import com.mapbox.api.directions.v5.models.RouteOptions
import com.mapbox.geojson.Point
import com.mapbox.navigation.base.extensions.applyDefaultNavigationOptions
import com.mapbox.navigation.base.extensions.applyLanguageAndVoiceUnitOptions
import com.mapbox.navigation.base.route.NavigationRoute
import com.mapbox.navigation.base.route.NavigationRouterCallback
import com.mapbox.navigation.base.route.RouterFailure
import com.mapbox.navigation.base.utils.DecodeUtils.completeGeometryToPoints
import com.mapbox.navigation.core.MapboxNavigation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Ponte entre o motor (Kotlin puro) e a Mapbox Directions API via Navigation SDK.
 * As rotas precisam ser pedidas pelo próprio SDK (o v3 não aceita rota montada a partir de JSON),
 * por isso o motor roda no aparelho e só monta o pedido.
 */
class MapboxRouteProvider(
    private val context: Context,
    private val navigation: () -> MapboxNavigation,
    private val requestTimeoutMs: Long = 7_000,
) : RouteProvider {

    private val keys = AtomicInteger(0)
    private val routes = ConcurrentHashMap<Int, NavigationRoute>()

    fun routeFor(key: Int): NavigationRoute? = routes[key]

    fun clear() = routes.clear()

    override suspend fun fetch(request: RouteRequest): List<CandidateRoute> = withTimeout(requestTimeoutMs) {
        val options = buildOptions(request)
        val nav = navigation()
        val result: List<NavigationRoute> = suspendCancellableCoroutine { cont ->
            val id = nav.requestRoutes(options, object : NavigationRouterCallback {
                override fun onRoutesReady(routes: List<NavigationRoute>, routerOrigin: String) {
                    if (cont.isActive) cont.resume(routes)
                }

                override fun onFailure(reasons: List<RouterFailure>, routeOptions: RouteOptions) {
                    val message = reasons.joinToString("; ") { it.message }
                    if (cont.isActive) cont.resumeWithException(IOException(message.ifBlank { "Falha no serviço de rotas" }))
                }

                override fun onCanceled(routeOptions: RouteOptions, routerOrigin: String) {
                    if (cont.isActive) cont.resumeWithException(IOException("Pedido de rota cancelado"))
                }
            })
            cont.invokeOnCancellation { nav.cancelRouteRequest(id) }
        }
        result.map { route ->
            val key = keys.incrementAndGet()
            routes[key] = route
            val geometry = route.directionsRoute.completeGeometryToPoints()
                .map { LatLng(it.latitude(), it.longitude()) }
            CandidateRoute(
                key = key,
                geometry = geometry,
                durationSeconds = route.directionsRoute.duration(),
                distanceMeters = route.directionsRoute.distance(),
            )
        }
    }

    private fun buildOptions(request: RouteRequest): RouteOptions {
        val coordinates = buildList {
            add(request.origin.toPoint())
            request.via.forEach { add(it.toPoint()) }
            add(request.destination.toPoint())
        }
        return RouteOptions.builder()
            .applyDefaultNavigationOptions()
            .applyLanguageAndVoiceUnitOptions(context)
            .language("pt-BR")
            .coordinatesList(coordinates)
            // Alternativas só sem pontos intermediários; o motor valida todas.
            .alternatives(request.via.isEmpty())
            .apply {
                if (request.via.isNotEmpty()) {
                    // Pontos intermediários "silenciosos": guiam o trajeto sem criar paradas.
                    waypointIndicesList(listOf(0, coordinates.size - 1))
                }
                request.originBearing?.let { angle ->
                    val bearings = MutableList<Bearing?>(coordinates.size) { null }
                    bearings[0] = Bearing.builder().angle(angle).degrees(45.0).build()
                    bearingsList(bearings)
                }
                if (request.exclusions.isNotEmpty()) {
                    excludeObject(Exclude.builder().points(request.exclusions.map { it.toPoint() }).build())
                }
            }
            .build()
    }

    private fun LatLng.toPoint(): Point = Point.fromLngLat(lng, lat)
}
