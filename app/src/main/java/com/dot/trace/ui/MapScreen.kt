package com.dot.trace.ui

import android.location.Location
import androidx.compose.foundation.background
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Timeline
import androidx.compose.material.icons.rounded.Sell
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.MyLocation
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dot.trace.data.PointEntity
import com.dot.trace.data.rememberAddress
import com.dot.trace.tracking.Phase
import com.dot.trace.tracking.TrackerStatus
import com.dot.trace.tracking.TrackingService
import com.dot.trace.trips.Segment
import com.dot.trace.trips.TransportMode
import com.dot.trace.ui.theme.Dot
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import kotlin.math.roundToInt
import java.time.Instant
import java.time.LocalDate
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.compose.rememberLauncherForActivityResult
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MapScreen(
    vm: MainViewModel,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenStats: (String?) -> Unit,
    focusTarget: Pair<Double, Double>?,
    onFocusConsumed: () -> Unit,
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val date by vm.date.collectAsStateWithLifecycle()
    val day by vm.day.collectAsStateWithLifecycle()
    // 날짜를 막 바꿨을 때 이전 날짜의 목록이 잠깐 보이지 않도록
    // 여행 묶어 보기: 여행 기간 안의 날짜에서 '여행'을 고르면 여행 전체를 한 번에 본다
    val tripRange by vm.tripRange.collectAsStateWithLifecycle()
    val tripView by vm.tripView.collectAsStateWithLifecycle()
    val tripSum by vm.tripSummary.collectAsStateWithLifecycle()
    val trip = tripSum?.takeIf { tripView && it.range == tripRange }
    var renamingTrip by remember { mutableStateOf(false) }
    val points = trip?.points ?: if (day.date == date) day.points else emptyList()
    val latest by vm.latest.collectAsStateWithLifecycle()
    val tripsState by vm.trips.collectAsStateWithLifecycle()
    val segments = trip?.segments ?: if (tripsState.date == date) tripsState.segments else emptyList()
    val moves = remember(segments) { segments.filter { !it.stay } }
    val stays = remember(segments) { segments.filter { it.stay } }
    var selectedStay by remember { mutableStateOf<Segment?>(null) }
    var showTimeline by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Segment?>(null) }
    // 지도 점의 이동 수단 고르기
    // (점, 탑승인지) — 탑승이면 고른 수단으로 A~B 지정을 시작
    var modePick by remember { mutableStateOf<Pair<PointEntity, Boolean>?>(null) }
    val boarding by vm.boarding.collectAsStateWithLifecycle()
    // 내 차 주차
    val parkings by vm.parkings.collectAsStateWithLifecycle()
    val selectedParkingId by vm.selectedParkingId.collectAsStateWithLifecycle()
    val selectedParking = parkings.firstOrNull { it.id == selectedParkingId }
    val currentParking = parkings.firstOrNull { it.leftAt == null }
    var editParking by remember { mutableStateOf<com.dot.trace.data.ParkingEntity?>(null) }
    var showParkingPhoto by remember { mutableStateOf<String?>(null) }
    var photoTarget by remember { mutableStateOf<Pair<Long, String>?>(null) }
    val takePhoto = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val t = photoTarget
        if (ok && t != null) vm.setParkingPhoto(t.first, t.second)
        else t?.let { java.io.File(parkingPhotoDir(context), it.second).delete() }
        photoTarget = null
    }
    fun startPhoto(p: com.dot.trace.data.ParkingEntity) {
        val name = "p${p.id}_${System.currentTimeMillis()}.jpg"
        val f = java.io.File(parkingPhotoDir(context), name)
        val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", f)
        photoTarget = p.id to name
        runCatching { takePhoto.launch(uri) }
    }
    val suggestion by vm.suggestion.collectAsStateWithLifecycle()
    var selectedTrip by remember { mutableStateOf<Segment?>(null) }
    val status by vm.status.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val places by vm.places.collectAsStateWithLifecycle()
    val pendingReport by vm.pendingReport.collectAsStateWithLifecycle()
    // '내 위치' 버튼으로 잡은 현재 위치 (기록과 별개로 지도에만 표시)
    var me by remember { mutableStateOf<android.location.Location?>(null) }
    var locating by remember { mutableStateOf(false) }
    val controller = remember { MapController() }
    var meNote by remember { mutableStateOf<String?>(null) }
    var noteSeq by remember { mutableIntStateOf(0) }
    val haptic = LocalHapticFeedback.current

    fun note(text: String) { meNote = text; noteSeq++ }

    /**
     * 현재 위치 찾기.
     * 1) OS가 갖고 있던 최근 위치를 바로 보여 주고 (즉시 반응)
     * 2) 새로 정확한 위치를 최대 15초 동안 찾아 바꿔 준다.
     */
    fun locate(moveCamera: Boolean) {
        if (!hasLocationPermission(context)) {
            note("위치 권한이 필요해요")
            (points.lastOrNull() ?: latest)?.let { controller.focus(it) }
            return
        }
        if (locating) return
        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
        locating = true
        note("현재 위치 찾는 중…")
        lastKnownLocation(context).addOnSuccessListener { last ->
            if (last != null && locating) {
                me = last
                if (moveCamera) controller.focusAt(last.latitude, last.longitude)
            }
        }
        freshLocation(context)
            .addOnSuccessListener { loc ->
                if (loc != null) {
                    me = loc
                    if (moveCamera) controller.focusAt(loc.latitude, loc.longitude)
                    note("오차 약 ${loc.accuracy.toInt()}m")
                } else if (me != null) {
                    note("최근 위치를 표시했어요")
                } else {
                    note("위치를 못 찾았어요")
                    (points.lastOrNull() ?: latest)?.let { controller.focus(it) }
                }
            }
            .addOnFailureListener { note(if (me != null) "최근 위치를 표시했어요" else "위치를 못 찾았어요") }
            .addOnCompleteListener { locating = false }
    }

    // 안내 문구는 3초 뒤 사라진다
    LaunchedEffect(noteSeq) {
        if (meNote == null || locating) return@LaunchedEffect
        kotlinx.coroutines.delay(3_000)
        if (!locating) meNote = null
    }
    LaunchedEffect(locating) {
        if (!locating && meNote != null) { kotlinx.coroutines.delay(3_000); if (!locating) meNote = null }
    }

    var selected by remember { mutableStateOf<PointEntity?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var showPoints by remember { mutableStateOf(false) }
    var mapLoaded by remember { mutableStateOf(false) }
    var fittedFor by remember { mutableStateOf<Any?>(null) }
    // 아래 카드: 쓸어 내리면 작게, 쓸어 올리면 원래 크기
    var cardCollapsed by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    val panelAlpha = settings.panelAlpha

    with(density) {
        controller.paddingTop = (WindowInsets.statusBars.getTop(this) + 84.dp.roundToPx())
        controller.paddingBottom = (WindowInsets.navigationBars.getBottom(this) + (if (cardCollapsed) 120.dp else if (moves.isEmpty()) 280.dp else 350.dp).roundToPx())
        controller.paddingSide = 40.dp.roundToPx()
    }

    // 머물러 있던 구간은 점이 겹치므로, 15m 이상 움직였을 때만 점을 하나씩 찍는다
    // 머문 곳 안의 점(GPS 흔들림)은 숨기고 원 하나로 보여 준다 → 이동 중 점만 찍는다
    val dots = remember(points, stays) {
        val inStay = stays.flatMap { st -> st.points.map { it.id } }.toHashSet()
        thinOut(points.filter { it.id !in inStay }, minDistanceM = 15f)
    }
    val distanceKm = remember(points) { distanceKm(points) }

    LaunchedEffect(date) { selected = null; selectedTrip = null; selectedStay = null }
    LaunchedEffect(selected, selectedStay) { if (selected != null || selectedStay != null) cardCollapsed = false }

    // 각 위치가 어느 이동 수단 구간에 속하는지 (점 색칠용)
    val modeOfPoint = remember(moves) {
        HashMap<Long, TransportMode>().apply { moves.forEach { m -> m.points.forEach { put(it.id, m.mode) } } }
    }

    fun fit(pts: List<PointEntity>) = controller.fit(pts)

    // 리포트에서 '지도에서 보기'로 넘어왔을 때
    LaunchedEffect(focusTarget, mapLoaded) {
        val t = focusTarget ?: return@LaunchedEffect
        if (!mapLoaded) return@LaunchedEffect
        kotlinx.coroutines.delay(400) // 날짜 맞춤 이동이 끝난 뒤에
        controller.focusAt(t.first, t.second)
        onFocusConsumed()
    }

    // 날짜를 바꾸면(또는 그날 첫 기록이 생기면) 그날의 경로가 모두 보이게 카메라를 맞춘다
    // 앱을 열면 현재 위치를 한 번 찾아 파란 점으로 보여 준다 (오늘 기록이 없으면 그쪽으로 이동)
    LaunchedEffect(mapLoaded) {
        if (mapLoaded && me == null) locate(moveCamera = points.isEmpty() && date == vm.today)
    }

    LaunchedEffect(mapLoaded, day.date, points.isNotEmpty(), trip?.range) {
        val fitKey: Any = trip?.range ?: date
        if (!mapLoaded || day.date != date || fittedFor == fitKey) return@LaunchedEffect
        if (points.isEmpty()) {
            latest?.let { controller.focus(it) }
            return@LaunchedEffect
        }
        controller.fit(points)
        fittedFor = fitKey
    }

    Box(Modifier.fillMaxSize().background(Dot.Ink)) {
        TraceMap(
            controller = controller,
            points = points,
            dots = dots,
            moves = moves,
            modeOfPoint = modeOfPoint,
            selectedTrip = selectedTrip,
            selected = selected,
            onPointClick = { p ->
                selected = p
                selectedStay = null
                if (p == null) selectedTrip = null
            },
            stays = stays,
            onStayClick = { st -> selectedStay = st; selected = null; selectedTrip = null },
            styleName = settings.mapStyle,
            places = places,
            parkings = run {
                val from = (trip?.range?.start ?: date).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                val to = (trip?.range?.end ?: date).plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                val day = parkings.filter { it.parkedAt in from until to }
                (if (date == LocalDate.now()) day + listOfNotNull(currentParking) else day).distinctBy { it.id }
            },
            onParkingClick = { pk ->
                vm.selectParking(pk.id)
                selected = null; selectedStay = null; selectedTrip = null
            },
            boardingAt = boarding?.let { com.google.android.gms.maps.model.LatLng(it.lat, it.lng) to "${it.mode.label} 탑승" },
            me = me,
            onReady = { mapLoaded = true },
            modifier = Modifier.fillMaxSize(),
        )

        // 시스템 바 뒤 어두운 바탕: 지도 색과 관계없이 시계·배터리 아이콘과 하단 내비게이션 버튼이 잘 보이게
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth()
                .windowInsetsTopHeight(WindowInsets.statusBars)
                .background(Dot.Ink.copy(alpha = 0.6f)),
        )
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .windowInsetsBottomHeight(WindowInsets.navigationBars)
                .background(Dot.Ink.copy(alpha = 0.92f)),
        )

        // 위: 날짜 선택 + 리포트 + 설정, 그리고 리포트 준비 안내
        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            DatePill(
                date = date,
                isToday = date == vm.today,
                onPrev = { vm.shiftDate(-1) },
                onNext = { vm.shiftDate(1) },
                onPick = { showPicker = true },
                tripLabel = trip?.range?.let { "${it.start.monthValue}/${it.start.dayOfMonth} – ${it.end.monthValue}/${it.end.dayOfMonth}" },
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            RoundIconButton(onClick = { onOpenStats(null) }) {
                Icon(Icons.Rounded.BarChart, contentDescription = "이동 리포트", tint = Dot.Text)
            }
            Spacer(Modifier.width(8.dp))
            RoundIconButton(onClick = onOpenSettings) {
                Icon(Icons.Rounded.Settings, contentDescription = "설정", tint = Dot.Text)
            }
        }
        if (tripRange != null) {
            Spacer(Modifier.height(8.dp))
            TripToggle(tripView) { vm.setTripView(it) }
        }
        boarding?.let { bd ->
            Spacer(Modifier.height(10.dp))
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = Dot.Surface.copy(alpha = 0.97f),
                shadowElevation = 6.dp,
                border = androidx.compose.foundation.BorderStroke(1.dp, Dot.Lime.copy(alpha = 0.6f)),
            ) {
                Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(ModeStyle.icon(bd.mode), null, tint = ModeStyle.color(bd.mode), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${bd.mode.label} ${SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(bd.time))} 탑승 · 내린 곳의 점을 눌러 '여기서 하차'",
                        style = MaterialTheme.typography.bodySmall,
                        color = Dot.Text,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = { vm.cancelBoarding() }) { Text("취소", color = Dot.Muted) }
                }
            }
        }
        suggestion?.let { sg ->
            Spacer(Modifier.height(10.dp))
            Surface(shape = RoundedCornerShape(18.dp), color = Dot.Surface.copy(alpha = 0.97f), shadowElevation = 6.dp) {
                Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)) {
                    Text(
                        if (sg.kind == com.dot.trace.data.PlaceEntity.HOME) "최근 ${sg.days}일 밤을 보낸 곳이 있어요. '집'으로 등록할까요?"
                        else "최근 평일 ${sg.days}일 낮에 머문 곳이 있어요. '회사'로 등록할까요?",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Dot.Text,
                    )
                    rememberAddress(sg.lat, sg.lng)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Dot.Muted, maxLines = 1) }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        androidx.compose.material3.TextButton(onClick = { controller.focusAt(sg.lat, sg.lng) }) { Text("지도에서 보기", color = Dot.Muted) }
                        androidx.compose.material3.TextButton(onClick = { vm.dismissSuggestion() }) { Text("아니요", color = Dot.Muted) }
                        androidx.compose.material3.TextButton(onClick = { vm.acceptSuggestion() }) { Text("등록", color = Dot.Lime) }
                    }
                }
            }
        }
        pendingReport?.let { p ->
            Spacer(Modifier.height(10.dp))
            Surface(
                onClick = { vm.dismissPendingReport(); onOpenStats(p.key) },
                shape = RoundedCornerShape(18.dp),
                color = Dot.Lime,
                shadowElevation = 6.dp,
            ) {
                Row(Modifier.padding(start = 16.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.BarChart, null, tint = Dot.OnLime, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("${p.label} 이동 리포트가 준비됐어요", style = MaterialTheme.typography.labelLarge, color = Dot.OnLime, modifier = Modifier.weight(1f))
                    IconButton(onClick = { vm.dismissPendingReport() }) {
                        Icon(Icons.Rounded.Close, "닫기", tint = Dot.OnLime, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        }

        // 아래: 상태 카드
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(16.dp),
            horizontalAlignment = Alignment.End,
        ) {
            // 태그(캐리어·가방) 위치: 구글 내 기기 찾기(Find Hub) 앱 열기
            Surface(
                onClick = { openFindHub(context) },
                modifier = Modifier.size(48.dp),
                shape = RoundedCornerShape(16.dp),
                color = Dot.Surface.copy(alpha = panelAlpha),
                border = androidx.compose.foundation.BorderStroke(1.5.dp, Dot.Lime.copy(alpha = 0.55f)),
                shadowElevation = if (panelAlpha > 0.9f) 6.dp else 0.dp,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Sell, contentDescription = "태그 보기 (내 기기 찾기)", tint = Dot.Lime, modifier = Modifier.size(22.dp))
                }
            }
            Spacer(Modifier.height(10.dp))
            // 지금 주차 중이면 '내 차' 버튼
            currentParking?.let { cp ->
                MyCarButton(alpha = panelAlpha) {
                    vm.selectParking(cp.id)
                    selected = null; selectedStay = null; selectedTrip = null
                    if (date != LocalDate.now()) vm.selectDate(LocalDate.now())
                    controller.moveTo(cp.lat, cp.lng, 17.0)
                }
                Spacer(Modifier.height(10.dp))
            }
            // 확대·축소
            Surface(
                shape = RoundedCornerShape(24.dp),
                color = Dot.Surface.copy(alpha = panelAlpha),
                shadowElevation = if (panelAlpha > 0.9f) 6.dp else 0.dp,
                border = androidx.compose.foundation.BorderStroke(1.5.dp, Dot.Lime.copy(alpha = 0.55f)),
            ) {
                Column(Modifier.width(48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(
                        Modifier.size(48.dp).clickable { controller.zoomBy(1f) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Add, contentDescription = "확대", tint = Dot.Lime) }
                    Box(Modifier.width(24.dp).height(1.dp).background(Dot.Line))
                    Box(
                        Modifier.size(48.dp).clickable { controller.zoomBy(-1f) },
                        contentAlignment = Alignment.Center,
                    ) { Icon(Icons.Rounded.Remove, contentDescription = "축소", tint = Dot.Lime) }
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                // 위치를 잡으면 버튼 옆에 정확도를 잠깐 보여 준다
                meNote?.let { note ->
                    Surface(shape = RoundedCornerShape(50), color = Dot.Surface.copy(alpha = 0.94f), shadowElevation = 6.dp) {
                        Text(
                            note,
                            style = MaterialTheme.typography.labelLarge,
                            color = Dot.Text,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                }
                RoundIconButton(onClick = { locate(moveCamera = true) }, alpha = panelAlpha) {
                    if (locating) {
                        CircularProgressIndicator(Modifier.size(22.dp), color = Dot.Lime, strokeWidth = 2.5.dp)
                    } else {
                        Icon(Icons.Rounded.MyLocation, contentDescription = "현재 위치", tint = if (me != null) Dot.Lime else Dot.Text)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            if (selectedParking != null) ParkingCard(
                p = selectedParking,
                alpha = panelAlpha,
                onClose = { vm.selectParking(null) },
                onConfirmFloor = { vm.confirmFloor(selectedParking) },
                onEdit = { editParking = selectedParking },
                onPickFloor = { f -> vm.pickFloor(selectedParking, f) },
                onTakePhoto = { startPhoto(selectedParking) },
                onShowPhoto = { showParkingPhoto = selectedParking.photo },
            ) else StatusCard(
                status = status,
                pointCount = points.size,
                distanceKm = trip?.let { it.totalDistanceM / 1000.0 } ?: distanceKm,
                tripHeader = trip,
                onRenameTrip = { renamingTrip = true },
                selected = selected,
                onClearSelected = { selected = null },
                trips = moves,
                selectedTrip = selectedTrip,
                onSelectTrip = { t ->
                    selected = null
                    selectedTrip = if (selectedTrip == t) null else t
                    fit(if (selectedTrip == null) points else t.points)
                },
                onEditTrip = { editing = it },
                onShowPoints = { if (points.isNotEmpty()) showPoints = true },
                onShowTimeline = { showTimeline = true },
                selectedStay = selectedStay,
                onClearStay = { selectedStay = null },
                onEditStay = { editing = it },
                onStart = onStart,
                onStop = onStop,
                collapsed = cardCollapsed,
                onCollapsedChange = { cardCollapsed = it },
                selectedMode = selected?.let { modeOfPoint[it.id] },
                onPickMode = { p -> modePick = p to false },
                boarding = boarding,
                onBoard = { p -> modePick = p to true },
                onAlight = { p -> vm.alightAt(p); selected = null },
                alpha = panelAlpha,
            )
        }

        // 타임라인: 아래 카드가 화면 전체로 커지면서 열린다
        androidx.compose.animation.AnimatedVisibility(
            visible = showTimeline,
            enter = androidx.compose.animation.expandVertically(
                expandFrom = Alignment.Bottom,
                animationSpec = androidx.compose.animation.core.tween(320),
            ) + androidx.compose.animation.fadeIn(),
            exit = androidx.compose.animation.shrinkVertically(
                shrinkTowards = Alignment.Bottom,
                animationSpec = androidx.compose.animation.core.tween(260),
            ) + androidx.compose.animation.fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter).fillMaxSize(),
        ) {
            TimelinePanel(
                title = trip?.name ?: date.format(java.time.format.DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREA)),
                withDate = trip != null,
                segments = segments,
                onClose = { showTimeline = false },
                onPick = { seg ->
                    showTimeline = false
                    selected = null
                    if (seg.stay) {
                        selectedTrip = null
                        selectedStay = seg
                        controller.focusAt(seg.lat, seg.lng)
                    } else {
                        selectedStay = null
                        selectedTrip = seg
                        fit(seg.points)
                    }
                },
                onEdit = { editing = it },
                parkings = parkings,
                dayFrom = (trip?.range?.start ?: date).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
                dayTo = (trip?.range?.end ?: date).plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli(),
                onPickParking = { pk ->
                    showTimeline = false
                    vm.selectParking(pk.id)
                    selected = null; selectedStay = null; selectedTrip = null
                    controller.moveTo(pk.lat, pk.lng, 17.0)
                },
            )
        }
    }

    editing?.let { seg ->
        if (seg.stay) {
            StayEditDialog(seg, onDismiss = { editing = null }) { name, rememberIt ->
                vm.renameStay(seg, name, rememberIt)
                editing = null
                selectedStay = null
            }
        } else {
            MoveEditDialog(
                seg,
                onDismiss = { editing = null },
                onDeleteSpan = seg.spanId?.let { id -> { vm.deleteSpan(id); editing = null; selectedTrip = null } },
            ) { mode, learn ->
                vm.changeMode(seg, mode, learn)
                editing = null
                selectedTrip = null
            }
        }
    }

    if (renamingTrip && trip != null) {
        TripNameDialog(trip.name, onDismiss = { renamingTrip = false }) { n ->
            vm.renameTrip(trip.range, n)
            renamingTrip = false
        }
    }

    editParking?.let { pk ->
        FloorZoneDialog(pk, onDismiss = { editParking = null }) { floor, zone ->
            vm.saveFloorZone(pk, floor, zone)
            editParking = null
        }
    }
    showParkingPhoto?.let { name -> ParkingPhotoDialog(name) { showParkingPhoto = null } }

    modePick?.let { (p, board) ->
        val t = SimpleDateFormat("HH:mm", Locale.KOREA).format(Date(p.time))
        ModePickDialog(
            title = if (board) "$t 여기서 탑승" else "$t 이동 수단",
            body = if (board) "탄 수단을 고르고 '여기서 탑승'을 누르세요. 그다음 내린 곳의 점을 누르면 '여기서 하차'가 나와요. 그 사이가 이 수단으로 바뀌고, 경로를 기억해 다음부터 알아봐요."
            else "이 점의 이동 수단을 골라요. 앞뒤 5분 안에 같은 수단 구간이 있으면 하나로 이어 붙여요.",
            initial = if (board) TransportMode.Car else modeOfPoint[p.id],
            onDismiss = { modePick = null },
            confirmLabel = if (board) "여기서 탑승" else "바꾸기",
        ) { m ->
            if (board) {
                vm.boardAt(p, m)
                android.widget.Toast.makeText(context, "${m.label} 탑승을 기록했어요. 내린 곳의 점을 눌러 '여기서 하차'를 누르세요", android.widget.Toast.LENGTH_LONG).show()
            } else vm.setPointMode(p, m)
            modePick = null
            selected = null
        }
    }

    if (showPoints) {
        PointsSheet(
            points = points,
            modeOfPoint = modeOfPoint,
            places = places,
            onDismiss = { showPoints = false },
            onPick = { p ->
                showPoints = false
                selectedTrip = null
                selected = p
                controller.focus(p)
            },
        )
    }

    if (showPicker) {
        val todayUtc = remember { vm.today.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli() }
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
            selectableDates = object : SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) = utcTimeMillis <= todayUtc
            },
        )
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    pickerState.selectedDateMillis?.let {
                        vm.selectDate(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate())
                    }
                    showPicker = false
                }) { Text("보기") }
            },
            dismissButton = { TextButton(onClick = { showPicker = false }) { Text("취소") } },
        ) {
            DatePicker(state = pickerState, showModeToggle = false)
        }
    }
}

