package io.github.tomusin.voyager.core.export;

import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.dslplatform.json.DslJson;
import com.dslplatform.json.JsonWriter;
import com.dslplatform.json.NumberConverter;

import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.model.TreeNode;

/**
 * Exports JT geometry tree nodes to a glTF 2.0 file using DSL-JSON.
 * Two containers are available: {@link Format#GLB} (the default) writes the binary
 * glTF container, streaming the vertex data straight into the file as a BIN chunk;
 * {@link Format#GLTF} writes the JSON container with the vertex data base64-embedded
 * in a data URI. Each tree node with geometry becomes a mesh + node in the glTF scene.
 * Both containers stream: the vertex bytes are pushed through a small staging buffer,
 * so neither one holds the whole payload.
 */
public class GltfExporter {

    /**
     * glTF container written to disk. GLB is the binary container: one JSON chunk
     * followed by one BIN chunk, with the vertex data stored as raw bytes. GLTF is
     * the JSON container, whose single buffer is a base64 data URI, which costs
     * about a third more bytes on disk.
     */
    public enum Format {
        GLB,
        GLTF;

        /** File extension for this container, including the leading dot. */
        public String extension() {
            return this == GLB ? ".glb" : ".gltf";
        }

        public static Format parse(String spec) {
            switch (spec.toLowerCase()) {
                case "glb": return GLB;
                case "gltf": return GLTF;
                default: throw new IllegalArgumentException(
                        "Invalid glTF format: " + spec + " (use glb or gltf)");
            }
        }

        /**
         * The format implied by a file name's extension, or {@code null} when the
         * extension says nothing about the container.
         */
        public static Format fromPath(Path path) {
            String name = path.getFileName().toString().toLowerCase();
            if (name.endsWith(".glb")) return GLB;
            if (name.endsWith(".gltf")) return GLTF;
            return null;
        }
    }

    // GLB container constants (all chunk fields are little-endian uint32).
    private static final int GLB_MAGIC = 0x46546C67;      // "glTF"
    private static final int GLB_VERSION = 2;
    private static final int GLB_JSON_CHUNK = 0x4E4F534A; // "JSON"
    private static final int GLB_BIN_CHUNK = 0x004E4942;  // "BIN\0"
    /** Size of the staging buffer used while streaming the GLB BIN chunk. */
    private static final int BIN_STAGE_BYTES = 64 * 1024;

    /** Prefix of the data URI carrying the single buffer of the JSON container. */
    private static final String DATA_URI_PREFIX = "data:application/octet-stream;base64,";
    /**
     * Size of the staging buffer used while streaming the data URI of the JSON container.
     * A multiple of 12, so the buffer is always drained exactly full and every run handed
     * to the base64 encoder is a whole number of 3-byte groups; only the final, shorter
     * run can carry padding. That keeps the chunked output byte-for-byte what encoding
     * the whole payload at once would produce.
     */
    private static final int B64_STAGE_BYTES = 48 * 1024;
    /** Enough room for the base64 of {@link #B64_STAGE_BYTES}, plus the padding slack. */
    private static final int B64_OUT_BYTES = B64_STAGE_BYTES / 3 * 4 + 4;

    /**
     * What to do with the magnitude of authored vertex normals when writing glTF.
     */
    public enum NormalMode {
        /**
         * Rescale every normal to unit length. The glTF 2.0 specification requires
         * the NORMAL attribute to be normalized, and JT stores some files' authored
         * normals already multiplied by a unit-conversion factor, so their length
         * carries no shading information. This is the default.
         */
        NORMALIZED,
        /**
         * Write the normal vectors exactly as the JT file stores them, including
         * their original magnitude. Useful for byte-for-byte comparison against
         * another reader that does not normalize.
         */
        RAW;

        public static NormalMode parse(String spec) {
            switch (spec.toLowerCase()) {
                case "normalized", "unit": return NORMALIZED;
                case "raw", "as-stored", "verbatim": return RAW;
                default: throw new IllegalArgumentException(
                        "Invalid normal mode: " + spec + " (use normalized or raw)");
            }
        }
    }

    /**
     * Export all nodes with geometry from the given root nodes to a .gltf file,
     * keeping only the finest non-empty tier of each range LOD (the default,
     * matching what a viewer shows and FerroJT's as-shown export), with normals
     * rescaled to unit length.
     */
    public static void export(List<TreeNode> rootNodes, Path outputPath) throws IOException {
        export(rootNodes, outputPath, "finest");
    }

    /**
     * Export with unit-length normals (the default).
     *
     * @see #export(List, Path, String, NormalMode)
     */
    public static void export(List<TreeNode> rootNodes, Path outputPath, String lod) throws IOException {
        export(rootNodes, outputPath, lod, NormalMode.NORMALIZED);
    }

    /**
     * Export nodes with geometry from the given root nodes to a glTF file.
     * The container is chosen from the output file's extension: {@code .glb} writes
     * the binary container, {@code .gltf} writes the JSON container with base64 data,
     * anything else writes GLB.
     *
     * @param lod level-of-detail selection: {@code "finest"} (default) keeps only
     *            the finest non-empty tier of each range LOD; {@code "all"} keeps
     *            every tier; a comma-separated list of levels (e.g. {@code "0,1"})
     *            keeps those tiers. Mirrors FerroJT's {@code to_model} (finest) vs
     *            {@code to_model_with_all_lods} (all).
     * @param normals how to treat the magnitude of authored vertex normals; see
     *                {@link NormalMode}.
     */
    public static void export(List<TreeNode> rootNodes, Path outputPath, String lod, NormalMode normals) throws IOException {
        Format format = Format.fromPath(outputPath);
        export(rootNodes, outputPath, lod, normals, format != null ? format : Format.GLB);
    }

    /**
     * Export nodes with geometry from the given root nodes, writing the container
     * named by {@code format} regardless of the output file's extension.
     */
    public static void export(List<TreeNode> rootNodes, Path outputPath, String lod, NormalMode normals, Format format) throws IOException {
        List<GeoNode> roots = new ArrayList<>(rootNodes.size());
        for (TreeNode root : rootNodes) {
            Matrix4x4f transform = root.getLocalTransform();
            roots.add(new TreeNodeGeo(root, transform != null ? transform : Matrix4x4f.IDENTITY));
        }
        exportNodes(roots, outputPath, lod, normals, format);
    }

    /**
     * Export what a {@link SceneSession} currently shows. This is the hub path: it walks the session
     * instead of the file, so nodes the user hid (and everything under them) are left out, and a
     * session with no edits exports exactly what the file describes.
     *
     * @see #export(List, Path, String, NormalMode)
     */
    public static void export(SceneSession session, Path outputPath) throws IOException {
        export(session, outputPath, "finest");
    }

    /** Export a session with unit-length normals (the default). */
    public static void export(SceneSession session, Path outputPath, String lod) throws IOException {
        export(session, outputPath, lod, NormalMode.NORMALIZED);
    }

    /** Export a session, choosing the container from the output file's extension. */
    public static void export(SceneSession session, Path outputPath, String lod, NormalMode normals) throws IOException {
        Format format = Format.fromPath(outputPath);
        export(session, outputPath, lod, normals, format != null ? format : Format.GLB);
    }

