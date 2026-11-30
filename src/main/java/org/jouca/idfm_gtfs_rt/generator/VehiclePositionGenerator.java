package org.jouca.idfm_gtfs_rt.generator;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import org.jouca.idfm_gtfs_rt.fetchers.PositionnementRameFetcher;
import org.jouca.idfm_gtfs_rt.fetchers.PositionnementRameFetcher.CarriageReferential;
import org.jouca.idfm_gtfs_rt.finders.TripFinder;
import org.jouca.idfm_gtfs_rt.finders.TripFinder.ShapePoint;
import org.jouca.idfm_gtfs_rt.finders.TripFinder.StopLocation;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import com.google.transit.realtime.GtfsRealtime;

/**
 * Generator for a GTFS-Realtime VehiclePositions feed.
 *
 * <p>The IDFM real-time data (SIRI-Lite estimated timetable) contains estimated stop times but
 * no direct vehicle coordinates. This generator derives each vehicle's position from the
 * already-published TripUpdates feed:</p>
 *
 * <ul>
 * <li>the vehicle is located between the last stop whose real-time time has passed and the next
 * stop, proportionally to the elapsed fraction of the real-time inter-stop running time;</li>
 * <li>the interpolated point is projected onto the GTFS line shape ({@code shapes.txt}) when
 * available, so that vehicles follow the actual line trace instead of a straight line between
 * stops, and the heading follows the trace;</li>
 * <li>the train composition is published through the GTFS-RT experimental
 * {@code multi_carriage_details} field: one {@code CarriageDetails} per carriage of the line's
 * trains, whose count (the train length) comes from the IDFM open-data
 * {@code positionnement-dans-la-rame} referential.</li>
 * </ul>
 */
@Component
public class VehiclePositionGenerator {

    private static final Logger logger = LoggerFactory.getLogger(VehiclePositionGenerator.class);

    private static final String INPUT_FEED_PATH = "gtfs-rt-trips-idfm.pb";

    private static final String OUTPUT_FEED_PATH = "gtfs-rt-vehicles-idfm.pb";

    /** Writes the VehiclePositions feed derived from the current TripUpdates feed. */
    public void generateGTFSRT() throws Exception {
        generateGTFSRT(Instant.now().getEpochSecond());
    }

