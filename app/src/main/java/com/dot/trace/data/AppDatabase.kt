package com.dot.trace.data

import android.content.Context
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

/** 한 번 기록한 위치. 모든 데이터는 이 기기의 DB에만 저장된다. */
@Entity(tableName = "points", indices = [Index("time")])
data class PointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** 위치를 잡은 시각 (epoch ms) */
    val time: Long,
    val lat: Double,
    val lng: Double,
    /** 수평 정확도 (m) */
    val accuracy: Float?,
    val altitude: Double?,
    /** 속도 (m/s) */
    val speed: Float?,
    /** 이 위치를 잡을 때 OS 활동 인식이 알려 준 활동 (DetectedActivity 상수, 모르면 null) */
    val activity: Int? = null,
    /** 그때 보이던 와이파이 공유기(BSSID) 최대 5개, 쉼표로 구분. 함께 이동하는 와이파이를 찾는 데 쓴다 */
    val wifi: String? = null,
    /** 대중교통 공공 와이파이로 보이는 이름이 있었는지 */
    @ColumnInfo(defaultValue = "0") val transitWifi: Boolean = false,
    /** 위치 신호가 끊겼다가 다시 잡힌 위치라면, 끊겨 있던 시간 (ms) */
    val lostMs: Long? = null,
    /** 어디서 온 기록인지: 0 = DotTrace가 기록, 1 = 구글 타임라인에서 가져옴 */
    @ColumnInfo(defaultValue = "0") val source: Int = SOURCE_DOTTRACE,
) {
    companion object {
        const val SOURCE_DOTTRACE = 0
        const val SOURCE_GOOGLE = 1
    }
}

@Dao
interface PointDao {
    @Insert
    suspend fun insert(point: PointEntity): Long

    @Insert
    suspend fun insertAll(points: List<PointEntity>)

    @Query("SELECT time FROM points WHERE time >= :from AND time <= :to AND time NOT IN (SELECT time FROM hidden_points) ORDER BY time")
    suspend fun timesBetween(from: Long, to: Long): List<Long>

    @Query("SELECT COUNT(*) FROM points WHERE source = :source")
    fun observeCountBySource(source: Int): Flow<Int>

    @Query("DELETE FROM points WHERE source = :source")
    suspend fun deleteBySource(source: Int): Int

    @Query("SELECT * FROM points WHERE time >= :from AND time < :to AND time NOT IN (SELECT time FROM hidden_points) ORDER BY time")
    fun observeBetween(from: Long, to: Long): Flow<List<PointEntity>>

    @Query("SELECT * FROM points WHERE time >= :from AND time < :to AND time NOT IN (SELECT time FROM hidden_points) ORDER BY time")
    suspend fun between(from: Long, to: Long): List<PointEntity>

    @Query("SELECT * FROM points WHERE time NOT IN (SELECT time FROM hidden_points) ORDER BY time DESC LIMIT 1")
    fun observeLatest(): Flow<PointEntity?>

    @Query("SELECT COUNT(*) FROM points")
    fun observeCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM points WHERE time >= :from AND time < :to AND time NOT IN (SELECT time FROM hidden_points)")
    suspend fun countBetween(from: Long, to: Long): Int

    /** 이 시각 이전의 마지막 기록 시각 (기록 있는 날로 건너뛰기) */
    @Query("SELECT MAX(time) FROM points WHERE time < :t AND time NOT IN (SELECT time FROM hidden_points)")
    suspend fun lastBefore(t: Long): Long?

    /** 이 시각 이후의 첫 기록 시각 */
    @Query("SELECT MIN(time) FROM points WHERE time >= :t AND time NOT IN (SELECT time FROM hidden_points)")
    suspend fun firstFrom(t: Long): Long?

    @Query("DELETE FROM points WHERE time >= :from AND time < :to")
    suspend fun deleteBetween(from: Long, to: Long): Int

    /** 튄 점을 숨긴다 (기록 자체는 지우지 않고, 화면·거리·이동 판단에서만 뺀다) */
    @Insert(onConflict = androidx.room.OnConflictStrategy.IGNORE)
    suspend fun hide(items: List<HiddenPointEntity>)
}

/** 튀어서 숨긴 기록 점 (시각으로 가리킨다). 원래 기록은 points 표에 그대로 있다. */
@Entity(tableName = "hidden_points")
data class HiddenPointEntity(@PrimaryKey val time: Long)