    /** Export a session, writing the container named by {@code format}. */
    public static void export(SceneSession session, Path outputPath, String lod, NormalMode normals, Format format) throws IOException {
        List<GeoNode> roots = new ArrayList<>();
        for (SceneSession.SceneNode root : session.roots()) {
            roots.add(new SessionGeo(root));
        }
        exportNodes(roots, outputPath, lod, normals, format);
    }

    private static void exportNodes(List<? extends GeoNode> rootNodes, Path outputPath, String lod,
            NormalMode normals, Format format) throws IOException {
        LodFilter filter = LodFilter.parse(lod);
        NormalMode normalMode = normals != null ? normals : NormalMode.NORMALIZED;
        List<GeoNode> geometryNodes = new ArrayList<>();
        for (GeoNode root : rootNodes) {
            collectGeometryNodes(root, LodWalk.root(), filter, geometryNodes, new int[1]);
        }

        List<MeshSource> meshes = new ArrayList<>();
        for (GeoNode node : geometryNodes) {
            MeshSource mesh = null;
            try {
                MeshView view = node.mesh();
                if (view == null || !view.hasPositions()) continue;
                if (view.hasNormals()) {
                    // The segment carries authored normals, so un-weld the mesh on its
                    // (vertex, normal) corner pairs and carry the authored normals through.
                    mesh = buildExplodedMeshSource(node, view);
                }
                if (mesh == null) mesh = buildWeldedMeshSource(node, view);
            } catch (IllegalArgumentException exception) {
                System.err.printf("Skipping geometry node %d: %s%n", node.objectID(), exception.getMessage());
                continue;
            }
            if (mesh == null) continue;
            meshes.add(mesh);
        }

        DslJson<Object> dslJson = new DslJson<>();
        JsonWriter writer = dslJson.newWriter();

        // No decodable triangles: still emit a valid glTF carrying the LSG scene
        // graph (nodes/children/names, no meshes). Mirrors FerroJT, which exports
        // an empty-but-valid glTF for PMI/metadata-only files rather than nothing.
        if (meshes.isEmpty()) {
            System.out.println("No decodable triangle geometry found - exporting empty scene graph.");
            writeEmptyGltf(writer, rootNodes);
            try (FileOutputStream fos = new FileOutputStream(outputPath.toFile())) {
                if (format == Format.GLB) {
                    writeGlbContainer(fos, writer, List.of(), normalMode);
                } else {
                    writer.toStream(fos);
                }
            }
            System.out.printf("Exported empty scene graph to %s%n", outputPath);
            return;
        }

        if (format == Format.GLB) {
            // The JSON chunk has to carry the BIN chunk's byte length, so the buffer layout is
            // walked while writing it, and the vertex bytes are then streamed straight to the
            // file. Nothing here grows with the payload beyond one staging buffer.
            writeGltfJson(writer, meshes, false, normalMode);
            try (FileOutputStream fos = new FileOutputStream(outputPath.toFile())) {
                writeGlbContainer(fos, writer, meshes, normalMode);
            }
            System.out.printf("Exported %d mesh(es) to %s%n", meshes.size(), outputPath);
            return;
        }

        try (FileOutputStream fos = new FileOutputStream(outputPath.toFile())) {
            // The data URI is written while the JSON is written, so the writer has to be bound
            // to the file first; its buffer then drains itself as it fills up.
            writer.reset(fos);
            writeGltfJson(writer, meshes, true, normalMode);
            writer.flush();
        }

        System.out.printf("Exported %d mesh(es) to %s%n", meshes.size(), outputPath);
    }

    /**
     * Which level-of-detail tiers to keep. Mirrors FerroJT's {@code LodWalk}: a
     * range LOD lists its children finest-first, and the tier of a branch is its
     * position among the range LOD's direct children (a Group counts as a tier).
     */
    private static final class LodFilter {
        /** Keep every tier. */
        final boolean all;
        /** Keep only the finest non-empty tier of each range LOD. */
        final boolean finest;
        /** Explicit set of tier levels to keep (used when neither all nor finest). */
        final Set<Integer> levels;

        private LodFilter(boolean all, boolean finest, Set<Integer> levels) {
            this.all = all;
            this.finest = finest;
            this.levels = levels;
        }

        static LodFilter parse(String spec) {
            if (spec == null || spec.isEmpty() || spec.equals("finest")) {
                return new LodFilter(false, true, Set.of());
            }
            if (spec.equals("all")) {
                return new LodFilter(true, false, Set.of());
            }
            Set<Integer> levels = new HashSet<>();
            for (String part : spec.split(",")) {
                if (!part.isEmpty()) levels.add(Integer.parseInt(part));
            }
            return new LodFilter(false, false, levels);
        }

        /**
         * Does a representation at the given walk qualify? Outside a range LOD the
         * walk is never inside, so its geometry is always kept. In "finest" mode the
         * decision is the walk's mutable keep flag (first non-empty tier wins); in
         * explicit-levels mode it is membership of the tier level.
         */
        boolean keepsGeometry(LodWalk walk) {
            if (all) return true;
            if (!walk.inside) return true;
            if (finest) return walk.keep;
            return levels.contains(walk.level);
        }
    }

    /**
     * Where a node sits in the level-of-detail stack of a range LOD. Mirrors
     * FerroJT's {@code LodWalk}: only the direct children of a range span are its
     * tiers, listed finest-first; the tier number increments at each Group child,
     * and once a tier yields geometry the rest of the span is dropped in "finest"
     * mode (the {@code keep} flag).
     */
    private static final class LodWalk {
        static LodWalk root() {
            return new LodWalk(false, 0, false, true);
        }

        /** Whether we are below a range LOD (so a tier level applies). */
        final boolean inside;
        /** Tier number of the branch being walked. */
        final int level;
        /** Whether the children being walked are the tiers of a range span. */
        final boolean tiers;
        /** Whether representations of this branch belong in the model (finest mode). */
        final boolean keep;

        LodWalk(boolean inside, int level, boolean tiers, boolean keep) {
            this.inside = inside;
            this.level = level;
            this.tiers = tiers;
            this.keep = keep;
        }

        /** The walk handed to a child: tiers stop counting once we descend into one. */
        LodWalk forChild() {
            return new LodWalk(inside, level, false, keep);
        }
    }

    /**
     * Collect geometry nodes, keeping only those the filter selects. Mirrors
     * FerroJT's {@code build_node}: under a range LOD, direct children are tiers
     * (finest-first); the first tier that actually yields geometry decides for the
     * rest of the span, so coarser tiers are dropped in "finest" mode.
     *
     * @param keptCounter single-element array counting kept meshes, so a parent
     *                    range span can tell whether a tier had anything to draw.
     */
    private static void collectGeometryNodes(GeoNode node, LodWalk walk, LodFilter filter,
            List<GeoNode> out, int[] keptCounter) {
        // A hidden node takes its whole subtree with it, exactly as the file's ignore flag does.
        if (!node.visible()) return;
        if (node.hasGeometry() && filter.keepsGeometry(walk)) {
            out.add(node);
            keptCounter[0]++;
        }
        boolean span = "RANGE_LOD_NODE_ELEMENT".equals(node.nodeType());
        // A range span's direct children are its tiers, finest-first (level 0 first).
        LodWalk childWalk = span ? new LodWalk(true, 0, true, true) : walk;
        for (GeoNode child : node.geoChildren()) {
            int before = keptCounter[0];
            collectGeometryNodes(child, childWalk.forChild(), filter, out, keptCounter);
            boolean produced = keptCounter[0] > before;
            // next_tier: once a tier produces geometry, drop the rest (finest mode);
            // a Group child advances the tier number. Only direct span children count.
            if (childWalk.tiers) {
                if (produced) {
                    childWalk = new LodWalk(childWalk.inside, childWalk.level, childWalk.tiers, false);
                }
                if ("GROUP_NODE_ELEMENT".equals(child.nodeType())) {
                    childWalk = new LodWalk(childWalk.inside, childWalk.level + 1, childWalk.tiers, childWalk.keep);
                }
            }
        }
    }