@Composable
private fun DatePill(
    date: LocalDate,
    isToday: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
    /** 여행으로 묶어 볼 때는 날짜 대신 '12/24 – 1/2' 같은 기간을 보여 준다 */
    tripLabel: String? = null,
) {
    val fmt = remember { DateTimeFormatter.ofPattern("M월 d일 (E)", Locale.KOREAN) }
    // 오늘이면 요일 대신 '오늘' 표시 → 버튼이 셋이라 좁아진 막대에서도 한 줄에 들어가게
    val todayFmt = remember { DateTimeFormatter.ofPattern("M월 d일", Locale.KOREAN) }
    Surface(
        modifier = modifier.height(48.dp),
        shape = RoundedCornerShape(50),
        color = Dot.Surface.copy(alpha = 0.94f),
        tonalElevation = 0.dp,
        shadowElevation = 6.dp,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPrev, modifier = Modifier.width(40.dp)) {
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, contentDescription = "전날", tint = Dot.Text)
            }
            Row(
                Modifier.weight(1f).clip(RoundedCornerShape(50)).clickable(onClick = onPick).padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    tripLabel ?: date.format(if (isToday) todayFmt else fmt),
                    style = MaterialTheme.typography.labelLarge,
                    color = Dot.Text,
                    maxLines = 1,
                    softWrap = false,
                )
                if (tripLabel != null || isToday) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        if (tripLabel != null) "여행" else "오늘",
                        style = MaterialTheme.typography.labelSmall,
                        color = Dot.OnLime,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.clip(RoundedCornerShape(50)).background(Dot.Lime).padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
            IconButton(onClick = onNext, enabled = !isToday, modifier = Modifier.width(40.dp)) {
                Icon(
                    Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                    contentDescription = "다음날",
                    tint = if (isToday) Dot.Faint else Dot.Text,
                )
            }
        }
    }
}

