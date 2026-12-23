package io.github.tomusin.voyager.swt;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.widgets.Composite;

import io.github.tomusin.voyager.core.GltfFile;
import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.Light;
import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.NodeShading;
import io.github.tomusin.voyager.core.PlmxmlFile;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;
import io.github.tomusin.voyager.core.plmxml.MaterialLibrary;
import io.github.tomusin.voyager.core.plmxml.PlmxmlViewState;
import io.github.tomusin.voyager.core.plmxml.PlmxmlViewStateBridge;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.FramingMode;
import io.github.tomusin.voyager.core.render.OrbitPose;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.RenderCapture;
import io.github.tomusin.voyager.core.render.RendererFactory;
import io.github.tomusin.voyager.core.render.RendererHandle;
import io.github.tomusin.voyager.core.render.ShadingMode;
import io.github.tomusin.voyager.core.render.Viewport;

/**
 * The one object a host holds when it embeds the viewer.
 *
 * <p>
 * It keeps the things that would otherwise have to be wired by hand in step: the scene, the drawing
 * widget, the tree and the controls. Everything else is reached through those objects directly, which
 * is the point — this class owns the wiring, not the API surface.
 * </p>
 *
 * <pre>{@code
 * try (VoyagerEmbed embed = VoyagerEmbed.open(parent, SWT.NONE, file)) {
 *     embed.setLights(List.of(Light.directional(0f, 0f, 1f, 1f, 1f, 1f)));
 *     embed.fitAll();
 * }
 * }</pre>
 *
 * <h2>Who owns what</h2>
 *
 * <p>
 * The scene is not copied and not closed: a host that built it can keep using it after
 * {@link #close()}. The widgets belong to this object, and the renderer belongs to the widget —
 * it is closed by the widget's dispose listener, so {@link #close()} is enough and calling
 * {@link RendererHandle#close()} as well would be a double close.
 * </p>
 *
 * <h2>Threading</h2>
 *
 * <p>
 * Every method here runs on the display's UI thread, like the widgets underneath. Scene changes
 * from another thread stay safe for the same reason they are safe on {@link Viewer3DPanel}: they
 * only queue a repaint.
 * </p>
 */
public final class VoyagerEmbed implements AutoCloseable {

    private final VoyagerView view;
    private RenderScene scene;

    private VoyagerEmbed(VoyagerView view, RenderScene scene) {
        this.view = view;
        this.scene = scene;
    }

    /**
     * Reads a file and builds the scene for it. The extension decides: {@code .gltf} and
     * {@code .glb} go to the glTF reader, {@code .plmxml} to the structure-file reader, everything
     * else to the JT reader.
     *
     * @param file the file on disk
     * @return the scene, without any widgets yet
     * @throws IOException when the file cannot be read or is not readable by any reader
     */
    public static RenderScene sceneFor(Path file) throws IOException {
        String name = file.toString();
        var snapshot = GltfFile.isGltf(name)
                ? GltfFile.open(file)
                : PlmxmlFile.isPlmxml(name)
                        ? PlmxmlFile.open(file)
                        : JtFile.open(file);
        return RenderScene.fromSession(SceneSession.of(snapshot));
    }

    /**
     * Builds the scene and the widgets in one step.
     *
     * @param parent the host's composite
     * @param style  style bits for the widgets; {@code SWT.NONE} is normal
     * @param file   the file on disk
     * @return the wired pair
     * @throws IOException when the file cannot be read or is not a JT file
     */
    public static VoyagerEmbed open(Composite parent, int style, Path file) throws IOException {
        return forScene(parent, style, sceneFor(file));
    }

    /**
     * Builds the scene and the widgets in one step, with a renderer the caller chose.
     *
     * @param parent  the host's composite
     * @param style   style bits for the widgets; {@code SWT.NONE} is normal
     * @param file    the file on disk
     * @param factory the renderer to draw with, or {@code null} to look one up
     * @return the wired pair
     * @throws IOException when the file cannot be read or is not a JT file
     */
    public static VoyagerEmbed open(Composite parent, int style, Path file, RendererFactory factory)
            throws IOException {
        return forScene(parent, style, sceneFor(file), factory);
    }

