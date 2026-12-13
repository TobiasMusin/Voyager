package io.github.tomusin.voyager.pmi;

import io.github.tomusin.voyager.datastructures.CoordF32;

/**
 * The frame and common display fields of a generic PMI entity.
 * <p>
 * A frame flag of 2 means the writer did not store a frame: it still emitted the bytes, all zero,
 * so {@link #origin()} and the axes are null in that case and the entity is positioned by its text
 * and polyline data instead.
 *
 * @param labelStringId the entity label's index into the PMI string table, or -1
 * @param frameFlag     1 = a frame is stored, 2 = the frame was left out
 * @param origin        the frame origin, null when no frame was stored
 * @param xAxis         the frame x axis, null when no frame was stored
 * @param yAxis         the frame y axis, null when no frame was stored
 * @param textHeight    the default text height of the entity
 * @param symbolValid   true when the entity carries a symbol to draw
 */
public record PmiBaseData(int labelStringId, int frameFlag, CoordF32 origin, CoordF32 xAxis, CoordF32 yAxis,
        float textHeight, boolean symbolValid) {

    public boolean hasFrame() {
        return origin != null;
    }
}
