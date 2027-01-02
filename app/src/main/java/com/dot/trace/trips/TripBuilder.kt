package com.dot.trace.trips

import com.dot.trace.data.AppDatabase
import com.dot.trace.data.Geo
import com.dot.trace.data.PlaceEntity
import com.dot.trace.data.PointEntity
import java.time.LocalDate
import java.time.ZoneId

/** 여행 기간 (시작일·끝일 모두 포함) */
data class TripRange(val start: LocalDate, val end: LocalDate) {
    val days: Int get() = (end.toEpochDay() - start.toEpochDay()).toInt() + 1
    /** 저장 키 (여행 이름을 붙이는 데 쓴다) */
    val key: String get() = start.toString()
    operator fun contains(d: LocalDate) = !d.isBefore(start) && !d.isAfter(end)
}

/** 수단별 합계: 평균 속도 = 거리 ÷ 실제로 이동한 시간 */
data class TripModeStat(val mode: TransportMode, val distanceM: Double, val movingMs: Long) {
    val avgKmh: Double get() = if (movingMs <= 0) 0.0 else distanceM / 1000.0 / (movingMs / 3_600_000.0)
}

/** 여행 하나를 한 번에 본 결과 */
data class TripSummary(
    val range: TripRange,
    val name: String,
    /** 여행 전체의 (튄 점을 거른) 기록 점 */
    val points: List<PointEntity>,
    /** 날짜를 넘긴 이동은 하나로 이은 구간들 */
    val segments: List<Segment>,
    val totalDistanceM: Double,
    val movingMs: Long,
    val modes: List<TripModeStat>,
    /** 기록이 오래 끊겼다 이어진 곳 수 (직선으로 이어 거리에 넣음) */
    val gaps: Int,
) {
    val avgKmh: Double get() = if (movingMs <= 0) 0.0 else totalDistanceM / 1000.0 / (movingMs / 3_600_000.0)
}

/**
 * 여행 묶어 보기.
 * 지난 기록은 바꾸지 않는다: 날짜별로 이미 고정된 구간(DayStore.autoSegments)에 사용자 수정만 덧씌워 읽고,
 * 날짜 경계에서만 구간을 이어 붙인다. 그래서 자정에 걸친 이동은 한 번만 더해진다.
 */
object TripBuilder {
    /** 집에서 이만큼(m) 넘게 떨어진 기록이 있는 날을 '여행 중'으로 본다 */
    const val AWAY_M = 80_000.0
    /** 기록이 없는 날이 이만큼까지 끼어 있어도 한 여행으로 본다 (비행·위치 끊김) */
    private const val MAX_EMPTY_DAYS = 2
    private const val MAX_TRIP_DAYS = 60
    /** 끊김으로 세는 기준: 이만큼 시간이 비고 이만큼 멀리 옮겨 갔을 때 */
    private const val GAP_MS = 20 * 60_000L
    private const val GAP_M = 20_000.0
    /** 기록이 비어 있던 사이를 이을 때, 비행기보다 빠르게 이은 거리는 믿지 않는다 (km/h) */
    private const val MAX_BRIDGE_KMH = 1300.0

    private fun startOf(zone: ZoneId, d: LocalDate) = d.atStartOfDay(zone).toInstant().toEpochMilli()

    /** 1 = 집에서 멀리 있었음, 0 = 집 근처만, -1 = 그날 기록 없음 */
    private suspend fun awayState(db: AppDatabase, zone: ZoneId, d: LocalDate, home: PlaceEntity): Int {
        val pts = PathCleaner.cleanFor(d, db.points().between(startOf(zone, d), startOf(zone, d.plusDays(1))))
        if (pts.isEmpty()) return -1
        return if (pts.any { Geo.distance(it.lat, it.lng, home.lat, home.lng) > AWAY_M }) 1 else 0
    }

    /** 이 날짜가 속한 여행 기간. 여행 중이 아니거나 하루뿐이면 null */
    suspend fun rangeAround(db: AppDatabase, zone: ZoneId, date: LocalDate, today: LocalDate, home: PlaceEntity): TripRange? {
        val s0 = awayState(db, zone, date, home)
        if (s0 == 0) return null

        suspend fun scan(dir: Long): LocalDate? {
            var edge: LocalDate? = null
            var d = date
            var empty = 0
            repeat(MAX_TRIP_DAYS) {
                d = d.plusDays(dir)
                if (d.isAfter(today)) return edge
                when (awayState(db, zone, d, home)) {
                    1 -> { edge = d; empty = 0 }
                    -1 -> if (++empty > MAX_EMPTY_DAYS) return edge
                    else -> return edge
                }
            }
            return edge
        }

        val back = scan(-1)
        val fwd = scan(1)
        val range = if (s0 == 1) TripRange(back ?: date, fwd ?: date)
        else if (back != null && fwd != null) TripRange(back, fwd) else return null
        return range.takeIf { it.days >= 2 }
    }

