package com.cobra.dev1new.domain

import java.time.Duration
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

private const val EARTH_RADIUS_METERS = 6_371_000.0

/** Location values normalized at the Android boundary; accuracy is null if the provider omitted it. */
data class GeoFix(
    val latitude: Double,
    val longitude: Double,
    val accuracyMeters: Float?,
    val speedKmh: Float,
    val elapsedRealtimeMillis: Long
)

data class RouteProjection(
    val segmentIndex: Int,
    val fraction: Double,
    val distanceMeters: Double,
    val progressMeters: Double,
    val routeLengthMeters: Double
) {
    /**
     * Converts a point on the physical route into one of the small number of
     * user-facing progress milestones.  The route may contain many dense GPS
     * recording points, while the screen deliberately keeps only a few
     * readable areas (for KTX: five intervals / six labels).  Segment index
     * cannot be used here: after the recording became denser it reached the
     * final display label within the first few physical segments.
     */
    fun stopIndex(stopCount: Int): Int =
        when {
            stopCount <= 1 || routeLengthMeters <= 0.0 -> 0
            else -> ((progressMeters / routeLengthMeters)
                .coerceIn(0.0, 1.0) * (stopCount - 1)).toInt()
                .coerceIn(0, stopCount - 1)
        }
}

/**
 * Geometry converts a GPS fix into a route position. It owns neither boarding
 * state nor user-facing wording; keep those contracts in TransitGpsRules,
 * JourneyReducer, MainActivity and TransitNotificationFactory respectively.
 */
object RouteGeometry {
    fun project(points: List<GeoPoint>, latitude: Double, longitude: Double): RouteProjection? {
        if (points.size < 2) return null
        var cumulative = 0.0
        var best: RouteProjection? = null
        points.zipWithNext().forEachIndexed { index, (start, end) ->
            val segmentLength = distance(start.latitude, start.longitude, end.latitude, end.longitude)
            if (segmentLength <= 0.01) return@forEachIndexed
            val meanLatitude = Math.toRadians((start.latitude + end.latitude + latitude) / 3.0)
            val scaleX = cos(meanLatitude) * 111_320.0
            val scaleY = 111_320.0
            val ax = start.longitude * scaleX
            val ay = start.latitude * scaleY
            val bx = end.longitude * scaleX
            val by = end.latitude * scaleY
            val px = longitude * scaleX
            val py = latitude * scaleY
            val dx = bx - ax
            val dy = by - ay
            val denominator = dx * dx + dy * dy
            val fraction = (((px - ax) * dx + (py - ay) * dy) / denominator).coerceIn(0.0, 1.0)
            val projectedLatitude = start.latitude + (end.latitude - start.latitude) * fraction
            val projectedLongitude = start.longitude + (end.longitude - start.longitude) * fraction
            val crossTrack = distance(latitude, longitude, projectedLatitude, projectedLongitude)
            val along = cumulative + segmentLength * fraction
            val candidate = RouteProjection(index, fraction, crossTrack, along, 0.0)
            if (best == null || candidate.distanceMeters < best.distanceMeters ||
                (candidate.distanceMeters == best.distanceMeters && candidate.progressMeters > best.progressMeters)
            ) best = candidate
            cumulative += segmentLength
        }
        val selected = best ?: return null
        return selected.copy(routeLengthMeters = cumulative)
    }

    fun distance(aLat: Double, aLon: Double, bLat: Double, bLon: Double): Double {
        val lat1 = Math.toRadians(aLat)
        val lat2 = Math.toRadians(bLat)
        val dLat = lat2 - lat1
        val dLon = Math.toRadians(bLon - aLon)
        val h = sin(dLat / 2) * sin(dLat / 2) +
            cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
        return 2 * EARTH_RADIUS_METERS * atan2(sqrt(h), sqrt((1 - h).coerceAtLeast(0.0)))
    }
}

data class BusBoardingProbe(val firstFix: GeoFix, val firstProjection: RouteProjection)
data class KtxBoardingProbe(val journeyId: JourneyId, val firstFix: GeoFix)

object TransitGpsRules {
    private const val BUS_MAX_ACCURACY_METERS = 80.0f
    private const val BUS_ROUTE_CORRIDOR_METERS = 250.0
    private const val DONGDAEGU_TRANSFER_RADIUS_METERS = 500.0
    private const val DONGDAEGU_TRANSFER_MAX_ACCURACY_METERS = 100.0f
    private const val BUS_MIN_OBSERVATION_MILLIS = 7_000L
    private const val BUS_MIN_FORWARD_METERS = 30.0
    private const val BUS_MIN_PHYSICAL_METERS = 30.0
    private const val BUS_MIN_SPEED_KMH = 10.0f
    private const val BUS_DESTINATION_RADIUS_METERS = 140.0
    const val BUS_POST_STOP_ADVANCE_METERS = 50.0

