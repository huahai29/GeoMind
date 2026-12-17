package com.geomind.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.geomind.app.engine.ArrivalRisk
import com.geomind.app.engine.HOME_RESERVE_MINUTES
import com.geomind.app.engine.HomeOpportunity
import com.geomind.app.engine.PreparationKey
import com.geomind.app.engine.RouteAdvice
import com.geomind.app.ui.theme.BrandAmberSoft
import com.geomind.app.ui.theme.BrandBlueSoft

@Composable
internal fun HomeOpportunityCard(
    opportunity: HomeOpportunity,
    formatTime: (Long?) -> String,
    onPreparation: (PreparationKey?) -> Unit
) {
    val decision = opportunity.decision
    val route = decision.via ?: decision.direct
    val destination = decision.direct.plan.destination ?: return
    val risk = when (route.risk) {
        ArrivalRisk.COMFORTABLE -> "较宽裕"
        ArrivalRisk.AT_RISK -> "有风险"
        ArrivalRisk.TIGHT -> "时间紧张"
        ArrivalRisk.LATE -> "预计迟到"
    }
    val stops = route.plan.stops.joinToString(" → ") { it.task.title }
    val title = when (decision.advice) {
        RouteAdvice.DIRECT -> return
        RouteAdvice.DIRECT_LATE -> "直达也可能迟到，建议立即出发"
        RouteAdvice.REQUIRED_BLOCKED -> when {
            !route.plan.isAllFeasible -> "打印可能赶不上关门或截止时间"
            route.risk == ArrivalRisk.LATE -> "打印后预计迟到，请调整安排"
            else -> "打印后预留时间不足"
        }
        RouteAdvice.DO_REQUIRED -> "先完成必要准备 · $stops"
        RouteAdvice.DO_BOTH, RouteAdvice.DO_OPTIONAL -> "顺路可办 · $stops"
    }
    val color = if (route.risk == ArrivalRisk.COMFORTABLE && route.plan.isAllFeasible)
        BrandBlueSoft else BrandAmberSoft
    Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = color)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(title, fontWeight = FontWeight.Bold)
            Text("${opportunity.event.title} · ${formatTime(opportunity.event.deadlineMillis)} 到${destination.name}")
            val extra = if (decision.via == null) "" else " · 比直达多 ${route.extraMinutes.coerceAtLeast(0)} 分钟"
            Text("预计 ${formatTime(route.arrivalMillis)} 到达 · $risk$extra")
            Text("步行 ${route.plan.totalWalkMinutes} 分钟 · 办理 ${route.stayMinutes} 分钟 · 预留 $HOME_RESERVE_MINUTES 分钟" +
                "\n${route.plan.distanceSource.badgeLabel} · 按近期定位估算", style = MaterialTheme.typography.bodySmall)
            if (decision.advice != RouteAdvice.DIRECT_LATE) {
                opportunity.printOptions.forEach { task ->
                    val key = opportunity.keyFor(task)
                    val selected = opportunity.selected == key
                    FilterChip(selected = selected, onClick = { onPreparation(if (selected) null else key) },
                        label = { Text(if (selected) "已设为必要准备 · ${task.title}" else "设为必要准备 · ${task.title}") })
                }
            }
        }
    }
}
