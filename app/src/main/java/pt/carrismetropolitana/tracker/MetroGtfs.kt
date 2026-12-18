package pt.carrismetropolitana.tracker

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

object MetroGtfs {

    private const val LINES = "metro_lines"
    private const val TIMES = "metro_times"

    @Volatile
    private var linesJson: JSONObject? = null

    @Volatile
    private var timesJson: JSONObject? = null
    private val loadLock = Mutex()

    suspend fun ensureLoaded(context: Context) = withContext(Dispatchers.IO) {
        if (linesJson != null) return@withContext
        loadLock.withLock {
            if (linesJson == null) {
                val res = context.resources
                val linesId = res.getIdentifier(LINES, "raw", context.packageName)
                val timesId = res.getIdentifier(TIMES, "raw", context.packageName)
                val times = JSONObject(res.openRawResource(timesId).bufferedReader().use { it.readText() })
                val lines = JSONObject(res.openRawResource(linesId).bufferedReader().use { it.readText() })
                // Times first: readers guard on linesJson, so seeing it means times is set too.
                timesJson = times
                linesJson = lines
            }
        }
    }

    suspend fun allRoutes(): List<LineInfo> = withContext(Dispatchers.IO) {
        val json = linesJson ?: return@withContext emptyList()
        val arr = json.getJSONArray("routes")
        (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            LineInfo(
                id = nsId(PROVIDER_METRO, o.getString("id")),
                shortName = o.getString("shortName"),
                longName = o.optString("longName"),
                color = o.optString("color", "#1F5FA9"),
                patternIds = o.getJSONArray("patternIds").let { a -> (0 until a.length()).map { j -> nsId(PROVIDER_METRO, a.getString(j)) } }
            )
        }
    }


