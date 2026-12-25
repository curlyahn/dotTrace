package com.dot.trace.trips

import com.dot.trace.data.AppDatabase
import com.dot.trace.data.DayCacheEntity
import com.dot.trace.data.FrozenDayEntity
import com.dot.trace.data.Geo
import com.dot.trace.data.ModeRuleEntity
import com.dot.trace.data.ModeSpanEntity
import com.dot.trace.data.OverrideEntity
import com.dot.trace.data.PlaceEntity
import com.dot.trace.data.PoiNameEntity
import com.dot.trace.data.PointEntity
import com.dot.trace.data.match
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale

/** 사용자가 고친 내용과 이름 정보: 분석 결과에 덧씌운다 */
data class Corrections(
    val overrides: List<OverrideEntity> = emptyList(),
    val rules: List<ModeRuleEntity> = emptyList(),
    val places: List<PlaceEntity> = emptyList(),
    val poi: List<PoiNameEntity> = emptyList(),
    val spans: List<ModeSpanEntity> = emptyList(),
) {
    /** 경로를 학습한 규칙과 그 경로 (한 번만 풀어 둔다) */
    val routes: List<Pair<ModeRuleEntity, List<RouteMatcher.LL>>> by lazy {
        rules.mapNotNull { r -> RouteMatcher.decode(r.path).takeIf { it.size >= 2 }?.let { r to it } }
    }
}

object DayAnalyzer {

    /** 같은 경로로 볼 출발·도착 반경 */
    const val RULE_RADIUS_M = 300f
    /** 지도 상호 이름을 머문 곳에 붙일 최대 거리 */
    const val POI_RADIUS_M = 60f

    /**
     * 분석 결과에 사용자 수정·학습 규칙·이름을 적용한다.
     * 1) 이 구간을 직접 고쳤으면 그대로
     * 2) 이동은 같은 출발·도착 규칙이 있으면 그 수단
     * 3) 머문 곳 이름: 직접 고친 이름 > 내 장소(집·회사·자주 가는 곳·기억한 이름) > 지도 상호
     */
    fun apply(segments: List<Segment>, c: Corrections): List<Segment> = applyUser(autoModes(segments, c), c)

    /**
     * 자동 보정 (판단 기준): 학습한 경로·출발도착 규칙·지하철역 확인.
     * 지난 날짜는 이 결과까지 고정(FrozenDay)되어, 이후 규칙이 바뀌어도 다시 적용하지 않는다.
     */
    fun autoModes(segments: List<Segment>, c: Corrections): List<Segment> = segments.map { seg ->
        if (seg.stay) return@map seg
        // 1) 학습한 경로와 대부분 겹치면 그 수단 (가장 많이 겹치는 경로)
        val routed = routeMode(seg, c)
        // 2) 같은 출발지·도착지 규칙
        val ruled = if (routed == null) c.rules.firstOrNull {
            Geo.distance(seg.lat, seg.lng, it.startLat, it.startLng) <= RULE_RADIUS_M &&
                Geo.distance(seg.endLat, seg.endLng, it.endLat, it.endLng) <= RULE_RADIUS_M
        }?.let { modeOf(it.mode) } else null
        // 3) 지하철 판단은 출발·도착 근처에 역이 있는지로 확인
        val stationed = if (routed == null && ruled == null) stationMode(seg, c) else null
        seg.copy(mode = routed ?: ruled ?: stationed ?: seg.mode, learned = (routed ?: ruled) != null)
    }