    /**
     * Embeds a scene the host built itself — from a session, from several sessions, or from
     * nothing at all.
     *
     * @param parent the host's composite
     * @param style  style bits for the widgets; {@code SWT.NONE} is normal
     * @param scene  the scene to show
     * @return the wired pair
     */
    public static VoyagerEmbed forScene(Composite parent, int style, RenderScene scene) {
        return forScene(parent, style, scene, null);
    }

    /**
     * Embeds a scene the host built itself, with a renderer the host chose.
     *
     * <p>Naming the renderer is what an OSGi host has to do: the {@link java.util.ServiceLoader}
     * lookup only sees providers in the bundle that carries {@link Viewer3DPanel}, so a host whose
     * renderer lives in another bundle passes it in — for the modules shipped here,
     * {@code new ViewerRendererFactory()} from
     * {@code io.github.tomusin.voyager.viewer.render}.</p>
     *
     * @param parent  the host's composite
     * @param style   style bits for the widgets; {@code SWT.NONE} is normal
     * @param scene   the scene to show
     * @param factory the renderer to draw with, or {@code null} to look one up
     * @return the wired pair
     */
    public static VoyagerEmbed forScene(Composite parent, int style, RenderScene scene,
            RendererFactory factory) {
        VoyagerView view = new VoyagerView(parent, style, scene, factory);
        return new VoyagerEmbed(view, scene);
    }

    /**
     * The scene being shown. Not a copy: this is the scene the widgets draw and the tree edits.
     *
     * @return the scene
     */
    public RenderScene scene() {
        return scene;
    }

    /**
     * Shows a different scene in this embed — the tree, the drawing widget and the renderer all move
     * over to it together.
     *
     * <p>This is how a host opens one file after another without tearing the view down: read the next
     * file with {@link #sceneFor(Path)}, hand it here, and the widgets, the layout and the OpenGL
     * context stay exactly as they are. The scene being replaced is not closed or modified, so a host
     * that built one can keep using it elsewhere.</p>
     *
     * <p>The camera starts fresh, because a pose chosen to frame the previous part says nothing about
     * this one; the next frame frames the new scene by itself.</p>
     *
     * @param scene the scene to show from now on
     * @throws IllegalStateException when the widgets have been disposed
     */
    public void setScene(RenderScene scene) {
        this.scene = scene;
        view.setScene(scene);
    }

    /**
     * The whole surface: tree, controls and drawing widget.
     *
     * @return the widgets
     */
    public VoyagerView view() {
        return view;
    }

    /**
     * The drawing widget on its own, for a host that wants it in a different layout.
     *
     * @return the widget
     */
    public Viewer3DPanel viewer() {
        return view.viewer();
    }

    /**
     * The tree on its own.
     *
     * @return the tree
     */
    public SceneGraphPanel sceneGraph() {
        return view.sceneGraph();
    }

    /**
     * The controls on their own: the buttons, sliders and pickers that act on the selection.
     *
     * <p>A host that keeps its own command bar can hide these ({@link #showControls(boolean)}) and call
     * the same scene methods here, or place the panel in a part of its own.</p>
     *
     * @return the controls
     */
    public SceneControlsPanel controls() {
        return view.controls();
    }

    /**
     * The renderer behind the widget, for a host that drives the camera or picks at pixels itself.
     * It belongs to the widget; {@link #close()} closes it.
     *
     * @return the renderer, or {@code null} before the widget has drawn its first frame
     */
    public RendererHandle renderer() {
        return view.viewer().renderer();
    }

    /**
     * Whether the widget has managed to start drawing. A host that reports its own health wants to
     * know this: a viewer that never drew a frame is not broken because of something the host did,
     * and saying so early beats a stack trace from the first call that needed a measurement.
     *
     * @return {@code true} once the widget has a renderer
     */
    public boolean isRealized() {
        return view.viewer().isRealized();
    }

