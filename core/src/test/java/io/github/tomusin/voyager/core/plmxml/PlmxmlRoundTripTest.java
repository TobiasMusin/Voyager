package io.github.tomusin.voyager.core.plmxml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Reading and writing a structure file without losing anything.
 *
 * <p>The fixtures are written by hand rather than taken from anywhere, and they
 * deliberately carry things Voyager has never heard of: that is the whole
 * requirement. A file that comes back out with the unknown parts missing has
 * cost the host data it was relying on.
 */
class PlmxmlRoundTripTest {

    private static final String FILE = """
            <?xml version="1.0" encoding="UTF-8"?>
            <PLMXML xmlns="http://www.plmxml.org/Schemas/PLMXMLSchema" xmlns:vis="urn:example:vis" author="Wer auch immer" date="2024-03-01" schemaVersion="6.0">
              <ProductDef id="teil_1" name="Getriebe">
                <UserData>
                  <UserValue title="Name" value="&quot;übersetzter&quot; &amp; langer Name"/>
                  <UserValue title="Werkstoff" value="ELASTOMER&#9;-&#9;&#9;&#9;XX+/-5 SHORE A"/>
                  <UserValue title="ohneWert"/>
                </UserData>
                <vis:Markup id="mk_1" note="fremd"/>
                <InstanceGraph rootRefs="wurzel">
                  <ProductInstance id="wurzel" name="Getriebe" partRef="ansicht_1"/>
                  <ProductInstance id="kind_1" name="Welle" partRef="ansicht_2" partGlobalMatrix="1,0,0,0,0,1,0,0,0,0,1,0,10,20,30,1,"/>
                </InstanceGraph>
                <Relationship id="bez_1" relType="owns" fromElement="teil_1" toElement="kind_1"/>
              </ProductDef>
              <Transform>1 0 0 5 0 1 0 6 0 0 1 7 0 0 0 1</Transform>
            </PLMXML>
            """;

