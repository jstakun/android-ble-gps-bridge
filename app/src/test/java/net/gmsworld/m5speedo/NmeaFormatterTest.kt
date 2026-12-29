package net.gmsworld.m5speedo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class NmeaFormatterTest {

    @Test
    fun formatsNorthEastGnrMcWithValidChecksum() {
        val ts = Instant.parse("2026-12-29T12:35:19Z").toEpochMilli()
        val sentence = NmeaFormatter.formatGnrMc(
            latitude = 52.2297,
            longitude = 21.0122,
            speedMps = 25.0f, // 90.0 km/h
            bearingDeg = 84.4f,
            timestampMs = ts,
        )

        assertTrue(sentence.startsWith("\$GNRMC,123519.00,A,5213.7820,N,02100.7320,E,"))
        assertTrue(sentence.endsWith("\r\n"))

        val trimmed = sentence.trim()
        val star = trimmed.indexOf('*')
        val body = trimmed.substring(1, star)
        val expectedChecksum = NmeaFormatter.computeChecksum(body)
        assertEquals(expectedChecksum, trimmed.substring(star + 1))
    }

    @Test
    fun formatsSouthWestHemispheresCorrectly() {
        val (lat, latHemi) = NmeaFormatter.formatCoordinate(-33.8688, isLatitude = true)
        val (lon, lonHemi) = NmeaFormatter.formatCoordinate(-151.2093, isLatitude = false)
        assertEquals("S", latHemi)
        assertEquals("W", lonHemi)
        assertTrue(lat.startsWith("3352."))
        assertTrue(lon.startsWith("15112."))
    }
}