    /**
     * 사용자가 직접 한 것만 덧씌운다: 탑승~하차·점 지정, 구간 수단 고치기, 머문 곳 이름.
     * (지난 날짜에도 언제나 적용 — 사용자가 고친 것이므로)
     */
    fun applyUser(segments: List<Segment>, c: Corrections): List<Segment> = applySpans(segments, c.spans).map { seg ->
        // 탑승~하차로 정한 구간은 그대로
        if (seg.spanId != null) return@map seg
        val ov = c.overrides.filter { overlaps(seg, it) }.maxByOrNull { overlap(seg, it) }
        if (seg.stay) {
            val place = c.places.match(seg.lat, seg.lng)
            // Google 장소 이름이 있으면 먼저, 없으면 예전 지도에서 찾은 이름
            val near = c.poi.map { it to Geo.distance(seg.lat, seg.lng, it.lat, it.lng) }
                .filter { it.second <= POI_RADIUS_M && it.first.name.isNotBlank() && it.first.source != PoiNameEntity.SOURCE_STATION }
            val poi = (near.filter { it.first.source == PoiNameEntity.SOURCE_GOOGLE }.minByOrNull { it.second }
                ?: near.minByOrNull { it.second })?.first
            val name = ov?.name ?: place?.name ?: poi?.name
            seg.copy(
                name = name,
                edited = ov?.name != null,
                placeKind = place?.kind,
                nameFromGoogle = ov?.name == null && place == null && poi?.source == PoiNameEntity.SOURCE_GOOGLE,
            )
        } else {
            val overridden = ov?.mode?.let { modeOf(it) }
            if (overridden != null) seg.copy(mode = overridden, edited = true, learned = false) else seg
        }
    }

    /**
     * 탑승~하차 구간 적용: 그 시간 사이를 한 이동(정한 수단)으로 만들고, 앞뒤는 원래 판단대로 잘라 남긴다.
     * 머무름으로 판단됐던 부분도 그 사이에 있으면 이동으로 바꾼다 (정류장에서 기다린 시간 등).
     */
    fun applySpans(segments: List<Segment>, spans: List<ModeSpanEntity>): List<Segment> {
        var cur = segments
        for (sp in spans.sortedBy { it.start }) {
            val mode = modeOf(sp.mode) ?: continue
            if (sp.end <= sp.start || cur.none { it.end > sp.start && it.start < sp.end }) continue
            val before = ArrayList<Segment>()
            val inside = ArrayList<Segment>()
            val after = ArrayList<Segment>()
            for (s in cur) {
                piece(s, Long.MIN_VALUE, sp.start)?.let { before += it }
                piece(s, sp.start, sp.end)?.let { inside += it }
                piece(s, sp.end, Long.MAX_VALUE)?.let { after += it }
            }
            if (inside.isEmpty()) continue
            val pts = inside.flatMap { it.points }.sortedBy { it.time }
            val first = inside.first(); val last = inside.last()
            val ride = Segment(
                points = pts,
                stay = false,
                mode = mode,
                start = maxOf(sp.start, first.start),
                end = minOf(sp.end, last.end),
                distanceM = inside.sumOf { if (it.stay) 0.0 else it.distanceM },
                lat = pts.firstOrNull()?.lat ?: first.lat,
                lng = pts.firstOrNull()?.lng ?: first.lng,
                endLat = pts.lastOrNull()?.lat ?: last.endLat,
                endLng = pts.lastOrNull()?.lng ?: last.endLng,
                edited = true,
                spanId = sp.id,
            )
            cur = before + ride + after
        }
        return cur
    }

    /** 구간 s 중 [from, to) 시간 부분. 기록 점의 시각이 없으면(저장해 둔 분석) 시간 비율로 나눈다 */
    private fun piece(s: Segment, from: Long, to: Long): Segment? {
        val a = maxOf(s.start, from)
        val b = minOf(s.end, to)
        if (b <= a) return null
        if (a == s.start && b == s.end) return s
        val timed = s.points.any { it.time > 0 }
        val pts = if (timed) s.points.filter { it.time in a until b } else s.points
        val frac = (b - a).toDouble() / (s.end - s.start).coerceAtLeast(1)
        val dist = when {
            s.stay -> 0.0
            timed && pts.size >= 2 -> pts.zipWithNext { p, q -> Geo.distance(p.lat, p.lng, q.lat, q.lng).toDouble() }.sum()
            else -> s.distanceM * frac
        }
        return s.copy(
            points = pts,
            start = a,
            end = b,
            distanceM = dist,
            lat = if (s.stay) s.lat else pts.firstOrNull()?.lat ?: s.lat,
            lng = if (s.stay) s.lng else pts.firstOrNull()?.lng ?: s.lng,
            endLat = if (s.stay) s.lat else pts.lastOrNull()?.lat ?: s.endLat,
            endLng = if (s.stay) s.lng else pts.lastOrNull()?.lng ?: s.endLng,
        )
    }