private fun hasLocationPermission(context: android.content.Context): Boolean =
    listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION).any {
        androidx.core.content.ContextCompat.checkSelfPermission(context, it) == android.content.pm.PackageManager.PERMISSION_GRANTED
    }

/** OS가 이미 알고 있는 최근 위치 (바로 응답) */
@android.annotation.SuppressLint("MissingPermission")
private fun lastKnownLocation(context: android.content.Context) =
    com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(context).lastLocation

/** 새로 잡는 정확한 위치. 10초 이내 위치가 있으면 그걸 쓰고, 없으면 최대 15초 동안 찾는다. */
@android.annotation.SuppressLint("MissingPermission")
private fun freshLocation(context: android.content.Context) =
    com.google.android.gms.location.LocationServices.getFusedLocationProviderClient(context).getCurrentLocation(
        com.google.android.gms.location.CurrentLocationRequest.Builder()
            .setPriority(com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY)
            .setMaxUpdateAgeMillis(10_000)
            .setDurationMillis(15_000)
            .build(),
        null,
    )

@Composable
private fun RoundIconButton(onClick: () -> Unit, alpha: Float = 0.94f, content: @Composable () -> Unit) {
    Surface(
        onClick = onClick,
        modifier = Modifier.size(48.dp),
        shape = CircleShape,
        color = Dot.Surface.copy(alpha = alpha),
        shadowElevation = if (alpha > 0.9f) 6.dp else 0.dp,
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

@Composable
private fun StatusCard(
    status: TrackerStatus,
    pointCount: Int,
    distanceKm: Double,
    selected: PointEntity?,
    onClearSelected: () -> Unit,
    trips: List<Segment>,
    selectedTrip: Segment?,
    onSelectTrip: (Segment) -> Unit,
    onEditTrip: (Segment) -> Unit = {},
    onShowPoints: () -> Unit,
    onShowTimeline: () -> Unit,
    selectedStay: Segment?,
    onClearStay: () -> Unit,
    onEditStay: (Segment) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    collapsed: Boolean = false,
    onCollapsedChange: (Boolean) -> Unit = {},
    selectedMode: TransportMode? = null,
    onPickMode: (PointEntity) -> Unit = {},
    boarding: MainViewModel.Boarding? = null,
    onBoard: (PointEntity) -> Unit = {},
    onAlight: (PointEntity) -> Unit = {},
    alpha: Float = 0.96f,
    tripHeader: com.dot.trace.trips.TripSummary? = null,
    onRenameTrip: () -> Unit = {},
) {
    val timeFmt = remember { SimpleDateFormat("HH:mm", Locale.KOREA) }
    val secFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.KOREA) }

    val last = status.lastFixAt?.let { " · 마지막 ${timeFmt.format(Date(it))}" } ?: ""
    val (dotColor, line) = when (status.phase) {
        Phase.Idle -> Dot.Faint to "기록 꺼짐"
        Phase.Moving -> Dot.Lime to (if (status.inCar) "내 차로 이동 중$last" else "기록 중$last")
        Phase.Still -> Dot.Muted to "머무는 중 · 위치 업데이트 쉬는 중$last"
        Phase.Walking -> Dot.Lime to "걷는 중 · 20초마다 기록$last"
        Phase.MovingFast -> Dot.Lime to when {
            status.inCar && status.nearParking -> "주차했던 곳 근처 · 3초마다 기록$last"
            status.inCar -> "내 차로 이동 중 · 10초마다 기록$last"
            else -> "이동 중 · 10초마다 기록$last"
        }
        Phase.Searching -> Dot.Amber to "위치 신호 찾는 중 · ${TrackingService.retryLabel(status.retryIntervalMs)}마다 시도$last"
        Phase.LocationOff -> Dot.Coral to "휴대폰 위치 설정을 켜 주세요"
    }

    val dragThreshold = with(LocalDensity.current) { 32.dp.toPx() }
    Surface(
        // 쓸어 내리면 작게, 쓸어 올리면 원래 크기로
        modifier = Modifier.fillMaxWidth().pointerInput(collapsed) {
            var total = 0f
            detectVerticalDragGestures(
                onDragStart = { total = 0f },
                onDragEnd = {
                    if (!collapsed && total > dragThreshold) onCollapsedChange(true)
                    else if (collapsed && total < -dragThreshold) onCollapsedChange(false)
                },
            ) { change, dy ->
                total += dy
                change.consume()
            }
        },
        shape = RoundedCornerShape(24.dp),
        color = Dot.Surface.copy(alpha = alpha),
        shadowElevation = if (alpha > 0.9f) 10.dp else 0.dp,
    ) {
        Column(Modifier.animateContentSize().padding(start = 20.dp, end = 20.dp, bottom = if (collapsed) 16.dp else 20.dp)) {
            // 손잡이: 누르면 접기·펼치기
            Box(
                Modifier.fillMaxWidth().clickable { onCollapsedChange(!collapsed) }.padding(top = 10.dp, bottom = 12.dp),
                contentAlignment = Alignment.Center,
            ) {
                // 연두 손잡이 (은은하게 빛나게)
                Box(
                    Modifier.width(56.dp).height(8.dp)
                        .shadow(8.dp, RoundedCornerShape(50), ambientColor = Dot.Lime, spotColor = Dot.Lime)
                        .clip(RoundedCornerShape(50)).background(Dot.Lime),
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(CircleShape).background(dotColor))
                Spacer(Modifier.width(10.dp))
                Text(
                    line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = Dot.Text,
                    modifier = Modifier.weight(1f),
                    maxLines = if (collapsed) 1 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
                if (collapsed) {
                    Spacer(Modifier.width(10.dp))
                    Text(
                        "%.1f km".format(Locale.US, distanceKm),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = Dot.Text,
                    )
                }
            }
            if (!collapsed) {
            Spacer(Modifier.height(14.dp))
            tripHeader?.let { th ->
                TripHeader(th, onRenameTrip)
                Spacer(Modifier.height(12.dp))
            }

            if (selectedStay != null && selected == null) {
                // 지도에서 머문 곳 원을 눌렀을 때
                val st = selectedStay
                val address = rememberAddress(st.lat, st.lng)
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Dot.Surface2)
                        .border(1.dp, Dot.Line, RoundedCornerShape(14.dp)).padding(start = 14.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(st.name ?: address ?: "머문 곳", style = MaterialTheme.typography.titleMedium, color = Dot.Text, fontWeight = FontWeight.SemiBold, maxLines = 1)
                        Text(
                            "${timeFmt.format(Date(st.start))}–${timeFmt.format(Date(st.end))} · ${durationText(st.durationMs)}" +
                                (if (st.name != null && address != null) "\n$address" else ""),
                            style = MaterialTheme.typography.bodySmall,
                            color = Dot.Muted,
                            maxLines = 2,
                        )
                    }
                    IconButton(onClick = { onEditStay(st) }) { Icon(Icons.Rounded.Edit, "이름 고치기", tint = Dot.Muted) }
                    IconButton(onClick = onClearStay) { Icon(Icons.Rounded.Close, contentDescription = "닫기", tint = Dot.Muted) }
                }
            } else if (selected != null) {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Dot.Surface2)
                        .border(1.dp, Dot.Line, RoundedCornerShape(14.dp)).padding(start = 14.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(secFmt.format(Date(selected.time)), style = MaterialTheme.typography.titleMedium, color = Dot.Text, fontWeight = FontWeight.SemiBold)
                        rememberAddress(selected.lat, selected.lng)?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = Dot.Text, maxLines = 2)
                        }
                        Text(
                            buildString {
                                append("%.5f, %.5f".format(Locale.US, selected.lat, selected.lng))
                                selected.accuracy?.let { append(" · ±${it.toInt()}m") }
                                selected.speed?.takeIf { it > 0.5f }?.let { append(" · ${(it * 3.6f).toInt()}km/h") }
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = Dot.Muted,
                        )
                    }
                    IconButton(onClick = onClearSelected) {
                        Icon(Icons.Rounded.Close, contentDescription = "닫기", tint = Dot.Muted)
                    }
                }
                Spacer(Modifier.height(10.dp))
                if (boarding != null && boarding.time != selected.time) {
                    // A에서 탔으면 B에서 내리기
                    Button(
                        onClick = { onAlight(selected) },
                        modifier = Modifier.fillMaxWidth().height(48.dp),
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = Dot.Lime, contentColor = Dot.OnLime),
                    ) {
                        Icon(ModeStyle.icon(boarding.mode), null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("여기서 하차 · ${boarding.mode.label}", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                    }
                } else {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        // A: 여기서 탑승 (수단 고르기, 기본 자가용)
                        Button(
                            onClick = { onBoard(selected) },
                            modifier = Modifier.weight(1f).height(44.dp),
                            shape = RoundedCornerShape(50),
                            colors = ButtonDefaults.buttonColors(containerColor = Dot.Lime, contentColor = Dot.OnLime),
                        ) { Text("여기서 탑승", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false) }
                        // 이 점만 수단 바꾸기
                        Surface(
                            onClick = { onPickMode(selected) },
                            shape = RoundedCornerShape(50),
                            color = Dot.Surface2,
                            modifier = Modifier.weight(1f).height(44.dp),
                        ) {
                            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
                                selectedMode?.let { Icon(ModeStyle.icon(it), null, tint = ModeStyle.color(it), modifier = Modifier.size(16.dp)) }
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    selectedMode?.let { "${it.label} · 바꾸기" } ?: "수단 바꾸기",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Dot.Text,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            } else {
                // 거리 | 지점 수 (구분선으로 나눈 두 칸)
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Column(Modifier.weight(1f)) {
                        Row(verticalAlignment = Alignment.Bottom) {
                            Text("%.1f".format(Locale.US, distanceKm), style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black, color = Dot.Text)
                            Text(" km", style = MaterialTheme.typography.titleSmall, color = Dot.Muted, modifier = Modifier.padding(bottom = 5.dp))
                        }
                        Text("이동 거리", style = MaterialTheme.typography.bodySmall, color = Dot.Muted)
                    }
                    Box(Modifier.padding(horizontal = 16.dp, vertical = 4.dp).width(1.dp).fillMaxHeight().background(Dot.Line))
                    // 지점 수를 누르면 어디였는지 목록으로
                    Column(
                        Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(enabled = pointCount > 0, onClick = onShowPoints),
                    ) {
                        Text("$pointCount", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Black, color = Dot.Text)
                        Text(if (pointCount > 0) "기록 지점 ›" else "기록 지점", style = MaterialTheme.typography.bodySmall, color = Dot.Muted)
                    }
                }
            }
            if (trips.isNotEmpty() && selected == null && selectedStay == null) {
                Spacer(Modifier.height(14.dp))
                TripStrip(trips, selectedTrip, onSelectTrip)
                // 고른 이동: 바로 수단 바꾸기
                selectedTrip?.let { t ->
                    Spacer(Modifier.height(10.dp))
                    Surface(
                        onClick = { onEditTrip(t) },
                        shape = RoundedCornerShape(50),
                        color = Dot.Surface2,
                        border = androidx.compose.foundation.BorderStroke(1.dp, Dot.Lime.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                    ) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(ModeStyle.icon(t.mode), null, tint = ModeStyle.color(t.mode), modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    "${t.mode.label} · ${"%.1f".format(Locale.US, t.distanceM / 1000)}km · 평균 ${avgSpeedText(t)}",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = Dot.Text,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    "${timeFmt.format(Date(t.start))}–${timeFmt.format(Date(t.end))}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Dot.Muted,
                                    maxLines = 1,
                                )
                            }
                            Text("수단 바꾸기", style = MaterialTheme.typography.labelLarge, color = Dot.Lime)
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))

            // [타임라인] [기록 정지/시작] 반반 버튼
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val canTimeline = pointCount > 0
                Button(
                    onClick = onShowTimeline,
                    enabled = canTimeline,
                    modifier = Modifier.weight(1f).height(52.dp),
                    shape = RoundedCornerShape(50),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Dot.Surface2, contentColor = Dot.Text,
                        disabledContainerColor = Dot.Surface2, disabledContentColor = Dot.Faint,
                    ),
                ) {
                    Icon(Icons.Rounded.Timeline, null, tint = if (canTimeline) Dot.Lime else Dot.Faint, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("타임라인", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false)
                }
                if (status.running) {
                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.weight(1f).height(52.dp),
                        shape = RoundedCornerShape(50),
                        border = androidx.compose.foundation.BorderStroke(1.dp, Dot.Coral),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = Dot.Coral),
                    ) { Text("기록 정지", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false) }
                } else {
                    Button(
                        onClick = onStart,
                        modifier = Modifier.weight(1f).height(52.dp),
                        shape = RoundedCornerShape(50),
                        colors = ButtonDefaults.buttonColors(containerColor = Dot.Lime, contentColor = Dot.OnLime),
                    ) { Text("기록 시작", style = MaterialTheme.typography.labelLarge, maxLines = 1, softWrap = false) }
                }
            }
            }
        }
    }
}

