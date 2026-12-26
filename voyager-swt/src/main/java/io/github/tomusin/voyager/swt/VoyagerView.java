package io.github.tomusin.voyager.swt;

import org.eclipse.swt.SWT;
import org.eclipse.swt.custom.SashForm;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.widgets.Composite;

import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.render.RendererFactory;

/**
 * The Voyager view as one widget: the scene tree on the left, the render canvas on the right, and the
 * controls floated over the canvas.
 *
 * <p>This is the short route into an application. Drop it into a view, a dialog or a tab and the three
 * parts already agree with each other: clicking geometry selects the row, selecting the row highlights
 * the geometry, and the controls act on whatever is selected and reframe this view's camera.</p>
 *
 * <h2>Why the controls float</h2>
 *
 * <p>Every button and slider stacked under the tree is height the tree does not get, and controls in a
 * strip of their own are far from the thing they change. So the canvas keeps every pixel of its side of
 * the split and the controls hover over it, in rows that fold as the canvas narrows
 * ({@link OverlayLayout}). {@link #showControls(boolean)} hands the whole canvas back when a host wants
 * nothing in the way.</p>
 *
 * <p>It is only a convenience. A host that wants the parts arranged differently builds
 * {@link SceneGraphPanel}, {@link SceneControlsPanel} and {@link Viewer3DPanel} itself over the same
 * {@link RenderScene} and gets the same behaviour, because the scene, not the widgets, is what keeps
 * them in step. The camera buttons are the one wire such a host has to lay itself — see
 * {@link SceneControlsPanel#setCameraFit(Runnable)}.</p>
 */
public final class VoyagerView extends Composite {

    /**
     * Widths of the two sash cells: the tree is a list of short labels, the view wants the rest.
     *
     * <p>The canvas side is also the room the floated toolbar is offered, so this split decides how many
     * rows it folds into. The groups of controls need about 970 px to sit in three rows; at 65% of a
     * 1400 px window the canvas is 894 px and the toolbar spills into a fourth row, breaking a group in
     * half to do it. Seventy percent leaves the tree every pixel its labels need and the toolbar the row
     * it does.</p>
     */
    private static final int[] SASH_WEIGHTS = {30, 70};

    private final SceneGraphPanel sceneGraph;
    private final SceneControlsPanel controls;
    private final Viewer3DPanel viewer;

    /**
     * Creates the view, taking the renderer from the first {@link RendererFactory} on the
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

        // The canvas side holds two children in the same rectangle: the canvas fills it and the
        // controls float on top. No standard SWT layout can do that — it would give the controls a row
        // of their own, and the canvas would lose the height they take.
        Composite canvasArea = new Composite(split, SWT.NONE);
        canvasArea.setLayout(new OverlayLayout());
        viewer = factory == null
                ? new Viewer3DPanel(canvasArea, SWT.NONE, scene)
                : new Viewer3DPanel(canvasArea, SWT.NONE, scene, factory);
        controls = new SceneControlsPanel(canvasArea, SWT.NONE, scene);
        sceneGraph.onSpreadShortcut(viewer::beginSpread);
        controls.setLayoutData(OverlayData.topLeft());
        // A child created after the canvas is still behind it in the z-order on Windows, which leaves
        // the controls invisible: they are there, laid out, and never painted. moveAbove(null) puts a
        // control on top of all its siblings.
        controls.moveAbove(null);

        controls.setCameraFit(viewer::fitAll);
        controls.setCameraFitSelection(viewer::fitSelection);
        controls.setGroundGridToggle(viewer::setGroundGrid);
        // The 3D widget also answers the G key, and a tick that keeps showing the value from before the
        // key contradicts the picture underneath it.
        viewer.setGroundGridListener(controls::setGroundGridSelected);
        controls.setMarqueeToggle(viewer::setMarqueeSelecting);
        // The 3D widget also answers the B key, and a button that keeps showing the value from before
        // the key contradicts what the mouse would do.
        viewer.setMarqueeListener(controls::setMarqueeSelected);
        // How far up the structure a band reaches is a setting rather than a mode, so it lives in the
        // settings menu and travels to the 3D widget, which is the one that asks the renderer.
        controls.setMarqueeScopeSink(viewer::setMarqueeScope);
        controls.setMarqueeScopeSelected(viewer.marqueeScope());
        // How the faces are lit is a setting too, and it belongs to the 3D widget: the panel only shows
        // which of the two modes is in force.
        controls.setShadingSink(viewer::setShadingMode);
        controls.setShadingSelected(viewer.shadingMode());
        // How the scene is flattened belongs to the 3D widget too, and the panel asks for the flip rather
        // than handing over a projection: the new projection has to be sized from the one in force, or the
        // part jumps in size at the moment of the switch.
        controls.setProjectionToggle(viewer::toggleProjection);
        controls.setProjectionSelected(viewer.projection());
        controls.setProjectionRead(viewer::projection);
        controls.setFieldOfViewSink(degrees -> viewer.setFieldOfViewDegrees((float) degrees));
        controls.setFieldOfViewRead(viewer::fieldOfViewDegrees);
        // The camera hold has no tick of its own: it is offered by the 3D widget's context menu, and a
        // host that wants it on a toolbar of its own drives it through
        // Viewer3DPanel.setCameraHoldsWhileManipulating directly.
        split.setWeights(SASH_WEIGHTS.clone());
    }

    /** Creates the view with the default style. */
    public VoyagerView(Composite parent, RenderScene scene) {
        this(parent, SWT.NONE, scene);
    }

    /** Creates the view with the default style and a chosen renderer. */
    public VoyagerView(Composite parent, RenderScene scene, RendererFactory factory) {
        this(parent, SWT.NONE, scene, factory);
    }

    /** The scene being shown by all three parts. */
    public RenderScene scene() {
        return sceneGraph.scene();
    }

    /** The tree part, for a host that wants it in a different layout. */
    public SceneGraphPanel sceneGraph() {
        return sceneGraph;
    }

    /** The controls part, for a host that wants them somewhere else. */
    public SceneControlsPanel controls() {
        return controls;
    }

    /** The 3D part, for a host that wants to drive the camera or the draw options. */
    public Viewer3DPanel viewer() {
        return viewer;
    }

    /**
     * Hides or shows the floated controls.
     *
     * <p>Hiding them neither costs the canvas anything nor gains it anything — the canvas already owns
     * every pixel of the area — so this is only about getting them out of the way of the geometry
     * behind them.</p>
     *
     * @param show {@code true} to show the controls
     */
    public void showControls(boolean show) {
        controls.setVisible(show);
        requestLayout();
    }

    /**
     * Shows a different scene in all three parts.
     *
     * <p>The tree, the controls and the drawing widget are pointed at the new scene together, which is
     * the whole point: the parts only agree with each other because they share one scene, and a host
     * that swapped one without the others would be left showing a mix of two files. The widgets, the
     * layout and the OpenGL context all stay as they are, so opening another file costs a geometry
     * upload rather than a rebuilt view. The camera starts fresh, since a pose chosen to frame the old
     * part says nothing about the new one.</p>
     *
     * @param scene the scene to show from now on
     */
    public void setScene(RenderScene scene) {
        RenderScene next = java.util.Objects.requireNonNull(scene, "scene");
        sceneGraph.setScene(next);
        controls.setScene(next);
        viewer.setScene(next);
    }
}
