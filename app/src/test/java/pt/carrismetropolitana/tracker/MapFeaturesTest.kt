package pt.carrismetropolitana.tracker

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.maplibre.geojson.Point

class MapFeaturesTest {

    @Test
    fun vehicleFeatureCarriesItsPropertiesAndPosition() {
        val feature = vehicleFeature(
            vehicleId = "v1",
            lat = 38.7577,
            lon = -9.2360,
            color = "#005EB8",
            label = "1707",
            stopName = "Algés"
        )

        assertEquals("v1", feature.getStringProperty("vehicleId"))
        assertEquals("#005EB8", feature.getStringProperty("color"))
        assertEquals("1707", feature.getStringProperty("label"))
        assertEquals("Algés", feature.getStringProperty("stopName"))

        val point = feature.geometry() as Point
        assertEquals(38.7577, point.latitude(), 1e-9)
        assertEquals(-9.2360, point.longitude(), 1e-9)
    }

    @Test
    fun missingStopNameIsSimplyAbsent() {
        val feature = vehicleFeature("v1", 38.7, -9.2, "#005EB8", "1707", null)
        assertNull(feature.getStringProperty("stopName"))
    }

    @Test
    fun invalidColorFallsBackToGrey() {
        assertEquals("#888888", safeColor(null))
        assertEquals("#888888", safeColor(""))
        assertEquals("#888888", safeColor("#GGGGGG"))
        assertEquals("#005EB8", safeColor("#005EB8"))
    }

    /** Android takes alpha first; MapLibre follows CSS and takes it last. */
    @Test
    fun shortAndAlphaColorsAreNormalised() {
        assertEquals("#FF0000", safeColor("#F00"))
        assertEquals("#FF000080", safeColor("#80FF0000"))
        assertEquals("#FF000088", safeColor("#8F00"))
    }

    @Test
    fun lightLineColorsGetADarkGlyph() {
        assertEquals("#424242", glyphColorFor("#FFD100"))
        assertEquals("#FFFFFF", glyphColorFor("#005EB8"))
    }

    @Test
    fun routeNeedsAtLeastTwoPoints() {
        assertNull(routeFeature(listOf(38.7 to -9.1), "#005EB8"))
        val feature = routeFeature(listOf(38.7 to -9.1, 38.8 to -9.2), "#005EB8")
        assertNotNull(feature)
        assertEquals("#005EB8", feature!!.getStringProperty("color"))
    }
}
