package io.github.tomusin.voyager.core.plmxml;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.UnaryOperator;

import org.tinylog.Logger;

import io.github.tomusin.voyager.core.Diagnostic;
import io.github.tomusin.voyager.core.Matrix4x4f;

/**
 * A structure file, read without losing anything.
 *
 * <p>A document is the root element plus the notes that stood out while reading.
 * There is no separate type landscape for the known elements: {@link PlmxmlElement}
 * is the storage, and everything known is read out of it ({@link #instances()},
 * {@link #placements()}, {@link #viewState(PlmxmlElement)}). An element Voyager
 * does not know therefore stays in the tree and is there again when the file is
 * written back.
 *
 * @param root        the root element, as the file holds it
 * @param diagnostics what stood out while reading; notes are hints, not a
 *                    rejection of the file
 */
public record PlmxmlDocument(PlmxmlElement root, List<Diagnostic> diagnostics) {

    public PlmxmlDocument {
        diagnostics = List.copyOf(diagnostics);
    }

    /**
     * Reads a structure file. A document type and external entities are refused; a
     * file that needs either is not a structure file.
     *
     * @throws PlmxmlParseException when the file has no root element or is not
     *                              well-formed
     */
    public static PlmxmlDocument open(Path file) throws IOException {
        List<Diagnostic> found = new ArrayList<>();
        PlmxmlElement root = PlmxmlReader.read(file);
        if (!"PLMXML".equals(root.localName())) {
            found.add(Diagnostic.warning("plmxml.unexpectedRoot",
                    "The root is \"" + root.name() + "\" and not \"PLMXML\"."));
        }
        return new PlmxmlDocument(root, found);
    }

    /** Writes the file back exactly as the model holds it. */
    public void save(Path file) throws IOException {
        PlmxmlWriter.write(file, root);
    }

    /**
     * Reads a file, changes it with {@code edit} and writes it back.
     *
     * <p>The path is deliberately a single call: someone who opens, changes and
     * saves should not accidentally write back a half-read file.
     */
    public static void rewrite(Path file, UnaryOperator<PlmxmlElement> edit) throws IOException {
        open(file).withRoot(edit).save(file);
    }

    /** The same document with a different root; the notes stay. */
    public PlmxmlDocument withRoot(UnaryOperator<PlmxmlElement> edit) {
        return new PlmxmlDocument(edit.apply(root), diagnostics);
    }

    // ------------------------------------------------------------- structure

    /**
     * Every instance in file order, that is every place where a part occurs inside
     * another part.
     */
    public List<PlmxmlElement> instances() {
        List<PlmxmlElement> found = new ArrayList<>();
        collect(root, INSTANCE_NAMES, found);
        return found;
    }

    /**
     * The names that are an instance. Both mean the same thing: a place where a part
     * occurs inside another. Which one is written depends on the file's author, so
     * Voyager recognises both.
     */
    private static final List<String> INSTANCE_NAMES = List.of("ProductInstance", "Instance");

    /** Every grouping of parts, in file order. */
    public List<PlmxmlElement> parts() {
        List<PlmxmlElement> found = new ArrayList<>();
        collect(root, PART_NAMES, found);
        return found;
    }

    /**
     * The names that are a grouping of parts in these files. {@code ProductDef} is not
     * one of them: it describes the part itself, not the composition, and its children
     * hang off the view.
     */
    private static final List<String> PART_NAMES = List.of("Part", "ProductRevisionView");

    private static void collect(PlmxmlElement element, String localName, List<PlmxmlElement> into) {
        collect(element, List.of(localName), into);
    }

    private static void collect(PlmxmlElement element, List<String> localNames, List<PlmxmlElement> into) {
        for (PlmxmlElement child : element.children()) {
            if (localNames.contains(child.localName())) {
                into.add(child);
            }
            collect(child, localNames, into);
        }
    }

    // ------------------------------------------------------------ placement

