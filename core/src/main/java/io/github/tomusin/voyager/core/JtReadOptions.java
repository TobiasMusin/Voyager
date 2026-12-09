package io.github.tomusin.voyager.core;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Knobs for {@link JtFile#open(java.nio.file.Path, JtReadOptions)}.
 *
 * @param lod            which level-of-detail tiers the snapshot exposes
 * @param lodTiers       tier indices used when {@code lod} is {@link LodPolicy#EXPLICIT},
 *                       finest first; empty for the other policies
 * @param normals        how authored normals are represented
 * @param decodeGeometry attach decoded geometry to nodes at all. Turn it off to get
 *                       the scene graph, names and metadata cheaply
 * @param strictGeometry reject a whole mesh when one of its streams is unusable
 *                       (default, and what keeps exports byte-stable). When false, a
 *                       damaged stream is dropped and the rest of the mesh is kept,
 *                       which is what an interactive renderer usually wants
 * @param parallelism    worker threads for the independent parse phases; {@code 0}
 *                       means "one per available processor"
 */
public record JtReadOptions(LodPolicy lod, List<Integer> lodTiers, NormalPolicy normals,
                            boolean decodeGeometry, boolean strictGeometry, int parallelism) {

    public JtReadOptions {
        lod = lod == null ? LodPolicy.LOD0_ONLY : lod;
        normals = normals == null ? NormalPolicy.NORMALIZED : normals;
        lodTiers = lodTiers == null ? List.of() : List.copyOf(lodTiers);
        if (parallelism < 0) throw new IllegalArgumentException("parallelism must be >= 0, was " + parallelism);
        for (Integer tier : lodTiers) {
            if (tier == null || tier < 0) throw new IllegalArgumentException("lodTiers must be non-negative: " + lodTiers);
        }
    }

    /** LOD0 only, normalized normals, geometry decoded, strict validation, default parallelism. */
    public static JtReadOptions defaults() {
        return new JtReadOptions(LodPolicy.LOD0_ONLY, List.of(), NormalPolicy.NORMALIZED, true, true, 0);
    }

    public JtReadOptions withLod(LodPolicy policy) {
        return new JtReadOptions(policy, lodTiers, normals, decodeGeometry, strictGeometry, parallelism);
    }

    public JtReadOptions withLodTiers(int... tiers) {
        List<Integer> boxed = Arrays.stream(tiers).boxed().toList();
        return new JtReadOptions(LodPolicy.EXPLICIT, boxed, normals, decodeGeometry, strictGeometry, parallelism);
    }

    public JtReadOptions withNormals(NormalPolicy policy) {
        return new JtReadOptions(lod, lodTiers, policy, decodeGeometry, strictGeometry, parallelism);
    }

    public JtReadOptions withDecodeGeometry(boolean decode) {
        return new JtReadOptions(lod, lodTiers, normals, decode, strictGeometry, parallelism);
    }

    public JtReadOptions withStrictGeometry(boolean strict) {
        return new JtReadOptions(lod, lodTiers, normals, decodeGeometry, strict, parallelism);
    }

    public JtReadOptions withParallelism(int workers) {
        return new JtReadOptions(lod, lodTiers, normals, decodeGeometry, strictGeometry, workers);
    }

    /** Maps a {@link NormalPolicy} onto the exporter's spelling, for CLI round-tripping. */
    public static NormalPolicy parseNormals(String text) {
        Objects.requireNonNull(text, "text");
        String normalized = text.trim().toLowerCase();
        return switch (normalized) {
            case "normalized", "unit" -> NormalPolicy.NORMALIZED;
            case "raw", "as-stored", "verbatim" -> NormalPolicy.RAW;
            default -> throw new IllegalArgumentException(
                    "Unknown normals policy '" + text + "'; expected normalized, unit, raw, as-stored or verbatim");
        };
    }
}
