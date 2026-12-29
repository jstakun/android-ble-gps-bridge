package net.gmsworld.m5speedo

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.abs
import kotlin.math.floor

/**
 * Pure NMEA 0183 formatter producing ``$GNRMC`` sentences compatible with the
 * M5StickC Plus MicroPython ``gps_parser.py`` module.
 *
 * Always uses [Locale.US] so decimal points are never localized to commas.
 */
object NmeaFormatter {
    private const val MPS_TO_KNOTS = 1.9438444924406048

    private val timeFormatter = DateTimeFormatter.ofPattern("HHmmss", Locale.US)
        .withZone(ZoneOffset.UTC)
    private val dateFormatter = DateTimeFormatter.ofPattern("ddMMyy", Locale.US)
        .withZone(ZoneOffset.UTC)

    /** Compute standard NMEA XOR checksum across all ASCII bytes of [body]. */
    fun computeChecksum(body: String): String {
        var xor = 0
        for (ch in body) {
            xor = xor xor (ch.code and 0xFF)
        }
        return String.format(Locale.US, "%02X", xor)
    }

    /** Convert signed decimal degrees to NMEA ``ddmm.mmmm`` (lat) or ``dddmm.mmmm`` (lon). */
    fun formatCoordinate(decimalDegrees: Double, isLatitude: Boolean): Pair<String, String> {
        val hemisphere = if (isLatitude) {
            if (decimalDegrees >= 0.0) "N" else "S"
        } else {
            if (decimalDegrees >= 0.0) "E" else "W"
        }
        val absVal = abs(decimalDegrees)
        var deg = floor(absVal).toInt()
        var minutes = (absVal - deg) * 60.0
        if (minutes >= 59.99995) {
            deg += 1
            minutes = 0.0
        }
        val pattern = if (isLatitude) "%02d%07.4f" else "%03d%07.4f"
        val formatted = String.format(Locale.US, pattern, deg, minutes)
        return formatted to hemisphere
    }

    /**
     * Format a single GPS fix into a checksummed ``$GNRMC`` NMEA sentence
     * terminated with ``\r\n``.
     */
    fun formatGnrMc(
        latitude: Double,
        longitude: Double,
        speedMps: Float,
        bearingDeg: Float,
        timestampMs: Long,
    ): String {
        val instant = Instant.ofEpochMilli(timestampMs)
        val utcTime = timeFormatter.format(instant) + ".00"
        val utcDate = dateFormatter.format(instant)
        val (latStr, latHemi) = formatCoordinate(latitude, isLatitude = true)
        val (lonStr, lonHemi) = formatCoordinate(longitude, isLatitude = false)
        val knots = maxOf(0.0, speedMps.toDouble() * MPS_TO_KNOTS)
        val knotsStr = String.format(Locale.US, "%.2f", knots)
        val trackStr = String.format(Locale.US, "%.1f", bearingDeg.toDouble().coerceIn(0.0, 360.0))

        val body = "GNRMC,$utcTime,A,$latStr,$latHemi,$lonStr,$lonHemi,$knotsStr,$trackStr,$utcDate,,,A"
        val checksum = computeChecksum(body)
        return "\$$body*$checksum\r\n"
    }
}
