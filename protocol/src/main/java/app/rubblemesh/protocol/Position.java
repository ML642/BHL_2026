package app.rubblemesh.protocol;

/**
 * Compact position encoding (SPEC §5): metres east/north of the SW corner of a 0.1° grid cell.
 * The receiver resolves the cell from its own position, so only 4 bytes travel in the beacon.
 */
public final class Position {
    /** Metres per degree of latitude. */
    public static final double METRES_PER_DEGREE = Math.PI / 180 * 6_371_000;

    private Position() {
    }

    public static Offset encode(double lat, double lon) {
        double cellLat = cellFloor(lat);
        double cellLon = cellFloor(lon);
        long dy = Math.round((lat - cellLat) * METRES_PER_DEGREE);
        long dx = Math.round((lon - cellLon) * METRES_PER_DEGREE * Math.cos(Math.toRadians(cellLat)));
        return new Offset(clampI16(dx), clampI16(dy));
    }

    /**
     * Decodes against the 9 cells around the reference (the rescuer's own position) and returns the candidate
     * closest to it. Correct while the victim is within ~3.5 km of the reference (SPEC §5.2).
     */
    public static LatLon decode(int dx, int dy, double refLat, double refLon) {
        if (!Double.isFinite(refLat) || !Double.isFinite(refLon)) {
            throw new IllegalArgumentException("reference coordinates must be finite");
        }
        long baseLat = (long) Math.floor(refLat * 10);
        long baseLon = (long) Math.floor(refLon * 10);
        LatLon ref = new LatLon(refLat, refLon);
        LatLon best = null;
        double bestDistance = Double.MAX_VALUE;
        for (int i = -1; i <= 1; i++) {
            for (int j = -1; j <= 1; j++) {
                double cellLon = wrapLon((baseLon + j) / 10.0);
                LatLon raw = decodeInCell(dx, dy, (baseLat + i) / 10.0, cellLon);
                LatLon candidate = new LatLon(raw.lat, wrapLon(raw.lon));
                double d = distanceMetres(ref, candidate);
                if (d < bestDistance) {
                    bestDistance = d;
                    best = candidate;
                }
            }
        }
        return best;
    }

    static LatLon decodeInCell(int dx, int dy, double cellLat, double cellLon) {
        double lat = cellLat + dy / METRES_PER_DEGREE;
        double lon = cellLon + dx / (METRES_PER_DEGREE * Math.cos(Math.toRadians(cellLat)));
        return new LatLon(lat, lon);
    }

    /** Equirectangular approximation: accurate to well under 1 % at the distances the finder cares about. */
    public static double distanceMetres(LatLon a, LatLon b) {
        double meanLat = Math.toRadians((a.lat + b.lat) / 2);
        double north = (b.lat - a.lat) * METRES_PER_DEGREE;
        double dLon = wrapLon(b.lon - a.lon);
        double east = dLon * METRES_PER_DEGREE * Math.cos(meanLat);
        return Math.hypot(north, east);
    }

    private static double wrapLon(double lon) {
        double w = ((lon + 180.0) % 360.0 + 360.0) % 360.0 - 180.0;
        return w;
    }

    /** Initial bearing in degrees, 0 = north, clockwise. */
    public static double bearingDegrees(LatLon from, LatLon to) {
        double meanLat = Math.toRadians((from.lat + to.lat) / 2);
        double north = to.lat - from.lat;
        double east = wrapLon(to.lon - from.lon) * Math.cos(meanLat);
        double deg = Math.toDegrees(Math.atan2(east, north));
        return (deg + 360) % 360;
    }

    private static double cellFloor(double degrees) {
        return Math.floor(degrees * 10) / 10;
    }

    private static int clampI16(long v) {
        return (int) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, v));
    }

    /** Metres east ({@code dx}) and north ({@code dy}) of the cell's SW corner. */
    public static final class Offset {
        public final int dx;
        public final int dy;

        public Offset(int dx, int dy) {
            this.dx = dx;
            this.dy = dy;
        }
    }

    public static final class LatLon {
        public final double lat;
        public final double lon;

        public LatLon(double lat, double lon) {
            this.lat = lat;
            this.lon = lon;
        }

        @Override
        public String toString() {
            return String.format(java.util.Locale.ROOT, "%.6f,%.6f", lat, lon);
        }
    }
}
