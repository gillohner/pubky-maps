package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Current step phase while following a public transport [TransitItinerary]. */
enum class TransitStepKind {
    Walk,
    Board,
    Ride,
    GetOffNextStop,
    GetOffNow,
    Transfer,
    Disrupted,
    Arrived,
}

/**
 * Live progress along a followed [TransitItinerary], derived from the user's [GeoPoint] when
 * available and the current clock [Instant] (so progress continues indoors or in tunnels).
 */
data class TransitProgress(
    val legIndex: Int,
    val kind: TransitStepKind,
    val leg: TransitLeg?,
    val nextTransitLeg: TransitLeg?,
    val nextStop: TransitStopPoint?,
    val stopsRemaining: Int,
    val metersToTarget: Double?,
    val secondsLeft: Double,
    val expectedArrival: Instant?,
    val expectedDelayMinutes: Int?,
    val missedOrCancelled: Boolean,
    val disruptionReason: String? = null,
)

private const val BOARDING_STOP_RADIUS_METERS = 60.0
private const val BOARDING_PROGRESS_RADIUS_METERS = 120.0
private const val ALIGHT_PROXIMITY_METERS = 80.0
private const val ALIGHT_SOON_METERS = 1_000.0
private const val PASS_STOP_THRESHOLD_METERS = 40.0
private val BOARDING_WINDOW = 120.seconds
private val ALIGHT_SOON_SECONDS = 180.seconds
private val MISSED_DEPARTURE_GRACE = 60.seconds
private val UNTRACKED_LEG_OVERDUE = 1_800.seconds

/**
 * Computes the rider's current step along [itinerary] to [destination] at [position] (if known)
 * and wall clock [now], starting from at least [previousLegIndex] so leg transitions stay monotonic.
 */
