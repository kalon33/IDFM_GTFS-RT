package org.jouca.idfm_gtfs_rt.generator;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.List;

import org.jouca.idfm_gtfs_rt.fetchers.PositionnementRameFetcher;
import org.jouca.idfm_gtfs_rt.fetchers.PositionnementRameFetcher.CarriageReferential;
import org.jouca.idfm_gtfs_rt.finders.TripFinder;
import org.jouca.idfm_gtfs_rt.records.CarriagePosition;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.transit.realtime.GtfsRealtime;

/**
 * Integration test of {@link VehiclePositionGenerator#buildVehiclePosition} against a throwaway
 * SQLite GTFS database: the vehicle is located on the line shape from the real-time stop
 * times of a trip update, and its composition is published through
 * {@code multi_carriage_details} from the positionnement-dans-la-rame referential and the
 * live SIRI-Lite VehicleFeatureRef.
 */
class VehiclePositionGeneratorIntegrationTest {

    private static final long NOW = Instant.parse("2026-01-15T12:00:00Z").getEpochSecond();

    private VehiclePositionGenerator generator = new VehiclePositionGenerator();

    @TempDir
    Path tempDir;

    @BeforeEach
    void setUp() throws Exception {
        Path db = tempDir.resolve("gtfs.db");
        createGtfsDatabase(db);
        TripFinder.useTestDatabase(db.toAbsolutePath().toString());
    }

    @AfterEach
    void tearDown() throws Exception {
        TripFinder.reloadDataSource();
        TripUpdateGenerator.tripVehicleFeatures.clear();
    }

    private static void createGtfsDatabase(Path db) throws SQLException {
        try (Connection conn = DriverManager.getConnection("jdbc:sqlite:" + db.toAbsolutePath());
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE TABLE routes (route_id TEXT PRIMARY KEY, route_short_name TEXT)");
            stmt.execute("CREATE TABLE trips (trip_id TEXT PRIMARY KEY, route_id TEXT, shape_id TEXT)");
            stmt.execute("CREATE TABLE stops (stop_id TEXT PRIMARY KEY, stop_name TEXT, stop_lat REAL, stop_lon REAL)");
            stmt.execute("CREATE TABLE shapes (shape_id TEXT, shape_pt_lat REAL, shape_pt_lon REAL, shape_pt_sequence INTEGER)");

            stmt.execute("INSERT INTO routes VALUES ('R1', '9')");
            stmt.execute("INSERT INTO trips VALUES ('T1', 'R1', 'SH1')");
            stmt.execute("INSERT INTO stops VALUES ('ST1', 'A', 48.80, 2.30)");
            stmt.execute("INSERT INTO stops VALUES ('ST2', 'B', 48.82, 2.32)");
            stmt.execute("INSERT INTO shapes VALUES ('SH1', 48.80, 2.30, 1)");
            stmt.execute("INSERT INTO shapes VALUES ('SH1', 48.80, 2.32, 2)");
            stmt.execute("INSERT INTO shapes VALUES ('SH1', 48.82, 2.32, 3)");
        }
    }

    private static GtfsRealtime.TripUpdate tripUpdate(long firstStopTime, long lastStopTime) {
        return GtfsRealtime.TripUpdate.newBuilder()
                .setTrip(GtfsRealtime.TripDescriptor.newBuilder()
                        .setTripId("T1")
                        .setRouteId("R1"))
                .setVehicle(GtfsRealtime.VehicleDescriptor.newBuilder().setId("V1").setLabel("V1"))
                .addStopTimeUpdate(GtfsRealtime.TripUpdate.StopTimeUpdate.newBuilder()
                        .setStopSequence(1)
                        .setStopId("ST1")
                        .setArrival(GtfsRealtime.TripUpdate.StopTimeEvent.newBuilder().setTime(firstStopTime)))
                .addStopTimeUpdate(GtfsRealtime.TripUpdate.StopTimeUpdate.newBuilder()
                        .setStopSequence(2)
                        .setStopId("ST2")
                        .setArrival(GtfsRealtime.TripUpdate.StopTimeEvent.newBuilder().setTime(lastStopTime)))
                .build();
    }

    private static CarriageReferential referential() {
        return PositionnementRameFetcher.buildReferential(List.of(new CarriagePosition(
                "C01375", "9", "République", "République", "Milieu", 3, 5, null)), 0);
    }

