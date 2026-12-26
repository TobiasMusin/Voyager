package io.github.tomusin.voyager.core.plmxml;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.NodeShading;

/**
 * A material library: the named materials a workspace stores beside its structure, so a part can be
 * shown the way the authoring system showed it.
 *
 * <p>A JT file carries a part's colour inside itself, which is why Voyager has always had an answer
 * for "what colour is this". A PLMXML workspace keeps its materials somewhere else - one file per
 * material, or one file holding several - and gives each one a name a person chose. A viewer that reads
 * only the JT gets the diffuse colour and invents the rest, which is how the same assembly ends up
 * glossier here than it looks in the workspace it came from: the library's ambient floor, specular
 * colour and shininess never arrive.</p>
 *
 * <p>So this reads the whole {@code Material} element: the four colours, the shininess, and the
 * {@code vis:ExtendedMaterial} shading model beside it. Anything the file holds that a material is not
 * - the annotation spans, the reflection monikers - is ignored, because unlike a structure file a
 * library is never written back out.</p>
 *
 * <p>The shininess is the awkward one. A PLMXML file states it as a 0..1 fraction of the specular
 * power, the way OpenGL's fixed pipeline did, and so does a JT file - which is why
 * {@link io.github.tomusin.voyager.segments.LSGDataSegment} runs the JT value through
 * {@link #toExponent(float)} too. Some files state the exponent itself - 15 or 35 - and
 * {@link NodeShading} stores an exponent because that is what a shader wants.
 * {@link #toExponent(float)} converts one to the other, and leaves a value already above one alone so
 * a file that states an exponent outright is not squashed.</p>
 *
 * @param file    the file this was read from
 * @param entries the materials, in the order the file gave them
 */
public record MaterialLibrary(Path file, List<Entry> entries) {

    /**
     * One material in a library.
     *
     * @param id           the file's own {@code id} attribute, empty when it states none
     * @param name         the material's name, empty when it states none; a library is addressed by
     *                     name, so a nameless entry can only be reached by position
     * @param material     the diffuse colour and opacity to draw with, never null
     * @param shading      the reflection to draw with, or null when the file states no colours for it -
     *                     a library that ships a colour and nothing else has nothing to say about gloss
     * @param shadingModel the shading the authoring system used, e.g. {@code Gouraud}, empty when the
     *                     file states none; carried for a host that has to decide whether a material is
     *                     worth applying at all
     */
    public record Entry(String id, String name, NodeMaterial material, NodeShading shading,
            String shadingModel) {

        public Entry {
            id = id == null ? "" : id;
            name = name == null ? "" : name;
            shadingModel = shadingModel == null ? "" : shadingModel;
            Objects.requireNonNull(material, "material");
        }

        /** Whether this entry says anything about reflection as well as colour. */
        public boolean hasShading() {
            return shading != null;
        }
    }

    public MaterialLibrary {
        entries = List.copyOf(Objects.requireNonNull(entries, "entries"));
    }

    /**
     * Reads a library file.
     *
     * @throws IOException if the file cannot be read
     */
    public static MaterialLibrary open(Path file) throws IOException {
        return new MaterialLibrary(file, entriesOf(PlmxmlReader.read(file)));
    }

    /**
     * Reads every library in a directory and hands back one library with all of their materials.
     *
     * <p>A host may keep its materials one folder per material - {@code <library>/1/...},
     * {@code .../2/...} and so on - so a viewer that wants the whole palette has to walk the tree
     * rather than open one file. The names are what a person picks from, so they have to be gathered
     * before anything can be offered.</p>
     *
     * <p>What counts as a library is decided by the file, not by its name: any {@code .plmxml} that
     * holds a {@code Material} element. A host that names its files after the parts they describe, or
     * keeps several palettes in one folder, gets all of them; a folder of structure files, which hold
     * no {@code Material}, is still skipped rather than read as an empty palette.</p>
     *
     * <p>The walk is depth first in name order, which makes the order the folders happen to sort in
     * rather than whatever the filesystem returns; a list that changed between two runs of the same
     * program would be impossible to pick from. A directory with no library file in it is empty rather
     * than an error, because a host that has not configured a library points at a folder that exists and
     * holds nothing.</p>
     *
     * @param root the folder to walk
     * @throws IOException if a library file found on the way cannot be read
     */
    public static MaterialLibrary openDirectory(Path root) throws IOException {
        return openDirectory(root, null);
    }

