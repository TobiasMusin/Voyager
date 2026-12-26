package io.github.tomusin.voyager.core;

import io.github.tomusin.voyager.core.codec.BaseNodeDataRecord;
import io.github.tomusin.voyager.core.geometry.GeometryCodec;
import io.github.tomusin.voyager.core.geometry.GeometryRef;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.plmxml.PlmxmlDocument;
import io.github.tomusin.voyager.core.plmxml.PlmxmlElement;
import io.github.tomusin.voyager.core.plmxml.PlmxmlParseException;
import io.github.tomusin.voyager.core.plmxml.PlmxmlPlacement;
import io.github.tomusin.voyager.fileRecords.FileHeaderRecord;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Opens a {@code .plmxml} structure file as a {@link JtSnapshot}, the same scene the JT reader
 * produces. This is the third door into the hub: a structure file names the parts and says where
 * they sit, while the tessellation of each part lives in a JT file it points at. Both are read here
 * and the result is one snapshot, so everything downstream — the viewer, {@link
 * io.github.tomusin.voyager.core.hub.SceneSession}, {@link
 * io.github.tomusin.voyager.core.export.GltfExporter} — sees an ordinary scene graph.
 *
 * <p>The structure document is an intermediate: {@link PlmxmlDocument} resolves the instance tree
 * and the matrices, this class walks that tree, grafts the geometry of each referenced JT file onto
 * it, and closes everything it opened. Nothing from {@code core.plmxml} survives the call.
 *
 * <p>A part used in several places is stored once. The structure file repeats a part by naming it
 * from more than one instance, which is exactly what {@link SnapshotBuilder#setInstanceTarget}
 * records: one definition subtree, one lightweight pointer per extra placement. The tessellation is
 * therefore held once however often the part is used.
 *
 * <p>What is deliberately <em>not</em> carried over: alternative hierarchies, view state, and
 * representations whose {@code location} is absent because the file never fetched the geometry. The
 * first is a second view of one tree and the hub stores one tree; the second belongs to the viewer,
 * and {@link io.github.tomusin.voyager.core.plmxml.PlmxmlViewStateBridge} round-trips it on its own;
 * the third is reported as a diagnostic rather than dropped silently.
 *
 * <p>Such a snapshot carries no JT table of contents of its own, so {@link JtSnapshot#rawSegment}
 * refuses it even though the tessellation came from JT files. Writing one as a JT means authoring
 * the file from the scene, which is what {@link JtSceneWriter} does.
 */
public final class PlmxmlFile {

    /** Node type of a structure-file instance that only groups. Chosen so {@link LodSelector} never sees an LOD node. */
    static final String NODE_TYPE = "PLMXML_INSTANCE";
    /**
     * Node type of the definition a repeated instance points at. Public because a writer telling a
     * branch apart from a geometry holder has to ask the same question the reader answered.
     */
    public static final String PART_TYPE = "PLMXML_PART";
    /** Node type of a node holding one tessellation copied out of a JT file. */
    static final String SHAPE_TYPE = "PLMXML_SHAPE";
    /**
     * Attribute naming the JT file a shape's tessellation was copied from. Public because a writer
     * deciding whether geometry can be reused rather than rewritten has to ask the same question the
     * reader answered.
     */
    public static final String SOURCE_ATTRIBUTE = "plmxml.geometrySource";

    private PlmxmlFile() {
    }

    /** Opens a structure file with the default read options. */
    public static JtSnapshot open(Path file) throws IOException {
        return open(file, JtReadOptions.defaults());
    }

    /**
     * Opens a structure file and the JT files it references into the hub.
     *
     * @param file the {@code .plmxml} to read
     * @param options read options handed to every referenced JT file
     * @return a snapshot the caller must close
     * @throws PlmxmlParseException when the document is malformed
     * @throws IOException when the document itself cannot be read
     */
    public static JtSnapshot open(Path file, JtReadOptions options) throws IOException {
        if (file == null) {
            throw new PlmxmlParseException("No structure file given");
        }
        if (!Files.isReadable(file)) {
            throw new PlmxmlParseException("Cannot read " + file);
        }
        JtReadOptions effective = options == null ? JtReadOptions.defaults() : options;
        return toSnapshot(PlmxmlDocument.open(file), file, effective);
    }

    /** True when {@code file} has a structure-file extension, the only thing a caller needs in order to pick a reader. */
    public static boolean isPlmxml(String file) {
        return file.toLowerCase(Locale.ROOT).endsWith(".plmxml");
    }

    /**
     * Fills a snapshot from an already parsed structure document. Package private so the tests can
     * drive it with a hand-built document; {@link #open} is the door callers use.
     */
    static JtSnapshot toSnapshot(PlmxmlDocument document, Path path, JtReadOptions options) {
        SnapshotBuilder builder = new SnapshotBuilder();
        for (Diagnostic diagnostic : document.diagnostics()) {
            builder.addDiagnostic(diagnostic);
        }

        List<PlmxmlPlacement> placements = document.placements();
        Map<String, Integer> idOfInstance = new LinkedHashMap<>();
        for (PlmxmlPlacement placement : placements) {
            idOfInstance.putIfAbsent(placement.instanceId(), idOfInstance.size() + 1);
        }
        Map<String, PlmxmlElement> parts = new LinkedHashMap<>();
        Map<String, String> namesOfParts = new LinkedHashMap<>();
        for (PlmxmlElement part : document.parts()) {
            String partId = part.attribute("id").orElse("");
            parts.putIfAbsent(partId, part);
            String partName = part.attribute("name").orElse("");
            if (!partName.isBlank()) {
                namesOfParts.putIfAbsent(partId, partName);
            }
        }

        // The document already resolved which instance sits inside which, so the instance-to-instance
        // edges are a straight copy of that. They are collected up front because a node's child list
        // is written in one call: an instance carries both the definition of its own part and the
        // instances nested in it.
        Map<String, List<Integer>> nestedInstances = new LinkedHashMap<>();
        for (PlmxmlPlacement placement : placements) {
            String parent = placement.parentId();
            if (parent == null || parent.isEmpty() || !idOfInstance.containsKey(parent)) {
                continue;
            }
            nestedInstances.computeIfAbsent(parent, key -> new ArrayList<>())
                    .add(idOfInstance.get(placement.instanceId()));
        }

        // Object ids are minted in two ranges: instances first, in file order, then every definition
        // and shape after them, so the two ranges can never collide.
        Counter ids = new Counter(idOfInstance.size());
        Map<String, Integer> idOfPart = new LinkedHashMap<>();
        Map<String, List<JtSnapshot>> opened = new LinkedHashMap<>();
        List<String> openOrder = new ArrayList<>();

        for (PlmxmlPlacement placement : placements) {
            PlmxmlElement instance = placement.element();
            int id = idOfInstance.get(placement.instanceId());
            String partRef = instance.attribute("partRef").orElse("");
            String name = instanceName(instance, partRef, namesOfParts, placement.instanceId());
            int index = builder.addNode(id, NodeKind.ASSEMBLY, name, NODE_TYPE, NODE_TYPE,
                    attributesOf(instance), null);
            if (!placement.isUsable()) {
                builder.addDiagnostic(Diagnostic.warning("plmxml.matrix",
                        "Instance " + placement.instanceId() + " (" + name + ") carries a matrix that"
                                + " cannot be resolved against its parent: " + placement.problem()));
            }
            builder.setTransform(index, placement.local());

            List<Integer> childIds = new ArrayList<>();
            PlmxmlElement part = parts.get(partRef);
            if (part != null && partRef.equals(placement.instanceId())) {
                builder.addDiagnostic(Diagnostic.warning("plmxml.cycle",
                        "Instance " + partRef + " names itself as its part; the hub stores a tree, so"
                                + " its geometry was left out"));
                part = null;
            }
            // A part that only groups other instances is not a thing of its own: a view such as
            // ProductRevisionView, or a stub whose real content is reached through an indirection
            // instance. Its instances are already nested below this instance, so a node for the
            // grouping itself would be an empty row between two that are not.
            if (part != null && isGroupingOnly(part)) {
                part = null;
            }
            if (part != null) {
                Integer partId = idOfPart.get(partRef);
                if (partId == null) {
                    partId = ids.next();
                    idOfPart.put(partRef, partId);
                    stagePart(builder, part, partRef, partId, ids, path, options, opened, openOrder);
                    // The first instance to name a part owns it in the tree, which keeps the definition
                    // reachable from the roots and therefore writable.
                    childIds.add(partId);
                } else {
                    // Every later placement points at the definition instead of repeating it. The viewer
                    // hangs the target's subtree under the pointer, using the pointer's own placement,
                    // which is what puts a repeated part where the file says it sits.
                    builder.setInstanceTarget(index, partId);
                }
            }
            childIds.addAll(nestedInstances.getOrDefault(placement.instanceId(), List.of()));

            int[] children = new int[childIds.size()];
            for (int i = 0; i < children.length; i++) {
                children[i] = childIds.get(i);
            }
            builder.linkChildren(index, children);
        }

        List<Integer> roots = new ArrayList<>();
        for (PlmxmlPlacement placement : placements) {
            if (placement.parentId() == null || placement.parentId().isEmpty()) {
                roots.add(idOfInstance.get(placement.instanceId()));
            }
        }
        if (roots.isEmpty() && !placements.isEmpty()) {
            // Nothing claims a root, which happens when every instance is named as someone's child
            // but no InstanceGraph does. The first instance in file order is the best guess
            // available, and discarding a whole tree over it would be worse than picking one.
            roots.add(idOfInstance.get(placements.get(0).instanceId()));
        }
        builder.setRoots(roots.stream().mapToInt(Integer::intValue).toArray());

        JtSnapshot snapshot = builder.build(path, syntheticHeader(), options);
        // The copied buffers live in the snapshot's own arena, so the source files are finished with
        // as soon as the tree is frozen.
        for (String key : openOrder) {
            for (JtSnapshot jt : opened.get(key)) {
                jt.close();
            }
        }
        return snapshot;
    }

    /**
     * True when a referenced definition only groups other instances: it names instances of its own in
     * {@code instanceRefs} and offers no tessellation to draw. A revision view is exactly that, and so
     * is the stub a file uses when it reaches its geometry through an indirection instance. Those
     * instances are already nested below the instance that names the definition, so a node for the
     * grouping itself would be an empty row between two that are not.
     */
    /**
     * The name an instance node carries. A structure file states it outright for the rows a human
     * chose to name; the indirection instances that only reach a part's definition are written
     * without one, and their identifier is a generated {@code <uuid>_I_…} string no tree should show.
     * The definition they point at is always named, so that name is used before falling back to the
     * identifier — which is what puts a real part number in a row that would otherwise show a guid.
     */
    private static String instanceName(PlmxmlElement instance, String partRef,
            Map<String, String> namesOfParts, String instanceId) {
        String stated = instance.attribute("name").orElse("");
        if (!stated.isBlank()) {
            return stated;
        }
        return namesOfParts.getOrDefault(partRef, instanceId);
    }

    private static boolean isGroupingOnly(PlmxmlElement part) {
        if (part.attribute("instanceRefs").orElse("").isBlank()) {
            return false;
        }
        for (PlmxmlElement representation : part.childrenNamed("Representation")) {
            if ("JT".equalsIgnoreCase(representation.attribute("format").orElse(""))) {
                return false;
            }
        }
        return true;
    }

    /**
     * Stages one part definition: a group node carrying the part's own metadata, with a shape node
     * per tessellation the part's {@code JT} representations name. The JT files stay open until the
     * snapshot is built, because the copied buffers are allocated from the builder's arena.
     */
    private static void stagePart(SnapshotBuilder builder, PlmxmlElement part, String partRef,
            int partId, Counter ids, Path base, JtReadOptions options,
            Map<String, List<JtSnapshot>> opened, List<String> openOrder) {
        Attributes partAttributes = attributesOf(part);
        int partIndex = builder.addNode(partId, NodeKind.PART, part.attribute("name").orElse(partRef),
                PART_TYPE, PART_TYPE, partAttributes, null);

        List<Integer> shapes = new ArrayList<>();
        for (PlmxmlElement representation : part.childrenNamed("Representation")) {
            if (!"JT".equalsIgnoreCase(representation.attribute("format").orElse(""))) {
                continue;
            }
            Attributes representationAttributes = Attributes.merged(partAttributes,
                    attributesOf(representation));
            for (PlmxmlElement compound : representation.childrenNamed("CompoundRep")) {
                String location = compound.attribute("location").orElse("");
                if (location.isEmpty()) {
                    builder.addDiagnostic(Diagnostic.warning("plmxml.geometry.missing",
                            "The representation " + compound.attribute("id").orElse("(ohne Kennung)")
                                    + " of part " + partRef + " names no geometry file"));
                    continue;
                }
                Path jtFile = resolve(base, location);
                Attributes shapeAttributes = Attributes.merged(representationAttributes,
                        attributesOf(compound));
                String shapeName = compound.attribute("name").orElse("");
                for (JtSnapshot jt : openGeometry(opened, openOrder, jtFile, options, builder)) {
                    graft(builder, jt, jtFile, ids, shapes, shapeAttributes, shapeName);
                }
            }
        }

        int[] children = new int[shapes.size()];
        for (int i = 0; i < children.length; i++) {
            children[i] = shapes.get(i);
        }
        builder.linkChildren(partIndex, children);
    }

    /**
     * Copies every usable tessellation of one JT file in as a shape of the part being staged.
     *
     * <p>Only the finest tier is taken. A JT file can store several tessellations of one shape, but
     * the hub keeps a level-of-detail choice only for the {@code RangeLOD} element that offers it;
     * flattening every tier into siblings would draw the same shape several times in the same place.
     *
     * @param compoundName the {@code name} the structure file gave the {@code CompoundRep} the
     *         geometry was asked for, used for a shape whose JT node carries no name of its own
     */
    private static void graft(SnapshotBuilder builder, JtSnapshot jt, Path jtFile, Counter ids,
            List<Integer> shapes, Attributes shapeAttributes, String compoundName) {
        Map<NodeHandle, List<NodeHandle>> instances = new LinkedHashMap<>();
        for (NodeHandle node : jt.nodes()) {
            NodeHandle target = node.instanceTarget();
            if (target != null) {
                instances.computeIfAbsent(target, ignored -> new ArrayList<>()).add(node);
            }
        }
        for (NodeHandle node : jt.nodes()) {
            if (!node.hasGeometry() || node.mesh() == null) {
                continue;
            }
            int tier = node.lodTier();
            if (tier != GeometryRef.TIER_NONE && tier != 0) {
                continue;
            }
            GeometryRef ref = copyGeometry(node.mesh(), builder.arena, node.geometry().guid(), builder);
            if (ref == null) {
                continue;
            }
            int id = ids.next();
            Attributes attributes = Attributes.merged(shapeAttributes, node.attributes(), JtLayers.inheritedBy(node, instances),
                    Attributes.of(Map.of(SOURCE_ATTRIBUTE, jtFile.toString())));
            int index = builder.addNode(id, NodeKind.SHAPE, shapeName(node.name(), compoundName),
                    SHAPE_TYPE, SHAPE_TYPE, attributes, ref);
            BoundingBox box = node.bounds();
            if (box.isValid()) {
                builder.setBounds(index, new float[] {box.minX(), box.minY(), box.minZ(),
                        box.maxX(), box.maxY(), box.maxZ()});
            }
            if (!node.visible()) {
                builder.setNodeFlags(index, BaseNodeDataRecord.IGNORE_FLAG);
            }
            NodeMaterial colour = node.material();
            if (colour != null && !colour.equals(NodeMaterial.DEFAULT)) {
                builder.setMaterial(index, colour);
            }
            // The reflection factors come along whatever colour survived, because a shape re-staged
            // under the part loses its own element: without this the part's shapes would be painted
            // in the authored colour but shaded by the renderer's guess.
            builder.setShading(index, node.shading());
            shapes.add(id);
        }
    }

    /**
     * The name a shape node carries. A JT file often stores its tessellation under a node with no
     * name at all, which leaves a blank row in a tree and a {@code PLMXML_SHAPE [37]} label; the
     * structure file does name the {@code CompoundRep} the geometry was asked for, so that name is
     * used when the JT node has none.
     */
    private static String shapeName(String jtNodeName, String compoundName) {
        if (jtNodeName != null && !jtNodeName.isBlank()) {
            return jtNodeName;
        }
        return compoundName.isBlank() ? null : compoundName;
    }

    /**
     * Opens one referenced JT file, once per path. A file that cannot be read is a diagnostic rather
     * than a failure: a structure file routinely points at geometry that was never fetched, and the
     * tree above it is still worth showing.
     */
    private static List<JtSnapshot> openGeometry(Map<String, List<JtSnapshot>> opened,
            List<String> openOrder, Path file, JtReadOptions options, SnapshotBuilder builder) {
        String key = file.toString().toLowerCase(Locale.ROOT);
        List<JtSnapshot> found = opened.get(key);
        if (found != null) {
            return found;
        }
        List<JtSnapshot> snapshots = new ArrayList<>();
        try {
            snapshots.add(JtFile.open(file, options));
        } catch (JtParseException | IOException unreadable) {
            builder.addDiagnostic(Diagnostic.warning("plmxml.jt.unreadable",
                    "The geometry file " + file + " named by the structure file cannot be read: "
                            + unreadable.getMessage()));
        }
        opened.put(key, snapshots);
        openOrder.add(key);
        return snapshots;
    }

    /**
     * Copies one mesh into the snapshot's arena. The arena a JT file allocated its buffers from is
     * closed as soon as the tree is staged, so the bytes have to be resident here.
     */
    private static GeometryRef copyGeometry(MeshView mesh, Arena arena, String guid,
            SnapshotBuilder builder) {
        if (!mesh.hasPositions()) {
            builder.addDiagnostic(Diagnostic.warning("plmxml.geometry.unreadable",
                    "A referenced shape stores no positions and was left out"));
            return null;
        }
        MemorySegment positions = planarCopy(mesh.positions(),
                (long) mesh.vertexCount() * mesh.positionComponentCount() * Float.BYTES, arena, builder);
        if (positions == null) {
            return null;
        }
        boolean hasNormals = mesh.hasNormals();
        MemorySegment normals = hasNormals
                ? planarCopy(mesh.normals(), (long) mesh.normalCount() * 3 * Float.BYTES, arena, builder)
                : GeometryCodec.NULL;
        if (normals == null) {
            hasNormals = false;
            normals = GeometryCodec.NULL;
        }
        MeshView copy = new MeshView(mesh.topology(), mesh.vertexCount(), mesh.positionComponentCount(),
                hasNormals ? mesh.normalCount() : 0, positions, normals,
                intCopy(mesh.triangles(), arena), intCopy(mesh.corners(), arena),
                intCopy(mesh.cornerNormals(), arena));
        return GeometryRef.ofEncoded(copy, arena, guid);
    }

    /** Copies one planar float stream, or null when the source is shorter than the count claims. */
    private static MemorySegment planarCopy(MemorySegment source, long bytes, Arena arena,
            SnapshotBuilder builder) {
        if (source == GeometryCodec.NULL || bytes <= 0) {
            return null;
        }
        if (source.byteSize() < bytes) {
            builder.addDiagnostic(Diagnostic.warning("plmxml.geometry.unreadable",
                    "A referenced shape declares more coordinates than its stream holds and was left"
                            + " out"));
            return null;
        }
        MemorySegment target = arena.allocate(bytes);
        MemorySegment.copy(source, 0, target, 0, bytes);
        return target;
    }

    /** Copies one int stream, or {@link GeometryCodec#NULL} when the source holds none. */
    private static MemorySegment intCopy(MemorySegment source, Arena arena) {
        long bytes = source == GeometryCodec.NULL ? 0 : source.byteSize();
        if (bytes <= 0) {
            return GeometryCodec.NULL;
        }
        MemorySegment target = arena.allocate(bytes);
        MemorySegment.copy(source, 0, target, 0, bytes);
        return target;
    }

    /**
     * A structure file stores the path as the machine that wrote it saw it. An absolute path is
     * taken as stated; a relative one resolves against the document's own directory, which is what
     * keeps a moved set of files readable.
     */
    private static Path resolve(Path base, String location) {
        Path given = Path.of(location);
        if (given.isAbsolute()) {
            return given;
        }
        Path directory = base.toAbsolutePath().getParent();
        return directory == null ? given : directory.resolve(given).normalize();
    }

    /**
     * The {@code UserValue} entries of an element, keyed by title. A structure file can state the
     * same title twice; the first statement wins, because a later one is usually a placeholder.
     */
    private static Attributes attributesOf(PlmxmlElement element) {
        List<PlmxmlElement> values = element.userValues();
        if (values.isEmpty()) {
            return Attributes.EMPTY;
        }
        Map<String, String> map = new LinkedHashMap<>();
        for (PlmxmlElement value : values) {
            String title = value.attribute("title").orElse("");
            if (!title.isEmpty()) {
                map.putIfAbsent(title, value.attribute("value").orElse(""));
            }
        }
        return Attributes.of(map);
    }

    /**
     * Header a structure-file snapshot carries. It has no meaning beyond keeping the snapshot's
     * fields non-null: there is no JT table of contents behind it, and {@link JtSceneWriter} authors
     * a real one when a JT file is asked for.
     */
    private static FileHeaderRecord syntheticHeader() {
        return new FileHeaderRecord("Version 0000.0000.0000", ByteOrder.LITTLE_ENDIAN, true, 0, false, 0,
                "00000000-0000-0000-0000-000000000000", 0);
    }

    /** Hands out the next object id in the range after the instances. */
    private static final class Counter {
        private int last;

        Counter(int instances) {
            this.last = instances;
        }

        int next() {
            return ++last;
        }
    }
}
