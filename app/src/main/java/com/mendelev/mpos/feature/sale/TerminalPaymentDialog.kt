package com.mendelev.mpos.feature.sale

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mendelev.mpos.core.ui.ActionStyle
import com.mendelev.mpos.core.ui.MposButton
import com.mendelev.mpos.core.ui.MposDialog
import com.mendelev.mpos.core.ui.MposPosIcon
import com.mendelev.mpos.core.ui.isMposDarkTheme

internal enum class TerminalPaymentStatus(val title: String, val hint: String) {
    Waiting("Ожидаем ответ терминала", "Завершите оплату на терминале"),
    Paid("Чек оплачен", "Терминал подтвердил оплату"),
    Cancelled("Оплата отменена", "Выберите способ оплаты ещё раз"),
    SaveFailed("Чек не сохранён", "Повторите сохранение без повторной оплаты"),
    Rejected("Оплата отклонена", "Терминал не подтвердил оплату"),
    Unknown("Результат неизвестен", "Проверьте, прошла ли оплата на терминале")
}

@Composable
internal fun TerminalPaymentDialog(
    status: TerminalPaymentStatus,
    amount: String?,
    detail: String?,
    busy: Boolean,
    onCheck: (() -> Unit)?,
    onRetry: (() -> Unit)?,
    onClose: () -> Unit,
    onUnpaid: (() -> Unit)?,
    onJson: (() -> Unit)? = null,
    onManualCard: (() -> Unit)? = null
) {
    MposDialog("Оплата через терминал", onClose, closable = true, maxWidth = 420.dp,
        header = {
            Text("Оплата через терминал", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (onJson != null) {
                IconButton(onClick = onJson, modifier = Modifier.semantics { contentDescription = "Посмотреть JSON" }) {
                    MposPosIcon("settings", Modifier.size(24.dp))
                }
            }
        }) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TerminalPaymentSignal(status)
        }
        Text(status.title, Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Text(if (status == TerminalPaymentStatus.Cancelled) status.hint else detail ?: status.hint, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        amount?.let {
            Text(it, Modifier.fillMaxWidth(), style = MaterialTheme.typography.displaySmall, textAlign = TextAlign.Center)
        }
        if (status == TerminalPaymentStatus.Unknown) {
            Text(if (onRetry != null) "Проверьте чек на терминале. Нажимая «Повторить попытку», вы подтверждаете, что списания не было." else "Закрытие окна не отменяет платёж.",
                Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (onCheck != null) MposButton("Проверить результат", onCheck, Modifier.fillMaxWidth(), enabled = !busy)
        }
        if (onRetry != null)
            MposButton("Повторить попытку", onRetry, Modifier.fillMaxWidth(), enabled = !busy)
        if (onManualCard != null)
            MposButton("Оплата вручную", onManualCard, Modifier.fillMaxWidth(), enabled = !busy, style = ActionStyle.Outline)
        if (status == TerminalPaymentStatus.Unknown && onUnpaid != null)
            MposButton("Оплата не прошла", onUnpaid, Modifier.fillMaxWidth(), enabled = !busy, style = ActionStyle.Outline)
        val cancel = onCheck == null && status != TerminalPaymentStatus.Paid
        MposButton(if (cancel) "Отмена" else "Закрыть", onClose, Modifier.fillMaxWidth(), enabled = !busy || cancel, style = ActionStyle.Outline)
    }
}

@Composable
private fun TerminalPaymentSignal(status: TerminalPaymentStatus) {
    val colors = MaterialTheme.colorScheme
    val target = when (status) {
        TerminalPaymentStatus.Waiting -> colors.onSurfaceVariant
        TerminalPaymentStatus.Paid -> colors.primary
        TerminalPaymentStatus.Cancelled, TerminalPaymentStatus.SaveFailed, TerminalPaymentStatus.Rejected -> colors.error
        TerminalPaymentStatus.Unknown -> if (isMposDarkTheme()) Color(0xFFE9C989) else Color(0xFF8A5A17)
    }
    val tint by animateColorAsState(target, tween(240), label = "payment signal color")
    Box(Modifier.size(88.dp).background(tint.copy(alpha = 0.12f), CircleShape), contentAlignment = Alignment.Center) {
        Crossfade(status, animationSpec = tween(220), label = "payment signal") { shown ->
            if (shown == TerminalPaymentStatus.Waiting) {
                CircularProgressIndicator(Modifier.size(44.dp), color = tint,
                    trackColor = tint.copy(alpha = 0.18f), strokeWidth = 4.dp)
            } else {
                TerminalPaymentMark(shown, tint)
            }
        }
    }
}

@Composable
private fun TerminalPaymentMark(status: TerminalPaymentStatus, color: Color) {
    var entered by remember(status) { mutableStateOf(false) }
    val progress by animateFloatAsState(if (entered) 1f else 0f, tween(280), label = "payment mark")
    LaunchedEffect(status) { entered = true }
    if (status == TerminalPaymentStatus.Unknown) {
        Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
            Text("?", style = MaterialTheme.typography.headlineLarge, color = color.copy(alpha = progress))
        }
        return
    }
    Canvas(Modifier.size(44.dp)) {
        fun point(x: Float, y: Float) = Offset(size.width * x, size.height * y)
        fun stroke(from: Offset, to: Offset, fraction: Float) {
            if (fraction > 0f) drawLine(color, from, lerp(from, to, fraction), 4.dp.toPx(), StrokeCap.Round)
        }
        if (status == TerminalPaymentStatus.Paid) {
            val joint = point(0.41f, 0.68f)
            stroke(point(0.22f, 0.49f), joint, (progress * 2f).coerceAtMost(1f))
            stroke(joint, point(0.78f, 0.31f), (progress * 2f - 1f).coerceAtLeast(0f))
        } else {
            // Equal diagonals share the exact center of the circular signal.
            val center = point(0.5f, 0.5f)
            if (progress > 0f) {
                drawLine(color, lerp(center, point(0.27f, 0.27f), progress),
                    lerp(center, point(0.73f, 0.73f), progress), 4.dp.toPx(), StrokeCap.Round)
                drawLine(color, lerp(center, point(0.73f, 0.27f), progress),
                    lerp(center, point(0.27f, 0.73f), progress), 4.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}
