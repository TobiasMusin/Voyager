package io.github.tomusin.voyager.core.plmxml;

import io.github.tomusin.voyager.core.JtSceneWriter;
import io.github.tomusin.voyager.core.Matrix4x4f;
import io.github.tomusin.voyager.core.MetadataStore;
import io.github.tomusin.voyager.core.NodeKind;
import io.github.tomusin.voyager.core.PlmxmlFile;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Schreibt eine Strukturdatei aus dem, was der Hub haelt.
 *
 * <p>Eine Datei kennt zwei Haelften, ein Viewer nur eine: die Strukturdatei beschreibt den Baum und
 * verweist auf Geometriedateien. Dieser Schreiber beantwortet deshalb die eine Frage, die der Leser
 * {@link PlmxmlFile} ihm stellt - woher kommt die Geometrie dieses Zweigs? Stammt sie unveraendert
 * aus einer Geometriedatei auf der Platte, zeigt der Eintrag zurueck auf sie, denn es bringt nichts,
 * eine Tessellation zu kopieren, die schon lesbar herumliegt. Wurde eine Form bewegt oder versteckt,
 * fuehrt kein Weg an einer neuen Geometriedatei vorbei, weil die alte die alte Stellung beschreibt;
 * dann schreibt {@link JtSceneWriter} eine daneben, und die Strukturdatei beschreibt nur noch den
 * Baum darueber.
 *
 * <p>Entschieden wird je Zweig und nur ueber die Formen, die direkt an ihm haengen. Der Leser
 * {@link PlmxmlFile} haengt saemtliche Formen einer genannten Datei an den Part, der sie nennt, also
 * gilt genau dieselbe Zuordnung zurueck: ein Zweig nennt die Dateien, aus denen seine eigenen Formen
 * kommen, und seine Kinder nennen ihre. Ein Zweig, dessen Formen unveraendert sind, nennt die
 * vorhandenen Dateien; ein Zweig mit bearbeiteten Formen bekommt eine eigene, in der die Formen
 * relativ zum Zweig stehen. Beides zusammen ergibt beim Lesen wieder dieselbe Weltmatrix.
 *
 * <p>Die Stellung eines Zweigs kommt als Matrix des Dateistands ({@code fileWorldTransform}) in die
 * {@code partGlobalMatrix}-Angabe der Instanz, nie als die Matrix, die der Betrachter zeigt: die
 * Bearbeitungen der Formen stecken bereits in der Geometriedatei, und wer sie zusaetzlich in die
 * Strukturdatei schreibt, setzt dasselbe Teil zweimal.
 *
 * <p>Kommt die Geometrie gar nicht aus einer Strukturdatei (ein JT, ein Viewer-Aufbau), fuehrt der
 * Weg nicht zurueck: jeder Zweig mit Formen erhaelt dann eine eigene Datei am Zielort, denn eine
 * einzelne Datei wuerde alle Formen unter jeden Part legen, der sie nennt.
 *
 * <p>Ein Zweig ohne eigene Geometrie bekommt einen Part ohne Repraesentation - ein reiner
 * Strukturtraeger. Farben, die der Betrachter ueber die Szene gelegt hat, bleiben aussen vor: sie
 * gehoeren dem Betrachter, nicht der Szene.
 */
public final class PlmxmlSceneWriter {

    /** Der Namensraum, den jede Strukturdatei nennt. */
    private static final String SCHEMA_NAMESPACE = "http://www.plmxml.org/Schemas/PLMXMLSchema";

    /** Die Fassung des Schemas, die der Leser erwartet. */
    private static final String SCHEMA_VERSION = "6.0";

    /** Das Format, in dem der Hub Geometrie haelt. */
    private static final String GEOMETRY_FORMAT = "JT";

    private static final String ROOT_ELEMENT = "PLMXML";
    private static final String DEFINITION_ELEMENT = "ProductDef";
    private static final String DEFINITION_ID = "ref_id2";
    private static final String GRAPH_ELEMENT = "InstanceGraph";
    private static final String ROOT_BRANCH_ELEMENT = "ProductInstance";
    private static final String BRANCH_ELEMENT = "Instance";
    private static final String PART_ELEMENT = "Part";
    private static final String REPRESENTATION_ELEMENT = "Representation";
    private static final String COMPOUND_ELEMENT = "CompoundRep";

    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private PlmxmlSceneWriter() {
    }