    @Test
    void locatesVehicleOnShapeBetweenRealtimeStopTimes() {
        GtfsRealtime.VehiclePosition position = generator.buildVehiclePosition(
                tripUpdate(NOW - 60, NOW + 60), referential(), NOW);

        assertNotNull(position);
        assertEquals("T1", position.getTrip().getTripId());
        assertEquals("V1", position.getVehicle().getId());
        assertEquals(48.803413, position.getPosition().getLatitude(), 1e-4);
        assertEquals(2.32, position.getPosition().getLongitude(), 1e-4);
        assertEquals(0.0, position.getPosition().getBearing(), 1e-6);
        assertEquals("ST2", position.getStopId());
        assertEquals(2, position.getCurrentStopSequence());
        assertEquals(GtfsRealtime.VehiclePosition.VehicleStopStatus.IN_TRANSIT_TO, position.getCurrentStatus());
        assertEquals(NOW, position.getTimestamp());
    }

    @Test
    void stoppedAtWhenRealtimeTimeIsAtTheStop() {
        GtfsRealtime.VehiclePosition position = generator.buildVehiclePosition(
                tripUpdate(NOW, NOW + 120), referential(), NOW);

        assertNotNull(position);
        assertEquals(GtfsRealtime.VehiclePosition.VehicleStopStatus.STOPPED_AT, position.getCurrentStatus());
        assertEquals(48.80, position.getPosition().getLatitude(), 1e-6);
        assertEquals(2.30, position.getPosition().getLongitude(), 1e-6);
    }

    @Test
    void publishesCarriageDetailsFromReferential() {
        GtfsRealtime.VehiclePosition position = generator.buildVehiclePosition(
                tripUpdate(NOW - 60, NOW + 60), referential(), NOW);

        assertNotNull(position);
        assertEquals(5, position.getMultiCarriageDetailsCount());
        for (int i = 0; i < position.getMultiCarriageDetailsCount(); i++) {
            GtfsRealtime.VehiclePosition.CarriageDetails carriage =
                    position.getMultiCarriageDetails(i);
            assertEquals(i + 1, carriage.getCarriageSequence());
            assertEquals("Voiture " + (i + 1), carriage.getLabel());
            assertEquals(
                    GtfsRealtime.VehiclePosition.OccupancyStatus.NO_DATA_AVAILABLE,
                    carriage.getOccupancyStatus());
            assertEquals(-1, carriage.getOccupancyPercentage());
        }
    }

    @Test
    void halvesCarriagesWhenLiveJourneyReportsShortTrain() {
        TripUpdateGenerator.tripVehicleFeatures.put("T1", "shortTrain");

        GtfsRealtime.VehiclePosition position = generator.buildVehiclePosition(
                tripUpdate(NOW - 60, NOW + 60), referential(), NOW);

        assertNotNull(position);
        assertEquals(2, position.getMultiCarriageDetailsCount());
        assertEquals(1, position.getMultiCarriageDetails(0).getCarriageSequence());
        assertEquals(2, position.getMultiCarriageDetails(1).getCarriageSequence());
    }

    @Test
    void omitsCarriagesWhenReferentialDoesNotDocumentTheLine() {
        CarriageReferential empty = PositionnementRameFetcher.buildReferential(List.of(), 0);

        GtfsRealtime.VehiclePosition position = generator.buildVehiclePosition(
                tripUpdate(NOW - 60, NOW + 60), empty, NOW);

        assertNotNull(position);
        assertEquals(0, position.getMultiCarriageDetailsCount());
    }

    @Test
    void returnsNullWhenStopsAreUnknownToStaticGtfs() {
        GtfsRealtime.TripUpdate tripUpdate = GtfsRealtime.TripUpdate.newBuilder()
                .setTrip(GtfsRealtime.TripDescriptor.newBuilder()
                        .setTripId("T1")
                        .setRouteId("R1"))
                .addStopTimeUpdate(GtfsRealtime.TripUpdate.StopTimeUpdate.newBuilder()
                        .setStopSequence(1)
                        .setStopId("unknown-stop-a")
                        .setArrival(GtfsRealtime.TripUpdate.StopTimeEvent.newBuilder().setTime(NOW - 60)))
                .addStopTimeUpdate(GtfsRealtime.TripUpdate.StopTimeUpdate.newBuilder()
                        .setStopSequence(2)
                        .setStopId("unknown-stop-b")
                        .setArrival(GtfsRealtime.TripUpdate.StopTimeEvent.newBuilder().setTime(NOW + 60)))
                .build();

        assertNull(generator.buildVehiclePosition(tripUpdate, referential(), NOW));
    }

    @Test
    void returnsNullForFinishedOrUnknownTrips() {
        assertNull(generator.buildVehiclePosition(
                tripUpdate(NOW - 120, NOW - 60), referential(), NOW));
        assertNull(generator.buildVehiclePosition(
                GtfsRealtime.TripUpdate.newBuilder()
                        .setTrip(GtfsRealtime.TripDescriptor.newBuilder().setTripId("unknown"))
                        .build(),
                referential(), NOW));
    }
}
