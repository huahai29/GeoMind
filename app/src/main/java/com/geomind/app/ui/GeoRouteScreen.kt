package com.geomind.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocationOn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.data.entity.PlaceEntity
import com.geomind.app.data.entity.TaskEntity
import com.geomind.app.engine.GeoPoint
import com.geomind.app.engine.ArrivalRisk
import com.geomind.app.engine.HOME_RESERVE_MINUTES
import com.geomind.app.engine.RouteDistanceSource
import com.geomind.app.engine.RoutePlanResult
import com.geomind.app.service.AmapStatus
import com.geomind.app.ui.theme.BrandAmber
import com.geomind.app.ui.theme.BrandAmberSoft
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandBlueSoft
import com.geomind.app.ui.theme.BrandGreen
import com.geomind.app.ui.theme.BrandGreenSoft
import com.geomind.app.ui.theme.BrandRed

@Composable
internal fun GeoRouteScreen(
    boundTasks: List<TaskEntity>,
    unboundPlaceTasks: List<TaskEntity>,
    places: List<PlaceEntity>,
    selectedTaskIds: Set<Long>,
    selectedDestId: Long?,
    destinationTaskId: Long?,
    onSelectDestinationTask: (Long) -> Unit,
    routePlan: RoutePlanResult,
    currentLocation: GeoPoint,
    routeMapHost: RouteMapHost?,
    isRefreshingRoute: Boolean,
    routeNotice: String?,
    isLocating: Boolean,
    showNativeMap: Boolean,
    amapStatus: AmapStatus,
    onEnableAmap: () -> Unit,
    onRevokeAmap: () -> Unit,
    onToggleSelectTask: (Long) -> Unit,
    onSelectDestination: (Long?) -> Unit,
    onLocateMe: () -> Unit,
    onRefreshRoadNet: () -> Unit,
    onPickPlaceForTask: (TaskEntity) -> Unit,
    onAddNewCampusPlace: () -> Unit,
    onAddDestination: () -> Unit,
    onManagePlaces: () -> Unit,
    onSimulateArrive: (PlaceEntity) -> Unit,
    onLoadCampusDemo: () -> Unit
) {
    var choosingTask by rememberSaveable { mutableStateOf(false) }
    val primary = boundTasks.find { it.id == destinationTaskId }
    val placeNames = places.associate { it.id to it.name }
    if (choosingTask) {
        AlertDialog(
            onDismissRequest = { choosingTask = false },
            title = { Text("选择终点待办") },
            text = {
                val options = boundTasks.filter { it.placeId in placeNames }.sortedBy { it.deadlineMillis ?: Long.MAX_VALUE }
                if (options.isEmpty()) {
                    Text("暂无已绑定地点的待办。请先为待办绑定地图地点。")
                } else {
                    LazyColumn(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(options, key = { it.id }) { task ->
                            OutlinedButton(
                                onClick = { choosingTask = false; onSelectDestinationTask(task.id) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(Modifier.fillMaxWidth()) {
                                    Text(task.title, fontWeight = FontWeight.SemiBold)
                                    Text(placeNames[task.placeId].orEmpty(), fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { choosingTask = false }) { Text("取消") } }
        )
    }
    val isRoadNet = routePlan.distanceSource == RouteDistanceSource.AMAP_WALK_ROADNET
    val hasRoadLeg = routePlan.routeLegs.any { it.isRoadNetwork && it.distanceMeters > 0 }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 0. Phase 3A 高德单校区实景底图与步行轨迹
        item {
            Column {
                AmapRouteMapCard(
                    routePlan = routePlan,
                    currentLocation = currentLocation,
                    isRefreshingRoadNet = isRefreshingRoute,
                    showNativeMap = showNativeMap,
                    amapStatus = amapStatus,
                    host = routeMapHost
                )
                if (amapStatus == AmapStatus.NEEDS_CONSENT || amapStatus == AmapStatus.FAILED) {
                    TextButton(onClick = onEnableAmap) {
                        Text(if (amapStatus == AmapStatus.FAILED) "重试高德服务" else "启用高德地图服务")
                    }
                }
                if (amapStatus == AmapStatus.READY || amapStatus == AmapStatus.FAILED) {
                    TextButton(onClick = onRevokeAmap) { Text("撤回高德授权") }
                }
            }
        }

        // 1. 路线汇总与绕行代价卡（诚实区分高德真实步行路网 vs 离线直线估算）
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0F172A)),
                shape = RoundedCornerShape(18.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = when {
                            isRoadNet -> "高德步行路网"
                            hasRoadLeg -> "高德步行路网与直线估算"
                            routePlan.routeLegs.isNotEmpty() -> "直线估算"
                            else -> "选择地点规划步行路线"
                        },
                        color = if (isRoadNet) Color(0xFF34D399) else Color(0xFF93C5FD),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "起点：${routePlan.startPoint.name}",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 15.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text(
                            text = if (routePlan.totalDistanceMeters == 0 && routePlan.destination != null) {
                                "已在终点附近"
                            } else if (isRoadNet) {
                                "总步行：${routePlan.totalDistanceMeters}m / 约 ${routePlan.totalWalkMinutes} 分钟"
                            } else {
                                "总步行估算：${routePlan.totalDistanceMeters}m / 约 ${routePlan.totalWalkMinutes} 分钟"
                            },
                            color = Color(0xFFE2E8F0),
                            fontSize = 13.sp
                        )
                    }
                    routePlan.detourMinutes?.let { detour ->
                        val destName = routePlan.destination?.name ?: "下一站"
                        val prefix = if (isRoadNet) "多绕行约" else "估算多绕行约"
                        Text(
                            text = (if (detour == 0) "无需额外步行" else "相对直接去「$destName」$prefix $detour 分钟") +
                                if (routePlan.stopsFeasible) "" else " · 途经事项可能超时或已闭馆",
                            color = if (routePlan.stopsFeasible) Color.White else Color(0xFFFBBF24),
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium
                        )
                        val timing = routePlan.arrivalAssessment
                        if (timing == null) {
                            Text("无明确到场期限，仅计算路线", color = Color.White, fontSize = 12.sp)
                        } else {
                            val status = when (timing.risk) {
                                ArrivalRisk.LATE -> "预计迟到"
                                ArrivalRisk.TIGHT -> if (timing.slackMillis < 0) "预留不足" else "时间紧张"
                                ArrivalRisk.AT_RISK -> "有风险"
                                ArrivalRisk.COMFORTABLE -> "到场较宽裕"
                            }
                            val fmt = java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.CHINA)
                            Text("预计 " + fmt.format(java.util.Date(timing.arrivalMillis)) + " 到达 · " + status +
                                "\n到场期限 " + fmt.format(java.util.Date(timing.deadlineMillis)) +
                                " · 办理 " + timing.stayMinutes + " 分钟 · 预留 " + HOME_RESERVE_MINUTES + " 分钟",
                                color = if (timing.risk == ArrivalRisk.COMFORTABLE && routePlan.stopsFeasible)
                                    Color(0xFF34D399) else Color(0xFFFBBF24), fontSize = 12.sp)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = onLocateMe,
                            enabled = !isLocating,
                            colors = ButtonDefaults.buttonColors(containerColor = BrandBlue)
                        ) {
                            Text(if (isLocating) "定位中..." else "📍 实时定位", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onRefreshRoadNet,
                            enabled = !isRefreshingRoute,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White)
                        ) {
                            Text(if (isRefreshingRoute) "路网计算中..." else "🛣 路网重算", fontSize = 12.sp)
                        }
                        OutlinedButton(
                            onClick = onAddNewCampusPlace,
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFF93C5FD))
                        ) {
                            Text("+ 地图选点", fontSize = 12.sp)
                        }
                    }
                    routeNotice?.let { message ->
                        Text(message, color = Color(0xFFE2E8F0), fontSize = 12.sp)
                    }
                }
            }
        }

        // 未建档新地点提醒（支持一键在地图上落针建档并立即重算顺路路线）
        if (unboundPlaceTasks.isNotEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = BrandAmberSoft),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "⚠ 以下 ${unboundPlaceTasks.size} 项待办为「新地点待选点」（已移出旧坐标）",
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            color = BrandAmber
                        )
                        unboundPlaceTasks.forEach { t ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "• ${t.title} → ${t.placeKeyword}",
                                    fontSize = 12.sp,
                                    color = Color(0xFF78350F),
                                    modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = { onPickPlaceForTask(t) }) {
                                    Text("去地图选点", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                        }
                    }
                }
            }
        }

        // 2. 选择“我的下一站”终点
        item {
            Text("① 选择本次终点「我的下一站」（用于算绕行代价）", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            OutlinedButton(onClick = { choosingTask = true }) {
                Text(if (primary == null) "从待办选择终点" else "终点待办：${primary.title} · ${placeNames[primary.placeId].orEmpty()}")
            }
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = selectedDestId == null,
                    onClick = { onSelectDestination(null) },
                    label = { Text("不限终点") }
                )
                OutlinedButton(onClick = onAddDestination) { Text("＋ 新建地点") }
                places.filter { it.isCommonDestination || it.name.contains("宿舍") || it.name.contains("教") }.forEach { place ->
                    FilterChip(
                        selected = primary == null && selectedDestId == place.id,
                        onClick = { onSelectDestination(place.id) },
                        label = { Text(place.name) }
                    )
                }
            }
        }

        if (places.isNotEmpty()) {
            item {
                TextButton(onClick = onManagePlaces) { Text("管理地点") }
            }
        }

        // 3. 自由勾选本次想一起办的几个待办
        item {
            Text("② 勾选本次出门想顺手办的待办（已选 ${selectedTaskIds.size} 项）", fontWeight = FontWeight.Bold, fontSize = 13.sp)
        }

        items(boundTasks.filterNot { it.id == destinationTaskId }, key = { it.id }) { task ->
            val checked = task.id in selectedTaskIds
            Card(
                colors = CardDefaults.cardColors(containerColor = if (checked) BrandBlueSoft.copy(alpha = 0.45f) else Color.White),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.clickable { onToggleSelectTask(task.id) }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(checked = checked, onCheckedChange = { onToggleSelectTask(task.id) })
                    Column(modifier = Modifier.weight(1f)) {
                        Text(task.title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Text(
                            text = "📍 ${task.placeKeyword ?: "未绑定"} ${if (task.detail.isNotBlank()) "· ${task.detail}" else ""}",
                            fontSize = 12.sp,
                            color = Color(0xFF475569)
                        )
                    }
                }
            }
        }

        // 4. 排出的顺路顺序卡片
        if (routePlan.stops.isNotEmpty()) {
            item {
                Spacer(Modifier.height(4.dp))
                Text("③ 推荐顺路办事顺序（结合距离与关门时间）", fontWeight = FontWeight.Bold, fontSize = 13.sp)
            }
            items(routePlan.stops.size) { index ->
                val stop = routePlan.stops[index]
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color.White),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .background(BrandBlue),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("${index + 1}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text("${stop.place.name} · ${stop.task.title}", fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                text = (if (stop.legDistanceMeters == 0) "同一地点" else "步行 ${stop.legDistanceMeters} 米（约 ${stop.legWalkMinutes} 分钟）") +
                                    (stop.place.closeHour?.let { " · ${it}:00 关门" } ?: ""),
                                fontSize = 12.sp,
                                color = Color(0xFF64748B)
                            )
                            stop.closeWarning?.let { warn ->
                                Text(text = "⚠ $warn", fontSize = 11.sp, color = BrandRed, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
            }
            routePlan.destination?.let { dest ->
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = BrandGreenSoft),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Rounded.LocationOn, contentDescription = null, tint = BrandGreen)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = "终点：${dest.name}" + if (routePlan.finalLegMeters == 0) "（与上一站同地）"
                                else "（最后一段步行 ${routePlan.finalLegMeters}m / 约 ${routePlan.finalLegMinutes} 分钟）",
                                fontWeight = FontWeight.SemiBold,
                                color = Color(0xFF065F46),
                                fontSize = 13.sp
                            )
                        }
                    }
                }
            }
        }

        // 5. Phase 1 顺路地理围栏模拟演示条
        item {
            Spacer(Modifier.height(4.dp))
            Card(
                colors = CardDefaults.cardColors(containerColor = Color.White),
                shape = RoundedCornerShape(14.dp)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("🧪 演示/验收模拟（模拟走到 100m 围栏内触发系统通知）", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    if (places.isEmpty()) {
                        OutlinedButton(onClick = onLoadCampusDemo) { Text("加载厦大翔安校区演示数据") }
                    }
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        places.filter { !it.isCommonDestination }.forEach { place ->
                            OutlinedButton(onClick = { onSimulateArrive(place) }) {
                                Text("模拟走到 ${place.name}", fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}