    /**
     * Why the widget cannot draw, if it cannot.
     *
     * @return the reason, or {@code null} while there is nothing to report
     */
    public String failureReason() {
        return view.viewer().failureReason();
    }

    /**
     * Draws a frame straight away instead of queueing one, so a host can find out on the spot whether
     * this viewer is able to draw at all.
     *
     * @return {@code true} if a frame was drawn
     */
    public boolean drawNow() {
        return view.viewer().drawNow();
    }

    /**
     * Hides or shows the tree, leaving the drawing widget the whole width.
     *
     * @param show {@code true} to show the tree
     */
    public void showSceneGraph(boolean show) {
        view.sceneGraph().setVisible(show);
        view.requestLayout();
    }

    /**
     * Hides or shows the controls that float over the drawing widget.
     *
     * @param show {@code true} to show the controls
     */
    public void showControls(boolean show) {
        view.showControls(show);
    }

    // ---------------------------------------------------------------- camera

    /**
     * @return the camera as an orbit: pivot, angles, and a zoom relative to the scene's size
     */
    public OrbitPose orbitPose() {
        return requireRenderer().orbitPose();
    }

    /**
     * @return the camera in the host's own notation, distances in scene units; never null, because a
     *         view that has not drawn yet answers with the camera its first frame would build
     */
    public CameraPose cameraPose() {
        return view.viewer().cameraPose();
    }

    /**
     * @return how the scene is being flattened right now
     */
    public Projection projection() {
        return view.viewer().projection();
    }

    /**
     * @return who owns the camera at the moment
     */
    public FramingMode framingMode() {
        return view.viewer().framingMode();
    }

    /**
     * The rectangle the last frame was really drawn into, in device pixels. Every fit is measured
     * against this, so a host that finds a part too small in the window sets it beside
     * {@link #measuredSize()}: the two disagree whenever the camera was fitted to a window other than
     * the one being looked at.
     *
     * @return the drawn viewport, unmeasured until a frame has been drawn
     */
    public Viewport viewport() {
        return view.viewer().viewport();
    }

    /**
     * The size the widget believes it has, in device pixels: what the next frame is going to be drawn
     * at. Comparing it with {@link #viewport()} tells a host whether a fit was measured against the
     * window the user is looking at or against one the widget has outgrown.
     *
     * @return the widget's own size, {@code 0x0} before it has been laid out
     */
    public Viewport measuredSize() {
        return view.viewer().measuredSize();
    }

    /**
     * Says who owns the camera. {@link FramingMode#AUTO} reframes on every draw.
     *
     * <p>Said before the widget has been shown, it still counts: the widget remembers it and says it
     * again to the renderer that the first frame brings.</p>
     *
     * @param mode the framing to use
     */
    public void setFramingMode(FramingMode mode) {
        view.viewer().setFramingMode(mode);
    }

    /**
     * Puts the camera where the host asked, and stops reframing it.
     *
     * <p>The distance is in scene units and the renderer only learns the scene's size from the first
     * frame, so a camera set at startup is held until that frame rather than being framed away.</p>
     *
     * @param pose       the camera
     * @param projection the projection, or {@code null} to leave it alone
     */
    public void setCamera(CameraPose pose, Projection projection) {
        view.viewer().setCamera(pose, projection);
    }

    /**
     * Switches between perspective and orthographic. An orthographic camera is sized by the height
     * it shows, so switching keeps the picture the same size rather than the same zoom.
     *
     * @param projection the projection to use
     */
    public void setProjection(Projection projection) {
        view.viewer().setProjection(projection);
    }

    /**
     * Puts the camera back where it started.
     */
    public void resetView() {
        view.viewer().resetView();
    }

    /**
     * Frames the geometry that is switched on, from wherever the camera is now.
     *
     * <p>Hidden parts are left out of the measurement, so a part switched on by itself fills the
     * canvas rather than sitting in it at the scale the whole loaded assembly would ask for.</p>
     */
    public void fitAll() {
        view.viewer().fitAll();
    }