fun computeTransitProgress(
    itinerary: TransitItinerary,
    destination: GeoPoint?,
    position: GeoPoint?,
    now: Instant,
    previousLegIndex: Int = 0,
): TransitProgress {
    val legs = itinerary.legs
    val expectedArrival =
        legs
            .lastOrNull()
            ?.takeIf { it.isTransit }
            ?.to
            ?.expectedArrivalTime ?: itinerary.endTime
    val secondsLeft = (expectedArrival - now).inWholeSeconds.coerceAtLeast(0L).toDouble()
    val overallDelay =
        itinerary.transitLegs
            .lastOrNull()
            ?.to
            ?.computedDelayMinutes

    if (legs.isEmpty()) {
        return TransitProgress(
            legIndex = 0,
            kind = TransitStepKind.Arrived,
            leg = null,
            nextTransitLeg = null,
            nextStop = null,
            stopsRemaining = 0,
            metersToTarget = 0.0,
            secondsLeft = 0.0,
            expectedArrival = expectedArrival,
            expectedDelayMinutes = overallDelay,
            missedOrCancelled = false,
        )
    }

    val startLeg = previousLegIndex.coerceIn(0, legs.lastIndex)
    val cancelledRemaining =
        legs.drop(startLeg).any { it.isTransit && (it.cancelled || it.from.cancelled || it.to.cancelled) }
    val missedTransfer =
        itineraryTransfers(itinerary).firstOrNull { it.missedConnection && it.toLegIndex >= startLeg }
    if (cancelledRemaining || missedTransfer != null) {
        val reason =
            if (cancelledRemaining) {
                cancelledReason(legs.drop(startLeg))
            } else {
                missedTransferReason(legs, missedTransfer!!, now)
            }
        return TransitProgress(
            legIndex = startLeg,
            kind = TransitStepKind.Disrupted,
            leg = legs.getOrNull(startLeg),
            nextTransitLeg = legs.drop(startLeg).firstOrNull { it.isTransit },
            nextStop = null,
            stopsRemaining = 0,
            metersToTarget = null,
            secondsLeft = secondsLeft,
            expectedArrival = expectedArrival,
            expectedDelayMinutes = overallDelay,
            missedOrCancelled = true,
            disruptionReason = reason,
        )
    }

    val destPoint = destination ?: legs.last().to.point
    if (position != null && destPoint != null && metersBetween(position, destPoint) < ARRIVED_METERS) {
        val remainingTransit = legs.drop(startLeg).any { it.isTransit }
        if (!remainingTransit || startLeg >= legs.lastIndex) {
            return TransitProgress(
                legIndex = legs.lastIndex,
                kind = TransitStepKind.Arrived,
                leg = legs.last(),
                nextTransitLeg = null,
                nextStop = legs.last().to,
                stopsRemaining = 0,
                metersToTarget = metersBetween(position, destPoint),
                secondsLeft = 0.0,
                expectedArrival = expectedArrival,
                expectedDelayMinutes = overallDelay,
                missedOrCancelled = false,
            )
        }
    }
    if (position == null && now >= expectedArrival) {
        return TransitProgress(
            legIndex = legs.lastIndex,
            kind = TransitStepKind.Arrived,
            leg = legs.last(),
            nextTransitLeg = null,
            nextStop = legs.last().to,
            stopsRemaining = 0,
            metersToTarget = 0.0,
            secondsLeft = 0.0,
            expectedArrival = expectedArrival,
            expectedDelayMinutes = overallDelay,
            missedOrCancelled = false,
        )
    }

    val idx = advanceLegIndex(legs, startLeg, position, now)
    val leg = legs[idx]
    val nextTransit = legs.drop(idx + 1).firstOrNull { it.isTransit }

    if (!leg.isTransit) {
        val missedDep =
            nextTransit?.let { nt ->
                val dep = nt.from.expectedTime
                dep?.takeIf { now > it + MISSED_DEPARTURE_GRACE }
            }
        if (missedDep != null) {
            val nt = nextTransit
            val depZone = resolveTransitZone(nt.from.timeZoneId ?: itinerary.timeZoneId)
            return TransitProgress(
                legIndex = idx,
                kind = TransitStepKind.Disrupted,
                leg = nt,
                nextTransitLeg = nt,
                nextStop = nt.from,
                stopsRemaining = 0,
                metersToTarget = null,
                secondsLeft = secondsLeft,
                expectedArrival = expectedArrival,
                expectedDelayMinutes = overallDelay,
                missedOrCancelled = true,
                disruptionReason = "Missed ${nt.badgeLabel} (${formatTransitClock(missedDep, depZone, now)})",
            )
        }
        val metersLeft =
            when {
                position != null && leg.points.size >= 2 -> {
                    val proj = projectOnLine(leg.points, position)
                    if (proj.totalMeters > 1.0 && proj.offMeters <= OFF_ROUTE_METERS * 2) {
                        (proj.totalMeters - proj.alongMeters).coerceAtLeast(0.0)
                    } else {
                        leg.to.point?.let { metersBetween(position, it) }
                    }
                }

                position != null -> {
                    leg.to.point?.let { metersBetween(position, it) }
                }

                else -> {
                    leg.distanceMeters
                }
            }
        return TransitProgress(
            legIndex = idx,
            kind = TransitStepKind.Walk,
            leg = leg,
            nextTransitLeg = nextTransit,
            nextStop = leg.to,
            stopsRemaining = 0,
            metersToTarget = metersLeft,
            secondsLeft = secondsLeft,
            expectedArrival = expectedArrival,
            expectedDelayMinutes = nextTransit?.from?.computedDelayMinutes ?: overallDelay,
            missedOrCancelled = false,
        )
    }

    val dep = leg.from.expectedTime
    val arr = leg.to.expectedArrivalTime
    val hadPreviousTransit = legs.take(idx).any { it.isTransit }
    val atBoardingStop =
        if (position != null) {
            leg.from.point?.let { metersBetween(position, it) <= BOARDING_PROGRESS_RADIUS_METERS } == true
        } else {
            dep != null && now < dep
        }
    if (atBoardingStop && dep != null && now > dep + MISSED_DEPARTURE_GRACE && position != null) {
        val depZone = resolveTransitZone(leg.from.timeZoneId ?: itinerary.timeZoneId)
        return TransitProgress(
            legIndex = idx,
            kind = TransitStepKind.Disrupted,
            leg = leg,
            nextTransitLeg = nextTransit,
            nextStop = leg.from,
            stopsRemaining = leg.allStops().size - 1,
            metersToTarget = leg.from.point?.let { metersBetween(position, it) },
            secondsLeft = secondsLeft,
            expectedArrival = expectedArrival,
            expectedDelayMinutes = leg.from.computedDelayMinutes ?: overallDelay,
            missedOrCancelled = true,
            disruptionReason = "Missed ${leg.badgeLabel} (${formatTransitClock(dep, depZone, now)})",
        )
    }
    val waitingToBoard =
        if (position == null) {
            dep != null && now < dep
        } else {
            atBoardingStop && (dep == null || now <= dep + MISSED_DEPARTURE_GRACE)
        }
    if (waitingToBoard) {
        return TransitProgress(
            legIndex = idx,
            kind = if (hadPreviousTransit) TransitStepKind.Transfer else TransitStepKind.Board,
            leg = leg,
            nextTransitLeg = nextTransit,
            nextStop = leg.from,
            stopsRemaining = leg.allStops().size - 1,
            metersToTarget = position?.let { p -> leg.from.point?.let { metersBetween(p, it) } },
            secondsLeft = secondsLeft,
            expectedArrival = expectedArrival,
            expectedDelayMinutes = leg.from.computedDelayMinutes ?: overallDelay,
            missedOrCancelled = false,
        )
    }

    val nearAlight =
        if (position != null) {
            leg.to.point?.let { metersBetween(position, it) <= ALIGHT_PROXIMITY_METERS } == true
        } else {
            arr != null && now >= arr - 30.seconds && idx < legs.lastIndex
        }
    if (nearAlight) {
        return TransitProgress(
            legIndex = idx,
            kind = TransitStepKind.GetOffNow,
            leg = leg,
            nextTransitLeg = nextTransit,
            nextStop = leg.to,
            stopsRemaining = 1,
            metersToTarget = position?.let { p -> leg.to.point?.let { metersBetween(p, it) } },
            secondsLeft = secondsLeft,
            expectedArrival = expectedArrival,
            expectedDelayMinutes = leg.to.computedDelayMinutes ?: overallDelay,
            missedOrCancelled = false,
        )
    }

    val stops = leg.allStops()
    val stopTargets = computeStopAlongTargets(leg, stops)
    val userProjection =
        if (position != null && leg.points.size >= 2) {
            projectOnLine(leg.points, position)
        } else {
            null
        }
    val nextStopIndex =
        when {
            userProjection != null && stopTargets != null -> {
                val found = (1..stops.lastIndex).firstOrNull { stopTargets[it] > userProjection.alongMeters - PASS_STOP_THRESHOLD_METERS }
                found ?: stops.lastIndex
            }

            position != null -> {
                closestForwardStop(stops, position)
            }

            else -> {
                val found =
                    (1..stops.lastIndex).firstOrNull { i ->
                        val stopTime = stops[i].expectedArrivalTime
                        stopTime == null || stopTime > now
                    }
                found ?: stops.lastIndex
            }
        }

    val stopsRemaining = (stops.lastIndex - nextStopIndex + 1).coerceAtLeast(1)
    val nextStop = stops[nextStopIndex]
    val metersToNext =
        when {
            userProjection != null && stopTargets != null -> (stopTargets[nextStopIndex] - userProjection.alongMeters).coerceAtLeast(0.0)
            position != null -> nextStop.point?.let { metersBetween(position, it) }
            else -> null
        }
    val metersToAlight =
        when {
            userProjection != null && stopTargets != null -> (stopTargets.last() - userProjection.alongMeters).coerceAtLeast(0.0)
            position != null -> leg.to.point?.let { metersBetween(position, it) }
            else -> null
        }

    val isLastStopNext = nextStopIndex == stops.lastIndex
    val getOffNextStop =
        if (!isLastStopNext) {
            false
        } else if (leg.intermediateStops.isNotEmpty()) {
            true
        } else {
            val totalMeters = userProjection?.totalMeters ?: leg.distanceMeters ?: 0.0
            val nearByDistance =
                metersToAlight != null &&
                    metersToAlight <= ALIGHT_SOON_METERS &&
                    (totalMeters <= 1_200.0 || metersToAlight < totalMeters * 0.5)
            val nearByTime =
                arr != null &&
                    (arr - now) <= ALIGHT_SOON_SECONDS &&
                    (dep == null || arr <= dep || (now - dep) >= (arr - dep) / 2)
            nearByDistance || nearByTime
        }

    return TransitProgress(
        legIndex = idx,
        kind = if (getOffNextStop) TransitStepKind.GetOffNextStop else TransitStepKind.Ride,
        leg = leg,
        nextTransitLeg = nextTransit,
        nextStop = nextStop,
        stopsRemaining = stopsRemaining,
        metersToTarget = if (getOffNextStop) metersToAlight else metersToNext,
        secondsLeft = secondsLeft,
        expectedArrival = expectedArrival,
        expectedDelayMinutes = leg.to.computedDelayMinutes ?: overallDelay,
        missedOrCancelled = false,
    )
}