    /**
     * The placement of every instance, in file order.
     *
     * <p>The file usually states an instance's position globally: the matrix is in
     * the file's world reference. Voyager hangs a part off its parent, so that moving
     * the parent takes every child along. The conversion happens here and only here:
     * {@code local = parent_global⁻¹ × instance_global}.
     *
     * <p>The tree is not stored in the file as nesting but through references: an
     * instance points at a part with {@code partRef}, and the part lists its children
     * in {@code instanceRefs}. Both are joined into a tree here. An instance that lists
     * no part is a root; it is not dropped just because the file is incomplete.
     *
     * <p>A {@code childTransform} beside a global matrix is skipped rather than
     * counted in: two statements that contradict each other must not produce a third,
     * averaged position. The file decides which statement counts, and the global one
     * is the binding one.
     *
     * <p>A file may also state the placement in a {@code Transform} child of
     * the instance, with no matrix attribute at all; some writers keep their own
     * files that way. Such an element is meant relative to the parent, because
     * the file names no world placement anywhere. Numbers in the file's own
     * spelling, that is column-wise with the translation at the end.
     */
    public List<PlmxmlPlacement> placements() {
        List<PlmxmlElement> all = instances();
        Map<String, PlmxmlElement> byId = new LinkedHashMap<>();
        for (PlmxmlElement instance : all) {
            String id = instance.attribute("id").orElse("");
            if (byId.putIfAbsent(id, instance) != null) {
                Logger.warn("The id \"{}\" appears in the file more than once.", id);
            }
        }

        Map<String, List<String>> childIds = new LinkedHashMap<>();
        Set<String> referenced = new LinkedHashSet<>();
        for (PlmxmlElement part : parts()) {
            List<String> children = ids(part.attribute("instanceRefs").orElse(""));
            if (!children.isEmpty()) {
                childIds.put(part.attribute("id").orElse(""), children);
                referenced.addAll(children);
            }
        }

        List<PlmxmlPlacement> placements = new ArrayList<>(all.size());
        Set<String> visited = new LinkedHashSet<>();
        for (String rootId : rootIds(referenced)) {
            walk(rootId, byId, childIds, partsById(), null, Matrix4x4f.IDENTITY, visited, placements);
        }
        return placements;
    }

    /** The roots: first the ones the instance graph names, then every remaining one. */
    private List<String> rootIds(Set<String> referenced) {
        List<String> roots = new ArrayList<>();
        List<PlmxmlElement> graphs = new ArrayList<>();
        collect(root, "InstanceGraph", graphs);
        for (PlmxmlElement graph : graphs) {
            for (String id : ids(graph.attribute("rootRefs").orElse(""))) {
                if (!roots.contains(id)) {
                    roots.add(id);
                }
            }
        }
        for (PlmxmlElement instance : instances()) {
            String id = instance.attribute("id").orElse("");
            if (!referenced.contains(id) && !roots.contains(id)) {
                roots.add(id);
            }
        }
        return roots;
    }

    private Map<String, PlmxmlElement> partsById() {
        Map<String, PlmxmlElement> byId = new LinkedHashMap<>();
        for (PlmxmlElement part : parts()) {
            byId.putIfAbsent(part.attribute("id").orElse(""), part);
        }
        return byId;
    }

