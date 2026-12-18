package pt.carrismetropolitana.tracker

import android.Manifest
import android.annotation.SuppressLint
import android.content.ComponentCallbacks2
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.LocationComponentOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.expressions.Expression
import org.maplibre.android.style.layers.CircleLayer
import org.maplibre.android.style.layers.LineLayer
import org.maplibre.android.style.layers.Property
import org.maplibre.android.style.layers.PropertyFactory
import org.maplibre.android.style.layers.SymbolLayer
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Feature
import org.maplibre.geojson.FeatureCollection
import org.maplibre.geojson.LineString
import org.maplibre.geojson.Point
import kotlin.math.hypot

private const val DEFAULT_LAT = 38.7577
private const val DEFAULT_LON = -9.2360

/** Metro's network is downtown; the Carris Metropolitana default is far west of it. */
private const val METRO_DEFAULT_LAT = 38.7369
private const val METRO_DEFAULT_LON = -9.1424
private const val METRO_INITIAL_ZOOM = 12.5

/** Free, key-less vector tiles from OpenStreetMap data; its Liberty style ships 3D buildings. */
private const val STYLE_URL = "https://tiles.openfreemap.org/styles/liberty"

/**
 * What the map opens with when there is no network at startup.
 *
 * A blank background instead of a failed style request: the app's own routes, saved stops and
 * stations are local data and still draw on top. Glyphs are the same URL Liberty uses, so labels
 * work if they were cached.
 */
private const val FALLBACK_STYLE =
    """{"version":8,"glyphs":"https://tiles.openfreemap.org/fonts/{fontstack}/{range}.pbf",""" +
        """"sources":{},"layers":[{"id":"background","type":"background",""" +
        """"paint":{"background-color":"#E9E6E0"}}]}"""

/** Tilted on open so the map reads as 3D without the user having to discover the gesture. */
private const val INITIAL_PITCH = 50.0
private const val INITIAL_BEARING = -20.0

/** Metro station marker and label thresholds. */
private const val STATION_LABEL_MIN_ZOOM = 14.5
private const val MAX_STATION_NAME_CHARS = 24

/** Zoom used when framing saved stops, where they fill a reasonable part of the screen. */
private const val SAVED_STOPS_ZOOM = 13.5

/**
 * Zoom above which a bus dot also carries the name of the stop it is heading to.
 *
 * Much longer than a line number, so it needs more room before it stops being clutter.
 */
private const val STOP_NAME_MIN_ZOOM = 15.0

/** Stop names are truncated to this; the dots are small and text does not wrap. */
private const val MAX_STOP_NAME_CHARS = 20

/** Zoom for the first frame of the map. */
private const val INITIAL_ZOOM = 15.0

/** Drawn when a line has no usable colour. */
private const val FALLBACK_COLOR = "#888888"

/** The only font stack OpenFreeMap's Liberty style serves glyphs for; the default renders nothing. */
private val MAP_FONT = arrayOf("Noto Sans Regular")

/** Height of the hairline between the two providers' chips. Roughly a FilterChip's height. */
private val CHIP_DIVIDER_HEIGHT = 28.dp

/** Shown when the re-centre button is tapped before the location provider has a fix. */
private const val LOCATION_PENDING = "Ainda a obter a sua localização…"

private const val ROUTES_SOURCE = "routes"
private const val ROUTES_LAYER = "routes-line"
private const val STOPS_SOURCE = "saved-stops"
private const val STOPS_LAYER = "saved-stops-icon"
private const val STOPS_LABEL = "saved-stops-label"
private const val SAVED_STOP_ICON = "saved-stop-icon"
private const val STATIONS_SOURCE = "stations"
private const val STATIONS_LAYER = "stations-dot"
private const val STATIONS_LABEL = "stations-label"
private const val STATIONS_NAME = "stations-name"
private const val VEHICLES_SOURCE = "vehicles"
private const val VEHICLES_DOT = "vehicles-dot"
private const val VEHICLES_LABEL = "vehicles-label"
private const val VEHICLES_STOP = "vehicles-stop"