private fun advanceLegIndex(
    legs: List<TransitLeg>,
    startLeg: Int,
    position: GeoPoint?,
    now: Instant,
): Int {
    var idx = startLeg
    while (idx < legs.lastIndex) {
        val leg = legs[idx]
        val nextLeg = legs[idx + 1]
        if (!leg.isTransit) {
            val reachedTarget =
                if (position != null) {
                    val target = if (nextLeg.isTransit) nextLeg.from.point else leg.to.point
                    val atTarget = target != null && metersBetween(position, target) <= BOARDING_STOP_RADIUS_METERS
                    val alreadyRidingNext =
                        nextLeg.isTransit &&
                            nextLeg.points.size >= 2 &&
                            projectOnLine(nextLeg.points, position).let {
                                it.offMeters <= OFF_ROUTE_METERS && it.alongMeters > BOARDING_STOP_RADIUS_METERS
                            }
                    atTarget || alreadyRidingNext
                } else {
                    val nextStart = nextLeg.from.expectedTime
                    nextStart != null && now >= nextStart - BOARDING_WINDOW
                }
            if (reachedTarget) idx++ else break
        } else {
            val alightDep = leg.to.expectedArrivalTime
            val nextDep = nextLeg.from.expectedTime ?: alightDep
            val movedPastLeg =
                if (position != null) {
                    val leftAlight = leg.to.point?.let { metersBetween(position, it) > ALIGHT_PROXIMITY_METERS } == true
                    val stillOnLeg =
                        leg.points.size >= 2 &&
                            projectOnLine(leg.points, position).let {
                                it.offMeters <= OFF_ROUTE_METERS && it.alongMeters < it.totalMeters - ALIGHT_PROXIMITY_METERS
                            }
                    val onNextWalk =
                        !nextLeg.isTransit &&
                            nextLeg.points.size >= 2 &&
                            projectOnLine(nextLeg.points, position).offMeters <= OFF_ROUTE_METERS &&
                            leftAlight &&
                            (alightDep == null || now >= alightDep - 120.seconds)
                    val atNextTransit =
                        nextLeg.isTransit &&
                            nextLeg.from.point != null &&
                            metersBetween(position, nextLeg.from.point) <= BOARDING_STOP_RADIUS_METERS &&
                            (nextDep != null && now >= nextDep - 60.seconds) &&
                            (leftAlight || alightDep == null || now >= alightDep)
                    val wellPastByClock =
                        alightDep != null &&
                            leftAlight &&
                            ((!stillOnLeg && now >= alightDep + 60.seconds) || now >= alightDep + UNTRACKED_LEG_OVERDUE)
                    onNextWalk || atNextTransit || wellPastByClock
                } else {
                    alightDep != null && now >= alightDep + 30.seconds
                }
            if (movedPastLeg) idx++ else break
        }
    }
    return idx
}

