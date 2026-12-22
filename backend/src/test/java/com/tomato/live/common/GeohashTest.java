package com.tomato.live.common;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GeohashTest {

    @Test
    void encodesAndDecodesBangaloreCenterWithinCellPrecision() {
        double lat = 12.9716;
        double lng = 77.5946;
        String cell = Geohash.encode(lat, lng, 5);
        assertEquals(5, cell.length());

        double[] center = Geohash.decodeCenter(cell);
        assertTrue(GeoUtils.haversineKm(lat, lng, center[0], center[1]) < 4.0);
    }

    @Test
    void nearbyPointsShareCellAndDistantPointsDiffer() {
        String a = Geohash.encode(12.9716, 77.5946, 5);
        String b = Geohash.encode(12.9720, 77.5950, 5);
        String distant = Geohash.encode(13.1000, 77.7500, 5);
        assertEquals(a, b);
        assertNotEquals(a, distant);
    }
}
