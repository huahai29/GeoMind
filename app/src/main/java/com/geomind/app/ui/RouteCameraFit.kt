package com.geomind.app.ui

internal class RouteCameraFit {
    private data class Viewport(val waypoints: Map<*, *>, val width: Int, val height: Int, val overview: Int)

    private var fitted: Viewport? = null

    fun update(waypoints: Map<*, *>, width: Int, height: Int, overview: Int, fit: () -> Unit) {
        if (width <= 0 || height <= 0) return
        val viewport = Viewport(waypoints, width, height, overview)
        if (viewport == fitted) return
        fit()
        fitted = viewport
    }
}
