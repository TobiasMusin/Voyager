package io.github.tomusin.voyager.core.plmxml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.github.tomusin.voyager.core.NodeShading;

/**
 * The materials a product stores beside its structure.
 *
 * <p>A workspace can keep each material in its own {@code MaterialDescription.plmxml}, with a diffuse
 * with a diffuse colour, an ambient, a specular, an emissive and a shininess. Voyager used to read
 * the diffuse colour out of the JT file and invent the rest, which is why a part that looks matte in
 * glossy here. The fixtures below are hand-written, but they carry the awkward shapes the real files
 * shipped on the machine, so a reader that drops a factor cannot pass.</p>
 */
class MaterialLibraryTest {

    /**
     * A material as a visualization tool writes it. The shininess of 0.09 is the awkward one: it is a
     * Visualization 14.3.0. The shininess of 0.09 is the awkward one: it is a fraction, not an exponent.
     */
    private static final String BLUE_MATT = """
            <?xml version="1.0" encoding="utf-8"?>
            <PLMXML xmlns="http://www.plmxml.org/Schemas/PLMXMLSchema"
             xmlns:vis="urn:example:vis"
             time="7:25:47" schemaVersion="6" author="a viewer" date="2024-03-01">
            <ProductDef id="id1">
            <Material id="id34" name="Farbig_Blau_Material Matt" diffuse="0.7021475434303284 0.7323002815246582 0.761904776096344" shininess="0.09000000357627869" ambient="0 0.2000000029802322 0.4000000059604645" emissive="0 0 0" specular="0.1269841343164444 0.1269841343164444 0.1269841343164444">
            <vis:ExtendedMaterial id="id3" clsid="{50732EE9-921B-4983-A3D8-84C94565B9BA}" overrideVertexColors="true" forceAccumulation="false" reflectivity="0.25" shadingModel="Gouraud"></vis:ExtendedMaterial>
            <vis:ExternalData id="id2" name="Annotations" clsid="{479E8B02-FEB4-4EAA-B881-F0527B02635F}">
            <vis:ExternalDataProperty title="selected" type="boolean" value="True"></vis:ExternalDataProperty>
            <vis:ExternalDataProperty title="transparencySpan" type="reals" value="2 2 2 2 100 "></vis:ExternalDataProperty>
            </vis:ExternalData></Material></ProductDef></PLMXML>
            """;

    /** Two materials in one file, one of them without a name. */
    private static final String TWO_MATERIALS = """
            <?xml version="1.0" encoding="utf-8"?>
            <PLMXML xmlns="http://www.plmxml.org/Schemas/PLMXMLSchema" xmlns:vis="urn:example:vis">
            <ProductDef id="id1">
            <Material id="id7" name="REMOVE" diffuse="1 0 0" shininess="0.42" ambient="1 0 0" emissive="0 0 0" specular="1 1 1">
            <vis:ExtendedMaterial id="id5" shadingModel="Gouraud"></vis:ExtendedMaterial></Material>
            <Material id="id9" diffuse="0.26 0.43 0.97" shininess="0.3" ambient="0.12 0.2 0.46" emissive="0 0 0" specular="0.41 0.41 0.41">
            <vis:ExtendedMaterial id="id8" shadingModel="Phong"></vis:ExtendedMaterial></Material></ProductDef></PLMXML>
            """;

    @Test
    void theColoursTheLibraryStatesReachTheEntry() {
        MaterialLibrary library = MaterialLibrary.of(BLUE_MATT);

        assertEquals(1, library.entries().size(), "the library did not find the material it was handed");
        MaterialLibrary.Entry entry = library.entries().get(0);
        assertEquals("id34", entry.id());
        assertEquals("Farbig_Blau_Material Matt", entry.name());
        assertEquals("Gouraud", entry.shadingModel(), "the shading model beside the material was dropped");

        assertEquals(0.7021475f, entry.material().red(), 1e-6f);
        assertEquals(0.7323003f, entry.material().green(), 1e-6f);
        assertEquals(0.7619048f, entry.material().blue(), 1e-6f);
        assertEquals(1.0f, entry.material().alpha(), 1e-6f, "a material with no alpha stated became see-through");

        assertTrue(entry.hasShading(), "the reflection the library states was thrown away");
        NodeShading shading = entry.shading();
        assertEquals(0.0f, shading.ambientR(), 1e-6f);
        assertEquals(0.2f, shading.ambientG(), 1e-6f);
        assertEquals(0.4f, shading.ambientB(), 1e-6f);
        assertEquals(0.1269841f, shading.specularR(), 1e-6f);
        assertEquals(0.0f, shading.emissionG(), 1e-6f);
    }