    /**
     * Frames the selection. With nothing selected this frames the whole scene.
     */
    public void fitSelection() {
        view.viewer().fitSelection();
    }

    /**
     * Moves in on the selection and looks at it, carrying the orbit centre with the camera.
     *
     * <p>{@link #fitSelection()} keeps the orbit where it is, so an off-centre part stays small and to
     * one side. This is the "take me there" version: the part is framed by its own size and lands in
     * the middle of the canvas. With nothing selected this frames the whole scene.</p>
     */
    public void flyTo() {
        view.viewer().flyTo();
    }

    /**
     * Frames the geometry that is switched on, which is what a host means by "show me the part".
     *
     * <p>{@link #fitAll()} sizes the view for everything that was loaded, hidden hardware included, so
     * a part switched on by itself ends up a fraction of the canvas. With nothing switched on this
     * frames the whole scene.</p>
     */
    public void fitVisible() {
        view.viewer().fitVisible();
    }

    /**
     * Slides the picture sideways, as a middle-drag would.
     *
     * <p>The distances are device pixels of the drawing widget. Like a pan there, this takes the
     * camera out of automatic framing, so the view stays where it was put.</p>
     *
     * @param dxPixels how far to the right
     * @param dyPixels how far down
     */
    public void panBy(float dxPixels, float dyPixels) {
        requireRenderer().panBy(dxPixels, dyPixels);
        view.viewer().requestRedraw();
    }

    // ---------------------------------------------------------------- images

    /**
     * Draws the scene into a frame of {@code width} by {@code height} pixels and returns the pixels.
     *
     * <p>The picture is the one on screen — same camera, same draw options, same background — at the
     * size asked for, which is what a thumbnail, a report or a saved view needs. Nothing is written to
     * a file here; the host encodes the pixels in the format it wants. Setting the background to alpha
     * 0 with {@link RendererHandle#setBackgroundColor(float, float, float, float)} first gives a
     * cut-out of the part instead.</p>
     *
     * <p>The drawing widget keeps showing its own frame afterwards, so capturing during an interaction
     * is invisible to whoever is using the viewer.</p>
     *
     * @param width  image width in pixels; must be positive
     * @param height image height in pixels; must be positive
     * @return the pixels, row-major from the top left, packed {@code 0xAARRGGBB}
     * @throws IllegalArgumentException when either size is not positive
     * @throws IllegalStateException    when the widget could not start rendering
     */
    public RenderCapture captureImage(int width, int height) {
        return view.viewer().captureImage(width, height);
    }

    // ---------------------------------------------------------------- selection and movement

    /**
     * Every selected element, in the order it was picked.
     */
    public List<RenderSceneNode> selection() {
        return scene.selection();
    }

    /**
     * Replaces the selection. The last element of {@code nodes} is the anchor the camera and the tree
     * follow. An empty collection clears the selection.
     */
    public void setSelection(List<RenderSceneNode> nodes) {
        scene.setSelection(nodes);
        view.viewer().requestRedraw();
    }

    /**
     * Adds one element to the selection, keeping what was already picked.
     */
    public void addToSelection(RenderSceneNode node) {
        scene.addToSelection(node);
        view.viewer().requestRedraw();
    }

    /**
     * Picks an element up if it is not selected, puts it down if it is.
     */
    public void toggleSelection(RenderSceneNode node) {
        scene.toggleSelection(node);
        view.viewer().requestRedraw();
    }

    /**
     * Puts down everything that is selected.
     */
    public void clearSelection() {
        scene.clearSelection();
        view.viewer().requestRedraw();
    }

    /**
     * Slides the selected elements with the cursor, by device pixels of the drawing widget.
     *
     * <p>The distance a pixel is worth is whatever the camera says it is at the current zoom, so a
     * drag moves the parts under the pointer at any zoom level.</p>
     */
    public void moveSelectedBy(float dxPixels, float dyPixels) {
        requireRenderer().moveSelectedBy(dxPixels, dyPixels);
        view.viewer().requestRedraw();
    }

