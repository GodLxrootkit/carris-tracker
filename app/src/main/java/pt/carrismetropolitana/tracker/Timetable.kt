package pt.carrismetropolitana.tracker

import java.util.Calendar
import java.util.TimeZone

/**
 * Scheduled departures derived from a pattern's own timetable.
 *
 * Carris Metropolitana's `/arrivals/by_stop` is a rolling window, and overnight it can be
 * entirely in the past: queried at 03:46 on 2026-10-12 it returned 196 entries — 188 from the
 * previous day and 8 from today up to 01:33 — and **none** in the future. Every one was then
 * filtered out and the stop read "Sem passagens previstas" even though the service day had not
 * started.
 *
 * `/patterns/{id}` carries the whole timetable in `trips[].schedule[]` together with `valid_on`,
 * and the app already downloads that payload at startup for its stop sequence and distances —
 * it was simply being discarded. Parsing it costs no extra network.
 */
object Timetable {

    /**
     * Scheduled departures at [stopId] from every pattern that runs on [date].
     *
     * Times come from `PatternStop.times`, in minutes since midnight; values past 1440 would
     * be after-midnight service, though the Carris Metropolitana API normalises those to
     * `00`–`02` instead of `24`–`26`, so they land on the following morning correctly.
     */
    fun arrivalsFromPatterns(
        patterns: Collection<PatternInfo>,
        stopId: String,
        nowUnix: Long,
        date: String,
        limit: Int = 6,
        zone: TimeZone = TimeZone.getDefault()
    ): List<Arrival> {
        val midnight = midnightUnix(nowUnix, date, zone)
        val day = dayName(nowUnix, zone)
        // A 24:xx departure belongs to the previous service day when seen after midnight.
        val previous = previousDate(date, zone)
        val previousDay = dayName(midnightUnix(nowUnix, previous, zone), zone)
        val out = ArrayList<Arrival>()
        for (pattern in patterns) {
            val offsets = ArrayList<Int>(2)
            if (pattern.runsOn(date, day)) offsets += 0
            if (pattern.runsOn(previous, previousDay)) offsets += -1440
            if (offsets.isEmpty()) continue
            val stop = pattern.stops.firstOrNull { it.stopId == stopId } ?: continue
            for (offset in offsets) {
                for (minute in stop.times) {
                    if (offset < 0 && minute < 1440) continue
                    val at = midnight + (minute + offset) * 60L
                    if (at < nowUnix - 30) continue
                    out += Arrival(
                        lineId = pattern.lineId,
                        headsign = pattern.headsign,
                        patternId = pattern.id,
                        scheduledUnix = at,
                        estimatedUnix = null,
                        observedUnix = null,
                        predicted = false
                    )
                }
            }
        }
        // Per line and destination, not overall: a stop served in both directions must keep
        // room for each of them.
        return out.groupBy { it.lineId to it.headsign }
            .values
            .flatMap { group -> group.sortedBy { it.scheduledUnix }.take(limit) }
            .sortedBy { it.scheduledUnix }
    }

    /**
     * Combines arrival sources, dropping the same departure listed twice.
     *
     * Exact match on line, pattern and scheduled second, not a fuzzy time window: both sources
     * derive from the same GTFS schedule, so the same bus carries the identical unix time in
     * each. A window would be wrong here — this network has genuinely distinct departures
     * 20-60 s apart (05:37:49 and 05:38:28 on line 716), and a 90 s window merged those two
     * buses into one.
     *
     * Earlier sources win, so a live arrival is never replaced by the timetable's copy.
     *
     * No size cap: this deduplicates, it does not choose. Deciding what the user sees is
     * [select]'s job, and it needs the full set to guarantee every tracked line is represented.
     * A cap here dropped three of the four lines at R Elias Garcia 103, where the four have
     * 445 departures between them and 1717 alone has 148 before 07:00.
     */
    fun merge(sources: List<List<Arrival>>): List<Arrival> {
        val sorted = sources.flatten().sortedBy { it.scheduledUnix }
        val seen = HashSet<String>()
        val kept = ArrayList<Arrival>()
        for (a in sorted) {
            if (!seen.add("${a.lineId}|${a.patternId}|${a.scheduledUnix}")) continue
            kept += a
        }
        return kept
    }

