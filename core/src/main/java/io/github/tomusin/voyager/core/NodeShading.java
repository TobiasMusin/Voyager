package io.github.tomusin.voyager.core;

/**
 * How a logical node's material says its surface reflects light: ambient, specular and emission
 * colours and a shininess exponent.
 *
 * <p>{@link NodeMaterial} carries the diffuse colour and opacity, which is what answers "what colour
 * is this part, and is it see-through". These four factors answer the other question — why the same
 * red looks flat and chalky in one file and glossy in another. A JT material attribute stores them
 * beside the diffuse colour, and a viewer that ignores them draws every part with the same made-up
 * response no matter what the author set, which is how a scene full of colour ends up looking black:
 * the ambient floor the file asked for (usually 0.2) never reaches the picture.</p>
 *
 * <p>It is a companion of {@link NodeMaterial} rather than extra components of it, because the two
 * answer different questions and change for different reasons. A host that recolours a part says
 * nothing about how it reflects, and a shading change says nothing about its colour; keeping them
 * apart means a colour override never silently resets the authored reflection, and the pair can be
 * carried to a renderer without widening the colour record every caller already builds.</p>
 *
 * <p>Components are floats in [0,1] exactly as the file stored them; nothing here converts colour
 * spaces. Shininess is the exponent as stored — JT files in the wild carry 15 or 35, which is a far
 * broader highlight than a glossy-plastic shader constant, and that difference is the author's.</p>
 *
 * @param ambientR  red ambient reflectance
 * @param ambientG  green ambient reflectance
 * @param ambientB  blue ambient reflectance
 * @param specularR red specular reflectance
 * @param specularG green specular reflectance
 * @param specularB blue specular reflectance
 * @param emissionR red light the surface gives off itself
 * @param emissionG green light the surface gives off itself
 * @param emissionB blue light the surface gives off itself
 * @param shininess specular exponent, at least 1
 */
public record NodeShading(float ambientR, float ambientG, float ambientB,
        float specularR, float specularG, float specularB,
        float emissionR, float emissionG, float emissionB,
        float shininess) {

    /**
     * The response to draw with when a file states none.
     *
     * <p>Chosen to be the shading Voyager's shader used to hardcode, so a file with no material
     * attribute looks the way it did before these factors were read.</p>
     */
    public static final NodeShading DEFAULT =
            new NodeShading(0.14f, 0.14f, 0.14f, 0.3f, 0.3f, 0.3f, 0.0f, 0.0f, 0.0f, 72.0f);

    public NodeShading {
        ambientR = clamp(ambientR);
        ambientG = clamp(ambientG);
        ambientB = clamp(ambientB);
        specularR = clamp(specularR);
        specularG = clamp(specularG);
        specularB = clamp(specularB);
        emissionR = clamp(emissionR);
        emissionG = clamp(emissionG);
        emissionB = clamp(emissionB);
        // A zero or negative exponent makes pow(dot, exponent) a constant, which paints the whole
        // surface with the specular colour, so a broken value has to be pushed up to a real lobe.
        shininess = Float.isFinite(shininess) ? Math.max(1.0f, shininess) : DEFAULT.shininess();
    }

    /**
     * The ten components in upload order — ambient, specular, emission, shininess — for a shader.
     *
     * <p>A fresh array each call, like {@link NodeMaterial#rgba()}; the renderer copies it into
     * uniforms once per entry, so nothing holds onto it.</p>
     */
    public float[] toFloatArray() {
        return new float[] {ambientR, ambientG, ambientB, specularR, specularG, specularB,
                emissionR, emissionG, emissionB, shininess};
    }

    private static float clamp(float value) {
        if (!Float.isFinite(value) || value < 0.0f) {
            return 0.0f;
        }
        return value > 1.0f ? 1.0f : value;
    }
}