    suspend fun pattern(id: String): PatternInfo? = withContext(Dispatchers.IO) {
        if (linesJson == null) return@withContext null
        val bare = bareOf(id)
        val arr = linesJson!!.getJSONArray("patterns")
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.getString("id") != bare) continue
            val stopsArr = o.getJSONArray("stops")
            val stops = (0 until stopsArr.length()).map { j ->
                val s = stopsArr.getJSONObject(j)
                PatternStop(
                    stopId = s.getString("stopId"),
                    sequence = s.getInt("sequence"),
                    km = s.getDouble("km"),
                    times = s.optJSONArray("times")?.let { t -> (0 until t.length()).map { t.getInt(it) } }.orEmpty()
                )
            }
            return@withContext PatternInfo(
                id = nsId(PROVIDER_METRO, o.getString("id")),
                lineId = nsId(PROVIDER_METRO, o.getString("lineId")),
                headsign = o.optString("headsign"),
                shapeId = null,
                validOn = o.optJSONArray("validOn")?.let { a ->
                    (0 until a.length()).map { a.getString(it) }.toSet()
                }.orEmpty(),
                stops = stops
            )
        }
        null
    }

    /**
     * Metro's asset has no shape geometry, only platform coordinates. A pattern's stop order is
     * enough for a map line: join the stations in order. The bundle is small (4 lines), so no
     * caching is needed.
     */
    suspend fun shape(context: Context, shapeId: String): List<Pair<Double, Double>> = withContext(Dispatchers.IO) {
        if (linesJson == null) ensureLoaded(context)
        val bare = bareOf(shapeId)
        val patternsArr = linesJson?.getJSONArray("patterns") ?: return@withContext emptyList()
        var pattern: JSONObject? = null
        for (i in 0 until patternsArr.length()) {
            val candidate = patternsArr.getJSONObject(i)
            if (candidate.getString("id") == bare) {
                pattern = candidate
                break
            }
        }
        val coords = rawStops().associate { it.id to (it.lat to it.lon) }
        val stops = pattern?.optJSONArray("stops") ?: return@withContext emptyList()
        (0 until stops.length()).mapNotNull { i ->
            coords[stops.getJSONObject(i).getString("stopId")]
        }
    }

    suspend fun vehicles(): List<Vehicle> = emptyList()

    suspend fun scheduledArrivals(context: Context, stopId: String, nowUnix: Long, limit: Int = 6): List<Arrival> = withContext(Dispatchers.IO) {
        if (linesJson == null) ensureLoaded(context)
        val timesRoot = timesJson!!.getJSONObject("stops")
        val platforms = platformsOf(stopId)
        if (platforms.none { timesRoot.has(it) }) return@withContext emptyList()
        val patternsArr = linesJson!!.getJSONArray("patterns")
        val midnight = java.util.Calendar.getInstance().apply {
            timeInMillis = nowUnix * 1000
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis / 1000

        val out = ArrayList<Arrival>()
        val today = Timetable.today(nowUnix)
        val day = Timetable.dayName(nowUnix)
        val yesterdayUnix = nowUnix - 86_400
        val yesterdayDate = Timetable.today(yesterdayUnix)
        val yesterdayDay = Timetable.dayName(yesterdayUnix)
        for (platform in platforms) {
            if (!timesRoot.has(platform)) continue
            val perPattern = timesRoot.getJSONObject(platform)
            for (i in 0 until patternsArr.length()) {
                val o = patternsArr.getJSONObject(i)
                val pid = o.getString("id")
                if (!perPattern.has(pid)) continue
                val valid = o.optJSONArray("validOn")
                // No date list means every day, so yesterday's service counts too.
                var runsToday = valid == null || valid.length() == 0
                var runsYesterday = runsToday
                if (valid != null && valid.length() > 0) {
                    for (k in 0 until valid.length()) {
                        val v = valid.getString(k)
                        if (v == today || v == day) runsToday = true
                        if (v == yesterdayDate || v == yesterdayDay) runsYesterday = true
                    }
                }
                val offsets = ArrayList<Int>(2)
                if (runsToday) offsets += 0
                if (runsYesterday) offsets += -1440
                if (offsets.isEmpty()) continue
                val minutes = perPattern.getJSONArray(pid)
                val stopsArr = o.getJSONArray("stops")
                var hasStop = false
                for (j in 0 until stopsArr.length()) if (stopsArr.getJSONObject(j).getString("stopId") == platform) { hasStop = true; break }
                if (!hasStop) continue
                for (offset in offsets) {
                    for (j in 0 until minutes.length()) {
                        val m = minutes.getInt(j)
                        // The -1440 pass is only for after-midnight trips of yesterday's service.
                        if (offset < 0 && m < 1440) continue
                        val at = midnight + (m + offset) * 60L
                        if (at < nowUnix - 30) continue
                        out += Arrival(
                            lineId = nsId(PROVIDER_METRO, o.getString("lineId")),
                            headsign = o.optString("headsign"),
                            patternId = nsId(PROVIDER_METRO, pid),
                            scheduledUnix = at,
                            estimatedUnix = null,
                            observedUnix = null,
                            predicted = false
                        )
                    }
                }
            }
        }
        // Limit per line and direction, not overall: a busy direction at an interchange must
        // not crowd the other out before `Timetable.select` gets to group them. Drop rows the
        // user cannot tell apart: same line, direction and minute from two service variants.
        out.distinctBy { Triple(it.lineId, it.headsign, it.scheduledUnix) }
            .groupBy { it.lineId to it.headsign }
            .values
            .flatMap { group -> group.sortedBy { it.scheduledUnix }.take(limit) }
            .sortedBy { it.scheduledUnix }
    }

    /**
     * Every station, with one entry per name rather than one per platform.
     *
     * Metro's GTFS gives an interchange a parent station (no line ids) plus a stop per platform,
     * so Alameda arrives as AM, AM1, AM2, AM3 and AM4. Returning those raw made the picker show
     * five "Alameda" rows, and saving the parent produced a card with no times.
     */
    fun stops(): List<StopInfo> = mergeMetroStations(rawStops())

    /** True for a platform too, so saved stops from before the merge still resolve their network. */
    fun hasStop(id: String, name: String): Boolean {
        val bare = bareOf(id)
        return rawStops().any { it.id == bare && it.name == name }
    }

    private fun rawStops(): List<StopInfo> {
        val arr = linesJson?.getJSONArray("stops") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            StopInfo(
                id = o.getString("id"),
                name = o.getString("name"),
                lat = o.getDouble("lat"),
                lon = o.getDouble("lon"),
                lineIds = o.getJSONArray("lineIds").let { a -> (0 until a.length()).map { a.getString(it) }.map { nsId(PROVIDER_METRO, it) } }
            )
        }
    }

    /** Platform stop ids that make up the station the user picked. */
    private fun platformsOf(stopId: String): Set<String> {
        val all = rawStops()
        val bare = bareOf(stopId)
        val station = all.firstOrNull { it.id == bare } ?: return setOf(bare)
        return all.filter { it.name == station.name }.mapTo(LinkedHashSet()) { it.id }
    }

    fun excluded(): Set<String> = emptySet()
}

/**
 * One picker row per station; see [MetroGtfs.stops].
 *
 * shortcut: the bundled asset drops GTFS `parent_station`, so nearby stops with the same name
 * are treated as one station; switch to that column when it is available.
 */
internal fun mergeMetroStations(stops: List<StopInfo>): List<StopInfo> =
    stops.groupBy { it.name }.flatMap { (_, sameName) ->
        stationClusters(sameName).map { cluster ->
            val parent = cluster.firstOrNull { it.lineIds.isEmpty() } ?: cluster.first()
            parent.copy(lineIds = cluster.flatMap { it.lineIds }.distinct())
        }
    }

/** Same-name stops farther apart than this are different stations, not platforms. */
private const val SAME_STATION_METRES = 500.0

private fun stationClusters(stops: List<StopInfo>): List<List<StopInfo>> {
    val clusters = mutableListOf<MutableList<StopInfo>>()
    for (stop in stops) {
        val cluster = clusters.firstOrNull { group ->
            group.any { Eta.distanceMeters(it.lat, it.lon, stop.lat, stop.lon) <= SAME_STATION_METRES }
        }
        if (cluster == null) clusters += mutableListOf(stop) else cluster += stop
    }
    return clusters
}