@Composable
fun MapScreen(state: AppState, padding: PaddingValues, network: String = "carris") {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    val allLines by state.lines.collectAsState()
    val allVehicles by state.vehicles.collectAsState()
    val lines = allLines.filter { state.isNetwork(it.id, network) }
    val vehicles = allVehicles.filter { state.isNetwork(it.lineId, network) }
    val shapes by state.shapes.collectAsState()
    val allSavedStops by state.stops.collectAsState()
    val stops = remember(allSavedStops, network) {
        allSavedStops.filter { state.networksOf(it.id).contains(network) }
    }
    val allStops by state.allStops.collectAsState()

    /**
     * Metro's asset has stations and line colours but no shapes, so the map draws the compact
     * network from the station coordinates themselves. Other networks already have geometry.
     */
    // Lint cannot see the assignment inside the branches; the producer sets value in both.
    @Suppress("ProduceStateDoesNotAssignValue")
    val metroStations by produceState(emptyList<StopInfo>(), network, lines) {
        if (network != PROVIDER_METRO) {
            value = emptyList()
        } else {
            MetroGtfs.ensureLoaded(context)
            val trackedIds = lines.map { it.id }.toSet()
            value = MetroGtfs.stops().filter { station -> station.lineIds.any { it in trackedIds } }
        }
    }

    /**
     * Filters by **short name**, not by route id.
     *
     * A rider-facing line can be several `route_id`s: 746 is `108_0` (Marquês Pombal - Estação
     * Damaia) and `108_3` (Rossio - Sul e Sueste). Filtering by route id would split one line
     * into two chips both labelled 746, and a tap would only ever show half of it.
     */
    var filter by remember { mutableStateOf<String?>(null) }

    /** Every route id belonging to the filtered short name; empty when unfiltered. */
    val filterIds = remember(lines, filter) {
        if (filter == null) emptySet() else lines.filter { it.shortName == filter }.map { it.id }.toSet()
    }
    var selectedId by remember { mutableStateOf<String?>(null) }
    val selected = remember(vehicles, selectedId) { vehicles.firstOrNull { it.id == selectedId } }

    // A card for a bus that the new filter no longer draws would be confusing.
    LaunchedEffect(filter) { selectedId = null }

    var hasLocationPermission by remember {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        )
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants -> hasLocationPermission = grants.values.any { it } }

    LaunchedEffect(Unit) {
        if (!hasLocationPermission) {
            permissionLauncher.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            )
        }
    }

    val density = context.resources.displayMetrics.density
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context)
    }
    var mapLibreMap by remember { mutableStateOf<MapLibreMap?>(null) }
    var mapStyle by remember { mutableStateOf<Style?>(null) }
    var framedOnce by remember { mutableStateOf(false) }
    var userMovedCamera by remember { mutableStateOf(false) }
    var savedMapState by rememberSaveable { mutableStateOf<Bundle?>(null) }

    val visibleVehicles = remember(vehicles, filter, filterIds) {
        if (filter == null) vehicles else vehicles.filter { it.lineId in filterIds }
    }

    /** Saved stops that have coordinates, for framing. */
    val savedPoints = remember(stops) {
        stops.mapNotNull { s ->
            val lat = s.lat
            val lon = s.lon
            if (lat == null || lon == null) null else LatLng(lat, lon)
        }
    }

    /**
     * What the frame button frames.
     *
     * Unfiltered, framing every vehicle across both networks zooms out to a scale where no
     * individual bus means anything. The user's own stops are the more meaningful anchor, so
     * that is the fallback.
     */
    val fitTargets = remember(filter, savedPoints, visibleVehicles) {
        if (filter != null) visibleVehicles.map { LatLng(it.lat, it.lon) } else savedPoints
    }
    val canFit = fitTargets.isNotEmpty()

    /**
     * Pulls the stop catalog in so saved stops can be given coordinates.
     *
     * Without this, stops saved before coordinates were recorded never got them, so the frame
     * button stayed permanently disabled on this tab.
     */
    LaunchedEffect(Unit) { state.ensureAllStops() }

    val lowMemory = remember(mapView) {
        object : ComponentCallbacks2 {
            override fun onLowMemory() = mapView.onLowMemory()

            @Suppress("DEPRECATION")
            override fun onTrimMemory(level: Int) {
                if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) mapView.onLowMemory()
            }
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
        }
    }

    DisposableEffect(lifecycleOwner, mapView) {
        mapView.onCreate(savedMapState)
        mapView.onStart()
        context.applicationContext.registerComponentCallbacks(lowMemory)
        // The observer is added while the activity is already resumed, so it will not receive
        // that first ON_RESUME; later ones come from the observer alone.
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            mapView.onResume()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> {
                    mapView.onPause()
                    // Saved on pause, which runs before the activity saves its state.
                    val out = Bundle()
                    mapView.onSaveInstanceState(out)
                    savedMapState = out
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            context.applicationContext.unregisterComponentCallbacks(lowMemory)
            mapView.onPause()
            mapView.onStop()
            mapView.onDestroy()
        }
    }

    LaunchedEffect(mapView) {
        mapView.getMapAsync { map ->
            mapLibreMap = map
            map.uiSettings.isRotateGesturesEnabled = true
            map.uiSettings.isTiltGesturesEnabled = true
            map.cameraPosition = CameraPosition.Builder()
                .target(
                    if (network == PROVIDER_METRO) LatLng(METRO_DEFAULT_LAT, METRO_DEFAULT_LON)
                    else LatLng(DEFAULT_LAT, DEFAULT_LON)
                )
                .zoom(if (network == PROVIDER_METRO) METRO_INITIAL_ZOOM else 12.0)
                .tilt(INITIAL_PITCH)
                .bearing(INITIAL_BEARING)
                .build()

            val styleBuilder = if (hasNetwork(context)) {
                Style.Builder().fromUri(STYLE_URL)
            } else {
                Style.Builder().fromJson(FALLBACK_STYLE)
            }
            map.setStyle(styleBuilder) { style ->
                style.addOverlayLayers(density)
                mapStyle = style
            }

            map.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE) {
                    userMovedCamera = true
                }
            }

            map.addOnMapClickListener { latLng ->
                val tap = map.projection.toScreenLocation(latLng)
                // The dot is small; a finger-sized box around the tap keeps it selectable.
                val slop = 22f * density
                val area = RectF(tap.x - slop, tap.y - slop, tap.x + slop, tap.y + slop)
                val nearest = map.queryRenderedFeatures(area, VEHICLES_DOT).minByOrNull { feature ->
                    val p = feature.geometry() as? Point
                    if (p == null) Float.MAX_VALUE else {
                        val screen = map.projection.toScreenLocation(
                            LatLng(p.latitude(), p.longitude())
                        )
                        hypot(screen.x - tap.x, screen.y - tap.y)
                    }
                }
                val id = nearest?.getStringProperty("vehicleId")
                if (id != null) {
                    selectedId = id
                    true
                } else {
                    false
                }
            }
        }
    }

    LaunchedEffect(hasLocationPermission, mapStyle, mapLibreMap) {
        val map = mapLibreMap ?: return@LaunchedEffect
        val style = mapStyle ?: return@LaunchedEffect
        if (hasLocationPermission) map.enableLocation(context, style)
    }

    /**
     * Frame the saved stops once, unless the user has already moved the map.
     *
     * Deliberately not the last known location: on a cold start that fix can be minutes old and
     * would centre the map where the user was. The location button uses the live component.
     */
    LaunchedEffect(mapStyle, mapLibreMap, savedPoints, userMovedCamera) {
        if (framedOnce || userMovedCamera || mapStyle == null) return@LaunchedEffect
        val map = mapLibreMap ?: return@LaunchedEffect
        if (savedPoints.isNotEmpty()) {
            map.fitTo(savedPoints, SAVED_STOPS_ZOOM)
            framedOnce = true
        }
    }

    // Shapes carry ~1 700 points each; rebuilding these on every poll was the map's frame cost.
    // Rebuilt only when the routes actually change.
    val routeFeatures = remember(shapes, lines, filter) {
        lines.filter { filter == null || it.shortName == filter }
            .mapNotNull { routeFeature(shapes[it.id].orEmpty(), it.color) }
    }
    val busColor = remember(lines) { lines.associate { it.id to it.color } }

    /**
     * Stop id to name, for the label under each bus dot.
     *
     * From the catalog, which the map tab already loads. It is a 12 700 stop list that arrives
     * from disk or the network, so this is empty for the first moments and the labels simply
     * appear once it does.
     */
    val stopNames = remember(allStops) { allStops.orEmpty().associate { it.id to it.name } }

    /** Live vehicles per rider-facing line, so a chip can say whether anything is running. */
    val busCount = remember(vehicles, lines) {
        vehicles.groupingBy { lines.shortNameOf(it.lineId) }.eachCount()
    }

    val vehicleFeatures = remember(visibleVehicles, busColor, lines, stopNames) {
        visibleVehicles.map { v ->
            vehicleFeature(
                vehicleId = v.id,
                lat = v.lat,
                lon = v.lon,
                color = busColor[v.lineId] ?: FALLBACK_COLOR,
                label = lines.displayNameOf(v.lineId),
                stopName = busSubtitle(v.stopId, stopNames, STOP_NAME_MIN_ZOOM)
            )
        }
    }

    // The saved-stop marker stays CARRIS-only, as it did when it drew a bus sign.
    val stopFeatures = remember(stops, network) {
        if (network != PROVIDER_CARRIS) emptyList() else stops.mapNotNull { s ->
            val lat = s.lat
            val lon = s.lon
            if (lat == null || lon == null) null else
                Feature.fromGeometry(Point.fromLngLat(lon, lat))
                    .apply { addStringProperty("name", s.name) }
        }
    }

    val stationFeatures = remember(metroStations, lines) {
        metroStations.map { station ->
            val color = station.lineIds.firstOrNull()
                ?.let { id -> lines.find { it.id == id }?.color } ?: FALLBACK_COLOR
            stationFeature(
                lat = station.lat,
                lon = station.lon,
                color = color,
                name = truncateStationName(station.name)
            )
        }
    }

    // AndroidView's update block runs on every recomposition (the clock ticks every second), so
    // pushing each source there re-parsed the same GeoJSON every second. These run only when the
    // remembered feature list for that source actually changes.
    LaunchedEffect(mapStyle, routeFeatures) { mapStyle?.setFeatures(ROUTES_SOURCE, routeFeatures) }
    LaunchedEffect(mapStyle, stopFeatures) { mapStyle?.setFeatures(STOPS_SOURCE, stopFeatures) }
    LaunchedEffect(mapStyle, stationFeatures) { mapStyle?.setFeatures(STATIONS_SOURCE, stationFeatures) }
    LaunchedEffect(mapStyle, vehicleFeatures) { mapStyle?.setFeatures(VEHICLES_SOURCE, vehicleFeatures) }

    MapLayout(
        padding = padding,
        filterRow = {
            LineFilterRow(lines = lines, busCount = busCount, filter = filter) { filter = it }
        }
    ) { mapModifier ->
        AndroidView(
            modifier = mapModifier,
            factory = { mapView }
        )

        Column(
            Modifier.align(Alignment.TopEnd).padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.End
        ) {
            MapControl(
                onClick = {
                    val map = mapLibreMap
                    if (map != null) {
                        if (filter == null) map.fitTo(fitTargets, SAVED_STOPS_ZOOM)
                        else map.fitTo(fitTargets, null)
                    }
                },
                enabled = canFit,
                contentDescription = if (filter == null) "Ver as minhas paragens" else "Ver autocarros da linha"
            ) {
                Icon(
                    Icons.Default.CenterFocusStrong,
                    contentDescription = null,
                    tint = if (canFit) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                )
            }
            if (hasLocationPermission) {
                MapControl(
                    onClick = {
                        val fix = mapLibreMap?.lastKnownFix()
                        if (fix == null) {
                            Toast.makeText(context, LOCATION_PENDING, Toast.LENGTH_SHORT).show()
                        } else {
                            mapLibreMap?.animateCamera(
                                CameraUpdateFactory.newLatLngZoom(
                                    LatLng(fix.latitude, fix.longitude),
                                    INITIAL_ZOOM
                                )
                            )
                        }
                    },
                    enabled = true,
                    contentDescription = "A minha localização"
                ) {
                    Icon(
                        Icons.Default.MyLocation,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }

        // Stacked rather than both pinned to BottomCenter: selecting a bus without location
        // permission used to draw the two cards on top of each other.
        Column(
            Modifier.align(Alignment.BottomCenter).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!hasLocationPermission) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Text(
                        "Ative a localização para se ver no mapa",
                        Modifier.padding(12.dp),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }

            selected?.let { bus ->
                // Collected here, not at the top of the screen: the clock is only needed for
                // this card, and reading it higher up recomposed the whole map every tick.
                val now by state.now.collectAsState()
                VehicleCard(
                    vehicle = bus,
                    lineColor = lines.find { it.id == bus.lineId }?.color ?: "#888888",
                    lineLabel = lines.displayNameOf(bus.lineId),
                    headsign = state.headsignOf(bus),
                    hint = state.hintFor(bus),
                    now = now,
                    onClose = { selectedId = null }
                )
            }
        }
    }
}

private fun hasNetwork(context: android.content.Context): Boolean {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return true
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

/**
 * Adds the app's own sources and layers on top of the basemap.
 *
 * Style sizes are already density-independent (the SDK applies the screen pixel ratio), so they
 * are plain dp-like values. [density] is only used to rasterise the saved-stop icon at screen
 * resolution, because `addImage` treats bitmap pixels as device pixels.
 */
private fun Style.addOverlayLayers(density: Float) {
    addSource(GeoJsonSource(ROUTES_SOURCE, FeatureCollection.fromFeatures(emptyList())))
    addLayer(
        LineLayer(ROUTES_LAYER, ROUTES_SOURCE).withProperties(
            PropertyFactory.lineColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.lineWidth(3f),
            PropertyFactory.lineCap(Property.LINE_CAP_ROUND),
            PropertyFactory.lineJoin(Property.LINE_JOIN_ROUND)
        )
    )

    addSource(GeoJsonSource(STOPS_SOURCE, FeatureCollection.fromFeatures(emptyList())))
    addImage(SAVED_STOP_ICON, savedStopIcon(density))
    addLayer(
        SymbolLayer(STOPS_LAYER, STOPS_SOURCE).withProperties(
            PropertyFactory.iconImage(SAVED_STOP_ICON),
            PropertyFactory.iconAnchor(Property.ICON_ANCHOR_BOTTOM),
            PropertyFactory.iconAllowOverlap(true),
            PropertyFactory.iconIgnorePlacement(true)
        )
    )
    addLayer(
        SymbolLayer(STOPS_LABEL, STOPS_SOURCE).withProperties(
            PropertyFactory.textField(Expression.get("name")),
            PropertyFactory.textFont(MAP_FONT),
            PropertyFactory.textSize(10f),
            PropertyFactory.textColor("#FFFFFF"),
            PropertyFactory.textHaloColor("#000000"),
            PropertyFactory.textHaloWidth(2f),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textOffset(arrayOf(0f, 1.2f)),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true)
        )
    )

    addSource(GeoJsonSource(STATIONS_SOURCE, FeatureCollection.fromFeatures(emptyList())))
    addLayer(
        CircleLayer(STATIONS_LAYER, STATIONS_SOURCE).withProperties(
            PropertyFactory.circleColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.circleRadius(7f),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(2f)
        )
    )
    addLayer(
        SymbolLayer(STATIONS_LABEL, STATIONS_SOURCE).withProperties(
            PropertyFactory.textField("M"),
            PropertyFactory.textFont(MAP_FONT),
            PropertyFactory.textSize(11f),
            PropertyFactory.textColor(Expression.toColor(Expression.get("glyph"))),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true)
        )
    )
    addLayer(
        SymbolLayer(STATIONS_NAME, STATIONS_SOURCE).withProperties(
            PropertyFactory.textField(Expression.get("name")),
            PropertyFactory.textFont(MAP_FONT),
            PropertyFactory.textSize(9f),
            PropertyFactory.textColor("#FFFFFF"),
            PropertyFactory.textHaloColor("#000000"),
            PropertyFactory.textHaloWidth(2f),
            PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
            PropertyFactory.textOffset(arrayOf(0f, 1.1f)),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true)
        ).also { it.setMinZoom(STATION_LABEL_MIN_ZOOM.toFloat()) }
    )

    addSource(GeoJsonSource(VEHICLES_SOURCE, FeatureCollection.fromFeatures(emptyList())))
    addLayer(
        CircleLayer(VEHICLES_DOT, VEHICLES_SOURCE).withProperties(
            PropertyFactory.circleColor(Expression.toColor(Expression.get("color"))),
            PropertyFactory.circleRadius(8f),
            PropertyFactory.circleStrokeColor("#FFFFFF"),
            PropertyFactory.circleStrokeWidth(1.5f)
        )
    )
    addLayer(
        SymbolLayer(VEHICLES_LABEL, VEHICLES_SOURCE).withProperties(
            PropertyFactory.textField(Expression.get("label")),
            PropertyFactory.textFont(MAP_FONT),
            // Still shown at every zoom, but smaller when far out so the numbers overlap less.
            PropertyFactory.textSize(
                Expression.interpolate(
                    Expression.linear(), Expression.zoom(),
                    Expression.stop(12, 7f),
                    Expression.stop(15, 9f)
                )
            ),
            PropertyFactory.textColor("#FFFFFF"),
            PropertyFactory.textHaloColor("#000000"),
            PropertyFactory.textHaloWidth(1f),
            PropertyFactory.textAllowOverlap(true),
            PropertyFactory.textIgnorePlacement(true)
        )
    )
    addLayer(
        SymbolLayer(VEHICLES_STOP, VEHICLES_SOURCE)
            .withFilter(Expression.has("stopName"))
            .withProperties(
                PropertyFactory.textField(Expression.get("stopName")),
                PropertyFactory.textFont(MAP_FONT),
                PropertyFactory.textSize(9f),
                PropertyFactory.textColor("#FFFFFF"),
                PropertyFactory.textHaloColor("#000000"),
                PropertyFactory.textHaloWidth(2f),
                PropertyFactory.textAnchor(Property.TEXT_ANCHOR_TOP),
                PropertyFactory.textOffset(arrayOf(0f, 1.4f)),
                PropertyFactory.textAllowOverlap(true),
                PropertyFactory.textIgnorePlacement(true)
            ).also { it.setMinZoom(STOP_NAME_MIN_ZOOM.toFloat()) }
    )
}

