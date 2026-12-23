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

    /** The angle a view starts with, and the one a reset returns to. */
    float DEFAULT_FIELD_OF_VIEW_DEGREES = 45.0f;

    /**
     * The narrowest field of view worth offering.
     *
     * <p>The maths works down to a hair's width, but a view that narrow is indistinguishable from a
     * parallel one while still costing the depth distortion of a pinhole camera, and the distance needed
     * to frame a part grows without limit as the angle closes. Both limits are therefore about what a
     * person can use, not about what the projection can compute.</p>
     */
    float MINIMUM_FIELD_OF_VIEW_DEGREES = 10.0f;

    /**
     * The widest field of view worth offering.
     *
     * <p>Past about this the edges of a part bow, which a person reads as a defect in the picture rather
     * than as a wide view. The record itself accepts anything under 180 degrees; this is the limit of
     * what a control should slide to.</p>
     */
    float MAXIMUM_FIELD_OF_VIEW_DEGREES = 120.0f;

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