    /**
     * Pushes the selected elements along the line of sight, by device pixels. Positive brings them
     * towards the viewer.
     */
    public void moveSelectedTowardsViewer(float pixels) {
        requireRenderer().moveSelectedTowardsViewer(pixels);
        view.viewer().requestRedraw();
    }

    /**
     * Moves the selected elements by a distance in model units, along the axes of the scene.
     */
    public void moveSelectedByUnits(float dx, float dy, float dz) {
        scene.moveSelected(dx, dy, dz);
        view.viewer().requestRedraw();
    }

    // ---------------------------------------------------------------- the spread

    /**
     * Takes the selected elements apart. Equivalent to {@link #setExplosionFactor(float)} at 1.0.
     */
    public void explodeSelected() {
        scene.explodeSelected();
        view.viewer().requestRedraw();
    }

    /**
     * Takes the selected elements apart <em>along with everything under them</em>, which is what opens
     * a selection that holds a single subassembly.
     */
    public void explodeSelectedWithChildren() {
        scene.explodeSelectedWithChildren();
        view.viewer().requestRedraw();
    }

    /**
     * Opens or closes the spread on the current group. 0.0 puts the elements back where the file
     * places them; 1.0 separates them by roughly the gap between them.
     *
     * @param factor how far to open, 0.0 and up
     */
    public void setExplosionFactor(float factor) {
        scene.setExplosionFactor(factor);
        view.viewer().requestRedraw();
    }

    /**
     * Opens or closes a spread over the selection <em>and everything under it</em>.
     */
    public void setExplosionFactorWithChildren(float factor) {
        scene.setExplosionFactorWithChildren(factor);
        view.viewer().requestRedraw();
    }

    /**
     * Spreads a particular group apart, leaving the selection alone. Pass {@link RenderScene#roots()}
     * to open the whole assembly.
     */
    public void setExplosionFactor(float factor, List<RenderSceneNode> group) {
        scene.setExplosionFactor(factor, group);
        view.viewer().requestRedraw();
    }

    /** The current {@link #setExplosionFactor(float)}. */
    public float explosionFactor() {
        return scene.explosionFactor();
    }

    /** The elements the current spread is applied to, empty while nothing is spread. */
    public List<RenderSceneNode> explosionTargets() {
        return scene.explosionTargets();
    }

    // ---------------------------------------------------------------- colours

    /**
     * Puts a colour on one element, over what the file said.
     *
     * <p>A colour is how an element looks, not where it sits: it is not counted as an edit, so
     * {@link RenderScene#discardAllEdits()} and a reset leave it in place. It does not travel down to
     * the children - pass the subtree if that is what is wanted.</p>
     *
     * @param node     the element to repaint
     * @param material the colour to draw it with
     */
    public void setMaterial(RenderSceneNode node, NodeMaterial material) {
        scene.setMaterial(node, material);
        view.viewer().requestRedraw();
    }

    /**
     * Puts a colour on several elements at once.
     *
     * @param nodes    the elements to repaint
     * @param material the colour to draw them with
     */
    public void setMaterial(List<? extends RenderSceneNode> nodes, NodeMaterial material) {
        scene.setMaterial(nodes, material);
        view.viewer().requestRedraw();
    }

    /** Puts a colour on everything currently selected. */
    public void setMaterialOnSelection(NodeMaterial material) {
        scene.setMaterial(scene.selection(), material);
        view.viewer().requestRedraw();
    }

    /**
     * The colour an element draws with: the host's colour if one was set, otherwise the file's.
     */
    public NodeMaterial materialFor(RenderSceneNode node) {
        return scene.materialFor(node);
    }

    /** Lets the file's own colour back in for one element. */
    public void clearMaterial(RenderSceneNode node) {
        scene.clearMaterial(node);
        view.viewer().requestRedraw();
    }

    /** Lets the file's colours back in everywhere. */
    public void clearAllMaterials() {
        scene.clearAllMaterials();
        view.viewer().requestRedraw();
    }

