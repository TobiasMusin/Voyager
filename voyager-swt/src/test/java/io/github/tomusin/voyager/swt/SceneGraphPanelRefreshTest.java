package io.github.tomusin.voyager.swt;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;

import org.eclipse.swt.SWT;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Tree;
import org.eclipse.swt.widgets.TreeItem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * What the tree does when the scene changes underneath it.
 *
 * <p>A drag in Move mode announces one change per mouse-move event. Walking every row per announcement
 * is what makes such a drag stutter instead of follow the hand, so a burst has to cost one refresh, and a
 * burst of transforms alone must not walk the rows at all — a transform cannot change a row's text, check
 * mark or colour.</p>
 *
 * <p>The refreshes are counted through the tree's paint events, which is the only thing a full walk leaves
 * behind: {@code SceneGraphPanel.refresh()} ends by repainting the tree, while the short path taken for a
 * transform never touches it. The bound is generous because a repaint can also come from the layout a
 * label's new text triggers; the point is the order of magnitude, not the exact count.</p>
 */
class SceneGraphPanelRefreshTest {

    private static final Path FIXTURE =
            Path.of("../core/src/main/resources/example_block_jt10.3.jt").toAbsolutePath().normalize();

    private Display display;
    private Shell shell;

    @BeforeEach
    void openShell() {
        display = new Display();
        shell = new Shell(display);
        shell.setLayout(new FillLayout());
        shell.setSize(900, 600);
    }

    @AfterEach
    void closeShell() {
        shell.dispose();
        display.dispose();
    }

    private static RenderScene openFixture() throws IOException {
        return RenderScene.fromSession(SceneSession.of(JtFile.open(FIXTURE)));
    }

    /** Runs the display until nothing is queued, which is how an announced change reaches the panel. */
    private void pump() {
        for (int round = 0; round < 20; round++) {
            while (display.readAndDispatch()) {
                // drain the queue
            }
        }
    }

    /**
     * Forty moves in a row — one drag, as Windows delivers it — must not cost forty tree walks. Before
     * the refresh was coalesced this counted one repaint per move and the tree alone took eight
     * milliseconds of them, which is the stutter.
     */
    @Test
    void aBurstOfMovesWalksTheTreeOnce() throws IOException {
        RenderScene scene = openFixture();
        SceneGraphPanel panel = new SceneGraphPanel(shell, scene);
        shell.open();
        pump();

        Tree tree = treeOf(panel);
        AtomicInteger paints = new AtomicInteger();
        Listener countingPaints = event -> {
            if (event.widget == tree) {
                paints.incrementAndGet();
            }
        };

        RenderSceneNode leaf = firstMeshNode(scene);
        scene.select(leaf);
        pump();

        display.addFilter(SWT.Paint, countingPaints);
        try {
            for (int step = 0; step < 40; step++) {
                scene.moveSelected(0.01f, 0f, 0f);
            }
            pump();
        } finally {
            display.removeFilter(SWT.Paint, countingPaints);
        }

        int observed = paints.get();
        assertTrue(observed <= 4,
                "a burst of 40 moves repainted the tree " + observed + " times; it has to cost one walk at most");
    }

    /**
     * A move still has to be reported: the line under the tree counts edited nodes, and that count is the
     * only sign a drag changed anything at all.
     */
    @Test
    void aBurstOfMovesStillUpdatesTheSummary() throws IOException {
        RenderScene scene = openFixture();
        SceneGraphPanel panel = new SceneGraphPanel(shell, scene);
        shell.open();
        pump();

        Label status = labelEndingWith(panel, "No edits");
        assertEquals("No edits", status.getText());

        RenderSceneNode leaf = firstMeshNode(scene);
        scene.select(leaf);
        pump();
        for (int step = 0; step < 10; step++) {
            scene.moveSelected(0.01f, 0f, 0f);
        }
        pump();

        assertNotEquals("No edits", status.getText(),
                "the panel never noticed the drag; the coalesced refresh was dropped");
    }

    /**
     * The short path is only allowed for transforms. Hiding a node has to reach its row, or the check mark
     * keeps claiming the node is drawn.
     */
    @Test
    void hidingANodeStillReachesItsRow() throws IOException {
        RenderScene scene = openFixture();
        SceneGraphPanel panel = new SceneGraphPanel(shell, scene);
        shell.open();
        pump();

        RenderSceneNode leaf = firstMeshNode(scene);
        TreeItem item = itemOf(treeOf(panel), leaf);
        assertTrue(item.getChecked(), "the fixture starts with the node hidden");

        leaf.setVisible(false);
        pump();

        assertEquals(leaf, item.getData());
        assertTrue(!item.getChecked(), "the row still shows a node the scene has hidden");
    }

    private static RenderSceneNode firstMeshNode(RenderScene scene) {
        for (RenderSceneNode node : scene.nodes()) {
            if (node.mesh() != null) {
                return node;
            }
        }
        throw new IllegalStateException("the fixture carries no geometry");
    }

    private static TreeItem itemOf(Tree tree, RenderSceneNode node) {
        TreeItem found = find(tree.getItems(), node);
        if (found == null) {
            throw new IllegalStateException("the tree has no row for " + node.label());
        }
        return found;
    }

    private static TreeItem find(TreeItem[] items, RenderSceneNode node) {
        for (TreeItem item : items) {
            if (item.getData() == node) {
                return item;
            }
            TreeItem deeper = find(item.getItems(), node);
            if (deeper != null) {
                return deeper;
            }
        }
        return null;
    }

    private static Label labelEndingWith(SceneGraphPanel panel, String text) {
        for (org.eclipse.swt.widgets.Control child : panel.getChildren()) {
            if (child instanceof Label label && text.equals(label.getText())) {
                return label;
            }
        }
        throw new IllegalStateException("the panel has no label reading \"" + text + "\"");
    }

    private static Tree treeOf(SceneGraphPanel panel) {
        for (org.eclipse.swt.widgets.Control child : panel.getChildren()) {
            if (child instanceof Tree tree) {
                return tree;
            }
        }
        throw new IllegalStateException("the panel has no tree");
    }
}