    suspend fun summarize(db: AppDatabase, zone: ZoneId, range: TripRange, name: String): TripSummary {
        val store = DayStore(db)
        val c = store.corrections(startOf(zone, range.start), startOf(zone, range.end.plusDays(1)))
        val allPoints = ArrayList<PointEntity>()
        val all = ArrayList<Segment>()
        var d = range.start
        while (!d.isAfter(range.end)) {
            val pts = PathCleaner.cleanFor(d, db.points().between(startOf(zone, d), startOf(zone, d.plusDays(1))))
            if (pts.isNotEmpty()) {
                allPoints += pts
                all += DayAnalyzer.applyUser(store.autoSegments(d, pts), c)
            }
            d = d.plusDays(1)
        }
        val segs = joinAcrossDays(all, zone)

        val modeDist = LinkedHashMap<TransportMode, Double>()
        val modeTime = HashMap<TransportMode, Long>()
        for (s in segs) {
            if (s.stay) continue
            if (s.mode == TransportMode.Unknown && s.distanceM <= 0) continue
            modeDist[s.mode] = (modeDist[s.mode] ?: 0.0) + s.distanceM
            modeTime[s.mode] = (modeTime[s.mode] ?: 0L) + (s.end - s.start)
        }
        val modes = modeDist.map { (m, dist) -> TripModeStat(m, dist, modeTime[m] ?: 0L) }.sortedByDescending { it.distanceM }

        var gaps = 0
        for (k in 1 until allPoints.size) {
            val a = allPoints[k - 1]; val b = allPoints[k]
            if (b.time - a.time >= GAP_MS && Geo.distance(a.lat, a.lng, b.lat, b.lng) >= GAP_M) gaps++
        }

        return TripSummary(
            range = range,
            name = name,
            points = allPoints,
            segments = segs,
            totalDistanceM = modes.sumOf { it.distanceM },
            movingMs = modes.sumOf { it.movingMs },
            modes = modes,
            gaps = gaps,
        )
    }

    /**
     * 날짜가 바뀌는 곳에서만 이어 붙인다.
     * - 같은 수단의 이동이 자정을 넘겨 이어졌으면 하나로 합친다. 두 날 사이에 비어 있던 거리도 한 번 더한다.
     * - 같은 곳에 머문 것이 자정을 넘겨 이어졌으면 하나로 합친다.
     */
    private fun joinAcrossDays(list: List<Segment>, zone: ZoneId): List<Segment> {
        val out = ArrayList<Segment>()
        for (s in list) {
            val prev = out.lastOrNull()
            val acrossMidnight = prev != null &&
                java.time.Instant.ofEpochMilli(prev.end).atZone(zone).toLocalDate() !=
                java.time.Instant.ofEpochMilli(s.start).atZone(zone).toLocalDate()
            if (prev != null && acrossMidnight && prev.stay == s.stay) {
                if (!s.stay && prev.mode == s.mode && prev.points.isNotEmpty() && s.points.isNotEmpty()) {
                    val a = prev.points.last(); val b = s.points.first()
                    val bridge = Geo.distance(a.lat, a.lng, b.lat, b.lng).toDouble()
                    val hours = ((b.time - a.time).coerceAtLeast(1_000L)) / 3_600_000.0
                    val add = if (bridge / 1000.0 / hours <= MAX_BRIDGE_KMH) bridge else 0.0
                    out[out.lastIndex] = prev.copy(
                        points = prev.points + s.points,
                        end = s.end,
                        distanceM = prev.distanceM + add + s.distanceM,
                        endLat = s.endLat,
                        endLng = s.endLng,
                    )
                    continue
                }
                if (s.stay && Geo.distance(prev.lat, prev.lng, s.lat, s.lng) <= SAME_STAY_M) {
                    out[out.lastIndex] = prev.copy(points = prev.points + s.points, end = s.end)
                    continue
                }
            }
            out += s
        }
        return out
    }

    private const val SAME_STAY_M = 200f
}
