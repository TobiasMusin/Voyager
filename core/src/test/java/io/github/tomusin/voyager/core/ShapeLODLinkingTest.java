package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.geometry.GeometryRef;



class ShapeLODLinkingTest {

    @Test
    void shapeLodSegmentLinksToReferencingShapeNode() {
        JtReader reader = new JtReader();
        reader.startReading(Path.of("src", "main", "resources", "example_block_jt10.3.jt").toAbsolutePath());

        assertNotNull(reader.getTreeNodeMap().get(8).getLodGeometry());
        assertFalse(reader.getTreeNodeMap().get(0).hasGeometry());
    }

    /**
     * The same file through the snapshot: each tessellation carries the tier of the shape segment it
     * came from, so a consumer can pick how many of them it wants to see.
     */
    @Test
    void snapshotLabelsEachTessellationWithItsSegmentTier() throws java.io.IOException {
        Path file = Path.of("src", "main", "resources", "example_block_jt10.3.jt").toAbsolutePath();
        try (JtSnapshot snapshot = JtFile.open(file)) {
            assertEquals(0, snapshot.byObjectId(8).lodTier());
            assertEquals(1, snapshot.byObjectId(10).lodTier());
            assertEquals(2, snapshot.byObjectId(12).lodTier());
            assertEquals(GeometryRef.TIER_NONE, snapshot.byObjectId(0).lodTier());

            assertEquals(1, snapshot.nodes().stream().filter(node -> node.lodTier() == 0).count());
            assertEquals(3, snapshot.geometryCount());
        }
    }
}