/**
 * The saved-stop sign: a red panel on a pointer, with a front-on bus.
 *
 * Rasterised at screen density because `Style.addImage` divides bitmap pixels by the device
 * pixel ratio; a density-sized bitmap therefore shows at its intended dp size.
 */
private fun savedStopIcon(density: Float): Bitmap {
    val halfW = 13f * density
    val halfH = 11f * density
    val pointerH = 7f * density
    val pointerW = 10f * density
    val pad = 2f * density

    val width = (halfW * 2 + pad * 2).toInt()
    // No bottom padding: the layer anchors the bitmap's bottom at the stop, so the pointer tip
    // must be exactly on that edge.
    val height = (halfH * 2 + pointerH + pad).toInt()
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)

    val cx = width / 2f
    val tipY = height.toFloat()
    val signBottom = tipY - pointerH
    val signTop = signBottom - halfH * 2

    val sign = Paint().apply { isAntiAlias = true; color = AndroidColor.parseColor("#C61D23") }
    val edge = Paint().apply {
        isAntiAlias = true
        style = Paint.Style.STROKE
        color = AndroidColor.WHITE
        strokeWidth = 2f * density
    }
    val glyph = Paint().apply { isAntiAlias = true; color = AndroidColor.WHITE }

    // Pointer first, so the panel's bottom edge covers its base.
    val pointer = Path().apply {
        moveTo(cx, tipY)
        lineTo(cx - pointerW / 2, signBottom + density)
        lineTo(cx + pointerW / 2, signBottom + density)
        close()
    }
    canvas.drawPath(pointer, sign)

    val corner = 3f * density
    val panel = RectF(cx - halfW, signTop, cx + halfW, signBottom)
    canvas.drawRoundRect(panel, corner, corner, sign)
    canvas.drawRoundRect(panel, corner, corner, edge)

    // A bus, front on: body, windscreen, two lights. Legible at 26 dp without detail.
    val bodyW = halfW * 1.05f
    val bodyH = halfH * 1.15f
    val bodyLeft = cx - bodyW / 2
    val bodyTop = signTop + halfH * 0.35f
    canvas.drawRoundRect(
        bodyLeft,
        bodyTop,
        bodyLeft + bodyW,
        bodyTop + bodyH,
        1.5f * density,
        1.5f * density,
        glyph
    )
    canvas.drawRect(
        bodyLeft + bodyW * 0.16f,
        bodyTop + bodyH * 0.14f,
        bodyLeft + bodyW * 0.84f,
        bodyTop + bodyH * 0.46f,
        sign
    )
    val lightR = bodyW * 0.13f
    val lightY = bodyTop + bodyH * 0.70f
    canvas.drawCircle(bodyLeft + bodyW * 0.26f, lightY, lightR, sign)
    canvas.drawCircle(bodyLeft + bodyW * 0.74f, lightY, lightR, sign)

    return bitmap
}