/** 사용자가 등록한 장소: 집, 회사, 자주 가는 곳(최대 10개) */
@Entity(tableName = "places")
data class PlaceEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** home, work, fav */
    val kind: String,
    val name: String,
    val lat: Double,
    val lng: Double,
    /** 이 반경(m) 안에 있으면 이 장소에 있는 것으로 본다 */
    @ColumnInfo(defaultValue = "150") val radius: Float = 150f,
    /** 주차장이 반 층씩 내려가는 건물 (B1a, B1b, B2a …) */
    @ColumnInfo(defaultValue = "0") val splitLevels: Boolean = false,
) {
    companion object {
        const val HOME = "home"
        const val WORK = "work"
        const val FAV = "fav"
        /** 타임라인에서 고친 머문 곳 이름 (다음에도 같은 곳에 이 이름을 붙임) */
        const val LABEL = "label"
        const val MAX_FAVORITES = 10
    }
}

@Dao
interface PlaceDao {
    @Query("SELECT * FROM places ORDER BY CASE kind WHEN 'home' THEN 0 WHEN 'work' THEN 1 ELSE 2 END, id")
    fun observeAll(): Flow<List<PlaceEntity>>

    @Query("SELECT * FROM places ORDER BY CASE kind WHEN 'home' THEN 0 WHEN 'work' THEN 1 ELSE 2 END, id")
    suspend fun all(): List<PlaceEntity>

    @Query("SELECT * FROM places WHERE id = :id")
    suspend fun get(id: Long): PlaceEntity?

    @Query("SELECT * FROM places WHERE kind = :kind LIMIT 1")
    suspend fun byKind(kind: String): PlaceEntity?

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun upsert(place: PlaceEntity): Long

    @Query("DELETE FROM places WHERE id = :id")
    suspend fun delete(id: Long)
}

/**
 * 내 차 주차 기록: 내 차 블루투스가 끊긴 때(하차) ~ 다시 연결된 때(승차).
 * 위치는 주차장에 들어가기 전 마지막으로 정확히 잡힌 GPS(입구), 층은 그때와 하차 때의 기압 차와 와이파이로 추정.
 */
@Entity(tableName = "parkings", indices = [Index("parkedAt")])
data class ParkingEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** 하차(블루투스 끊김) 시각 */
    val parkedAt: Long,
    /** 다시 탄(블루투스 연결) 시각, 아직 주차 중이면 null */
    val leftAt: Long? = null,
    /** 주차 위치 (입구 GPS, 지상 주차면 하차 직후 GPS) */
    val lat: Double,
    val lng: Double,
    val accuracy: Float? = null,
    /** 입구(마지막 정확한 GPS) 시각 */
    val entryAt: Long? = null,
    /** 입구 기압, 하차 때 기압 (hPa). 기압 센서가 없으면 null */
    val entryHpa: Float? = null,
    val parkHpa: Float? = null,
    /** 하차 때 보인 와이파이 (신호 센 순, 쉼표로) */
    val wifi: String? = null,
    /** 추정한 층 (0 = 지상, -1 = B1, 2 = 2층 …) */
    val floorEst: Int? = null,
    /** 추정 근거: "wifi", "learned", "pressure", "gps" */
    val floorSource: String? = null,
    /** 사용자가 확인·고친 층 (확인 전 null) */
    val floor: Int? = null,
    /** 구역 메모 (예: C-14) */
    val zone: String? = null,
    /** 사진 파일 이름 (앱 안 files/parking/) */
    val photo: String? = null,
    /** 기압 측정에 쓴 값 개수 (입구, 하차) — 측정이 제대로 됐는지 확인용 */
    val entrySamples: Int? = null,
    val parkSamples: Int? = null,
    /** 걸어 나와 지상에서 GPS가 다시 잡힌 시각과 그때 기압 → 층을 한 번 더 계산 (검증) */
    val exitAt: Long? = null,
    val exitHpa: Float? = null,
    val floorExit: Int? = null,
    /** 앱이 열려 주차 자리에서 와이파이를 새로 검색해 저장한 개수 (없으면 예전 검색 결과) */
    val wifiScanned: Int? = null,
) {
    /** 화면에 보일 층: 확인한 층, 없으면 추정 */
    val shownFloor: Int? get() = floor ?: floorEst
    val confirmed: Boolean get() = floor != null
    /** 기압 차 (하차 - 입구). 내려갈수록 커진다 */
    val deltaHpa: Float? get() = if (entryHpa != null && parkHpa != null) parkHpa - entryHpa else null
}