    /**
     * The shininess in these files is the fraction the fixed-function pipeline took, not the exponent a
     * shader wants: 0.09 of 128 is a highlight of about eleven, which is a broad, soft sheen. Read as an
     * exponent it would be a tenth of a pixel of gloss, and the part would look like painted wood.
     */
    @Test
    void aFractionalShininessBecomesTheExponentTheShaderWants() {
        MaterialLibrary.Entry entry = MaterialLibrary.of(BLUE_MATT).entries().get(0);

        assertEquals(11.52f, entry.shading().shininess(), 1e-3f);
        assertEquals(128.0f, MaterialLibrary.toExponent(1.0f), 1e-4f);
        assertEquals(1.0f, MaterialLibrary.toExponent(0.0f),
                "a shininess of zero would paint the whole surface with the specular colour");
    }

    /** A file that already states an exponent must not be squashed by the conversion. */
    @Test
    void aShininessAlreadyAboveOneIsTakenToBeAnExponent() {
        assertEquals(72.0f, MaterialLibrary.toExponent(72.0f), 1e-4f);
        assertEquals(NodeShading.DEFAULT.shininess(), MaterialLibrary.toExponent(Float.NaN), 1e-4f);
    }

    @Test
    void aFileHoldingSeveralMaterialsKeepsThemInFileOrder() {
        MaterialLibrary library = MaterialLibrary.of(TWO_MATERIALS);

        assertEquals(2, library.entries().size());
        assertEquals("REMOVE", library.entries().get(0).name());
        assertEquals("", library.entries().get(1).name(), "a nameless material became a made-up name");
        assertEquals("Phong", library.entries().get(1).shadingModel());
        assertEquals(0.97f, library.entries().get(1).material().blue(), 1e-6f);
    }

    /** A host addresses materials by the name a person typed, so the lookup has to forgive case and space. */
    @Test
    void aMaterialIsFoundByNameWhateverTheCase() {
        MaterialLibrary library = MaterialLibrary.of(BLUE_MATT);

        assertTrue(library.byName("farbig_blau_material matt").isPresent());
        assertTrue(library.byName("  Farbig_Blau_Material Matt  ").isPresent());
        assertFalse(library.byName("PhantomMAT").isPresent());
        assertFalse(library.byName(null).isPresent());
    }

    /**
     * A library that ships a diffuse colour and nothing else has no reflection to offer. Filling the
     * gaps with a guess is the very thing this reader exists to stop, so the entry says so instead.
     */
    @Test
    void aMaterialStatingOnlyItsColourOffersNoReflection() {
        MaterialLibrary library = MaterialLibrary.of("""
                <PLMXML><ProductDef id="id1">
                <Material id="m1" name="Nur Farbe" diffuse="0.5 0.5 0.5"></Material>
                </ProductDef></PLMXML>
                """);

        MaterialLibrary.Entry entry = library.entries().get(0);
        assertFalse(entry.hasShading(), "a reflection was invented for a file that states none");
        assertEquals(0.5f, entry.material().red(), 1e-6f);
        assertEquals("", entry.shadingModel());
    }

    /** A colour with the wrong number of components is a broken file, not a colour. */
    @Test
    void aBrokenColourFallsBackRatherThanGuessing() {
        MaterialLibrary library = MaterialLibrary.of("""
                <PLMXML><ProductDef id="id1">
                <Material id="m1" name="Kaputt" diffuse="0.5 0.5" ambient="x y z" specular="1 1 1" emissive="0 0 0" shininess="0.5"></Material>
                </ProductDef></PLMXML>
                """);

        MaterialLibrary.Entry entry = library.entries().get(0);
        assertEquals(1, library.entries().size(), "a broken material was dropped from the library entirely");
        assertEquals(io.github.tomusin.voyager.core.NodeMaterial.DEFAULT, entry.material(),
                "a two-component colour was read as a colour");
        assertFalse(entry.hasShading(), "a reflection with an unreadable ambient was half applied");
    }

