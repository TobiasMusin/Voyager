package io.github.tomusin.voyager.core.plmxml;

import java.util.List;

import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.NodeShading;

/**
 * A handful of materials for a viewer that has no library to read.
 *
 * <p>{@link MaterialLibrary} is the right answer whenever the host has one: the numbers in it are
 * the ones the authoring system used, and a part then looks here the way it looks there. Not every host
 * has a library — a standalone viewer opening a bare JT file has nothing to read — and a viewer with no
 * material control at all can only ever offer the colour picker, which changes the diffuse colour and
 * leaves the invented gloss in place. That is how a part the author made matt ends up shiny in a picture
 * meant to document it.</p>
 *
 * <p>So these few carry a plausible ambient floor, specular colour and exponent alongside the colour, in
 * the same shape a library entry has, and are offered as {@link MaterialLibrary.Entry} so a caller does
 * not need two code paths. They are a fallback, not a substitute: a host with a library must use it,
 * because nothing here is the material of any particular part.</p>
 */
public final class MaterialPresets {

    private MaterialPresets() {
    }

    /**
     * The presets, in the order they should be offered: plain to shiny, so the list reads as a scale
     * rather than as a bag of names.
     *
     * <p>The numbers are invented, and meant to span the useful range: a matte material sits near a
     * shininess of 0.1 with a specular barely above a third of the diffuse, while a lacquered one goes
     * past 0.7 with a specular close to white. They are chosen so that a preset and a library entry next
     * to each other in the same list do not look like they came from different planets.</p>
     */
    public static List<MaterialLibrary.Entry> entries() {
        return List.of(
                entry("Matte", 0.62f, 0.62f, 0.62f, 0.30f, 0.06f, 0.09f),
                entry("Plastic", 0.55f, 0.56f, 0.58f, 0.26f, 0.16f, 0.22f),
                entry("Metal", 0.62f, 0.63f, 0.66f, 0.20f, 0.55f, 0.55f),
                entry("Lacquer", 0.42f, 0.47f, 0.62f, 0.18f, 0.80f, 0.85f),
                entry("Rubber", 0.20f, 0.20f, 0.21f, 0.22f, 0.05f, 0.10f));
    }

    /**
     * One preset. The three reflection numbers are the ambient floor, the specular strength and the
     * shininess as the 0..1 fraction a library file uses, so the same conversion applies to both.
     */
    private static MaterialLibrary.Entry entry(String name, float red, float green, float blue,
            float ambient, float specular, float shininess) {
        NodeMaterial material = new NodeMaterial(red, green, blue, 1.0f);
        NodeShading shading = new NodeShading(ambient, ambient, ambient,
                specular, specular, specular, 0.0f, 0.0f, 0.0f,
                MaterialLibrary.toExponent(shininess));
        return new MaterialLibrary.Entry("preset:" + name, name, material, shading, "BlinnPhong");
    }
}
