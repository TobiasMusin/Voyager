package io.github.tomusin.voyager.core;

import java.lang.foreign.Arena;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import io.github.tomusin.voyager.core.codec.BaseNodeDataRecord;
import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.fileRecords.FileHeaderRecord;

/**
 * The only way a {@link JtSnapshot} is produced. Package-private on purpose: the snapshot is
 * immutable to callers, so the graph is assembled here and then frozen, never patched through a
 * public setter. The same shape is what a future {@code JtWriter} will fill from the authoring
 * side, which is why construction is explicit rather than a constructor with twenty parameters.
 *
 * <p>Construction is two-phase: {@link #addNode} reserves a dense {@link NodeId} for every node,
 * then {@link #linkChildren} states the hierarchy. Indices are assigned in the order nodes are
 * added and are never reordered afterwards, so a {@link NodeId} stays valid for the snapshot's
 * whole lifetime.
 */
final class SnapshotBuilder {

    static final int NO_PARENT = -1;

    /** One arena per snapshot; every {@link GeometryRef} decodes into it. */
    final Arena arena = Arena.ofShared();

    private int[] parents = new int[64];
    private int[] firstChild = new int[64];
    private int[] childCount = new int[64];
    private int[] objectIdByIndex = new int[64];
    private NodeKind[] kinds = new NodeKind[64];
    private String[] names = new String[64];
    private String[] nodeTypes = new String[64];
    private String[] typeGuids = new String[64];
    private Attributes[] attributes = new Attributes[64];
    private GeometryRef[] geometryRefs = new GeometryRef[64];
    /** Six floats per node: minX, minY, minZ, maxX, maxY, maxZ. Valid only where {@link #hasBounds}. */
    private float[] bounds = new float[64 * 6];
    private boolean[] hasBounds = new boolean[64];
    /**
     * Local transform per node, sixteen column-major floats at {@code index * 16}. Identity where
     * {@link #hasTransform} is false. Filled at freeze time by {@link #composeWorldTransforms()}.
     */
    private float[] transforms = new float[64 * 16];
    private boolean[] hasTransform = new boolean[64];
    /** Transform relative to the file's root, sixteen column-major floats at {@code index * 16}. */
    private float[] worldTransforms = new float[64 * 16];
    /**
     * Diffuse colour and alpha per node, four floats (r, g, b, a) at {@code index * 4}, from the
     * material attribute attached to the node. {@link #hasMaterial} says which nodes carry one; a
     * node without one inherits from whatever is above it.
     */
    private float[] materials = new float[64 * 4];
    private boolean[] hasMaterial = new boolean[64];
    /**
     * Reflection factors per node, ten floats (ambient r/g/b, specular r/g/b, emission r/g/b,
     * shininess) at {@code index * 10}, from the same material attribute as {@link #materials}.
     * {@link #hasShading} says which nodes carry one. Stored apart from the colour so a host that
     * repaints a node leaves the authored reflection alone.
     */
    private float[] shadings = new float[64 * 10];
    private boolean[] hasShading = new boolean[64];
    /**
     * Object ID of the logical element each instance node references, 0 when the node is not an
     * instance. Kept separate from the child table because one shape can be instanced many times
     * while the parent/child tables give every node exactly one parent.
     */
    private int[] instanceTargets = new int[64];
    /**
     * Nodes the file itself marked as ignored. JT stores this in bit 0 of the node flags of the
     * base node data, where a set bit means the node and everything below it should be skipped.
     * Stored as the flag rather than its negation because a fresh {@code boolean[]} is already
     * false, i.e. visible, so nothing has to be pre-filled.
     */
    private boolean[] ignored = new boolean[64];
    /**
     * Level-of-detail span declared by a node, set only on the nodes whose own element was a
     * {@code RangeLOD}. The span holds the range limits the file stores for the coarser tiers;
     * a node without one is not a tier choice point.
     */
    private LodSelector.LodSpan[] lodSpans = new LodSelector.LodSpan[64];

    /** Child object ids per node index, resolved to indices by {@link #linkPendingChildren()}. */
    private final List<int[]> pendingChildIds = new ArrayList<>();
    private final Map<Integer, Integer> indexByObjectId = new HashMap<>();