    /**
     * Picks what the user sees: the next [perLine] departures for every tracked line and
     * destination.
     *
     * Per line rather than a global cap, because a global one is wrong on this network: at
     * R Elias Garcia 103 the four lines have 445 departures between them and 1717 alone has
     * 148 before 07:00, so "soonest N overall" showed 1717 and nothing else.
     *
     * [lineKey] groups arrivals for one rider-facing line. It defaults to `lineId`, but the
     * app passes the short name because one line can be several route_ids — 746 is `108_0`
     * and `108_3` — and grouping by id would show four rows all badged 746.
     *
     * The app also includes the destination in the key, so a stop served in both directions
     * gives each direction its own allowance instead of letting the busier one take both rows.
     *
     * Pure, and separate from [AppState.upcoming] so it can be tested without a ViewModel.
     */
    fun select(
        arrivals: List<Arrival>,
        perLine: Int = 2,
        lineKey: (Arrival) -> String = { it.lineId }
    ): List<Arrival> {
        val soonestFirst = arrivals.sortedBy { it.effectiveUnix }
        return soonestFirst
            .groupBy(lineKey)
            .values
            .flatMap { it.take(perLine) }
            .sortedBy { it.effectiveUnix }
    }

    /** Line + destination; blank destinations still get their own group. */
    fun directionKey(lineKey: String, headsign: String): String =
        "$lineKey|${headsign.ifBlank { "-" }}"

    /** Today as `yyyyMMdd` in [zone], defaulting to the device's own. */
    fun today(nowUnix: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val c = Calendar.getInstance(zone).apply { timeInMillis = nowUnix * 1000 }
        return dateString(c)
    }

    /** The day before [date], same format. */
    fun previousDate(date: String, zone: TimeZone = TimeZone.getDefault()): String {
        val c = Calendar.getInstance(zone).apply {
            clear()
            set(date.substring(0, 4).toInt(), date.substring(4, 6).toInt() - 1, date.substring(6, 8).toInt())
            add(Calendar.DAY_OF_YEAR, -1)
        }
        return dateString(c)
    }

    /**
     * `yyyyMMdd` with ASCII digits.
     *
     * `Locale.US` is required: the default locale can use non-Latin digits, which then fail
     * `toInt()` and every date comparison.
     */
    private fun dateString(c: Calendar): String = "%04d%02d%02d".format(
        java.util.Locale.US,
        c.get(Calendar.YEAR),
        c.get(Calendar.MONTH) + 1,
        c.get(Calendar.DAY_OF_MONTH)
    )

    /**
     * Today's weekday as a lowercase English name. Metro's bundled asset stores weekdays this
     * way instead of exact dates, so it keeps working when the APK is not updated.
     */
    fun dayName(nowUnix: Long, zone: TimeZone = TimeZone.getDefault()): String {
        val c = Calendar.getInstance(zone).apply { timeInMillis = nowUnix * 1000 }
        return DAY_NAMES[c.get(Calendar.DAY_OF_WEEK) - 1]
    }

    private val DAY_NAMES = arrayOf(
        "sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday"
    )

    /** Start of [date] in [zone], as unix seconds. */
    fun midnightUnix(nowUnix: Long, date: String, zone: TimeZone = TimeZone.getDefault()): Long {
        // clear() before setting, and it matters: Calendar is lenient, so setting MONTH on a day
        // that does not exist in the target month rolls over first. From 31 March, asking for
        // February resolves set(MONTH, 1) to 3 March and then the day lands on 28 March - a 28-day
        // error that silently shifts every departure built on it. Only reachable if a caller ever
        // passes a date other than today, which is exactly why it is worth being correct for.
        val c = Calendar.getInstance(zone).apply {
            timeInMillis = nowUnix * 1000
            clear()
            set(date.substring(0, 4).toInt(), date.substring(4, 6).toInt() - 1, date.substring(6, 8).toInt())
        }
        return c.timeInMillis / 1000
    }
}

/**
 * The one calendar rule for every GTFS pattern, whether it came from the bundled JSON or the
 * parsed [PatternInfo]. [validOn] also carries the added dates of a `calendar_dates`-only
 * service, so an empty [validOn] means "no date-list restriction", not "always".
 */
internal fun serviceRunsOn(
    date: String,
    day: String,
    validOn: Set<String> = emptySet(),
    validFrom: String? = null,
    validTo: String? = null,
    validDays: Set<String> = emptySet(),
    validExcept: Set<String> = emptySet(),
    validAdd: Set<String> = emptySet(),
    dateOnly: Boolean = false
): Boolean {
    if (date in validExcept) return false
    if (date in validAdd) return true
    if (validFrom != null && date < validFrom) return false
    if (validTo != null && date > validTo) return false
    if (validDays.isNotEmpty() && day !in validDays) return false
    if (dateOnly) return date in validOn
    return validOn.isEmpty() || date in validOn || day in validOn
}

/** Whether [this] pattern runs on [date], a `yyyyMMdd` date in [day]'s week. */
fun PatternInfo.runsOn(date: String, day: String): Boolean = serviceRunsOn(
    date = date,
    day = day,
    validOn = validOn,
    validFrom = validFrom,
    validTo = validTo,
    validDays = validDays,
    validExcept = validExcept,
    validAdd = validAdd,
    dateOnly = dateOnly
)
