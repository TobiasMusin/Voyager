package io.github.tomusin.voyager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.codec.DualVFMeshTopologyDecoder;
import io.github.tomusin.voyager.datastructures.TreeNode;
import io.github.tomusin.voyager.readers.JTReader;

class DualVFMeshTopologyDecoderTest {

    @Test
    void exampleBlockReconstructsTwelveCubeTriangles() {
        JTReader reader = new JTReader();
        reader.startReading(Path.of("src", "main", "resources", "example_block_jt10.3.jt").toAbsolutePath());

        TreeNode shapeNode = reader.getTreeNodeMap().get(8);
        float[][] coordinates = shapeNode.getVertexCoordinates();
        int[] indices = shapeNode.getTriangleIndices();

        assertNotNull(coordinates);
        assertEquals(8, coordinates[0].length);
        assertNotNull(indices);
        assertEquals(36, indices.length);
        for (int index : indices) assertTrue(index >= 0 && index < coordinates[0].length);

        Map<String, Integer> edgeUseCount = new HashMap<>();
        for (int index = 0; index < indices.length; index += 3) {
            countEdge(edgeUseCount, indices[index], indices[index + 1]);
            countEdge(edgeUseCount, indices[index + 1], indices[index + 2]);
            countEdge(edgeUseCount, indices[index + 2], indices[index]);
        }
        assertEquals(18, edgeUseCount.size());
        assertTrue(edgeUseCount.values().stream().allMatch(count -> count == 2));
    }

    @Test
    void exampleBlockCornersMatchTrianglesAndIndexTheNormalArray() {
        JTReader reader = new JTReader();
        reader.startReading(Path.of("src", "main", "resources", "example_block_jt10.3.jt").toAbsolutePath());

        TreeNode shapeNode = reader.getTreeNodeMap().get(8);
        int[] triangles = shapeNode.getTriangleIndices();
        DualVFMeshTopologyDecoder.CornerIndices corners = shapeNode.getCornerIndices();
        float[][] normals = shapeNode.getVertexNormals();

        assertNotNull(corners);
        assertEquals(triangles.length, corners.vertexIndices().length);
        assertEquals(corners.vertexIndices().length, corners.normalIndices().length);
        assertNotNull(normals);
        assertEquals(3, normals.length);

        for (int normalIndex : corners.normalIndices()) {
            assertTrue(normalIndex >= 0 && normalIndex < normals[0].length,
                    "normal index " + normalIndex + " outside the " + normals[0].length + " authored normals");
        }

        // The corner walk visits the same faces as the fan triangulation, so the
        // multiset of corner triples must equal the multiset of triangles.
        Map<String, Integer> cornerFaces = new HashMap<>();
        for (int corner = 0; corner < corners.vertexIndices().length; corner += 3) {
            countFace(cornerFaces, corners.vertexIndices(), corner);
        }
        Map<String, Integer> triangleFaces = new HashMap<>();
        for (int index = 0; index < triangles.length; index += 3) {
            countFace(triangleFaces, triangles, index);
        }
        assertEquals(triangleFaces, cornerFaces);
    }

    private static void countFace(Map<String, Integer> counts, int[] indices, int offset) {
        int[] face = {indices[offset], indices[offset + 1], indices[offset + 2]};
        java.util.Arrays.sort(face);
        counts.merge(face[0] + ":" + face[1] + ":" + face[2], 1, Integer::sum);
    }

    private static void countEdge(Map<String, Integer> counts, int first, int second) {
        String edge = Math.min(first, second) + ":" + Math.max(first, second);
        counts.merge(edge, 1, Integer::sum);
    }

    @Test
    void nistCtcFixtureCompletesDualFaceRingTraversal() {
        Path fixture = Path.of("src", "main", "resources", "10.6", "nist_ctc_01_asme1_ap203.jt");
        assumeTrue(Files.isRegularFile(fixture), "NIST CTC fixture is not included in the repository");
        JTReader reader = new JTReader();
        reader.startReading(fixture.toAbsolutePath());

        for (TreeNode node : reader.getTreeNodeMap().values()) {
            float[][] coordinates = node.getVertexCoordinates();
            if (coordinates != null && coordinates.length >= 3 && coordinates[0].length >= 3) {
                int[] indices = node.getTriangleIndices();
                assertNotNull(indices);
                assertTrue(indices.length >= 3 && indices.length % 3 == 0);
                return;
            }
        }
        throw new AssertionError("Expected a geometry node in the NIST CTC fixture");
    }
}