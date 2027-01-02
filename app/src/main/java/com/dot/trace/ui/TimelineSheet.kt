package com.dot.trace.ui

import androidx.compose.foundation.background
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Place
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dot.trace.data.PlaceEntity
import com.dot.trace.data.rememberAddress
import com.dot.trace.trips.Segment
import com.dot.trace.trips.TransportMode
import com.dot.trace.ui.theme.Dot
import java.text.SimpleDateFormat
import kotlin.math.roundToInt
import java.util.Date
import java.util.Locale

/**
 * 하루 타임라인 (화면 전체): 아래 카드가 커지면서 열린다.
 * 머문 곳과 이동을 시간순으로. 누르면 지도에서, 연필로 고치기
 */
@Composable
fun TimelinePanel(
    title: String,
    segments: List<Segment>,
    onClose: () -> Unit,
    onPick: (Segment) -> Unit,
    onEdit: (Segment) -> Unit,
    modifier: Modifier = Modifier,
    /** 이 날의 내 차 승차·하차 (B안) */
    parkings: List<com.dot.trace.data.ParkingEntity> = emptyList(),
    dayFrom: Long = 0L,
    dayTo: Long = Long.MAX_VALUE,
    onPickParking: (com.dot.trace.data.ParkingEntity) -> Unit = {},
    /** 여러 날을 한 번에 볼 때는 시각 앞에 날짜를 붙인다 */
    withDate: Boolean = false,
) {
    androidx.activity.compose.BackHandler(onBack = onClose)
    // 승차·하차 이벤트를 이동·머문 곳 사이에 시간순으로 끼워 넣는다
    val events = remember(parkings, dayFrom, dayTo) {
        buildList {
            for (pk in parkings) {
                if (pk.parkedAt in dayFrom until dayTo) add(Triple(pk.parkedAt, true, pk))
                pk.leftAt?.let { if (it in dayFrom until dayTo) add(Triple(it, false, pk)) }
            }
        }
    }
    val rows: List<Any> = remember(segments, events) {
        (segments.map { it.start to (it as Any) } + events.map { it.first to (it as Any) })
            .sortedBy { it.first }.map { it.second }
    }
    val moves = segments.filter { !it.stay }
    val km = moves.sumOf { it.distanceM } / 1000
    val moveMs = moves.sumOf { it.durationMs }
    androidx.compose.material3.Surface(
        modifier = modifier.fillMaxSize(),
        color = Dot.Surface,
        contentColor = Dot.Text,
    ) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            // 위: 접기 손잡이 + 제목 + 닫기
            Box(
                Modifier.fillMaxWidth().clickable(onClick = onClose).padding(top = 10.dp, bottom = 6.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.width(56.dp).height(8.dp).clip(RoundedCornerShape(50)).background(Dot.Lime))
            }
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("하루 타임라인", style = MaterialTheme.typography.titleLarge, color = Dot.Text, fontWeight = FontWeight.Bold)
                    Text(title, style = MaterialTheme.typography.bodySmall, color = Dot.Muted)
                }
                IconButton(onClick = onClose) {
                    Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "닫기", tint = Dot.Text)
                }
            }
            // 요약
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SummaryTile("이동 거리", "%.1f km".format(Locale.US, km), Modifier.weight(1f))
                SummaryTile("이동 시간", durationText(moveMs), Modifier.weight(1f))
                if (events.isNotEmpty()) SummaryTile("내 차 승하차", "${events.size}회", Modifier.weight(1f))
                else SummaryTile("머문 곳", "${segments.count { it.stay }}곳", Modifier.weight(1f))
            }
            Text(
                "누르면 지도에서 보여 주고, 연필을 누르면 이름이나 이동 수단을 고칠 수 있어요. 고친 내용은 다음에도 기억해요.",
                style = MaterialTheme.typography.bodySmall,
                color = Dot.Muted,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp),
            )
            if (segments.isEmpty()) {
                Text(
                    "이 날은 아직 정리할 기록이 없어요.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Dot.Muted,
                    modifier = Modifier.padding(20.dp),
                )
            }
            LazyColumn(Modifier.weight(1f)) {
                itemsIndexed(rows, key = { _, r ->
                    when (r) {
                        is Segment -> "${r.stay}-${r.start}"
                        is Triple<*, *, *> -> "ev-${r.first}-${r.second}"
                        else -> r.hashCode()
                    }
                }) { i, r ->
                    when (r) {
                        is Segment -> TimelineRow(r, first = i == 0, last = i == rows.lastIndex, onClick = { onPick(r) }, onEdit = { onEdit(r) }, withDate = withDate)
                        is Triple<*, *, *> -> {
                            val pk = r.third as com.dot.trace.data.ParkingEntity
                            ParkingEventRow(pk, alight = r.second as Boolean, time = r.first as Long, onClick = { onPickParking(pk) })
                        }
                    }
                }
                // Google 장소 정보로 붙인 이름이 있으면 출처 표시
                if (segments.any { it.nameFromGoogle }) {
                    item {
                        Text(
                            "장소 이름 일부: Google Maps",
                            style = MaterialTheme.typography.labelSmall,
                            color = Dot.Faint,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 16.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SummaryTile(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier.clip(RoundedCornerShape(16.dp)).background(Dot.Surface2).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Text(value, style = MaterialTheme.typography.titleMedium, color = Dot.Text, fontWeight = FontWeight.Bold, maxLines = 1)
        Text(label, style = MaterialTheme.typography.labelSmall, color = Dot.Muted)
    }
}

@Composable
private fun TimelineRow(s: Segment, first: Boolean, last: Boolean, onClick: () -> Unit, onEdit: () -> Unit, withDate: Boolean = false) {
    val fmt = remember(withDate) { SimpleDateFormat(if (withDate) "M/d HH:mm" else "HH:mm", Locale.KOREA) }
    val color = if (s.stay) (if (s.placeKind != null) Dot.Lime else Dot.Text) else ModeStyle.color(s.mode)
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = 20.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // 왼쪽 세로 줄 + 아이콘
        Box(Modifier.width(36.dp).height(if (s.stay) 72.dp else 64.dp), contentAlignment = Alignment.Center) {
            Column(Modifier.fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                Box(Modifier.width(2.dp).weight(1f).background(if (first) Dot.Surface else Dot.Line))
                Box(Modifier.width(2.dp).weight(1f).background(if (last) Dot.Surface else Dot.Line))
            }
            Box(
                Modifier.size(if (s.stay) 34.dp else 28.dp).clip(CircleShape)
                    .background(if (s.stay) Dot.Surface2 else color.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(iconFor(s), null, tint = color, modifier = Modifier.size(if (s.stay) 18.dp else 16.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            if (s.stay) {
                val address = rememberAddress(s.lat, s.lng)
                Text(
                    s.name ?: address ?: "머문 곳",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = Dot.Text,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    "${fmt.format(Date(s.start))}–${fmt.format(Date(s.end))} · ${durationText(s.durationMs)}" +
                        (if (s.name != null && address != null) "\n$address" else ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = Dot.Muted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else {
                Text(
                    "${s.mode.label} · ${"%.1f".format(Locale.US, s.distanceM / 1000)}km",
                    style = MaterialTheme.typography.titleMedium,
                    color = Dot.Text,
                )
                Text(
                    "${fmt.format(Date(s.start))}–${fmt.format(Date(s.end))} · ${durationText(s.durationMs)}" +
                        (if (s.edited) " · 직접 고침" else if (s.learned) " · 학습한 경로" else ""),
                    style = MaterialTheme.typography.bodySmall,
                    color = Dot.Muted,
                )
            }
        }
        IconButton(onClick = onEdit) { Icon(Icons.Rounded.Edit, "고치기", tint = Dot.Faint, modifier = Modifier.size(20.dp)) }
    }
}

private fun iconFor(s: Segment): ImageVector = when {
    !s.stay -> ModeStyle.icon(s.mode)
    s.placeKind == PlaceEntity.HOME -> Icons.Rounded.Home
    s.placeKind == PlaceEntity.WORK -> Icons.Rounded.Work
    s.placeKind == PlaceEntity.FAV -> Icons.Rounded.Star
    else -> Icons.Rounded.Place
}

fun durationText(ms: Long): String {
    val min = ms / 60_000
    val h = min / 60
    return when {
        h >= 1 && min % 60 == 0L -> "${h}시간"
        h >= 1 -> "${h}시간 ${min % 60}분"
        else -> "${min}분"
    }
}

/** 머문 곳 이름 고치기 */
@Composable
fun StayEditDialog(seg: Segment, onDismiss: () -> Unit, onSave: (name: String, remember: Boolean) -> Unit) {
    val address = rememberAddress(seg.lat, seg.lng)
    var name by remember { mutableStateOf(seg.name ?: "") }
    var rememberIt by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("머문 곳 이름") },
        text = {
            Column {
                address?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Dot.Muted) }
                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(30) },
                    label = { Text("예: 헬스장, 부모님 댁") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Dot.Lime, focusedLabelColor = Dot.Lime, cursorColor = Dot.Lime),
                )
                Spacer(Modifier.height(8.dp))
                CheckRow("다음에도 이곳은 이 이름으로", rememberIt) { rememberIt = it }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, rememberIt) }) { Text("저장") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
        containerColor = Dot.Surface,
    )
}

/** 한 이동 구간의 평균 속도: 거리 ÷ 이동한 시간 (예: 71km/h, 4.3km/h) */
fun avgSpeedText(t: Segment): String {
    val hours = (t.end - t.start) / 3_600_000.0
    if (hours <= 0) return "-"
    val kmh = t.distanceM / 1000.0 / hours
    return if (kmh >= 10) "${kmh.roundToInt()}km/h" else "${"%.1f".format(Locale.US, kmh)}km/h"
}

/** 이동 구간 정보: 시각 · 걸린 시간 · 평균 속도 (지도 카드와 수단 고치기 창에서 함께 쓴다) */
@Composable
fun SegmentStats(s: Segment, modifier: Modifier = Modifier) {
    val fmt = remember { SimpleDateFormat("HH:mm", Locale.KOREA) }
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        StatCell("시간", "${fmt.format(Date(s.start))}–${fmt.format(Date(s.end))}", Modifier.weight(1.35f))
        StatCell("걸린 시간", durationText(s.durationMs), Modifier.weight(1f))
        StatCell("평균 속도", avgSpeedText(s), Modifier.weight(1f))
    }
}

@Composable
private fun StatCell(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = Dot.Muted)
        Text(value, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = Dot.Text)
    }
}