private fun Style.setFeatures(sourceId: String, features: List<Feature>) {
    getSourceAs<GeoJsonSource>(sourceId)?.setGeoJson(FeatureCollection.fromFeatures(features))
}

private val HEX_DIGITS = Regex("^[0-9a-fA-F]+$")

/**
 * Normalises an Android colour to the CSS form MapLibre understands, or grey.
 *
 * Android accepts `#RGB`, `#ARGB`, `#RRGGBB` and `#AARRGGBB`, with alpha **first**. MapLibre
 * follows CSS, where alpha is **last**, so the 4- and 8-digit forms are reordered rather than
 * passed through. One bad API value would otherwise drop that feature at render time.
 */
internal fun safeColor(color: String?): String {
    val hex = color?.trim()?.removePrefix("#") ?: return FALLBACK_COLOR
    if (hex.length !in setOf(3, 4, 6, 8) || !HEX_DIGITS.matches(hex)) return FALLBACK_COLOR
    val full = if (hex.length <= 4) hex.map { "$it$it" }.joinToString("") else hex
    return if (full.length == 8) "#" + full.substring(2) + full.substring(0, 2) else "#$full"
}

/** A dark glyph for light line colours, white otherwise. */
internal fun glyphColorFor(color: String): String {
    val hex = safeColor(color)
    val r = hex.substring(1, 3).toInt(16)
    val g = hex.substring(3, 5).toInt(16)
    val b = hex.substring(5, 7).toInt(16)
    val brightness = (r * 299 + g * 587 + b * 114) / 1000
    return if (brightness > 150) "#424242" else "#FFFFFF"
}