    // -------------------------------------------------------------- reflection

    /**
     * Says how one element's surface reflects light, over what the file said.
     *
     * <p>A colour alone is not enough to make a part look right: the ambient floor, the specular colour
     * and the width of the highlight are what separate a matt plastic from a lacquered one. A host with
     * a material library sets both this and {@link #setMaterial(RenderSceneNode, NodeMaterial)}.</p>
     *
     * @param node    the element to answer for
     * @param shading the reflection to draw it with
     */
    public void setShading(RenderSceneNode node, NodeShading shading) {
        scene.setShading(node, shading);
        view.viewer().requestRedraw();
    }

    /**
     * Says how several elements' surfaces reflect light.
     *
     * @param nodes   the elements to answer for
     * @param shading the reflection to draw them with
     */
    public void setShading(List<? extends RenderSceneNode> nodes, NodeShading shading) {
        scene.setShading(nodes, shading);
        view.viewer().requestRedraw();
    }

    /**
     * The reflection an element draws with: the host's if one was set, otherwise the file's.
     */
    public NodeShading shadingFor(RenderSceneNode node) {
        return scene.shadingFor(node);
    }

    /** Lets the file's own reflection back in for one element. */
    public void clearShading(RenderSceneNode node) {
        scene.clearShading(node);
        view.viewer().requestRedraw();
    }

    /** Lets the file's reflections back in everywhere. */
    public void clearAllShadings() {
        scene.clearAllShadings();
        view.viewer().requestRedraw();
    }

    /**
     * Applies a material library entry to one element: its colour, and its reflection when the entry
     * states one.
     *
     * <p>The pair belongs together. A host that set only the colour would leave the part with Voyager's
     * invented gloss, which is the exact mismatch a material library is meant to remove.</p>
     */
    public void applyMaterial(RenderSceneNode node, MaterialLibrary.Entry entry) {
        scene.setMaterial(node, entry.material());
        if (entry.hasShading()) {
            scene.setShading(node, entry.shading());
        } else {
            scene.clearShading(node);
        }
        view.viewer().requestRedraw();
    }

    /** Applies a material library entry to several elements. */
    public void applyMaterial(List<? extends RenderSceneNode> nodes, MaterialLibrary.Entry entry) {
        scene.setMaterial(nodes, entry.material());
        if (entry.hasShading()) {
            scene.setShading(nodes, entry.shading());
        } else {
            for (RenderSceneNode node : nodes) {
                scene.clearShading(node);
            }
        }
        view.viewer().requestRedraw();
    }

    /** Forgets both the colour and the reflection on one element, so the file's own show through. */
    public void resetMaterial(RenderSceneNode node) {
        scene.clearMaterial(node);
        scene.clearShading(node);
        view.viewer().requestRedraw();
    }

    /** Forgets both the colour and the reflection everywhere. */
    public void resetAllMaterials() {
        scene.clearAllMaterials();
        scene.clearAllShadings();
        view.viewer().requestRedraw();
    }

    /**
     * Says how the part is lit. Any number of lights may be registered.
     *
     * @param lights the lights for the scene
     */
    public void setLights(List<Light> lights) {
        scene.setLights(lights);
        view.viewer().requestRedraw();
    }

    /**
     * @return the lights registered on the scene
     */
    public List<Light> lights() {
        return scene.lights();
    }

    /**
     * Says how many lights contribute to a frame. Which ones is decided every frame by distance
     * from the middle of what is being drawn.
     *
     * @param count between 0 and 16
     */
    public void setMaxLights(int count) {
        scene.setMaxLights(count);
        view.viewer().requestRedraw();
    }

    /**
     * @return how many lights contribute to a frame
     */
    public int maxLights() {
        return scene.maxLights();
    }