/**
 * 건물별 층 학습: 사용자가 확인·고친 주차 한 번 = 한 줄.
 * 다음에 같은 건물(입구 150m 안)에 주차하면 이 값들로 층을 보정한다.
 */
@Entity(tableName = "floor_calibs")
data class FloorCalibEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val lat: Double,
    val lng: Double,
    val floor: Int,
    val deltaHpa: Float? = null,
    val wifi: String? = null,
    val parkingId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

/** 지도에서 정한 탑승~하차 구간: 이 시간 사이는 이 수단으로 이동 (자동 판단보다 우선, 구간을 나눔) */
@Entity(tableName = "mode_spans", indices = [Index("start")])
data class ModeSpanEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val start: Long,
    val end: Long,
    val mode: String,
)

/** 사용자가 고친 내용: 이 시간대 구간의 이동 수단 또는 머문 곳 이름 */
@Entity(tableName = "overrides", indices = [Index("start")])
data class OverrideEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val start: Long,
    val end: Long,
    /** TransportMode 이름 (이동 구간), 없으면 null */
    val mode: String? = null,
    /** 머문 곳 이름, 없으면 null */
    val name: String? = null,
)

/**
 * 학습한 규칙: 이 출발지 → 도착지 이동, 또는 이 경로(path)를 지나는 이동은 이 수단.
 * path: 약 100m 간격으로 줄인 경로 "위도,경도;위도,경도;…" (예전 규칙은 null)
 */
@Entity(tableName = "mode_rules")
data class ModeRuleEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val startLat: Double,
    val startLng: Double,
    val endLat: Double,
    val endLng: Double,
    val mode: String,
    val path: String? = null,
)

/**
 * 머문 곳 근처 상호·건물 이름.
 * source: "map"(예전 지도 데이터에서 찾음) 또는 "google"(Google 장소 정보, 30일 지나면 지우고 다시 찾음)
 */
@Entity(tableName = "poi_names")
data class PoiNameEntity(
    @PrimaryKey val key: String,
    val lat: Double,
    val lng: Double,
    val name: String,
    val source: String = SOURCE_MAP,
    val fetchedAt: Long = 0,
    val placeId: String? = null,
) {
    companion object {
        const val SOURCE_MAP = "map"
        const val SOURCE_GOOGLE = "google"
        /** Google 장소 정보로 찾은 근처 지하철역 (name이 비어 있으면 근처에 역 없음) */
        const val SOURCE_STATION = "station"
        /** Google 장소 정보는 30일까지만 보관 */
        const val GOOGLE_KEEP_MS = 30L * 24 * 3_600_000
    }
}

/**
 * 지난 날짜의 판단 결과 고정본 (구간·이동 수단).
 * 하루가 지나 처음 분석할 때 그때의 기준으로 한 번 만들고, 이후 판단 기준이 바뀌어도 다시 만들지 않는다.
 * 그날 기록 자체가 바뀌었을 때(가져오기 등)만 다시 만든다. 사용자 수정은 이 위에 덧씌운다.
 * ⚠️ 마이그레이션에서 이 표를 지우면 안 된다 (지난 기록이 새 기준으로 바뀌어 버림).
 */
@Entity(tableName = "frozen_days")
data class FrozenDayEntity(
    @PrimaryKey val day: String,
    val pointCount: Int,
    val frozenAt: Long,
    val data: String,
)

/** 하루 분석 결과 저장 (기록이 바뀌지 않았으면 다시 분석하지 않음 → 리포트가 빨라짐) */
@Entity(tableName = "day_cache")
data class DayCacheEntity(
    @PrimaryKey val day: String,
    val pointCount: Int,
    val lastTime: Long,
    val data: String,
)

@Dao
interface AnalysisDao {
    @Query("SELECT * FROM overrides ORDER BY start")
    fun observeOverrides(): Flow<List<OverrideEntity>>

    @Query("SELECT * FROM overrides WHERE `end` > :from AND start < :to")
    suspend fun overridesBetween(from: Long, to: Long): List<OverrideEntity>

    @Query("DELETE FROM overrides WHERE `end` > :from AND start < :to")
    suspend fun deleteOverridesBetween(from: Long, to: Long)

    @Insert
    suspend fun insertOverride(o: OverrideEntity): Long

