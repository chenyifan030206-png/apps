package studio.qingying.raw

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun EditSlider(label: String, current: Float, range: ClosedFloatingPointRange<Float>,
                       enabled: Boolean, unit: String, update: (Float) -> Unit, finish: () -> Unit, reset: Float = 0f) {
    val selection = LocalParameterSelection.current
    if (selection?.current != null && selection.current != label) return
    var input by remember { mutableStateOf<String?>(null) }
    val numericScale = if (unit.isEmpty() && range.start == -1f && range.endInclusive == 1f) 100f else 1f
    val formatted = if (numericScale == 100f) (current * numericScale).roundToInt().toString() else current.decimals()
    val latest by rememberUpdatedState(current)
    val change by rememberUpdatedState(update)
    val commit by rememberUpdatedState(finish)
    val haptic = LocalHapticFeedback.current
    val accent = MaterialTheme.colorScheme.primary
    val track = MaterialTheme.colorScheme.outline
    val valueLabel = MaterialTheme.colorScheme.onSurface
    val span = range.endInclusive - range.start
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    val valueWidth = if (unit.isEmpty()) 64.dp else 76.dp * fontScale

    Row(Modifier.fillMaxWidth().height(if (selection?.current == null) 52.dp else 60.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.widthIn(min = 65.dp, max = 103.dp).heightIn(min = 48.dp)
            .wrapContentHeight().then(if (selection == null) Modifier else Modifier.clickable(enabled = enabled) {
                selection.open(label)
            }), style = MaterialTheme.typography.bodyMedium)
        Canvas(Modifier.weight(1f).height(48.dp).semantics {
            contentDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(current.coerceIn(range), range)
            if (enabled) setProgress { amount ->
                change(amount.coerceIn(range))
                commit()
                true
            }
        }.pointerInput(label, range, enabled) {
            if (!enabled || span <= 0f) return@pointerInput
            var lastTap = 0L
            var lastTapX = 0f
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val inset = 10.dp.toPx()
                val width = (size.width - 2 * inset).coerceAtLeast(1f)
                val touchSlop = viewConfiguration.touchSlop
                val start = latest
                var dragged = false
                var committed = false
                var previous = start
                try {
                    while (true) {
                        val pointer = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                        if (pointer.isConsumed) break
                        val motion = pointer.position - down.position
                        if (!dragged && abs(motion.y) > touchSlop && abs(motion.y) >= abs(motion.x)) break
                        if (!dragged && abs(motion.x) > touchSlop && abs(motion.x) > abs(motion.y)) dragged = true
                        if (dragged) {
                            pointer.consume()
                            val raw = range.start + ((pointer.position.x - inset) / width).coerceIn(0f, 1f) * span
                            val increment = if (unit == " EV") .05f else if (numericScale == 100f) .01f else 0f
                            val next = (if (increment > 0f) (raw / increment).roundToInt() * increment else raw).coerceIn(range)
                            if ((previous < reset && next >= reset) || (previous > reset && next <= reset))
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            if (next != previous) change(next)
                            previous = next
                            if (!pointer.pressed) {
                                committed = true
                                lastTap = 0L
                                commit()
                                break
                            }
                        } else if (!pointer.pressed) {
                            val knob = inset + width * (start - range.start) / span
                            val onKnob = abs(pointer.position.x - knob) <= 12.dp.toPx()
                            val repeated = lastTap > 0L && pointer.uptimeMillis - lastTap <= viewConfiguration.doubleTapTimeoutMillis &&
                                abs(pointer.position.x - lastTapX) < 18.dp.toPx()
                            pointer.consume()
                            if (repeated && onKnob) {
                                change(reset.coerceIn(range))
                                commit()
                                lastTap = 0L
                            } else {
                                lastTap = if (onKnob) pointer.uptimeMillis else 0L
                                lastTapX = pointer.position.x
                                if (!onKnob) {
                                    val step = if (unit == " EV") .01f else span / 200f
                                    change((start + if (pointer.position.x < knob) -step else step).coerceIn(range))
                                    commit()
                                }
                            }
                            break
                        }
                    }
                } finally {
                    if (dragged && !committed) selection?.cancel?.invoke() ?: commit()
                }
            }
        }) {
            val start = 10.dp.toPx()
            val end = (size.width - start).coerceAtLeast(start)
            val y = size.height * .5f
            fun x(value: Float) = start + (end - start) * ((value - range.start) / span.coerceAtLeast(.00001f)).coerceIn(0f, 1f)
            val knob = x(current)
            val zero = x(reset)
            val width = 2.5.dp.toPx()
            drawLine(track, Offset(start, y), Offset(end, y), width, StrokeCap.Round)
            drawLine(accent, Offset(zero, y), Offset(knob, y), width, StrokeCap.Round)
            if (reset > range.start && reset < range.endInclusive)
                drawLine(track, Offset(zero, y - 4.dp.toPx()), Offset(zero, y + 4.dp.toPx()), 1.dp.toPx())
            drawCircle(if (enabled) accent else track, 7.dp.toPx(), Offset(knob, y))
        }
        TextButton(onClick = { input = formatted }, enabled = enabled, modifier = Modifier.width(valueWidth),
            contentPadding = PaddingValues(horizontal = 4.dp)) {
            Text(formatted + unit, Modifier.fillMaxWidth(), textAlign = TextAlign.End, color = valueLabel, maxLines = 1)
        }
    }
    input?.let { text ->
        val value = text.replace(',', '.').toFloatOrNull()?.div(numericScale)?.takeIf { it.isFinite() && it in range }
        AlertDialog(onDismissRequest = { input = null }, title = { Text(label) },
            text = {
                OutlinedTextField(text, { input = it }, singleLine = true, supportingText = {
                    Text("${range.start * numericScale} ～ ${range.endInclusive * numericScale}$unit")
                })
            }, confirmButton = {
                TextButton(enabled = value != null, onClick = {
                    if (value != null) { update(value); finish(); input = null }
                }) { Text("应用") }
            }, dismissButton = {
                TextButton(onClick = { update(reset); finish(); input = null }) { Text("归零") }
                TextButton(onClick = { input = null }) { Text("取消") }
            })
    }
}