    private int size;
    private int[] rootIds = new int[0];
    private int rootCount;
    private final List<SegmentInfo> segments = new ArrayList<>();
    private final Map<String, Integer> segmentToNode = new HashMap<>();
    private final List<Diagnostic> diagnostics = new ArrayList<>();
    private MetadataStore metadata = MetadataStore.empty();
    private PmiStore pmi = PmiStore.empty();
    /** True when the rows in {@link #segments} came from a real JT table of contents. */
    private boolean jtBacked;

    SnapshotBuilder() {
    }

    /** Says that the segment rows added so far describe a real JT file on disk. */
    void markJtBacked() {
        jtBacked = true;
    }

    int size() {
        return size;
    }

    /** Reserves the next {@link NodeId} for a node with the given JT object id. */
    int addNode(int objectId, NodeKind kind, String name, String nodeType, String typeGuid,
                Attributes nodeAttributes, GeometryRef geometry) {
        int index = size++;
        ensureCapacity(size);
        parents[index] = NO_PARENT;
        firstChild[index] = 0;
        childCount[index] = 0;
        objectIdByIndex[index] = objectId;
        kinds[index] = kind == null ? NodeKind.UNKNOWN : kind;
        names[index] = name;
        nodeTypes[index] = nodeType;
        typeGuids[index] = typeGuid;
        attributes[index] = nodeAttributes == null ? Attributes.EMPTY : nodeAttributes;
        geometryRefs[index] = geometry;
        while (pendingChildIds.size() < size) {
            pendingChildIds.add(null);
        }
        pendingChildIds.set(index, new int[0]);
        indexByObjectId.put(objectId, index);
        return index;
    }

    int indexOf(int objectId) {
        Integer index = indexByObjectId.get(objectId);
        return index == null ? NO_PARENT : index;
    }

    /**
     * Records the bounding box a node's own element carries in the file. Six floats in
     * minX, minY, minZ, maxX, maxY, maxZ order; null when the element type stores none.
     */
    void setBounds(int index, float[] box) {
        if (box == null || box.length != 6) {
            return;
        }
        int slot = index * 6;
        System.arraycopy(box, 0, bounds, slot, 6);
        hasBounds[index] = true;
    }

    /**
     * Records the transform a node's own attribute carries, relative to its parent. Null and the
     * identity matrix both mean "nothing to store", so the row stays absent and the handle reports
     * identity.
     */
    void setTransform(int index, Matrix4x4f transform) {
        if (transform == null || transform.isIdentity()) {
            return;
        }
        System.arraycopy(transform.storage(), 0, transforms, index * 16, 16);
        hasTransform[index] = true;
    }

    /**
     * Records the colour a node's own material attribute carried. Null is ignored, so a node that
     * inherits its colour from above keeps reporting none.
     */
    void setMaterial(int index, NodeMaterial material) {
        if (material == null) {
            return;
        }
        System.arraycopy(material.rgba(), 0, materials, index * 4, 4);
        hasMaterial[index] = true;
    }

    /**
     * Records the reflection factors a node's own material attribute carried. Null is ignored, so a
     * node whose file stated no material keeps reporting none and the renderer falls back to its own.
     */
    void setShading(int index, NodeShading shading) {
        if (shading == null) {
            return;
        }
        System.arraycopy(shading.toFloatArray(), 0, shadings, index * 10, 10);
        hasShading[index] = true;
    }

    /**
     * Records the logical element an instance node references. Zero is ignored: an unset reference
     * and "not an instance" are the same thing.
     */
    void setInstanceTarget(int index, int targetObjectId) {
        if (targetObjectId != 0) {
            instanceTargets[index] = targetObjectId;
        }
    }

    /**
     * Records the node flags the file stored for this node. Only the ignore flag is defined, so the
     * word is reduced to it here.
     */
    void setNodeFlags(int index, long nodeFlags) {
        ignored[index] = BaseNodeDataRecord.isIgnored(nodeFlags);
    }

    /**
     * Records the level-of-detail span a {@code RangeLOD} node declared. Null is ignored, so a
     * node that is not a tier choice point keeps reporting no span.
     */
    void setLodSpan(int index, LodSelector.LodSpan span) {
        if (span != null) {
            lodSpans[index] = span;
        }
    }

