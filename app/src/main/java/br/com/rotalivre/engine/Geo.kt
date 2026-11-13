package br.com.rotalivre.engine

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Coordenada geográfica. Independente de Android e de Mapbox para poder ser testada na JVM. */
data class LatLng(val lat: Double, val lng: Double)

data class PathProjection(
    val point: LatLng,
    val distanceMeters: Double,
    val segmentIndex: Int,
    val t: Double,
)

/** Geometria portada de `src/lib/geo.ts` do Rota Livre web. */
object Geo {
    private const val EARTH_RADIUS_M = 6371008.8
    private const val DEG = PI / 180.0

    fun haversineMeters(a: LatLng, b: LatLng): Double {
        val dLat = (b.lat - a.lat) * DEG
        val dLng = (b.lng - a.lng) * DEG
        val lat1 = a.lat * DEG
        val lat2 = b.lat * DEG
        val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLng / 2) * sin(dLng / 2)
        return 2 * EARTH_RADIUS_M * asin(min(1.0, sqrt(h)))
    }

    private fun projectLocal(p: LatLng, ref: LatLng): Pair<Double, Double> {
        val cosLat = cos(ref.lat * DEG)
        return Pair(
            (p.lng - ref.lng) * DEG * EARTH_RADIUS_M * cosLat,
            (p.lat - ref.lat) * DEG * EARTH_RADIUS_M,
        )
    }

    private fun unprojectLocal(x: Double, y: Double, ref: LatLng): LatLng {
        val cosLat = cos(ref.lat * DEG)
        return LatLng(
            ref.lat + (y / EARTH_RADIUS_M) / DEG,
            ref.lng + (x / (EARTH_RADIUS_M * cosLat)) / DEG,
        )
    }

    fun projectOnSegment(p: LatLng, a: LatLng, b: LatLng): PathProjection {
        val (px, py) = projectLocal(p, a)
        val (bx, by) = projectLocal(b, a)
        val len2 = bx * bx + by * by
        if (len2 == 0.0) return PathProjection(a, haversineMeters(p, a), 0, 0.0)
        val t = ((px * bx + py * by) / len2).coerceIn(0.0, 1.0)
        val projected = unprojectLocal(bx * t, by * t, a)
        return PathProjection(projected, haversineMeters(p, projected), 0, t)
    }

    fun projectOnPath(p: LatLng, path: List<LatLng>): PathProjection {
        if (path.isEmpty()) return PathProjection(p, 0.0, 0, 0.0)
        var best = PathProjection(path[0], haversineMeters(p, path[0]), 0, 0.0)
        for (i in 0 until path.size - 1) {
            val seg = projectOnSegment(p, path[i], path[i + 1])
            if (seg.distanceMeters < best.distanceMeters) {
                best = seg.copy(segmentIndex = i)
            }
        }
        return best
    }

    fun distanceToPathMeters(p: LatLng, path: List<LatLng>): Double = projectOnPath(p, path).distanceMeters

    fun pathLengthMeters(path: List<LatLng>): Double {
        var total = 0.0
        for (i in 0 until path.size - 1) total += haversineMeters(path[i], path[i + 1])
        return total
    }

    fun bearingDegrees(a: LatLng, b: LatLng): Double {
        val lat1 = a.lat * DEG
        val lat2 = b.lat * DEG
        val dLng = (b.lng - a.lng) * DEG
        val y = sin(dLng) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLng)
        return (atan2(y, x) / DEG + 360.0) % 360.0
    }

    fun offsetPoint(origin: LatLng, meters: Double, bearing: Double): LatLng {
        val b = bearing * DEG
        return unprojectLocal(sin(b) * meters, cos(b) * meters, origin)
    }
}
