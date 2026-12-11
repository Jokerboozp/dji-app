package com.dji.fireops

import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.feature.route.GeoJsonRouteParser
import com.dji.fireops.feature.route.KmlRouteSerializer
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GeoJsonAndKmlCodecTest {

    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    private val parser = GeoJsonRouteParser(json)
    private val kmlSerializer = KmlRouteSerializer()

    @Test
    fun parses_linestring_polygon_point_and_feature_collection() {
        val lineGeo = """{"type":"LineString","coordinates":[[108.82,34.20],[108.83,34.21]]}"""
        val lineRes = parser.parseWaypoints(lineGeo)
        assertTrue(lineRes is AppResult.Success)
        assertEquals(2, (lineRes as AppResult.Success).data.size)

        val polyGeo = """{"type":"Feature","geometry":{"type":"Polygon","coordinates":[[[108.81,34.20],[108.82,34.21],[108.83,34.20],[108.81,34.20]]]}}"""
        val polyRes = parser.parseWaypoints(polyGeo)
        assertTrue(polyRes is AppResult.Success)
        assertEquals(4, (polyRes as AppResult.Success).data.size)

        val ptGeo = """{"type":"FeatureCollection","features":[{"type":"Feature","geometry":{"type":"Point","coordinates":[108.85,34.22]}}]}"""
        val ptRes = parser.parseWaypoints(ptGeo)
        assertTrue(ptRes is AppResult.Success)
        assertEquals(34.22, (ptRes as AppResult.Success).data.first().latitude, 1e-6)
    }

    @Test
    fun rejects_empty_or_corrupt_geojson() {
        assertTrue(parser.parseWaypoints("").isFailure())
        assertTrue(parser.parseWaypoints("{not-json").isFailure())
        assertTrue(parser.parseWaypoints("""{"type":"LineString","coordinates":[]}""").isFailure())
    }

    @Test
    fun generates_valid_wgs84_kml_with_escaped_xml() {
        val pts = listOf(Wgs84Point(34.2007035, 108.8206850), Wgs84Point(34.2059, 108.8264))
        val kml = kmlSerializer.toKmlString("Route <A&B>", pts, 150.0)
        assertTrue(kml.contains("<name>Route &lt;A&amp;B&gt;</name>"))
        assertTrue(kml.contains("108.82068500,34.20070350,150.0"))
        assertTrue(kml.contains("<name>WP2</name>"))
    }

    @Test
    fun waypoint_list_helpers_reverse_insert_and_remove_safely() {
        val a = Wgs84Point(34.200, 108.820)
        val b = Wgs84Point(34.201, 108.821)
        val c = Wgs84Point(34.202, 108.822)

        assertEquals(listOf(c, b, a), kmlSerializer.reverseWaypoints(listOf(a, b, c)))
        assertEquals(listOf(a, c), kmlSerializer.removeWaypointAt(listOf(a, b, c), 1))
        assertEquals(listOf(a, b, c), kmlSerializer.removeWaypointAt(listOf(a, b, c), 9))

        val mid = Wgs84Point(34.2015, 108.8215)
        assertEquals(listOf(a, mid, b), kmlSerializer.insertWaypointAt(listOf(a, b), 1, mid))
        assertEquals(listOf(a, b), kmlSerializer.insertWaypointAt(listOf(a, b), 1, Wgs84Point(0.0, 0.0)))
    }

    @Test
    fun writeKmlFile_validates_points_and_writes_utf8_file() {
        val tempDir = java.nio.file.Files.createTempDirectory("fireops-kml-test").toFile()
        try {
            val tooShort = kmlSerializer.writeKmlFile(tempDir, "101", "Short", listOf(Wgs84Point(34.20, 108.82)))
            assertTrue(tooShort.isFailure())

            val invalid = kmlSerializer.writeKmlFile(
                tempDir,
                "101",
                "Bad",
                listOf(Wgs84Point(34.20, 108.82), Wgs84Point(0.0, 0.0))
            )
            assertTrue(invalid.isFailure())

            val ok = kmlSerializer.writeKmlFile(
                tempDir,
                "101",
                "Qinling Route",
                listOf(Wgs84Point(34.2007035, 108.8206850), Wgs84Point(34.2059, 108.8264)),
                altitudeMeters = 135.0
            )
            assertTrue(ok is AppResult.Success)
            val file = (ok as AppResult.Success).data
            assertTrue(file.exists() && file.name.endsWith(".kml"))
            val text = file.readText(Charsets.UTF_8)
            assertTrue(text.contains("<LineString>"))
            assertTrue(text.contains("108.82068500,34.20070350,135.0"))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private fun <T> AppResult<T>.isFailure() = this is AppResult.Failure
}
