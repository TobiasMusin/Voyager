package io.github.tomusin.voyager.pmi;

import java.util.List;

import io.github.tomusin.voyager.datastructures.CoordF32;

/**
 * A saved camera view.
 * <p>
 * A model view is the viewer's camera state as the CAD system left it: where the eye sits, where it
 * looks, and how the viewport is framed. The angle and the view angle together decide how the view
 * is interpreted - an angle of zero means an orthographic view, otherwise the angle is the field of
 * view in radians.
 *
 * @param eyeDirection     the direction the camera looks, the third component left empty by the spec
 * @param angle            the field of view in radians, 0 for orthographic
 * @param eyePosition      the camera position
 * @param targetPoint      the point the camera looks at
 * @param viewAngle        the up-direction basis
 * @param viewportDiameter the diameter of the sphere the view fits, 0 when unspecified
 * @param active           true when this is the view the file marks current
 * @param viewId           the file's own id for the view, referenced by the CAD tag indices
 * @param nameStringId     the view name's index into the PMI string table, or -1
 * @param properties       the view's PMI properties, e.g. {@code shadingStyle} or the background colours
 */
public record PmiModelView(CoordF32 eyeDirection, float angle, CoordF32 eyePosition, CoordF32 targetPoint,
        CoordF32 viewAngle, float viewportDiameter, boolean active, int viewId, int nameStringId,
        List<PmiProperty> properties) {

    public PmiModelView {
        properties = List.copyOf(properties);
    }

    public boolean isOrthographic() {
        return angle == 0.0f;
    }

    /** The named property, or null when the view does not carry it. */
    public PmiProperty property(String key) {
        for (PmiProperty property : properties) {
            if (key.equals(property.key())) {
                return property;
            }
        }
        return null;
    }
}
