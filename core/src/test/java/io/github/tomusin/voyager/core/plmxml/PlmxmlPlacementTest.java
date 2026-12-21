package io.github.tomusin.voyager.core.plmxml;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.Matrix4x4f;

/**
 * The placement conversion at the file boundary.
 *
 * <p>A structure file states where a part sits in the world of the file.
 * Voyager stores where it sits relative to its parent, so that moving a parent
 * carries its children. The two have to agree, which means the conversion has
 * to be exact: an error here puts every part in the wrong place and nothing
 * looks obviously broken.
 *
 * <p>The tree in these files is not nesting. An instance points at a part with
 * {@code partRef} and the part lists its children in {@code instanceRefs}, so
 * the fixtures are written that way.
 */
class PlmxmlPlacementTest {

    /** Opens a document from text, because a document is opened from a path. */
    private static PlmxmlDocument document(String text) throws IOException {
        Path file = Files.createTempFile("voyager-struktur", ".plmxml");
        Files.writeString(file, text, StandardCharsets.UTF_8);
        try {
            return PlmxmlDocument.open(file);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static String matrix(Matrix4x4f m) {
        return PlmxmlTransforms.matrixText(m);
    }

    private static void assertMatrixEquals(Matrix4x4f expected, Matrix4x4f actual, float tolerance) {
        for (int i = 0; i < 16; i++) {
            assertEquals(expected.storage()[i], actual.storage()[i], tolerance,
                    "Komponente " + i + " weicht ab");
        }
    }

    /** The root instance has no parent, so its global and local placements agree. */
    @Test
    void theRootInstanceIsItsOwnParent() throws IOException {
        PlmxmlDocument document = document("""
                <PLMXML>
                  <ProductDef id="p">
                    <InstanceGraph rootRefs="w">
                      <ProductInstance id="w" name="Ganzes" partRef="ansicht"/>
                    </InstanceGraph>
                    <ProductRevisionView id="ansicht"/>
                  </ProductDef>
                </PLMXML>
                """);

        List<PlmxmlPlacement> placements = document.placements();
        assertEquals(1, placements.size());
        PlmxmlPlacement root = placements.get(0);
        assertEquals("w", root.instanceId());
        assertNull(root.parentId());
        assertEquals(Matrix4x4f.IDENTITY, root.global());
        assertTrue(root.isUsable());
    }

    /**
     * A child under a turned parent: the local placement is what has to be
     * applied to the parent's global placement to land on the child's.
     */
    @Test
    void aChildIsPlacedRelativeToItsParent() throws IOException {
        Matrix4x4f parent = Matrix4x4f.translation(10, 0, 0).multiply(Matrix4x4f.rotationY(90.0f));
        Matrix4x4f child = Matrix4x4f.translation(10, 20, 30);

        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="w">
                    <ProductInstance id="w" partRef="ganzes" partGlobalMatrix="%1$s"/>
                    <ProductInstance id="k" partRef="welle" partGlobalMatrix="%2$s"/>
                    <ProductRevisionView id="ganzes" instanceRefs="k"/>
                    <ProductRevisionView id="welle"/>
                  </InstanceGraph>
                </PLMXML>
                """.formatted(matrix(parent), matrix(child)));

        List<PlmxmlPlacement> placements = document.placements();
        assertEquals(List.of("w", "k"),
                placements.stream().map(PlmxmlPlacement::instanceId).toList());

        PlmxmlPlacement childPlacement = placements.get(1);
        assertEquals("w", childPlacement.parentId());
        assertMatrixEquals(child, childPlacement.global(), 1e-5f);
        assertMatrixEquals(child, parent.multiply(childPlacement.local()), 1e-5f);
    }

    /**
     * Nesting three deep: each level is relative to the one above it, not to the
     * file's world, so moving the top carries everything below it.
     */
    @Test
    void nestingIsRelativeOneLevelAtATime() throws IOException {
        Matrix4x4f top = Matrix4x4f.translation(100, 0, 0);
        Matrix4x4f middle = Matrix4x4f.translation(100, 50, 0).multiply(Matrix4x4f.rotationZ(30.0f));
        Matrix4x4f bottom = Matrix4x4f.translation(1, 2, 3);

        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <ProductInstance id="a" partRef="pa" partGlobalMatrix="%1$s"/>
                    <ProductInstance id="b" partRef="pb" partGlobalMatrix="%2$s"/>
                    <ProductInstance id="c" partRef="pc" partGlobalMatrix="%3$s"/>
                    <ProductRevisionView id="pa" instanceRefs="b"/>
                    <ProductRevisionView id="pb" instanceRefs="c"/>
                    <ProductRevisionView id="pc"/>
                  </InstanceGraph>
                </PLMXML>
                """.formatted(matrix(top), matrix(middle), matrix(bottom)));

        List<PlmxmlPlacement> placements = document.placements();
        assertEquals(List.of("a", "b", "c"),
                placements.stream().map(PlmxmlPlacement::instanceId).toList());
        assertNull(placements.get(0).parentId());
        assertEquals(List.of("a", "b"),
                placements.stream().skip(1).map(PlmxmlPlacement::parentId).toList());

        Matrix4x4f rebuilt = top
                .multiply(placements.get(1).local())
                .multiply(placements.get(2).local());
        assertMatrixEquals(bottom, rebuilt, 1e-4f);
    }

    /**
     * When the file gives only a local transform, the global one is the parent's
     * with it applied, and the local one is the transform itself.
     */
    @Test
    void aLocalTransformAloneIsUsed() throws IOException {
        Matrix4x4f parent = Matrix4x4f.translation(7, 8, 9);
        Matrix4x4f local = Matrix4x4f.translation(1, 2, 3);

        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <ProductInstance id="a" partRef="pa" partGlobalMatrix="%1$s"/>
                    <ProductInstance id="b" partRef="pb" childTransform="%2$s"/>
                    <ProductRevisionView id="pa" instanceRefs="b"/>
                    <ProductRevisionView id="pb"/>
                  </InstanceGraph>
                </PLMXML>
                """.formatted(matrix(parent), matrix(local)));

        PlmxmlPlacement child = document.placements().get(1);
        assertEquals(local, child.local());
        assertMatrixEquals(parent.multiply(local), child.global(), 1e-6f);
    }

    /**
     * A file can state the placement in a {@code Transform} child of the instance instead of an
     * attribute. Some writers do exactly this and name no world matrix anywhere, so the
     * element is the placement relative to the parent.
     */
    @Test
    void anInstanceTransformElementIsUsed() throws IOException {
        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <Instance id="a" partRef="pa"/>
                    <Instance id="b" partRef="pb">
                      <UserData><UserValue title="sourceKey" value="k"/></UserData>
                      <Transform>1.0 0.0 0.0 0.0 0.0 1.0 0.0 0.0 0.0 0.0 1.0 0.0 3.36 0.29 0.24 1.0</Transform>
                    </Instance>
                    <ProductRevisionView id="pa" instanceRefs="b"/>
                    <ProductRevisionView id="pb"/>
                  </InstanceGraph>
                </PLMXML>
                """);

        PlmxmlPlacement child = document.placements().get(1);
        assertMatrixEquals(Matrix4x4f.translation(3.36f, 0.29f, 0.24f), child.local(), 1e-6f);
        assertMatrixEquals(Matrix4x4f.translation(3.36f, 0.29f, 0.24f), child.global(), 1e-6f);
    }

