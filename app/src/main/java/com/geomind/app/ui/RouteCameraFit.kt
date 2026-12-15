package com.geomind.app.ui

internal class RouteCameraFit {
    private data class Viewport(val waypoints: List<Pair<*, *>>, val width: Int, val height: Int, val overview: Int)

    private var fitted: Viewport? = null

    fun update(waypoints: Map<*, *>, width: Int, height: Int, overview: Int, fit: () -> Unit) {
        if (width <= 0 || height <= 0) return
        // Map 相等性忽略站点顺序，快照需保留实际行走顺序。
        val viewport = Viewport(waypoints.toList(), width, height, overview)
        if (viewport == fitted) return
        fit()
        fitted = viewport
    }
}