    /**
     * Was geschrieben wurde.
     *
     * @param structure die Strukturdatei
     * @param geometry die Geometriedateien, die neu geschrieben wurden; leer, wenn die vorhandenen
     *     unveraendert weiterverwendet wurden
     * @param instances die Zahl der Instanzen im Baum
     * @param parts die Zahl der Parts, also der Eintraege, die Geometrie benennen koennen
     * @param skipped Grinde, warum etwas nicht zu schreiben war; leer, wenn alles passte
     */
    public record Result(Path structure, List<Path> geometry, int instances, int parts,
            List<String> skipped) {
        public Result {
            geometry = List.copyOf(geometry);
            skipped = List.copyOf(skipped);
        }

        public boolean complete() {
            return skipped.isEmpty();
        }
    }

    /**
     * Schreibt alle Szenen eines Betrachters.
     *
     * @param scene die Szene des Betrachters
     * @param target die Strukturdatei
     * @return was geschrieben wurde
     * @throws IOException wenn eine Datei nicht geschrieben werden kann
     */
    public static Result write(RenderScene scene, Path target) throws IOException {
        if (scene == null) {
            throw new IOException("no scene to write");
        }
        return writeSessions(scene.sessions(), target);
    }

    /**
     * Schreibt eine Szene.
     *
     * @param session die Szene
     * @param target die Strukturdatei
     * @return was geschrieben wurde
     * @throws IOException wenn eine Datei nicht geschrieben werden kann
     */
    public static Result writeSession(SceneSession session, Path target) throws IOException {
        if (session == null) {
            throw new IOException("no scene to write");
        }
        return writeSessions(List.of(session), target);
    }

    /**
     * Schreibt mehrere Szenen in eine Datei; jede wird ein eigener Wurzelzweig.
     *
     * @param sessions die Szenen
     * @param target die Strukturdatei
     * @return was geschrieben wurde
     * @throws IOException wenn eine Datei nicht geschrieben werden kann
     */
    public static Result writeSessions(List<SceneSession> sessions, Path target) throws IOException {
        if (sessions == null || sessions.isEmpty()) {
            throw new IOException("no scene to write");
        }
        if (target == null) {
            throw new IOException("no structure file given");
        }
        Author author = new Author(target.toAbsolutePath());
        for (SceneSession session : sessions) {
            if (session != null) {
                author.add(session);
            }
        }
        return author.finish();
    }

    /** Baut Instanzen, Parts und die Wurzeln des Dokuments. */
    private static final class Author {
        private final Path file;
        private final Path directory;
        private final List<PlmxmlElement> instances = new ArrayList<>();
        private final List<PlmxmlElement> parts = new ArrayList<>();
        private final List<String> rootIds = new ArrayList<>();
        private final List<Path> geometry = new ArrayList<>();
        private final List<String> skipped = new ArrayList<>();

        /** Die Geometriedateien, die neu geschrieben wurden, und wie die Datei sie nennt. */
        private final Map<String, String> mintedLocations = new LinkedHashMap<>();
        private int minted;

        Author(Path file) {
            this.file = file;
            this.directory = file.getParent() == null ? Path.of(".") : file.getParent();
        }

        /**
         * Fuegt eine Szene hinzu. Unveraenderte Zweige zeigen auf die Geometriedateien, aus denen
         * sie gelesen wurden; alles andere bekommt eine eigene.
         */
        void add(SceneSession session) throws IOException {
            List<SceneSession.SceneNode> roots = session.roots();
            if (roots.isEmpty()) {
                skipped.add("eine Szene ohne Zweige");
                return;
            }
            boolean structureBuilt = structureBuilt(session);
            Map<SceneSession.SceneNode, List<String>> owned = new LinkedHashMap<>();
            for (SceneSession.SceneNode root : roots) {
                place(session, root, owned, structureBuilt);
            }
            for (SceneSession.SceneNode root : roots) {
                rootIds.add(addTree(session, root, owned, true));
            }
        }

