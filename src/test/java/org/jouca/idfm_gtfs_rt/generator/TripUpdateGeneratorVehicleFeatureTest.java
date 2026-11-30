package org.jouca.idfm_gtfs_rt.generator;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Tests of the SIRI-Lite {@code VehicleFeatureRef} recording that backs the live train
 * length (shortTrain/longTrain) of the vehicle positions feed. The live PRIM feed
 * publishes the field as an array of plain strings ("VehicleFeatureRef": ["longTrain"]);
 * the {"value": …} object shape is accepted too.
 */
class TripUpdateGeneratorVehicleFeatureTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @AfterEach
    void tearDown() {
        TripUpdateGenerator.tripVehicleFeatures.clear();
    }

    private JsonNode entity(String json) throws Exception {
        return mapper.readTree(json);
    }

    @Test
    void recordsPlainStringFeaturesAsPublishedByTheLiveFeed() throws Exception {
        JsonNode e = entity("{\"VehicleFeatureRef\":[\"longTrain\"]}");
        TripUpdateGenerator.recordVehicleFeature("T1", e);
        assertEquals("longTrain", TripUpdateGenerator.tripVehicleFeatures.get("T1"));
    }

    @Test
    void acceptsValueObjectsAndJoinsSeveralFeatures() throws Exception {
        JsonNode e = entity(
            "{\"VehicleFeatureRef\":[{\"value\":\"longTrain\"},{\"value\":\"bikeAllowed\"}]}");
        TripUpdateGenerator.recordVehicleFeature("T2", e);
        assertEquals("longTrain,bikeAllowed", TripUpdateGenerator.tripVehicleFeatures.get("T2"));
    }

    @Test
    void removesTheEntryWhenTheJourneyHasNoFeature() throws Exception {
        TripUpdateGenerator.tripVehicleFeatures.put("T3", "shortTrain");

        TripUpdateGenerator.recordVehicleFeature("T3", entity("{}"));
        assertNull(TripUpdateGenerator.tripVehicleFeatures.get("T3"));

        TripUpdateGenerator.tripVehicleFeatures.put("T3", "shortTrain");
        TripUpdateGenerator.recordVehicleFeature("T3", entity("{\"VehicleFeatureRef\":[]}"));
        assertNull(TripUpdateGenerator.tripVehicleFeatures.get("T3"));

        TripUpdateGenerator.recordVehicleFeature("T4", (JsonNode) null);
        assertFalse(TripUpdateGenerator.tripVehicleFeatures.containsKey("T4"));
    }

    @Test
    void toleratesMalformedFeatureRefs() throws Exception {
        TripUpdateGenerator.recordVehicleFeature(
            "T5", entity("{\"VehicleFeatureRef\":[{}, {\"value\":\" \"}, {\"other\":1}]}"));
        assertNull(TripUpdateGenerator.tripVehicleFeatures.get("T5"));

        TripUpdateGenerator.recordVehicleFeature("T6", entity("{\"VehicleFeatureRef\":\"oops\"}"));
        assertNull(TripUpdateGenerator.tripVehicleFeatures.get("T6"));
    }
}