    @Query("SELECT * FROM mode_rules")
    fun observeRules(): Flow<List<ModeRuleEntity>>

    @Query("SELECT * FROM mode_rules")
    suspend fun rules(): List<ModeRuleEntity>

    @Insert
    suspend fun insertRule(r: ModeRuleEntity): Long

    @Query("DELETE FROM mode_rules WHERE id = :id")
    suspend fun deleteRule(id: Long)

    @Query("SELECT * FROM poi_names")
    fun observePoi(): Flow<List<PoiNameEntity>>

    @Query("SELECT * FROM poi_names")
    suspend fun poi(): List<PoiNameEntity>

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun putPoi(p: PoiNameEntity)

    /** 오래된 Google 장소 이름 지우기 */
    @Query("DELETE FROM poi_names WHERE source IN ('google', 'station') AND fetchedAt < :before")
    suspend fun purgeGooglePoi(before: Long): Int

    @Query("DELETE FROM poi_names WHERE source IN ('google', 'station')")
    suspend fun deleteGooglePoi(): Int

    @Query("SELECT * FROM mode_spans ORDER BY start")
    fun observeSpans(): Flow<List<ModeSpanEntity>>

    @Query("SELECT * FROM mode_spans WHERE `end` > :from AND start < :to ORDER BY start")
    suspend fun spansBetween(from: Long, to: Long): List<ModeSpanEntity>

    @Insert
    suspend fun insertSpan(s: ModeSpanEntity): Long

    @androidx.room.Update
    suspend fun updateSpan(s: ModeSpanEntity)

    @Query("DELETE FROM mode_spans WHERE id = :id")
    suspend fun deleteSpan(id: Long)

    // ── 내 차 주차 ──
    @Query("SELECT * FROM parkings ORDER BY parkedAt DESC")
    fun observeParkings(): Flow<List<ParkingEntity>>

    @Query("SELECT * FROM parkings WHERE parkedAt < :to AND (leftAt IS NULL OR leftAt > :from) ORDER BY parkedAt")
    suspend fun parkingsBetween(from: Long, to: Long): List<ParkingEntity>

    @Query("SELECT * FROM parkings WHERE leftAt IS NULL ORDER BY parkedAt DESC LIMIT 1")
    suspend fun openParking(): ParkingEntity?

    @Query("SELECT * FROM parkings WHERE id = :id")
    suspend fun parking(id: Long): ParkingEntity?

    @Insert
    suspend fun insertParking(p: ParkingEntity): Long

    @androidx.room.Update
    suspend fun updateParking(p: ParkingEntity)

    @Query("DELETE FROM parkings WHERE id = :id")
    suspend fun deleteParking(id: Long)

    @Query("SELECT * FROM floor_calibs")
    suspend fun floorCalibs(): List<FloorCalibEntity>

    @Insert
    suspend fun insertFloorCalib(c: FloorCalibEntity): Long

    @Query("DELETE FROM floor_calibs WHERE parkingId = :parkingId")
    suspend fun deleteFloorCalibFor(parkingId: Long)

    @Query("SELECT * FROM frozen_days WHERE day = :day")
    suspend fun frozen(day: String): FrozenDayEntity?

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun putFrozen(f: FrozenDayEntity)

    @Query("SELECT * FROM day_cache WHERE day = :day")
    suspend fun cached(day: String): DayCacheEntity?

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun putCache(c: DayCacheEntity)

    @Query("DELETE FROM day_cache")
    suspend fun clearCache()
}

@Database(
    entities = [PointEntity::class, PlaceEntity::class, OverrideEntity::class, ModeRuleEntity::class, PoiNameEntity::class, DayCacheEntity::class, ModeSpanEntity::class, ParkingEntity::class, FloorCalibEntity::class, FrozenDayEntity::class, HiddenPointEntity::class],
    version = 14,
    exportSchema = false,
)
abstract class AppDatabase : RoomDatabase() {
    abstract fun points(): PointDao
    abstract fun places(): PlaceDao
    abstract fun analysis(): AnalysisDao

