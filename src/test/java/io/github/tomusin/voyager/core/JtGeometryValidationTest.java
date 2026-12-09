package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.geometry.GeometryCodec;
import io.github.tomusin.voyager.core.geometry.MeshView;
import io.github.tomusin.voyager.core.geometry.PrimitiveTopology;

/**
 * Geometry validation: the rule itself, and the diagnostics the snapshot raises when it rejects a
 * mesh. The rule is the one the viewer already applied per draw, so a rejected mesh is one that
 * would have been dropped there too.
 */
class JtGeometryValidationTest {

    private static final Path EXAMPLE = Path.of("src/main/resources/example_block_jt10.3.jt");

    private static MemorySegment planar(Arena arena, float[] values) {
        if (values == null) {
            return GeometryCodec.NULL;
        }
        MemorySegment segment = arena.allocate((long) values.length * Float.BYTES, Float.BYTES);
        segment.copyFrom(MemorySegment.ofArray(values));
        return segment;
    }

    /** Mesh with {@code vertexCount} vertices, planar positions and a raw triangle stream. */
    private static MeshView mesh(Arena arena, float[] planarPositions, int vertexCount, int[] triangles) {
        return new MeshView(PrimitiveTopology.TRIANGLES, vertexCount, 3, 0,
                planar(arena, planarPositions), GeometryCodec.NULL,
                GeometryCodec.putInts(arena, triangles), GeometryCodec.NULL, GeometryCodec.NULL);
    }

    @Test
    void soundMeshIsAccepted() {
        try (Arena arena = Arena.ofConfined()) {
            float[] positions = {
                    0f, 1f, 0f, // x
                    0f, 0f, 1f, // y
                    0f, 0f, 0f, // z
            };
            assertNull(GeometryValidator.rejectionReason(mesh(arena, positions, 3, new int[] {0, 1, 2})));
        }
    }

    @Test
    void missingPositionsAreRejected() {
        try (Arena arena = Arena.ofConfined()) {
            assertEquals("position stream is missing or shorter than three components",
                    GeometryValidator.rejectionReason(mesh(arena, null, 0, null)));
        }
    }

    @Test
    void triangleStreamMustBeNonEmptyAndDivisibleByThree() {
        try (Arena arena = Arena.ofConfined()) {
            float[] positions = {0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f};
            assertEquals("triangle stream is empty",
                    GeometryValidator.rejectionReason(mesh(arena, positions, 3, null)));
            assertEquals("triangle stream holds 4 indices, not a multiple of 3",
                    GeometryValidator.rejectionReason(mesh(arena, positions, 3, new int[] {0, 1, 2, 0})));
        }
    }

    @Test
    void nonFinitePositionsAndOutOfRangeIndicesAreRejected() {
        try (Arena arena = Arena.ofConfined()) {
            float[] notFinite = {
                    Float.NaN, 1f, 0f,
                    0f, 0f, 1f,
                    0f, 0f, 0f,
            };
            assertEquals("vertex 0 has a non-finite coordinate",
                    GeometryValidator.rejectionReason(mesh(arena, notFinite, 3, new int[] {0, 1, 2})));

            float[] positions = {0f, 1f, 0f, 0f, 0f, 1f, 0f, 0f, 0f};
            assertEquals("triangle index 7 is outside the 3 decoded vertices",
                    GeometryValidator.rejectionReason(mesh(arena, positions, 3, new int[] {0, 1, 7})));
        }
    }

    @Test
    void nothingInTheExampleIsRejectedByDefault() throws Exception {
        assertTrue(Files.exists(EXAMPLE), "example fixture missing");
        try (JtSnapshot snapshot = JtFile.open(EXAMPLE)) {
            for (Diagnostic diagnostic : snapshot.diagnostics()) {
                assertTrue(diagnostic.severity() != Diagnostic.Severity.ERROR,
                        "unexpected error: " + diagnostic);
            }
            assertTrue(snapshot.geometryCount() > 0, "example should carry geometry");
        }
    }

    @Test
    void strictOffKeepsEveryMeshThatStrictModeKeeps() throws Exception {
        JtReadOptions lenient = JtReadOptions.defaults().withStrictGeometry(false);
        try (JtSnapshot strict = JtFile.open(EXAMPLE);
                JtSnapshot loose = JtFile.open(EXAMPLE, lenient)) {
            assertEquals(strict.geometryCount(), loose.geometryCount());
            assertEquals(strict.nodeCount(), loose.nodeCount());
        }
    }
}
