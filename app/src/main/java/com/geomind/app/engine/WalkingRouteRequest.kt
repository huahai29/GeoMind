package com.geomind.app.engine

internal data class WalkingRouteInputs(
    val start: GeoPoint,
    val selectedTaskIds: Set<Long>,
    val destinationId: Long?
)

internal data class WalkingRouteRequest(
    val inputs: WalkingRouteInputs,
    val forceRefresh: Boolean
) {
    fun acceptsResult(current: WalkingRouteInputs, active: Boolean, authorized: Boolean): Boolean =
        active && authorized && inputs == current
}

internal fun walkingRouteRequest(
    inputs: WalkingRouteInputs,
    currentLocation: GeoPoint,
    silent: Boolean
): WalkingRouteRequest = WalkingRouteRequest(
    inputs = if (silent) inputs else inputs.copy(start = currentLocation),
    forceRefresh = !silent
)