    /**
     * Declares the children of a node in traversal order. A child already attached somewhere else
     * is skipped: JT allows a logical element to be referenced more than once, and the first
     * reference wins, which is the rule the viewer has always applied.
     */
    void linkChildren(int parentIndex, int[] childObjectIds) {
        if (childObjectIds == null || childObjectIds.length == 0) {
            return;
        }
        pendingChildIds.set(parentIndex, childObjectIds);
    }

    void setRoots(int[] objectIds) {
        rootIds = new int[objectIds.length];
        rootCount = 0;
        for (int objectId : objectIds) {
            int index = indexOf(objectId);
            if (index != NO_PARENT) {
                rootIds[rootCount++] = index;
            }
        }
    }

    void addSegment(SegmentInfo segment) {
        segments.add(segment);
    }

    /**
     * Records which node a ShapeLOD segment's geometry was attached to, so a caller can go from a
     * segment in the table of contents back to the node that renders it.
     */
    void mapSegmentToNode(String segmentGuid, int nodeIndex) {
        if (segmentGuid != null) {
            segmentToNode.put(segmentGuid.toLowerCase(), nodeIndex);
        }
    }

    void setMetadata(MetadataStore store) {
        this.metadata = store == null ? MetadataStore.empty() : store;
    }

    void setPmi(PmiStore store) {
        this.pmi = store == null ? PmiStore.empty() : store;
    }

    void addDiagnostic(Diagnostic diagnostic) {
        diagnostics.add(diagnostic);
    }

    /**
     * Freezes the staged tables into a snapshot. Child lists are concatenated into one flat array
     * so a node's children are a contiguous {@code (firstChild, childCount)} range, which is the
     * layout the renderer will read straight off the graph tables.
     */
    JtSnapshot build(Path path, FileHeaderRecord fileHeader, JtReadOptions options) {
        int[] childSlots = new int[size];
        int cursor = 0;
        for (int index = 0; index < size; index++) {
            int[] childObjectIds = pendingChildIds.get(index);
            int written = 0;
            for (int objectId : childObjectIds) {
                int childIndex = indexOf(objectId);
                if (childIndex == NO_PARENT || parents[childIndex] != NO_PARENT) {
                    continue;
                }
                parents[childIndex] = index;
                childSlots[cursor + written++] = childIndex;
            }
            firstChild[index] = cursor;
            childCount[index] = written;
            cursor += written;
        }

        int[] trimmedRoots = new int[rootCount];
        System.arraycopy(rootIds, 0, trimmedRoots, 0, rootCount);
        int[] trimmedSlots = new int[cursor];
        System.arraycopy(childSlots, 0, trimmedSlots, 0, cursor);

        unionChildBounds(childSlots);
        composeWorldTransforms(childSlots);
        propagateIgnored(childSlots);

        return new JtSnapshot(path, fileHeader, options, this, jtBacked,
                trim(parents), trim(firstChild), trim(childCount), trimmedSlots, trim(objectIdByIndex),
                trim(kinds), trim(names), trim(nodeTypes), trim(typeGuids),
                trim(attributes), trim(geometryRefs),
                java.util.Arrays.copyOf(bounds, size * 6), java.util.Arrays.copyOf(hasBounds, size),
                java.util.Arrays.copyOf(transforms, size * 16), java.util.Arrays.copyOf(hasTransform, size),
                java.util.Arrays.copyOf(worldTransforms, size * 16),
                java.util.Arrays.copyOf(materials, size * 4), java.util.Arrays.copyOf(hasMaterial, size),
                java.util.Arrays.copyOf(shadings, size * 10), java.util.Arrays.copyOf(hasShading, size),
                java.util.Arrays.copyOf(instanceTargets, size),
                java.util.Arrays.copyOf(ignored, size),
                trim(lodSpans),
                trimmedRoots);
    }