private fun computeStopAlongTargets(
    leg: TransitLeg,
    stops: List<TransitStopPoint>,
): DoubleArray? {
    if (leg.points.size < 2 || stops.isEmpty()) return null
    val result = DoubleArray(stops.size)
    var prev = 0.0
    for (i in stops.indices) {
        val pt = stops[i].point
        val projected =
            if (pt != null) {
                projectOnLine(leg.points, pt).alongMeters.coerceAtLeast(prev)
            } else {
                prev
            }
        result[i] = projected
        prev = projected
    }
    return result
}

private fun closestForwardStop(
    stops: List<TransitStopPoint>,
    position: GeoPoint,
): Int {
    if (stops.size <= 2) return stops.lastIndex
    var bestIdx = 1
    var bestDist = Double.MAX_VALUE
    for (i in 1..stops.lastIndex) {
        val pt = stops[i].point ?: continue
        val d = metersBetween(position, pt)
        if (d < bestDist) {
            bestDist = d
            bestIdx = i
        }
    }
    return bestIdx
}

private fun cancelledReason(legs: List<TransitLeg>): String {
    val first = legs.firstOrNull { it.isTransit && (it.cancelled || it.from.cancelled || it.to.cancelled) }
    return if (first != null) "${first.badgeLabel} is cancelled" else "Part of this trip is cancelled"
}