internal fun routeFeature(points: List<Pair<Double, Double>>, color: String): Feature? {
    if (points.size < 2) return null
    return Feature.fromGeometry(
        LineString.fromLngLats(points.map { (lat, lon) -> Point.fromLngLat(lon, lat) })
    ).apply { addStringProperty("color", safeColor(color)) }
}

internal fun vehicleFeature(
    vehicleId: String,
    lat: Double,
    lon: Double,
    color: String,
    label: String,
    stopName: String?
): Feature = Feature.fromGeometry(Point.fromLngLat(lon, lat)).apply {
    addStringProperty("vehicleId", vehicleId)
    addStringProperty("color", safeColor(color))
    addStringProperty("label", label)
    stopName?.let { addStringProperty("stopName", it) }
}

internal fun stationFeature(
    lat: Double,
    lon: Double,
    color: String,
    name: String
): Feature = Feature.fromGeometry(Point.fromLngLat(lon, lat)).apply {
    addStringProperty("color", safeColor(color))
    addStringProperty("glyph", glyphColorFor(color))
    addStringProperty("name", name)
}

@SuppressLint("MissingPermission")
private fun MapLibreMap.enableLocation(context: android.content.Context, style: Style) {
    val component = locationComponent
    component.activateLocationComponent(
        LocationComponentActivationOptions.builder(context, style)
            .locationComponentOptions(LocationComponentOptions.builder(context).build())
            .useDefaultLocationEngine(true)
            .build()
    )
    component.isLocationComponentEnabled = true
    component.cameraMode = CameraMode.NONE
    component.renderMode = RenderMode.COMPASS
}

