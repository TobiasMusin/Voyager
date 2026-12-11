package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.geometry.MeshView;


class DualVFMeshTopologyDecoderTest {

    @Test
    void exampleBlockReconstructsTwelveCubeTriangles() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(Path.of("src", "main", "resources", "example_block_jt10.3.jt"))) {
            MeshView mesh = snapshot.byObjectId(8).mesh();
            assertNotNull(mesh);
            assertEquals(8, mesh.vertexCount());
            assertEquals(36, mesh.triangleCount());
            for (int index = 0; index < mesh.triangleCount(); index++) {
                int vertex = mesh.triangle(index);
                assertTrue(vertex >= 0 && vertex < mesh.vertexCount());
            }

            Map<String, Integer> edgeUseCount = new HashMap<>();
            for (int index = 0; index < mesh.triangleCount(); index += 3) {
                countEdge(edgeUseCount, mesh.triangle(index), mesh.triangle(index + 1));
                countEdge(edgeUseCount, mesh.triangle(index + 1), mesh.triangle(index + 2));
                countEdge(edgeUseCount, mesh.triangle(index + 2), mesh.triangle(index));
            }
            assertEquals(18, edgeUseCount.size());
            assertTrue(edgeUseCount.values().stream().allMatch(count -> count == 2));
        }
    }

    @Test
    void exampleBlockCornersMatchTrianglesAndIndexTheNormalArray() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(Path.of("src", "main", "resources", "example_block_jt10.3.jt"))) {
            MeshView mesh = snapshot.byObjectId(8).mesh();
            assertNotNull(mesh);
            assertEquals(mesh.triangleCount(), mesh.cornerCount());
            assertTrue(mesh.hasNormals());

            for (int corner = 0; corner < mesh.cornerCount(); corner++) {
                int normalIndex = mesh.cornerNormal(corner);
                assertTrue(normalIndex >= 0 && normalIndex < mesh.normalCount(),
                        "normal index " + normalIndex + " outside the " + mesh.normalCount() + " authored normals");
            }

            // The corner walk visits the same faces as the fan triangulation, so the
            // multiset of corner triples must equal the multiset of triangles.
            Map<String, Integer> cornerFaces = new HashMap<>();
            for (int corner = 0; corner < mesh.cornerCount(); corner += 3) {
                countFace(cornerFaces, mesh.corner(corner), mesh.corner(corner + 1), mesh.corner(corner + 2));
            }
            Map<String, Integer> triangleFaces = new HashMap<>();
            for (int triangle = 0; triangle < mesh.triangleCount(); triangle += 3) {
                countFace(triangleFaces, mesh.triangle(triangle), mesh.triangle(triangle + 1),
                        mesh.triangle(triangle + 2));
            }
            assertEquals(triangleFaces, cornerFaces);
        }
    }

    private static void countFace(Map<String, Integer> counts, int first, int second, int third) {
        int[] face = {first, second, third};
        java.util.Arrays.sort(face);
        counts.merge(face[0] + ":" + face[1] + ":" + face[2], 1, Integer::sum);
    }

    private static void countEdge(Map<String, Integer> counts, int first, int second) {
        String edge = Math.min(first, second) + ":" + Math.max(first, second);
        counts.merge(edge, 1, Integer::sum);
    }

    @Test
    void nistCtcFixtureCompletesDualFaceRingTraversal() throws IOException {
        Path fixture = Path.of("src", "main", "resources", "10.6", "nist_ctc_01_asme1_ap203.jt");
        assumeTrue(Files.isRegularFile(fixture), "NIST CTC fixture is not included in the repository");
        try (JtSnapshot snapshot = JtFile.open(fixture)) {
            for (NodeHandle node : snapshot.nodes()) {
                if (!node.hasGeometry()) {
                    continue;
                }
                MeshView mesh = node.mesh();
                if (mesh != null && mesh.hasPositions() && mesh.vertexCount() >= 3) {
                    assertTrue(mesh.triangleCount() >= 3 && mesh.triangleCount() % 3 == 0);
                    return;
                }
            }
        }
        throw new AssertionError("Expected a geometry node in the NIST CTC fixture");
    }
}
