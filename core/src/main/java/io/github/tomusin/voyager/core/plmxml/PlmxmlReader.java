package io.github.tomusin.voyager.core.plmxml;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

import org.tinylog.Logger;

/**
 * Liest eine Strukturdatei in das verlustfreie {@link PlmxmlElement}-Modell.
 *
 * <p>Es wird ausschließlich gestreamt (StAX). Ein DOM hätte die ganze Datei im
 * Speicher und würde sie außerdem neu erfinden: Der Leser hier gibt jedes
 * Element, jedes Attribut und jeden Textknoten so weiter, wie er ihn vorfindet,
 * damit {@link PlmxmlWriter} die Datei unverändert zurückschreiben kann.
 *
 * <p>Die Verarbeitung ist bewusst nicht namenskundig. Damit bleibt ein Präfix
 * Teil des Elementnamens, und eine Datei, die mit Präfixen geschrieben wurde,
 * wird mit denselben Präfixen wieder gelesen.
 *
 * <p>Ein Dokumenttyp und externe Entitäten werden abgelehnt: Eine Datei von
 * einer fremden Maschine zu holen ist keine Funktion, sondern eine
 * Sicherheitslücke.
 */
final class PlmxmlReader {

    /**
     * Name des {@code javax.xml.stream.supportDTD}-Merkmals. Für dieses Merkmal
     * gibt es kein Feld in {@link XMLInputFactory}, deshalb der String.
     */
    private static final String SUPPORT_DTD = "javax.xml.stream.supportDTD";

    private PlmxmlReader() {
    }

    static PlmxmlElement read(Path file) throws IOException {
        try (InputStream in = Files.newInputStream(file)) {
            PlmxmlElement root = read(in);
            Logger.debug("Strukturdatei gelesen: {} (Wurzel {})", file.getFileName(), root.name());
            return root;
        } catch (PlmxmlParseException e) {
            throw new PlmxmlParseException("In " + file.getFileName() + ": " + e.getMessage(),
                    e.lineNumber(), e.columnNumber(), e);
        }
    }

    static PlmxmlElement read(InputStream in) throws IOException {
        XMLInputFactory factory = XMLInputFactory.newFactory();
        factory.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, Boolean.FALSE);
        factory.setProperty(XMLInputFactory.IS_COALESCING, Boolean.TRUE);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, Boolean.FALSE);
        factory.setProperty(SUPPORT_DTD, Boolean.FALSE);

        XMLStreamReader xml = null;
        try {
            xml = factory.createXMLStreamReader(in);
            PlmxmlElement root = readDocument(xml);
            xml.close();
            return root;
        } catch (XMLStreamException e) {
            throw new PlmxmlParseException("Die Datei ist keine wohlgeformte XML-Datei.",
                    locationLine(xml), locationColumn(xml), e);
        } finally {
            if (xml != null) {
                try {
                    xml.close();
                } catch (XMLStreamException e) {
                    Logger.debug("Der XML-Leser ließ sich nicht schließen: {}", e.getMessage());
                }
            }
        }
    }

    /**
     * Liest bis zum Wurzelelement, dann genau dieses eine Element. Kommentare,
     * Verarbeitungsanweisungen und ein Dokumenttyp vor der Wurzel werden
     * übergangen; sie gehören nicht in das Modell.
     */
    private static PlmxmlElement readDocument(XMLStreamReader xml) throws XMLStreamException {
        while (xml.hasNext()) {
            switch (xml.next()) {
                case XMLStreamConstants.START_ELEMENT -> {
                    PlmxmlElement root = readElement(xml);
                    Logger.debug("Wurzel gelesen: {} ({} Attribute, {} Kinder)",
                            root.name(), root.attributes().size(), root.children().size());
                    return root;
                }
                case XMLStreamConstants.COMMENT, XMLStreamConstants.PROCESSING_INSTRUCTION,
                        XMLStreamConstants.DTD -> Logger.debug("Vor der Wurzel übergangen: {}",
                                kindName(xml.getEventType()));
                default -> {
                    // Leertext vor der Wurzel ist normal.
                }
            }
        }
        throw new PlmxmlParseException("Die Datei enthält kein Wurzelelement.");
    }

    private static PlmxmlElement readElement(XMLStreamReader xml) throws XMLStreamException {
        String name = xml.getName().getLocalPart();
        List<PlmxmlAttribute> attributes = new ArrayList<>(xml.getAttributeCount());
        for (int i = 0; i < xml.getAttributeCount(); i++) {
            attributes.add(new PlmxmlAttribute(attributeName(xml, i), xml.getAttributeValue(i)));
        }

        StringBuilder text = new StringBuilder();
        List<PlmxmlElement> children = new ArrayList<>();
        while (xml.hasNext()) {
            switch (xml.next()) {
                case XMLStreamConstants.START_ELEMENT -> children.add(readElement(xml));
                case XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA ->
                        text.append(xml.getText());
                case XMLStreamConstants.END_ELEMENT -> {
                    String end = xml.getName().getLocalPart();
                    if (!end.equals(name)) {
                        throw new PlmxmlParseException(
                                "Das Element </" + end + "> passt nicht zu <" + name
                                        + ">, das hier geöffnet wurde.",
                                locationLine(xml), locationColumn(xml));
                    }
                    String content = text.toString();
                    if (!children.isEmpty() && content.isBlank()) {
                        // Der Leertext ist die Einrückung der Kinder, nicht ihr Inhalt.
                        content = "";
                    }
                    return new PlmxmlElement(name, attributes, children, content);
                }
                case XMLStreamConstants.COMMENT, XMLStreamConstants.PROCESSING_INSTRUCTION -> Logger.debug(
                        "In <{}>: {} übergangen", name, kindName(xml.getEventType()));
                case XMLStreamConstants.ENTITY_REFERENCE -> text.append(xml.getText());
                default -> {
                    // Whitespace zwischen Kindknoten gehört nicht zum Text des Elements.
                }
            }
        }
        throw new PlmxmlParseException("<" + name + "> wird nie geschlossen.",
                locationLine(xml), locationColumn(xml));
    }

    /**
     * Der Attributnamen, so wie er da steht. Ohne namenskundige Verarbeitung
     * kommt ein Präfix im lokalen Teil mit; nur bei den
     * {@code xmlns}-Deklarationen steht das Präfix separat. Beides wird wieder
     * zu der Form gefügt, die in der Datei stand.
     */
    private static String attributeName(XMLStreamReader xml, int index) {
        String prefix = xml.getAttributePrefix(index);
        String local = xml.getAttributeLocalName(index);
        return prefix == null || prefix.isEmpty() ? local : prefix + ":" + local;
    }

    private static String kindName(int eventType) {
        return switch (eventType) {
            case XMLStreamConstants.COMMENT -> "Kommentar";
            case XMLStreamConstants.PROCESSING_INSTRUCTION -> "Verarbeitungsanweisung";
            case XMLStreamConstants.DTD -> "Dokumenttyp";
            default -> "Ereignis " + eventType;
        };
    }

    private static long locationLine(XMLStreamReader xml) {
        if (xml == null || xml.getLocation() == null) {
            return -1;
        }
        return xml.getLocation().getLineNumber();
    }

    private static long locationColumn(XMLStreamReader xml) {
        if (xml == null || xml.getLocation() == null) {
            return -1;
        }
        return xml.getLocation().getColumnNumber();
    }
}