    /**
     * Reads every library in a directory that is named {@code fileName}.
     *
     * <p>For a host whose workspaces all use one filename for their material files and want only those
     * read. Passing {@code null} is {@link #openDirectory(Path)}: the file decides by its content.</p>
     *
     * @param root     the folder to walk
     * @param fileName the filename to accept, compared ignoring case, or {@code null} for any
     *                 {@code .plmxml} that holds a {@code Material}
     * @throws IOException if a library file found on the way cannot be read
     */
    public static MaterialLibrary openDirectory(Path root, String fileName) throws IOException {
        List<Path> files = new ArrayList<>();
        collectLibraryFiles(root, fileName, files);
        Collections.sort(files);
        List<Entry> all = new ArrayList<>();
        for (Path file : files) {
            all.addAll(entriesOf(PlmxmlReader.read(file)));
        }
        return new MaterialLibrary(root, all);
    }

    /**
     * The library files under {@code folder}, in no particular order.
     *
     * <p>With a filename given, that name decides. Without one, a {@code .plmxml} counts when it holds a
     * {@code Material} element, which is read here and thrown away: the alternative is trusting a
     * filename, and a filename is whatever the workspace author found convenient.</p>
     */
    private static void collectLibraryFiles(Path folder, String fileName, List<Path> into) throws IOException {
        try (var children = Files.list(folder)) {
            for (Path child : children.toList()) {
                if (Files.isDirectory(child)) {
                    collectLibraryFiles(child, fileName, into);
                } else if (isLibraryFile(child, fileName)) {
                    into.add(child);
                }
            }
        }
    }

    private static boolean isLibraryFile(Path file, String fileName) {
        String name = file.getFileName().toString();
        if (fileName != null) {
            return name.equalsIgnoreCase(fileName);
        }
        if (!name.toLowerCase(Locale.ROOT).endsWith(".plmxml")) {
            return false;
        }
        try {
            return holdsMaterial(PlmxmlReader.read(file));
        } catch (IOException | PlmxmlParseException notALibrary) {
            // A file that cannot be read is not a library. A folder full of half-written files must
            // not stop a viewer from offering the palettes that can be read.
            return false;
        }
    }