    /**
     * Fills the world-transform table: each node's matrix is the product of its own transform with
     * its parent's world transform, so a renderer can place a node without walking the graph. Done
     * at freeze time because the product is a property of the file, not of the caller, and computing
     * it once keeps every consumer from re-multiplying the chain per frame.
     *
     * <p>Iterative post-order over the roots, matching {@link #unionChildBounds}: a snapshot can hold
     * tens of thousands of nodes and a recursive walk would put the whole branch depth on the stack.
     * Nodes unreachable from a root (unlinked property atoms) keep the identity.</p>
     */
    private void composeWorldTransforms(int[] childSlots) {
        for (int i = 0; i < size; i++) {
            System.arraycopy(Matrix4x4f.IDENTITY.storage(), 0, worldTransforms, i * 16, 16);
        }
        int[] stack = new int[size];
        boolean[] visited = new boolean[size];
        for (int root = 0; root < rootCount; root++) {
            int top = -1;
            stack[++top] = rootIds[root];
            while (top >= 0) {
                int node = stack[top--];
                if (visited[node]) {
                    continue;
                }
                visited[node] = true;
                int target = node * 16;
                int parent = parents[node];
                if (hasTransform[node]) {
                    if (parent == NO_PARENT) {
                        System.arraycopy(transforms, target, worldTransforms, target, 16);
                    } else {
                        Matrix4x4f world = Matrix4x4f.fromStorage(worldTransforms, parent * 16)
                                .multiply(Matrix4x4f.fromStorage(transforms, target));
                        System.arraycopy(world.storage(), 0, worldTransforms, target, 16);
                    }
                } else if (parent != NO_PARENT) {
                    System.arraycopy(worldTransforms, parent * 16, worldTransforms, target, 16);
                }
                int end = firstChild[node] + childCount[node];
                for (int slot = firstChild[node]; slot < end; slot++) {
                    int child = childSlots[slot];
                    if (!visited[child]) {
                        stack[++top] = child;
                    }
                }
            }
        }
    }

    /**
     * Propagates the file's ignore flag down the graph. The format describes the flag as applying to
     * the node <em>and its children</em>, so a hidden branch stays hidden for every descendant;
     * resolving that once at freeze time is what lets {@link NodeHandle#visible()} be a single array
     * read instead of a walk up to the root. Nodes unreachable from a root keep their own flag,
     * which is the only thing knowable about them.
     */
    private void propagateIgnored(int[] childSlots) {
        int[] stack = new int[size];
        boolean[] visited = new boolean[size];
        for (int root = 0; root < rootCount; root++) {
            int top = -1;
            stack[++top] = rootIds[root];
            while (top >= 0) {
                int node = stack[top--];
                if (visited[node]) {
                    continue;
                }
                visited[node] = true;
                int parent = parents[node];
                if (parent != NO_PARENT && ignored[parent]) {
                    ignored[node] = true;
                }
                int end = firstChild[node] + childCount[node];
                for (int slot = firstChild[node]; slot < end; slot++) {
                    int child = childSlots[slot];
                    if (!visited[child]) {
                        stack[++top] = child;
                    }
                }
            }
        }
    }

    /**
     * Gives every container node the box of everything below it. Only a few element types carry a
     * box in the file, so a group, part or metadata node would otherwise report nothing and a
     * renderer could not cull or frame it. The boxes the file stores are already expressed in the
     * space of their owning node, so a plain union is exact for the files Voyager reads today.
     */
    private void unionChildBounds(int[] childSlots) {
        int[] stack = new int[size];
        boolean[] visited = new boolean[size];
        for (int root = 0; root < rootCount; root++) {
            int top = -1;
            stack[++top] = rootIds[root];
            while (top >= 0) {
                int node = stack[top];
                if (!visited[node]) {
                    visited[node] = true;
                    int end = firstChild[node] + childCount[node];
                    for (int slot = firstChild[node]; slot < end; slot++) {
                        int child = childSlots[slot];
                        if (!visited[child]) {
                            stack[++top] = child;
                        }
                    }
                    continue;
                }
                top = top - 1;
                int target = node * 6;
                int end = firstChild[node] + childCount[node];
                for (int slot = firstChild[node]; slot < end; slot++) {
                    int child = childSlots[slot];
                    if (!hasBounds[child]) {
                        continue;
                    }
                    int source = child * 6;
                    if (!hasBounds[node]) {
                        System.arraycopy(bounds, source, bounds, target, 6);
                        hasBounds[node] = true;
                        continue;
                    }
                    bounds[target] = Math.min(bounds[target], bounds[source]);
                    bounds[target + 1] = Math.min(bounds[target + 1], bounds[source + 1]);
                    bounds[target + 2] = Math.min(bounds[target + 2], bounds[source + 2]);
                    bounds[target + 3] = Math.max(bounds[target + 3], bounds[source + 3]);
                    bounds[target + 4] = Math.max(bounds[target + 4], bounds[source + 4]);
                    bounds[target + 5] = Math.max(bounds[target + 5], bounds[source + 5]);
                }
            }
        }
    }