    /** 근처(STATION_NEAR_M 안)에 지하철역이 있는지: 있음 true, 없음 false, 아직 모름 null */
    fun stationNear(lat: Double, lng: Double, c: Corrections): Boolean? {
        val near = c.poi.filter { it.source == PoiNameEntity.SOURCE_STATION && Geo.distance(lat, lng, it.lat, it.lng) <= STATION_QUERY_M }
        if (near.isEmpty()) return null
        return near.any { it.name.isNotBlank() }
    }

    /** 이동 중 위치가 끊겨 있던 시간의 비율 (지하 구간) */
    fun lostShare(seg: Segment): Double {
        if (seg.durationMs <= 0) return 0.0
        val lost = seg.points.sumOf { it.lostMs ?: 0L } +
            seg.points.zipWithNext().sumOf { (a, b) -> if (b.time - a.time > 3 * 60_000L) b.time - a.time else 0L }
        return lost.toDouble() / seg.durationMs
    }

    /**
     * 지하철 확인:
     * - 지하철로 판단했는데 출발·도착 어디에도 역이 없으면 자가용으로
     * - 차량으로 판단했지만 출발·도착 모두 역 근처이고 오래 신호가 끊겼으면 지하철로
     */
    private fun stationMode(seg: Segment, c: Corrections): TransportMode? {
        val a = stationNear(seg.lat, seg.lng, c)
        val b = stationNear(seg.endLat, seg.endLng, c)
        return when (seg.mode) {
            TransportMode.Subway -> if (a == false && b == false) TransportMode.Car else null
            TransportMode.Car, TransportMode.Bus, TransportMode.Unknown ->
                if (a == true && b == true && lostShare(seg) >= 0.3) TransportMode.Subway else null
            else -> null
        }
    }

    /** 지하철역 조회는 출발·도착점에서 이 거리 안에 이미 물어본 결과가 있으면 다시 쓴다 */
    const val STATION_QUERY_M = 200f

    private fun modeOf(name: String): TransportMode? = runCatching { TransportMode.valueOf(name) }.getOrNull()

    /**
     * 내 차 블루투스를 등록해 쓰고 있는지 (앱 시작 때 설정에서 읽어 둔다).
     * 등록돼 있으면 "차량 이동인데 내 차와 연결된 적이 없다 = 내 차가 아니다"라는 강한 단서가 된다.
     */
    @Volatile var carBtKnown: Boolean = false

    /** 내 차가 아닌 차량 이동이 알려 준 버스 경로와 이만큼 겹치면 버스 */
    private const val BUS_OVERLAP_NOT_MY_CAR = 0.6