        /**
         * True, wenn jede Form der Szene aus einer Strukturdatei kommt. Nur dann fuehrt der Weg
         * zurueck in dieselbe Datei: eine Sitzung, die selbst eine Geometriedatei gelesen hat, haelt
         * ihre Formen nach der Baumstruktur dieser Datei, und die laesst sich nicht nachbauen, indem
         * man dieselbe Datei mehreren Parts gibt - der Leser haengt alle Formen einer genannten Datei
         * an jeden Part, der sie nennt.
         */
        private static boolean structureBuilt(SceneSession session) {
            if (session.snapshot().path() == null) {
                return false;
            }
            for (SceneSession.SceneNode node : session.nodes()) {
                if (node.hasGeometry()
                        && node.attributes().get(PlmxmlFile.SOURCE_ATTRIBUTE) == null) {
                    return false;
                }
            }
            return true;
        }

        /**
         * Ordnet einem Zweig die Geometriedateien zu, deren Formen direkt an ihm haengen, und geht
         * dann zu seinen Kindern ueber. Ein Zweig mit bearbeiteten Formen erhaelt eine eigene Datei.
         */
        private void place(SceneSession session, SceneSession.SceneNode node,
                Map<SceneSession.SceneNode, List<String>> owned, boolean structureBuilt)
                throws IOException {
            List<SceneSession.SceneNode> shapes = shapeChildren(node);
            if (!shapes.isEmpty()) {
                List<String> sources = reusableSources(session, shapes, structureBuilt);
                if (sources != null) {
                    owned.put(node, sources);
                } else {
                    Path written = geometryFile(node);
                    JtSceneWriter.Result result = JtSceneWriter.writeShapes(session, node, shapes, written);
                    geometry.add(written);
                    skipped.addAll(result.skipped());
                    mintedLocations.put(written.toString(), written.getFileName().toString());
                    owned.put(node, List.of(written.toString()));
                }
            }
            for (SceneSession.SceneNode child : node.children()) {
                if (isBranch(child)) {
                    place(session, child, owned, structureBuilt);
                }
            }
        }

        /**
         * Die Formen, die ein Zweig traegt: die Kinder mit Geometrie und, weil eine Strukturdatei die
         * Geometrie an den Part haengt, den der Zweig traegt, auch dessen Kinder.
         */
        private static List<SceneSession.SceneNode> shapeChildren(SceneSession.SceneNode node) {
            List<SceneSession.SceneNode> shapes = new ArrayList<>();
            for (SceneSession.SceneNode child : node.children()) {
                if (child.hasGeometry()) {
                    shapes.add(child);
                } else if (PlmxmlFile.PART_TYPE.equals(child.nodeType())) {
                    for (SceneSession.SceneNode shape : child.children()) {
                        if (shape.hasGeometry()) {
                            shapes.add(shape);
                        }
                    }
                }
            }
            return shapes;
        }

        /**
         * Die Dateien, die ein Zweig unveraendert weiterverwenden kann, oder null, wenn er eine neue
         * braucht. Eine bearbeitete Form, eine fehlende Herkunft oder eine Szene, die nie aus einer
         * Strukturdatei kam, entscheiden gegen die vorhandene Datei.
         */
        private static List<String> reusableSources(SceneSession session,
                List<SceneSession.SceneNode> shapes, boolean structureBuilt) {
            List<String> sources = new ArrayList<>();
            for (SceneSession.SceneNode shape : shapes) {
                if (session.editTransform(shape.id()) != null || session.isEditedHidden(shape.id())) {
                    return null;
                }
                String source = structureBuilt
                        ? shape.attributes().get(PlmxmlFile.SOURCE_ATTRIBUTE)
                        : null;
                if (source == null || source.isBlank()) {
                    return null;
                }
                if (!sources.contains(source)) {
                    sources.add(source);
                }
            }
            return List.copyOf(sources);
        }