    /**
     * Turns the shaded triangles, the edges, the vertices and the axis colours on or off together.
     *
     * @param faces          shaded triangles
     * @param edges          triangle edges
     * @param vertices       vertex points
     * @param coordinateColors colour geometry by model axis instead of shading it
     */
    public void setDisplayStyle(boolean faces, boolean edges, boolean vertices,
            boolean coordinateColors) {
        Viewer3DPanel viewer = view.viewer();
        viewer.setFaces(faces);
        viewer.setEdges(edges);
        viewer.setVertices(vertices);
        viewer.setCoordinateColors(coordinateColors);
    }

    /**
     * Says how many samples per pixel the picture is drawn with.
     *
     * <p>0 switches multisampling off; 2, 4, 8 and 16 switch it on at that count. What a frame actually
     * gets can be lower — the driver's {@code GL_MAX_SAMPLES} has the last word — so a host that needs
     * to report the setting reads it back from {@link #sampleCount()}.</p>
     *
     * <p>The scene holds the value rather than the widget, so a scene-graph tree, a controls strip and
     * any second view of the same scene agree on it, and a view created later starts with it.</p>
     *
     * @param sampleCount one of {@link AntiAliasing#SUPPORTED_SAMPLE_COUNTS}
     * @throws IllegalArgumentException if it is not one of them
     */
    public void setSampleCount(int sampleCount) {
        scene.setSampleCount(sampleCount);
        view.viewer().requestRedraw();
    }

    /**
     * @return the samples per pixel asked for, which is not necessarily what the driver is giving
     */
    public int sampleCount() {
        return scene.sampleCount();
    }

    /**
     * The samples per pixel the widget is really drawing with, or 0 when it has no context yet.
     *
     * <p>The honest answer to "are the edges smooth?" — a driver without multisampling reports 0 to a
     * request for 8. Read this rather than {@link #sampleCount()} when a host is about to promise
     * something to a user.</p>
     */
    public int actualSampleCount() {
        return view.viewer().sampleCount();
    }

    /**
     * Says what a frame is cleared to, alpha included. The alpha only matters offscreen, where it
     * is how a cut-out of the part is written out.
     *
     * @param red   in [0,1]
     * @param green in [0,1]
     * @param blue  in [0,1]
     * @param alpha in [0,1]
     */
    public void setBackgroundColor(float red, float green, float blue, float alpha) {
        view.viewer().setBackgroundColor(red, green, blue, alpha);
    }

    /**
     * Says what the backdrop fades from at the bottom edge of the picture to at the top one, which is
     * the vertical gradient a CAD viewer shows behind a part. The fade is in the picture, not in the
     * world, so orbiting leaves it alone.
     *
     * @param bottomRed   in [0,1]
     * @param bottomGreen in [0,1]
     * @param bottomBlue  in [0,1]
     * @param topRed      in [0,1]
     * @param topGreen    in [0,1]
     * @param topBlue     in [0,1]
     * @param alpha       in [0,1], applied to both ends
     */
    public void setBackgroundGradient(float bottomRed, float bottomGreen, float bottomBlue,
            float topRed, float topGreen, float topBlue, float alpha) {
        view.viewer().setBackgroundGradient(bottomRed, bottomGreen, bottomBlue, topRed, topGreen,
                topBlue, alpha);
    }

    /**
     * Switches the measuring grid on the floor under the part on or off. It is switched, not styled,
     * because it is a lot of geometry: a host that shows it should be able to hide it again without
     * rebuilding anything.
     *
     * @param enabled whether the grid is drawn
     */
    public void setGroundGrid(boolean enabled) {
        view.viewer().setGroundGrid(enabled);
    }

    /**
     * Says whether the grid on the floor under the part is drawn.
     *
     * @return whether the grid is on
     */
    public boolean groundGrid() {
        return view.viewer().groundGrid();
    }

    /**
     * Chooses how the faces of the part are lit.
     *
     * <p>Smooth — the default — interpolates the normals the file authored, so a milled or turned
     * surface reads as curved. Flat paints each triangle one colour, which shows the tessellation and
     * is what one wants when judging the mesh itself. Geometry that carries no normals is drawn flat
     * either way; nothing is averaged or welded to invent them, which would round off the creases
     * between the flat faces of a machined part.</p>
     *
     * @param mode {@code SMOOTH} or {@code FLAT}; {@code null} asks for the default
     * @see io.github.tomusin.voyager.core.render.RendererHandle#setShadingMode(ShadingMode)
     */
    public void setShadingMode(ShadingMode mode) {
        view.viewer().setShadingMode(mode);
    }

