package io.github.tomusin.voyager.viewer.render;

import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * How the picture is drawn, as opposed to what is in it.
 *
 * <p>The standalone viewer toggles these with the F, E, V and C keys and the scene graph window's
 * checkboxes; an embedding host exposes them however it likes. They are a value object rather than
 * setters so a host can keep one options object and hand it to every frame.</p>
 *
 * @param faces           fill the triangles
 * @param edges           stroke the triangle edges over the fill
 * @param vertices        draw the vertices as points
 * @param coordinateColor colour by world position instead of lighting the surface
 */
public record DrawOptions(boolean faces, boolean edges, boolean vertices, boolean coordinateColor) {

    public static final DrawOptions DEFAULT = new DrawOptions(true, false, false, false);

    public DrawOptions withFaces(boolean enabled) {
        return new DrawOptions(enabled, edges, vertices, coordinateColor);
    }

    public DrawOptions withEdges(boolean enabled) {
        return new DrawOptions(faces, enabled, vertices, coordinateColor);
    }

    public DrawOptions withVertices(boolean enabled) {
        return new DrawOptions(faces, edges, enabled, coordinateColor);
    }

    public DrawOptions withCoordinateColor(boolean enabled) {
        return new DrawOptions(faces, edges, vertices, enabled);
    }
}
