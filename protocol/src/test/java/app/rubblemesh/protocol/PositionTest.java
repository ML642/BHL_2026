package app.rubblemesh.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class PositionTest {

    private static void assertRoundTrip(double lat, double lon, double refLat, double refLon) {
        Position.Offset o = Position.encode(lat, lon);
        Position.LatLon back = Position.decode(o.dx, o.dy, refLat, refLon);
        double error = Position.distanceMetres(new Position.LatLon(lat, lon), back);
        assertTrue(error < 1.5, "error " + error + " m at " + lat + "," + lon);
    }

    @Test
    void roundTripsInWarsaw() {
        assertRoundTrip(52.2297, 21.0122, 52.2301, 21.0130);
    }

    @Test
    void roundTripsAtLatitude54() {
        assertRoundTrip(54.3520, 18.6466, 54.3500, 18.6400);
    }

    @Test
    void resolvesCellWhenRescuerIsInTheNeighbouringCell() {
        // Victim just north/east of a cell boundary, rescuer just south/west of it.
        assertRoundTrip(52.30005, 21.10005, 52.29990, 21.09990);
        // And the other way round.
        assertRoundTrip(52.29995, 21.09995, 52.30010, 21.10010);
    }

    @Test
    void worksWithNegativeCoordinates() {
        assertRoundTrip(-33.8688, -151.2093 + 0.00001, -33.8690, -151.2090);
    }

    @Test
    void offsetsAreMetresFromTheSouthWestCorner() {
        Position.Offset o = Position.encode(52.2 + 0.001, 21.0);
        assertEquals(111, o.dy);
        assertEquals(0, o.dx);
    }

    @Test
    void bearingPointsEastAndNorth() {
        Position.LatLon a = new Position.LatLon(52.0, 21.0);
        assertEquals(0, Position.bearingDegrees(a, new Position.LatLon(52.001, 21.0)), 0.5);
        assertEquals(90, Position.bearingDegrees(a, new Position.LatLon(52.0, 21.001)), 0.5);
        assertEquals(111.2, Position.distanceMetres(a, new Position.LatLon(52.001, 21.0)), 0.5);
    }

    @Test
    void wrapsAcrossAntimeridianAndRejectsNonFiniteRef() {
        Position.Offset o = Position.encode(0.0, -179.99);
        Position.LatLon back = Position.decode(o.dx, o.dy, 0.0, 179.99);
        assertTrue(back.lon >= -180.0 && back.lon <= 180.0, "lon out of range: " + back.lon);
        assertTrue(Position.distanceMetres(new Position.LatLon(0.0, -179.99), back) < 1.5);
        assertThrows(IllegalArgumentException.class, () -> Position.decode(0, 0, Double.NaN, 21.0));
    }
}
