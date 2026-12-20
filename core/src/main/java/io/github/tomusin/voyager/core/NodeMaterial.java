package io.github.tomusin.voyager.core;

/**
 * The diffuse colour and opacity a logical node's material attribute carries.
 *
 * <p>JT stores far more in a material attribute (ambient, specular and emission colours, shininess,
 * reflectivity, bumpiness), but a node's own element decides the shape's shading; the attribute's job
 * in the logical scene graph is to say what colour this place in the tree is. Diffuse and alpha are
 * what a viewer needs to answer "why is this part red and see-through", so they are the only parts
 * carried here. How the surface reflects light is a separate value, {@link NodeShading}; reflectivity
 * and bumpiness have no effect Voyager can act on and stay readable through {@link Attributes}.</p>
 *
 * <p>Components are floats in [0,1] exactly as the file stored them; nothing here converts colour
 * spaces, because Voyager does not know what the authoring system assumed.</p>
 *
 * @param red   red component
 * @param green green component
 * @param blue  blue component
 * @param alpha opacity, 1 for fully opaque
 */
public record NodeMaterial(float red, float green, float blue, float alpha) {

    /** The colour to draw with when a file states none. */
    public static final NodeMaterial DEFAULT = new NodeMaterial(0.48f, 0.48f, 0.48f, 1.0f);

    public NodeMaterial {
        red = clamp(red);
        green = clamp(green);
        blue = clamp(blue);
        alpha = clamp(alpha);
    }

    /** True when anything behind this node should show through. */
    public boolean isTransparent() {
        return alpha < 1.0f;
    }

    /** The four components in rgba order, for a shader upload. */
    public float[] rgba() {
        return new float[] {red, green, blue, alpha};
    }

    private static float clamp(float value) {
        if (!Float.isFinite(value) || value < 0.0f) {
            return 0.0f;
        }
        return value > 1.0f ? 1.0f : value;
    }
}
