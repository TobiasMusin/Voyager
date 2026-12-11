package io.github.tomusin.voyager.core.scene;

import io.github.tomusin.voyager.core.Diagnostic;
import java.lang.foreign.Arena;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * A whole glTF document, read into one off-heap arena.
 *
 * <p>Every byte an {@link ElementChannel} reads belongs to a {@link Buffer}, so closing the graph
 * releases the geometry of every mesh at once. This mirrors
 * {@link io.github.tomusin.voyager.core.JtSnapshot}: the aggregate owns the arena, the parts are
 * plain value types, and there are no finalizers. A payload too large to be worth copying is mapped
 * from its file instead, which keeps the peak near the bytes actually read; such a buffer is released
 * by its own cleaner once the graph is unreachable, so it is the one part of a graph that outlives
 * {@link #close()}.
 *
 * <p>The lists are in document order and indexed by the same numbers the document's own references
 * use, so an {@code accessor} index read from a primitive is a valid index here. That is what makes
 * a re-export byte-identical rather than merely equivalent.
 */
public final class SceneGraph implements AutoCloseable {

    private final Arena arena;
    private final List<Buffer> buffers;
    private final List<BufferView> views;
    private final List<Accessor> accessors;
    private final List<Material> materials;
    private final List<Mesh> meshes;
    private final List<Node> nodes;
    private final List<int[]> scenes;
    private final int sceneIndex;
    private final String assetVersion;
    private final String assetGenerator;
    private final List<String> extensionsUsed;
    private final List<String> extensionsRequired;
    private final List<Diagnostic> diagnostics;

    public SceneGraph(Arena arena, List<Buffer> buffers, List<BufferView> views, List<Accessor> accessors,
                      List<Material> materials, List<Mesh> meshes, List<Node> nodes, List<int[]> scenes,
                      int sceneIndex, String assetVersion, String assetGenerator,
                      List<String> extensionsUsed, List<String> extensionsRequired,
                      List<Diagnostic> diagnostics) {
        this.arena = Objects.requireNonNull(arena, "arena is required");
        this.buffers = List.copyOf(buffers);
        this.views = List.copyOf(views);
        this.accessors = List.copyOf(accessors);
        this.materials = List.copyOf(materials);
        this.meshes = List.copyOf(meshes);
        this.nodes = List.copyOf(nodes);
        this.scenes = scenes.stream().map(int[]::clone).toList();
        this.sceneIndex = sceneIndex;
        this.assetVersion = assetVersion;
        this.assetGenerator = assetGenerator;
        this.extensionsUsed = List.copyOf(extensionsUsed);
        this.extensionsRequired = List.copyOf(extensionsRequired);
        this.diagnostics = List.copyOf(diagnostics);
    }

    /** The arena backing every buffer, exposed so callers can allocate derived data alongside it. */
    public Arena arena() {
        return arena;
    }

    public List<Buffer> buffers() {
        return buffers;
    }

    public List<BufferView> views() {
        return views;
    }

    public List<Accessor> accessors() {
        return accessors;
    }

    public List<Material> materials() {
        return materials;
    }

    public List<Mesh> meshes() {
        return meshes;
    }

    public List<Node> nodes() {
        return nodes;
    }

    /** The node sets of each {@code scenes} entry, in document order. */
    public List<int[]> scenes() {
        return scenes.stream().map(int[]::clone).toList();
    }

    /** The document's {@code scene} pointer, or -1 when it names none. */
    public int sceneIndex() {
        return sceneIndex;
    }

    public String assetVersion() {
        return assetVersion;
    }

    public String assetGenerator() {
        return assetGenerator;
    }

    public List<String> extensionsUsed() {
        return extensionsUsed;
    }

    public List<String> extensionsRequired() {
        return extensionsRequired;
    }

    /** Non-fatal problems found while reading: unmodelled features, tolerable oddities. */
    public List<Diagnostic> diagnostics() {
        return diagnostics;
    }

    public Buffer buffer(int index) {
        return at(buffers, index, "buffer");
    }

    public BufferView view(int index) {
        return at(views, index, "bufferView");
    }

    public Accessor accessor(int index) {
        return at(accessors, index, "accessor");
    }

    public Material material(int index) {
        return at(materials, index, "material");
    }

    public Mesh mesh(int index) {
        return at(meshes, index, "mesh");
    }

    public Node node(int index) {
        return at(nodes, index, "node");
    }

    /**
     * The nodes a viewer should start from. A document either names a default scene, lists scenes,
     * or leaves both out, in which case glTF says every node not claimed as someone's child is a
     * root.
     */
    public List<Integer> rootNodes() {
        if (sceneIndex >= 0 && sceneIndex < scenes.size()) {
            return box(scenes.get(sceneIndex));
        }
        if (!scenes.isEmpty()) {
            return box(scenes.get(0));
        }
        Set<Integer> claimed = new HashSet<>();
        for (Node node : nodes) {
            for (int child : node.children()) {
                claimed.add(child);
            }
        }
        return nodes.stream().map(Node::index).filter(i -> !claimed.contains(i)).toList();
    }

    /** Total bytes of geometry held off-heap, across every buffer. */
    public long totalBufferBytes() {
        long total = 0;
        for (Buffer buffer : buffers) {
            total += buffer.byteLength();
        }
        return total;
    }

    @Override
    public void close() {
        arena.close();
    }

    private static <T> T at(List<T> list, int index, String what) {
        if (index < 0 || index >= list.size()) {
            throw new IndexOutOfBoundsException(what + " index " + index + " of " + list.size());
        }
        return list.get(index);
    }

    private static List<Integer> box(int[] indices) {
        return java.util.Arrays.stream(indices).boxed().toList();
    }
}