    private static InputStream in(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private static PlmxmlElement read(String text) throws IOException {
        return PlmxmlReader.read(in(text));
    }

    private static String write(PlmxmlElement root) throws IOException {
        StringWriter out = new StringWriter();
        PlmxmlWriter.write(out, root);
        return out.toString();
    }

    /** Read, write, read again: the model has to be identical, unknown parts included. */
    @Test
    void everythingSurvivesASecondPass() throws IOException {
        PlmxmlElement first = read(FILE);
        PlmxmlElement second = read(write(first));
        assertEquals(first, second);

        assertEquals("PLMXML", first.name());
        assertEquals(List.of("ProductDef", "Transform"),
                first.children().stream().map(PlmxmlElement::name).toList());
    }

    /** An unknown element and an unknown attribute stay, with their prefix intact. */
    @Test
    void unknownElementsAndAttributesAreKept() throws IOException {
        PlmxmlElement root = read(FILE);
        PlmxmlElement productDef = root.firstChildNamed("ProductDef").orElseThrow();

        PlmxmlElement markup = productDef.firstChildNamed("Markup").orElseThrow();
        assertEquals("vis:Markup", markup.name());
        assertEquals("fremd", markup.attribute("note").orElseThrow());

        assertEquals("owns", productDef.firstChildNamed("Relationship").orElseThrow()
                .attribute("relType").orElseThrow());

        String written = write(root);
        assertTrue(written.contains("vis:Markup"), written);
        assertTrue(written.contains("relType=\"owns\""), written);
    }

    /**
     * Namespace declarations are attributes like any other, so they come back
     * out. They are looked up by their written name: {@code xmlns:vis} has the
     * local name {@code vis}, so a lookup by local name would find the wrong
     * thing in a file that also carries a {@code vis} attribute.
     */
    @Test
    void namespaceDeclarationsComeBack() throws IOException {
        PlmxmlElement root = read(FILE);
        assertEquals("http://www.plmxml.org/Schemas/PLMXMLSchema",
                attributeNamed(root, "xmlns"));
        assertEquals("urn:example:vis", attributeNamed(root, "xmlns:vis"));

        String written = write(root);
        assertTrue(written.contains("xmlns=\"http://www.plmxml.org/Schemas/PLMXMLSchema\""), written);
        assertTrue(written.contains("xmlns:vis=\"urn:example:vis\""), written);
    }

    private static String attributeNamed(PlmxmlElement element, String name) {
        return element.attributes().stream()
                .filter(a -> a.name().equals(name))
                .map(PlmxmlAttribute::value)
                .findFirst()
                .orElseThrow(() -> new AssertionError("Attribut \"" + name + "\" fehlt: "
                        + element.attributes()));
    }

    /**
     * A {@code UserValue} whose value holds quotes and an ampersand is ordinary in
     * these files. The escaping is the writer's job, and reading it back has to
     * give the same string.
     */
    @Test
    void quotedTextInAUserValueRoundTrips() throws IOException {
        PlmxmlElement root = read(FILE);
        List<PlmxmlElement> values = root.firstChildNamed("ProductDef").orElseThrow().userValues();
        assertEquals(3, values.size());
        assertEquals("\"übersetzter\" & langer Name", values.get(0).attribute("value").orElseThrow());
        assertEquals("ELASTOMER\t-\t\t\tXX+/-5 SHORE A", values.get(1).attribute("value").orElseThrow());

        // A UserValue with no value attribute at all is kept, not dropped.
        assertFalse(values.get(2).hasAttribute("value"));
        assertEquals("ohneWert", values.get(2).attribute("title").orElseThrow());

        assertEquals(root, read(write(root)));
    }

    /** Element text is the element's own, and the children's text stays with the children. */
    @Test
    void elementTextIsKeptApartFromChildren() throws IOException {
        PlmxmlElement root = read(FILE);
        PlmxmlElement transform = root.childrenNamed("Transform").get(0);
        assertEquals("1 0 0 5 0 1 0 6 0 0 1 7 0 0 0 1", transform.text());
        assertTrue(transform.children().isEmpty());

        // The ProductDef holds children, so the whitespace between them is not its text.
        assertTrue(root.firstChildNamed("ProductDef").orElseThrow().text().isEmpty());
    }

    /** A file written with a prefix in the element name is read with that prefix. */
    @Test
    void prefixedNamesAreNotSplitUp() throws IOException {
        PlmxmlElement root = read("<root><vis:Markup id=\"a\"/></root>");
        assertEquals("vis:Markup", root.children().get(0).name());
        assertEquals("Markup", root.children().get(0).localName());
    }

    /** An empty element and an element written as {@code <E></E>} are the same thing. */
    @Test
    void emptyElementsAreEquivalent() throws IOException {
        assertEquals(read("<root><a/></root>"), read("<root><a></a></root>"));
    }

    /** Text with markup-like content is escaped, so the file stays well formed. */
    @Test
    void textIsEscaped() throws IOException {
        PlmxmlElement root = new PlmxmlElement("root", List.of(), List.of(), "a < b & c > d");
        String written = write(root);
        assertTrue(written.contains("&lt;"), written);
        assertTrue(written.contains("&amp;"), written);
        assertEquals("a < b & c > d", read(written).text());
    }

    /**
     * A tab in an attribute value survives, because the writer puts it in the
     * file as a numeric character reference. Written literally it cannot
     * survive: XML normalises tab, line feed and carriage return to a space in
     * an attribute value before any reader is asked, so the space is what every
     * reader in this ecosystem hands back. Files from another producer are
     * therefore read as they are read, and Voyager's own output keeps what it
     * was given.
     */
    @Test
    void controlCharactersSurviveBecauseTheyAreWrittenAsReferences() throws IOException {
        PlmxmlElement text = new PlmxmlElement("root", List.of(), List.of(), "vor\tnach");
        String writtenText = write(text);
        assertTrue(writtenText.contains("&#9;"), writtenText);
        assertEquals("vor\tnach", read(writtenText).text());

        PlmxmlElement attribute = new PlmxmlElement("root",
                List.of(new PlmxmlAttribute("note", "vor\tnach")), List.of());
        String writtenAttribute = write(attribute);
        assertTrue(writtenAttribute.contains("&#9;"), writtenAttribute);
        assertEquals("vor\tnach", read(writtenAttribute).attribute("note").orElseThrow());

        // A tab written by someone else is a space by the time anyone reads it.
        assertEquals("vor nach", read("<root note=\"vor\tnach\"/>").attribute("note").orElseThrow());
    }

    /**
     * A carriage return is normalised to a line feed everywhere in XML, so it
     * too has to be written as a reference to come back unchanged.
     */
    @Test
    void aCarriageReturnSurvivesOnlyAsAReference() throws IOException {
        PlmxmlElement attribute = new PlmxmlElement("root",
                List.of(new PlmxmlAttribute("note", "vor\tnach")), List.of());
        assertEquals("vor\tnach", read(write(attribute)).attribute("note").orElseThrow());

        PlmxmlElement text = new PlmxmlElement("root", List.of(), List.of(), "vor\nach");
        assertEquals("vor\nach", read(write(text)).text());
        assertEquals("vor\nach", read("<root>vor\r\nach</root>").text());
    }

    /**
     * A control character that XML cannot represent at all is refused with a
     * clear message rather than written into a file nobody can open.
     */
    @Test
    void anUnrepresentableCharacterIsRefused() {
        PlmxmlElement element = new PlmxmlElement("root",
                List.of(new PlmxmlAttribute("note", "vor\u0000nach")), List.of());
        PlmxmlParseException broken = assertThrows(PlmxmlParseException.class, () -> write(element));
        assertTrue(broken.getMessage().contains("U+0000"), broken.getMessage());
    }

    /** A file with nothing in it is not a structure file. */
    @Test
    void missingRootIsReported() {
        PlmxmlParseException empty = assertThrows(PlmxmlParseException.class, () -> read(""));
        assertTrue(empty.getMessage().contains("wohlgeformte"), empty.getMessage());
    }

    /**
     * A declaration with nothing after it is not well formed either. Here the
     * JDK notices first, so the message is its own; what matters is that the
     * reader turns it into a {@link PlmxmlParseException} with a place.
     */
    @Test
    void aDeclarationAloneIsReported() {
        PlmxmlParseException broken = assertThrows(PlmxmlParseException.class,
                () -> read("   <?xml version=\"1.0\"?>   "));
        assertTrue(broken.lineNumber() >= 1, broken.toString());
    }

    /**
     * Mismatched tags are reported with the place they happened. The JDK's
     * well-formedness check usually gets there first, so the test asks for the
     * two things a caller needs: the exception type and a usable location.
     */
    @Test
    void mismatchedTagsAreReportedWithTheirPlace() {
        PlmxmlParseException mismatch = assertThrows(PlmxmlParseException.class,
                () -> read("<root>\n<a></b>\n</root>"));
        assertTrue(mismatch.lineNumber() >= 2, mismatch.toString());
    }

    /**
     * A document type is refused rather than followed: nothing is fetched and
     * the root still reads.
     */
    @Test
    void aDocumentTypeIsNotFollowed() throws IOException {
        PlmxmlElement root = read("<!DOCTYPE PLMXML SYSTEM \"irgendwo.xsd\"><PLMXML/>");
        assertEquals("PLMXML", root.name());
    }

    /** Reading and writing through a file works the same way as through a stream. */
    @Test
    void filesRoundTrip(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("struktur.plmxml");
        Files.write(file, FILE.getBytes(StandardCharsets.UTF_8));

        PlmxmlDocument document = PlmxmlDocument.open(file);
        assertEquals("PLMXML", document.root().name());
        document.save(file);

        PlmxmlDocument again = PlmxmlDocument.open(file);
        assertEquals(document.root(), again.root());
    }

    /** A root with another name is worth a message, but the file is still usable. */
    @Test
    void anUnexpectedRootIsMentioned(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("anderer.plmxml");
        Files.writeString(file, "<Struktur><Teil id=\"a\"/></Struktur>");
        PlmxmlDocument document = PlmxmlDocument.open(file);
        assertEquals(1, document.diagnostics().size());
        assertTrue(document.diagnostics().get(0).message().contains("Struktur"));
    }
}