/** 하루 ↔ 여행 전환 */
@Composable
private fun TripToggle(tripView: Boolean, onChange: (Boolean) -> Unit) {
    Surface(shape = RoundedCornerShape(50), color = Dot.Surface.copy(alpha = 0.94f), shadowElevation = 6.dp) {
        Row(Modifier.padding(3.dp)) {
            listOf(false to "하루", true to "여행").forEach { (on, label) ->
                val sel = tripView == on
                Text(
                    label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (sel) Dot.OnLime else Dot.Muted,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.clip(RoundedCornerShape(50))
                        .background(if (sel) Dot.Lime else Color.Transparent)
                        .clickable { onChange(on) }
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }
        }
    }
}

private fun kmText(m: Double): String {
    val km = m / 1000.0
    return if (km >= 100) "%,.0f km".format(Locale.US, km) else "%.1f km".format(Locale.US, km)
}

/** 여행 이름·기간과 수단별 거리. 날짜를 넘긴 이동은 한 번만 더한 값이다 */
@Composable
private fun TripHeader(t: com.dot.trace.trips.TripSummary, onRename: () -> Unit) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                t.name, style = MaterialTheme.typography.titleMedium, color = Dot.Text,
                fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(8.dp))
            Text("${t.range.days}일", style = MaterialTheme.typography.bodySmall, color = Dot.Muted)
            Spacer(Modifier.weight(1f))
            Text(
                "이름 고치기", style = MaterialTheme.typography.labelLarge, color = Dot.Lime,
                modifier = Modifier.clip(RoundedCornerShape(50)).clickable(onClick = onRename).padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Spacer(Modifier.height(6.dp))
        t.modes.forEach { m ->
            Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(ModeStyle.color(m.mode)))
                Spacer(Modifier.width(10.dp))
                Text(m.mode.label, style = MaterialTheme.typography.bodyMedium, color = Dot.Text, modifier = Modifier.weight(1f))
                Text(kmText(m.distanceM), style = MaterialTheme.typography.bodyMedium, color = Dot.Muted)
            }
        }
        Text(
            "날짜를 넘긴 이동은 한 번만 더해요" + if (t.gaps > 0) " · 기록이 끊긴 구간 ${t.gaps}곳은 직선으로 이어 거리에 넣어요" else "",
            style = MaterialTheme.typography.bodySmall, color = Dot.Faint,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

/** 한 이동 구간의 평균 속도: 거리 ÷ 이동한 시간 (예: 12km/h, 4.3km/h) */
private fun avgSpeedText(t: Segment): String {
    val hours = (t.end - t.start) / 3_600_000.0
    if (hours <= 0) return "-"
    val kmh = t.distanceM / 1000.0 / hours
    return if (kmh >= 10) "${kmh.roundToInt()}km/h" else "${"%.1f".format(Locale.US, kmh)}km/h"
}

/** 하루의 이동을 시간순 칩으로: 아이콘 · 수단 · 시각 · 거리. 탭하면 그 구간만 강조 */
@Composable
private fun TripStrip(trips: List<Segment>, selected: Segment?, onSelect: (Segment) -> Unit) {
    val fmt = remember { SimpleDateFormat("HH:mm", Locale.KOREA) }
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(trips, key = { it.start }) { t ->
            val on = selected == t
            val c = ModeStyle.color(t.mode)
            Surface(
                onClick = { onSelect(t) },
                shape = RoundedCornerShape(16.dp),
                color = if (on) Dot.Surface2 else Dot.Ink.copy(alpha = 0.5f),
                border = androidx.compose.foundation.BorderStroke(1.dp, if (on) c else Dot.Line),
            ) {
                Row(Modifier.padding(start = 10.dp, end = 12.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(30.dp).clip(CircleShape).background(c.copy(alpha = 0.18f)), contentAlignment = Alignment.Center) {
                        Icon(ModeStyle.icon(t.mode), contentDescription = null, tint = c, modifier = Modifier.size(18.dp))
                    }
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            "${t.mode.label} · ${"%.1f".format(Locale.US, t.distanceM / 1000)}km",
                            style = MaterialTheme.typography.labelLarge,
                            color = Dot.Text,
                        )
                        Text(
                            "${fmt.format(Date(t.start))}–${fmt.format(Date(t.end))}",
                            style = MaterialTheme.typography.labelSmall,
                            color = Dot.Muted,
                        )
                    }
                }
            }
        }
    }
}

