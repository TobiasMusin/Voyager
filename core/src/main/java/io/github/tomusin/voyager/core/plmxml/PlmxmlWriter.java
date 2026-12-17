package io.github.tomusin.voyager.core.plmxml;

import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Schreibt ein {@link PlmxmlElement} zurück in eine Datei.
 *
 * <p>Der Schreiber erfindet nichts: Er gibt die Elemente, Attribute und Texte
 * in derselben Reihenfolge aus, in der sie im Modell stehen, und läuft dabei
 * einmal durch den Baum, ohne eine Zwischenstufe zu bauen. Unbekannte Elemente
 * und Attribute, die der Leser durchgereicht hat, landen deshalb unverändert
 * wieder in der Datei.
 *
 * <p>Zwei bewusste Abweichungen von der Vorlage:
 * <ul>
 *   <li>Die Einrückung kommt vom Schreiber, nicht aus der Datei. Der Leser
 *       verwirft reinen Leertext zwischen Elementen, weil Einrückung Layout und
 *       kein Inhalt ist. Ein Modell bleibt deshalb über
 *       Lesen &rarr; Schreiben &rarr; Lesen identisch.</li>
 *   <li>Die XML-Erklärung wird immer gesetzt. Eine Datei ohne Erklärung wäre
 *       zwar lesbar, aber nicht das, was die Werkzeuge erwarten.</li>
 * </ul>
 *
 * <p>Dass die Datei mit der Vorlage nicht Byte für Byte gleich ist, ist
 * inkaufgenommen; gleich sein muss das Modell.
 *
 * <h2>Warum hier von Hand geschrieben wird</h2>
 *
 * <p>XML wandelt in einem Attributwert jeden wörtlichen Tabulator,
 * Zeilenvorschub und Wagenrücklauf beim Lesen in ein Leerzeichen um. Wer ein
 * Tab schreiben will, muss die Zeichenreferenz schreiben ({@code &#9;}): Nur
 * die überlebt als Tab. Der {@code XMLStreamWriter} des JDK kann das nicht,
 * weil {@code writeEntityRef} zwischen zwei Attributen nicht erlaubt ist und
 * {@code writeAttribute} den Wert nicht selbst anfasst. Genau solche Werte
 * kommen in diesen Dateien vor, etwa in einer Werkstoffbeschreibung. Also
 * schreibt diese Klasse die Zeichen selbst und hält dabei die Regeln ein, nach
 * denen der Leser sie zurückverwandelt.
 */
final class PlmxmlWriter {

    private static final String DECLARATION =
            "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"no\"?>";

    private static final String NEW_LINE = System.lineSeparator();

    private final Writer out;
    private final String indentUnit;

    private PlmxmlWriter(Writer out, String indentUnit) {
        this.out = out;
        this.indentUnit = indentUnit;
    }

    static void write(Path file, PlmxmlElement root) throws IOException {
        try (OutputStream stream = Files.newOutputStream(file);
             Writer writer = new OutputStreamWriter(stream, StandardCharsets.UTF_8)) {
            write(writer, root);
        }
    }

    static void write(Writer writer, PlmxmlElement root) throws IOException {
        PlmxmlWriter me = new PlmxmlWriter(writer, "  ");
        writer.write(DECLARATION);
        writer.write(NEW_LINE);
        me.writeElement(root, 0);
        writer.write(NEW_LINE);
        writer.flush();
    }

    private void writeElement(PlmxmlElement element, int depth) throws IOException {
        out.write('<');
        out.write(element.name());
        for (PlmxmlAttribute attribute : element.attributes()) {
            out.write(' ');
            out.write(attribute.name());
            out.write("=\"");
            writeAttributeValue(attribute.value());
            out.write('"');
        }

        boolean hasChildren = !element.children().isEmpty();
        boolean hasText = !element.text().isEmpty();
        if (!hasChildren && !hasText) {
            out.write("/>");
            return;
        }
        out.write('>');
        if (hasText && !hasChildren) {
            writeText(element.text());
        } else {
            for (PlmxmlElement child : element.children()) {
                out.write(NEW_LINE);
                out.write(indentUnit.repeat(depth + 1));
                writeElement(child, depth + 1);
            }
            out.write(NEW_LINE);
            out.write(indentUnit.repeat(depth));
        }
        out.write("</");
        out.write(element.name());
        out.write('>');
    }

    /**
     * Ein Attributwert steht in Anführungszeichen. Tabulator, Zeilenvorschub
     * und Wagenrücklauf müssen als Referenz geschrieben werden, weil der Leser
     * sie sonst zu Leerzeichen macht; die übrigen Zeichen sind die üblichen.
     */
    private void writeAttributeValue(String value) throws IOException {
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '&' -> out.write("&amp;");
                case '<' -> out.write("&lt;");
                case '>' -> out.write("&gt;");
                case '"' -> out.write("&quot;");
                case '\t' -> out.write("&#9;");
                case '\n' -> out.write("&#10;");
                case '\r' -> out.write("&#13;");
                default -> {
                    requireXmlCharacter(c, i);
                    out.write(c);
                }
            }
        }
    }

    /**
     * Elementtext. Auch hier steht der Wagenrücklauf als Referenz, weil XML
     * ihn sonst zu einem Zeilenvorschub macht; Tabulator und Zeilenvorschub
     * wären wörtlich haltbar, werden aber der Einheitlichkeit wegen ebenso
     * geschrieben.
     */
    private void writeText(String text) throws IOException {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '&' -> out.write("&amp;");
                case '<' -> out.write("&lt;");
                case '>' -> out.write("&gt;");
                case '\t' -> out.write("&#9;");
                case '\n' -> out.write("&#10;");
                case '\r' -> out.write("&#13;");
                default -> {
                    requireXmlCharacter(c, i);
                    out.write(c);
                }
            }
        }
    }

    /**
     * Zeichen wie {@code \b} oder {@code \0} sind in XML nicht darstellbar:
     * Auch die Referenz lehnt jeder Leser ab. Ein Modell mit solchen Zeichen
     * stammt nicht aus einer Datei, sondern von einem Aufrufer, und eine
     * unlesbare Datei zu schreiben wäre schlechter als eine klare Meldung.
     */
    private static void requireXmlCharacter(char c, int index) {
        boolean representable = c >= 0x20 && c <= 0xd7ff || c >= 0xe000 && c <= 0xfffd
                || Character.isSurrogate(c);
        if (!representable) {
            throw new PlmxmlParseException("Das Zeichen U+"
                    + String.format("%04X", (int) c) + " an Stelle " + index
                    + " ist in XML nicht darstellbar.", -1, -1, null);
        }
    }
}
