package com.dji.fireops

import com.dji.fireops.domain.model.AppConfig
import com.dji.fireops.domain.model.AppError
import com.dji.fireops.domain.model.AppResult
import com.dji.fireops.domain.model.RelativeHeightMeters
import com.dji.fireops.domain.model.WaylineSpec
import com.dji.fireops.domain.model.Wgs84Point
import com.dji.fireops.feature.route.WpmzKmzGenerator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.Locale
import java.util.zip.ZipFile

class WpmzKmzGeneratorTest {

    private val p1 = Wgs84Point(34.2007035, 108.8206850)
    private val p2 = Wgs84Point(34.2059200, 108.8264100)

    @Test
    fun validateSpec_rejects_fewer_than_two_points_or_invalid_coords() {
        val base = WaylineSpec(
            orderId = "101",
            routeId = "R-1",
            routeName = "Test",
            waypoints = listOf(p1),
            flightHeight = RelativeHeightMeters(120.0),
            flightSpeedMps = 10.0,
            securityTakeOffHeight = RelativeHeightMeters(120.0),
            globalTransitionalSpeed = 10.0,
            globalRthHeight = RelativeHeightMeters(120.0),
            flyToWaylineMode = 0,
            finishAction = 0,
            rcLostBehavior = 0,
            rcLostAction = 0
        )
        assertEquals("KMZ_MIN_POINTS", (WpmzKmzGenerator.validateSpec(base) as? AppError.Validation)?.code)
        assertEquals(
            "KMZ_INVALID_COORD",
            (WpmzKmzGenerator.validateSpec(base.copy(waypoints = listOf(p1, Wgs84Point(0.0, 0.0)))) as? AppError.Validation)?.code
        )
    }

    @Test
    fun generateStandardWpmzArchive_writes_compliant_kmz_under_any_locale() {
        val previousLocale = Locale.getDefault()
        val tempDir = Files.createTempDirectory("fireops-kmz-test").toFile()
        Locale.setDefault(Locale.FRANCE)
        try {
            val cfg = AppConfig.DEFAULT
            val spec = WaylineSpec(
                orderId = "1829301",
                routeId = "R-1001",
                routeName = "秦岭巡检",
                waypoints = listOf(p1, p2),
                flightHeight = RelativeHeightMeters(120.0),
                flightSpeedMps = cfg.autoFlightSpeedMps,
                securityTakeOffHeight = RelativeHeightMeters(cfg.securityTakeOffHeightMeters),
                globalTransitionalSpeed = cfg.globalTransitionalSpeedMps,
                globalRthHeight = RelativeHeightMeters(cfg.globalRthHeightMeters),
                flyToWaylineMode = cfg.flyToWaylineMode,
                finishAction = cfg.finishAction,
                rcLostBehavior = cfg.rcLostBehavior,
                rcLostAction = cfg.rcLostAction
            )
            val kmzFile = tempDir.resolve("test_wayline.kmz")
            val res = WpmzKmzGenerator.generateStandardWpmzArchive(spec, kmzFile)
            assertTrue(res is AppResult.Success)
            assertTrue(kmzFile.exists() && kmzFile.length() > 0)

            ZipFile(kmzFile).use { zip ->
                val template = zip.getEntry("wpmz/template.kml")
                val waylines = zip.getEntry("wpmz/waylines.wpml")
                assertNotNull(template)
                assertNotNull(waylines)

                val wpml = zip.getInputStream(waylines).bufferedReader(Charsets.UTF_8).use { it.readText() }
                assertTrue(wpml.contains("<wpml:flyToWaylineMode>safely</wpml:flyToWaylineMode>"))
                assertTrue(wpml.contains("<wpml:finishAction>goHome</wpml:finishAction>"))
                assertTrue(wpml.contains("<wpml:exitOnRCLost>executeLostAction</wpml:exitOnRCLost>"))
                assertTrue(wpml.contains("<wpml:executeRCLostAction>goBack</wpml:executeRCLostAction>"))
                assertTrue(wpml.contains("<wpml:takeOffSecurityHeight>120.0</wpml:takeOffSecurityHeight>"))
                assertTrue(wpml.contains("<wpml:globalRTHHeight>120.0</wpml:globalRTHHeight>"))
                assertTrue(wpml.contains("<wpml:globalTransitionalSpeed>10.0</wpml:globalTransitionalSpeed>"))
                assertTrue(wpml.contains("<wpml:executeHeightMode>relativeToStartPoint</wpml:executeHeightMode>"))
                assertTrue(wpml.contains("108.82068500,34.20070350"))
            }

            // Also verify alternate enum mappings (pointToPoint + autoLand + hover)
            val altFile = tempDir.resolve("alt_wayline.kmz")
            val altRes = WpmzKmzGenerator.generateStandardWpmzArchive(
                spec.copy(flyToWaylineMode = 1, finishAction = 2, rcLostBehavior = 1, rcLostAction = 2),
                altFile
            )
            assertTrue(altRes is AppResult.Success)
            ZipFile(altFile).use { zip ->
                val wpml = zip.getInputStream(zip.getEntry("wpmz/waylines.wpml"))
                    .bufferedReader(Charsets.UTF_8).use { it.readText() }
                assertTrue(wpml.contains("<wpml:flyToWaylineMode>pointToPoint</wpml:flyToWaylineMode>"))
                assertTrue(wpml.contains("<wpml:finishAction>autoLand</wpml:finishAction>"))
                assertTrue(wpml.contains("<wpml:exitOnRCLost>goContinue</wpml:exitOnRCLost>"))
                assertTrue(wpml.contains("<wpml:executeRCLostAction>hover</wpml:executeRCLostAction>"))
            }
        } finally {
            Locale.setDefault(previousLocale)
            tempDir.deleteRecursively()
        }
    }
}