@SuppressLint("MissingPermission")
private fun MapLibreMap.lastKnownFix(): android.location.Location? =
    if (locationComponent.isLocationComponentActivated) {
        locationComponent.lastKnownLocation
    } else {
        null
    }

private fun truncateStationName(name: String): String {
    val trimmed = name.trim()
    return if (trimmed.length <= MAX_STATION_NAME_CHARS) trimmed
    else trimmed.take(MAX_STATION_NAME_CHARS - 1).trimEnd() + "."
}

/**
 * The map tab's frame: the filter row on top, the map filling everything else.
 *
 * Split out of [MapScreen] so the layout itself can be measured in a test. 1.3.0 shipped a
 * layout bug here — the chip row claimed the full available height and left the map a strip —
 * that all 34 unit tests passed straight through.
 *
 * `map` is a [BoxScope] receiver so callers can `align` controls over the map.
 */
@Composable
internal fun MapLayout(
    padding: PaddingValues,
    filterRow: @Composable () -> Unit,
    map: @Composable BoxScope.(Modifier) -> Unit
) {
    Column(Modifier.fillMaxSize().padding(padding)) {
        filterRow()
        Box(Modifier.weight(1f).clipToBounds()) {
            map(Modifier.fillMaxSize())
        }
    }
}

/** Test tag on the line filter row, so its measured height can be asserted. */
internal const val FILTER_ROW_TAG = "filterRow"