        /**
         * Ein Zweig des Baums, im Unterschied zu einer Form, die ein Zweig traegt, und zu dem Part,
         * mit dem eine Strukturdatei die Geometrie einer Instanz anhaengt.
         */
        private static boolean isBranch(SceneSession.SceneNode node) {
            if (node.kind() == NodeKind.ATTRIBUTE || node.kind() == NodeKind.METADATA) {
                return false;
            }
            if (PlmxmlFile.PART_TYPE.equals(node.nodeType())) {
                return false;
            }
            return !node.children().isEmpty() || !node.hasGeometry();
        }

        /**
         * Legt einen Zweig als Instanz mit ihrem Part an. Die Instanz traegt die Stellung, der Part
         * die Kinder und die Geometrie - so, wie der Leser den Baum wieder vorfinden will.
         */
        private String addTree(SceneSession session, SceneSession.SceneNode node,
                Map<SceneSession.SceneNode, List<String>> owned, boolean top) {
            String instanceId = "inst" + (++minted);
            String partId = "part" + (++minted);
            List<String> childIds = new ArrayList<>();
            Map<String, String> inherited = new TreeMap<>();
            for (SceneSession.SceneNode child : node.children()) {
                if (isBranch(child)) {
                    childIds.add(addTree(session, child, owned, false));
                } else if (PlmxmlFile.PART_TYPE.equals(child.nodeType())) {
                    inherited.putAll(metadataOf(child));
                }
            }
            PlmxmlElement part = new PlmxmlElement(PART_ELEMENT,
                    List.of(new PlmxmlAttribute("id", partId),
                            new PlmxmlAttribute("name", nameOf(node, partId))), List.of());
            List<String> mine = owned.getOrDefault(node, List.of());
            if (!mine.isEmpty()) {
                part = part.withAppendedChild(representation(partId, mine));
            }
            if (!childIds.isEmpty()) {
                part = part.withAttribute("instanceRefs", String.join(" ", childIds));
            }
            parts.add(part);

            PlmxmlElement instance = new PlmxmlElement(top ? ROOT_BRANCH_ELEMENT : BRANCH_ELEMENT,
                    List.of(new PlmxmlAttribute("id", instanceId),
                            new PlmxmlAttribute("name", nameOf(node, instanceId)),
                            new PlmxmlAttribute("partRef", partId)), List.of());
            Matrix4x4f global = node.fileWorldTransform();
            if (!global.isIdentity()) {
                instance = instance.withAttribute("partGlobalMatrix", PlmxmlTransforms.matrixText(global));
            }
            instance = withMetadata(instance, node);
            for (Map.Entry<String, String> entry : inherited.entrySet()) {
                instance = instance.withUserValue(entry.getKey(), entry.getValue());
            }
            instances.add(instance);
            return instanceId;
        }

        /** Die Angaben eines Knotens, so wie eine Strukturdatei sie als UserValue schreibt. */
        private static Map<String, String> metadataOf(SceneSession.SceneNode node) {
            Map<String, String> values = new TreeMap<>();
            for (Map.Entry<String, String> entry : node.attributes().asMap().entrySet()) {
                if (PlmxmlFile.SOURCE_ATTRIBUTE.equals(entry.getKey())) {
                    continue;
                }
                if (entry.getKey() == null || entry.getKey().isBlank() || entry.getValue() == null) {
                    continue;
                }
                values.put(entry.getKey(), printable(entry.getValue()));
            }
            for (MetadataStore.Property property : node.properties()) {
                if (property.key() == null || property.key().isBlank() || property.value() == null) {
                    continue;
                }
                values.putIfAbsent(property.key(), printable(property.value()));
            }
            return values;
        }

        private static PlmxmlElement withMetadata(PlmxmlElement element,
                SceneSession.SceneNode node) {
            for (Map.Entry<String, String> entry : metadataOf(node).entrySet()) {
                element = element.withUserValue(entry.getKey(), entry.getValue());
            }
            return element;
        }