    /**
     * The exporter's view of one scene-graph node. Both entry points hand the walk this:
     * {@link TreeNodeGeo} for the legacy tree and {@link SessionGeo} for a
     * {@link SceneSession}, which is where a user's edits (and the file's own ignore flag)
     * decide what is in the model at all.
     */
    private interface GeoNode {
        int objectID();
        String name();
        String nodeType();
        List<? extends GeoNode> geoChildren();
        boolean hasGeometry();
        MeshView mesh();

        /** Whether this node belongs in the model at all (a hidden node drops its subtree). */
        boolean visible();

        /**
         * The node's transform in scene space, including any edit made through the session.
         * It is written as the glTF node's {@code translation}/{@code rotation}/{@code scale}
         * instead of being folded into the vertices.
         */
        Matrix4x4f worldTransform();

        /** Identity token for this node, used to key the empty-scene graph. */
        Object key();
    }

    /** {@code parent} applied to {@code child}, treating null as "no transform". */
    private static Matrix4x4f composed(Matrix4x4f parent, Matrix4x4f child) {
        if (parent == null || parent.isIdentity()) {
            return child == null ? Matrix4x4f.IDENTITY : child;
        }
        if (child == null || child.isIdentity()) {
            return parent;
        }
        return parent.multiply(child);
    }

    /** A node transform split the way glTF stores it. */
    private record Trs(float[] translation, float[] rotation, float[] scale) {
    }

    /**
     * Splits an affine transform into translation, unit quaternion (in the {@code x, y, z, w}
     * order glTF uses) and per-axis scale. Each axis' scale is the length of its column, and the
     * rotation is what is left after dividing the columns by those lengths - the same
     * decomposition a JT affine transform is built from.
     */
    private static Trs decompose(Matrix4x4f transform) {
        float[] m = transform.storage();
        float[] scale = new float[3];
        for (int axis = 0; axis < 3; axis++) {
            float cx = m[4 * axis], cy = m[4 * axis + 1], cz = m[4 * axis + 2];
            scale[axis] = (float) Math.sqrt((double) cx * cx + (double) cy * cy + (double) cz * cz);
        }
        float[] rotation;
        if (scale[0] == 0.0f || scale[1] == 0.0f || scale[2] == 0.0f) {
            rotation = new float[] { 0.0f, 0.0f, 0.0f, 1.0f };
        } else {
            float[][] r = new float[3][3];
            for (int axis = 0; axis < 3; axis++) {
                float inverse = 1.0f / scale[axis];
                r[0][axis] = m[4 * axis] * inverse;
                r[1][axis] = m[4 * axis + 1] * inverse;
                r[2][axis] = m[4 * axis + 2] * inverse;
            }
            rotation = toQuaternion(r);
        }
        return new Trs(new float[] { finite(m[12]), finite(m[13]), finite(m[14]) }, rotation,
                new float[] { finite(scale[0]), finite(scale[1]), finite(scale[2]) });
    }

    /** A rotation matrix as a unit quaternion in {@code x, y, z, w} order. */
    private static float[] toQuaternion(float[][] m) {
        float x, y, z, w;
        float trace = m[0][0] + m[1][1] + m[2][2];
        if (trace > 0.0f) {
            float s = 0.5f / (float) Math.sqrt(trace + 1.0f);
            w = 0.25f / s;
            x = (m[2][1] - m[1][2]) * s;
            y = (m[0][2] - m[2][0]) * s;
            z = (m[1][0] - m[0][1]) * s;
        } else if (m[0][0] > m[1][1] && m[0][0] > m[2][2]) {
            float s = 2.0f * (float) Math.sqrt(1.0f + m[0][0] - m[1][1] - m[2][2]);
            w = (m[2][1] - m[1][2]) / s;
            x = 0.25f * s;
            y = (m[0][1] + m[1][0]) / s;
            z = (m[0][2] + m[2][0]) / s;
        } else if (m[1][1] > m[2][2]) {
            float s = 2.0f * (float) Math.sqrt(1.0f + m[1][1] - m[0][0] - m[2][2]);
            w = (m[0][2] - m[2][0]) / s;
            x = (m[0][1] + m[1][0]) / s;
            y = 0.25f * s;
            z = (m[1][2] + m[2][1]) / s;
        } else {
            float s = 2.0f * (float) Math.sqrt(1.0f + m[2][2] - m[0][0] - m[1][1]);
            w = (m[1][0] - m[0][1]) / s;
            x = (m[0][2] + m[2][0]) / s;
            y = (m[1][2] + m[2][1]) / s;
            z = 0.25f * s;
        }
        return normalizeQuaternion(new float[] { x, y, z, w });
    }

    /** Rescales a quaternion to unit length; a degenerate one becomes the identity rotation. */
    private static float[] normalizeQuaternion(float[] q) {
        double length = Math.sqrt((double) q[0] * q[0] + (double) q[1] * q[1]
                + (double) q[2] * q[2] + (double) q[3] * q[3]);
        if (length < 1e-12) {
            return new float[] { 0.0f, 0.0f, 0.0f, 1.0f };
        }
        float inverse = (float) (1.0 / length);
        q[0] *= inverse;
        q[1] *= inverse;
        q[2] *= inverse;
        q[3] *= inverse;
        return q;
    }

    /**
     * Writes a node's transform as glTF's TRS triple, leaving out each part that would be the
     * default. A node with no transform at all - the overwhelming majority - writes nothing, so
     * the JSON stays byte-identical to the flattened export.
     */
    private static void writeTransform(JsonWriter w, Matrix4x4f transform) {
        if (transform == null || transform.isIdentity()) {
            return;
        }
        Trs trs = decompose(transform);
        float[] t = trs.translation();
        if (t[0] != 0.0f || t[1] != 0.0f || t[2] != 0.0f) {
            writeKey(w, "translation", true);
            writeFloatArray(w, t);
        }
        float[] r = trs.rotation();
        if (r[0] != 0.0f || r[1] != 0.0f || r[2] != 0.0f || r[3] != 1.0f) {
            writeKey(w, "rotation", true);
            writeFloatArray(w, r);
        }
        float[] s = trs.scale();
        if (s[0] != 1.0f || s[1] != 1.0f || s[2] != 1.0f) {
            writeKey(w, "scale", true);
            writeFloatArray(w, s);
        }
    }

