package org.jouca.idfm_gtfs_rt.generator;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.jouca.idfm_gtfs_rt.finders.TripFinder.ShapePoint;
import org.jouca.idfm_gtfs_rt.finders.TripFinder.StopLocation;
import org.junit.jupiter.api.Test;

class VehiclePositionGeneratorTest {

    private static final double EPSILON = 1e-9;

    @Test
    void distanceIsHaversineMeters() {
        assertEquals(0.0, VehiclePositionGenerator.distance(48.85, 2.35, 48.85, 2.35), EPSILON);
        double oneDegreeLatitude = VehiclePositionGenerator.distance(48.0, 2.0, 49.0, 2.0);
        assertEquals(111_195.0, oneDegreeLatitude, 100.0);
    }

    @Test
    void bearingIsClockwiseFromNorth() {
        assertEquals(0.0, VehiclePositionGenerator.bearing(48.0, 2.0, 49.0, 2.0), EPSILON);
        assertEquals(90.0, VehiclePositionGenerator.bearing(0.0, 2.0, 0.0, 3.0), EPSILON);
        assertEquals(180.0, VehiclePositionGenerator.bearing(49.0, 2.0, 48.0, 2.0), EPSILON);
    }

    @Test
    void interpolatesOnStraightLineWithoutShape() {
        StopLocation from = new StopLocation("IDFM:1", "A", 48.80, 2.30);
        StopLocation to = new StopLocation("IDFM:2", "B", 48.82, 2.32);

        VehiclePositionGenerator.Position position =
            VehiclePositionGenerator.interpolate(List.of(), from, to, 0.5);

        assertEquals(48.81, position.lat(), EPSILON);
        assertEquals(2.31, position.lon(), EPSILON);
        assertEquals(
            VehiclePositionGenerator.bearing(from.lat(), from.lon(), to.lat(), to.lon()),
            position.bearing(),
            EPSILON);
    }

    @Test
    void interpolatesAlongShapeTrace() {
        List<ShapePoint> shape = List.of(
            new ShapePoint(48.80, 2.30),
            new ShapePoint(48.80, 2.32),
            new ShapePoint(48.82, 2.32));
        StopLocation from = new StopLocation("IDFM:1", "A", 48.80, 2.30);
        StopLocation to = new StopLocation("IDFM:2", "B", 48.82, 2.32);

        VehiclePositionGenerator.Position position =
            VehiclePositionGenerator.interpolate(shape, from, to, 0.5);

        assertEquals(48.803413, position.lat(), 1e-6);
        assertEquals(2.32, position.lon(), 1e-6);
        assertEquals(0.0, position.bearing(), 1e-6);
    }

    @Test
    void shapeInterpolationRespectsBothEnds() {
        List<ShapePoint> shape = List.of(
            new ShapePoint(48.80, 2.30),
            new ShapePoint(48.80, 2.32),
            new ShapePoint(48.82, 2.32));
        StopLocation from = new StopLocation("IDFM:1", "A", 48.80, 2.30);
        StopLocation to = new StopLocation("IDFM:2", "B", 48.82, 2.32);

        VehiclePositionGenerator.Position start =
            VehiclePositionGenerator.interpolate(shape, from, to, 0.0);
        VehiclePositionGenerator.Position end =
            VehiclePositionGenerator.interpolate(shape, from, to, 1.0);

        assertEquals(48.80, start.lat(), 1e-6);
        assertEquals(2.30, start.lon(), 1e-6);
        assertEquals(48.82, end.lat(), 1e-6);
        assertEquals(2.32, end.lon(), 1e-6);
    }

    @Test
    void resolvesCarriageCountFromReferentialAndLiveFeature() {
        assertEquals(0, VehiclePositionGenerator.resolveCarriageCount(0, null));
        assertEquals(0, VehiclePositionGenerator.resolveCarriageCount(0, "shortTrain"));
        assertEquals(5, VehiclePositionGenerator.resolveCarriageCount(5, null));
        assertEquals(5, VehiclePositionGenerator.resolveCarriageCount(5, ""));
        assertEquals(5, VehiclePositionGenerator.resolveCarriageCount(5, "longTrain"));
        assertEquals(2, VehiclePositionGenerator.resolveCarriageCount(5, "shortTrain"));
        assertEquals(2, VehiclePositionGenerator.resolveCarriageCount(4, "shortTrain"));
        assertEquals(2, VehiclePositionGenerator.resolveCarriageCount(3, "shortTrain"));
    }

    @Test
    void fallsBackToStraightLineWhenShapeIsUnusable() {
        List<ShapePoint> shape = List.of(new ShapePoint(0.0, 0.0));
        StopLocation from = new StopLocation("IDFM:1", "A", 48.80, 2.30);
        StopLocation to = new StopLocation("IDFM:2", "B", 48.82, 2.32);

        VehiclePositionGenerator.Position position =
            VehiclePositionGenerator.interpolate(shape, from, to, 1.0);

        assertEquals(to.lat(), position.lat(), EPSILON);
        assertEquals(to.lon(), position.lon(), EPSILON);
    }
}