    /**
     * 고쳐서 알려 준 경로들로 수단 정하기.
     * - 같은 수단으로 알려 준 경로는 모두 합쳐서(여러 번 알려 줄수록 넓게) 겹치는 비율을 본다
     * - 내 차 블루투스에 연결된 이동은 버스로 바꾸지 않는다
     * - 내 차가 아닌 차량 이동(블루투스 등록됨 + 연결 없음)이 버스 경로와 60% 이상 겹치면 버스
     *   (자가용으로 판단했더라도 바꾼다. 타고 내린 곳이 달라도 된다)
     * - 내 차 블루투스를 안 쓰면 예전처럼 엄격하게: 같은 정류장 + 80% 겹침
     */
    private fun routeMode(seg: Segment, c: Corrections): TransportMode? {
        if (c.routes.isEmpty() || seg.distanceM < RouteMatcher.MIN_LENGTH_M || seg.points.size < 2) return null
        val hours = seg.durationMs / 3_600_000.0
        val kmh = if (hours > 0) seg.distanceM / 1000 / hours else 0.0
        val path = RouteMatcher.simplify(seg.points)
        val carShare = seg.points.count { it.activity == ActivityCode.CAR }.toDouble() / seg.points.size
        val notMyCar = carBtKnown && carShare == 0.0

        data class Hit(val mode: TransportMode, val score: Double, val newest: Long)
        val hits = c.routes.groupBy { it.first.mode }.mapNotNull { (name, list) ->
            val m = modeOf(name) ?: return@mapNotNull null
            if (!RouteMatcher.speedFits(m, kmh)) return@mapNotNull null
            var cands = list
            var need = RouteMatcher.MIN_OVERLAP
            if (m == TransportMode.Bus) {
                if (carShare >= 0.5) return@mapNotNull null
                if (notMyCar) need = BUS_OVERLAP_NOT_MY_CAR
                else cands = list.filter { sameStops(seg, it.first) }
            }
            if (cands.isEmpty()) return@mapNotNull null
            val score = RouteMatcher.overlapAny(path, cands.map { it.second })
            if (score >= need) Hit(m, score, cands.maxOf { it.first.id }) else null
        }
        if (hits.isEmpty()) return null
        // 내 차가 아니면 '자가용'으로 기억한 경로보다 다른 수단(버스 등)을 먼저
        val pool = if (notMyCar) hits.filter { it.mode != TransportMode.Car }.ifEmpty { hits } else hits
        val best = pool.maxOf { it.score }
        // 비슷하게 겹치면 가장 최근에 알려 준 것
        return pool.filter { best - it.score <= 0.05 }.maxByOrNull { it.newest }?.mode
    }

    /** 기억한 이동과 같은 곳에서 타고 내렸는지 (반대 방향 포함, 500m 안) */
    private fun sameStops(seg: Segment, r: ModeRuleEntity): Boolean {
        fun near(a: Double, b: Double, c: Double, d: Double) = Geo.distance(a, b, c, d) <= 500f
        val forward = near(seg.lat, seg.lng, r.startLat, r.startLng) && near(seg.endLat, seg.endLng, r.endLat, r.endLng)
        val back = near(seg.lat, seg.lng, r.endLat, r.endLng) && near(seg.endLat, seg.endLng, r.startLat, r.startLng)
        return forward || back
    }

    private fun overlap(s: Segment, o: OverrideEntity): Long =
        (minOf(s.end, o.end) - maxOf(s.start, o.start)).coerceAtLeast(0)

    /** 구간의 절반 이상이 겹치면 같은 구간으로 본다 (다시 분석해 경계가 조금 바뀌어도 수정이 유지되게) */
    private fun overlaps(s: Segment, o: OverrideEntity): Boolean {
        val ov = overlap(s, o)
        val shorter = minOf(s.end - s.start, o.end - o.start).coerceAtLeast(1)
        return ov * 2 >= shorter
    }

    fun poiKey(lat: Double, lng: Double) = "%.4f,%.4f".format(Locale.US, lat, lng)
}

/**
 * 하루 분석 결과를 저장해 두고 다시 쓴다 (리포트·자동 제안용).
 * 그날 기록 개수나 마지막 시각이 바뀌었으면 다시 분석한다.
 */
class DayStore(private val db: AppDatabase) {
    private val zone: ZoneId = ZoneId.systemDefault()

    /**
     * 그날의 자동 판단 결과 (구간 + 이동 수단, 사용자 수정 전).
     *
     * ⚠️ 원칙: 지난 기록은 판단 기준이 바뀌어도 바뀌지 않는다.
     * - 오늘(과 미래): 지금 기준으로 판단
     * - 지난 날짜: 처음 분석할 때 그때 기준으로 고정본(frozen_days)을 만들고, 이후에는 고정본만 쓴다.
     *   그날 기록 개수가 바뀐 경우(가져오기 등)에만 다시 만든다.
     * [points]를 주면 고정본 구간에 실제 기록 점을 붙여 돌려준다 (지도 그리기용).
     */
    suspend fun autoSegments(day: LocalDate, points: List<PointEntity>? = null): List<Segment> {
        val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val today = LocalDate.now(zone)
        if (!day.isBefore(today)) return DayAnalyzer.autoModes(points?.let { TripClassifier.classify(it) } ?: segments(day), corrections(from, to))

        val count = db.points().countBetween(from, to)
        if (count == 0) return emptyList()
        val key = day.toString()
        val frozen = db.analysis().frozen(key)?.takeIf { it.pointCount == count }?.let { decode(it.data, FROZEN_TAGS) }
        val segs = frozen ?: run {
            val raw = points?.let { TripClassifier.classify(it) } ?: segments(day)
            DayAnalyzer.autoModes(raw, corrections(from, to)).also {
                db.analysis().putFrozen(FrozenDayEntity(key, count, System.currentTimeMillis(), encode(it, FROZEN_TAG)))
            }
        }
        if (points == null || frozen == null) return segs
        // 고정본 구간에 실제 기록 점을 붙인다
        return segs.map { s ->
            val pts = points.filter { it.time >= s.start && it.time <= s.end }
            if (pts.isEmpty()) s else s.copy(points = pts)
        }
    }