private fun missedTransferReason(
    legs: List<TransitLeg>,
    transfer: TransitTransferInfo,
    now: Instant,
): String {
    val prev = legs.getOrNull(transfer.fromLegIndex)
    val next = legs.getOrNull(transfer.toLegIndex)
    if (prev == null || next == null) return "Arrival is too late for the connection"
    val zone = resolveTransitZone(prev.to.timeZoneId ?: next.from.timeZoneId)
    val arr = prev.to.expectedArrivalTime?.let { formatTransitClock(it, zone, now) }
    val dep = next.from.expectedTime?.let { formatTransitClock(it, zone, now) }
    return if (arr != null && dep != null) {
        "${prev.badgeLabel} arrives $arr, ${next.badgeLabel} leaves $dep"
    } else {
        "Arrival is too late for ${next.badgeLabel}"
    }
}

/** Merges updated real-time stop times, delays, platforms and cancellation flags from `/api/v5/trip` runs into [itinerary]. */
fun mergeLiveTripRunIntoItinerary(
    itinerary: TransitItinerary,
    runsByTripId: Map<String, TransitTripRun>,
): TransitItinerary {
    if (runsByTripId.isEmpty()) return itinerary
    var changed = false
    val newLegs =
        itinerary.legs.map { leg ->
            val tripId = leg.tripId?.trim()
            val run = tripId?.let { runsByTripId[it] } ?: return@map leg
            val fullLeg = run.leg ?: return@map leg
            val fullStops = fullLeg.allStops()
            val range = findRideRangeInTripRun(fullStops, leg.from, leg.to) ?: return@map leg
            val updatedFrom = leg.from.mergeLiveFrom(fullStops[range.first])
            val updatedTo = leg.to.mergeLiveFrom(fullStops[range.last])
            val updatedMid =
                if (range.last - range.first > 1) {
                    val sliced = fullStops.subList(range.first + 1, range.last)
                    if (sliced.size == leg.intermediateStops.size) {
                        leg.intermediateStops.zip(sliced) { oldStop, newStop -> oldStop.mergeLiveFrom(newStop) }
                    } else {
                        sliced
                    }
                } else {
                    emptyList()
                }
            val updatedLeg =
                leg.copy(
                    from = updatedFrom,
                    to = updatedTo,
                    intermediateStops = updatedMid,
                    realTime = leg.realTime || fullLeg.realTime,
                    cancelled = leg.cancelled || fullLeg.cancelled || updatedFrom.cancelled || updatedTo.cancelled,
                )
            if (updatedLeg != leg) changed = true
            updatedLeg
        }
    if (!changed) return itinerary
    return recomputeItineraryWindow(itinerary, newLegs)
}

/**
 * Merges updated real-time data from a refreshed [freshPlan] into [itinerary] from [startLegIndex]
 * onward, matching by ID when refreshing from the start or by remaining transit legs when queried
 * from a later boarding stop.
 */
