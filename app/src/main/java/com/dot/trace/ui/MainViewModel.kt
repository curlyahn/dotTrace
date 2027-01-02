package com.dot.trace.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.dot.trace.TraceApp
import com.dot.trace.data.PlaceEntity
import com.dot.trace.data.PointEntity
import com.dot.trace.data.Settings
import com.dot.trace.export.GoogleTimelineImporter
import com.dot.trace.export.GpxExporter
import com.dot.trace.tracking.Tracker
import com.dot.trace.tracking.TrackerStatus
import com.dot.trace.stats.Period
import com.dot.trace.stats.Report
import com.dot.trace.stats.ReportBuilder
import com.dot.trace.trips.Segment
import com.dot.trace.trips.TripClassifier
import com.dot.trace.trips.Corrections
import com.dot.trace.trips.DayAnalyzer
import com.dot.trace.trips.DayStore
import com.dot.trace.trips.PlaceSuggester
import com.dot.trace.trips.PlaceSuggestion
import com.dot.trace.trips.TransportMode
import com.dot.trace.data.ModeRuleEntity
import com.dot.trace.data.OverrideEntity
import com.dot.trace.data.PoiNameEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId

data class DayPoints(val date: LocalDate?, val points: List<PointEntity>)

/** frozen: 지난 날짜의 고정본(자동 판단 기준이 바뀌어도 그대로) — 사용자 수정만 덧씌운다 */
data class DayTrips(val date: LocalDate?, val segments: List<Segment>, val frozen: Boolean = false)