    /** 자동 판단 전 구간 나누기 (기록이 바뀌지 않았으면 저장해 둔 것을 다시 쓴다) */
    suspend fun segments(day: LocalDate): List<Segment> {
        val from = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val to = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val pd = db.points()
        val count = pd.countBetween(from, to)
        if (count == 0) return emptyList()
        val last = pd.lastBefore(to) ?: 0L
        val key = day.toString()
        db.analysis().cached(key)?.takeIf { it.pointCount == count && it.lastTime == last }?.let { c ->
            decode(c.data)?.let { return it }
        }
        val segs = TripClassifier.classify(PathCleaner.cleanFor(day, pd.between(from, to)))
        db.analysis().putCache(DayCacheEntity(key, count, last, encode(segs)))
        return segs
    }

    suspend fun corrections(from: Long, to: Long): Corrections {
        val a = db.analysis()
        return Corrections(a.overridesBetween(from, to), a.rules(), db.places().all(), a.poi(), a.spansBetween(from, to))
    }

    // v2: 이동 구간에는 줄인 경로도 저장 (경로 학습을 리포트에도 적용하려고)
    private fun encode(segs: List<Segment>, tag: String = CACHE_TAG): String = buildString {
        append(tag).append('\n')
        for (s in segs) {
            append(if (s.stay) 's' else 'm').append('|')
            append(s.start).append('|').append(s.end).append('|').append(s.mode.name).append('|')
            append(s.distanceM).append('|').append(s.lat).append('|').append(s.lng).append('|')
            append(s.endLat).append('|').append(s.endLng).append('|')
            if (!s.stay) append(RouteMatcher.encode(RouteMatcher.simplify(s.points)))
            append('|').append(if (s.learned) '1' else '0')
            append('\n')
        }
    }

    private fun decode(data: String, tags: Set<String> = setOf(CACHE_TAG)): List<Segment>? = runCatching {
        val lines = data.lines()
        if (lines.firstOrNull() !in tags) return null
        lines.drop(1).filter { it.isNotBlank() }.map { l ->
            val f = l.split('|')
            val path = RouteMatcher.decode(f.getOrNull(9)?.takeIf { it.isNotEmpty() })
            Segment(
                points = path.map { PointEntity(time = 0, lat = it.lat, lng = it.lng, accuracy = null, altitude = null, speed = null) },
                stay = f[0] == "s",
                mode = TransportMode.valueOf(f[3]),
                start = f[1].toLong(),
                end = f[2].toLong(),
                distanceM = f[4].toDouble(),
                lat = f[5].toDouble(),
                lng = f[6].toDouble(),
                endLat = f[7].toDouble(),
                endLng = f[8].toDouble(),
                learned = f.getOrNull(10) == "1",
            )
        }
    }.getOrNull()

    companion object {
        /** 분석 저장(캐시) 형식: 판단 기준이 바뀌면 올려서 다시 분석 (오늘 기록에만 영향) */
        const val CACHE_TAG = "v7"
        /**
         * 고정본 형식. ⚠️ 지난 기록 고정본은 절대 버리지 않는다:
         * 형식을 바꾸더라도 예전 태그도 계속 읽을 수 있게 FROZEN_TAGS에 남겨 둘 것.
         */
        const val FROZEN_TAG = "f1"
        val FROZEN_TAGS = setOf("f1")
    }
}
