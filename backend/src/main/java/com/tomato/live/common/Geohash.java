package com.tomato.live.common;

/**
 * Compact, dependency-free Geohash encoder/decoder for surge-zone bucketing.
 * Precision 5 represents roughly a 4.9 km x 4.9 km city cell.
 */
public final class Geohash {

    private static final String BASE32 = "0123456789bcdefghjkmnpqrstuvwxyz";
    private static final int[] BITS = {16, 8, 4, 2, 1};

    private Geohash() {}

    public static String encode(double lat, double lng, int precision) {
        double latMin = -90.0, latMax = 90.0;
        double lngMin = -180.0, lngMax = 180.0;
        boolean even = true;
        int bit = 0;
        int ch = 0;
        StringBuilder hash = new StringBuilder(precision);

        while (hash.length() < precision) {
            if (even) {
                double mid = (lngMin + lngMax) / 2.0;
                if (lng >= mid) {
                    ch |= BITS[bit];
                    lngMin = mid;
                } else {
                    lngMax = mid;
                }
            } else {
                double mid = (latMin + latMax) / 2.0;
                if (lat >= mid) {
                    ch |= BITS[bit];
                    latMin = mid;
                } else {
                    latMax = mid;
                }
            }
            even = !even;
            if (bit < 4) {
                bit++;
            } else {
                hash.append(BASE32.charAt(ch));
                bit = 0;
                ch = 0;
            }
        }
        return hash.toString();
    }

    public static double[] decodeCenter(String geohash) {
        double latMin = -90.0, latMax = 90.0;
        double lngMin = -180.0, lngMax = 180.0;
        boolean even = true;

        for (int i = 0; i < geohash.length(); i++) {
            int cd = BASE32.indexOf(geohash.charAt(i));
            if (cd < 0) {
                throw new IllegalArgumentException("Invalid geohash char: " + geohash.charAt(i));
            }
            for (int mask : BITS) {
                if (even) {
                    double mid = (lngMin + lngMax) / 2.0;
                    if ((cd & mask) != 0) {
                        lngMin = mid;
                    } else {
                        lngMax = mid;
                    }
                } else {
                    double mid = (latMin + latMax) / 2.0;
                    if ((cd & mask) != 0) {
                        latMin = mid;
                    } else {
                        latMax = mid;
                    }
                }
                even = !even;
            }
        }
        return new double[]{(latMin + latMax) / 2.0, (lngMin + lngMax) / 2.0};
    }
}
