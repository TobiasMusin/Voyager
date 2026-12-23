package io.github.tomusin.voyager.core.render;

/**
 * How a surface's normal is chosen for a pixel.
 *
 * <p>A tessellated part is a pile of flat triangles; the picture only looks like the smooth solid the
 * CAD model describes if the normal is made to vary across a triangle instead of being the plane of it.
 * Which normal a renderer is allowed to use is the whole difference between the two looks, and it is a
 * choice rather than a fact: the same geometry reads as a machined casting with one and as a faceted
 * low-poly proxy with the other.</p>
 *
 * <p>The two modes differ in where the normal comes from, not in how it is lit:</p>
 *
 * <ul>
 *   <li>{@link #SMOOTH} interpolates the normal the file authored for each corner of each triangle, so
 *       a coarse patch of triangles shades as the curved surface it approximates. This is what a CAD
 *       tessellation is meant to look like, and what the original JT renderers show.</li>
 *   <li>{@link #FLAT} uses the plane of the triangle itself, so every triangle is one flat tone and the
 *       faceting is visible. It is the honest answer for geometry with no authored normals, and it is
 *       what a viewer wants when checking where the tessellation actually put its triangles.</li>
 * </ul>
 *
 * <p>Smooth shading can only be as good as the normals the file carries. A tessellation that stores one
 * normal per corner rather than one per face is stating the surface it came from, and that is the data
 * {@link #SMOOTH} uses; a file with no normals at all falls back to the flat one no matter what was
 * asked for, because inventing a smooth normal by averaging the faces around a vertex turns a sharp
 * crease into a rounded one and can make two oppositely wound coplanar faces cancel out.</p>
 */
public enum ShadingMode {

    /** Interpolate the normals the file authored per triangle corner. */
    SMOOTH,

    /** Use the plane of each triangle. */
    FLAT;

    /** The mode a viewer starts in: what the file's author intended the part to look like. */
    public static ShadingMode defaultMode() {
        return SMOOTH;
    }

    /**
     * The mode a name from a host's settings refers to, or {@code null} when the name is not one.
     *
     * <p>Hosts store this in a preferences store as the enum's name. Returning null rather than
     * throwing lets a caller fall back to the default instead of failing over a value written by a
     * different version.</p>
     */
    public static ShadingMode fromName(String name) {
        if (name == null) {
            return null;
        }
        for (ShadingMode mode : values()) {
            if (mode.name().equalsIgnoreCase(name.trim())) {
                return mode;
            }
        }
        return null;
    }
}