    /**
     * The element belongs to the parent the way a {@code childTransform} does: under a turned
     * parent it turns with it, so a moved parent still carries its children.
     */
    @Test
    void anInstanceTransformElementIsRelativeToTheParent() throws IOException {
        Matrix4x4f parent = Matrix4x4f.translation(0, 0, 2).multiply(
                Matrix4x4f.rotationY((float) Math.toRadians(90)));
        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <Instance id="a" partRef="pa" partGlobalMatrix="%1$s"/>
                    <Instance id="b" partRef="pb">
                      <Transform>1 0 0 0 0 1 0 0 0 0 1 0 1 2 3 1</Transform>
                    </Instance>
                    <ProductRevisionView id="pa" instanceRefs="b"/>
                    <ProductRevisionView id="pb"/>
                  </InstanceGraph>
                </PLMXML>
                """.formatted(matrix(parent)));

        PlmxmlPlacement child = document.placements().get(1);
        Matrix4x4f local = Matrix4x4f.translation(1, 2, 3);
        assertMatrixEquals(local, child.local(), 1e-5f);
        assertMatrixEquals(parent.multiply(local), child.global(), 1e-5f);
    }

    /**
     * A world matrix stays the binding statement even when the file also carries a
     * {@code Transform} element, and unusable numbers in the element must not move the part
     * anywhere: it sits at its parent, which is what a file without the element would do.
     */
    @Test
    void aGlobalMatrixOutranksATransformElementAndBrokenNumbersMoveNothing() throws IOException {
        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <Instance id="a" partRef="pa"/>
                    <Instance id="b" partRef="pb" partGlobalMatrix="%1$s">
                      <Transform>1 0 0 0 0 1 0 0 0 0 1 0 999 999 999 1</Transform>
                    </Instance>
                    <Instance id="c" partRef="pc">
                      <Transform>keine Zahlen</Transform>
                    </Instance>
                    <ProductRevisionView id="pa" instanceRefs="b c"/>
                    <ProductRevisionView id="pb"/>
                    <ProductRevisionView id="pc"/>
                  </InstanceGraph>
                </PLMXML>
                """.formatted(matrix(Matrix4x4f.translation(1, 2, 3))));