    /**
     * A bus stop is considered passed only after the route projection is 50m
     * beyond it.  The returned value is the last confirmed-passed stop, so
     * -1 keeps the boarding/origin stop visible before the first 50m.
     */
    fun confirmedBusPassedStopIndex(
        points: List<GeoPoint>,
        projection: RouteProjection
    ): Int {
        if (points.size < 2) return -1
        val segment = projection.segmentIndex.coerceIn(0, points.lastIndex - 1)
        val segmentLength = RouteGeometry.distance(
            points[segment].latitude, points[segment].longitude,
            points[segment + 1].latitude, points[segment + 1].longitude
        )
        val passed = if (segmentLength * projection.fraction >= BUS_POST_STOP_ADVANCE_METERS) {
            segment
        } else {
            segment - 1
        }
        return passed.coerceIn(-1, points.lastIndex - 1)
    }

    fun canStartBusProbe(fix: GeoFix, projection: RouteProjection): Boolean =
        fix.accuracyMeters != null && fix.accuracyMeters <= BUS_MAX_ACCURACY_METERS &&
            projection.distanceMeters <= BUS_ROUTE_CORRIDOR_METERS

    fun confirmsBusBoarding(probe: BusBoardingProbe, fix: GeoFix, projection: RouteProjection): Boolean {
        val elapsed = fix.elapsedRealtimeMillis - probe.firstFix.elapsedRealtimeMillis
        if (elapsed < BUS_MIN_OBSERVATION_MILLIS) return false
        val accuracyOk = fix.accuracyMeters != null && fix.accuracyMeters <= BUS_MAX_ACCURACY_METERS
        val routeOk = projection.distanceMeters <= BUS_ROUTE_CORRIDOR_METERS
        val forwardOk = projection.progressMeters - probe.firstProjection.progressMeters >= BUS_MIN_FORWARD_METERS
        val physicalMovement = RouteGeometry.distance(
            probe.firstFix.latitude, probe.firstFix.longitude, fix.latitude, fix.longitude
        )
        val movementOk = physicalMovement >= BUS_MIN_PHYSICAL_METERS
        val speedOk = probe.firstFix.speedKmh >= BUS_MIN_SPEED_KMH || fix.speedKmh >= BUS_MIN_SPEED_KMH
        return accuracyOk && routeOk && forwardOk && movementOk && speedOk
    }

    fun isAccurateBusDestinationFix(fix: GeoFix, destination: GeoPoint): Boolean {
        val accuracy = fix.accuracyMeters ?: return false
        return accuracy <= BUS_MAX_ACCURACY_METERS &&
            RouteGeometry.distance(fix.latitude, fix.longitude, destination.latitude, destination.longitude) <= BUS_DESTINATION_RADIUS_METERS
    }

    /**
     * The return Donggu4 ride is a two-stop transfer leg. Dev-1 allows one
     * accurate fix only after Songjeong Bridge and in the final route half,
     * within 140 m of Songjeong Triangle 3 or Ansim Exit 1.
     */
    fun isReturnDonggu4TransferFix(
        fix: GeoFix,
        projection: RouteProjection,
        stopCount: Int,
        destination: GeoPoint,
        ansimExit: GeoPoint
    ): Boolean {
        if (stopCount < 3 || projection.segmentIndex < 1 ||
            projection.segmentIndex < stopCount - 2 || projection.fraction < 0.5
        ) return false
        val accuracy = fix.accuracyMeters
        if (accuracy != null && accuracy > BUS_MAX_ACCURACY_METERS) return false
        val destinationDistance = RouteGeometry.distance(
            fix.latitude, fix.longitude, destination.latitude, destination.longitude
        )
        val exitDistance = RouteGeometry.distance(
            fix.latitude, fix.longitude, ansimExit.latitude, ansimExit.longitude
        )
        return minOf(destinationDistance, exitDistance) <= BUS_DESTINATION_RADIUS_METERS
    }