    private static boolean holdsMaterial(PlmxmlElement element) {
        for (PlmxmlElement child : element.children()) {
            if ("Material".equals(child.localName()) || holdsMaterial(child)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Reads a library out of text already in hand.
     * <p>A host that keeps its material descriptions in a workspace of its own - a zip, a cache, a
     * preference - can hand over the characters rather than being forced to write a temporary file.</p>
     */
    public static MaterialLibrary of(String xml) {
        try {
            PlmxmlElement root = PlmxmlReader.read(
                    new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            return new MaterialLibrary(null, entriesOf(root));
        } catch (IOException e) {
            throw new PlmxmlParseException("Die Materialbeschreibung ist keine wohlgeformte XML-Datei.",
                    0, 0, e);
        }
    }

    /** The materials in the document, in file order. A document with no {@code Material} is empty. */
    private static List<Entry> entriesOf(PlmxmlElement root) {
        List<Entry> found = new ArrayList<>();
        collect(root, found);
        return found;
    }

    /**
     * Collects every {@code Material} anywhere in the tree.
     *
     * <p>Not just the direct children of {@code ProductDef}: the schema allows a material to sit under
     * a {@code PIR} or a {@code Representation}, and files in the wild do exactly that. A reader that
     * only looked one level down would report a library as empty and the host would quietly keep
     * drawing made-up gloss.</p>
     */
    private static void collect(PlmxmlElement element, List<Entry> found) {
        for (PlmxmlElement child : element.children()) {
            if ("Material".equals(child.localName())) {
                found.add(entryOf(child));
            }
            collect(child, found);
        }
    }

    private static Entry entryOf(PlmxmlElement material) {
        NodeMaterial colour = colourOf(material);
        NodeShading shading = shadingOf(material);
        String model = "";
        for (PlmxmlElement child : material.children()) {
            if ("ExtendedMaterial".equals(child.localName())) {
                model = child.attribute("shadingModel").orElse("");
                break;
            }
        }
        return new Entry(material.attribute("id").orElse(""), material.attribute("name").orElse(""),
                colour, shading, model);
    }

    /**
     * The diffuse colour, with the opacity the file states beside it.
     *
     * <p>A library file states no alpha at all - transparency lives in the annotation spans, which are
     * per-instance rather than per-material - so an opaque material is the honest answer, and a host
     * that wants a see-through part says so with its own override.</p>
     */
    private static NodeMaterial colourOf(PlmxmlElement material) {
        float[] rgb = numbers(material.attribute("diffuse").orElse(null));
        if (rgb == null) {
            return NodeMaterial.DEFAULT;
        }
        return new NodeMaterial(rgb[0], rgb[1], rgb[2], 1.0f);
    }

    /**
     * The reflection, or null when the file states none of the three colours.
     *
     * <p>All three are required, because {@link NodeShading} has no way to say "ambient unknown": a
     * partial entry would have to be filled in from somewhere, and filling an ambient in with a guess
     * is exactly the mistake this class exists to stop.</p>
     */
    private static NodeShading shadingOf(PlmxmlElement material) {
        float[] ambient = numbers(material.attribute("ambient").orElse(null));
        float[] specular = numbers(material.attribute("specular").orElse(null));
        float[] emissive = numbers(material.attribute("emissive").orElse(null));
        if (ambient == null || specular == null || emissive == null) {
            return null;
        }
        float exponent = toExponent(number(material.attribute("shininess").orElse(null)));
        return new NodeShading(ambient[0], ambient[1], ambient[2],
                specular[0], specular[1], specular[2],
                emissive[0], emissive[1], emissive[2], exponent);
    }

    /**
     * The 0..1 shininess a PLMXML file states, as the exponent a shader wants.
     *
     * <p>The fixed-function pipeline the files were written for raised the dot product to
     * {@code 128 * shininess}, so that is the mapping. A value already above one is taken to be an
     * exponent and passed through, which costs nothing and saves a file written by something else from
     * being squashed into a highlight the size of the part.</p>
     */
    public static float toExponent(float shininess) {
        if (!Float.isFinite(shininess)) {
            return NodeShading.DEFAULT.shininess();
        }
        if (shininess <= 1.0f) {
            return Math.max(1.0f, 128.0f * Math.max(0.0f, shininess));
        }
        return shininess;
    }

    /**
     * Three numbers separated by whitespace, as the file wrote them, or null when the attribute does
     * not hold exactly three finite values.
     *
     * <p>A colour written as two numbers, or with a stray word in it, is a broken file rather than a
     * colour, and guessing from a broken one paints a part the wrong colour with no way to notice.</p>
     */
    private static float[] numbers(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String[] parts = value.trim().split("\\s+");
        if (parts.length != 3) {
            return null;
        }
        float[] out = new float[3];
        for (int i = 0; i < 3; i++) {
            out[i] = number(parts[i]);
            if (!Float.isFinite(out[i])) {
                return null;
            }
        }
        return out;
    }

    /** One number, or NaN when the text is not a number at all. */
    private static float number(String value) {
        if (value == null || value.isBlank()) {
            return Float.NaN;
        }
        try {
            return Float.parseFloat(value.trim());
        } catch (NumberFormatException e) {
            return Float.NaN;
        }
    }

    /** The entry with this name, ignoring case and surrounding space. */
    public Optional<Entry> byName(String name) {
        if (name == null) {
            return Optional.empty();
        }
        String wanted = name.trim().toLowerCase(Locale.ROOT);
        for (Entry entry : entries) {
            if (entry.name().trim().toLowerCase(Locale.ROOT).equals(wanted)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    /** The first material in the file, empty for an empty library. */
    public Optional<Entry> first() {
        return entries.isEmpty() ? Optional.empty() : Optional.of(entries.get(0));
    }
}