    private int[] trim(int[] values) {
        return java.util.Arrays.copyOf(values, size);
    }

    private <T> T[] trim(T[] values) {
        @SuppressWarnings("unchecked")
        T[] out = (T[]) java.lang.reflect.Array.newInstance(values.getClass().getComponentType(), size);
        System.arraycopy(values, 0, out, 0, size);
        return out;
    }

    private void ensureCapacity(int required) {
        if (required <= parents.length) {
            return;
        }
        int next = parents.length * 2;
        while (next < required) {
            next *= 2;
        }
        parents = java.util.Arrays.copyOf(parents, next);
        firstChild = java.util.Arrays.copyOf(firstChild, next);
        childCount = java.util.Arrays.copyOf(childCount, next);
        objectIdByIndex = java.util.Arrays.copyOf(objectIdByIndex, next);
        kinds = java.util.Arrays.copyOf(kinds, next);
        names = java.util.Arrays.copyOf(names, next);
        nodeTypes = java.util.Arrays.copyOf(nodeTypes, next);
        typeGuids = java.util.Arrays.copyOf(typeGuids, next);
        attributes = java.util.Arrays.copyOf(attributes, next);
        geometryRefs = java.util.Arrays.copyOf(geometryRefs, next);
        bounds = java.util.Arrays.copyOf(bounds, next * 6);
        hasBounds = java.util.Arrays.copyOf(hasBounds, next);
        transforms = java.util.Arrays.copyOf(transforms, next * 16);
        hasTransform = java.util.Arrays.copyOf(hasTransform, next);
        worldTransforms = java.util.Arrays.copyOf(worldTransforms, next * 16);
        materials = java.util.Arrays.copyOf(materials, next * 4);
        hasMaterial = java.util.Arrays.copyOf(hasMaterial, next);
        shadings = java.util.Arrays.copyOf(shadings, next * 10);
        hasShading = java.util.Arrays.copyOf(hasShading, next);
        instanceTargets = java.util.Arrays.copyOf(instanceTargets, next);
        ignored = java.util.Arrays.copyOf(ignored, next);
        lodSpans = java.util.Arrays.copyOf(lodSpans, next);
    }

    // Package-private table access for JtSnapshot's constructor.
    int[] parentsTable() {
        return parents;
    }

    int[] firstChildTable() {
        return firstChild;
    }

    int[] childCountTable() {
        return childCount;
    }

    int[] objectIdTable() {
        return objectIdByIndex;
    }

    NodeKind[] kindTable() {
        return kinds;
    }

    String[] nameTable() {
        return names;
    }

    String[] nodeTypeTable() {
        return nodeTypes;
    }

    String[] typeGuidTable() {
        return typeGuids;
    }

    Attributes[] attributeTable() {
        return attributes;
    }

    GeometryRef[] geometryTable() {
        return geometryRefs;
    }

    float[] boundsTable() {
        return bounds;
    }

    boolean[] hasBoundsTable() {
        return hasBounds;
    }

    boolean[] ignoredTable() {
        return ignored;
    }

    int[] rootIds() {
        return rootIds;
    }

    List<SegmentInfo> segments() {
        return segments;
    }

    Map<String, Integer> segmentToNode() {
        return segmentToNode;
    }

    MetadataStore metadata() {
        return metadata;
    }

    PmiStore pmi() {
        return pmi;
    }

    List<Diagnostic> diagnostics() {
        return diagnostics;
    }
}