    /**
     * KTX auto boarding requires the configured travel-time window, a fix close
     * to the configured Daejeon↔Dongdaegu KTX route, and a speed of at least
     * 20 km/h. GPS accuracy must not block boarding.
     */
    fun isKtxBoardingFix(
        fix: GeoFix,
        distanceFromKtxRouteMeters: Double?,
        nowEpochMillis: Long,
        departureEpochMillis: Long?,
        arrivalEpochMillis: Long?
    ): Boolean =
        departureEpochMillis != null && arrivalEpochMillis != null &&
            nowEpochMillis >= departureEpochMillis && nowEpochMillis < arrivalEpochMillis &&
            distanceFromKtxRouteMeters != null &&
            distanceFromKtxRouteMeters <= KTX_BOARDING_ROUTE_RADIUS_METERS &&
            fix.speedKmh >= 20.0f

    /**
     * One bad station-side speed reading must not board KTX.  The next
     * qualifying reading is accepted only after a normal location interval,
     * and the candidate expires after a short GPS gap.
     */
    fun confirmsKtxBoardingSpeed(probe: KtxBoardingProbe, fix: GeoFix): Boolean {
        val elapsed = fix.elapsedRealtimeMillis - probe.firstFix.elapsedRealtimeMillis
        return elapsed in KTX_BOARDING_CONFIRM_MIN_MILLIS..KTX_BOARDING_CONFIRM_MAX_MILLIS &&
            probe.firstFix.speedKmh >= KTX_BOARDING_MIN_SPEED_KMH &&
            fix.speedKmh >= KTX_BOARDING_MIN_SPEED_KMH &&
            // A waiting passenger's jittering GPS stays in place; a departing
            // train has clearly moved between the two confirmations.
            RouteGeometry.distance(
                probe.firstFix.latitude, probe.firstFix.longitude, fix.latitude, fix.longitude
            ) >= KTX_BOARDING_CONFIRM_MIN_DISTANCE_METERS
    }

    /**
     * Speed inferred from two positions is only trustworthy when both fixes are
     * accurate and a normal location interval apart. Indoor/platform drift of
     * 50m would otherwise look like a 36km/h train.
     */
    fun derivedKtxSpeedKmh(previous: GeoFix, fix: GeoFix): Float? {
        val prevAccuracy = previous.accuracyMeters ?: return null
        val accuracy = fix.accuracyMeters ?: return null
        if (prevAccuracy > KTX_DERIVED_SPEED_MAX_ACCURACY_METERS ||
            accuracy > KTX_DERIVED_SPEED_MAX_ACCURACY_METERS
        ) return null
        val elapsed = fix.elapsedRealtimeMillis - previous.elapsedRealtimeMillis
        if (elapsed !in KTX_BOARDING_CONFIRM_MIN_MILLIS..KTX_BOARDING_CONFIRM_MAX_MILLIS) return null
        val distance = RouteGeometry.distance(
            previous.latitude, previous.longitude, fix.latitude, fix.longitude
        )
        // Platform GPS jitter reached ~55m between fixes that both reported
        // 13-30m accuracy, so the movement must clearly exceed the combined
        // accuracy before it can count as motion.
        if (distance < maxOf(
                KTX_DERIVED_SPEED_MIN_DISTANCE_METERS,
                KTX_DERIVED_SPEED_ACCURACY_FACTOR * (prevAccuracy + accuracy)
            )
        ) return null
        // metres per millisecond -> km/h
        return (distance * 3_600.0 / elapsed).toFloat()
    }

    /**
     * Right after the scheduled departure the traveller may still be on the
     * platform, so the primary conditions must be seen twice in a row
     * (5-20s apart) instead of once.
     */
    fun requiresKtxBoardingConfirmation(nowEpochMillis: Long, departureEpochMillis: Long?): Boolean =
        departureEpochMillis != null &&
            nowEpochMillis < departureEpochMillis + KTX_BOARDING_EARLY_WINDOW_MILLIS

    fun shouldRestartKtxBoardingProbe(probe: KtxBoardingProbe, fix: GeoFix): Boolean =
        fix.elapsedRealtimeMillis - probe.firstFix.elapsedRealtimeMillis > KTX_BOARDING_CONFIRM_MAX_MILLIS

    /**
     * A recorded point after the departure-station point is a stronger signal
     * than a single speed reading. The first point is intentionally excluded:
     * it can be reached while waiting on the platform.
     */
    fun isNearInteriorKtxRecordedPoint(fix: GeoFix, routePoints: List<GeoPoint>): Boolean =
        routePoints.drop(1).any { point ->
            RouteGeometry.distance(fix.latitude, fix.longitude, point.latitude, point.longitude) <=
                KTX_RECORDED_POINT_RADIUS_METERS
        }