        List<PlmxmlPlacement> placements = document.placements();
        assertMatrixEquals(Matrix4x4f.translation(1, 2, 3), placements.get(1).local(), 1e-6f);
        assertEquals(Matrix4x4f.IDENTITY, placements.get(2).local());
    }

    /**
     * When the file gives both, the global one wins and the local one is
     * ignored. Two statements that disagree must not average into a third
     * position nobody wrote.
     */
    @Test
    void theGlobalMatrixWins() throws IOException {
        Matrix4x4f global = Matrix4x4f.translation(1, 0, 0);
        Matrix4x4f contradicting = Matrix4x4f.translation(999, 999, 999);

        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <ProductInstance id="a" partRef="pa"/>
                    <ProductInstance id="b" partRef="pb" partGlobalMatrix="%1$s" childTransform="%2$s"/>
                    <ProductRevisionView id="pa" instanceRefs="b"/>
                    <ProductRevisionView id="pb"/>
                  </InstanceGraph>
                </PLMXML>
                """.formatted(matrix(global), matrix(contradicting)));

        PlmxmlPlacement child = document.placements().get(1);
        assertEquals(global, child.global());
        assertEquals(global, child.local());
    }

    /** An instance with no matrix at all sits where its parent sits. */
    @Test
    void noMatrixMeansNoMove() throws IOException {
        Matrix4x4f parent = Matrix4x4f.translation(4, 5, 6);
        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <ProductInstance id="a" partRef="pa" partGlobalMatrix="%1$s"/>
                    <ProductInstance id="b" partRef="pb"/>
                    <ProductRevisionView id="pa" instanceRefs="b"/>
                    <ProductRevisionView id="pb"/>
                  </InstanceGraph>
                </PLMXML>
                """.formatted(matrix(parent)));

        List<PlmxmlPlacement> placements = document.placements();
        assertEquals(parent, placements.get(1).global());
        assertEquals(Matrix4x4f.IDENTITY, placements.get(1).local());
    }

    /**
     * A flattened parent has no inverse, so the relative placement cannot be
     * derived. The global matrix is still reported and the reason travels with
     * it, rather than a near-inverse quietly putting the part somewhere else.
     */
    @Test
    void aDegenerateParentIsReportedNotGuessedAt() throws IOException {
        Matrix4x4f flattened = new Matrix4x4f(1, 0, 0, 0, 0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1);
        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <ProductInstance id="a" partRef="pa" partGlobalMatrix="%1$s"/>
                    <ProductInstance id="b" partRef="pb" partGlobalMatrix="%2$s"/>
                    <ProductRevisionView id="pa" instanceRefs="b"/>
                    <ProductRevisionView id="pb"/>
                  </InstanceGraph>
                </PLMXML>
                """.formatted(matrix(flattened), matrix(Matrix4x4f.translation(1, 2, 3))));

        PlmxmlPlacement child = document.placements().get(1);
        assertTrue(!child.isUsable());
        assertTrue(child.problem().contains("entartet"), child.problem());
        assertEquals(Matrix4x4f.translation(1, 2, 3), child.global());
    }

    /** An unreadable matrix is skipped rather than turned into the identity. */
    @Test
    void anUnreadableMatrixIsSkipped() throws IOException {
        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <ProductInstance id="a" partGlobalMatrix="1,0,0,x,0,1,0,0,0,0,1,0,0,0,0,1,"/>
                  </InstanceGraph>
                </PLMXML>
                """);

        PlmxmlPlacement only = document.placements().get(0);
        assertEquals(Matrix4x4f.IDENTITY, only.global());
        assertTrue(only.isUsable());
    }

    /** A part that names an instance the file never defines is skipped, not fatal. */
    @Test
    void aDanglingReferenceDoesNotLoseTheRest() throws IOException {
        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <ProductInstance id="a" partRef="pa"/>
                    <ProductInstance id="b" partRef="pb"/>
                    <ProductRevisionView id="pa" instanceRefs="fehlt b"/>
                    <ProductRevisionView id="pb"/>
                  </InstanceGraph>
                </PLMXML>
                """);
        assertEquals(List.of("a", "b"),
                document.placements().stream().map(PlmxmlPlacement::instanceId).toList());
    }

    /**
     * A reference cycle must not hang. Each instance is placed once, at the
     * first place the tree reaches it.
     */
    @Test
    void aCycleDoesNotHang() throws IOException {
        PlmxmlDocument document = document("""
                <PLMXML>
                  <InstanceGraph rootRefs="a">
                    <ProductInstance id="a" partRef="pa"/>
                    <ProductInstance id="b" partRef="pb"/>
                    <ProductRevisionView id="pa" instanceRefs="b"/>
                    <ProductRevisionView id="pb" instanceRefs="a"/>
                  </InstanceGraph>
                </PLMXML>
                """);
        assertEquals(List.of("a", "b"),
                document.placements().stream().map(PlmxmlPlacement::instanceId).toList());
    }

    /** Instances and parts are found wherever they sit, and in file order. */
    @Test
    void instancesAreFoundInFileOrder() throws IOException {
        PlmxmlDocument document = document("""
                <PLMXML>
                  <ProductDef id="d1"><InstanceGraph><ProductInstance id="a"/></InstanceGraph></ProductDef>
                  <ProductDef id="d2"><InstanceGraph><ProductInstance id="b"/><ProductInstance id="c"/></InstanceGraph></ProductDef>
                  <ProductRevisionView id="p1" instanceRefs="a"/>
                  <Part id="p2" instanceRefs="b c"/>
                </PLMXML>
                """);
        assertEquals(List.of("a", "b", "c"),
                document.instances().stream().map(e -> e.attribute("id").orElse("")).toList());
        assertEquals(List.of("p1", "p2"),
                document.parts().stream().map(e -> e.attribute("id").orElse("")).toList());
    }

    /**
     * Some files name their instances {@code Instance} instead of
     * {@code ProductInstance}. Both are the same thing, so both are collected,
     * and the tree is still followed through the part's {@code instanceRefs}.
     */
    @Test
    void plainInstancesAreCollectedAndWalked() throws IOException {
        PlmxmlDocument document = document("""
                <PLMXML>
                  <ProductDef id="d1">
                    <InstanceGraph rootRefs="rootNode"/>
                    <ProductRevisionView id="rev" instanceRefs="i1 i2"/>
                    <ProductInstance id="rootNode" partRef="rev"/>
                    <Instance id="i1" partRef="part1"/>
                    <Part id="part1"/>
                    <Instance id="i2" partRef="part2" partGlobalMatrix="1 0 0 0 0 1 0 0 0 0 1 0 3 4 5 1,"/>
                    <Part id="part2"/>
                  </ProductDef>
                </PLMXML>
                """);
        assertEquals(List.of("rootNode", "i1", "i2"),
                document.instances().stream().map(e -> e.attribute("id").orElse("")).toList());
        List<PlmxmlPlacement> placements = document.placements();
        assertEquals(3, placements.size());
        assertEquals(List.of("rootNode", "i1", "i2"),
                placements.stream().map(PlmxmlPlacement::instanceId).toList());
        assertNull(placements.get(0).parentId());
        assertEquals(List.of("rootNode", "rootNode"),
                placements.stream().skip(1).map(PlmxmlPlacement::parentId).toList());
        assertMatrixEquals(Matrix4x4f.translation(3, 4, 5), placements.get(2).global(), 1e-5f);
        assertMatrixEquals(Matrix4x4f.translation(3, 4, 5), placements.get(2).local(), 1e-5f);
    }

    /** The {@code <Transform>} element text is read in the file's own order. */
    @Test
    void transformElementsAreRead() throws IOException {
        PlmxmlDocument document = document("""
                <PLMXML>
                  <CompoundRep>
                    <Transform>1 0 0 0 0 1 0 0 0 0 1 0 5 6 7 1</Transform>
                    <Transform>kaputt</Transform>
                  </CompoundRep>
                </PLMXML>
                """);
        assertEquals(List.of(Matrix4x4f.translation(5, 6, 7)), document.transforms());
    }

    /** A document whose root has another name is still read, with a message. */
    @Test
    void aStrangeRootIsStillRead() throws IOException {
        PlmxmlDocument document = document("<Struktur><ProductInstance id=\"a\"/></Struktur>");
        assertEquals(1, document.instances().size());
        assertEquals(1, document.diagnostics().size());
    }

    /** Reading from a stream is what the path overload ends up doing. */
    @Test
    void readingFromAStreamWorks() throws IOException {
        PlmxmlElement root = PlmxmlReader.read(
                new ByteArrayInputStream("<PLMXML/>".getBytes(StandardCharsets.UTF_8)));
        assertEquals("PLMXML", root.name());
    }
}
