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
 * Eine Strukturdatei, gelesen, ohne etwas zu verlieren.
 *
 * <p>Ein Dokument ist das Wurzelelement plus die Meldungen, die beim Lesen
 * aufgefallen sind. Es gibt keine eigene Typenlandschaft für die bekannten
 * Elemente: {@link PlmxmlElement} ist die Speicherung, und alles Bekannte wird
 * daraus gelesen ({@link #instances()}, {@link #placements()},
 * {@link #viewState(PlmxmlElement)}). Ein Element, das Voyager nicht kennt,
 * bleibt dadurch im Baum stehen und steht beim Zurückschreiben wieder da.
 *
 * @param root        das Wurzelelement, so wie die Datei es enthält
 * @param diagnostics was beim Lesen aufgefallen ist; Meldungen sind Hinweise,
 *                    keine Ablehnung der Datei
 */
public record PlmxmlDocument(PlmxmlElement root, List<Diagnostic> diagnostics) {

    public PlmxmlDocument {
        diagnostics = List.copyOf(diagnostics);
    }

    /**
     * Liest eine Strukturdatei. Ein Dokumenttyp und externe Entitäten werden
     * abgelehnt; eine Datei, die beides braucht, ist keine Strukturdatei.
     *
     * @throws PlmxmlParseException wenn die Datei kein Wurzelelement hat oder
     *                              nicht wohlgeformt ist
     */
    public static PlmxmlDocument open(Path file) throws IOException {
        List<Diagnostic> found = new ArrayList<>();
        PlmxmlElement root = PlmxmlReader.read(file);
        if (!"PLMXML".equals(root.localName())) {
            found.add(Diagnostic.warning("plmxml.unerwarteteWurzel",
                    "Die Wurzel heißt \"" + root.name() + "\" und nicht \"PLMXML\"."));
        }
        return new PlmxmlDocument(root, found);
    }

    /** Schreibt die Datei so zurück, wie das Modell sie enthält. */
    public void save(Path file) throws IOException {
        PlmxmlWriter.write(file, root);
    }

    /**
     * Liest eine Datei, verändert sie mit {@code edit} und schreibt sie zurück.
     *
     * <p>Der Weg ist absichtlich ein einziger Aufruf: Wer öffnet, verändert und
     * speichert, soll nicht versehentlich eine halb gelesene Datei
     * zurückschreiben.
     */
    public static void rewrite(Path file, UnaryOperator<PlmxmlElement> edit) throws IOException {
        open(file).withRoot(edit).save(file);
    }

    /** Dasselbe Dokument mit einer anderen Wurzel; die Meldungen bleiben. */
    public PlmxmlDocument withRoot(UnaryOperator<PlmxmlElement> edit) {
        return new PlmxmlDocument(edit.apply(root), diagnostics);
    }

    // ------------------------------------------------------------- Struktur

    /**
     * Alle Instanzen in Dateireihenfolge, also jede Stelle, an der ein Teil in
     * einem anderen Teil vorkommt.
     */
    public List<PlmxmlElement> instances() {
        List<PlmxmlElement> found = new ArrayList<>();
        collect(root, INSTANCE_NAMES, found);
        return found;
    }

    /**
     * Die Namen, die eine Instanz sind. Beide bedeuten dasselbe: eine Stelle, an
     * der ein Teil in einem anderen vorkommt. Welche geschrieben wird, hängt vom
     * Erzeuger der Datei ab, deshalb erkennt Voyager beide.
     */
    private static final List<String> INSTANCE_NAMES = List.of("ProductInstance", "Instance");

    /** Alle Zusammenfassungen von Teilen, in Dateireihenfolge. */
    public List<PlmxmlElement> parts() {
        List<PlmxmlElement> found = new ArrayList<>();
        collect(root, PART_NAMES, found);
        return found;
    }

    /**
     * Die Namen, die in diesen Dateien eine Zusammenfassung von Teilen sind.
     * {@code ProductDef} gehört nicht dazu: Er beschreibt das Teil selbst, nicht
     * die Zusammenstellung, und die Kinder hängen an der Ansicht.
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

    // ------------------------------------------------------------ Lagerung

    /**
     * Die Lagerung jeder Instanz, in Dateireihenfolge.
     *
     * <p>Die Datei nennt die Lage einer Instanz meist global: Die Matrix steht
     * im Weltbezug der Datei. Voyager legt ein Teil relativ zu seinem Eltern ab,
     * weil dann eine Bewegung des Elterns alle Kinder mitnimmt. Die Umrechnung
     * passiert hier und nur hier: {@code lokal = Eltern_global⁻¹ × Instanz_global}.
     *
     * <p>Der Baum steht in der Datei nicht als Verschachtelung, sondern über
     * Verweise: Eine Instanz zeigt mit {@code partRef} auf ein Teil, und das Teil
     * zählt in {@code instanceRefs} seine Kinder auf. Beides wird hier zu einem
     * Baum gefügt. Eine Instanz, die kein Teil aufführt, ist eine Wurzel; sie
     * wird nicht weggelassen, nur weil die Datei unvollständig ist.
     *
     * <p>Eine {@code childTransform} neben einer globalen Matrix wird
     * übergangen, nicht mitgerechnet: Zwei Angaben, die sich widersprechen,
     * dürfen nicht zu einer dritten, gemittelten Lage führen. Welche Angabe
     * gilt, entscheidet die Datei, und die globale ist die verbindliche.
     *
     * <p>Eine Datei kann die Lage auch in einem {@code Transform}-Kind der
     * Instanz schreiben, ohne jede Matrix-Attributangabe; so hält es der
     * files that way. Such an element is meant relative to the parent, because
     * zum Eltern gemeint, weil die Datei nirgends eine Weltlage nennt. Zahlen
     * in der Schreibweise der Datei, also spaltenweise mit der Verschiebung am Ende.
     */
    public List<PlmxmlPlacement> placements() {
        List<PlmxmlElement> all = instances();
        Map<String, PlmxmlElement> byId = new LinkedHashMap<>();
        for (PlmxmlElement instance : all) {
            String id = instance.attribute("id").orElse("");
            if (byId.putIfAbsent(id, instance) != null) {
                Logger.warn("Die Kennung \"{}\" steht in der Datei mehr als einmal.", id);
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

    /** Die Wurzeln: erst die, die der Instanzgraph nennt, dann jede übrige. */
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
            Logger.warn("Die Datei verweist auf die Instanz \"{}\", die es nicht gibt.", instanceId);
            return;
        }
        if (!visited.add(instanceId)) {
            Logger.warn("Die Instanz \"{}\" hängt mehrfach im Baum; sie wird einmal gezählt.",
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
            // Eine entartete Elternmatrix lässt keine Umrechnung zu. Die globale
            // Matrix bleibt erhalten; sie wird nur nicht benutzt.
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

    /** Eine durch Leerraum getrennte Kennungenliste, so wie die Datei sie schreibt. */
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
            Logger.warn("Instanz \"{}\": die Matrix in \"{}\" ist unbrauchbar: {}",
                    instanceId, attribute, e.getMessage());
            return null;
        }
    }

    /**
     * Die Lagerung aus einem {@code Transform}-Kind der Instanz, oder null, wenn die Instanz
     * kein solches Element hat. Ein Element mit unbrauchbaren Zahlen wird gemeldet und wie
     * kein Element behandelt: Die Instanz sitzt dann an ihrem Eltern, was die Datei ohne die
     * Angabe auch täte, statt an einem erfundenen Ort.
     */
    private Matrix4x4f childTransformOf(PlmxmlElement instance, String instanceId) {
        Matrix4x4f found = null;
        for (PlmxmlElement child : instance.childrenNamed("Transform")) {
            if (child.text().isBlank()) {
                continue;
            }
            if (found != null) {
                Logger.warn("Instanz \"{}\": mehr als ein Transform-Element; das erste zählt.",
                        instanceId);
                return found;
            }
            try {
                found = PlmxmlTransforms.matrix(child.text());
            } catch (PlmxmlParseException e) {
                Logger.warn("Instanz \"{}\": die Zahlen im Transform-Element sind unbrauchbar: {}",
                        instanceId, e.getMessage());
            }
        }
        return found;
    }

    // --------------------------------------------------------- Anzeigezustand

    /** Der Zustand, den Voyager in diesem Element gespeichert hat. */
    public PlmxmlViewState viewState(PlmxmlElement element) {
        return PlmxmlViewState.read(element);
    }

    /** Dasselbe Element mit dem Zustand von {@code state}; fremde Werte bleiben stehen. */
    public PlmxmlElement withViewState(PlmxmlElement element, PlmxmlViewState state) {
        return state.applyTo(element);
    }

    /**
     * Die {@code Transform}-Elemente des Baums, also die Lagerung, die eine
     * Geometrie statt einer Instanz trägt. Ein Element mit unbrauchbaren
     * Zahlen wird übergangen und gemeldet.
     */
    public List<Matrix4x4f> transforms() {
        List<Matrix4x4f> found = new ArrayList<>();
        List<PlmxmlElement> elements = new ArrayList<>();
        collect(root, "Transform", elements);
        for (PlmxmlElement element : elements) {
            try {
                found.add(PlmxmlTransforms.matrix(element.text()));
            } catch (PlmxmlParseException e) {
                Logger.warn("Ein Transform-Element enthält keine brauchbaren Zahlen: {}",
                        e.getMessage());
            }
        }
        return found;
    }
}
