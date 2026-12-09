package io.github.tomusin.voyager.core;

/**
 * How authored vertex normals are represented in a snapshot.
 *
 * <p>JT stores normals as quantized codes that dequantize to vectors whose length
 * is only approximately one. {@link #NORMALIZED} rescales them once, at decode
 * time, so every consumer sees one representation and can feed them straight to a
 * GPU; {@link #RAW} keeps the stored magnitude, which is what a bit-exact
 * round-trip back to JT needs.
 */
public enum NormalPolicy {
    /** Unit-length normals. Default. */
    NORMALIZED,
    /** Dequantized as stored, magnitude included. */
    RAW
}