    /**
     * Says how the faces of the part are lit.
     *
     * @return the shading mode in force
     */
    public ShadingMode shadingMode() {
        return view.viewer().shadingMode();
    }

    /**
     * Says whether moving or resizing a part keeps the view exactly as it is.
     *
     * <p>Held — the default — the part moves under a stationary view, which is what placing a part
     * against its neighbours needs. Let go, the view follows the middle of the scene, which keeps
     * everything in frame while parts fly around it.</p>
     *
     * @param hold whether the view stays put during a manipulation
     */
    public void setCameraHoldsWhileManipulating(boolean hold) {
        view.viewer().setCameraHoldsWhileManipulating(hold);
    }

    /**
     * @return whether the view stays put while a part is manipulated
     */
    public boolean cameraHoldsWhileManipulating() {
        return view.viewer().cameraHoldsWhileManipulating();
    }

    /**
     * Says what the bare numbers in the file mean, as a factor from millimetres. Kept apart from
     * the orientation on purpose: one is a length, the other a turn.
     *
     * @param scale the factor to apply
     */
    public void setModelScale(float scale) {
        scene.setModelScale(scale);
        view.viewer().requestRedraw();
    }

    /**
     * @return the current factor from millimetres
     */
    public float modelScale() {
        return scene.modelScale();
    }

    // ---------------------------------------------------------------- view state

    /**
     * Asks what is currently on screen: camera, lights, up axis and the scene's own ids. The host
     * writes the result wherever it likes and hands it back to {@link #apply(PlmxmlViewState)} on
     * the next start.
     *
     * <p>The camera comes from the drawing widget rather than from the renderer directly, so asking
     * before the first frame still answers: a camera the host set at startup is worth saving even
     * though nothing has been drawn from it yet.</p>
     *
     * @return the view state
     */
    public PlmxmlViewState viewState() {
        Viewer3DPanel viewer = view.viewer();
        return PlmxmlViewStateBridge.read(scene, viewer.cameraPose(), viewer.projection());
    }

    /**
     * Puts back what was saved. Empty fields are skipped, so a state that only holds a camera
     * leaves lights and orientation as they are.
     *
     * <p>The camera goes to the drawing widget, which holds it until a renderer exists to be driven
     * by it, so restoring a view at startup works whether or not the widget has been shown.</p>
     *
     * @param state the saved state
     */
    public void apply(PlmxmlViewState state) {
        if (state == null) {
            return;
        }
        PlmxmlViewStateBridge.apply(scene, view.viewer().renderer(), state);
        if (state.pose() != null) {
            view.viewer().setCamera(state.pose(), state.projection());
        } else if (state.projection() != null) {
            view.viewer().setProjection(state.projection());
        }
        view.viewer().requestRedraw();
    }

    /**
     * Throws the widgets away. The renderer goes with them; the scene stays alive for the host.
     */
    @Override
    public void close() {
        if (!view.isDisposed()) {
            view.dispose();
        }
    }

    /**
     * The renderer, once there is one. Only the calls that measure something against a frame drawn
     * need it: a pan is worth a distance because a pixel of a particular window is worth a particular
     * distance, so there is nothing to answer before the first frame. Everything that is merely view
     * state — the draw options, the background, the camera — is held by the widget instead and never
     * comes through here.
     */
    private RendererHandle requireRenderer() {
        RendererHandle renderer = view.viewer().renderer();
        if (renderer == null) {
            throw new IllegalStateException(notDrawnYet());
        }
        return renderer;
    }

    private String notDrawnYet() {
        String reason = view.viewer().failureReason();
        return "The viewer has not drawn a frame yet" + (reason == null ? "" : ": " + reason);
    }
}
