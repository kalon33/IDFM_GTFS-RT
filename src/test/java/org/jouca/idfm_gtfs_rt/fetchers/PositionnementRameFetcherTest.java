package org.jouca.idfm_gtfs_rt.fetchers;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;

import org.jouca.idfm_gtfs_rt.records.CarriagePosition;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

class PositionnementRameFetcherTest {

    private static final String SAMPLE = """
        [
          {"from_type":"stop_point","from_id":21903,"from_name":"République","line_id":"C01375",
           "line_name":9,"to_type":"stop_point","to_id":21902,"to_name":"République",
           "position_average":"Milieu","position":3,"position_max":5,"equipment_type":null},
          {"from_type":"stop_point","from_id":21925,"from_name":"Oberkampf","line_id":"C01379",
           "line_name":9,"to_type":"stop_point","to_id":21905,"to_name":"Oberkampf",
           "position_average":"Avant","position":1,"position_max":5,"equipment_type":null},
          {"from_type":"stop_point","from_id":462969,"from_name":"Gare Saint-Lazare","line_id":"C01382",
           "line_name":12,"to_type":"stop_point","to_id":21911,"to_name":"Saint-Augustin",
           "position_average":"Arrière","position":5,"position_max":5,"equipment_type":null}
        ]
        """;

    @Test
    void parsesReferentialRows() throws Exception {
        List<CarriagePosition> rows =
            PositionnementRameFetcher.parse(new ObjectMapper().readTree(SAMPLE));

        assertEquals(3, rows.size());
        assertEquals("C01375", rows.get(0).lineId());
        assertEquals("République", rows.get(0).fromName());
        assertEquals("Milieu", rows.get(0).positionAverage());
        assertEquals(5, rows.get(0).positionMax());
        assertEquals("12", rows.get(2).lineName());
    }

    @Test
    void buildsCarriageCountAndAdvice() throws Exception {
        List<CarriagePosition> rows =
            PositionnementRameFetcher.parse(new ObjectMapper().readTree(SAMPLE));
        PositionnementRameFetcher.CarriageReferential referential =
            PositionnementRameFetcher.buildReferential(rows, 0);

        assertEquals(5, referential.carriageCount("9"));
        assertEquals(5, referential.carriageCount(" 12 "));
        assertEquals(0, referential.carriageCount("13"));
        assertEquals("Avant", referential.boardingAdvice("9", "Oberkampf", "Oberkampf"));
        assertEquals(
            "Arrière",
            referential.boardingAdvice("12", "Gare Saint-Lazare", "Saint-Augustin"));
        assertEquals(
            "Milieu",
            referential.boardingAdvice("9", "republique", "République"));
        assertNull(referential.boardingAdvice("9", "Oberkampf", "Nation"));
        assertFalse(referential.isEmpty());
    }

    @Test
    void normalizesNames() {
        assertEquals("HAVRE CAUMARTIN", PositionnementRameFetcher.normalize("Havre-Caumartin"));
        assertEquals("HAVRE CAUMARTIN", PositionnementRameFetcher.normalize("havre - caumartin"));
        assertEquals("CHATEAU DE VINCENNES", PositionnementRameFetcher.normalize("Château de Vincennes"));
        assertEquals("", PositionnementRameFetcher.normalize(null));
    }

    @Test
    void parsesEmptyOrNullPayload() throws Exception {
        assertTrue(PositionnementRameFetcher.parse(null).isEmpty());
        assertTrue(PositionnementRameFetcher.parse(new ObjectMapper().readTree("[]")).isEmpty());
        assertTrue(PositionnementRameFetcher.parse(new ObjectMapper().readTree("{}")).isEmpty());
    }
}