    /** A node of the legacy {@link TreeNode} tree. */
    private static final class TreeNodeGeo implements GeoNode {
        private final TreeNode node;
        private final Matrix4x4f worldTransform;

        TreeNodeGeo(TreeNode node, Matrix4x4f worldTransform) {
            this.node = node;
            this.worldTransform = worldTransform;
        }

        @Override
        public int objectID() {
            return node.objectID;
        }

        @Override
        public String name() {
            return node.nodeName;
        }

        @Override
        public String nodeType() {
            return node.nodeType;
        }

        @Override
        public List<? extends GeoNode> geoChildren() {
            List<? extends TreeNode> children = node.children;
            List<TreeNodeGeo> wrapped = new ArrayList<>(children.size());
            for (TreeNode child : children) {
                Matrix4x4f local = child.getLocalTransform();
                wrapped.add(new TreeNodeGeo(child, composed(worldTransform, local)));
            }
            return wrapped;
        }

        @Override
        public boolean hasGeometry() {
            return node.hasGeometry();
        }

        @Override
        public MeshView mesh() {
            return node.mesh();
        }

        @Override
        public boolean visible() {
            // The legacy tree carries no visibility of its own; the snapshot's ignore flag
            // reaches the exporter through the session path instead.
            return true;
        }

        @Override
        public Matrix4x4f worldTransform() {
            return worldTransform;
        }

        @Override
        public Object key() {
            return node;
        }
    }

    /** A node of a {@link SceneSession}, so the export honours the session's edits. */
    private static final class SessionGeo implements GeoNode {
        private final SceneSession.SceneNode node;

        SessionGeo(SceneSession.SceneNode node) {
            this.node = node;
        }

        @Override
        public int objectID() {
            return node.objectId();
        }

        @Override
        public String name() {
            return node.name();
        }

        @Override
        public String nodeType() {
            return node.nodeType();
        }

        @Override
        public List<? extends GeoNode> geoChildren() {
            List<? extends SceneSession.SceneNode> children = node.children();
            List<SessionGeo> wrapped = new ArrayList<>(children.size());
            for (SceneSession.SceneNode child : children) {
                wrapped.add(new SessionGeo(child));
            }
            return wrapped;
        }

        @Override
        public boolean hasGeometry() {
            return node.hasGeometry();
        }

        @Override
        public MeshView mesh() {
            return node.mesh();
        }

        @Override
        public boolean visible() {
            return node.visible();
        }

        @Override
        public Matrix4x4f worldTransform() {
            // The session already folds the user's delta on top of the file's world transform.
            return node.worldTransform();
        }

        @Override
        public Object key() {
            return node.id();
        }
    }

    /**
     * One exportable mesh, described rather than materialised: the glTF buffer is written
     * straight out of the segment's {@link MeshView}, so nothing here holds a copy of the
     * vertices. {@code pairs} is the un-weld map for segments with authored normals and is
     * {@code null} for the welded fallback, where an output slot <i>is</i> a segment vertex.
     */
    private static final class MeshSource {
        GeoNode node;
        String name;
        MeshView view;
        PairMap pairs;
        int vertexCount;
        int indexCount;
        /** Baked smooth normals for the welded path; {@code null} when normals are authored. */
        float[] smoothNormals;
        final float[] min = new float[3];
        final float[] max = new float[3];
    }

    /**
     * The distinct (vertex, normal) pairs of a corner stream as open chains rather than a
     * {@link HashMap} per vertex: one head slot per segment vertex plus three {@code int}
     * arrays over the corner count, with no boxing and no per-vertex allocation.
     *
     * <p>Pairs are numbered in order of first appearance in the corner stream, exactly as a
     * map of first insertions numbers them, so the output vertex order is unchanged.
     * {@code resolve} answers for any corner afterwards, which is what lets the buffer be
     * written in a later pass without keeping a map alive per mesh.
     */
    private static final class PairMap {
        private final int[] headOfVertex;
        private final int[] nextPair;
        final int[] normalOfPair;
        final int[] cornerOfPair;
        int pairCount;

        PairMap(int vertexCount, int cornerCount) {
            headOfVertex = new int[vertexCount];
            Arrays.fill(headOfVertex, -1);
            nextPair = new int[cornerCount];
            normalOfPair = new int[cornerCount];
            cornerOfPair = new int[cornerCount];
        }

        /** Numbers the corner's pair, appending it when its vertex has not carried it yet. */
        void intern(int vertex, int normal, int corner) {
            for (int pair = headOfVertex[vertex]; pair >= 0; pair = nextPair[pair]) {
                if (normalOfPair[pair] == normal) return;
            }
            normalOfPair[pairCount] = normal;
            cornerOfPair[pairCount] = corner;
            nextPair[pairCount] = headOfVertex[vertex];
            headOfVertex[vertex] = pairCount++;
        }

        /** The pair number of a corner, or 0 for a corner that was never interned. */
        int resolve(int vertex, int normal) {
            for (int pair = headOfVertex[vertex]; pair >= 0; pair = nextPair[pair]) {
                if (normalOfPair[pair] == normal) return pair;
            }
            return 0;
        }
    }

    /** Component {@code c} of a planar position array; an out-of-range index reads as zero. */
    private static float component(MeshView view, int index, int c) {
        return switch (c) {
            case 0 -> view.x(index);
            case 1 -> view.y(index);
            default -> view.z(index);
        };
    }

    /**
     * Builds a mesh from a topological LOD that carries authored normals. The two
     * index streams are unified on (vertex, normal) pairs, so a vertex shared by
     * faces with different normals is emitted once per normal. That un-welding is
     * what keeps a hard crease sharp: glTF has no smooth/flat flag, so a welded
     * vertex can only average the normals of every incident face.
     */
    private static MeshSource buildExplodedMeshSource(GeoNode node, MeshView view) {
        int cornerCount = view.cornerCount();
        if (cornerCount == 0 || cornerCount % 3 != 0) return null;

        int uniqueVertices = view.vertexCount();
        int uniqueNormals = view.normalCount();

        // First-seen (vertex, normal) pair ordering, as the corner stream presents them.
        PairMap pairs = new PairMap(uniqueVertices, cornerCount);
        for (int corner = 0; corner < cornerCount; corner++) {
            int vertex = view.corner(corner);
            if (vertex < 0 || vertex >= uniqueVertices) continue;
            pairs.intern(vertex, view.cornerNormal(corner), corner);
        }

        MeshSource m = new MeshSource();
        m.node = node;
        m.name = node.name() != null ? node.name() : "mesh_" + node.objectID();
        m.view = view;
        m.pairs = pairs;
        m.vertexCount = pairs.pairCount;
        // The index stream addresses every corner, including the ones whose vertex
        // id was out of range; those resolve to pair 0, exactly as before.
        m.indexCount = cornerCount;

        m.min[0] = Float.MAX_VALUE; m.min[1] = Float.MAX_VALUE; m.min[2] = Float.MAX_VALUE;
        m.max[0] = -Float.MAX_VALUE; m.max[1] = -Float.MAX_VALUE; m.max[2] = -Float.MAX_VALUE;

        int pastEnd = 0;
        for (int out = 0; out < m.vertexCount; out++) {
            int corner = pairs.cornerOfPair[out];
            int vertex = view.corner(corner);
            int normal = view.cornerNormal(corner);
            if (vertex < 0 || vertex >= uniqueVertices) pastEnd++;
            if (normal < 0 || normal >= uniqueNormals) pastEnd++;

            for (int c = 0; c < 3; c++) {
                float x = finite(component(view, vertex, c));
                if (x < m.min[c]) m.min[c] = x;
                if (x > m.max[c]) m.max[c] = x;
            }
        }
        if (pastEnd != 0) {
            System.err.printf("Node %d names %d components outside its decoded arrays (%d vertices, %d normals); they read as zero.%n",
                    node.objectID(), pastEnd, uniqueVertices, uniqueNormals);
        }
        return m;
    }

