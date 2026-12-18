package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.model.NodeElementType;
import io.github.tomusin.voyager.segments.DataSegmentType;
import io.github.tomusin.voyager.utils.ReadFromBufferUtils;
import io.github.tomusin.voyager.utils.SegmentCompression;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Writes a JT 10.5 file from the hub, for a scene that never came from a JT file.
 *
 * <p>{@link JtWriter} reproduces the bytes it read and rewrites only what the hub edited, so it
 * needs a source file. A scene imported from glTF has no JT segments at all, and the only way to
 * save it as JT is to author the file from nothing: a header, a table of contents, a logical scene
 * graph whose elements are all new, and a shape segment per mesh. This class does that.</p>
 *
 * <p>Layout follows the JT 10.5 format description, and every rule below was settled by testing the
 * output against the reference reader rather than by trusting this repository's reader: a file that
 * this repository can read is not necessarily a file anyone else can open. The pieces are shared
 * with the editor path wherever possible:
 * {@link LsgSegmentSynthesizer.Out} is the byte sink, {@link ShapeSegmentSynthesizer} writes each
 * shape segment, and {@link JtGuid} names everything, so the same scene written twice produces the
 * same bytes.</p>
 *
 * <p>What is written per node: its element (partition, group, part, instance, meta data, range LOD
 * or shape node), a {@code JT_PROP_NAME} string atom when the node is named, a geometric transform
 * attribute when it is placed, and a late-load property atom pointing at its shape segment. A
 * range LOD node is inserted above a node that carries several LOD tiers, because that is the only
 * way the format can express them. A mesh the topological coder cannot hold is reported in
 * {@link Result#skipped()} and left out; unlike the editor path there are no original bytes to fall
 * back on.</p>
 */
public final class JtSceneWriter {

    /** The width the reader takes as the version line. */
    static final int BANNER_BYTES = 80;
    /**
     * The banner this writer emits. The reader takes the first 80 bytes of the file as the version
     * line and expects the last five of them to be {@code " \n\r\n "}, warning that the file may be
     * corrupted when they are not, so the name is padded out to the full width with spaces.
     *
     * <p>The version has to be one the reference reader accepts. Its JT 10.x loader parses a
     * {@code 10.4}, {@code 10.5} or {@code 10.6} banner and refuses {@code 10.0} through
     * {@code 10.3} outright, whatever the rest of the file holds, so this writer aims at the JTIAP
     * Edition 3 version the format description it follows is written against.</p>
     */
    static final String VERSION_BANNER = paddedBanner("Version 10.5 JT  Voyager");

    private static String paddedBanner(String label) {
        StringBuilder banner = new StringBuilder(BANNER_BYTES).append(label);
        while (banner.length() < BANNER_BYTES - 5) {
            banner.append(' ');
        }
        return banner.append(" \n\r\n ").toString();
    }
    /** Header bytes before the table of contents in a 10.x file. */
    static final int TOC_OFFSET = 109;
    /** One table-of-contents row in a 10.x file. */
    static final int TOC_ROW = 32;
    /** The offset of the 8-byte table-of-contents offset inside a 10.x header. */
    static final int TOC_OFFSET_FIELD = 85;
    /** The offset of the logical scene graph segment GUID inside a 10.x header. */
    static final int GUID_OFFSET = 93;
    /** Bytes of a logical element that its length field does not count: the length field itself. */
    static final int LENGTH_FIELD = 4;
    /** Bytes a compressed segment puts in front of its stored payload. */
    static final int COMPRESSION_ENVELOPE = 33;
    static final int COMPRESSION_FLAG = 2;
    static final int COMPRESSION_ALGORITHM = 2;
    /** The 16-byte GUID every element list is closed with. */
    static final int END_OF_ELEMENTS = 16;
    /** Bytes of a logical element header after the length field. */
    static final int ELEMENT_HEADER_BYTES = 25;
    /** Every element version this writer emits. */
    static final int ELEMENT_VERSION = 2;
    /** Version fields in a 10.x file are one byte wide. */
    static final int VERSION_WIDTH = 1;
    /** State flags of a property atom; the corpus writes this constant. */
    static final int ATOM_STATE_FLAGS = 0x40000000;
    /** The vertex binding of a shape whose normals are bound to its vertices. */
    static final long VERTEX_BINDINGS = 0x4AL;
    /** Base attribute version of a transform attribute; version 2 would ask for a palette index. */
    static final int BASE_ATTRIBUTE_VERSION = 1;
    /** The mask that says all sixteen matrix slots are present. */
    static final int FULL_MATRIX_MASK = 0xFFFF;
    /** Node flag that hides a node and everything below it. */
    static final int IGNORE_FLAG = 0x1;
    /** Property that carries a node's name. */
    static final String NAME_PROPERTY = "JT_PROP_NAME";
    /** Property that carries the late-load atom naming a node's shape segment. */
    static final String SHAPE_PROPERTY = "JT_LLPROP_SHAPEIMPL";
    /** Base type byte of each element family, as the corpus writes them. */
    static final int BASE_TYPE_INSTANCE = 0;
    static final int BASE_TYPE_NODE = 1;
    static final int BASE_TYPE_SHAPE_NODE = 2;
    static final int BASE_TYPE_ATTRIBUTE = 3;
    static final int BASE_TYPE_ATOM = 5;
    static final int BASE_TYPE_LATE_LOAD = 8;
    /** Provenance properties the info segment records about this writer. */
    static final String ORIGINATOR_PROPERTY = "JT_PROP_ORIGINATOR";
    static final String ORIGINATOR_VALUE = "Voyager";
    static final String FORMAT_PROPERTY = "JT_PROP_JT_FILE_FORMAT";
    static final String FORMAT_VALUE = "10.5";
    /** GUID salts: one namespace per kind of identifier, so they never collide. */
    static final int SALT_LSG = 1;
    static final int SALT_SHAPE = 2;
    static final int SALT_INFO = 3;

    private JtSceneWriter() {
    }

    /**
     * What was written.
     *
     * @param target the file
     * @param bytes its size
     * @param nodes elements in the scene graph
     * @param shapes shape segments written
     * @param skipped nodes whose geometry could not be encoded, empty when everything went in
     */
    public record Result(Path target, long bytes, int nodes, int shapes, List<String> skipped) {

        public Result {
            skipped = List.copyOf(skipped);
        }

        /** @return true when every mesh in the scene was encoded
         */
        public boolean complete() {
            return skipped.isEmpty();
        }
    }

    /**
     * Writes a scene, including the caller's edits.
     *
     * @param session the hub scene with its edit overlay
     * @param target  the file to write
     * @return what was written
     * @throws IOException if the file cannot be written
     */
    public static Result writeSnapshot(SceneSession session, Path target) throws IOException {
        if (session == null) {
            throw new IOException("no scene to write");
        }
        return writeSnapshot(session.snapshot(), target, session.nodeEditPatches());
    }

    /**
     * Writes a scene as it was read.
     *
     * @param snapshot the hub scene
     * @param target   the file to write
     * @return what was written
     * @throws IOException if the file cannot be written
     */
    public static Result writeSnapshot(JtSnapshot snapshot, Path target) throws IOException {
        return writeSnapshot(snapshot, target, Map.of());
    }

    /**
     * Writes the shapes one branch of a scene carries, as a file of their own.
     *
     * <p>A structure file names geometry files rather than holding them, and it hangs every shape of
     * a named file off the entry that names it. So a branch whose shapes were edited cannot point at
     * the file they came from - that file still describes the old positions - and needs a file of its
     * own holding exactly its own shapes. Those shapes are written relative to the branch, which lets
     * the structure file keep naming the branch's own placement above them.</p>
     *
     * @param session the hub scene holding the edits
     * @param branch  the node the shapes hang off, or null when they stand on their own
     * @param shapes  the shapes to write, each taken from {@code session}
     * @param target  the file to write
     * @return what was written
     * @throws IOException if the file cannot be written
     */
    public static Result writeShapes(SceneSession session, SceneSession.SceneNode branch,
            List<SceneSession.SceneNode> shapes, Path target) throws IOException {
        if (session == null) {
            throw new IOException("no scene to write");
        }
        if (target == null) {
            throw new IOException("no target file");
        }
        Matrix4x4f above = branch == null ? Matrix4x4f.IDENTITY : branch.fileWorldTransform();
        if (above == null) {
            above = Matrix4x4f.IDENTITY;
        }
        try {
            above = above.inverted();
        } catch (IllegalArgumentException singular) {
            // A branch that collapses space has no placement to divide out, so the shapes keep the
            // pose they have, which is at least the pose they are drawn with.
            above = Matrix4x4f.IDENTITY;
        }
        List<Plan> plans = new ArrayList<>();
        Plan root = new Plan(null, null, true);
        root.elementType = NodeElementType.PARTITION_NODE;
        root.name = "Voyager";
        plans.add(root);
        for (SceneSession.SceneNode shape : shapes == null ? List.<SceneSession.SceneNode>of() : shapes) {
            NodeHandle handle = shape == null ? null : shape.fileNode();
            if (handle == null || !handle.hasGeometry()) {
                continue;
            }
            Matrix4x4f local = above.multiply(shape.worldTransform());
            if (local.isIdentity()) {
                local = null;
            }
            Plan plan = new Plan(handle, new NodeEditPatch(!shape.visible(), local), false);
            plan.elementType = elementTypeOf(handle);
            plan.name = handle.name();
            plan.lodTier = handle.lodTier();
            plan.lodSpan = handle.lodSpan();
            plans.add(plan);
            root.children.add(plan);
        }
        if (root.children.isEmpty()) {
            throw new IOException("the scene has no shapes to write");
        }
        String identity = identityOf(session.snapshot()) + '|' + target.getFileName();
        return writePlans(plans, target, identity);
    }

    private static Result writeSnapshot(JtSnapshot snapshot, Path target, Map<Integer, NodeEditPatch> edits)
            throws IOException {
        if (snapshot == null) {
            throw new IOException("no scene to write");
        }
        if (target == null) {
            throw new IOException("no target file");
        }
        List<Plan> plans = plan(snapshot, edits);
        if (plans.isEmpty()) {
            throw new IOException("the scene has no nodes to write");
        }
        return writePlans(plans, target, identityOf(snapshot));
    }

    /** Encodes a planned scene and writes it. */
    private static Result writePlans(List<Plan> plans, Path target, String identity) throws IOException {
        ByteOrder order = ByteOrder.LITTLE_ENDIAN;
        List<String> skipped = new ArrayList<>();
        measure(plans, skipped);
        synthesizeShapes(plans, order, skipped);
        Keys keys = allocateIds(plans);

        String lsgGuid = JtGuid.deterministic(identity, SALT_LSG);
        byte[] payload = buildLsgPayload(plans, keys, order);
        byte[] lsg = compress(payload, lsgGuid, order);

        List<byte[]> extras = new ArrayList<>();
        for (Plan plan : plans) {
            if (plan.segment != null) {
                extras.add(plan.segment);
            }
        }
        int shapeSegments = extras.size();
        // A file whose table of contents holds nothing but the scene graph is refused outright by
        // the reference reader, so every authored file also carries the info segment that names this
        // writer. It is the segment the format added for exactly this purpose.
        extras.add(writeInfoSegment(identity, order));
        byte[] file = assembleFile(lsg, lsgGuid, extras, order);
        if (target.getParent() != null) {
            Files.createDirectories(target.getParent());
        }
        try (FileChannel channel = FileChannel.open(target,
                StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
            channel.write(ByteBuffer.wrap(file));
        }
        return new Result(target, file.length, plans.size(), shapeSegments, skipped);
    }

    /** One node of the scene, plus everything the writer decided about it. */
    static final class Plan {
        final NodeHandle handle;
        final NodeEditPatch edit;
        final boolean synthetic;
        NodeElementType elementType;
        String name;
        /** The text of a property atom element, null for every other kind of element. */
        String propertyName;
        /** Which level of detail this plan writes, 0 for the only one a hub node carries. */
        int lodTier;
        BoundingBox box = BoundingBox.EMPTY;
        int vertexCount;
        int triangleCount;
        LodSelector.LodSpan lodSpan;
        int objectId = -1;
        /** Object id of the node an instance proxies, resolved once every node is planned. */
        Integer instanceTargetId;
        /** Child plans, resolved to object ids once every plan has been numbered. */
        final List<Plan> children = new ArrayList<>();
        /** The object ids of {@link #children}, in the same order, filled by {@link #allocateIds}. */
        final List<Integer> childIds = new ArrayList<>();
        final List<Integer> attributeIds = new ArrayList<>();
        int nameValueId = -1;
        int lateLoadId = -1;
        int transformId = -1;
        String segmentGuid;
        int segmentTypeId;
        byte[] segment;
        String refusal;

        Plan(NodeHandle handle, NodeEditPatch edit, boolean synthetic) {
            this.handle = handle;
            this.edit = edit;
            this.synthetic = synthetic;
        }

        boolean isShape() {
            return elementType == NodeElementType.TRI_STRIP_SET_SHAPE_NODE_ELEMENT;
        }
    }

    /** The two property atoms every node's properties point at. */
    record Keys(int nameAtomId, int shapeAtomId) {
    }

    /**
     * Walks the hub and decides which element each node becomes.
     *
     * <p>A JT file hangs its whole tree off one partition node, so a scene with several roots gets a
     * synthetic partition above them. A scene that already has one root and that root is a partition
     * is written as it stands.</p>
     *
     * <p>The list handed back opens with the root element. A reader walking the element list in
     * order takes the first element as the top of the graph, so a root written anywhere else leaves
     * a file it cannot read.</p>
     */
    private static List<Plan> plan(JtSnapshot snapshot, Map<Integer, NodeEditPatch> edits) {
        List<Plan> plans = new ArrayList<>();
        Map<Integer, Plan> byNodeId = new LinkedHashMap<>();
        List<Plan> roots = new ArrayList<>();
        for (NodeHandle root : snapshot.roots()) {
            if (!isSceneGraphNode(root)) {
                continue;
            }
            Plan plan = planTree(root, snapshot, edits, plans, byNodeId, new HashSet<>());
            if (plan != null) {
                roots.add(plan);
            }
        }
        if (roots.isEmpty()) {
            return plans;
        }
        Plan root;
        if (roots.size() == 1 && roots.get(0).elementType == NodeElementType.PARTITION_NODE) {
            root = roots.get(0);
        } else {
            root = new Plan(null, null, true);
            root.elementType = NodeElementType.PARTITION_NODE;
            root.name = "Voyager";
            root.children.addAll(roots);
            plans.add(root);
        }
        linkInstances(plans, byNodeId);
        List<Plan> ordered = new ArrayList<>(plans.size());
        ordered.add(root);
        for (Plan plan : plans) {
            if (plan != root) {
                ordered.add(plan);
            }
        }
        return ordered;
    }

    /**
     * Points every instance element at the node it proxies.
     *
     * <p>The target is resolved here rather than while planning, because it usually sits in a
     * subtree that has not been planned yet. An instance element carries exactly one child id, and
     * a reader that finds that id naming nothing cannot read the file, so an instance that cannot
     * name exactly one node is written as a plain group instead; a group loses nothing, since it
     * simply lists all the children it has. Naming the instance itself, or one of its own
     * ancestors, would be just as fatal: a reader that expands instances walks straight into a
     * cycle and overflows its stack.</p>
     */
    private static void linkInstances(List<Plan> plans, Map<Integer, Plan> byNodeId) {
        for (Plan plan : plans) {
            if (plan.elementType != NodeElementType.INSTANCE_NODE_ELEMENT) {
                continue;
            }
            Plan target = plan.instanceTargetId == null ? null : byNodeId.get(plan.instanceTargetId);
            if (target == null) {
                target = plan.children.isEmpty() ? null : plan.children.get(0);
            }
            if (target == null || reaches(plan, target)) {
                plan.elementType = NodeElementType.GROUP_NODE_ELEMENT;
                continue;
            }
            plan.children.clear();
            plan.children.add(target);
        }
    }

    /** Whether {@code target} hangs below {@code from}, which is what makes a link circular. */
    private static boolean reaches(Plan from, Plan target) {
        if (from == target) {
            return true;
        }
        for (Plan child : from.children) {
            if (reaches(child, target)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Whether a hub node becomes an element of the scene graph.
     *
     * <p>The reader makes a node out of every element record it parses, property atoms included, so
     * a hub read from a JT file holds atoms hung off the node that owns their properties. They are
     * written back as those properties, never as part of the graph: a child list naming an atom's
     * object id, or a property-table row owned by one, is something the reference reader refuses.</p>
     */
    private static boolean isSceneGraphNode(NodeHandle node) {
        return node.kind() != NodeKind.ATTRIBUTE;
    }

    /**
     * Plans one node and its subtree, returning the plan the parent should link to. A node that
     * already carries a range LOD span in the hub is kept as it stands: the hub links a range LOD
     * node to one shape node per tier, which is exactly the shape the file has to take.
     */
    private static Plan planTree(NodeHandle node, JtSnapshot snapshot, Map<Integer, NodeEditPatch> edits,
            List<Plan> plans, Map<Integer, Plan> byNodeId, Set<Integer> visiting) {
        if (node == null || !visiting.add(node.objectId())) {
            return null;
        }
        Plan plan = new Plan(node, edits.get(node.objectId()), false);
        plan.elementType = elementTypeOf(node);
        plan.name = node.name();
        plan.lodSpan = node.lodSpan();
        plan.lodTier = node.lodTier();
        plans.add(plan);
        byNodeId.put(node.objectId(), plan);

        for (NodeHandle child : snapshot.children(node.id())) {
            if (!isSceneGraphNode(child)) {
                continue;
            }
            Plan childPlan = planTree(child, snapshot, edits, plans, byNodeId, visiting);
            if (childPlan != null && childPlan != plan) {
                plan.children.add(childPlan);
            }
        }
        visiting.remove(node.objectId());

        if (node.isInstance()) {
            NodeHandle target = node.instanceTarget();
            if (target != null) {
                plan.instanceTargetId = target.objectId();
            }
        }
        return plan;
    }

    /**
     * The element a hub node becomes. The hub records the element name it read the node from, so a
     * JT scene keeps its own element types; an imported scene names its nodes {@code GLTF_NODE},
     * which is no element at all, so its kind decides instead.
     */
    private static NodeElementType elementTypeOf(NodeHandle node) {
        NodeElementType byName = NodeElementType.fromName(node.nodeType()).orElse(null);
        if (byName != null && WRITABLE_ELEMENTS.contains(byName)) {
            return byName;
        }
        return switch (node.kind()) {
            case SHAPE -> NodeElementType.TRI_STRIP_SET_SHAPE_NODE_ELEMENT;
            case PART -> NodeElementType.PART_NODE_ELEMENT;
            case PARTITION -> NodeElementType.PARTITION_NODE;
            case LOD -> NodeElementType.RANGE_LOD_NODE_ELEMENT;
            case INSTANCE -> NodeElementType.INSTANCE_NODE_ELEMENT;
            case METADATA -> NodeElementType.META_DATA_NODE_ELEMENT;
            // An attribute or property atom is not a node in the graph; {@link #isSceneGraphNode}
            // keeps one from ever being planned. Falling back to a group keeps the scene whole if a
            // hub ever hands one over some other way.
            case ATTRIBUTE -> NodeElementType.GROUP_NODE_ELEMENT;
            case ASSEMBLY, DRAWABLE, UNKNOWN -> NodeElementType.GROUP_NODE_ELEMENT;
        };
    }

    /** The element types this writer knows how to serialise. */
    private static final Set<NodeElementType> WRITABLE_ELEMENTS = Set.of(
            NodeElementType.PARTITION_NODE,
            NodeElementType.GROUP_NODE_ELEMENT,
            NodeElementType.PART_NODE_ELEMENT,
            NodeElementType.META_DATA_NODE_ELEMENT,
            NodeElementType.INSTANCE_NODE_ELEMENT,
            NodeElementType.RANGE_LOD_NODE_ELEMENT,
            NodeElementType.TRI_STRIP_SET_SHAPE_NODE_ELEMENT);

    /** Reads the geometry of every planned node so bounds and counts are known. */
    private static void measure(List<Plan> plans, List<String> skipped) {
        for (Plan plan : plans) {
            if (plan.handle == null) {
                continue;
            }
            plan.box = plan.handle.bounds();
            if (!plan.handle.hasGeometry()) {
                continue;
            }
            GeometryRef ref = plan.handle.geometry();
            MeshView mesh = ref == null ? null : ref.mesh();
            if (mesh == null || !mesh.hasPositions()) {
                plan.refusal = "no positions";
                skipped.add(describe(plan) + ": " + plan.refusal);
                continue;
            }
            plan.vertexCount = mesh.vertexCount();
            plan.triangleCount = mesh.triangleCount() / 3;
        }
    }

    /** Encodes one shape segment per planned shape node. */
    private static void synthesizeShapes(List<Plan> plans, ByteOrder order, List<String> skipped) {
        for (Plan plan : plans) {
            if (plan.handle == null || !plan.handle.hasGeometry() || plan.refusal != null) {
                continue;
            }
            plan.elementType = NodeElementType.TRI_STRIP_SET_SHAPE_NODE_ELEMENT;
            GeometryRef ref = plan.handle.geometry();
            MeshView mesh = ref == null ? null : ref.mesh();
            if (mesh == null || !mesh.hasPositions()) {
                plan.refusal = "no geometry to write";
                skipped.add(describe(plan) + ": " + plan.refusal);
                continue;
            }
            plan.segmentGuid = JtGuid.deterministic(segmentIdentity(plan), SALT_SHAPE);
            ShapeSegmentSynthesizer.Result result = ShapeSegmentSynthesizer.synthesize(mesh, plan.segmentGuid,
                    SHAPE_ELEMENT_OBJECT_ID_PLACEHOLDER, order, 10);
            if (result.segment() == null) {
                plan.refusal = result.warnings().isEmpty() ? "the coder refused the mesh"
                        : String.join("; ", result.warnings());
                plan.segmentGuid = null;
                skipped.add(describe(plan) + ": " + plan.refusal);
                continue;
            }
            plan.segment = result.segment();
            plan.segmentTypeId = SHAPE_SEGMENT_TYPE_ID;
            // The coder welds identical positions and drops the triangles that cover no area, so the
            // segment holds less than the mesh handed it. The node's counts must name what the
            // segment actually holds.
            plan.vertexCount = result.storedVertexCount();
            plan.triangleCount = result.storedTriangleCount();
            BoundingBox measured = meshBounds(mesh);
            if (measured != null) {
                plan.box = measured;
            }
        }
    }

    /**
     * The box of a mesh on its own. A node's box from the hub already covers its whole subtree, which
     * for a shape node is the shape itself; the measured box is used when the hub carries none.
     */
    private static BoundingBox meshBounds(MeshView mesh) {
        float minX = Float.MAX_VALUE;
        float minY = Float.MAX_VALUE;
        float minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE;
        float maxY = -Float.MAX_VALUE;
        float maxZ = -Float.MAX_VALUE;
        for (int i = 0; i < mesh.vertexCount(); i++) {
            float x = mesh.x(i);
            float y = mesh.y(i);
            float z = mesh.z(i);
            if (x < minX) {
                minX = x;
            }
            if (y < minY) {
                minY = y;
            }
            if (z < minZ) {
                minZ = z;
            }
            if (x > maxX) {
                maxX = x;
            }
            if (y > maxY) {
                maxY = y;
            }
            if (z > maxZ) {
                maxZ = z;
            }
        }
        return mesh.vertexCount() == 0 ? null : new BoundingBox(minX, minY, minZ, maxX, maxY, maxZ);
    }

    /** The segment type id {@link ShapeSegmentSynthesizer} always writes. */
    static final int SHAPE_SEGMENT_TYPE_ID = 7;

    /** The object id a shape element carries; the reader links geometry by the late-load atom. */
    static final int SHAPE_ELEMENT_OBJECT_ID_PLACEHOLDER = 0;

    /**
     * Numbers every element from zero with no gaps, so the property table can address them, and adds
     * the elements that hang off a node: one {@code JT_PROP_NAME} atom per named node, one late-load
     * atom per shape, and one transform attribute per placed node.
     *
     * @return the ids of the two shared property-name atoms
     */
    private static Keys allocateIds(List<Plan> plans) {
        Plan nameKey = new Plan(null, null, true);
        nameKey.elementType = NodeElementType.STRING_PROPERTY_ATOM_ELEMENT;
        nameKey.propertyName = NAME_PROPERTY;
        Plan shapeKey = new Plan(null, null, true);
        shapeKey.elementType = NodeElementType.STRING_PROPERTY_ATOM_ELEMENT;
        shapeKey.propertyName = SHAPE_PROPERTY;

        int next = 0;
        for (Plan plan : plans) {
            plan.objectId = next++;
        }
        nameKey.objectId = next++;
        shapeKey.objectId = next++;
        plans.add(nameKey);
        plans.add(shapeKey);

        for (Plan plan : new ArrayList<>(plans)) {
            if (plan.handle == null) {
                continue;
            }
            if (plan.name != null && !plan.name.isEmpty()) {
                Plan atom = new Plan(null, null, true);
                atom.elementType = NodeElementType.STRING_PROPERTY_ATOM_ELEMENT;
                atom.propertyName = plan.name;
                atom.objectId = next++;
                plans.add(atom);
                plan.nameValueId = atom.objectId;
            }
            if (plan.segment != null) {
                Plan atom = new Plan(null, null, true);
                atom.elementType = NodeElementType.LATE_LOADED_PROPERTY_ATOM_ELEMENT;
                atom.segmentGuid = plan.segmentGuid;
                atom.segmentTypeId = plan.segmentTypeId;
                atom.objectId = next++;
                plans.add(atom);
                plan.lateLoadId = atom.objectId;
            }
            if (plan.edit != null && plan.edit.localTransform() != null) {
                Plan attribute = new Plan(null, plan.edit, true);
                attribute.elementType = NodeElementType.GEOMETRIC_TRANSFORM_ATTRIBUTE_ELEMENT;
                attribute.objectId = next++;
                plans.add(attribute);
                plan.transformId = attribute.objectId;
                plan.attributeIds.add(attribute.objectId);
            }
        }
        for (Plan plan : plans) {
            for (Plan child : plan.children) {
                if (child == plan || !isGraphElement(child)) {
                    continue;
                }
                plan.childIds.add(child.objectId);
            }
        }
        return new Keys(nameKey.objectId, shapeKey.objectId);
    }

    /**
     * Whether an element may be named in a child list. Only the three node base types can hold a
     * place in the graph; naming an atom or an attribute leaves a reader resolving a child that is
     * not a node.
     */
    private static boolean isGraphElement(Plan plan) {
        int baseType = baseTypeOf(plan.elementType == null
                ? NodeElementType.GROUP_NODE_ELEMENT : plan.elementType);
        return baseType == BASE_TYPE_INSTANCE || baseType == BASE_TYPE_NODE
                || baseType == BASE_TYPE_SHAPE_NODE;
    }

    /**
     * Builds the logical scene graph payload: every element, a signifier, then the property table.
     */
    private static byte[] buildLsgPayload(List<Plan> plans, Keys keys, ByteOrder order) {
        LsgSegmentSynthesizer.Out out = new LsgSegmentSynthesizer.Out(1 << 16, order);
        for (Plan plan : plans) {
            writeElement(out, plan, keys);
        }
        writeEndOfElements(out);
        writeEndOfElements(out);
        writePropertyTable(out, plans, keys);
        return out.toByteArray();
    }

    /** The 16-byte identifier, length-prefixed, that closes a list of elements. */
    private static void writeEndOfElements(LsgSegmentSynthesizer.Out out) {
        out.i32(END_OF_ELEMENTS);
        for (int i = 0; i < END_OF_ELEMENTS; i++) {
            out.u8(0xFF);
        }
    }

    private static void writeElement(LsgSegmentSynthesizer.Out out, Plan plan, Keys keys) {
        int elementStart = out.position();
        NodeElementType type = plan.elementType == null ? NodeElementType.GROUP_NODE_ELEMENT : plan.elementType;
        out.i32(0);
        out.guid(type.guid());
        out.u8(baseTypeOf(type));
        out.i32(plan.objectId);
        switch (type) {
            case STRING_PROPERTY_ATOM_ELEMENT -> writeStringAtom(out, plan);
            case LATE_LOADED_PROPERTY_ATOM_ELEMENT -> writeLateLoadAtom(out, plan);
            case GEOMETRIC_TRANSFORM_ATTRIBUTE_ELEMENT -> writeTransformElement(out, plan);
            case TRI_STRIP_SET_SHAPE_NODE_ELEMENT -> writeShapeNode(out, plan);
            case PARTITION_NODE -> {
                writeBaseNodeData(out, plan);
                writeGroupData(out, plan);
                writePartitionTail(out, plan);
            }
            case PART_NODE_ELEMENT -> {
                writeBaseNodeData(out, plan);
                writeGroupData(out, plan);
                out.version(VERSION_WIDTH, ELEMENT_VERSION);
                out.version(VERSION_WIDTH, ELEMENT_VERSION);
                out.i32(0);
            }
            case META_DATA_NODE_ELEMENT -> {
                writeBaseNodeData(out, plan);
                writeGroupData(out, plan);
                out.version(VERSION_WIDTH, ELEMENT_VERSION);
            }
            case INSTANCE_NODE_ELEMENT -> {
                writeBaseNodeData(out, plan);
                out.version(VERSION_WIDTH, ELEMENT_VERSION);
                // linkInstances guarantees an instance element names exactly one node; a child id
                // of -1 is something a reader cannot resolve.
                out.i32(plan.childIds.get(0));
            }
            case RANGE_LOD_NODE_ELEMENT -> {
                writeBaseNodeData(out, plan);
                writeGroupData(out, plan);
                writeRangeLodTail(out, plan);
            }
            default -> {
                writeBaseNodeData(out, plan);
                writeGroupData(out, plan);
            }
        }
        out.patchI32(elementStart, out.position() - elementStart - LENGTH_FIELD);
    }

    private static int baseTypeOf(NodeElementType type) {
        return switch (type) {
            case INSTANCE_NODE_ELEMENT -> BASE_TYPE_INSTANCE;
            case TRI_STRIP_SET_SHAPE_NODE_ELEMENT -> BASE_TYPE_SHAPE_NODE;
            case GEOMETRIC_TRANSFORM_ATTRIBUTE_ELEMENT -> BASE_TYPE_ATTRIBUTE;
            case STRING_PROPERTY_ATOM_ELEMENT, INTEGER_PROPERTY_ATOM_ELEMENT,
                    FLOATING_POINT_PROPERTY_ATOM_ELEMENT, DATE_PROPERTY_ATOM_ELEMENT -> BASE_TYPE_ATOM;
            case LATE_LOADED_PROPERTY_ATOM_ELEMENT -> BASE_TYPE_LATE_LOAD;
            default -> BASE_TYPE_NODE;
        };
    }

    /** Version, node flags and the ids of the attributes hanging off the node. */
    private static void writeBaseNodeData(LsgSegmentSynthesizer.Out out, Plan plan) {
        out.version(VERSION_WIDTH, ELEMENT_VERSION);
        out.i32(plan.edit != null && plan.edit.hide() ? IGNORE_FLAG : 0);
        out.i32(plan.attributeIds.size());
        for (int attributeId : plan.attributeIds) {
            out.i32(attributeId);
        }
    }

    /** Version and the object ids of the children, in the order they should be read back. */
    private static void writeGroupData(LsgSegmentSynthesizer.Out out, Plan plan) {
        out.version(VERSION_WIDTH, ELEMENT_VERSION);
        out.i32(plan.childIds.size());
        for (int childId : plan.childIds) {
            out.i32(childId);
        }
    }

    /**
     * The extra fields a partition node carries: its flags, a name, a box, an area and the counts
     * of everything below it. A 10.x file sets no flags, so the untransformed box is not written.
     */
    private static void writePartitionTail(LsgSegmentSynthesizer.Out out, Plan plan) {
        out.version(VERSION_WIDTH, ELEMENT_VERSION);
        out.i32(0);
        String name = plan.name == null ? "" : plan.name;
        out.i32(name.length());
        for (int i = 0; i < name.length(); i++) {
            out.u16(name.charAt(i));
        }
        writeBox(out, plan.box);
        out.f32(0f);
        for (int i = 0; i < 6; i++) {
            out.i32(0);
        }
    }

    /** The range limits of each tier, then the centre the format asks for after them. */
    private static void writeRangeLodTail(LsgSegmentSynthesizer.Out out, Plan plan) {
        out.version(VERSION_WIDTH, ELEMENT_VERSION);
        out.version(VERSION_WIDTH, ELEMENT_VERSION);
        List<LodSelector.LodSpan.LodTier> tiers = plan.lodSpan == null ? List.of() : plan.lodSpan.tiers();
        List<Float> limits = new ArrayList<>();
        for (LodSelector.LodSpan.LodTier tier : tiers) {
            if (tier.hasRangeLimit()) {
                limits.add(tier.rangeLimit());
            }
        }
        out.i32(limits.size());
        for (float limit : limits) {
            out.f32(limit);
        }
        out.f32(plan.box.isValid() ? plan.box.centerX() : 0f);
        out.f32(plan.box.isValid() ? plan.box.centerY() : 0f);
        out.f32(plan.box.isValid() ? plan.box.centerZ() : 0f);
    }

    /**
     * A shape node: its box, the counts of what it holds, and the vertex record that says its
     * normals are bound to its vertices. The shape itself lives in a segment reached through the
     * node's late-load property.
     */
    private static void writeShapeNode(LsgSegmentSynthesizer.Out out, Plan plan) {
        writeBaseNodeData(out, plan);
        out.version(VERSION_WIDTH, ELEMENT_VERSION);
        writeBox(out, plan.box);
        out.f32(0f);
        out.i32(plan.vertexCount);
        out.i32(plan.vertexCount);
        out.i32(0);
        out.i32(0);
        out.i32(plan.triangleCount);
        out.i32(plan.triangleCount);
        out.i32(0);
        out.f32(0f);
        out.u8(1);
        out.i32((int) VERTEX_BINDINGS);
        out.i32((int) (VERTEX_BINDINGS >>> 32));
    }

    private static void writeBox(LsgSegmentSynthesizer.Out out, BoundingBox box) {
        if (box == null || !box.isValid()) {
            for (int i = 0; i < 6; i++) {
                out.f32(0f);
            }
            return;
        }
        out.f32(box.minX());
        out.f32(box.minY());
        out.f32(box.minZ());
        out.f32(box.maxX());
        out.f32(box.maxY());
        out.f32(box.maxZ());
    }

    /** Base property atom data, the element's own version, then the string. */
    private static void writeStringAtom(LsgSegmentSynthesizer.Out out, Plan plan) {
        String value = plan.propertyName == null ? (plan.name == null ? "" : plan.name) : plan.propertyName;
        writeAtomText(out, value);
    }

    /** The body of a string property atom: base atom data, own version, then the UTF-16 text. */
    private static void writeAtomText(LsgSegmentSynthesizer.Out out, String value) {
        out.version(VERSION_WIDTH, ELEMENT_VERSION);
        out.i32(ATOM_STATE_FLAGS);
        out.version(VERSION_WIDTH, ELEMENT_VERSION);
        out.i32(value.length());
        for (int i = 0; i < value.length(); i++) {
            out.u16(value.charAt(i));
        }
    }

    /** Base property atom data, the element's own version, then the segment it names. */
    private static void writeLateLoadAtom(LsgSegmentSynthesizer.Out out, Plan plan) {
        out.version(VERSION_WIDTH, ELEMENT_VERSION);
        out.i32(ATOM_STATE_FLAGS);
        out.version(VERSION_WIDTH, ELEMENT_VERSION);
        out.guid(plan.segmentGuid);
        out.i32(plan.segmentTypeId);
        out.i32(SHAPE_ELEMENT_OBJECT_ID_PLACEHOLDER);
    }

    /**
     * A transform attribute written from scratch: base attribute version 1 with empty state, the
     * inhibit and final words a 10.x file expects, then all sixteen matrix slots. Declaring base
     * version 1 matters - version 2 would make the reader look for a palette index behind the slots.
     */
    private static void writeTransformElement(LsgSegmentSynthesizer.Out out, Plan plan) {
        Matrix4x4f transform = plan.edit == null ? null : plan.edit.localTransform();
        if (transform == null) {
            transform = Matrix4x4f.IDENTITY;
        }
        out.version(VERSION_WIDTH, BASE_ATTRIBUTE_VERSION);
        out.u8(0);
        out.i32(0);
        out.i32(0);
        out.version(VERSION_WIDTH, BASE_ATTRIBUTE_VERSION);
        out.u16(FULL_MATRIX_MASK);
        for (float value : transform.storage()) {
            out.f64(value);
        }
    }

    /**
     * One row per element that has properties. A row is the element's object id, then its
     * (key, value) pairs, ended by a zero key. The reader keys rows by object id, so an element
     * must not get a second row.
     *
     * <p>A row belongs to a node or an attribute, never to a property atom: the format describes the
     * row's first word as the object id of the node or attribute the properties belong to, and the
     * atoms named by its values are properties of that element rather than elements with properties
     * of their own.</p>
     */
    private static void writePropertyTable(LsgSegmentSynthesizer.Out out, List<Plan> plans, Keys keys) {
        List<Plan> rows = new ArrayList<>();
        for (Plan plan : plans) {
            if (plan.nameValueId < 0 && plan.lateLoadId < 0) {
                continue;
            }
            int baseType = baseTypeOf(plan.elementType == null
                    ? NodeElementType.GROUP_NODE_ELEMENT : plan.elementType);
            if (baseType == BASE_TYPE_ATOM || baseType == BASE_TYPE_LATE_LOAD) {
                continue;
            }
            rows.add(plan);
        }
        out.u16(1);
        out.i32(rows.size());
        for (Plan plan : rows) {
            out.i32(plan.objectId);
            if (plan.nameValueId >= 0) {
                out.i32(keys.nameAtomId());
                out.i32(plan.nameValueId);
            }
            if (plan.lateLoadId >= 0) {
                out.i32(keys.shapeAtomId());
                out.i32(plan.lateLoadId);
            }
            out.i32(0);
        }
    }

    /** Wraps a payload in the compression envelope the reader expects. */
    private static byte[] compress(byte[] payload, String guid, ByteOrder order) {
        return compress(payload, guid, DataSegmentType.LOGICAL_SCENE_GRAPH.getTypeId(), order);
    }

    /** Wraps a payload in the compression envelope the reader expects. */
    private static byte[] compress(byte[] payload, String guid, int segmentTypeId, ByteOrder order) {
        byte[] packed = SegmentCompression.deflate(payload);
        ByteBuffer segment = ByteBuffer.allocate(COMPRESSION_ENVELOPE + packed.length).order(order);
        JtWriter.writeGuid(segment.array(), 0, guid, order);
        segment.putInt(16, segmentTypeId);
        segment.putInt(20, COMPRESSION_ENVELOPE + packed.length);
        segment.putInt(24, COMPRESSION_FLAG);
        segment.putInt(28, packed.length + 1);
        segment.put(32, (byte) COMPRESSION_ALGORITHM);
        segment.position(COMPRESSION_ENVELOPE);
        segment.put(packed);
        return segment.array();
    }

    /**
     * The info segment: text strings about the system that authored the file.
     *
     * <p>The format added this segment type in JT 10.5, the version this writer declares. Its
     * content is deliberately outside the file's object-id namespace - the specification says it
     * must neither refer to nor be referred to by the content proper - so it can be emitted without
     * touching any of the identifiers the scene graph uses.</p>
     *
     * <p>Emitting it is also what keeps the table of contents valid. A file whose only segment is
     * the scene graph is rejected by the reference reader, and a scene with no meshes at all would
     * otherwise produce exactly that.</p>
     */
    private static byte[] writeInfoSegment(String identity, ByteOrder order) {
        LsgSegmentSynthesizer.Out out = new LsgSegmentSynthesizer.Out(1024, order);
        String[][] properties = {
                {ORIGINATOR_PROPERTY, ORIGINATOR_VALUE},
                {FORMAT_PROPERTY, FORMAT_VALUE},
        };
        int objectId = 0;
        for (String[] property : properties) {
            for (String text : property) {
                int elementStart = out.position();
                out.i32(0);
                out.guid(NodeElementType.STRING_PROPERTY_ATOM_ELEMENT.guid());
                out.u8(BASE_TYPE_ATOM);
                out.i32(objectId++);
                writeAtomText(out, text);
                out.patchI32(elementStart, out.position() - elementStart - LENGTH_FIELD);
            }
        }
        writeEndOfElements(out);
        out.u16(1);
        out.i32(0);
        return compress(out.toByteArray(), JtGuid.deterministic(identity, SALT_INFO),
                DataSegmentType.INFO_SEGMENT.getTypeId(), order);
    }

    /**
     * Lays the file out: header, table of contents, then the segments back to back. The offsets in
     * the table are only known once the sizes are, so the segments are built first.
     *
     * <p>The GUID in the header is not a identity for the file: the format names it the logical
     * scene graph segment GUID, and a reader uses it with the table of contents to find the scene
     * graph without scanning every segment. It has to be the scene graph segment's GUID verbatim;
     * any other value, even one that is present in the table, leaves a reader unable to locate the
     * root segment.</p>
     */
    private static byte[] assembleFile(byte[] lsg, String lsgGuid, List<byte[]> extras, ByteOrder order) {
        List<byte[]> segments = new ArrayList<>();
        segments.add(lsg);
        segments.addAll(extras);

        byte[] header = new byte[TOC_OFFSET];
        byte[] banner = VERSION_BANNER.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(banner, 0, header, 0, banner.length);
        header[80] = 0;
        ByteBuffer head = ByteBuffer.wrap(header).order(order);
        head.putInt(81, 0);
        head.putLong(TOC_OFFSET_FIELD, TOC_OFFSET);
        JtWriter.writeGuid(header, GUID_OFFSET, lsgGuid, order);

        // The table of contents begins immediately after the header; its first word is the row
        // count, which is the field the reader reads at the offset named in the header.
        long tocOffset = TOC_OFFSET;
        ByteBuffer toc = ByteBuffer.allocate(4 + segments.size() * TOC_ROW).order(order);
        toc.putInt(0, segments.size());
        long offset = tocOffset + 4 + (long) segments.size() * TOC_ROW;
        for (int i = 0; i < segments.size(); i++) {
            byte[] segment = segments.get(i);
            int row = 4 + i * TOC_ROW;
            JtWriter.writeGuid(toc.array(), row, guidOf(segment), order);
            toc.putLong(row + 16, offset);
            toc.putInt(row + 24, segment.length);
            toc.putInt(row + 28, typeIdOf(segment) << 24);
            offset += segment.length;
        }

        byte[] file = new byte[(int) (tocOffset + toc.capacity() + count(segments))];
        int at = 0;
        System.arraycopy(header, 0, file, at, header.length);
        at += header.length;
        System.arraycopy(toc.array(), 0, file, at, toc.capacity());
        at += toc.capacity();
        for (byte[] segment : segments) {
            System.arraycopy(segment, 0, file, at, segment.length);
            at += segment.length;
        }
        return file;
    }

    private static long count(List<byte[]> segments) {
        long total = 0;
        for (byte[] segment : segments) {
            total += segment.length;
        }
        return total;
    }

    private static String guidOf(byte[] segment) {
        return ReadFromBufferUtils.getGUID(ByteBuffer.wrap(segment).order(ByteOrder.LITTLE_ENDIAN), 0);
    }

    private static int typeIdOf(byte[] segment) {
        return ByteBuffer.wrap(segment).order(ByteOrder.LITTLE_ENDIAN).getInt(16);
    }

    private static String describe(Plan plan) {
        if (plan.handle == null) {
            return "node";
        }
        String name = plan.handle.name();
        return name == null || name.isEmpty() ? "node " + plan.handle.objectId() : name;
    }

    private static String identityOf(JtSnapshot snapshot) {
        Path path = snapshot.path();
        return (path == null ? "scene" : path.toString()) + "|scene";
    }

    private static String segmentIdentity(Plan plan) {
        NodeHandle handle = plan.handle;
        String name = handle.name();
        return (name == null || name.isEmpty() ? "node:" + handle.objectId() : name)
                + "@" + plan.lodTier
                + "|" + plan.vertexCount + "/" + plan.triangleCount;
    }
}