    void generateGTFSRT(long nowEpochSecond) throws Exception {
        Path inputPath = Paths.get(INPUT_FEED_PATH);
        if (!Files.exists(inputPath)) {
            logger.warn("Trip updates feed {} not found; skipping vehicle positions", INPUT_FEED_PATH);
            return;
        }

        GtfsRealtime.FeedMessage tripFeed = GtfsRealtime.FeedMessage.parseFrom(Files.readAllBytes(inputPath));
        CarriageReferential referential = PositionnementRameFetcher.getOrFetchReferential();

        GtfsRealtime.FeedMessage.Builder feed = GtfsRealtime.FeedMessage.newBuilder();
        feed.setHeader(GtfsRealtime.FeedHeader.newBuilder()
                .setGtfsRealtimeVersion("2.0")
                .setIncrementality(GtfsRealtime.FeedHeader.Incrementality.FULL_DATASET)
                .setTimestamp(nowEpochSecond));

        int published = 0;
        int index = 0;
        for (GtfsRealtime.FeedEntity entity : tripFeed.getEntityList()) {
            if (!entity.hasTripUpdate()) continue;
            GtfsRealtime.VehiclePosition vehiclePosition =
                buildVehiclePosition(entity.getTripUpdate(), referential, nowEpochSecond);
            if (vehiclePosition == null) continue;
            index++;
            feed.addEntity(GtfsRealtime.FeedEntity.newBuilder()
                    .setId("vp-" + index)
                    .setVehicle(vehiclePosition));
            published++;
        }

        Path outputPath = Paths.get(OUTPUT_FEED_PATH);
        Path tempPath = Paths.get(OUTPUT_FEED_PATH + ".tmp");
        Files.write(tempPath, feed.build().toByteArray());
        Files.move(tempPath, outputPath,
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        logger.info("Vehicle positions feed written to {} ({} vehicles)", OUTPUT_FEED_PATH, published);
    }

    /** Builds one VehiclePosition for a TripUpdate, or null when it cannot be located. */
    GtfsRealtime.VehiclePosition buildVehiclePosition(
            GtfsRealtime.TripUpdate tripUpdate,
            CarriageReferential referential,
            long nowEpochSecond) {

        GtfsRealtime.TripDescriptor tripDescriptor = tripUpdate.getTrip();
        String tripId = tripDescriptor.getTripId();
        if (tripId.isEmpty()) return null;

        List<CallPoint> calls = extractCallPoints(tripUpdate);
        if (calls.size() < 2) return null;

        Segment segment = locateSegment(calls, nowEpochSecond);
        if (segment == null) return null;

        StopLocation fromStop = TripFinder.getStopLocation(segment.from().stopId());
        StopLocation toStop = TripFinder.getStopLocation(segment.to().stopId());
        if (fromStop == null || toStop == null) return null;

        List<ShapePoint> shape = List.of();
        String shapeId = TripFinder.getShapeIdForTrip(tripId);
        if (shapeId != null) {
            shape = TripFinder.getShapePoints(shapeId);
        }

        Position position = interpolate(shape, fromStop, toStop, segment.fraction());
        if (position == null) return null;

        GtfsRealtime.VehiclePosition.Builder builder = GtfsRealtime.VehiclePosition.newBuilder()
                .setTrip(tripDescriptor)
                .setPosition(GtfsRealtime.Position.newBuilder()
                        .setLatitude((float) position.lat())
                        .setLongitude((float) position.lon())
                        .setBearing((float) position.bearing()))
                .setTimestamp(nowEpochSecond)
                .setCurrentStopSequence(segment.to().stopSequence())
                .setStopId(segment.to().stopId());

        if (segment.fraction() <= 0) {
            builder.setCurrentStatus(GtfsRealtime.VehiclePosition.VehicleStopStatus.STOPPED_AT);
        } else {
            builder.setCurrentStatus(GtfsRealtime.VehiclePosition.VehicleStopStatus.IN_TRANSIT_TO);
        }

        String vehicleId = tripUpdate.hasVehicle() && !tripUpdate.getVehicle().getId().isEmpty()
                ? tripUpdate.getVehicle().getId()
                : tripId;
        builder.setVehicle(GtfsRealtime.VehicleDescriptor.newBuilder()
                .setId(vehicleId)
                .setLabel(vehicleId));

        String routeId = tripDescriptor.getRouteId();
        String routeShortName = routeId.isEmpty() ? null : TripFinder.getRouteShortName(routeId);
        if (routeShortName != null) {
            int carriageCount = resolveCarriageCount(
                    referential.carriageCount(routeShortName),
                    TripUpdateGenerator.tripVehicleFeatures.get(tripId));
            if (carriageCount >= 2) {
                for (int i = 1; i <= carriageCount; i++) {
                    builder.addMultiCarriageDetails(GtfsRealtime.VehiclePosition.CarriageDetails.newBuilder()
                            .setId(vehicleId + "-" + i)
                            .setLabel("Voiture " + i)
                            .setCarriageSequence(i)
                            .setOccupancyStatus(GtfsRealtime.VehiclePosition.OccupancyStatus.NO_DATA_AVAILABLE)
                            .setOccupancyPercentage(-1));
                }
            }
        }

        return builder.build();
    }

    /** Real-time call points of a trip update, ordered by stop sequence. */
    private static List<CallPoint> extractCallPoints(GtfsRealtime.TripUpdate tripUpdate) {
        List<CallPoint> calls = new ArrayList<>();
        for (GtfsRealtime.TripUpdate.StopTimeUpdate stu : tripUpdate.getStopTimeUpdateList()) {
            if (stu.hasArrival() && stu.getArrival().hasTime()) {
                calls.add(new CallPoint(stu.getStopSequence(), stu.getStopId(), stu.getArrival().getTime()));
            } else if (stu.hasDeparture() && stu.getDeparture().hasTime()) {
                calls.add(new CallPoint(stu.getStopSequence(), stu.getStopId(), stu.getDeparture().getTime()));
            }
        }
        calls.sort((a, b) -> Integer.compare(a.stopSequence(), b.stopSequence()));
        return calls;
    }

    /**
     * Finds the real-time segment the vehicle is currently on: the pair of consecutive calls
     * bracketing {@code nowEpochSecond}. Returns null when the trip has not started yet from a
     * known point or is already finished.
     */
    private static Segment locateSegment(List<CallPoint> calls, long nowEpochSecond) {
        if (nowEpochSecond < calls.get(0).time()) return null;
        for (int i = 0; i < calls.size() - 1; i++) {
            CallPoint from = calls.get(i);
            CallPoint to = calls.get(i + 1);
            if (nowEpochSecond >= from.time() && nowEpochSecond < to.time()) {
                double fraction = to.time() == from.time()
                        ? 0
                        : (double) (nowEpochSecond - from.time()) / (to.time() - from.time());
                return new Segment(from, to, Math.min(1.0, Math.max(0.0, fraction)));
            }
        }
        return null;
    }

    /**
     * Interpolates the vehicle position between the two stops, following the line shape when
     * available (both stops are projected onto the shape) and deriving the heading from the
     * direction of travel. Falls back to a straight line between the two stops.
     */
    static Position interpolate(
            List<ShapePoint> shape,
            StopLocation fromStop,
            StopLocation toStop,
            double fraction) {

        if (shape.size() >= 2) {
            int fromIndex = nearestShapeIndex(shape, fromStop.lat(), fromStop.lon());
            int toIndex = nearestShapeIndex(shape, toStop.lat(), toStop.lon());
            if (fromIndex >= 0 && toIndex >= 0 && toIndex >= fromIndex) {
                double[] cumulative = cumulativeDistances(shape);
                double fromDistance = cumulative[fromIndex];
                double toDistance = cumulative[toIndex];
                if (toDistance > fromDistance) {
                    double target = fromDistance + fraction * (toDistance - fromDistance);
                    return positionAlongShape(shape, cumulative, target, fromIndex, toIndex);
                }
            }
        }

        double lat = fromStop.lat() + fraction * (toStop.lat() - fromStop.lat());
        double lon = fromStop.lon() + fraction * (toStop.lon() - fromStop.lon());
        return new Position(lat, lon, bearing(fromStop.lat(), fromStop.lon(), toStop.lat(), toStop.lon()));
    }

    private static double[] cumulativeDistances(List<ShapePoint> shape) {
        double[] cumulative = new double[shape.size()];
        for (int i = 1; i < shape.size(); i++) {
            cumulative[i] = cumulative[i - 1] + distance(
                    shape.get(i - 1).lat(), shape.get(i - 1).lon(),
                    shape.get(i).lat(), shape.get(i).lon());
        }
        return cumulative;
    }

    private static Position positionAlongShape(
            List<ShapePoint> shape,
            double[] cumulative,
            double targetDistance,
            int fromIndex,
            int toIndex) {
        int segmentIndex = fromIndex;
        while (segmentIndex < toIndex && cumulative[segmentIndex + 1] < targetDistance) {
            segmentIndex++;
        }
        ShapePoint a = shape.get(segmentIndex);
        ShapePoint b = shape.get(Math.min(segmentIndex + 1, shape.size() - 1));
        double segmentLength = cumulative[segmentIndex + 1] - cumulative[segmentIndex];
        double localFraction = segmentLength <= 0 ? 0 : (targetDistance - cumulative[segmentIndex]) / segmentLength;
        localFraction = Math.min(1.0, Math.max(0.0, localFraction));
        double lat = a.lat() + localFraction * (b.lat() - a.lat());
        double lon = a.lon() + localFraction * (b.lon() - a.lon());
        return new Position(lat, lon, bearing(a.lat(), a.lon(), b.lat(), b.lon()));
    }

    private static int nearestShapeIndex(List<ShapePoint> shape, double lat, double lon) {
        int bestIndex = -1;
        double bestDistance = Double.MAX_VALUE;
        for (int i = 0; i < shape.size(); i++) {
            double distance = distance(shape.get(i).lat(), shape.get(i).lon(), lat, lon);
            if (distance < bestDistance) {
                bestDistance = distance;
                bestIndex = i;
            }
        }
        return bestIndex;
    }

    /**
     * Resolves the carriage count (train length in carriages) of a vehicle: the line's
     * count from the {@code positionnement-dans-la-rame} referential, halved (minimum 2)
     * when the real-time SIRI-Lite journey reports a short train through its
     * {@code VehicleFeatureRef} ("shortTrain" / "longTrain"). Returns 0 when the
     * referential does not document the line, whatever the feature: a short train of an
     * unknown length is still unknown.
     */
    static int resolveCarriageCount(int referentialCount, String vehicleFeature) {
        if (referentialCount <= 0) return 0;
        if (vehicleFeature != null && vehicleFeature.contains("shortTrain")) {
            return Math.max(2, referentialCount / 2);
        }
        return referentialCount;
    }

    /** Great-circle distance in meters between two WGS84 points. */
    static double distance(double lat1, double lon1, double lat2, double lon2) {
        final double earthRadius = 6_371_000.0;
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2) * Math.sin(dLat / 2)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2) * Math.sin(dLon / 2);
        return earthRadius * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a));
    }

    /** Initial bearing in degrees (0 = North, clockwise) from point 1 to point 2. */
    static double bearing(double lat1, double lon1, double lat2, double lon2) {
        double phi1 = Math.toRadians(lat1);
        double phi2 = Math.toRadians(lat2);
        double deltaLon = Math.toRadians(lon2 - lon1);
        double y = Math.sin(deltaLon) * Math.cos(phi2);
        double x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(deltaLon);
        return (Math.toDegrees(Math.atan2(y, x)) + 360.0) % 360.0;
    }

    record CallPoint(int stopSequence, String stopId, long time) {}

    record Segment(CallPoint from, CallPoint to, double fraction) {}

    record Position(double lat, double lon, double bearing) {}
}
