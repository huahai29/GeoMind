package com.geomind.app.ui

import android.widget.NumberPicker
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.geomind.app.ui.theme.BrandBlue
import com.geomind.app.ui.theme.BrandBlueSoft
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

private data class CalendarDayCell(
    val year: Int,
    val month: Int,
    val dayOfMonth: Int,
    val inCurrentMonth: Boolean
)

/**
 * 移动端适配版「可折叠月历选日期 + 可折叠小时/分钟双滚轮」闹钟时间选择器
 * - 上半部（日期卡片）：带 ∨/∧ 折叠箭头，展开为周一至周日紧凑月历网格，点一下即选日期（蓝圆高亮）；
 * - 下半部（时间卡片）：带 ∨/∧ 折叠箭头，展开为原生 NumberPicker 小时/分钟双滚轮；
 * - 新提醒默认预选约五分钟后，仅在用户确认时启用。
 */
@Composable
fun DateTimeWheelPickerDialog(
    initialMillis: Long? = null,
    title: String = "设置闹钟时间",
    allowPast: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (Long) -> Unit
) {
    val todayCal = remember { Calendar.getInstance() }
    val todayYear = todayCal.get(Calendar.YEAR)
    val todayMonth = todayCal.get(Calendar.MONTH)
    val todayDay = todayCal.get(Calendar.DAY_OF_MONTH)

    val initCal = remember(initialMillis) {
        Calendar.getInstance().apply {
            timeInMillis = initialMillis ?: (System.currentTimeMillis() + 5 * 60_000L)
        }
    }

    var displayYear by rememberSaveable(initialMillis) { mutableIntStateOf(initCal.get(Calendar.YEAR)) }
    var displayMonth by rememberSaveable(initialMillis) { mutableIntStateOf(initCal.get(Calendar.MONTH)) }

    var selectedYear by rememberSaveable(initialMillis) { mutableIntStateOf(initCal.get(Calendar.YEAR)) }
    var selectedMonth by rememberSaveable(initialMillis) { mutableIntStateOf(initCal.get(Calendar.MONTH)) }
    var selectedDay by rememberSaveable(initialMillis) { mutableIntStateOf(initCal.get(Calendar.DAY_OF_MONTH)) }

    var selectedHour by rememberSaveable(initialMillis) { mutableIntStateOf(initCal.get(Calendar.HOUR_OF_DAY)) }
    var selectedMinute by rememberSaveable(initialMillis) { mutableIntStateOf(initCal.get(Calendar.MINUTE)) }

    // 上半部日期月历 & 下半部时间滚轮均支持点击箭头自由折叠/展开
    var dateExpanded by rememberSaveable { mutableStateOf(true) }
    var timeExpanded by rememberSaveable { mutableStateOf(true) }

    val hourLabels = remember { Array(24) { String.format(Locale.CHINA, "%02d", it) } }
    val minuteLabels = remember { Array(60) { String.format(Locale.CHINA, "%02d", it) } }

    val selectedMillis = remember(selectedYear, selectedMonth, selectedDay, selectedHour, selectedMinute) {
        Calendar.getInstance().apply {
            set(Calendar.YEAR, selectedYear)
            set(Calendar.MONTH, selectedMonth)
            set(Calendar.DAY_OF_MONTH, selectedDay)
            set(Calendar.HOUR_OF_DAY, selectedHour)
            set(Calendar.MINUTE, selectedMinute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    val dateHeaderText = remember(selectedMillis) {
        SimpleDateFormat("yyyy年MM月dd日 E", Locale.CHINA).format(Date(selectedMillis))
    }
    val timeHeaderText = remember(selectedHour, selectedMinute) {
        String.format(Locale.CHINA, "%02d:%02d", selectedHour, selectedMinute)
    }

    val monthCells = remember(displayYear, displayMonth) {
        buildMonthGridCells(displayYear, displayMonth)
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(title, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                TextButton(
                    onClick = {
                        displayYear = todayYear
                        displayMonth = todayMonth
                        selectedYear = todayYear
                        selectedMonth = todayMonth
                        selectedDay = todayDay
                    }
                ) {
                    Text("回到今天", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                // 上半部：可折叠「日期月历」卡片
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF8FAFC)),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { dateExpanded = !dateExpanded }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("日期", fontSize = 11.sp, color = Color(0xFF64748B))
                                Text(
                                    text = dateHeaderText,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BrandBlue
                                )
                            }
                            Icon(
                                imageVector = if (dateExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = if (dateExpanded) "收起日历" else "展开日历",
                                tint = Color(0xFF475569)
                            )
                        }

                        AnimatedVisibility(visible = dateExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                HorizontalDivider()
                                // 月份切换栏
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "${displayYear}年${displayMonth + 1}月",
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFF0F172A)
                                    )
                                    Row {
                                        IconButton(
                                            onClick = {
                                                if (displayMonth == Calendar.JANUARY) {
                                                    displayYear -= 1
                                                    displayMonth = Calendar.DECEMBER
                                                } else {
                                                    displayMonth -= 1
                                                }
                                            },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Rounded.ChevronLeft, contentDescription = "上个月")
                                        }
                                        IconButton(
                                            onClick = {
                                                if (displayMonth == Calendar.DECEMBER) {
                                                    displayYear += 1
                                                    displayMonth = Calendar.JANUARY
                                                } else {
                                                    displayMonth += 1
                                                }
                                            },
                                            modifier = Modifier.size(30.dp)
                                        ) {
                                            Icon(Icons.Rounded.ChevronRight, contentDescription = "下个月")
                                        }
                                    }
                                }

                                // 星期表头（一 二 三 四 五 六 日）
                                Row(modifier = Modifier.fillMaxWidth()) {
                                    listOf("一", "二", "三", "四", "五", "六", "日").forEach { wd ->
                                        Text(
                                            text = wd,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = Color(0xFF64748B),
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }

                                // 6 行 x 7 列手机端紧凑月历网格
                                monthCells.chunked(7).forEach { weekRow ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        weekRow.forEach { cell ->
                                            val isSelected = cell.year == selectedYear &&
                                                cell.month == selectedMonth &&
                                                cell.dayOfMonth == selectedDay
                                            val isToday = cell.year == todayYear &&
                                                cell.month == todayMonth &&
                                                cell.dayOfMonth == todayDay

                                            Box(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .aspectRatio(1f)
                                                    .padding(1.dp)
                                                    .clip(CircleShape)
                                                    .background(
                                                        if (isSelected) BrandBlue else Color.Transparent
                                                    )
                                                    .then(
                                                        if (isToday && !isSelected) {
                                                            Modifier.border(1.2.dp, BrandBlue, CircleShape)
                                                        } else {
                                                            Modifier
                                                        }
                                                    )
                                                    .clickable {
                                                        selectedYear = cell.year
                                                        selectedMonth = cell.month
                                                        selectedDay = cell.dayOfMonth
                                                        displayYear = cell.year
                                                        displayMonth = cell.month
                                                    },
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = "${cell.dayOfMonth}",
                                                    fontSize = 12.sp,
                                                    fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
                                                    color = when {
                                                        isSelected -> Color.White
                                                        !cell.inCurrentMonth -> Color(0xFFCBD5E1)
                                                        isToday -> BrandBlue
                                                        else -> Color(0xFF0F172A)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 下半部：可折叠「小时 & 分钟双滚轮」卡片
                Card(
                    colors = CardDefaults.cardColors(containerColor = Color(0xFFF8FAFC)),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { timeExpanded = !timeExpanded }
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column {
                                Text("时间（小时 : 分钟）", fontSize = 11.sp, color = Color(0xFF64748B))
                                Text(
                                    text = "🔔 $timeHeaderText",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = BrandBlue
                                )
                            }
                            Icon(
                                imageVector = if (timeExpanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = if (timeExpanded) "收起时间滚轮" else "展开时间滚轮",
                                tint = Color(0xFF475569)
                            )
                        }

                        AnimatedVisibility(visible = timeExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                HorizontalDivider()
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.Center,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Text("小时", fontSize = 11.sp, color = Color(0xFF64748B), fontWeight = FontWeight.SemiBold)
                                        WheelNumberPicker(
                                            displayedValues = hourLabels,
                                            value = selectedHour,
                                            onValueChange = { selectedHour = it },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(116.dp)
                                        )
                                    }
                                    Text(
                                        text = ":",
                                        fontSize = 20.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = BrandBlue,
                                        modifier = Modifier.padding(top = 14.dp)
                                    )
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Text("分钟", fontSize = 11.sp, color = Color(0xFF64748B), fontWeight = FontWeight.SemiBold)
                                        WheelNumberPicker(
                                            displayedValues = minuteLabels,
                                            value = selectedMinute,
                                            onValueChange = { selectedMinute = it },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(116.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            var now by remember { mutableStateOf(System.currentTimeMillis()) }
            androidx.compose.runtime.LaunchedEffect(Unit) {
                while (true) {
                    kotlinx.coroutines.delay(60_000L - now % 60_000L)
                    now = System.currentTimeMillis()
                }
            }
            Button(enabled = allowPast || selectedMillis > now, onClick = {
                now = System.currentTimeMillis()
                if (allowPast || selectedMillis > now) onConfirm(selectedMillis)
            }) {
                Text(if (allowPast || selectedMillis > now) "确定" else "请选择未来时间")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

private fun buildMonthGridCells(year: Int, month: Int): List<CalendarDayCell> {
    val firstOfMonth = Calendar.getInstance().apply {
        set(Calendar.YEAR, year)
        set(Calendar.MONTH, month)
        set(Calendar.DAY_OF_MONTH, 1)
    }
    val firstDayOfWeek = firstOfMonth.get(Calendar.DAY_OF_WEEK)
    val leadingBlanks = (firstDayOfWeek + 5) % 7

    val cursor = (firstOfMonth.clone() as Calendar).apply {
        add(Calendar.DAY_OF_MONTH, -leadingBlanks)
    }

    return List(42) {
        val cYear = cursor.get(Calendar.YEAR)
        val cMonth = cursor.get(Calendar.MONTH)
        val cDay = cursor.get(Calendar.DAY_OF_MONTH)
        val cell = CalendarDayCell(
            year = cYear,
            month = cMonth,
            dayOfMonth = cDay,
            inCurrentMonth = (cYear == year && cMonth == month)
        )
        cursor.add(Calendar.DAY_OF_MONTH, 1)
        cell
    }
}

@Composable
private fun WheelNumberPicker(
    displayedValues: Array<String>,
    value: Int,
    onValueChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    AndroidView(
        modifier = modifier,
        factory = { context ->
            NumberPicker(context).apply {
                minValue = 0
                maxValue = displayedValues.lastIndex
                this.displayedValues = displayedValues
                wrapSelectorWheel = true
                descendantFocusability = NumberPicker.FOCUS_BLOCK_DESCENDANTS
                this.value = value.coerceIn(0, displayedValues.lastIndex)
                setOnValueChangedListener { _, _, newVal ->
                    onValueChange(newVal)
                }
            }
        },
        update = { picker ->
            val target = value.coerceIn(0, displayedValues.lastIndex)
            if (picker.value != target) {
                picker.value = target
            }
        }
    )
}
