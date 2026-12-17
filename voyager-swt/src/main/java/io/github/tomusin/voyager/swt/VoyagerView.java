package io.github.tomusin.voyager.swt;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.render.RendererFactory;

/**
 * The scene graph and the 3D view as one widget: a split pane with the tree on the left and the
 * renderer on the right, wired to each other through the scene they share.
 *
 * <p>This is the short route into an application. Drop it into a view, a dialog or a tab and the two
 * halves already agree with each other: clicking geometry selects the row, selecting the row
 * highlights the geometry, and the panel's "Reset camera" button reframes this view's camera.</p>
 *
 * <p>It is only a convenience. A host that wants the tree in one view and the renderer in another,
 * or a different arrangement, builds {@link SceneGraphPanel} and {@link Viewer3DPanel} itself over the
 * same {@link RenderScene} and gets the same behaviour, because the scene, not the widgets, is what
 * keeps them in step. {@link #setCameraReset(Runnable)} is the one wire such a host has to lay
 * itself.</p>
 */
public final class VoyagerView extends Composite {

    private final SceneGraphPanel sceneGraph;
    private final Viewer3DPanel viewer;

    /**
     * Creates the split view, taking the renderer from the first {@link RendererFactory} on the
     * classpath.
     *
     * @param parent the composite to build in
     * @param style  SWT style bits; {@code SWT.NONE} is normal
     * @param scene  the scene to show, which must outlive the widget
     */
    public VoyagerView(Composite parent, int style, RenderScene scene) {
        this(parent, style, scene, null);
    }

    /**
     * Creates the split view with a renderer the caller chose, for a host whose renderer is not
     * reachable through the {@link java.util.ServiceLoader} lookup — an OSGi host, most often.
     *
     * @param parent  the composite to build in
     * @param style   SWT style bits; {@code SWT.NONE} is normal
     * @param scene   the scene to show, which must outlive the widget
     * @param factory the renderer to draw it with, or {@code null} to look one up
     */
    public VoyagerView(Composite parent, int style, RenderScene scene, RendererFactory factory) {
        super(parent, style);
        setLayout(new FillLayout());

        SashForm split = new SashForm(this, SWT.HORIZONTAL);
        sceneGraph = new SceneGraphPanel(split, SWT.NONE, scene);
        viewer = factory == null
                ? new Viewer3DPanel(split, SWT.NONE, scene)
                : new Viewer3DPanel(split, SWT.NONE, scene, factory);
        sceneGraph.setCameraReset(viewer::resetView);
        sceneGraph.setCameraFit(viewer::fitAll);
        sceneGraph.setCameraFitSelection(viewer::fitSelection);
        split.setWeights(new int[] {35, 65});
    }

    /** Creates the split view with the default style. */
    public VoyagerView(Composite parent, RenderScene scene) {
        this(parent, SWT.NONE, scene);
    }

    /** Creates the split view with the default style and a chosen renderer. */
    public VoyagerView(Composite parent, RenderScene scene, RendererFactory factory) {
        this(parent, SWT.NONE, scene, factory);
    }

    /** The scene being shown by both halves. */
    public RenderScene scene() {
        return sceneGraph.scene();
    }

    /** The tree half, for a host that wants to add its own controls to it. */
    public SceneGraphPanel sceneGraph() {
        return sceneGraph;
    }

    /** The 3D half, for a host that wants to drive the camera or the draw options. */
    public Viewer3DPanel viewer() {
        return viewer;
    }

    /**
     * Shows a different scene in both halves.
     *
     * <p>The tree and the drawing widget are pointed at the new scene together, which is the whole
     * point: the two halves only agree with each other because they share one scene, and a host that
     * swapped one without the other would be left with a tree of the previous part. The widgets, the
     * layout and the OpenGL context all stay as they are, so opening another file costs a geometry
     * upload rather than a rebuilt view. The camera starts fresh, since a pose chosen to frame the
     * old part says nothing about the new one.</p>
     *
     * @param scene the scene to show from now on
     */
    public void setScene(RenderScene scene) {
        RenderScene next = java.util.Objects.requireNonNull(scene, "scene");
        sceneGraph.setScene(next);
        viewer.setScene(next);
    }
}