/** 여행 이름 고치기 */
@Composable
fun TripNameDialog(current: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("여행 이름") },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(30) },
                label = { Text("예: 서유럽 여행") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                colors = OutlinedTextFieldDefaults.colors(focusedBorderColor = Dot.Lime, focusedLabelColor = Dot.Lime, cursorColor = Dot.Lime),
            )
        },
        confirmButton = { TextButton(onClick = { onSave(name) }) { Text("저장") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
        containerColor = Dot.Surface,
    )
}

/** 이동 수단 고치기 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MoveEditDialog(
    seg: Segment,
    onDismiss: () -> Unit,
    onDeleteSpan: (() -> Unit)? = null,
    onSave: (mode: TransportMode, learn: Boolean) -> Unit,
) {
    var mode by remember { mutableStateOf(seg.mode) }
    var learn by remember { mutableStateOf(true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("이동 수단") },
        text = {
            Column {
                Text(
                    "${seg.mode.label} · ${"%.1f".format(Locale.US, seg.distanceM / 1000)}km",
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = Dot.Text,
                )
                Spacer(Modifier.height(8.dp))
                SegmentStats(seg)
                Spacer(Modifier.height(16.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TransportMode.entries.filter { it != TransportMode.Unknown }.forEach { m ->
                        val on = m == mode
                        val c = ModeStyle.color(m)
                        Row(
                            Modifier.clip(RoundedCornerShape(50)).background(if (on) c else Dot.Surface2)
                                .clickable { mode = m }.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(ModeStyle.icon(m), null, tint = if (on) Dot.Ink else c, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(m.label, style = MaterialTheme.typography.labelLarge, color = if (on) Dot.Ink else Dot.Text)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                CheckRow("이 경로로 다니는 이동은 다음에도 이 수단으로 (일부 구간만 겹쳐도)", learn) { learn = it }
                if (seg.spanId != null && onDeleteSpan != null) {
                    TextButton(onClick = onDeleteSpan) { Text("지도에서 고른 수단 지우기", color = Dot.Coral) }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(mode, learn) }) { Text("저장") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
        containerColor = Dot.Surface,
    )
}

@Composable
private fun CheckRow(text: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(
            checked = checked,
            onCheckedChange = onChange,
            colors = CheckboxDefaults.colors(checkedColor = Dot.Lime, checkmarkColor = Dot.OnLime),
        )
        Text(text, style = MaterialTheme.typography.bodyMedium, color = Dot.Text)
    }
}

/** 이동 수단 고르기 (지도에서 점을 눌렀을 때) */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModePickDialog(
    title: String,
    body: String,
    initial: TransportMode?,
    onDismiss: () -> Unit,
    confirmLabel: String = "확인",
    onPick: (TransportMode) -> Unit,
) {
    // 칩을 누르면 고르고, 확인을 눌러야 저장 (미리 골라 둔 수단도 확인만 누르면 됨)
    var picked by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(body, style = MaterialTheme.typography.bodySmall, color = Dot.Muted)
                Spacer(Modifier.height(12.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TransportMode.entries.filter { it != TransportMode.Unknown }.forEach { m ->
                        val on = m == picked
                        val c = ModeStyle.color(m)
                        Row(
                            Modifier.clip(RoundedCornerShape(50)).background(if (on) c else Dot.Surface2)
                                .clickable { picked = m }.padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(ModeStyle.icon(m), null, tint = if (on) Dot.Ink else c, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(m.label, style = MaterialTheme.typography.labelLarge, color = if (on) Dot.Ink else Dot.Text)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { picked?.let(onPick) }, enabled = picked != null) {
                Text(confirmLabel, color = if (picked != null) Dot.Lime else Dot.Faint)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("취소") } },
        containerColor = Dot.Surface,
    )
}
