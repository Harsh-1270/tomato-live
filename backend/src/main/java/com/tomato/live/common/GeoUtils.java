package com.tomato.live.common;

public final class GeoUtils {

    private static final double EARTH_RADIUS_KM = 6371.0088;

    private GeoUtils() {}

    public static double haversineKm(double lat1, double lng1, double lat2, double lng2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLng = Math.toRadians(lng2 - lng1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLng / 2) * Math.sin(dLng / 2);
        double c = 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
        return EARTH_RADIUS_KM * c;
    }

    /**
     * Offsets a coordinate by meters along a bearing angle (degrees clockwise from north).
     */
    public static double[] offsetMeters(double lat, double lng, double meters, double bearingDegrees) {
        double bearingRad = Math.toRadians(bearingDegrees);
        double distRatio = (meters / 1000.0) / EARTH_RADIUS_KM;
        double lat1 = Math.toRadians(lat);
        double lng1 = Math.toRadians(lng);
        double lat2 = Math.asin(Math.sin(lat1) * Math.cos(distRatio)
                + Math.cos(lat1) * Math.sin(distRatio) * Math.cos(bearingRad));
        double lng2 = lng1 + Math.atan2(
                Math.sin(bearingRad) * Math.sin(distRatio) * Math.cos(lat1),
                Math.cos(distRatio) - Math.sin(lat1) * Math.sin(lat2)
        );
        return new double[]{Math.toDegrees(lat2), Math.toDegrees(lng2)};
    }
}
