package com.geomind.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.geomind.app.engine.LocalIntentPasteExperiment
import com.geomind.app.viewmodel.PasteIntentExperimentViewModel
import java.util.Locale

@Composable
internal fun PasteIntentExperimentPanel(
    state: PasteIntentExperimentViewModel.State,
    canRun: Boolean,
    canToggle: Boolean,
    onToggle: (Boolean) -> Unit,
    onRun: () -> Unit
) {
    if (!com.geomind.app.BuildConfig.DEBUG || !com.geomind.app.BuildConfig.ENABLE_DIAGNOSTICS) return
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        HorizontalDivider()
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("小模型对照试跑（仅本次预览）", style = MaterialTheme.typography.titleSmall)
            Switch(
                checked = state.enabled,
                onCheckedChange = onToggle,
                enabled = canToggle,
                modifier = Modifier.semantics { contentDescription = "端侧小模型实验" }
            )
        }
        Text("此开关仅用于本机对照，不改变正式解析。正式开关在隐私中心的「智能解析与隐私保护」。试跑不联网、不建事项。", fontSize = 12.sp)
        OutlinedButton(
            onClick = onRun,
            enabled = canRun && !state.loading,
            modifier = Modifier.testTag("paste-trial-run")
        ) {
            Text(if (state.loading) "本机试跑中…" else "本机试跑")
        }
        if (state.failed) Text("试跑失败，可以重试；正常解析不受影响。", fontSize = 12.sp)
        state.result?.let { PasteExperimentResults(it) }
    }
}

@Composable
private fun PasteExperimentResults(result: LocalIntentPasteExperiment.Preview) {
    if (result.modelStatus == LocalIntentPasteExperiment.Status.TOO_LONG) {
        Text("试跑文本过长，请分段后重试；不影响正常解析。", fontSize = 12.sp)
        return
    }
    Text("A · L1 本机提议：${result.localCount} 条", Modifier.testTag("paste-trial-local"), fontSize = 12.sp)
    result.localTitles.forEach { title ->
        Text(title, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    when (result.modelStatus) {
        LocalIntentPasteExperiment.Status.OFF -> return
        LocalIntentPasteExperiment.Status.NO_FRAGMENTS -> Text("B · 没有可试跑的额外片段", fontSize = 12.sp)
        LocalIntentPasteExperiment.Status.MODEL_UNAVAILABLE -> Text("B · 模型文件不可用，只显示 L1", fontSize = 12.sp)
        LocalIntentPasteExperiment.Status.SCORED -> {
            Text("B · 额外模型提示：${result.hintCount} 条", Modifier.testTag("paste-trial-model"), fontSize = 12.sp)
            Text(
                "评分片段 ${result.scoredCount} 个，未命中特征 ${result.noFeaturesCount} 个；阈值 ${result.threshold?.let(::displayScore)}。",
                fontSize = 11.sp
            )
            result.hints.forEach { hint ->
                Text(
                    "${displayScore(hint.score)} · ${hint.maskedText}",
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (result.hintCount > result.hints.size) Text("仅显示前 ${result.hints.size} 条提示", fontSize = 11.sp)
            if (result.hintCount > 0) Text("分数只提示可能有事项，不代表确认漏检。", fontSize = 11.sp)
        }
        LocalIntentPasteExperiment.Status.TOO_LONG -> Unit
    }
    if (result.skippedSensitive > 0) Text("已跳过验证码或口令片段。", fontSize = 11.sp)
}

private fun displayScore(value: Double) = String.format(Locale.ROOT, "%.3f", value)