    /**
     * Builds a mesh from a topological LOD with no authored normal array: keep the
     * welded vertex list and bake smooth normals from the triangles, the same
     * cross-product recipe used for a primitive that has no NORMAL attribute.
     */
    private static MeshSource buildWeldedMeshSource(GeoNode node, MeshView view) {
        int indexCount = view.triangleCount();
        if (indexCount == 0 || indexCount % 3 != 0) return null;

        int n = view.vertexCount();
        MeshSource m = new MeshSource();
        m.node = node;
        m.name = node.name() != null ? node.name() : "mesh_" + node.objectID();
        m.view = view;
        m.vertexCount = n;
        m.indexCount = indexCount;

        m.min[0] = Float.MAX_VALUE; m.min[1] = Float.MAX_VALUE; m.min[2] = Float.MAX_VALUE;
        m.max[0] = -Float.MAX_VALUE; m.max[1] = -Float.MAX_VALUE; m.max[2] = -Float.MAX_VALUE;

        for (int i = 0; i < n; i++) {
            float x = finite(view.x(i));
            float y = finite(view.y(i));
            float z = finite(view.z(i));
            if (x < m.min[0]) m.min[0] = x; if (x > m.max[0]) m.max[0] = x;
            if (y < m.min[1]) m.min[1] = y; if (y > m.max[1]) m.max[1] = y;
            if (z < m.min[2]) m.min[2] = z; if (z > m.max[2]) m.max[2] = z;
        }

        // Smooth normals have to be accumulated over whole faces, so they need a
        // per-mesh scratch array; the positions come straight off the arena.
        int[] indices = new int[indexCount];
        for (int i = 0; i < indexCount; i++) {
            indices[i] = view.triangle(i);
        }
        float[] positions = new float[n * 3];
        for (int i = 0; i < n; i++) {
            positions[i * 3]     = finite(view.x(i));
            positions[i * 3 + 1] = finite(view.y(i));
            positions[i * 3 + 2] = finite(view.z(i));
        }
        float[] smooth = new float[n * 3];
        accumulateSmoothNormals(positions, indices, smooth);
        m.smoothNormals = smooth;
        return m;
    }

