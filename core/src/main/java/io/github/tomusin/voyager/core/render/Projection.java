package io.github.tomusin.voyager.core.render;

/**
 * How the 3D scene is flattened onto the surface.
 *
 * <p>A tagged pair of records rather than a flag and a number, because the two projections are sized
 * differently and a caller that has to check a kind before reading a field is a caller that will get
 * it wrong. Pattern matching on the type is the whole check.</p>
 *
 * <p>Orthographic views are sized by the visible world <em>height</em> in scene units, which is the
 * number a draughtsman cares about: "this window shows 40 millimetres of the part".</p>
 */
public sealed interface Projection {

    /** A pinhole camera: parallel lines meet at a vanishing point. */
    record Perspective(float fovDegrees) implements Projection {
        public Perspective {
            if (!(fovDegrees > 0.0f && fovDegrees < 180.0f)) {
                throw new IllegalArgumentException("A field of view must be between 0 and 180 degrees: " + fovDegrees);
            }
        }
    }

    /**
     * A parallel projection: no perspective, so parallel edges stay parallel.
     *
     * @param viewHeight the height of the visible world in scene units; must be positive
     */
    record Orthographic(float viewHeight) implements Projection {
        public Orthographic {
            if (!(viewHeight > 0.0f)) {
                throw new IllegalArgumentException("An orthographic view needs a positive height: " + viewHeight);
            }
        }
    }

    static Projection perspective(float fovDegrees) {
        return new Perspective(fovDegrees);
    }

    static Projection orthographic(float viewHeight) {
        return new Orthographic(viewHeight);
    }
}
