package org.jouca.idfm_gtfs_rt.fetchers;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.zip.*;

import com.fasterxml.jackson.databind.*;
import io.github.cdimascio.dotenv.Dotenv;
import org.jouca.idfm_gtfs_rt.records.CarriagePosition;
import org.slf4j.*;

/**
 * Fetcher for the IDFM open-data {@code positionnement-dans-la-rame} referential.
 *
 * <p>This referential, provided by the RATP, documents, for each (station, line, exit or
 * connection), where to stand on the platform ("Avant" / "Milieu" / "Arrière") and the total
 * number of carriages of the trains ({@code positionMax}), which is used to publish
 * GTFS-RT {@code multi_carriage_details} reflecting the actual train length.</p>
 *
 * <p>Results are cached in memory and refreshed at most every
 * {@link #REFRESH_INTERVAL_SECONDS} seconds (the referential changes rarely).</p>
 */
public class PositionnementRameFetcher {

    private static final Logger logger = LoggerFactory.getLogger(PositionnementRameFetcher.class);

    private static final Dotenv dotenv = Dotenv.configure().directory("/app").ignoreIfMissing().load();

    static final String POSITIONNEMENT_URL =
        "https://data.iledefrance-mobilites.fr/api/explore/v2.1/catalog/datasets/positionnement-dans-la-rame/exports/json";

    static final long REFRESH_INTERVAL_SECONDS = 6 * 3600;

    /** Coarse position values used by the referential. */
    public static final String POSITION_AVANT = "Avant";
    public static final String POSITION_MILIEU = "Milieu";
    public static final String POSITION_ARRIERE = "Arrière";

    private static volatile CarriageReferential cachedReferential = CarriageReferential.EMPTY;

    private PositionnementRameFetcher() {}

    /**
     * Immutable view of the referential: carriage count per line and boarding advice per
     * (line, station, exit) key.
     */
    public static final class CarriageReferential {

        static final CarriageReferential EMPTY = new CarriageReferential(Map.of(), Map.of(), 0);

        private final Map<String, Integer> carriageCountByLine;
        private final Map<String, String> adviceByKey;
        private final long fetchedAtEpochSecond;

        CarriageReferential(
                Map<String, Integer> carriageCountByLine,
                Map<String, String> adviceByKey,
                long fetchedAtEpochSecond) {
            this.carriageCountByLine = Map.copyOf(carriageCountByLine);
            this.adviceByKey = Map.copyOf(adviceByKey);
            this.fetchedAtEpochSecond = fetchedAtEpochSecond;
        }

        public int carriageCount(String lineName) {
            Integer count = carriageCountByLine.get(normalize(lineName));
            return count == null ? 0 : count;
        }

        public String boardingAdvice(String lineName, String stationName, String exitName) {
            return adviceByKey.get(adviceKey(lineName, stationName, exitName));
        }

        public boolean isEmpty() {
            return carriageCountByLine.isEmpty() && adviceByKey.isEmpty();
        }
    }

    /** Returns the cached referential, refreshing it when older than the refresh interval. */
    public static CarriageReferential getOrFetchReferential() {
        CarriageReferential referential = cachedReferential;
        long now = Instant.now().getEpochSecond();
        if (referential.isEmpty()
                || now - referential.fetchedAtEpochSecond > REFRESH_INTERVAL_SECONDS) {
            try {
                List<CarriagePosition> rows = fetch();
                if (!rows.isEmpty()) {
                    cachedReferential = buildReferential(rows, now);
                    referential = cachedReferential;
                }
            } catch (Exception e) {
                logger.warn("Could not refresh positionnement-dans-la-rame referential: {}", e.getMessage());
            }
        }
        return referential;
    }

    /** Parses a referential already loaded as JSON (used by the fetcher and unit tests). */
    public static List<CarriagePosition> parse(JsonNode root) {
        List<CarriagePosition> rows = new ArrayList<>();
        if (root == null || !root.isArray()) return rows;
        for (JsonNode el : root) {
            String lineId = el.path("line_id").asText(null);
            String lineName = el.path("line_name").asText(null);
            String fromName = el.path("from_name").asText(null);
            String toName = el.path("to_name").asText(null);
            String positionAverage = el.path("position_average").asText(null);
            String equipmentType = el.path("equipment_type").asText(null);
            int position = el.path("position").asInt(0);
            int positionMax = el.path("position_max").asInt(0);
            if (lineName == null || fromName == null || toName == null) continue;
            rows.add(new CarriagePosition(
                    lineId, lineName, fromName, toName, positionAverage, position, positionMax, equipmentType));
        }
        return rows;
    }

    /** Builds the referential view from the raw rows. */
    public static CarriageReferential buildReferential(List<CarriagePosition> rows, long fetchedAtEpochSecond) {
        Map<String, Integer> carriageCountByLine = new HashMap<>();
        Map<String, String> adviceByKey = new HashMap<>();
        for (CarriagePosition row : rows) {
            if (row.positionMax() >= 2) {
                carriageCountByLine.merge(normalize(row.lineName()), row.positionMax(), Math::max);
            }
            if (row.positionAverage() != null && !row.positionAverage().isBlank()) {
                adviceByKey.putIfAbsent(
                        adviceKey(row.lineName(), row.fromName(), row.toName()),
                        row.positionAverage());
            }
        }
        return new CarriageReferential(carriageCountByLine, adviceByKey, fetchedAtEpochSecond);
    }

    /** Fetches the referential rows from the IDFM open-data API. */
    public static List<CarriagePosition> fetch() throws IOException {
        URL url = URI.create(POSITIONNEMENT_URL).toURL();
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("Accept-Encoding", "gzip");
        conn.setConnectTimeout(30_000);
        conn.setReadTimeout(120_000);

        String odsToken = dotenv.get("ODS_TOKEN", null);
        if (odsToken != null && !odsToken.isBlank()) {
            conn.setRequestProperty("Authorization", "Apikey " + odsToken);
        }

        try {
            InputStream raw = conn.getInputStream();
            String encoding = conn.getContentEncoding();
            InputStream is = (encoding != null && encoding.equalsIgnoreCase("gzip"))
                ? new GZIPInputStream(raw)
                : raw;
            ObjectMapper mapper = new ObjectMapper();
            try (InputStreamReader isr = new InputStreamReader(is, StandardCharsets.UTF_8)) {
                return parse(mapper.readTree(isr));
            }
        } finally {
            conn.disconnect();
        }
    }

    /** Normalizes a line or station name: uppercase, unaccented, hyphens and spaces collapsed. */
    public static String normalize(String name) {
        if (name == null) return "";
        String normalized = Normalizer.normalize(name.trim(), Normalizer.Form.NFKD)
                .replaceAll("\\p{M}", "")
                .replace("(", " ")
                .replace(")", " ")
                .replace("'", " ")
                .replace("’", " ")
                .toUpperCase(Locale.ROOT);
        return normalized
                .replace("-", " ")
                .replaceAll("\\s+", " ")
                .trim();
    }

    /** Builds the (line, station, exit) lookup key of the referential. */
    public static String adviceKey(String lineName, String stationName, String exitName) {
        return normalize(lineName) + "|" + normalize(stationName) + "|" + normalize(exitName);
    }
}
