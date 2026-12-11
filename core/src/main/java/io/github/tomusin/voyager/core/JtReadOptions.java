package io.github.tomusin.voyager.core;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ForkJoinPool;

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
 *                       means "half the available processors". Ignored when {@code pool}
 *                       is supplied
 * @param pool           shared decode pool for every file read with these options, so
 *                       reading many files costs one pool instead of one per file and
 *                       phase. The reader never closes it; the caller does. When
 *                       {@code null} each phase sizes its own pool from
 *                       {@code parallelism}
 */
public record JtReadOptions(LodPolicy lod, List<Integer> lodTiers, NormalPolicy normals,
                            boolean decodeGeometry, boolean strictGeometry, int parallelism,
                            ForkJoinPool pool) {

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
        return new JtReadOptions(LodPolicy.LOD0_ONLY, List.of(), NormalPolicy.NORMALIZED, true, true, 0, null);
    }

    public JtReadOptions withLod(LodPolicy policy) {
        return new JtReadOptions(policy, lodTiers, normals, decodeGeometry, strictGeometry, parallelism, pool);
    }

    /**
     * Applies a level-of-detail selection written the way the command line spells it:
     * {@code finest} (the default, the first tier of each span that has geometry), {@code all}, or a
     * comma separated list of tier levels such as {@code 0,1}. It is the same choice
     * {@link LodSelector} applies when geometry is consumed, so one string drives both.
     */
    public JtReadOptions withLod(String spec) {
        LodSelector.Selection selection = LodSelector.Selection.parse(spec);
        return selection.policy() == LodPolicy.EXPLICIT
                ? withLodTiers(selection.tiers().stream().mapToInt(Integer::intValue).toArray())
                : new JtReadOptions(selection.policy(), List.of(), normals, decodeGeometry,
                        strictGeometry, parallelism, pool);
    }

    public JtReadOptions withLodTiers(int... tiers) {
        List<Integer> boxed = Arrays.stream(tiers).boxed().toList();
        return new JtReadOptions(LodPolicy.EXPLICIT, boxed, normals, decodeGeometry, strictGeometry, parallelism, pool);
    }

    public JtReadOptions withNormals(NormalPolicy policy) {
        return new JtReadOptions(lod, lodTiers, policy, decodeGeometry, strictGeometry, parallelism, pool);
    }

    public JtReadOptions withDecodeGeometry(boolean decode) {
        return new JtReadOptions(lod, lodTiers, normals, decode, strictGeometry, parallelism, pool);
    }

    public JtReadOptions withStrictGeometry(boolean strict) {
        return new JtReadOptions(lod, lodTiers, normals, decodeGeometry, strict, parallelism, pool);
    }

    public JtReadOptions withParallelism(int workers) {
        return new JtReadOptions(lod, lodTiers, normals, decodeGeometry, strictGeometry, workers, pool);
    }

    /** Uses {@code sharedPool} for every parse phase of every file read with these options. */
    public JtReadOptions withPool(ForkJoinPool sharedPool) {
        return new JtReadOptions(lod, lodTiers, normals, decodeGeometry, strictGeometry, parallelism, sharedPool);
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