        /**
         * Die Repraesentation eines Parts: eine Datei pro Geometriequelle. Das Compound-Element
         * bleibt kinderlos und nennt seine Kennung zuerst, weil es damit in einer Zeile steht - die
         * Auswerter ausserhalb suchen Kennung und Ort in derselben Zeile.
         */
        private PlmxmlElement representation(String partId, List<String> sources) {
            String representationId = partId + "_JT";
            List<PlmxmlElement> compounds = new ArrayList<>(sources.size());
            int index = 0;
            for (String source : sources) {
                String location = mintedLocations.getOrDefault(source, source);
                Path origin = Path.of(source);
                String leaf = origin.getFileName() == null ? source : origin.getFileName().toString();
                compounds.add(new PlmxmlElement(COMPOUND_ELEMENT,
                        List.of(new PlmxmlAttribute("id", partId + "_REP_" + (++index)),
                                new PlmxmlAttribute("equivalentRef", representationId),
                                new PlmxmlAttribute("format", GEOMETRY_FORMAT),
                                new PlmxmlAttribute("load", "false"),
                                new PlmxmlAttribute("location", location),
                                new PlmxmlAttribute("name", leaf)), List.of()));
            }
            return new PlmxmlElement(REPRESENTATION_ELEMENT,
                    List.of(new PlmxmlAttribute("format", GEOMETRY_FORMAT),
                            new PlmxmlAttribute("id", representationId),
                            new PlmxmlAttribute("load", "false")), compounds);
        }

        /** Ein Name, der in einem Dateinamen und in einer Angabe bestehen kann. */
        private static String nameOf(SceneSession.SceneNode node, String fallback) {
            String name = node.name();
            return name == null || name.isBlank() ? fallback : name.trim();
        }

        /** Ein Name neben der Strukturdatei, den kein fruherer Lauf schon genommen hat. */
        private Path geometryFile(SceneSession.SceneNode root) {
            String stem = file.getFileName().toString();
            int dot = stem.lastIndexOf('.');
            if (dot > 0) {
                stem = stem.substring(0, dot);
            }
            String name = sanitize(nameOf(root, ""));
            if (!name.isEmpty()) {
                stem = stem + '-' + name;
            }
            Path candidate = directory.resolve(stem + ".jt");
            int suffix = 2;
            while (Files.exists(candidate)) {
                candidate = directory.resolve(stem + '-' + suffix++ + ".jt");
            }
            return candidate;
        }

        private static String sanitize(String name) {
            StringBuilder text = new StringBuilder(name.length());
            for (int i = 0; i < name.length(); i++) {
                char letter = name.charAt(i);
                text.append(Character.isLetterOrDigit(letter) || letter == '.' || letter == '_'
                        || letter == '-' ? letter : '_');
            }
            return text.toString();
        }

        /** Entfernt Zeichen, die XML nicht darstellen kann, damit eine Angabe nicht den Lauf kippt. */
        private static String printable(String value) {
            StringBuilder text = new StringBuilder(value.length());
            for (int i = 0; i < value.length(); i++) {
                char letter = value.charAt(i);
                if (letter == '\t' || letter == '\n' || letter == '\r' || letter >= ' ') {
                    text.append(letter);
                }
            }
            return text.toString();
        }

        Result finish() throws IOException {
            if (instances.isEmpty()) {
                throw new IOException("the scene has no branches to write");
            }
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            List<PlmxmlElement> graphed = new ArrayList<>(instances.size() + parts.size());
            graphed.addAll(instances);
            graphed.addAll(parts);
            PlmxmlElement graph = new PlmxmlElement(GRAPH_ELEMENT,
                    List.of(new PlmxmlAttribute("rootRefs", String.join(" ", rootIds))), graphed);
            PlmxmlElement definition = new PlmxmlElement(DEFINITION_ELEMENT,
                    List.of(new PlmxmlAttribute("id", DEFINITION_ID)), List.of(graph));
            PlmxmlElement root = new PlmxmlElement(ROOT_ELEMENT,
                    List.of(new PlmxmlAttribute("xmlns", SCHEMA_NAMESPACE),
                            new PlmxmlAttribute("schemaVersion", SCHEMA_VERSION),
                            new PlmxmlAttribute("time", STAMP.format(LocalDateTime.now()))),
                    List.of(definition));
            new PlmxmlDocument(root, List.of()).save(file);
            return new Result(file, geometry, instances.size(), parts.size(), skipped);
        }
    }
}