/**
 * Horizontal line filter, one chip per rider-facing line.
 *
 * Kept separate from [MapLayout] so a test can render the row on its own and assert it stays
 * chip-sized rather than growing to fill its parent.
 */
@Composable
internal fun LineFilterRow(
    lines: List<LineInfo>,
    busCount: Map<String, Int>,
    filter: String?,
    onFilter: (String?) -> Unit
) {
    val filterLines = remember(lines) { lines.distinctBy { it.shortName } }

    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .testTag(FILTER_ROW_TAG),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        FilterChip(selected = filter == null, onClick = { onFilter(null) }, label = { Text("Todas") })

        var lastProvider: String? = null
        filterLines.forEach { line ->
            // Carris Metropolitana and CARRIS lines are different networks; without a break
            // between them the chip row reads as one arbitrary list.
            val provider = line.id.substringBefore(':')
            if (lastProvider != null && provider != lastProvider) {
                // A fixed height, deliberately not fillMaxHeight: inside a Row that asks for the
                // full available height, which made the chip row itself full-screen and left
                // the map a strip underneath it.
                Box(
                    Modifier
                        .height(CHIP_DIVIDER_HEIGHT)
                        .width(1.dp)
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
                )
            }
            lastProvider = provider

            val count = busCount[line.shortName] ?: 0
            val label = displayLineName(line)
            Box(Modifier.alpha(if (count == 0) 0.45f else 1f)) {
                FilterChip(
                    selected = filter == line.shortName,
                    onClick = { onFilter(if (filter == line.shortName) null else line.shortName) },
                    label = { Text(if (count == 0) label else "$label · $count") },
                    leadingIcon = {
                        Box(
                            Modifier.size(12.dp).background(
                                Color(AndroidColor.parseColor(line.color)),
                                RoundedCornerShape(4.dp)
                            )
                        )
                    }
                )
            }
        }
    }
}

