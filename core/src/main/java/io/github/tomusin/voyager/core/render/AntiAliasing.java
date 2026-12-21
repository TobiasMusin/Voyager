package io.github.tomusin.voyager.core.render;

/**
 * How many samples a surface should take per pixel.
 *
 * <p>Core cannot ask a driver what it is capable of — that is an OpenGL question, and Core has no GL
 * dependency — so a requested count travels as a number and each surface lowers it to what it can
 * actually build. A renderer never sees the result: multisampling is entirely between a surface and
 * the driver, which is why this lives next to {@link GraphicsSurface} rather than on
 * {@link io.github.tomusin.voyager.core.render.RendererHandle}.</p>
 *
 * <h2>Why only powers of two</h2>
 *
 * <p>Every GL implementation that multisamples supports the power-of-two counts, and a driver's
 * {@code GL_MAX_SAMPLES} is a ceiling on them. A request for 3 or 6 has no meaning to a driver — it
 * picks a supported count of its own and says nothing — so it is rejected here instead, where the
 * caller gets an exception rather than a surprise.</p>
 */
public final class AntiAliasing {

    /**
     * The sample counts that may be asked for: 0 for none, then the multisample counts a GL 3.3
     * implementation is expected to offer. Anything else is rejected rather than rounded, because a
     * host that asks for 3 wants to be told it cannot have it, not quietly given 4.
     */
    public static final int[] SUPPORTED_SAMPLE_COUNTS = {0, 2, 4, 8, 16};

    /** No multisampling: one sample per pixel, the way a frame looked before this existed. */
    public static final int NONE = 0;

    private AntiAliasing() {
    }

    /** Whether a count is one that may be requested. */
    public static boolean isSupportedSampleCount(int count) {
        for (int supported : SUPPORTED_SAMPLE_COUNTS) {
            if (supported == count) {
                return true;
            }
        }
        return false;
    }

    /**
     * Checks a requested count.
     *
     * @param count samples per pixel
     * @return {@code count}, so a caller can validate and use the value in one expression
     * @throws IllegalArgumentException if {@code count} is not one of
     *                                  {@link #SUPPORTED_SAMPLE_COUNTS}
     */
    public static int requireSupportedSampleCount(int count) {
        if (!isSupportedSampleCount(count)) {
            throw new IllegalArgumentException("Sample count must be one of "
                    + java.util.Arrays.toString(SUPPORTED_SAMPLE_COUNTS) + ", not " + count);
        }
        return count;
    }

    /**
     * A name for a count, for a picker or a status line.
     *
     * <p>{@code 0} reads as "off" rather than "0x", which is what a person looking for the setting
     * expects to find.</p>
     */
    public static String label(int count) {
        return count <= 0 ? "Off" : count + "x";
    }
}