    fun isKtxArrivalFix(
        fix: GeoFix,
        destination: GeoPoint
    ): Boolean {
        val accuracy = fix.accuracyMeters ?: return false
        return accuracy <= 250.0f && fix.speedKmh < 5.0f &&
            RouteGeometry.distance(fix.latitude, fix.longitude, destination.latitude, destination.longitude) <= 2_000.0
    }

    /** A manual recovery must be close enough to the Dongdaegu transfer hub. */
    fun isDongdaeguTransferArea(fix: GeoFix, transferPoint: GeoPoint): Boolean {
        val accuracy = fix.accuracyMeters ?: return false
        return accuracy <= DONGDAEGU_TRANSFER_MAX_ACCURACY_METERS &&
            RouteGeometry.distance(fix.latitude, fix.longitude, transferPoint.latitude, transferPoint.longitude) <=
            DONGDAEGU_TRANSFER_RADIUS_METERS
    }

    /** A planned KTX recovery is never allowed at or after KTX departure. */
    /**
     * Walking from the workplace to 안심역 while the first bus is still only
     * planned: an accurate fix at the station exit counts as arrival.
     */
    fun isReturnAnsimArrivalFix(fix: GeoFix, ansimExit: GeoPoint): Boolean {
        val accuracy = fix.accuracyMeters ?: return false
        return accuracy <= ANSIM_ARRIVAL_MAX_ACCURACY_METERS &&
            RouteGeometry.distance(fix.latitude, fix.longitude, ansimExit.latitude, ansimExit.longitude) <=
            ANSIM_ARRIVAL_RADIUS_METERS
    }

    /** The second qualifying fix must be a normal location interval after the first. */
    fun confirmsReturnAnsimArrival(first: GeoFix, second: GeoFix): Boolean =
        second.elapsedRealtimeMillis - first.elapsedRealtimeMillis >= ANSIM_ARRIVAL_CONFIRM_MIN_MILLIS

    fun isKtxPreDepartureRecovery(
        nowEpochMillis: Long,
        departureEpochMillis: Long?
    ): Boolean = departureEpochMillis != null && nowEpochMillis < departureEpochMillis

    /** A return-side bus recovery begins only after the scheduled KTX arrival. */
    fun isKtxPostArrivalTransferRecovery(
        nowEpochMillis: Long,
        arrivalEpochMillis: Long?
    ): Boolean = arrivalEpochMillis != null && nowEpochMillis >= arrivalEpochMillis

    /**
     * Direction is part of manual-transfer recovery: commute starts the
     * subway only after its KTX's scheduled arrival, while return starts KTX
     * only before its scheduled departure.
     */
    fun isDongdaeguTransferRecoveryAllowed(
        journeyId: JourneyId,
        inTransferArea: Boolean,
        nowEpochMillis: Long,
        departureEpochMillis: Long?,
        arrivalEpochMillis: Long?
    ): Boolean = when (journeyId) {
        JourneyId.COMMUTE -> inTransferArea && arrivalEpochMillis != null && nowEpochMillis >= arrivalEpochMillis
        JourneyId.RETURN -> inTransferArea &&
            isKtxPreDepartureRecovery(nowEpochMillis, departureEpochMillis)
        else -> false
    }

    private const val ANSIM_ARRIVAL_MAX_ACCURACY_METERS = 50.0f
    private const val ANSIM_ARRIVAL_RADIUS_METERS = 50.0
    private const val ANSIM_ARRIVAL_CONFIRM_MIN_MILLIS = 5_000L
    private const val KTX_BOARDING_ROUTE_RADIUS_METERS = 2_000.0
    private const val KTX_BOARDING_MIN_SPEED_KMH = 20.0f
    private const val KTX_BOARDING_CONFIRM_MIN_MILLIS = 5_000L
    private const val KTX_BOARDING_CONFIRM_MAX_MILLIS = 20_000L
    private const val KTX_RECORDED_POINT_RADIUS_METERS = 50.0
    private const val KTX_DERIVED_SPEED_MAX_ACCURACY_METERS = 50.0f
    private const val KTX_DERIVED_SPEED_MIN_DISTANCE_METERS = 50.0
    private const val KTX_DERIVED_SPEED_ACCURACY_FACTOR = 3.0
    private const val KTX_BOARDING_CONFIRM_MIN_DISTANCE_METERS = 100.0
    private const val KTX_BOARDING_EARLY_WINDOW_MILLIS = 3 * 60_000L
}
