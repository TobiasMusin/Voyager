package io.github.tomusin.voyager.viewer.render;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ServiceLoader;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.render.GraphicsSurface;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.RendererFactory;
import io.github.tomusin.voyager.core.render.RendererHandle;

/**
 * The seam an embedding host uses. Nothing here reaches a driver: a handle is built before the host's
 * widget has a context, so construction, scene identity and shutdown have to work with no GL at all.
 */
class RendererFactoryTest {

    private static final Path FIXTURE = Path.of("..", "core", "src", "main", "resources", "9.5",
            "CoffeeMaker.jt").toAbsolutePath().normalize();

    @BeforeAll
    static void fixtureIsShippedWithTheCoreArtifact() {
        assertTrue(Files.isRegularFile(FIXTURE), "missing " + FIXTURE);
    }

    /** A surface that never gets a context, standing in for a widget that is not realized yet. */
    private static final GraphicsSurface UNREALIZED = new GraphicsSurface() {
        @Override
        public int width() {
            return 0;
        }

        @Override
        public int height() {
            return 0;
        }

        @Override
        public void present() {
        }

        @Override
        public void close() {
        }
    };

    @Test
    void theViewerContributesAFactoryThroughServiceLoader() {
        List<RendererFactory> found = ServiceLoader.load(RendererFactory.class).stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        assertTrue(found.stream().anyMatch(ViewerRendererFactory.class::isInstance),
                "no RendererFactory on the path: " + found);
    }

    @Test
    void aHandleBindsOneSceneAndOneSurfaceWithoutTouchingTheDriver() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            RendererFactory factory = new ViewerRendererFactory();
            try (RendererHandle handle = factory.create(scene, UNREALIZED)) {
                assertSame(scene, handle.scene());
            }
        }
    }

    @Test
    void closingAHandleTwiceIsHarmless() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            RendererHandle handle = new ViewerRendererFactory().create(scene, UNREALIZED);
            handle.close();
            handle.close();
        }
    }

    /**
     * A host wires its buttons before its first paint, so a fit asked for too early must be ignored
     * rather than guessed at or thrown. There is no viewport to measure against yet.
     */
    @Test
    void fittingBeforeAnythingHasBeenDrawnIsHarmless() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            try (RendererHandle handle = new ViewerRendererFactory().create(scene, UNREALIZED)) {
                handle.fitAll();
                handle.fitSelection();
                assertNull(handle.pickAt(10, 10));
            }
        }
    }

    /**
     * A host wires its "zoom to selection" button before its first paint, and the user may press it
     * with nothing selected. Neither case may throw or move the camera somewhere the host did not ask
     * for; there is no viewport to measure against yet, so the pose has to survive untouched.
     */
    @Test
    void fittingASelectionWithNothingSelectedIsHarmless() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            try (RendererHandle handle = new ViewerRendererFactory().create(scene, UNREALIZED)) {
                OrbitPose before = handle.orbitPose();
                handle.fitSelection();
                scene.select(scene.nodes().get(0));
                handle.fitSelection();

                OrbitPose after = handle.orbitPose();
                assertEquals(before.pivotX(), after.pivotX());
                assertEquals(before.zoom(), after.zoom(), "a fit with no viewport moved the camera");
            }
        }
    }

    @Test
    void pickingBeforeAnythingHasBeenDrawnFindsNothing() throws IOException {
        try (JtSnapshot snapshot = JtFile.open(FIXTURE)) {
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            try (RendererHandle handle = new ViewerRendererFactory().create(scene, UNREALIZED)) {
                assertNull(handle.pickAt(10, 10), "a click cannot be answered against a frame that never happened");
            }
        }
    }
}