fun mergeLivePlanIntoItinerary(
    itinerary: TransitItinerary,
    freshPlan: TransitPlan,
    startLegIndex: Int = 0,
): TransitItinerary {
    val startIdx = startLegIndex.coerceIn(0, itinerary.legs.size)
    val remainingIndices = (startIdx..itinerary.legs.lastIndex).filter { itinerary.legs[it].isTransit }
    val remainingTransit = remainingIndices.map { itinerary.legs[it] }
    if (remainingTransit.isEmpty()) return itinerary
    val origFirst = remainingTransit.first()
    val origDep = origFirst.from.scheduledTime ?: origFirst.from.expectedTime ?: itinerary.startTime
    val byId =
        if (startIdx == 0) {
            freshPlan.itineraries.firstOrNull { it.id == itinerary.id && it.transitLegs.size == remainingTransit.size }
        } else {
            null
        }
    val match =
        byId
            ?: freshPlan.itineraries.firstOrNull { candidate ->
                val candFirst = candidate.firstTransitLeg
                val candDep = candFirst?.from?.scheduledTime ?: candFirst?.from?.expectedTime ?: candidate.startTime
                candidate.transitLegs.map { it.badgeLabel } == remainingTransit.map { it.badgeLabel } &&
                    candFirst?.from?.name == origFirst.from.name &&
                    abs((candDep - origDep).inWholeSeconds) <= 900L
            }
            ?: return itinerary
    val newLegs = itinerary.legs.toMutableList()
    for ((legIdx, freshLeg) in remainingIndices.zip(match.transitLegs)) {
        val oldLeg = newLegs[legIdx]
        val newMid =
            if (freshLeg.intermediateStops.size == oldLeg.intermediateStops.size) {
                oldLeg.intermediateStops.zip(freshLeg.intermediateStops) { o, f -> o.mergeLiveFrom(f) }
            } else {
                freshLeg.intermediateStops.ifEmpty { oldLeg.intermediateStops }
            }
        newLegs[legIdx] =
            oldLeg.copy(
                from = oldLeg.from.mergeLiveFrom(freshLeg.from),
                to = oldLeg.to.mergeLiveFrom(freshLeg.to),
                intermediateStops = newMid,
                realTime = oldLeg.realTime || freshLeg.realTime,
                cancelled = freshLeg.cancelled,
            )
    }
    return recomputeItineraryWindow(itinerary, newLegs).copy(occupancy = match.occupancy ?: itinerary.occupancy)
}

private fun recomputeItineraryWindow(
    itinerary: TransitItinerary,
    newLegs: List<TransitLeg>,
): TransitItinerary {
    val firstTransit = newLegs.firstOrNull { it.isTransit }
    val lastTransit = newLegs.lastOrNull { it.isTransit }
    val walkBefore = newLegs.firstOrNull()?.takeIf { !it.isTransit }?.durationSeconds ?: 0L
    val walkAfter = newLegs.lastOrNull()?.takeIf { !it.isTransit }?.durationSeconds ?: 0L
    val start =
        firstTransit?.from?.expectedTime?.let { Instant.fromEpochSeconds(it.epochSeconds - walkBefore) }
            ?: itinerary.startTime
    val end =
        lastTransit?.to?.expectedArrivalTime?.let { Instant.fromEpochSeconds(it.epochSeconds + walkAfter) }
            ?: itinerary.endTime
    val duration = (end - start).inWholeSeconds.coerceAtLeast(0L)
    return itinerary.copy(
        startTime = start,
        endTime = end,
        durationSeconds = duration,
        legs = newLegs,
    )
}

private fun TransitStopPoint.mergeLiveFrom(updated: TransitStopPoint): TransitStopPoint {
    val newTime = updated.time ?: time
    val newSched = updated.scheduledTime ?: scheduledTime
    val newArr = updated.arrivalTime ?: arrivalTime
    val newSchedArr = updated.scheduledArrivalTime ?: scheduledArrivalTime
    val newDelay =
        updated.delayMinutes
            ?: if (updated.time != null && newSched != null) {
                null
            } else {
                delayMinutes
            }
    return copy(
        point = updated.point ?: point,
        track = updated.track ?: track,
        scheduledTrack = updated.scheduledTrack ?: scheduledTrack,
        time = newTime,
        scheduledTime = newSched,
        delayMinutes = newDelay,
        timeZoneId = updated.timeZoneId ?: timeZoneId,
        cancelled = updated.cancelled,
        stopId = updated.stopId ?: stopId,
        arrivalTime = newArr,
        scheduledArrivalTime = newSchedArr,
    )
}