    /**
     * Rescale each normal in a packed {@code [x,y,z,x,y,z,...]} array to unit length
     * in place. A vector shorter than {@code 1e-12} (or of non-finite length) becomes
     * {@code [0,0,0]} rather than a blown-up direction, matching FerroJT's
     * {@code normalize} in {@code flatten.rs}.
     */
    public static void normalizeNormals(float[] normals) {
        for (int i = 0; i < normals.length; i += 3) {
            float nx = normals[i], ny = normals[i + 1], nz = normals[i + 2];
            float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len > 1e-12f && Float.isFinite(len)) {
                normals[i]     = nx / len;
                normals[i + 1] = ny / len;
                normals[i + 2] = nz / len;
            } else {
                normals[i] = 0f; normals[i + 1] = 0f; normals[i + 2] = 0f;
            }
        }
    }

    private static float finite(float value) {
        return Float.isFinite(value) ? value : 0f;
    }

    /**
     * Accumulate area-weighted face normals into per-vertex normals and normalise
     * them in place. Mirrors FerroJT's {@code computed_normals} fallback in
     * {@code flatten.rs} (cross product per face, summed per corner, then unit
     * length), which it uses whenever a primitive has no authored normals.
     */
    private static void accumulateSmoothNormals(float[] positions, int[] indices, float[] normals) {
        for (int t = 0; t + 2 < indices.length; t += 3) {
            int i0 = indices[t], i1 = indices[t + 1], i2 = indices[t + 2];
            if (i0 < 0 || i1 < 0 || i2 < 0
                    || i0 * 3 + 2 >= positions.length
                    || i1 * 3 + 2 >= positions.length
                    || i2 * 3 + 2 >= positions.length) {
                continue;
            }
            float ax = positions[i0 * 3],     ay = positions[i0 * 3 + 1], az = positions[i0 * 3 + 2];
            float bx = positions[i1 * 3],     by = positions[i1 * 3 + 1], bz = positions[i1 * 3 + 2];
            float cx = positions[i2 * 3],     cy = positions[i2 * 3 + 1], cz = positions[i2 * 3 + 2];
            float e1x = bx - ax, e1y = by - ay, e1z = bz - az;
            float e2x = cx - ax, e2y = cy - ay, e2z = cz - az;
            // Area-weighted face normal (cross product, not normalised).
            float nx = e1y * e2z - e1z * e2y;
            float ny = e1z * e2x - e1x * e2z;
            float nz = e1x * e2y - e1y * e2x;
            for (int vi : new int[] { i0, i1, i2 }) {
                normals[vi * 3]     += nx;
                normals[vi * 3 + 1] += ny;
                normals[vi * 3 + 2] += nz;
            }
        }
        for (int i = 0; i < normals.length; i += 3) {
            float nx = normals[i], ny = normals[i + 1], nz = normals[i + 2];
            float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len > 1e-12f && Float.isFinite(len)) {
                normals[i]     = nx / len;
                normals[i + 1] = ny / len;
                normals[i + 2] = nz / len;
            } else {
                normals[i] = 0f; normals[i + 1] = 0f; normals[i + 2] = 0f;
            }
        }
    }

    /**
     * Write the glTF JSON document.
     *
     * @param embedDataUri true for the JSON container, where the single buffer carries a
     *                     base64 data URI; false for GLB, where the buffer has no URI and
     *                     its bytes arrive later in the BIN chunk.
     */
    private static void writeGltfJson(JsonWriter w, List<MeshSource> meshes, boolean embedDataUri,
                                      NormalMode normalMode)
            throws IOException {
        w.writeByte(JsonWriter.OBJECT_START);

        // asset
        writeKey(w, "asset", false);
        w.writeByte(JsonWriter.OBJECT_START);
        writeKey(w, "version", false); w.writeString("2.0");
        writeKey(w, "generator", true); w.writeString("Voyager JTReader");
        w.writeByte(JsonWriter.OBJECT_END);

        // scene
        writeKey(w, "scene", true); NumberConverter.serialize(0, w);

        // scenes
        writeKey(w, "scenes", true);
        w.writeByte(JsonWriter.ARRAY_START);
        w.writeByte(JsonWriter.OBJECT_START);
        writeKey(w, "name", false); w.writeString("Scene");
        writeKey(w, "nodes", true);
        writeSequentialIntArray(w, meshes.size());
        w.writeByte(JsonWriter.OBJECT_END);
        w.writeByte(JsonWriter.ARRAY_END);

        // nodes
        writeKey(w, "nodes", true);
        w.writeByte(JsonWriter.ARRAY_START);
        for (int i = 0; i < meshes.size(); i++) {
            if (i > 0) w.writeByte(JsonWriter.COMMA);
            w.writeByte(JsonWriter.OBJECT_START);
            MeshSource m = meshes.get(i);
            writeKey(w, "name", false); w.writeString(m.name);
            writeKey(w, "mesh", true); NumberConverter.serialize(i, w);
            writeTransform(w, m.node.worldTransform());
            w.writeByte(JsonWriter.OBJECT_END);
        }
        w.writeByte(JsonWriter.ARRAY_END);

        // meshes
        writeKey(w, "meshes", true);
        w.writeByte(JsonWriter.ARRAY_START);
        for (int i = 0; i < meshes.size(); i++) {
            if (i > 0) w.writeByte(JsonWriter.COMMA);
            w.writeByte(JsonWriter.OBJECT_START);
            writeKey(w, "name", false); w.writeString(meshes.get(i).name);
            writeKey(w, "primitives", true);
            w.writeByte(JsonWriter.ARRAY_START);
            w.writeByte(JsonWriter.OBJECT_START);
            writeKey(w, "attributes", false);
            w.writeByte(JsonWriter.OBJECT_START);
            writeKey(w, "POSITION", false); NumberConverter.serialize(i * 3, w);
            writeKey(w, "NORMAL", true); NumberConverter.serialize(i * 3 + 1, w);
            w.writeByte(JsonWriter.OBJECT_END);
            writeKey(w, "indices", true); NumberConverter.serialize(i * 3 + 2, w);
            writeKey(w, "mode", true); NumberConverter.serialize(4, w); // TRIANGLES
            w.writeByte(JsonWriter.OBJECT_END);
            w.writeByte(JsonWriter.ARRAY_END);
            w.writeByte(JsonWriter.OBJECT_END);
        }
        w.writeByte(JsonWriter.ARRAY_END);

        // accessors
        writeKey(w, "accessors", true);
        w.writeByte(JsonWriter.ARRAY_START);
        for (int i = 0; i < meshes.size(); i++) {
            MeshSource m = meshes.get(i);
            if (i > 0) w.writeByte(JsonWriter.COMMA);
            w.writeByte(JsonWriter.OBJECT_START);
            writeKey(w, "bufferView", false); NumberConverter.serialize(i * 3, w);
            writeKey(w, "componentType", true); NumberConverter.serialize(5126, w); // FLOAT
            writeKey(w, "count", true); NumberConverter.serialize(m.vertexCount, w);
            writeKey(w, "type", true); w.writeString("VEC3");
            writeKey(w, "min", true); writeFloatArray(w, m.min);
            writeKey(w, "max", true); writeFloatArray(w, m.max);
            w.writeByte(JsonWriter.OBJECT_END);
            w.writeByte(JsonWriter.COMMA);
            w.writeByte(JsonWriter.OBJECT_START);
            writeKey(w, "bufferView", false); NumberConverter.serialize(i * 3 + 1, w);
            writeKey(w, "componentType", true); NumberConverter.serialize(5126, w); // FLOAT
            writeKey(w, "count", true); NumberConverter.serialize(m.vertexCount, w);
            writeKey(w, "type", true); w.writeString("VEC3");
            w.writeByte(JsonWriter.OBJECT_END);
            w.writeByte(JsonWriter.COMMA);
            w.writeByte(JsonWriter.OBJECT_START);
            writeKey(w, "bufferView", false); NumberConverter.serialize(i * 3 + 2, w);
            writeKey(w, "componentType", true); NumberConverter.serialize(5125, w); // UNSIGNED_INT
            writeKey(w, "count", true); NumberConverter.serialize(m.indexCount, w);
            writeKey(w, "type", true); w.writeString("SCALAR");
            w.writeByte(JsonWriter.OBJECT_END);
        }
        w.writeByte(JsonWriter.ARRAY_END);

        // bufferViews
        writeKey(w, "bufferViews", true);
        w.writeByte(JsonWriter.ARRAY_START);
        long byteOffset = 0;
        for (int i = 0; i < meshes.size(); i++) {
            MeshSource m = meshes.get(i);
            long byteLength = (long) m.vertexCount * 3 * 4;
            if (i > 0) w.writeByte(JsonWriter.COMMA);
            w.writeByte(JsonWriter.OBJECT_START);
            writeKey(w, "buffer", false); NumberConverter.serialize(0, w);
            writeKey(w, "byteOffset", true); NumberConverter.serialize(byteOffset, w);
            writeKey(w, "byteLength", true); NumberConverter.serialize(byteLength, w);
            writeKey(w, "target", true); NumberConverter.serialize(34962, w); // ARRAY_BUFFER
            w.writeByte(JsonWriter.OBJECT_END);
            byteOffset += byteLength;
            w.writeByte(JsonWriter.COMMA);
            w.writeByte(JsonWriter.OBJECT_START);
            writeKey(w, "buffer", false); NumberConverter.serialize(0, w);
            writeKey(w, "byteOffset", true); NumberConverter.serialize(byteOffset, w);
            writeKey(w, "byteLength", true); NumberConverter.serialize(byteLength, w);
            writeKey(w, "target", true); NumberConverter.serialize(34962, w); // ARRAY_BUFFER (NORMAL)
            w.writeByte(JsonWriter.OBJECT_END);
            byteOffset += byteLength;
            w.writeByte(JsonWriter.COMMA);
            w.writeByte(JsonWriter.OBJECT_START);
            writeKey(w, "buffer", false); NumberConverter.serialize(0, w);
            writeKey(w, "byteOffset", true); NumberConverter.serialize(byteOffset, w);
            writeKey(w, "byteLength", true); NumberConverter.serialize((long) m.indexCount * 4, w);
            writeKey(w, "target", true); NumberConverter.serialize(34963, w); // ELEMENT_ARRAY_BUFFER
            w.writeByte(JsonWriter.OBJECT_END);
            byteOffset += (long) m.indexCount * 4;
        }
        w.writeByte(JsonWriter.ARRAY_END);

        // buffers — one buffer for the whole file. The JSON container embeds it as a base64
        // data URI; GLB omits the URI and receives the bytes later in the BIN chunk.
        long totalBytes = 0;
        for (MeshSource m : meshes) {
            totalBytes += (long) m.vertexCount * 3 * 4 * 2 + (long) m.indexCount * 4;
        }

        writeKey(w, "buffers", true);
        w.writeByte(JsonWriter.ARRAY_START);
        w.writeByte(JsonWriter.OBJECT_START);
        if (embedDataUri) {
            writeKey(w, "uri", false);
            writeBinaryDataUri(w, meshes, normalMode);
            writeKey(w, "byteLength", true);
        } else {
            writeKey(w, "byteLength", false);
        }
        NumberConverter.serialize(totalBytes, w);
        w.writeByte(JsonWriter.OBJECT_END);
        w.writeByte(JsonWriter.ARRAY_END);

        w.writeByte(JsonWriter.OBJECT_END);
    }

    /**
     * The single buffer of the JSON container as a base64 data URI, written straight into the
     * JSON text. The vertex bytes are laid out in the same per-mesh order the accessors and
     * bufferViews are built from (positions, normals, indices), staged a chunk at a time, so
     * the payload never exists in more than one small buffer at a time.
     */
    private static void writeBinaryDataUri(JsonWriter w, List<MeshSource> meshes, NormalMode normalMode)
            throws IOException {
        w.writeByte(JsonWriter.QUOTE);
        w.writeAscii(DATA_URI_PREFIX);

        Base64Sink sink = new Base64Sink(w);
        for (MeshSource m : meshes) {
            writeMeshBinary(sink, m, normalMode);
        }
        sink.finish();

        w.writeByte(JsonWriter.QUOTE);
    }

    /** A stream of little-endian f32/i32 payload elements. */
    private interface BinWriter {
        void putFloat(float value) throws IOException;

        void putInt(int value) throws IOException;

        /** Flushes anything still buffered. */
        void finish() throws IOException;
    }

    /**
     * Emits one mesh's POSITION, NORMAL and index elements in the order the accessors and
     * bufferViews describe, reading each value out of the segment on demand. Nothing here
     * materialises a mesh: the only per-mesh state is the {@link PairMap} built earlier.
     */
    private static void writeMeshBinary(BinWriter sink, MeshSource m, NormalMode normalMode)
            throws IOException {
        MeshView view = m.view;
        boolean normalize = normalMode == NormalMode.NORMALIZED;
        PairMap pairs = m.pairs;

        if (pairs == null) {
            // Welded fallback: an output slot is a segment vertex, normals are the baked
            // smooth ones.
            for (int i = 0; i < m.vertexCount; i++) {
                sink.putFloat(finite(view.x(i)));
                sink.putFloat(finite(view.y(i)));
                sink.putFloat(finite(view.z(i)));
            }
            for (int i = 0; i < m.vertexCount; i++) {
                int slot = i * 3;
                writeNormal(sink, m.smoothNormals[slot], m.smoothNormals[slot + 1],
                        m.smoothNormals[slot + 2], normalize);
            }
            for (int i = 0; i < m.indexCount; i++) {
                sink.putInt(view.triangle(i));
            }
            return;
        }

        int uniqueVertices = view.vertexCount();
        int uniqueNormals = view.normalCount();
        // glTF wants each attribute as one contiguous block, so the three streams go out in
        // separate passes. The pair table is what makes pass two and pass three agree with
        // pass one on vertex order.
        for (int pair = 0; pair < m.vertexCount; pair++) {
            int vertex = view.corner(pairs.cornerOfPair[pair]);
            sink.putFloat(finite(view.x(vertex)));
            sink.putFloat(finite(view.y(vertex)));
            sink.putFloat(finite(view.z(vertex)));
        }
        for (int pair = 0; pair < m.vertexCount; pair++) {
            int normal = view.cornerNormal(pairs.cornerOfPair[pair]);
            if (normal < 0 || normal >= uniqueNormals) {
                writeNormal(sink, 0f, 0f, 0f, normalize);
            } else {
                writeNormal(sink, finite(view.normalComponent(normal, 0)),
                        finite(view.normalComponent(normal, 1)),
                        finite(view.normalComponent(normal, 2)), normalize);
            }
        }
        for (int corner = 0; corner < m.indexCount; corner++) {
            int vertex = view.corner(corner);
            if (vertex < 0 || vertex >= uniqueVertices) {
                sink.putInt(0); // never interned, as in the first pass
            } else {
                sink.putInt(pairs.resolve(vertex, view.cornerNormal(corner)));
            }
        }
    }

    /**
     * Writes one normal vector, rescaled to unit length when {@code normalize} is set. The
     * arithmetic is the same as {@link #normalizeNormals} applied to a whole array, so the
     * bytes are identical whichever way the mode is threaded.
     */
    private static void writeNormal(BinWriter sink, float nx, float ny, float nz, boolean normalize)
            throws IOException {
        if (normalize) {
            float len = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (len > 1e-12f && Float.isFinite(len)) {
                nx /= len; ny /= len; nz /= len;
            } else {
                nx = 0f; ny = 0f; nz = 0f;
            }
        }
        sink.putFloat(nx);
        sink.putFloat(ny);
        sink.putFloat(nz);
    }

    /**
     * Appends the payload bytes to a JSON writer as base64, one stage buffer at a time. The
     * stage is a whole number of 3-byte groups, so it is always encoded exactly full and no
     * chunk boundary can split a group; only the final, shorter run carries padding. That is
     * what makes the chunked output byte-for-byte what encoding the payload at once gives.
     */
    private static final class Base64Sink implements BinWriter {
        private final JsonWriter w;
        private final byte[] in = new byte[B64_STAGE_BYTES];
        private final byte[] out = new byte[B64_OUT_BYTES];
        private final ByteBuffer stage = ByteBuffer.wrap(in).order(ByteOrder.LITTLE_ENDIAN);
        private final Base64.Encoder encoder = Base64.getEncoder();

        Base64Sink(JsonWriter w) {
            this.w = w;
        }

        @Override
        public void putFloat(float value) throws IOException {
            if (stage.remaining() < 4) {
                drain();
            }
            stage.putFloat(value);
        }

        @Override
        public void putInt(int value) throws IOException {
            if (stage.remaining() < 4) {
                drain();
            }
            stage.putInt(value);
        }

        /** Encodes whatever is left in the stage. */
        @Override
        public void finish() throws IOException {
            stage.flip();
            int length = stage.limit();
            if (length > 0) {
                int encoded = (length == in.length)
                        ? encoder.encode(in, out)
                        : encoder.encode(Arrays.copyOf(in, length), out);
                w.writeRaw(out, 0, encoded);
            }
            stage.clear();
        }

        private void drain() throws IOException {
            stage.flip();
            w.writeRaw(out, 0, encoder.encode(in, out));
            stage.clear();
        }
    }

    /**
     * Assemble the GLB container around the JSON already sitting in {@code writer}: 12-byte
     * header, the JSON chunk, then the vertex bytes as the BIN chunk. Offsets and lengths are
     * little-endian, and both chunks are padded to a 4-byte boundary (spaces for JSON, NULs
     * for BIN) as the Binary glTF 2.0 spec requires.
     *
     * <p>The buffer layout is re-derived here rather than handed over from
     * {@link #writeGltfJson}, because both walks follow the identical per-mesh order
     * (positions, normals, indices) that the accessors and bufferViews are built from.
     */
    private static void writeGlbContainer(FileOutputStream fos, JsonWriter writer,
                                          List<MeshSource> meshes, NormalMode normalMode)
            throws IOException {
        byte[] json = writer.toByteArray();
        long binLength = 0;
        for (MeshSource m : meshes) {
            binLength += (long) m.vertexCount * 3 * 4 * 2 + (long) m.indexCount * 4;
        }
        int jsonPadding = (4 - (json.length & 3)) & 3;
        int binPadding = (int) ((4 - (binLength & 3)) & 3);
        boolean hasBin = binLength > 0;

        // 12-byte header + JSON chunk (header + body + padding) + optional BIN chunk.
        long totalLength = 12L + 8 + json.length + jsonPadding;
        if (hasBin) {
            totalLength += 8 + binLength + binPadding;
        }
        if (totalLength > Integer.MAX_VALUE) {
            throw new IOException("GLB container exceeds 2 GB: " + totalLength + " bytes");
        }

        ByteBuffer header = ByteBuffer.allocate(12).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt(GLB_MAGIC).putInt(GLB_VERSION).putInt((int) totalLength);
        fos.write(header.array());

        writeGlbChunkHeader(fos, json.length + jsonPadding, GLB_JSON_CHUNK);
        fos.write(json);
        writePadding(fos, jsonPadding, (byte) 0x20);

        if (!hasBin) {
            return;
        }
        writeGlbChunkHeader(fos, binLength + binPadding, GLB_BIN_CHUNK);
        BinWriter stage = new StageSink(fos);
        for (MeshSource m : meshes) {
            writeMeshBinary(stage, m, normalMode);
        }
        stage.finish();
        writePadding(fos, binPadding, (byte) 0x00);
    }

    private static void writeGlbChunkHeader(FileOutputStream fos, long length, int type) throws IOException {
        ByteBuffer header = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        header.putInt((int) length).putInt(type);
        fos.write(header.array());
    }

    private static void writePadding(FileOutputStream fos, int count, byte value) throws IOException {
        for (int i = 0; i < count; i++) {
            fos.write(value);
        }
    }

    /**
     * Streams payload elements into the BIN chunk through a fixed staging buffer, so the
     * file receives writes of {@link #BIN_STAGE_BYTES} rather than one write per float.
     */
    private static final class StageSink implements BinWriter {
        private final FileOutputStream fos;
        private final ByteBuffer stage =
                ByteBuffer.allocate(BIN_STAGE_BYTES).order(ByteOrder.LITTLE_ENDIAN);

        StageSink(FileOutputStream fos) {
            this.fos = fos;
        }

        @Override
        public void putFloat(float value) throws IOException {
            if (stage.remaining() < 4) {
                drainStage(stage, fos);
            }
            stage.putFloat(value);
        }

        @Override
        public void putInt(int value) throws IOException {
            if (stage.remaining() < 4) {
                drainStage(stage, fos);
            }
            stage.putInt(value);
        }

        @Override
        public void finish() throws IOException {
            stage.flip();
            if (stage.hasRemaining()) {
                fos.write(stage.array(), 0, stage.limit());
            }
            stage.clear();
        }
    }

    private static void drainStage(ByteBuffer stage, FileOutputStream fos) throws IOException {
        stage.flip();
        fos.write(stage.array(), 0, stage.limit());
        stage.clear();
    }

    /**
     * Emit a valid glTF carrying only the LSG scene graph (nodes/children/names),
     * with no meshes, accessors, bufferViews or buffers. Used for files that have
     * structure but no decodable triangle geometry (e.g. PMI/metadata-only parts),
     * mirroring FerroJT which exports an empty-but-valid glTF rather than nothing.
     */
    private static void writeEmptyGltf(JsonWriter w, List<? extends GeoNode> rootNodes) {
        List<GeoNode> roots = new ArrayList<>();
        for (GeoNode root : rootNodes) {
            if (root.visible()) roots.add(root);
        }
        List<GeoNode> flat = new ArrayList<>();
        Map<Object, Integer> index = new HashMap<>();
        for (GeoNode root : roots) {
            collectPreOrder(root, flat, index);
        }

        w.writeByte(JsonWriter.OBJECT_START);

        // asset
        writeKey(w, "asset", false);
        w.writeByte(JsonWriter.OBJECT_START);
        writeKey(w, "version", false); w.writeString("2.0");
        writeKey(w, "generator", true); w.writeString("Voyager JTReader");
        w.writeByte(JsonWriter.OBJECT_END);

        // scene
        writeKey(w, "scene", true); NumberConverter.serialize(0, w);

        // scenes — root scene references the top-level nodes
        writeKey(w, "scenes", true);
        w.writeByte(JsonWriter.ARRAY_START);
        w.writeByte(JsonWriter.OBJECT_START);
        writeKey(w, "name", false); w.writeString("Scene");
        writeKey(w, "nodes", true);
        w.writeByte(JsonWriter.ARRAY_START);
        for (int i = 0; i < roots.size(); i++) {
            if (i > 0) w.writeByte(JsonWriter.COMMA);
            NumberConverter.serialize(index.get(roots.get(i).key()), w);
        }
        w.writeByte(JsonWriter.ARRAY_END);
        w.writeByte(JsonWriter.OBJECT_END);
        w.writeByte(JsonWriter.ARRAY_END);

        // nodes — one glTF node per LSG node, with children indices
        writeKey(w, "nodes", true);
        w.writeByte(JsonWriter.ARRAY_START);
        for (int i = 0; i < flat.size(); i++) {
            if (i > 0) w.writeByte(JsonWriter.COMMA);
            GeoNode node = flat.get(i);
            w.writeByte(JsonWriter.OBJECT_START);
            boolean wroteKey = false;
            String name = node.name();
            if (name != null && !name.isEmpty()) {
                writeKey(w, "name", false); w.writeString(name);
                wroteKey = true;
            }
            List<? extends GeoNode> children = node.geoChildren();
            if (!children.isEmpty()) {
                writeKey(w, "children", wroteKey);
                w.writeByte(JsonWriter.ARRAY_START);
                for (int c = 0; c < children.size(); c++) {
                    if (c > 0) w.writeByte(JsonWriter.COMMA);
                    NumberConverter.serialize(index.get(children.get(c).key()), w);
                }
                w.writeByte(JsonWriter.ARRAY_END);
            }
            w.writeByte(JsonWriter.OBJECT_END);
        }
        w.writeByte(JsonWriter.ARRAY_END);

        w.writeByte(JsonWriter.OBJECT_END);
    }

    /** Pre-order flatten of the LSG tree, recording each node's glTF node index. */
    private static void collectPreOrder(GeoNode node, List<GeoNode> flat, Map<Object, Integer> index) {
        if (!node.visible()) return;
        if (index.containsKey(node.key())) return;
        index.put(node.key(), flat.size());
        flat.add(node);
        for (GeoNode child : node.geoChildren()) {
            collectPreOrder(child, flat, index);
        }
    }

    /** Write a JSON key with optional leading comma. */
    private static void writeKey(JsonWriter w, String key, boolean comma) {
        if (comma) w.writeByte(JsonWriter.COMMA);
        w.writeString(key);
        w.writeByte(JsonWriter.SEMI);
    }

    private static void writeSequentialIntArray(JsonWriter w, int count) {
        w.writeByte(JsonWriter.ARRAY_START);
        for (int i = 0; i < count; i++) {
            if (i > 0) w.writeByte(JsonWriter.COMMA);
            NumberConverter.serialize(i, w);
        }
        w.writeByte(JsonWriter.ARRAY_END);
    }

    private static void writeFloatArray(JsonWriter w, float[] values) {
        w.writeByte(JsonWriter.ARRAY_START);
        for (int i = 0; i < values.length; i++) {
            if (i > 0) w.writeByte(JsonWriter.COMMA);
            NumberConverter.serialize(values[i], w);
        }
        w.writeByte(JsonWriter.ARRAY_END);
    }
}
