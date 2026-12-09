package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;



class ShapeLODLinkingTest {

    @Test
    void shapeLodSegmentLinksToReferencingShapeNode() {
        JtReader reader = new JtReader();
        reader.startReading(Path.of("src", "main", "resources", "example_block_jt10.3.jt").toAbsolutePath());

        assertNotNull(reader.getTreeNodeMap().get(8).getLodGeometry());
        assertFalse(reader.getTreeNodeMap().get(0).hasGeometry());
    }
}