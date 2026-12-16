package io.github.tomusin.voyager.core;

import java.util.Objects;

/**
 * A length unit, expressed relative to millimetres.
 *
 * <p>Voyager has no unit awareness inside a file: a JT file carries bare numbers and does not reliably
 * declare what they mean, and guessing wrong is worse than asking. So a scene is drawn in
 * <em>millimetres</em> and a file's numbers are interpreted through one scale - see
 * {@link io.github.tomusin.voyager.core.hub.RenderScene#setModelScale(float)}. This enum exists so a host writes
 * {@code Units.METRE.factorTo(Units.MILLIMETRE)} instead of a magic {@code 1000.0f}, and so the
 * conversions a host shows its user are the same ones Voyager used.</p>
 */
public enum Units {
    NANOMETRE("nanometre", 1.0e-6f),
    MICROMETRE("micrometre", 1.0e-3f),
    /** The unit a Voyager scene draws in: the de-facto CAD default. */
    MILLIMETRE("millimetre", 1.0f),
    CENTIMETRE("centimetre", 10.0f),
    METRE("metre", 1000.0f),
    KILOMETRE("kilometre", 1.0e6f),
    /** A thousandth of an inch. */
    THOU("thou", 0.0254f),
    INCH("inch", 25.4f),
    FOOT("foot", 304.8f);

    private final String label;
    /** How many millimetres one of this unit is. */
    private final float millimetres;

    Units(String label, float millimetres) {
        this.label = label;
        this.millimetres = millimetres;
    }

    /** Human-readable name for a picker. */
    public String label() {
        return label;
    }

    /**
     * The multiplier that turns a length in this unit into the same length in {@code target}.
     *
     * <p>{@code MILLIMETRE.factorTo(METRE)} is {@code 0.001f}; {@code METRE.factorTo(MILLIMETRE)} is
     * {@code 1000.0f}. Multiplying by it and then by {@code target.factorTo(this)} returns the original
     * length to within float rounding.</p>
     */
    public float factorTo(Units target) {
        return millimetres / Objects.requireNonNull(target, "target").millimetres;
    }

    /** How many millimetres one of this unit is. */
    public float millimetresPerUnit() {
        return millimetres;
    }
}
