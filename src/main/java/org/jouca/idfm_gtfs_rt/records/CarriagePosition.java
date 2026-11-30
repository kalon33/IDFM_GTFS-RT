package org.jouca.idfm_gtfs_rt.records;

/**
 * One row of the IDFM open-data {@code positionnement-dans-la-rame} referential.
 *
 * <p>At station {@code fromName}, on line {@code lineName}, to reach the exit or connection
 * {@code toName}, the recommended place to stand is carriage {@code position} out of
 * {@code positionMax} carriages (train length), summarized by {@code positionAverage}
 * ("Avant", "Milieu" or "Arrière").</p>
 *
 * @param lineId          RATP line identifier (e.g. "C01375")
 * @param lineName        commercial line name matching GTFS route_short_name (e.g. "9")
 * @param fromName        name of the boarding station
 * @param toName          name of the exit or connection to reach
 * @param positionAverage coarse position of the recommended carriage ("Avant", "Milieu", "Arrière")
 * @param position        recommended carriage, 1-based from the front of the train
 * @param positionMax     total number of carriages of the train (train length)
 * @param equipmentType   type of equipment at the exit (e.g. escalator), may be null
 *
 * @author Jouca
 * @since 1.0
 */
public record CarriagePosition(
        String lineId,
        String lineName,
        String fromName,
        String toName,
        String positionAverage,
        int position,
        int positionMax,
        String equipmentType) {}