/**
 * The name of the stop a bus is heading to, for drawing under its dot, or null.
 *
 * `stop_id` in both feeds is exactly that: the stop the bus is at when stopped, and the one it
 * is travelling towards otherwise.
 *
 * Pure and separate from the map so the decision can be tested without a map. Returns null
 * rather than a blank when there is no stop id, no name for it, the map is not zoomed in far
 * enough for text to fit, or the catalog has not loaded yet.
 */
fun busSubtitle(
    stopId: String?,
    stopNames: Map<String, String>,
    zoom: Double
): String? {
    if (zoom < STOP_NAME_MIN_ZOOM) return null
    val name = stopId?.let { stopNames[it] }?.trim().orEmpty()
    if (name.isEmpty()) return null
    return if (name.length <= MAX_STOP_NAME_CHARS) name
    else name.take(MAX_STOP_NAME_CHARS - 1).trimEnd() + "…"
}

/** A raised map control button. */
@Composable
private fun MapControl(
    onClick: () -> Unit,
    enabled: Boolean,
    contentDescription: String,
    content: @Composable () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        shadowElevation = 3.dp
    ) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            // On the button rather than the icon: the icon passes null so the button owns the
            // single announcement.
            modifier = Modifier
                .size(44.dp)
                .semantics { this.contentDescription = contentDescription }
        ) {
            content()
        }
    }
}

/**
 * Frame [points] on screen.
 *
 * [fixedZoom] pins the zoom instead of fitting the box, for the saved-stops case where the
 * stops are close together and fitting them would zoom in absurdly far.
 */
private fun MapLibreMap.fitTo(points: List<LatLng>, fixedZoom: Double?): Boolean {
    if (points.isEmpty()) return false
    if (fixedZoom != null || points.size == 1) {
        animateCamera(CameraUpdateFactory.newLatLngZoom(points.first(), fixedZoom ?: INITIAL_ZOOM))
        return true
    }
    val bounds = LatLngBounds.Builder().apply { points.forEach { include(it) } }.build()
    animateCamera(CameraUpdateFactory.newLatLngBounds(bounds, 64))
    return true
}

private fun Vehicle.statusLabel(): String = when (status) {
    "STOPPED_AT" -> "parado na paragem"
    "INCOMING_AT" -> "a chegar"
    "IN_TRANSIT_TO" -> "em circulação"
    else -> status.lowercase()
}

@Composable
private fun VehicleCard(
    vehicle: Vehicle,
    lineColor: String,
    lineLabel: String,
    headsign: String?,
    hint: BusStopHint,
    now: Long,
    modifier: Modifier = Modifier,
    onClose: () -> Unit
) {
    Card(modifier = modifier, colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
        Row(
            Modifier.fillMaxWidth().padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            LineBadge(label = lineLabel, color = lineColor)
            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                // The destination is the header, always: it is what identifies the bus, and it
                // is the one thing that differs between two buses of the same line. Anything
                // else is a detail underneath.
                Text(
                    headsign ?: vehicle.statusLabel(),
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                when (hint) {
                    is BusStopHint.Arriving -> Text(
                        "${hint.stopName} · ${Schedule.countdown(now + hint.seconds, now)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    BusStopHint.None -> Unit
                }

                // Carris Metropolitana reports a speed; CARRIS publishes no speed field, so its
                // number is derived from successive positions and is labelled as such rather
                // than presented as a reading. It is absent until two polls have been seen, and
                // below 8 m of movement, which is honest rather than showing a stale guess.
                if (vehicle.speed > 0) {
                    val reported = vehicle.lineId.startsWith("$PROVIDER_CM:")
                    Text(
                        if (reported) "${vehicle.speed} km/h" else "${vehicle.speed} km/h · estimado",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
            }
            IconButton(onClick = onClose) {
                Icon(Icons.Default.Close, contentDescription = "Fechar", tint = Color.Gray)
            }
        }
    }
}