    companion object {
        @Volatile private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "dottrace.db")
                .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14)
                .build()
                .also { instance = it }
        }

        /** 이동 수단 추정용 정보 추가 (기존 기록은 그대로 둔다) */
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE points ADD COLUMN activity INTEGER")
                db.execSQL("ALTER TABLE points ADD COLUMN wifi TEXT")
                db.execSQL("ALTER TABLE points ADD COLUMN transitWifi INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE points ADD COLUMN lostMs INTEGER")
            }
        }

        /** 내 장소(집·회사·자주 가는 곳) 추가 */
        private val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS places (" +
                        "id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, kind TEXT NOT NULL, name TEXT NOT NULL, " +
                        "lat REAL NOT NULL, lng REAL NOT NULL, radius REAL NOT NULL DEFAULT 150)"
                )
            }
        }

        /** 기록 출처(구글 타임라인 가져오기 구분) 추가 */
        private val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE points ADD COLUMN source INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** 정리 결과 저장, 사용자 수정, 학습 규칙, 지도 상호 이름 */
        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS overrides (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "start INTEGER NOT NULL, `end` INTEGER NOT NULL, mode TEXT, name TEXT)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_overrides_start ON overrides (start)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS mode_rules (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "startLat REAL NOT NULL, startLng REAL NOT NULL, endLat REAL NOT NULL, endLng REAL NOT NULL, mode TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS poi_names (`key` TEXT PRIMARY KEY NOT NULL, " +
                        "lat REAL NOT NULL, lng REAL NOT NULL, name TEXT NOT NULL)"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS day_cache (day TEXT PRIMARY KEY NOT NULL, " +
                        "pointCount INTEGER NOT NULL, lastTime INTEGER NOT NULL, data TEXT NOT NULL)"
                )
            }
        }

        /** 장소 이름 출처(Google)와 가져온 시각 */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE poi_names ADD COLUMN source TEXT NOT NULL DEFAULT 'map'")
                db.execSQL("ALTER TABLE poi_names ADD COLUMN fetchedAt INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE poi_names ADD COLUMN placeId TEXT")
            }
        }

        /** 이동 수단 학습에 경로 모양 추가 */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE mode_rules ADD COLUMN path TEXT")
                // 하루 분석 저장 형식이 바뀌었으므로 다시 분석
                db.execSQL("DELETE FROM day_cache")
            }
        }

        /** 탑승~하차 구간 */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS mode_spans (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "start INTEGER NOT NULL, `end` INTEGER NOT NULL, mode TEXT NOT NULL)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_mode_spans_start ON mode_spans (start)")
            }
        }

        /** 내 차 주차 기록과 건물별 층 학습 */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS parkings (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "parkedAt INTEGER NOT NULL, leftAt INTEGER, lat REAL NOT NULL, lng REAL NOT NULL, accuracy REAL, " +
                        "entryAt INTEGER, entryHpa REAL, parkHpa REAL, wifi TEXT, floorEst INTEGER, floorSource TEXT, " +
                        "floor INTEGER, zone TEXT, photo TEXT)"
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS index_parkings_parkedAt ON parkings (parkedAt)")
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS floor_calibs (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                        "lat REAL NOT NULL, lng REAL NOT NULL, floor INTEGER NOT NULL, deltaHpa REAL, wifi TEXT, " +
                        "parkingId INTEGER, createdAt INTEGER NOT NULL)"
                )
            }
        }

        /** 지난 날짜 판단 고정 */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS frozen_days (day TEXT PRIMARY KEY NOT NULL, " +
                        "pointCount INTEGER NOT NULL, frozenAt INTEGER NOT NULL, data TEXT NOT NULL)"
                )
            }
        }

        /** 주차 기압 측정 개수 */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE parkings ADD COLUMN entrySamples INTEGER")
                db.execSQL("ALTER TABLE parkings ADD COLUMN parkSamples INTEGER")
            }
        }

        /** 반 층 주차장 */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE places ADD COLUMN splitLevels INTEGER NOT NULL DEFAULT 0")
            }
        }

        /** 주차: 나올 때 기압 검증, 새로 검색한 와이파이 */
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE parkings ADD COLUMN exitAt INTEGER")
                db.execSQL("ALTER TABLE parkings ADD COLUMN exitHpa REAL")
                db.execSQL("ALTER TABLE parkings ADD COLUMN floorExit INTEGER")
                db.execSQL("ALTER TABLE parkings ADD COLUMN wifiScanned INTEGER")
            }
        }

        /** 튄 위치 점 숨기기 (기존 기록·고정본은 그대로 둔다) */
        private val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS `hidden_points` (`time` INTEGER NOT NULL, PRIMARY KEY(`time`))")
            }
        }
    }
}