private fun thinOut(points: List<PointEntity>, minDistanceM: Float): List<PointEntity> {
    val out = ArrayList<PointEntity>()
    val d = FloatArray(1)
    for (p in points) {
        val prev = out.lastOrNull()
        if (prev == null) {
            out += p
            continue
        }
        Location.distanceBetween(prev.lat, prev.lng, p.lat, p.lng, d)
        if (d[0] >= minDistanceM) out += p
    }
    return out
}

/** 하루 이동 거리. GPS 오차로 제자리에서 흔들린 거리는 빼기 위해, 오차보다 큰 이동만 더한다. */
private fun distanceKm(points: List<PointEntity>): Double {
    var total = 0.0
    var anchor: PointEntity? = null
    val d = FloatArray(1)
    for (p in points) {
        val a = anchor
        if (a == null) {
            anchor = p
            continue
        }
        Location.distanceBetween(a.lat, a.lng, p.lat, p.lng, d)
        val noise = maxOf(a.accuracy ?: 20f, p.accuracy ?: 20f, 15f)
        if (d[0] > noise) {
            total += d[0]
            anchor = p
        }
    }
    return total / 1000.0
}

/** 구글 내 기기 찾기(Find Hub) 앱을 연다. 앱이 없으면 웹 페이지로 */
private fun openFindHub(context: android.content.Context) {
    val app = context.packageManager.getLaunchIntentForPackage("com.google.android.apps.adm")
    val ok = app != null && runCatching { context.startActivity(app.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    if (!ok) runCatching {
        context.startActivity(
            android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://www.google.com/android/find"))
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}