    private void walk(String instanceId, Map<String, PlmxmlElement> byId,
            Map<String, List<String>> childIds, Map<String, PlmxmlElement> parts,
            String parentId, Matrix4x4f parentGlobal, Set<String> visited,
            List<PlmxmlPlacement> into) {
        PlmxmlElement instance = byId.get(instanceId);
        if (instance == null) {
            Logger.warn("The file refers to instance \"{}\", which does not exist.", instanceId);
            return;
        }
        if (!visited.add(instanceId)) {
            Logger.warn("The instance \"{}\" hangs in the tree more than once; it is counted once.",
                    instanceId);
            return;
        }
        Matrix4x4f global = readMatrix(instance, "partGlobalMatrix", instanceId);
        if (global == null) {
            Matrix4x4f child = readMatrix(instance, "childTransform", instanceId);
            if (child == null) {
                child = childTransformOf(instance, instanceId);
            }
            global = child == null ? parentGlobal : parentGlobal.multiply(child);
        }
        String problem = null;
        Matrix4x4f local = global;
        try {
            local = parentGlobal.inverted().multiply(global);
        } catch (IllegalArgumentException e) {
            // A degenerate parent matrix allows no conversion. The global matrix is
            // kept; it is simply not used.
            problem = e.getMessage();
        }
        into.add(new PlmxmlPlacement(instance, parentId, instanceId, global, local, problem));

        PlmxmlElement part = parts.get(instance.attribute("partRef").orElse(""));
        if (part == null) {
            return;
        }
        for (String childId : childIds.getOrDefault(part.attribute("id").orElse(""), List.of())) {
            walk(childId, byId, childIds, parts, instanceId, global, visited, into);
        }
    }

    /** A whitespace-separated list of ids, the way the file writes it. */
    private static List<String> ids(String text) {
        if (text == null || text.isBlank()) {
            return List.of();
        }
        List<String> found = new ArrayList<>();
        for (String token : text.trim().split("\\s+")) {
            if (!token.isEmpty()) {
                found.add(token);
            }
        }
        return found;
    }

    private Matrix4x4f readMatrix(PlmxmlElement element, String attribute, String instanceId) {
        Optional<String> text = element.attribute(attribute);
        if (text.isEmpty() || text.get().isBlank()) {
            return null;
        }
        try {
            return PlmxmlTransforms.matrix(text.get());
        } catch (PlmxmlParseException e) {
            Logger.warn("Instance \"{}\": the matrix in \"{}\" is unusable: {}",
                    instanceId, attribute, e.getMessage());
            return null;
        }
    }

    /**
     * The placement from a {@code Transform} child of the instance, or null when the instance
     * has no such element. An element with unusable numbers is reported and treated as no
     * element at all: the instance then sits at its parent, which is what the file would have
     * done without the statement, rather than at an invented place.
     */
    private Matrix4x4f childTransformOf(PlmxmlElement instance, String instanceId) {
        Matrix4x4f found = null;
        for (PlmxmlElement child : instance.childrenNamed("Transform")) {
            if (child.text().isBlank()) {
                continue;
            }
            if (found != null) {
                Logger.warn("Instance \"{}\": more than one Transform element; the first counts.",
                        instanceId);
                return found;
            }
            try {
                found = PlmxmlTransforms.matrix(child.text());
            } catch (PlmxmlParseException e) {
                Logger.warn("Instance \"{}\": the numbers in the Transform element are unusable: {}",
                        instanceId, e.getMessage());
            }
        }
        return found;
    }

    // --------------------------------------------------------- view state

    /** The state Voyager has stored in this element. */
    public PlmxmlViewState viewState(PlmxmlElement element) {
        return PlmxmlViewState.read(element);
    }

    /** The same element with the state of {@code state}; foreign values stay put. */
    public PlmxmlElement withViewState(PlmxmlElement element, PlmxmlViewState state) {
        return state.applyTo(element);
    }

    /**
     * The {@code Transform} elements of the tree, that is the placement a geometry
     * carries instead of an instance. An element with unusable numbers is skipped and
     * reported.
     */
    public List<Matrix4x4f> transforms() {
        List<Matrix4x4f> found = new ArrayList<>();
        List<PlmxmlElement> elements = new ArrayList<>();
        collect(root, "Transform", elements);
        for (PlmxmlElement element : elements) {
            try {
                found.add(PlmxmlTransforms.matrix(element.text()));
            } catch (PlmxmlParseException e) {
                Logger.warn("A Transform element holds no usable numbers: {}",
                        e.getMessage());
            }
        }
        return found;
    }
}