    /**
     * The schema lets a material sit under a PIR or a Representation rather than straight under the
     * ProductDef, and files in the wild do exactly that. A reader that only looked one level down would
     * report the library as empty and the host would keep drawing made-up gloss with nothing to show it.
     */
    @Test
    void aMaterialNestedAnywhereInTheTreeIsStillFound() {
        MaterialLibrary library = MaterialLibrary.of("""
                <PLMXML><ProductDef id="id1"><StructureManagement id="sm">
                <PIR id="pir1"><Representation id="r1">
                <Material id="m1" name="Tief" diffuse="0.1 0.2 0.3" ambient="0.1 0.1 0.1" specular="0.5 0.5 0.5" emissive="0 0 0" shininess="0.25">
                <vis:ExtendedMaterial xmlns:vis="x" shadingModel="Gouraud"/></Material>
                </Representation></PIR></StructureManagement></ProductDef></PLMXML>
                """);

        assertEquals(1, library.entries().size(), "a nested material was missed");
        assertEquals("Tief", library.entries().get(0).name());
        assertEquals("Gouraud", library.entries().get(0).shadingModel());
    }

    /** A file with no material at all is an empty library, not a failure. */
    @Test
    void aFileWithNoMaterialIsAnEmptyLibrary() {
        MaterialLibrary library = MaterialLibrary.of("<PLMXML><ProductDef id=\"id1\"></ProductDef></PLMXML>");

        assertTrue(library.entries().isEmpty());
        assertTrue(library.first().isEmpty());
        assertFalse(library.byName("irgendwas").isPresent());
    }

    /** The same reader has to work from a file on disk, which is how a host hands one over. */
    @Test
    void aLibraryReadsFromAFileOnDisk(@TempDir Path dir) throws IOException {
        Path file = dir.resolve("MaterialDescription.plmxml");
        Files.writeString(file, BLUE_MATT, StandardCharsets.UTF_8);

        MaterialLibrary library = MaterialLibrary.open(file);

        assertEquals(file, library.file());
        assertNotNull(library.first().orElseThrow().shading());
        assertEquals("Farbig_Blau_Material Matt", library.first().orElseThrow().name());
    }

    /**
     * A host points at its material folder, not at one file. A workspace may keep one subfolder per
     * material, all named {@code MaterialDescription.plmxml}, so the folder has to be walked.
     */
    @Test
    void aFolderOfMaterialFilesBecomesOneLibrary(@TempDir Path root) throws IOException {
        Files.createDirectories(root.resolve("2"));
        Files.createDirectories(root.resolve("3"));
        Files.writeString(root.resolve("2/MaterialDescription.plmxml"), BLUE_MATT, StandardCharsets.UTF_8);
        Files.writeString(root.resolve("3/MaterialDescription.plmxml"), """
                <?xml version="1.0" encoding="utf-8"?>
                <PLMXML><ProductDef id="id1">
                <Material id="id9" name="Rot_Glaenzend" diffuse="0.9 0.1 0.1" shininess="0.8"
                          ambient="0.1 0.1 0.1" emissive="0 0 0" specular="0.9 0.9 0.9"/>
                </ProductDef></PLMXML>
                """, StandardCharsets.UTF_8);
        Files.writeString(root.resolve("Noten.txt"), "keine Bibliothek", StandardCharsets.UTF_8);

        MaterialLibrary library = MaterialLibrary.openDirectory(root);

        assertEquals(2, library.entries().size());
        assertEquals("Farbig_Blau_Material Matt", library.entries().get(0).name());
        assertEquals("Rot_Glaenzend", library.entries().get(1).name());
        assertTrue(library.entries().stream().allMatch(MaterialLibrary.Entry::hasShading));
    }

    @Test
    void aFolderWithoutMaterialFilesIsAnEmptyLibrary(@TempDir Path root) throws IOException {
        assertTrue(MaterialLibrary.openDirectory(root).entries().isEmpty());
    }
}