/** 구글 타임라인 가져오기 진행 상황 */
data class ImportUi(
    val running: Boolean,
    val phase: String = "",
    val read: Int = 0,
    val added: Int = 0,
    val skipped: Int = 0,
    val error: String? = null,
    val from: Long? = null,
    val to: Long? = null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as TraceApp
    private val dao = app.db.points()
    private val zone: ZoneId = ZoneId.systemDefault()

    val today: LocalDate get() = LocalDate.now(zone)

    private val _date = MutableStateFlow(LocalDate.now(zone))
    val date: StateFlow<LocalDate> = _date

    /** 선택한 날짜의 기록 (자정~자정, 휴대폰 시간대 기준). 어느 날짜의 목록인지 함께 담는다. */
    val day: StateFlow<DayPoints> = _date
        .flatMapLatest { d -> dao.observeBetween(startOf(d), startOf(d.plusDays(1))).map { DayPoints(d, com.dot.trace.trips.PathCleaner.cleanFor(d, it)) } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DayPoints(null, emptyList()))

    private val analysis = app.db.analysis()

    /** 선택한 날짜를 머무름·이동 구간으로 나누고 이동 수단을 추정한 결과 (수정 전) */
    private val rawTrips: kotlinx.coroutines.flow.Flow<DayTrips> = day
        .map { d ->
            val dt = d.date
            // 지난 날짜는 처음 볼 때 고정한 판단을 그대로 쓴다 (기준이 바뀌어도 지난 기록은 안 바뀜)
            if (dt != null && dt.isBefore(LocalDate.now(zone)) && d.points.isNotEmpty())
                DayTrips(dt, DayStore(app.db).autoSegments(dt, d.points), frozen = true)
            else DayTrips(dt, TripClassifier.classify(d.points))
        }
        .flowOn(Dispatchers.Default)

    /** 사용자 수정·학습 규칙·장소 이름 */
    private val corrections: kotlinx.coroutines.flow.Flow<Corrections> = kotlinx.coroutines.flow.combine(
        analysis.observeOverrides(), analysis.observeRules(), app.db.places().observeAll(), analysis.observePoi(), analysis.observeSpans(),
    ) { o, r, p, poi, sp -> Corrections(o, r, p, poi, sp) }

    // ── 지도에서 점의 이동 수단 지정 ──

    /**
     * 이 점을 고른 수단으로 표시한다.
     * 앞뒤 5분 안에 같은 수단 구간이 있으면 그 구간까지 이어서 하나로 합친다
     * (예: 버스–걷기(신호 대기)–버스로 끊긴 가운데 점을 버스로 고르면 버스 하나로).
     */
    fun setPointMode(p: PointEntity, mode: TransportMode) = viewModelScope.launch {
        val pts = day.value.points
        val segs = trips.value.segments
        val t = p.time
        val i = pts.indexOfFirst { it.id == p.id }
        // 이 점만: 앞뒤 점과의 가운데까지
        var start = pts.getOrNull(i - 1)?.let { (it.time + t) / 2 } ?: (t - 30_000L)
        var end = pts.getOrNull(i + 1)?.let { (t + it.time) / 2 } ?: (t + 30_000L)
        val near = MERGE_GAP_MS
        segs.lastOrNull { !it.stay && it.mode == mode && it.start < t && t - it.end <= near }?.let { start = minOf(start, it.start) }
        segs.firstOrNull { !it.stay && it.mode == mode && it.end > t && it.start - t <= near }?.let { end = maxOf(end, it.end) }
        insertSpanMerging(com.dot.trace.data.ModeSpanEntity(start = start, end = end, mode = mode.name))
    }

    /** 같은 수단 지정과 겹치거나 맞닿으면 하나로 합치고, 다른 수단 지정과 겹친 부분은 잘라 낸다 */
    private suspend fun insertSpanMerging(span: com.dot.trace.data.ModeSpanEntity, mergeGapMs: Long = MERGE_GAP_MS) {
        var start = span.start
        var end = span.end
        val touching = analysis.spansBetween(start - mergeGapMs, end + mergeGapMs)
        for (o in touching.filter { it.mode == span.mode }) {
            start = minOf(start, o.start); end = maxOf(end, o.end)
            analysis.deleteSpan(o.id)
        }
        for (o in analysis.spansBetween(start, end)) {
            analysis.deleteSpan(o.id)
            if (o.start < start) analysis.insertSpan(o.copy(id = 0, end = start))
            if (o.end > end) analysis.insertSpan(o.copy(id = 0, start = end))
        }
        analysis.insertSpan(span.copy(id = 0, start = start, end = end))
    }

    fun deleteSpan(id: Long) = viewModelScope.launch {
        analysis.deleteSpan(id)
    }

    /** 겹치는 예전 지정은 지우고 새로 넣는다 */
    private suspend fun insertSpanReplacing(span: com.dot.trace.data.ModeSpanEntity): Long {
        analysis.spansBetween(span.start, span.end).forEach { analysis.deleteSpan(it.id) }
        return analysis.insertSpan(span)
    }

    /** 화면에 보여 줄 하루 정리: 분석 결과 + 사용자 수정 + 이름 */
    val trips: StateFlow<DayTrips> = kotlinx.coroutines.flow.combine(rawTrips, corrections) { t, c ->
        DayTrips(t.date, if (t.frozen) DayAnalyzer.applyUser(t.segments, c) else DayAnalyzer.apply(t.segments, c), t.frozen)
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DayTrips(null, emptyList()))

    // ── 타임라인에서 고치기 ──

    /** 머문 곳 이름 고치기. remember면 다음에도 이 근처에 이 이름을 붙인다 */
    fun renameStay(seg: Segment, name: String, remember: Boolean) = viewModelScope.launch {
        val n = name.trim()
        analysis.deleteOverridesBetween(seg.start + 1, seg.end - 1)
        if (n.isNotEmpty()) analysis.insertOverride(OverrideEntity(start = seg.start, end = seg.end, name = n))
        if (remember && n.isNotEmpty()) {
            app.db.places().upsert(PlaceEntity(kind = PlaceEntity.LABEL, name = n, lat = seg.lat, lng = seg.lng, radius = 100f))
        }
    }

    /** 이동 수단 고치기. learn이면 같은 출발·도착 이동은 다음에도 이 수단으로 */
    fun changeMode(seg: Segment, mode: TransportMode, learn: Boolean) = viewModelScope.launch {
        val spanId = seg.spanId
        if (spanId != null) {
            // 탑승~하차로 정한 구간이면 그 지정의 수단을 바꾼다
            analysis.spansBetween(seg.start, seg.end).firstOrNull { it.id == spanId }?.let { analysis.updateSpan(it.copy(mode = mode.name)) }
        } else {
            analysis.deleteOverridesBetween(seg.start + 1, seg.end - 1)
            analysis.insertOverride(OverrideEntity(start = seg.start, end = seg.end, mode = mode.name))
        }
        if (learn && seg.points.size >= 2) learnRoute(seg.points, mode)
    }

    /**
     * 이 경로를 이 수단으로 기억한다 (경로 모양 + 출발·도착).
     * 같은 길(버스 노선 등)이면 다음에 타고 내린 곳이 달라도 알아본다.
     * 같은 경로를 예전에 다른 수단으로 기억했으면 새것으로 바꾼다.
     */
    private suspend fun learnRoute(points: List<PointEntity>, mode: TransportMode, replaceOthers: Boolean = true) {
        if (points.size < 2) return
        val rm = com.dot.trace.trips.RouteMatcher
        val simple = rm.simplify(points).takeIf { it.size >= 2 } ?: return
        val a = points.first(); val b = points.last()
        var known = false
        for (old in analysis.rules()) {
            val oldPath = rm.decode(old.path)
            val samePath = oldPath.size >= 2 &&
                rm.overlap(simple, oldPath) >= rm.MIN_OVERLAP && rm.overlap(oldPath, simple) >= rm.MIN_OVERLAP
            val sameEnds = com.dot.trace.data.Geo.distance(a.lat, a.lng, old.startLat, old.startLng) <= DayAnalyzer.RULE_RADIUS_M &&
                com.dot.trace.data.Geo.distance(b.lat, b.lng, old.endLat, old.endLng) <= DayAnalyzer.RULE_RADIUS_M
            if (old.mode == mode.name) {
                // 같은 수단으로 이미 알고 있는 같은 경로면 다시 넣지 않는다. 조금 다른 경로는 함께 쌓아 둔다
                if (samePath) known = true
            } else if (replaceOthers && (samePath || sameEnds)) {
                // 같은 경로를 다른 수단으로 기억하고 있었으면 방금 고친 것으로 바꾼다
                analysis.deleteRule(old.id)
            }
        }
        if (known) return
        analysis.insertRule(
            ModeRuleEntity(startLat = a.lat, startLng = a.lng, endLat = b.lat, endLng = b.lng, mode = mode.name, path = rm.encode(simple))
        )
    }

    /**
     * 예전에 고친 이동(구간 수단 고치기, 탑승~하차·점 지정)을 모두 경로 학습에 넣는다 (한 번만).
     * '다음에도'를 켜지 않고 고쳤거나 점으로 고친 것도 배우게 된다. 지난 기록 자체는 바꾸지 않는다.
     */
    private suspend fun relearnFromPastCorrections() = withContext(Dispatchers.IO) {
        if (app.prefs.flag("relearn_v1")) return@withContext
        data class Fix(val start: Long, val end: Long, val mode: TransportMode)
        val fixes = analysis.overridesBetween(0L, Long.MAX_VALUE).mapNotNull { o ->
            o.mode?.let { runCatching { TransportMode.valueOf(it) }.getOrNull() }?.let { Fix(o.start, o.end, it) }
        } + analysis.spansBetween(0L, Long.MAX_VALUE).mapNotNull { sp ->
            runCatching { TransportMode.valueOf(sp.mode) }.getOrNull()?.let { Fix(sp.start, sp.end, it) }
        }
        for (f in fixes.sortedBy { it.start }) {
            if (f.mode == TransportMode.Walk || f.mode == TransportMode.Unknown) continue
            val pts = com.dot.trace.trips.PathCleaner.clean(dao.between(f.start, f.end))
            if (pts.size < 3) continue
            val dist = pts.zipWithNext { p, q -> com.dot.trace.data.Geo.distance(p.lat, p.lng, q.lat, q.lng).toDouble() }.sum()
            if (dist < com.dot.trace.trips.RouteMatcher.MIN_LENGTH_M) continue
            learnRoute(pts, f.mode, replaceOthers = false)
        }
        app.prefs.setFlag("relearn_v1")
    }

    /**
     * 비행 뒤 엉뚱한 대륙(예: 페루)에 찍힌 점을 숨긴다. 2026-12-24~25 기록에 한 번만.
     * 사용자가 요청한 이 기록의 수정이며, 다른 날짜의 기록은 건드리지 않는다.
     */
    private suspend fun hideFarJumpsOnce() = withContext(Dispatchers.IO) {
        if (app.prefs.flag("far_jump_1224")) return@withContext
        val from = startOf(LocalDate.of(2026, 12, 23))
        val to = startOf(LocalDate.of(2026, 12, 27))
        val pts = dao.between(from, to).filter { it.source == PointEntity.SOURCE_DOTTRACE }
        val bad = com.dot.trace.trips.PathCleaner.farOutlierTimes(pts)
        if (bad.isNotEmpty()) dao.hide(bad.map { com.dot.trace.data.HiddenPointEntity(it) })
        app.prefs.setFlag("far_jump_1224")
    }

    init {
        viewModelScope.launch { runCatching { relearnFromPastCorrections() } }
        viewModelScope.launch { runCatching { hideFarJumpsOnce() } }
    }

    // ── 지도에서 탑승(A) → 하차(B) ──

    /** 'A에서 탑승'을 누른 상태: 그때 시각·수단·위치 */
    data class Boarding(val time: Long, val mode: TransportMode, val lat: Double, val lng: Double)

    private val _boarding = MutableStateFlow<Boarding?>(null)
    val boarding: StateFlow<Boarding?> = _boarding

    fun boardAt(p: PointEntity, mode: TransportMode) { _boarding.value = Boarding(p.time, mode, p.lat, p.lng) }

    fun cancelBoarding() { _boarding.value = null }

    /** B에서 하차: A~B를 탑승 때 고른 수단으로 바꾸고, 그 경로를 학습한다 */
    fun alightAt(p: PointEntity) = viewModelScope.launch {
        val b = _boarding.value ?: return@launch
        _boarding.value = null
        val from = minOf(b.time, p.time)
        val to = maxOf(b.time, p.time)
        if (to - from < 30_000L) return@launch
        insertSpanMerging(com.dot.trace.data.ModeSpanEntity(start = from, end = to + 1, mode = b.mode.name), mergeGapMs = 60_000L)
        // 탄 곳~내린 곳 경로를 기억 → 같은 노선이면 다음부터 자동으로 이 수단
        learnRoute(day.value.points.filter { it.time in from..to }, b.mode)
    }

    val rules: StateFlow<List<ModeRuleEntity>> = analysis.observeRules()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun deleteRule(id: Long) = viewModelScope.launch { analysis.deleteRule(id) }

    // ── 집·회사 자동 제안 ──

    private val _suggestion = MutableStateFlow<PlaceSuggestion?>(null)
    val suggestion: StateFlow<PlaceSuggestion?> = _suggestion

    fun checkSuggestions() = viewModelScope.launch(Dispatchers.Default) {
        val places = app.db.places().all()
        val dismissed = app.prefs.suggestDismissed()
        val store = DayStore(app.db)
        val days = (1L..21L).map { today.minusDays(it) }
        val segs = days.associateWith { store.segments(it) }
        _suggestion.value = PlaceSuggester.suggest(segs, places, dismissed, zone)
    }

    fun acceptSuggestion() = viewModelScope.launch {
        val s = _suggestion.value ?: return@launch
        app.db.places().upsert(PlaceEntity(kind = s.kind, name = if (s.kind == PlaceEntity.HOME) "집" else "회사", lat = s.lat, lng = s.lng))
        _suggestion.value = null
    }

    fun dismissSuggestion() = viewModelScope.launch {
        val s = _suggestion.value ?: return@launch
        app.prefs.addSuggestDismissed(s.key)
        _suggestion.value = null
    }

    /** 내 장소 (집·회사·자주 가는 곳) */
    // ── 내 차 주차 ──

    val parkings: StateFlow<List<com.dot.trace.data.ParkingEntity>> = analysis.observeParkings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _selectedParkingId = MutableStateFlow<Long?>(null)
    val selectedParkingId: StateFlow<Long?> = _selectedParkingId

    fun selectParking(id: Long?) { _selectedParkingId.value = id }

    private var autoShownParking = -1L

    /**
     * 방금(3분 안) 주차했고 아직 층을 확인하지 않았으면 주차 카드를 자동으로 띄우고,
     * 주차 자리에서 와이파이를 새로 검색해 저장한다.
     */
    fun checkRecentParking() = viewModelScope.launch {
        val p = analysis.openParking() ?: return@launch
        if (p.id == autoShownParking || System.currentTimeMillis() - p.parkedAt > 3 * 60_000L) return@launch
        autoShownParking = p.id
        if (p.floor == null) _selectedParkingId.value = p.id
        com.dot.trace.parking.ParkingRepo.refreshWifi(app, app.db, p.id)
    }

    init {
        // 앱이 먼저 열리고 주차 기록이 몇 초 뒤 만들어지는 경우
        viewModelScope.launch { parkings.collect { if (it.any { p -> p.leftAt == null }) checkRecentParking() } }
    }

    /** 층 버튼을 눌러 확인: 저장하고 이 건물 값으로 학습 */
    fun pickFloor(p: com.dot.trace.data.ParkingEntity, floor: Int) = viewModelScope.launch {
        com.dot.trace.parking.ParkingRepo.setFloor(app.db, p.id, floor)
        com.dot.trace.parking.ParkingRepo.cancelNotification(app)
    }

    /** 추정한 층이 맞다: 확인으로 저장하고 이 건물 값으로 학습 */
    fun confirmFloor(p: com.dot.trace.data.ParkingEntity) = viewModelScope.launch {
        p.floorEst?.let { com.dot.trace.parking.ParkingRepo.setFloor(app.db, p.id, it) }
        com.dot.trace.parking.ParkingRepo.cancelNotification(app)
    }

    /** 층·구역 고치기 (층은 학습에 쓰인다) */
    fun saveFloorZone(p: com.dot.trace.data.ParkingEntity, floor: Int?, zone: String) = viewModelScope.launch {
        if (floor != null && floor != p.floor) com.dot.trace.parking.ParkingRepo.setFloor(app.db, p.id, floor)
        analysis.parking(p.id)?.let { analysis.updateParking(it.copy(zone = zone.ifBlank { null })) }
        com.dot.trace.parking.ParkingRepo.cancelNotification(app)
    }

    fun setParkingPhoto(id: Long, name: String) = viewModelScope.launch {
        analysis.parking(id)?.let { old ->
            old.photo?.takeIf { it != name }?.let { java.io.File(parkingPhotoDir(app), it).delete() }
            analysis.updateParking(old.copy(photo = name))
        }
    }

    init {
        // 반 층 주차장 건물 목록 (층 이름 표시용)
        viewModelScope.launch {
            app.db.places().observeAll().collect { list -> com.dot.trace.parking.FloorEstimator.splitPlaces = list.filter { it.splitLevels } }
        }
    }

    val places: StateFlow<List<PlaceEntity>> = app.db.places().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** 월간·연간 리포트 만들기 */
    suspend fun report(period: Period): Report =
        ReportBuilder.build(app, app.db, period)

    fun markReportSeen(key: String) = viewModelScope.launch { app.prefs.setReportSeen(key) }

    /** 지난달 리포트가 준비됐는데 아직 안 봤다면 그 기간 (매월 1~7일에만) */
    private val _pendingReport = MutableStateFlow<Period?>(null)
    val pendingReport: StateFlow<Period?> = _pendingReport

    fun checkPendingReport() = viewModelScope.launch {
        val now = LocalDate.now(zone)
        if (now.dayOfMonth > 7) { _pendingReport.value = null; return@launch }
        // 1월 초에는 지난해 리포트를, 그 밖에는 지난달 리포트를
        val p: Period = if (now.monthValue == 1) Period.Year(now.year - 1) else Period.Month(YearMonth.from(now).minusMonths(1))
        val seen = app.prefs.reportSeen()
        val has = dao.countBetween(startOf(p.start), startOf(p.endExclusive)) > 0
        _pendingReport.value = if (has && seen != p.key) p else null
    }

    fun dismissPendingReport() {
        _pendingReport.value?.let { markReportSeen(it.key) }
        _pendingReport.value = null
    }

    // ── 구글 타임라인 가져오기 ──

    private val _import = MutableStateFlow<ImportUi?>(null)
    val import: StateFlow<ImportUi?> = _import

    val googleCount: StateFlow<Int> = dao.observeCountBySource(PointEntity.SOURCE_GOOGLE)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    private var importJob: kotlinx.coroutines.Job? = null

    fun importGoogle(uri: Uri) {
        if (importJob?.isActive == true) return
        _import.value = ImportUi(running = true, phase = "시작하는 중")
        importJob = viewModelScope.launch {
            try {
                val res = GoogleTimelineImporter(app, dao) { p ->
                    _import.value = ImportUi(true, p.phase, p.read, p.added, p.skipped)
                }.run(uri)
                _import.value = ImportUi(false, "완료", 0, res.added, res.skipped, null, res.from, res.to)
            } catch (e: kotlinx.coroutines.CancellationException) {
                _import.value = _import.value?.copy(running = false, phase = "멈춤")
                throw e
            } catch (e: Throwable) {
                _import.value = (_import.value ?: ImportUi(false)).copy(running = false, error = e.message ?: "파일을 읽지 못했어요")
            }
        }
    }

    fun cancelImport() { importJob?.cancel() }

    fun dismissImport() { if (_import.value?.running != true) _import.value = null }

    suspend fun deleteGoogle(): Int = dao.deleteBySource(PointEntity.SOURCE_GOOGLE)

    suspend fun place(id: Long): PlaceEntity? = app.db.places().get(id)

    suspend fun placeByKind(kind: String): PlaceEntity? = app.db.places().byKind(kind)

    fun savePlace(place: PlaceEntity) = viewModelScope.launch { app.db.places().upsert(place) }

    fun deletePlace(id: Long) = viewModelScope.launch { app.db.places().delete(id) }

    val latest: StateFlow<PointEntity?> = dao.observeLatest()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val totalCount: StateFlow<Int> = dao.observeCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)

    val settings: StateFlow<Settings> = app.prefs.settings
        .stateIn(viewModelScope, SharingStarted.Eagerly, Settings())

    val status: StateFlow<TrackerStatus> = Tracker.status

    // ── 여행 묶어 보기 ──

    private val _tripView = MutableStateFlow(false)
    /** '여행'으로 묶어 보는 중인지 (여행 기간 안의 날짜일 때만 실제로 적용된다) */
    val tripView: StateFlow<Boolean> = _tripView
    fun setTripView(on: Boolean) { _tripView.value = on }

    private val nameTick = MutableStateFlow(0)

    /** 선택한 날짜가 속한 여행 기간 (집을 등록했고, 집에서 멀리 간 날이 이어질 때). 아니면 null */
    val tripRange: StateFlow<com.dot.trace.trips.TripRange?> = kotlinx.coroutines.flow.combine(_date, app.db.places().observeAll()) { d, ps -> d to ps.firstOrNull { it.kind == PlaceEntity.HOME } }
        .mapLatest { (d, home) ->
            if (home == null) null
            else runCatching { com.dot.trace.trips.TripBuilder.rangeAround(app.db, zone, d, today, home) }.getOrNull()
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** 여행으로 묶어 본 결과 (여행 보기를 켰을 때만) */
    val tripSummary: StateFlow<com.dot.trace.trips.TripSummary?> = kotlinx.coroutines.flow.combine(tripRange, _tripView, nameTick) { r, on, _ -> r.takeIf { on } }
        .mapLatest { r ->
            if (r == null) null
            else runCatching {
                val name = app.prefs.tripName(r.key)
                    ?: "${r.start.monthValue}/${r.start.dayOfMonth} – ${r.end.monthValue}/${r.end.dayOfMonth} 여행"
                com.dot.trace.trips.TripBuilder.summarize(app.db, zone, r, name)
            }.getOrNull()
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun renameTrip(range: com.dot.trace.trips.TripRange, name: String) = viewModelScope.launch {
        app.prefs.setTripName(range.key, name)
        nameTick.value++
    }

    fun selectDate(d: LocalDate) {
        _date.value = if (d.isAfter(today)) today else d
    }

    /**
     * 전날·다음날로 이동. 그날 기록이 없으면 기록이 있는 가장 가까운 날로 건너뛴다
     * (가져온 구글 기록처럼 듬성듬성한 과거 기록을 하루씩 넘기지 않아도 되게).
     */
    fun shiftDate(days: Long) = viewModelScope.launch {
        val cur = _date.value
        val target = cur.plusDays(days)
        if (dao.countBetween(startOf(target), startOf(target.plusDays(1))) > 0) {
            selectDate(target)
            return@launch
        }
        val jump = if (days < 0) dao.lastBefore(startOf(cur)) else dao.firstFrom(startOf(cur.plusDays(1)))
        selectDate(jump?.let { java.time.Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } ?: target)
    }

    fun selectDateOf(epochMs: Long) = selectDate(java.time.Instant.ofEpochMilli(epochMs).atZone(zone).toLocalDate())

    fun setInterval(seconds: Int) = viewModelScope.launch { app.prefs.setIntervalSeconds(seconds) }

    fun setMapStyle(style: String) = viewModelScope.launch { app.prefs.setMapStyle(style) }

    fun setCarDevices(list: List<com.dot.trace.tracking.BtDevice>) = viewModelScope.launch { app.prefs.setCarDevices(list) }

    fun setPanelAlpha(a: Float) = viewModelScope.launch { app.prefs.setPanelAlpha(a) }

    // ── Google 장소 이름 ──

    /** 끄면 이미 받은 Google 장소 이름도 지운다 */
    fun setGooglePlaces(on: Boolean) = viewModelScope.launch {
        app.prefs.setGooglePlaces(on)
        if (!on) analysis.deleteGooglePoi()
    }

    /** 이번 실행 중 이미 물어본 머문 곳 (같은 곳을 반복해서 묻지 않게) */
    private val placeTried = HashSet<String>()

    init {
        viewModelScope.launch(Dispatchers.IO) {
            // Google 장소 정보는 30일까지만 보관한다
            analysis.purgeGooglePoi(System.currentTimeMillis() - PoiNameEntity.GOOGLE_KEEP_MS)
        }
        // 화면에 보이는 날의 머문 곳 중 이름 모르는 곳을 Google 장소 정보에서 찾는다
        viewModelScope.launch {
            kotlinx.coroutines.flow.combine(trips, settings) { t, s -> t to s }
                .collect { (t, s) -> if (s.googlePlaces) lookupNames(t.segments) }
        }
    }

    private suspend fun lookupNames(segments: List<Segment>) {
        if (!com.dot.trace.places.GooglePlaces.available) return
        lookupStations(segments)
        val todo = segments.filter { it.stay && !it.edited && it.placeKind == null && !it.nameFromGoogle }
        if (todo.isEmpty()) return
        val known = withContext(Dispatchers.IO) { analysis.poi() }.filter { it.source == PoiNameEntity.SOURCE_GOOGLE }.toMutableList()
        for (st in todo) {
            val key = DayAnalyzer.poiKey(st.lat, st.lng)
            if (!placeTried.add(key)) continue
            // 이미 물어봤던 곳(이름을 못 찾은 곳 포함)이면 넘어간다
            if (known.any { com.dot.trace.data.Geo.distance(st.lat, st.lng, it.lat, it.lng) <= DayAnalyzer.POI_RADIUS_M }) continue
            if (!app.prefs.takePlacesQuota(LocalDate.now(zone).toString(), PLACES_DAILY_LIMIT)) return
            val found = com.dot.trace.places.GooglePlaces.nearest(app, st.lat, st.lng)
            val err = com.dot.trace.places.GooglePlaces.lastError
            if (found == null && err != null) {
                // 키·네트워크 문제: 다음에 다시 시도할 수 있게 기록하지 않는다
                placeTried.remove(key)
                android.util.Log.w("DotTrace", "Places lookup failed: $err")
                return
            }
            // 못 찾은 곳도 빈 이름으로 기록해 30일 동안 다시 묻지 않는다
            val entity = PoiNameEntity(
                key = key, lat = st.lat, lng = st.lng,
                name = found?.name ?: "",
                source = PoiNameEntity.SOURCE_GOOGLE,
                fetchedAt = System.currentTimeMillis(),
                placeId = found?.id,
            )
            analysis.putPoi(entity)
            known += entity
        }
    }

    /**
     * 지하철 판단을 위해 출발·도착 근처 지하철역 찾기.
     * 지하철로 판단했거나, 신호가 오래 끊긴 차량 이동의 출발·도착점만 묻는다 (조회 수 절약).
     */
    private suspend fun lookupStations(segments: List<Segment>) {
        val todo = segments.filter { s ->
            !s.stay && s.spanId == null && !s.edited &&
                (s.mode == TransportMode.Subway ||
                    (s.mode in listOf(TransportMode.Car, TransportMode.Bus, TransportMode.Unknown) && DayAnalyzer.lostShare(s) >= 0.3))
        }
        if (todo.isEmpty()) return
        val known = withContext(Dispatchers.IO) { analysis.poi() }.filter { it.source == PoiNameEntity.SOURCE_STATION }.toMutableList()
        for ((lat, lng) in todo.flatMap { listOf(it.lat to it.lng, it.endLat to it.endLng) }) {
            val key = "st:" + DayAnalyzer.poiKey(lat, lng)
            if (!placeTried.add(key)) continue
            if (known.any { com.dot.trace.data.Geo.distance(lat, lng, it.lat, it.lng) <= DayAnalyzer.STATION_QUERY_M }) continue
            if (!app.prefs.takePlacesQuota(LocalDate.now(zone).toString(), PLACES_DAILY_LIMIT)) return
            val found = com.dot.trace.places.GooglePlaces.nearestStation(app, lat, lng)
            if (found == null && com.dot.trace.places.GooglePlaces.lastError != null) { placeTried.remove(key); return }
            val e = PoiNameEntity(
                key = key, lat = lat, lng = lng, name = found?.name ?: "",
                source = PoiNameEntity.SOURCE_STATION, fetchedAt = System.currentTimeMillis(), placeId = found?.id,
            )
            analysis.putPoi(e)
            known += e
        }
    }

    suspend fun setTrackingEnabled(enabled: Boolean) = app.prefs.setTrackingEnabled(enabled)

    /** 선택한 날짜(또는 전체)를 GPX로 저장. 저장한 점 개수를 돌려준다. */
    suspend fun exportGpx(uri: Uri, allDays: Boolean): Int = withContext(Dispatchers.IO) {
        val d = _date.value
        val list = if (allDays) dao.between(0, Long.MAX_VALUE) else dao.between(startOf(d), startOf(d.plusDays(1)))
        app.contentResolver.openOutputStream(uri)?.use { out ->
            GpxExporter.write(list, if (allDays) "DotTrace 전체 기록" else "DotTrace $d", out)
        }
        list.size
    }

    suspend fun deleteSelectedDay(): Int {
        val d = _date.value
        return dao.deleteBetween(startOf(d), startOf(d.plusDays(1)))
    }

    private fun startOf(d: LocalDate): Long = d.atStartOfDay(zone).toInstant().toEpochMilli()

    companion object {
        /** 장소 조회는 하루 최대 100번 (무료 사용량 안에서) */
        const val PLACES_DAILY_LIMIT = 100
        /** 점의 수단을 고를 때 이 시간 안의 같은 수단 구간과 합친다 */
        const val MERGE_GAP_MS = 5 * 60_000L
    }
}
