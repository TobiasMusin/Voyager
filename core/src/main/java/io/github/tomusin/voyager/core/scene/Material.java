package io.github.tomusin.voyager.core.scene;

import java.util.Arrays;

/**
 * The subset of a glTF material that Voyager models: the metallic-roughness PBR factors.
 *
 * <p>Textures, the specular-glossiness extension and the remaining KHR material extensions are not
 * modelled. JT carries appearance information of its own, and mapping a texture chain onto JT's
 * appearance model is a separate problem from reading one; modelling half of it would suggest the
 * mapping exists. Absent properties hold their glTF-specified default, so a material read from a
 * document that states nothing is indistinguishable from one that states the defaults.
 *
 * @param index           position in the document's {@code materials} array
 * @param name            optional document name, may be null
 * @param baseColorFactor rgba in [0,1], always four components
 * @param metallicFactor  linear metallic factor
 * @param roughnessFactor linear roughness factor
 * @param emissiveFactor  rgb in [0,1], always three components
 * @param doubleSided     whether the geometry is lit from both faces
 */
public record Material(int index, String name, float[] baseColorFactor, float metallicFactor,
                       float roughnessFactor, float[] emissiveFactor, boolean doubleSided) {

    public static final float[] DEFAULT_BASE_COLOR = {1, 1, 1, 1};
    public static final float[] DEFAULT_EMISSIVE = {0, 0, 0};

    public Material {
        if (index < 0) throw new IllegalArgumentException("Material index must not be negative");
        baseColorFactor = baseColorFactor == null ? DEFAULT_BASE_COLOR.clone() : baseColorFactor.clone();
        emissiveFactor = emissiveFactor == null ? DEFAULT_EMISSIVE.clone() : emissiveFactor.clone();
        if (baseColorFactor.length != 4) {
            throw new IllegalArgumentException("baseColorFactor needs four components");
        }
        if (emissiveFactor.length != 3) {
            throw new IllegalArgumentException("emissiveFactor needs three components");
        }
    }

    @Override
    public float[] baseColorFactor() {
        return baseColorFactor.clone();
    }

    @Override
    public float[] emissiveFactor() {
        return emissiveFactor.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Material that
                && index == that.index
                && metallicFactor == that.metallicFactor
                && roughnessFactor == that.roughnessFactor
                && doubleSided == that.doubleSided
                && Arrays.equals(baseColorFactor, that.baseColorFactor)
                && Arrays.equals(emissiveFactor, that.emissiveFactor)
                && java.util.Objects.equals(name, that.name);
    }

    @Override
    public int hashCode() {
        int result = java.util.Objects.hash(index, name, metallicFactor, roughnessFactor, doubleSided);
        result = 31 * result + Arrays.hashCode(baseColorFactor);
        return 31 * result + Arrays.hashCode(emissiveFactor);
    }
}
