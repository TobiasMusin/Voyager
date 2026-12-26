package io.github.tomusin.voyager.viewer.render;

import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import io.github.tomusin.voyager.core.Light;
import io.github.tomusin.voyager.core.LightKind;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.render.GraphicsSurface;
import io.github.tomusin.voyager.core.render.ShadingMode;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.Viewport;
import io.github.tomusin.voyager.core.render.gizmo.GizmoHandle;
import io.github.tomusin.voyager.core.render.gizmo.GizmoLayout;
import io.github.tomusin.voyager.viewer.gizmo.GizmoGeometry;
import io.github.tomusin.voyager.viewer.gizmo.GizmoHitTest;

import static org.lwjgl.opengl.GL11.GL_COLOR_BUFFER_BIT;
import static org.lwjgl.opengl.GL11.GL_BLEND;
import static org.lwjgl.opengl.GL11.GL_DEPTH_BUFFER_BIT;
import static org.lwjgl.opengl.GL11.GL_DEPTH_TEST;
import static org.lwjgl.opengl.GL11.GL_FILL;
import static org.lwjgl.opengl.GL11.GL_FLOAT;
import static org.lwjgl.opengl.GL11.GL_FALSE;
import static org.lwjgl.opengl.GL11.GL_FRONT_AND_BACK;
import static org.lwjgl.opengl.GL11.GL_LINE;
import static org.lwjgl.opengl.GL11.GL_LINES;
import static org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA;
import static org.lwjgl.opengl.GL11.GL_SRC_ALPHA;
import static org.lwjgl.opengl.GL11.GL_TRIANGLE_STRIP;
import static org.lwjgl.opengl.GL11.GL_TRIANGLES;
import static org.lwjgl.opengl.GL11.GL_UNSIGNED_INT;
import static org.lwjgl.opengl.GL11.glClear;
import static org.lwjgl.opengl.GL11.glBlendFunc;
import static org.lwjgl.opengl.GL11.glClearColor;
import static org.lwjgl.opengl.GL11.glDepthMask;
import static org.lwjgl.opengl.GL11.glDisable;
import static org.lwjgl.opengl.GL11.glDrawArrays;
import static org.lwjgl.opengl.GL11.glDrawElements;
import static org.lwjgl.opengl.GL11.glEnable;
import static org.lwjgl.opengl.GL11.glPolygonMode;
import static org.lwjgl.opengl.GL11.glViewport;
import static org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15.GL_DYNAMIC_DRAW;
import static org.lwjgl.opengl.GL15.GL_STATIC_DRAW;
import static org.lwjgl.opengl.GL15.glBindBuffer;
import static org.lwjgl.opengl.GL15.glBufferData;
import static org.lwjgl.opengl.GL15.glDeleteBuffers;
import static org.lwjgl.opengl.GL15.glGenBuffers;
import static org.lwjgl.opengl.GL20.GL_COMPILE_STATUS;
import static org.lwjgl.opengl.GL20.GL_FRAGMENT_SHADER;
import static org.lwjgl.opengl.GL20.GL_LINK_STATUS;
import static org.lwjgl.opengl.GL20.GL_VERTEX_SHADER;
import static org.lwjgl.opengl.GL20.glAttachShader;
import static org.lwjgl.opengl.GL20.glCompileShader;
import static org.lwjgl.opengl.GL20.glCreateProgram;
import static org.lwjgl.opengl.GL20.glCreateShader;
import static org.lwjgl.opengl.GL20.glDeleteProgram;
import static org.lwjgl.opengl.GL20.glDeleteShader;
import static org.lwjgl.opengl.GL20.glGetProgrami;
import static org.lwjgl.opengl.GL20.glGetProgramInfoLog;
import static org.lwjgl.opengl.GL20.glGetShaderi;
import static org.lwjgl.opengl.GL20.glGetShaderInfoLog;
import static org.lwjgl.opengl.GL20.glGetUniformLocation;
import static org.lwjgl.opengl.GL20.glLinkProgram;
import static org.lwjgl.opengl.GL20.glShaderSource;
import static org.lwjgl.opengl.GL20.glUniform1f;
import static org.lwjgl.opengl.GL20.glUniform1fv;
import static org.lwjgl.opengl.GL20.glUniform1i;
import static org.lwjgl.opengl.GL20.glUniform2f;
import static org.lwjgl.opengl.GL20.glUniform1iv;
import static org.lwjgl.opengl.GL20.glUniform2fv;
import static org.lwjgl.opengl.GL20.glUniform3f;
import static org.lwjgl.opengl.GL20.glUniform3fv;
import static org.lwjgl.opengl.GL20.glUniform4f;
import static org.lwjgl.opengl.GL20.glUniformMatrix3fv;
import static org.lwjgl.opengl.GL20.glUniformMatrix4fv;
import static org.lwjgl.opengl.GL20.glUseProgram;
import static org.lwjgl.opengl.GL20.glEnableVertexAttribArray;
import static org.lwjgl.opengl.GL20.glVertexAttribPointer;
import static org.lwjgl.opengl.GL30.glBindVertexArray;
import static org.lwjgl.opengl.GL30.glDeleteVertexArrays;
import static org.lwjgl.opengl.GL30.glGenVertexArrays;
import static org.lwjgl.opengl.GL32.GL_PROGRAM_POINT_SIZE;

/**
 * Draws a {@link DrawList} into a {@link GraphicsSurface}.
 *
 * <p>Everything about the picture lives here: the shader program, the uniform locations, the model
 * matrices, the highlight pass. The surface decides where pixels go and the {@link Camera} decides
 * where the viewer is; neither knows about the other. That is what lets one renderer drive both a
 * GLFW window and a widget embedded in someone else's application.</p>
 *
 * <h2>Lifecycle</h2>
 *
 * <ol>
 *   <li>Construct with the shaders to use. Nothing reaches the driver yet.</li>
 *   <li>Call {@link #render(DrawList, Camera, DrawOptions, GraphicsSurface)} once per frame. The
 *       program is compiled on the first call, when a context is known to be current.</li>
 *   <li>Call {@link #close()} before the context is destroyed, on the thread that owns it.</li>
 * </ol>
 *
 * <p>Not thread-safe: one renderer per surface, driven from that surface's UI thread. The standalone
 * viewer used to change camera and visibility flags from the Swing tree while another thread drew,
 * which is why its camera fields were {@code volatile}. Driving the frame from one thread removes
 * the need.</p>
 */
public final class Renderer implements AutoCloseable {

    /**
     * The background a frame is cleared to when nobody has asked for another.
     *
     * <p>Lighter than the near-black early builds used: a CAD part is mostly mid-grey metal, and
     * against a near-black backdrop its edges disappear. This sits far enough below white that a
     * bright part still reads as bright, and it is the colour a host sees when it asks for nothing.</p>
     */
    private static final float DEFAULT_CLEAR_R = 0.29f, DEFAULT_CLEAR_G = 0.30f, DEFAULT_CLEAR_B = 0.33f;

    /**
     * Floats per gizmo vertex: position, normal, colour. {@link GizmoGeometry} writes them in that
     * order, and the vertex attrib pointers below read them back the same way.
     */
    private static final int GIZMO_FLOATS_PER_VERTEX = 10;

    private final Shaders shaders;

    private final GpuBufferCache buffers = new GpuBufferCache();
    // Must be direct: LWJGL hands the address straight to the driver, and a heap buffer would be
    // passed as a bogus pointer.
    private final FloatBuffer matrixBuffer = MemoryUtil.memAllocFloat(16);

    private final Matrix4f view = new Matrix4f();
    private final Matrix4f projection = new Matrix4f();
    private final Matrix4f modelViewProjection = new Matrix4f();
    private final Matrix4f model = new Matrix4f();
    /**
     * The inverse transpose of an entry's model matrix, which is what turns an authored normal into
     * world space. A model matrix scales a mesh, and normals are not points: scaling a normal by the
     * model matrix itself tilts it off the surface whenever the scale is non-uniform.
     */
    private final Matrix3f normalMatrix = new Matrix3f();
    private final FloatBuffer normalMatrixBuffer = MemoryUtil.memAllocFloat(9);
    private final Vector3f eye = new Vector3f();
    private final Vector3f viewDirection = new Vector3f();
    /** Scratch for turning a head-mounted light direction into world space, once per light per frame. */
    private final Vector3f headLightDirection = new Vector3f();

    /**
     * What every frame is cleared to, alpha included.
     *
     * <p>The alpha matters only offscreen: a host reading an {@link OffscreenSurface} back into a PNG
     * gets whatever was cleared between the triangles, so a background at alpha 0 is how a cut-out of
     * the part is produced. On screen the alpha is ignored by the window system, which is why the
     * default is opaque.</p>
     */
    private float backgroundR = DEFAULT_CLEAR_R;
    private float backgroundG = DEFAULT_CLEAR_G;
    private float backgroundB = DEFAULT_CLEAR_B;
    private float backgroundA = 1.0f;

    /**
     * The colour at the top edge of the frame, which differs from the clear colour only when a host
     * has asked for a gradient with {@link #setBackgroundGradient(float, float, float, float, float, float, float)}.
     *
     * <p>Kept separate from the clear colour rather than replacing it: {@code glClearColor} already
     * paints a flat backdrop for free, so the extra pass below runs only when the two ends disagree.
     * The alpha is shared with the bottom edge because a backdrop that fades in and out of
     * transparency is not something a CAD host has ever asked for.</p>
     */
    private float backgroundTopR = DEFAULT_CLEAR_R;
    private float backgroundTopG = DEFAULT_CLEAR_G;
    private float backgroundTopB = DEFAULT_CLEAR_B;

    /** True when the two ends differ, which is the only case the quad pass is worth its cost. */
    private boolean gradient;

    /** The viewport of the frame just drawn, which is what picking has to agree with. */
    private int lastWidth;
    private int lastHeight;

    /**
     * How wide a pixel of that same frame was in scene units, taken from the camera that drew it.
     *
     * <p>Only the camera knows this: a projection matrix says how tall the frustum is and a view
     * matrix only how it is turned, so the eye's distance — the thing that decides how big a pixel
     * is — is in neither of them. Everything measured in pixels against the last frame reads this
     * field instead of trying to rebuild it.</p>
     */
    private float lastWorldUnitsPerPixel;

    private int program;
    private int uModelViewProjection;
    private int uModel;
    private int uCameraPosition;
    private int uViewDirection;
    private int uParallelView;
    private int uCoordinateColorMode;
    private int uNormalMatrix;
    private int uShadingMode;
    private int uHasAuthoredNormal;
    private int uSelected;
    private int uBaseColor;
    private int uAmbientColor;
    private int uSpecularColor;
    private int uEmissionColor;
    private int uShininess;
    private int uGlobalAmbient;
    private int uLightCount;
    private int uLightType;
    private int uLightDir;
    private int uLightColor;
    private int uLightSpecularColor;
    private int uLightPos;
    private int uLightSpot;
    private int uLightRange;

    /**
     * The program, vertex array and uniform locations of the backdrop quad.
     *
     * <p>The quad is four corners in clip space, so it needs no camera, no model matrix and no
     * per-frame buffer work: it is built once alongside the geometry program and only drawn when the
     * two ends of the gradient differ.</p>
     */
    private int backgroundProgram;
    private int uBackgroundBottom;
    private int uBackgroundTop;
    private int backgroundVertexArray;
    private int backgroundBuffer;

    /**
     * The handles of the gizmo to paint over the part, and the vertices built from them.
     *
     * <p>The layout is what the embedding widget asks for; the vertices are rebuilt only when it
     * changed, so an idle frame uploads nothing. They are kept out of the {@link DrawList} on purpose:
     * a handle is not geometry, and putting it in the list would make it pickable as a part and would
     * grow the box the camera frames, so a gizmo would push the scene away as it was being dragged.</p>
     */
    private GizmoLayout gizmoLayout;
    /**
     * The handle the cursor is over, or {@code null}. Only the grip matters — see {@link
     * #setGizmoHover(GizmoHandle)}.
     */
    private GizmoHandle gizmoHovered;
    private float[] gizmoVertices = new float[0];
    private boolean gizmoVerticesStale;

    private int gizmoProgram;
    private int uGizmoModelViewProjection;
    private int uGizmoLightDir;
    private int gizmoVertexArray;
    private int gizmoBuffer;

    /**
     * Whether the frame paints a ground grid under the part. Off until someone asks: a host that
     * embeds the viewer for a snapshot does not want a floor in the cut-out.
     */
    private boolean groundGrid;
    /** The grid the last frame was built for, so a redraw that changed nothing rebuilds nothing. */
    private float gridCenterX, gridPlane, gridCenterZ, gridSizeY, gridStep, gridReach;
    private float[] gridVertices = new float[0];
    private boolean gridVerticesStale;
    private int gridProgram;
    private int uGridModelViewProjection;
    private int uGridFadeOrigin;
    private int uGridFadeRadius;
    private int gridVertexArray;
    private int gridBuffer;
    /** Scratch for the direction the axis bands are extruded perpendicular to. */
    private final Vector3f gridViewDirection = new Vector3f();

    /**
     * The rubber-band rectangle to paint over the frame, in device pixels, or empty for none.
     *
     * <p>Kept out of the {@link DrawList} like the gizmo: it is a gesture, not geometry, and it must
     * not be pickable or widen the box the camera frames. The vertices are rebuilt only when the
     * rectangle moves.</p>
     */
    private float[] marqueeVertices = new float[0];
    private float marqueeX0, marqueeY0, marqueeX1, marqueeY1;
    private boolean marqueeAdditive;
    private int overlayProgram;
    private int uOverlayViewport;
    private int overlayVertexArray;
    private int overlayBuffer;

    /**
     * The light arrays, sized by the same constant the shader's arrays are sized by, so the two can
     * never disagree. Allocated once: a frame uploads at most sixteen lights, and allocating per frame
     * would be the kind of garbage the render loop is meant to avoid.
     */
    private final IntBuffer lightTypeBuffer = MemoryUtil.memAllocInt(RenderScene.MAX_EVALUATED_LIGHTS);
    private final FloatBuffer lightDirBuffer =
            MemoryUtil.memAllocFloat(RenderScene.MAX_EVALUATED_LIGHTS * 3);
    private final FloatBuffer lightColorBuffer =
            MemoryUtil.memAllocFloat(RenderScene.MAX_EVALUATED_LIGHTS * 3);
    private final FloatBuffer lightSpecularColorBuffer =
            MemoryUtil.memAllocFloat(RenderScene.MAX_EVALUATED_LIGHTS * 3);
    private final FloatBuffer lightPosBuffer =
            MemoryUtil.memAllocFloat(RenderScene.MAX_EVALUATED_LIGHTS * 3);
    private final FloatBuffer lightSpotBuffer =
            MemoryUtil.memAllocFloat(RenderScene.MAX_EVALUATED_LIGHTS * 2);
    private final FloatBuffer lightRangeBuffer =
            MemoryUtil.memAllocFloat(RenderScene.MAX_EVALUATED_LIGHTS);

    /**
     * @param shaders the GLSL to compile; see {@link Shaders#DEFAULT}
     */
    public Renderer(Shaders shaders) {
        this.shaders = shaders;
    }

    /**
     * Say what to clear each frame to, alpha included.
     *
     * <p>Components are in [0,1]. An alpha of 0 with an {@link OffscreenSurface} gives a PNG with the
     * part cut out of nothing, which is the only place the alpha is visible: a window's own alpha is
     * decided by the window system, not by this.</p>
     */
    public void setBackgroundColor(float red, float green, float blue, float alpha) {
        backgroundR = red;
        backgroundG = green;
        backgroundB = blue;
        backgroundA = alpha;
        backgroundTopR = red;
        backgroundTopG = green;
        backgroundTopB = blue;
        gradient = false;
    }

    /**
     * Say what the backdrop fades from at the bottom edge of the frame to at the top one.
     *
     * <p>Components are in [0,1]. The fade is vertical in the picture rather than in the world, so
     * rotating the part leaves the backdrop alone, which is what a viewer's gradient has always meant.
     * The alpha applies to both ends: a backdrop that turns transparent towards the ceiling would
     * show whatever is behind the window through the top half of the part.</p>
     *
     * <p>A gradient is painted by a full-screen quad after the clear and before the geometry, so a
     * frame whose two ends are the same colour is still drawn by {@code glClearColor} alone.</p>
     */
    public void setBackgroundGradient(float bottomRed, float bottomGreen, float bottomBlue,
            float topRed, float topGreen, float topBlue, float alpha) {
        backgroundR = bottomRed;
        backgroundG = bottomGreen;
        backgroundB = bottomBlue;
        backgroundA = alpha;
        backgroundTopR = topRed;
        backgroundTopG = topGreen;
        backgroundTopB = topBlue;
        gradient = bottomRed != topRed || bottomGreen != topGreen || bottomBlue != topBlue;
    }

    /** The red the frame is cleared to. */
    public float backgroundRed() {
        return backgroundR;
    }

    /** The green the frame is cleared to. */
    public float backgroundGreen() {
        return backgroundG;
    }

    /** The blue the frame is cleared to. */
    public float backgroundBlue() {
        return backgroundB;
    }

    /** The alpha the frame is cleared to. */
    public float backgroundAlpha() {
        return backgroundA;
    }

    /**
     * Say which gizmo the next frame paints over the part, or {@code null} for none.
     *
     * <p>Nothing is uploaded until the vertices are actually needed, and a layout equal to the one
     * already held rebuilds nothing — a drag redraws sixty times a second while the handles themselves
     * stay put.</p>
     */
    public void setGizmo(GizmoLayout layout) {
        if (gizmoLayout == layout || (gizmoLayout != null && gizmoLayout.equals(layout))) {
            return;
        }
        gizmoLayout = layout;
        gizmoVerticesStale = true;
    }

    /** The gizmo the last frame painted, or {@code null}. */
    public GizmoLayout gizmo() {
        return gizmoLayout;
    }

    /**
     * Say which handle the cursor is over, so the next frame paints that one lit up.
     *
     * <p>{@code null} means no handle is hovered. The handle is remembered by its grip rather than its
     * coordinates — the gizmo is rebuilt around the selection on every frame, so the coordinates a hover
     * was answered with are stale as soon as the part moves, exactly as for a drag. A handle that the
     * layout no longer draws simply lights nothing up.</p>
     *
     * <p>Changing it marks the vertices dirty: the shape of the gizmo is unchanged, but its colours are
     * baked into the vertices, so a hover costs one rebuild of a few hundred vertices and nothing at all
     * while the cursor stays put.</p>
     */
    public void setGizmoHover(GizmoHandle hovered) {
        if (gizmoHovered == hovered
                || (gizmoHovered != null && hovered != null && gleicherGriff(gizmoHovered, hovered))) {
            return;
        }
        gizmoHovered = hovered;
        gizmoVerticesStale = true;
    }

    /** The handle the last frame was asked to light up, or {@code null}. */
    public GizmoHandle gizmoHover() {
        return gizmoHovered;
    }

    /** Whether two handles describe the same grip, ignoring where they happen to sit. */
    private static boolean gleicherGriff(GizmoHandle a, GizmoHandle b) {
        return a.type() == b.type() && a.axis() == b.axis() && a.secondAxis() == b.secondAxis();
    }

    /**
     * Say whether the next frames paint a ground grid under the part.
     *
     * <p>Off by default. A host that captures a cut-out of a part does not want a floor in it, and a
     * grid is a reading aid a user switches on when they want one. Turning it on costs one draw call
     * of a few hundred line vertices, rebuilt only when the scene's bounds or the zoom change.</p>
     */
    public void setGroundGrid(boolean enabled) {
        if (groundGrid == enabled) {
            return;
        }
        groundGrid = enabled;
        gridVerticesStale = true;
    }

    /** Whether the last frame was asked for a ground grid. */
    public boolean groundGrid() {
        return groundGrid;
    }

    /**
     * Say which rubber-band rectangle the next frame paints, or {@code null} for none.
     *
     * <p>The rectangle is given in device pixels with a top-left origin — the same coordinates the
     * widget's mouse events carry — so the border lands exactly under the cursor whatever the display
     * scaling. Nothing is uploaded until a frame actually draws it.</p>
     */
    public void setMarquee(float x0, float y0, float x1, float y1, boolean additive) {
        if (marqueeX0 == x0 && marqueeY0 == y0 && marqueeX1 == x1 && marqueeY1 == y1
                && marqueeAdditive == additive) {
            return;
        }
        marqueeX0 = x0;
        marqueeY0 = y0;
        marqueeX1 = x1;
        marqueeY1 = y1;
        marqueeAdditive = additive;
        marqueeVertices = MarqueeGeometry.interleaved(x0, y0, x1, y1, additive);
    }

    /** Drop the rubber-band rectangle. */
    public void clearMarquee() {
        if (marqueeVertices.length == 0) {
            return;
        }
        marqueeVertices = new float[0];
    }

    /** Whether a rubber-band rectangle is being painted. */
    public boolean marqueeActive() {
        return marqueeVertices.length != 0;
    }

    /**
     * The vertices of the rectangle the next frame would paint, empty for none.
     *
     * <p>Exposed so a host that draws a frame without the decoration — a capture — can put the gesture
     * back afterwards without remembering where the cursor was.</p>
     */
    public float[] marqueeVertices() {
        return marqueeVertices;
    }

    /** Put back vertices taken from {@link #marqueeVertices()}. */
    public void setMarqueeVertices(float[] vertices) {
        marqueeVertices = vertices == null ? new float[0] : vertices;
    }

    /**
     * The handle under a pixel of the frame just drawn, or {@code null}.
     *
     * <p>Measured against the same view and projection that produced those pixels, and against the
     * gizmo the last frame was asked for, so a click cannot answer about a picture that is not on
     * screen. Unlike {@link #pickAt(DrawList, Camera, int, int)} this does not re-frame the camera:
     * the handles were drawn where the camera already had it.</p>
     */
    public GizmoHandle gizmoHandleAt(int x, int y) {
        if (gizmoLayout == null || gizmoLayout.handles().isEmpty() || lastWidth <= 0 || lastHeight <= 0) {
            return null;
        }
        return GizmoHitTest.hit(gizmoLayout, view, projection, lastWidth, lastHeight, x, y,
                worldUnitsPerPixel());
    }

    /**
     * The world units per pixel of the frame just drawn, or 0 before the first frame.
     *
     * <p>Recorded from the camera during {@link #render} rather than worked out afterwards from the
     * matrices, so the answer always belongs to the pixels on screen — which is the only camera a
     * caller such as a drag can be measured against.</p>
     */
    public float worldUnitsPerPixel() {
        return lastWorldUnitsPerPixel;
    }

    /**
     * Puts the viewport bookkeeping back at the frame the window is showing.
     *
     * <p>{@link #render} records the size of whatever surface it was handed, because everything
     * measured in pixels — a pick, a pan, a drag, a fit and a gizmo grab — has to be worth what the
     * user sees. Drawing a second frame somewhere else, such as a capture into an offscreen buffer,
     * overwrites that record with the size of the other surface, and the window then answers clicks
     * against a picture nobody is looking at. A host that captures a 24x24 thumbnail and keeps
     * orbiting the part would find its drags a hundred times too large.</p>
     *
     * <p>Restoring the numbers is not enough on its own: {@code glViewport} is global state, so the
     * window's rectangle has to be re-issued as well, and the surface has to reclaim its own draw
     * target, which {@link GraphicsSurface#bind()} exists for. A window has no target to choose and
     * its {@code bind()} does nothing, which is why this takes the surface rather than assuming one.</p>
     *
     * <p>No frame is drawn. The pixels already in the window's framebuffer are the ones the record
     * describes, so claiming the target back and re-issuing the viewport is all it takes; a host that
     * wants the window to show the new state asks for a frame itself.</p>
     *
     * @param surface             the surface whose frame is being restored
     * @param width               its width in device pixels
     * @param height              its height in device pixels
     * @param worldUnitsPerPixel  how wide a pixel of that frame was, from the camera that drew it
     */
    public void restoreWindow(GraphicsSurface surface, int width, int height, float worldUnitsPerPixel) {
        surface.bind();
        glViewport(0, 0, Math.max(1, width), Math.max(1, height));
        lastWidth = width;
        lastHeight = height;
        lastWorldUnitsPerPixel = worldUnitsPerPixel;
    }

    /**
     * Draw one frame and hand it to the surface.
     *
     * @param draw    what to draw, from {@code DrawList.from(scene)}; a node's geometry is
     *                uploaded the first time it is seen
     * @param camera  where the viewer is; framed on the scene automatically
     * @param options faces, edges, vertices and the colour mode
     * @param surface where the pixels go
     */
    public void render(DrawList draw, Camera camera, DrawOptions options, GraphicsSurface surface) {
        int width = surface.width();
        int height = surface.height();
        if (width <= 0 || height <= 0) {
            return; // widget not realized yet; a zero viewport is undefined and clears nothing
        }

        if (program == 0) {
            createProgram(draw);
        }
        buffers.sync(draw);
        camera.frame(draw.centerX(), draw.centerY(), draw.centerZ(), draw.extent(),
                draw.sizeX(), draw.sizeY(), draw.sizeZ());

        lastWidth = width;
        lastHeight = height;
        lastWorldUnitsPerPixel = camera.worldUnitsPerPixel(height);
        glViewport(0, 0, width, height);
        glClearColor(backgroundR, backgroundG, backgroundB, backgroundA);
        glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
        drawBackground();
        glEnable(GL_DEPTH_TEST);
        glEnable(GL_PROGRAM_POINT_SIZE);

        camera.viewMatrix(view);
        camera.projectionMatrix(projection, (float) width / Math.max(1, height));
        projection.mul(view, modelViewProjection);

        drawGrid(camera, draw);

        glUseProgram(program);
        glUniformMatrix4fv(uModelViewProjection, false, upload(modelViewProjection));
        camera.eye(eye);
        glUniform3f(uCameraPosition, eye.x, eye.y, eye.z);
        boolean parallel = camera.projection() instanceof Projection.Orthographic;
        camera.viewDirectionTowardsViewer(viewDirection);
        glUniform3f(uViewDirection, viewDirection.x, viewDirection.y, viewDirection.z);
        glUniform1i(uParallelView, parallel ? 1 : 0);
        glUniform1i(uCoordinateColorMode, options.coordinateColor() ? 1 : 0);
        glUniform1i(uShadingMode, options.shading() == ShadingMode.FLAT ? 1 : 0);
        glUniform1f(uGlobalAmbient, draw.globalAmbient());
        uploadLights(draw.lights(), view);

        for (DrawList.Entry entry : draw.entries()) {
            if (!entry.translucent()) {
                drawEntry(entry, options);
            }
        }

        // See-through parts go last, farthest first, with depth writes off: drawing them in scene
        // order would let a part nearer the eye be painted over by one behind it.
        List<DrawList.Entry> translucent = null;
        for (DrawList.Entry entry : draw.entries()) {
            if (entry.translucent()) {
                if (translucent == null) {
                    translucent = new ArrayList<>();
                }
                translucent.add(entry);
            }
        }
        if (translucent != null) {
            translucent.sort(Comparator.comparingDouble(entry -> -depthFromViewer(entry, eye, viewDirection, parallel)));
            glEnable(GL_BLEND);
            glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
            glDepthMask(false);
            for (DrawList.Entry entry : translucent) {
                drawEntry(entry, options);
            }
            glDepthMask(true);
            glDisable(GL_BLEND);
        }

        drawGizmo(camera);
        drawMarquee();

        glUseProgram(0);
        surface.present();
    }

    /**
     * Paint the handles over everything the frame holds.
     *
     * <p>Depth writes stay off and blending stays on, so a handle that pokes inside a part still reads
     * as a handle rather than as a shard of the part. Depth testing goes off entirely: {@link
     * io.github.tomusin.voyager.viewer.gizmo.GizmoHitTest} answers a grab from the screen rectangle of
     * a handle and knows nothing about what stands in front of it, so a handle hidden by the part would
     * still drag and the user would pull an invisible line. Drawing every handle is what makes the
     * picture and the grab agree, and it is what the tools of this kind do.</p>
     */
    private void drawGizmo(Camera camera) {
        if (gizmoLayout == null || gizmoLayout.handles().isEmpty()) {
            return;
        }
        if (gizmoVerticesStale) {
            gizmoVertices = GizmoGeometry.interleaved(gizmoLayout, lastWorldUnitsPerPixel, gizmoHovered);
            gizmoVerticesStale = false;
        }
        if (gizmoVertices.length == 0) {
            return;
        }
        if (gizmoProgram == 0) {
            createGizmoProgram();
        }
        glUseProgram(gizmoProgram);
        glUniformMatrix4fv(uGizmoModelViewProjection, false, upload(modelViewProjection));
        // The handles face the viewer, so the shading key is the direction the eye looks from, not a
        // light of the file: a handle must look the same in a dark scene as in a bright one.
        glUniform3f(uGizmoLightDir, viewDirection.x, viewDirection.y, viewDirection.z);

        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glDisable(GL_DEPTH_TEST);
        glDepthMask(false);
        glBindVertexArray(gizmoVertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, gizmoBuffer);
        glBufferData(GL_ARRAY_BUFFER, gizmoVertices, GL_DYNAMIC_DRAW);
        glDrawArrays(GL_TRIANGLES, 0, gizmoVertices.length / GIZMO_FLOATS_PER_VERTEX);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);
        glDepthMask(true);
        glEnable(GL_DEPTH_TEST);
        glDisable(GL_BLEND);
    }

    /**
     * Paint the rubber-band rectangle over everything.
     *
     * <p>It is drawn in device pixels with depth off, so it reads the same at every zoom and hides
     * nothing of interest: the rectangle is a gesture the user is making, and it has to stay legible
     * over both a bright part and a dark one — hence the translucent fill inside an opaque border.</p>
     */
    private void drawMarquee() {
        if (marqueeVertices.length == 0) {
            return;
        }
        if (overlayProgram == 0) {
            createOverlayProgram();
        }
        glUseProgram(overlayProgram);
        glUniform2f(uOverlayViewport, lastWidth, lastHeight);
        glDisable(GL_DEPTH_TEST);
        glDepthMask(false);
        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glBindVertexArray(overlayVertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, overlayBuffer);
        glBufferData(GL_ARRAY_BUFFER, marqueeVertices, GL_DYNAMIC_DRAW);
        glDrawArrays(GL_TRIANGLES, 0, marqueeVertices.length / MarqueeGeometry.FLOATS_PER_VERTEX);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);
        glDepthMask(true);
        glEnable(GL_DEPTH_TEST);
        glDisable(GL_BLEND);
    }

    /**
     * Paint the space behind the part when a gradient was asked for.
     *
     * <p>A flat backdrop is already the {@code glClearColor} the frame was cleared to, so this returns
     * without touching the driver in that case. When it does draw, it goes down before any geometry
     * and with depth writes off: the quad sits at a fixed clip-space depth, and letting it write depth
     * would put the whole scene behind it.</p>
     */
    private void drawBackground() {
        if (!gradient) {
            return;
        }
        if (backgroundProgram == 0) {
            createBackgroundProgram();
        }
        glDisable(GL_DEPTH_TEST);
        glUseProgram(backgroundProgram);
        glUniform4f(uBackgroundBottom, backgroundR, backgroundG, backgroundB, backgroundA);
        glUniform4f(uBackgroundTop, backgroundTopR, backgroundTopG, backgroundTopB, backgroundA);
        glBindVertexArray(backgroundVertexArray);
        glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
        glBindVertexArray(0);
        glEnable(GL_DEPTH_TEST);
    }

    /**
     * Paint the ground grid, when one was asked for.
     *
     * <p>It goes down after the backdrop and before any geometry, with the depth test and depth writes
     * both on: the grid is a floor, so a part standing on it has to hide it, and a grid painted over
     * the part would read as a cage around it. Blending is on because the lines fade out towards the
     * edge of the grid, and the fragment shader discards what has faded away entirely so the fade
     * cannot write depth in front of a part.</p>
     *
     * <p>The vertices are rebuilt only when the scene's bounds or the cell size change. The cell size
     * follows the zoom, so orbiting rebuilds nothing while zooming rebuilds at the handful of power-of
     * two steps the grid uses — which is what keeps a sixty-frame drag free of grid arithmetic.</p>
     */
    private void drawGrid(Camera camera, DrawList draw) {
        if (!groundGrid) {
            return;
        }
        float step = GroundGrid.step(draw.extent(), lastWorldUnitsPerPixel);
        float reach = GroundGrid.halfReach(draw.sizeX(), draw.sizeZ(), step);
        float plane = GroundGrid.planeHeight(draw.centerY(), draw.sizeY(), step);
        if (gridVerticesStale || step != gridStep || reach != gridReach || plane != gridPlane
                || draw.centerX() != gridCenterX || draw.centerZ() != gridCenterZ
                || draw.sizeY() != gridSizeY) {
            gridVertices = GroundGrid.vertices(draw.centerX(), plane, draw.centerZ(), draw.sizeY(),
                    step, reach);
            gridStep = step;
            gridReach = reach;
            gridPlane = plane;
            gridCenterX = draw.centerX();
            gridCenterZ = draw.centerZ();
            gridSizeY = draw.sizeY();
            gridVerticesStale = false;
        }
        if (gridVertices.length == 0) {
            return;
        }
        if (gridProgram == 0) {
            createGridProgram();
        }
        glUseProgram(gridProgram);
        glUniformMatrix4fv(uGridModelViewProjection, false, upload(modelViewProjection));
        // The fade is centred on the part rather than on the eye, so the grid looks the same however
        // the part is orbited; a fade that followed the camera would slide across the floor.
        glUniform3f(uGridFadeOrigin, draw.centerX(), plane, draw.centerZ());
        glUniform1f(uGridFadeRadius, GroundGrid.fadeRadius(reach));

        glEnable(GL_BLEND);
        glBlendFunc(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
        glBindVertexArray(gridVertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, gridBuffer);
        glBufferData(GL_ARRAY_BUFFER, gridVertices, GL_DYNAMIC_DRAW);
        glDrawArrays(GL_LINES, 0, gridVertices.length / GroundGrid.FLOATS_PER_VERTEX);
        // The axes are bands of two triangles rather than wide lines: a core-profile driver refuses a
        // line width above one (this one answers glLineWidth(2) with GL_INVALID_OPERATION and leaves the
        // width at one), so a wider axis has to be geometry. The width is measured in device pixels, so
        // the bands stay two pixels thick however far the camera is zoomed.
        // They also run further than the raster they lie on, and fade over their own radius: a band that
        // stopped with the ruler reads as a bar painted on the floor, and in a picture of a part it
        // reads as a stray red line. Measured in pixels, the axes reach the edge of the view at any zoom.
        float achsenReach = GroundGrid.axisReach(reach, lastWidth, lastHeight, lastWorldUnitsPerPixel);
        float[] achsen = GroundGrid.axisRibbons(draw.centerX(), plane, draw.centerZ(), draw.sizeY(),
                achsenReach, GroundGrid.ACHSEN_BREITE_PX * 0.5f * lastWorldUnitsPerPixel,
                camera.viewDirectionTowardsViewer(gridViewDirection));
        if (achsen.length > 0) {
            glUniform1f(uGridFadeRadius, GroundGrid.axisFadeRadius(achsenReach));
            glBufferData(GL_ARRAY_BUFFER, achsen, GL_DYNAMIC_DRAW);
            glDrawArrays(GL_TRIANGLES, 0, achsen.length / GroundGrid.FLOATS_PER_VERTEX);
            glUniform1f(uGridFadeRadius, GroundGrid.fadeRadius(reach));
        }
        glBindBuffer(GL_ARRAY_BUFFER, 0);
        glBindVertexArray(0);
        glDisable(GL_BLEND);
        glUseProgram(program);
    }

    /**
     * Compile the grid program and build its (initially empty) vertex array.
     *
     * <p>Like the handles, the buffer is refilled when the grid is rebuilt rather than kept in a second
     * set of buffers: the grid is a few hundred vertices, and a second lifetime to track would cost
     * more than the upload.</p>
     */
    private void createGridProgram() {
        int vs = compileShader(GL_VERTEX_SHADER, shaders.grid().vertex());
        int fs = compileShader(GL_FRAGMENT_SHADER, shaders.grid().fragment());
        int linked = glCreateProgram();
        glAttachShader(linked, vs);
        glAttachShader(linked, fs);
        glLinkProgram(linked);
        if (glGetProgrami(linked, GL_LINK_STATUS) == GL_FALSE) {
            String log = glGetProgramInfoLog(linked);
            glDeleteShader(vs);
            glDeleteShader(fs);
            throw new IllegalStateException("Grid shader link failed: " + log);
        }
        glDeleteShader(vs);
        glDeleteShader(fs);
        gridProgram = linked;
        uGridModelViewProjection = glGetUniformLocation(linked, "uMVP");
        uGridFadeOrigin = glGetUniformLocation(linked, "uFadeOrigin");
        uGridFadeRadius = glGetUniformLocation(linked, "uFadeRadius");

        gridVertexArray = glGenVertexArrays();
        gridBuffer = glGenBuffers();
        glBindVertexArray(gridVertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, gridBuffer);
        glBufferData(GL_ARRAY_BUFFER, new float[0], GL_DYNAMIC_DRAW);
        int stride = GroundGrid.FLOATS_PER_VERTEX * Float.BYTES;
        glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0);
        glVertexAttribPointer(1, 4, GL_FLOAT, false, stride, 3L * Float.BYTES);
        glEnableVertexAttribArray(0);
        glEnableVertexAttribArray(1);
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
    }

    private void createBackgroundProgram() {
        int vs = compileShader(GL_VERTEX_SHADER, shaders.background().vertex());
        int fs = compileShader(GL_FRAGMENT_SHADER, shaders.background().fragment());
        int linked = glCreateProgram();
        glAttachShader(linked, vs);
        glAttachShader(linked, fs);
        glLinkProgram(linked);
        if (glGetProgrami(linked, GL_LINK_STATUS) == GL_FALSE) {
            String log = glGetProgramInfoLog(linked);
            glDeleteShader(vs);
            glDeleteShader(fs);
            throw new IllegalStateException("Background shader link failed: " + log);
        }
        glDeleteShader(vs);
        glDeleteShader(fs);
        backgroundProgram = linked;
        uBackgroundBottom = glGetUniformLocation(linked, "uBackgroundBottom");
        uBackgroundTop = glGetUniformLocation(linked, "uBackgroundTop");

        backgroundVertexArray = glGenVertexArrays();
        backgroundBuffer = glGenBuffers();
        glBindVertexArray(backgroundVertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, backgroundBuffer);
        glBufferData(GL_ARRAY_BUFFER, new float[] {
                -1.0f, -1.0f, 1.0f, -1.0f, -1.0f, 1.0f, 1.0f, 1.0f,
        }, GL_STATIC_DRAW);
        glVertexAttribPointer(0, 2, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(0);
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
    }

    /**
     * Compile the handle program and build its (initially empty) vertex array.
     *
     * <p>The buffer is filled per frame rather than once: the handles move with the selection, and a
     * few hundred vertices is far cheaper to re-upload than to keep a second copy of the geometry
     * machinery for them.</p>
     */
    private void createGizmoProgram() {
        int vs = compileShader(GL_VERTEX_SHADER, shaders.gizmo().vertex());
        int fs = compileShader(GL_FRAGMENT_SHADER, shaders.gizmo().fragment());
        int linked = glCreateProgram();
        glAttachShader(linked, vs);
        glAttachShader(linked, fs);
        glLinkProgram(linked);
        if (glGetProgrami(linked, GL_LINK_STATUS) == GL_FALSE) {
            String log = glGetProgramInfoLog(linked);
            glDeleteShader(vs);
            glDeleteShader(fs);
            throw new IllegalStateException("Gizmo shader link failed: " + log);
        }
        glDeleteShader(vs);
        glDeleteShader(fs);
        gizmoProgram = linked;
        uGizmoModelViewProjection = glGetUniformLocation(linked, "uMVP");
        uGizmoLightDir = glGetUniformLocation(linked, "uLightDir");

        gizmoVertexArray = glGenVertexArrays();
        gizmoBuffer = glGenBuffers();
        glBindVertexArray(gizmoVertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, gizmoBuffer);
        glBufferData(GL_ARRAY_BUFFER, new float[0], GL_DYNAMIC_DRAW);
        int stride = GIZMO_FLOATS_PER_VERTEX * Float.BYTES;
        glVertexAttribPointer(0, 3, GL_FLOAT, false, stride, 0);
        glVertexAttribPointer(1, 3, GL_FLOAT, false, stride, 3L * Float.BYTES);
        glVertexAttribPointer(2, 4, GL_FLOAT, false, stride, 6L * Float.BYTES);
        glEnableVertexAttribArray(0);
        glEnableVertexAttribArray(1);
        glEnableVertexAttribArray(2);
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
    }

    /**
     * Compile the screen-space overlay program and build its (initially empty) vertex array.
     *
     * <p>One program covers every flat pixel-space decoration the viewer draws, so a rubber band costs
     * no shader work at all once the geometry program is up.</p>
     */
    private void createOverlayProgram() {
        int vs = compileShader(GL_VERTEX_SHADER, shaders.overlay().vertex());
        int fs = compileShader(GL_FRAGMENT_SHADER, shaders.overlay().fragment());
        int linked = glCreateProgram();
        glAttachShader(linked, vs);
        glAttachShader(linked, fs);
        glLinkProgram(linked);
        if (glGetProgrami(linked, GL_LINK_STATUS) == GL_FALSE) {
            String log = glGetProgramInfoLog(linked);
            glDeleteShader(vs);
            glDeleteShader(fs);
            throw new IllegalStateException("Overlay shader link failed: " + log);
        }
        glDeleteShader(vs);
        glDeleteShader(fs);
        overlayProgram = linked;
        uOverlayViewport = glGetUniformLocation(linked, "uViewport");

        overlayVertexArray = glGenVertexArrays();
        overlayBuffer = glGenBuffers();
        glBindVertexArray(overlayVertexArray);
        glBindBuffer(GL_ARRAY_BUFFER, overlayBuffer);
        glBufferData(GL_ARRAY_BUFFER, new float[0], GL_DYNAMIC_DRAW);
        int stride = MarqueeGeometry.FLOATS_PER_VERTEX * Float.BYTES;
        glVertexAttribPointer(0, 2, GL_FLOAT, false, stride, 0);
        glVertexAttribPointer(1, 4, GL_FLOAT, false, stride, 2L * Float.BYTES);
        glEnableVertexAttribArray(0);
        glEnableVertexAttribArray(1);
        glBindVertexArray(0);
        glBindBuffer(GL_ARRAY_BUFFER, 0);
    }

    private void drawEntry(DrawList.Entry entry, DrawOptions options) {
        GpuBufferCache.GpuMesh mesh = buffers.meshFor(entry.mesh());
        if (mesh == null) {
            return;
        }
        model.set(entry.modelMatrix());
        glUniformMatrix4fv(uModel, false, upload(model));
        // Authored normals live in the mesh's own space, so each entry needs its own normal matrix;
        // a scaled or sheared edit transform would otherwise light the part as if it were untouched.
        // joml's normal() is the inverse transpose, and returns null for a singular matrix — a part
        // scaled flat to zero has no meaningful surface orientation, so it keeps the identity.
        if (model.normal(normalMatrix) == null) {
            normalMatrix.identity();
        }
        normalMatrixBuffer.clear();
        normalMatrix.get(normalMatrixBuffer);
        glUniformMatrix3fv(uNormalMatrix, false, normalMatrixBuffer);
        glUniform1i(uHasAuthoredNormal, mesh.normalVbo() != 0 ? 1 : 0);
        float[] rgba = entry.rgba();
        glUniform4f(uBaseColor, rgba[0], rgba[1], rgba[2], rgba[3]);
        // The reflection travels with the entry, so a part authored glossy next to one authored matte
        // draws differently without the renderer knowing anything about materials.
        float[] shading = entry.shading();
        glUniform3f(uAmbientColor, shading[0], shading[1], shading[2]);
        glUniform3f(uSpecularColor, shading[3], shading[4], shading[5]);
        glUniform3f(uEmissionColor, shading[6], shading[7], shading[8]);
        glUniform1f(uShininess, shading[9]);
        drawMesh(mesh, entry.selected(), options);
    }

    /**
     * How far an entry's geometry sits from the viewer, measured at the centroid of its vertices.
     *
     * <p>A centroid is not a depth sort for interpenetrating parts, but it is enough to order the
     * separate shells a CAD assembly is made of, and it costs one pass over vertices that are already
     * in memory rather than a per-triangle sort per frame.</p>
     *
     * <p>In a parallel projection the eye is not a place, so the measure is how far along the view
     * axis the centroid sits — which is what the depth buffer sorts on, and what a distance to a
     * nonexistent eye cannot give.</p>
     */
    private static float depthFromViewer(DrawList.Entry entry, Vector3f eye, Vector3f viewDirection,
            boolean parallel) {
        float[] positions = entry.mesh().positions();
        if (positions.length < 3) {
            return 0.0f;
        }
        float[] model = entry.modelMatrix();
        double x = 0.0, y = 0.0, z = 0.0;
        int vertices = 0;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            float px = positions[i], py = positions[i + 1], pz = positions[i + 2];
            if (!Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(pz)) {
                continue;
            }
            x += model[0] * px + model[4] * py + model[8] * pz + model[12];
            y += model[1] * px + model[5] * py + model[9] * pz + model[13];
            z += model[2] * px + model[6] * py + model[10] * pz + model[14];
            vertices++;
        }
        if (vertices == 0) {
            return 0.0f;
        }
        double cx = x / vertices;
        double cy = y / vertices;
        double cz = z / vertices;
        if (parallel) {
            // The view direction points from the picture towards the viewer, so a shell further away
            // projects to a smaller value. Negating it puts both kinds of projection on the same scale:
            // bigger always means further from whoever is looking, which is the order the caller wants.
            return (float) -((cx - eye.x) * viewDirection.x + (cy - eye.y) * viewDirection.y
                    + (cz - eye.z) * viewDirection.z);
        }
        double dx = cx - eye.x;
        double dy = cy - eye.y;
        double dz = cz - eye.z;
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** How many nodes currently hold buffers; useful to a host that wants to report load. */
    public int gpuMeshCount() {
        return buffers.size();
    }

    /**
     * Pull the camera in until the part fills the viewport of the frame last drawn.
     *
     * <p>The aspect ratio comes from that frame because a fit is only meaningful against a window.
     * Before the first {@link #render} there is no window, so this leaves the camera alone rather
     * than guessing at one.</p>
     */
    public void fitAll(Camera camera) {
        camera.fitAll(viewportAspect());
    }

    /**
     * Pull the camera in until one node and its subtree fill the viewport of the frame last drawn.
     *
     * <p>The pivot stays put, so the view keeps turning about the point it was already turning about
     * and only the distance changes. That is the difference from a fit of the whole scene, and it is
     * what makes this usable as a "zoom to selection": the part grows without the rest of the assembly
     * sliding out of the picture.</p>
     *
     * <p>A null node, or one whose subtree holds no usable geometry, falls back to framing the whole
     * scene, which is what a user who clicked empty space expects. As with {@link #fitAll(Camera)},
     * before the first {@link #render} there is no viewport, so nothing moves.</p>
     */
    public void fitSelection(Camera camera, RenderSceneNode node) {
        float aspect = viewportAspect();
        DrawList.BoundingBox bounds = DrawList.boundsOf(node);
        if (bounds.isEmpty()) {
            camera.fitAll(aspect);
            return;
        }
        camera.fitAround(bounds.centerX(), bounds.centerY(), bounds.centerZ(),
                bounds.sizeX(), bounds.sizeY(), bounds.sizeZ(), aspect);
    }

    /**
     * Move the camera in until one node and its subtree fill the viewport, and look at that node.
     *
     * <p>The pair to {@link #fitSelection(Camera, RenderSceneNode)}, and the difference is the pivot:
     * a fit of the selection keeps the point the camera has been turning about, which leaves a part at
     * the edge of a large assembly small, because the framing has to leave room for the wide circle it
     * sweeps as the view turns. This carries the pivot to the part instead, so the part is framed by
     * its own size and arrives in the middle of the picture. The orientation is untouched, so nothing
     * spins on the way in.</p>
     *
     * <p>A null node, or one whose subtree holds no usable geometry, falls back to framing the whole
     * scene. As with the other fits, this is measured against the frame last drawn, so before the first
     * {@link #render} there is no viewport and nothing moves.</p>
     */
    public void flyTo(Camera camera, RenderSceneNode node) {
        float aspect = viewportAspect();
        DrawList.BoundingBox bounds = DrawList.boundsOf(node);
        if (bounds.isEmpty()) {
            camera.fitAll(aspect);
            return;
        }
        camera.focusOn(bounds.centerX(), bounds.centerY(), bounds.centerZ(),
                bounds.sizeX(), bounds.sizeY(), bounds.sizeZ(), aspect);
    }

    /**
     * The rectangle the frame last drawn was painted into.
     *
     * <p>{@link #viewportAspect()} is the number the maths needs; this is the number a host needs when
     * a fit looks wrong, because it can be set beside the size of the widget on screen. When the two
     * disagree, the fit was measured against a rectangle the user is not looking at.</p>
     */
    public Viewport viewport() {
        return new Viewport(lastWidth, lastHeight);
    }

    /** The width over the height of the frame last drawn, or zero when nothing has been drawn yet. */
    public float viewportAspect() {
        return lastHeight > 0 ? (float) lastWidth / lastHeight : 0.0f;
    }

    /**
     * Slides the picture sideways by a drag measured in device pixels.
     *
     * <p>The pixel counts are converted to world units against the frame last drawn, which is the only
     * frame the user can see the drag in. Before the first {@link #render} there is no window, so this
     * leaves the camera alone rather than guessing at one.</p>
     */
    public void pan(Camera camera, float dxPixels, float dyPixels) {
        camera.panBy(dxPixels, dyPixels, lastHeight);
    }

    /**
     * Zooms about a pixel of the frame last drawn, so the picture under that pixel stays under it.
     *
     * <p>Measured against the frame last drawn like {@link #pan(Camera, float, float)}: before the first
     * {@link #render} there is no window to scale against, so this degrades to a plain
     * {@link Camera#zoomBy(float)} about the pivot rather than guessing at a viewport.</p>
     */
    public void zoomAt(Camera camera, float factor, float xPx, float yPx) {
        if (lastHeight <= 0) {
            camera.zoomBy(factor);
            return;
        }
        camera.zoomAt(factor, xPx, yPx, lastWidth, lastHeight);
    }

    /**
     * The world-space offset that would carry the geometry with a drag of {@code dxPixels} right and
     * {@code dyPixels} down, written into {@code dest}.
     *
     * <p>This is what a drag-the-part gesture needs: the same arithmetic as {@link #pan(Camera, float,
     * float)} with the sign the parts rather than the camera should move by. Measured against the frame
     * last drawn, so before the first {@link #render} {@code dest} is left alone.</p>
     */
    public void moveInPlane(Camera camera, float dxPixels, float dyPixels, Vector3f dest) {
        camera.planeOffsetBy(dxPixels, dyPixels, lastHeight, dest);
    }

    /**
     * The world-space offset that pushes geometry along the line of sight by {@code pixels}, written
     * into {@code dest}. Positive moves towards the viewer.
     *
     * <p>The depth a drag is worth is the same pixel scale a pan uses, so a part moved this way appears
     * to travel as far as the cursor. Measured against the frame last drawn, so before the first
     * {@link #render} {@code dest} is left alone.</p>
     */
    public void moveTowardsViewer(Camera camera, float pixels, Vector3f dest) {
        float perPixel = camera.worldUnitsPerPixel(lastHeight);
        if (perPixel <= 0.0f) {
            return;
        }
        camera.viewDirectionTowardsViewer(dest);
        dest.mul(perPixel * pixels);
    }

    /**
     * The node drawn at a pixel of the frame just drawn, or null when the pixel is off the geometry.
     *
     * <p>The viewport size is the one {@link #render} used, so a click cannot be answered against a
     * different picture than the one on screen. No OpenGL is involved; see {@link Picker}.</p>
     */
    public RenderSceneNode pickAt(DrawList draw, Camera camera, int x, int y) {
        return draw == null ? null : Picker.pickAt(draw, camera, lastWidth, lastHeight, x, y);
    }

    private void drawMesh(GpuBufferCache.GpuMesh mesh, boolean selected, DrawOptions options) {
        glBindVertexArray(mesh.vao());
        glUniform1i(uSelected, selected ? 1 : 0);

        if (mesh.hasTopology()) {
            if (options.faces()) {
                glPolygonMode(GL_FRONT_AND_BACK, GL_FILL);
                glDrawElements(GL_TRIANGLES, mesh.triangleIndexCount(), GL_UNSIGNED_INT, 0);
            }
            if (options.edges()) {
                glPolygonMode(GL_FRONT_AND_BACK, GL_LINE);
                // No glLineWidth here: a core-profile driver rejects a width above one outright, so the
                // call would only add a GL_INVALID_OPERATION to the frame. Edges are one pixel wide.
                glDrawElements(GL_TRIANGLES, mesh.triangleIndexCount(), GL_UNSIGNED_INT, 0);
                glPolygonMode(GL_FRONT_AND_BACK, GL_FILL);
            }
        }
        if (options.vertices()) {
            mesh.drawPoints();
        }
        glBindVertexArray(0);
    }

    /**
     * Upload the lights this frame evaluates.
     *
     * <p>A count of zero is what the shader's built-in studio look keys off, so a scene with no
     * registered lights draws exactly as it did before the scene model knew about lights. The arrays
     * are filled from index 0 and only the first {@code count} entries are read by the shader, so
     * whatever a previous frame left in the rest is never looked at.</p>
     */
    private void uploadLights(List<Light> lights, Matrix4fc view) {
        int count = Math.min(lights.size(), RenderScene.MAX_EVALUATED_LIGHTS);
        lightTypeBuffer.clear();
        lightDirBuffer.clear();
        lightColorBuffer.clear();
        lightSpecularColorBuffer.clear();
        lightPosBuffer.clear();
        lightSpotBuffer.clear();
        lightRangeBuffer.clear();
        for (int i = 0; i < count; i++) {
            Light light = lights.get(i);
            lightTypeBuffer.put(light.kind() == LightKind.DIRECTIONAL ? 0 : light.kind() == LightKind.POINT ? 1 : 2);
            if (light.headMounted()) {
                // The rig rides with the eye, so the direction the host gave is the one that points
                // that way when the camera looks straight ahead; the view matrix's rotation turns it
                // back into world space, which is where the shader shades.
                headMountedDirection(light, view, headLightDirection);
                lightDirBuffer.put(headLightDirection.x()).put(headLightDirection.y())
                        .put(headLightDirection.z());
            } else {
                lightDirBuffer.put(light.directionX()).put(light.directionY()).put(light.directionZ());
            }
            lightColorBuffer.put(light.red()).put(light.green()).put(light.blue());
            lightSpecularColorBuffer.put(light.specularRed()).put(light.specularGreen())
                    .put(light.specularBlue());
            lightPosBuffer.put(light.positionX()).put(light.positionY()).put(light.positionZ());
            // The cone goes up as cosines: the shader compares a dot product against them, and a
            // per-fragment cos() of an angle in degrees is work nobody asked for.
            lightSpotBuffer.put((float) Math.cos(Math.toRadians(light.innerAngleDegrees())))
                    .put((float) Math.cos(Math.toRadians(light.outerAngleDegrees())));
            lightRangeBuffer.put(light.range());
        }
        lightTypeBuffer.flip();
        lightDirBuffer.flip();
        lightColorBuffer.flip();
        lightSpecularColorBuffer.flip();
        lightPosBuffer.flip();
        lightSpotBuffer.flip();
        lightRangeBuffer.flip();

        glUniform1i(uLightCount, count);
        glUniform1iv(uLightType, lightTypeBuffer);
        glUniform3fv(uLightDir, lightDirBuffer);
        glUniform3fv(uLightColor, lightColorBuffer);
        glUniform3fv(uLightSpecularColor, lightSpecularColorBuffer);
        glUniform3fv(uLightPos, lightPosBuffer);
        glUniform2fv(uLightSpot, lightSpotBuffer);
        glUniform1fv(uLightRange, lightRangeBuffer);
    }

    /**
     * The direction a head-mounted light points in world space, given the frame's view matrix.
     *
     * <p>The view matrix maps world directions onto the camera's axes, so the rotation that takes a
     * camera-space direction back to world space is its transpose. Only the 3x3 is used: a light
     * direction is not moved by the camera's translation. The result is not re-normalised because a
     * transpose of an orthonormal rotation is itself a rotation, and the incoming direction is already
     * a unit vector.</p>
     */
    static Vector3f headMountedDirection(Light light, Matrix4fc view, Vector3f out) {
        return out.set(light.directionX(), light.directionY(), light.directionZ()).mulTransposeDirection(view);
    }

    /**
     * Copy a matrix into the reusable off-heap buffer.
     *
     * <p>Do not {@code flip()} afterwards. joml copies through the buffer's address without
     * advancing its position, so a flip would set the limit to zero and LWJGL would upload no
     * floats at all — the uniform would keep the driver's default zeros and every vertex would
     * collapse to clip space's origin. {@code clear()} already leaves the whole buffer readable.</p>
     */
    private FloatBuffer upload(Matrix4f matrix) {
        copy(matrix, matrixBuffer);
        return matrixBuffer;
    }

    /**
     * The copy {@link #upload} relies on, split out so the trap can be tested without a driver.
     *
     * <p>{@code target} must still hold all sixteen floats afterwards, with its position at zero and
     * its limit at its capacity — that is what LWJGL needs to hand the driver a full matrix.</p>
     */
    static void copy(Matrix4fc matrix, FloatBuffer target) {
        target.clear();
        matrix.get(target);
    }

    /**
     * Compile the program, baking the scene's centre and extent into the source.
     *
     * <p>The shaders cannot know what units a CAD file uses, so the scene volume is substituted as
     * literals. Doing it once, on the first frame, keeps the coordinate-colour mapping scale-free
     * without a re-link per frame.</p>
     */
    private void createProgram(DrawList bounds) {
        int vs = compileShader(GL_VERTEX_SHADER, substituteShaderConstants(shaders.vertex(), bounds));
        int fs = compileShader(GL_FRAGMENT_SHADER, substituteShaderConstants(shaders.fragment(), bounds));
        int linked = glCreateProgram();
        glAttachShader(linked, vs);
        glAttachShader(linked, fs);
        glLinkProgram(linked);
        if (glGetProgrami(linked, GL_LINK_STATUS) == GL_FALSE) {
            String log = glGetProgramInfoLog(linked);
            glDeleteShader(vs);
            glDeleteShader(fs);
            throw new IllegalStateException("Shader link failed: " + log);
        }
        glDeleteShader(vs);
        glDeleteShader(fs);
        program = linked;

        uModelViewProjection = glGetUniformLocation(program, "uMVP");
        uModel = glGetUniformLocation(program, "uModel");
        uCameraPosition = glGetUniformLocation(program, "uCameraPosition");
        uViewDirection = glGetUniformLocation(program, "uViewDirection");
        uParallelView = glGetUniformLocation(program, "uParallelView");
        uCoordinateColorMode = glGetUniformLocation(program, "uCoordinateColorMode");
        uNormalMatrix = glGetUniformLocation(program, "uNormalMatrix");
        uShadingMode = glGetUniformLocation(program, "uShadingMode");
        uHasAuthoredNormal = glGetUniformLocation(program, "uHasAuthoredNormal");
        uSelected = glGetUniformLocation(program, "uSelected");
        uBaseColor = glGetUniformLocation(program, "uBaseColor");
        uAmbientColor = glGetUniformLocation(program, "uAmbientColor");
        uSpecularColor = glGetUniformLocation(program, "uSpecularColor");
        uEmissionColor = glGetUniformLocation(program, "uEmissionColor");
        uShininess = glGetUniformLocation(program, "uShininess");
        uGlobalAmbient = glGetUniformLocation(program, "uGlobalAmbient");
        uLightCount = glGetUniformLocation(program, "uLightCount");
        // An array uniform is looked up by its bare name; "[0]" also works, but the bare name is what
        // the spec describes and what every driver accepts.
        uLightType = glGetUniformLocation(program, "uLightType");
        uLightDir = glGetUniformLocation(program, "uLightDir");
        uLightColor = glGetUniformLocation(program, "uLightColor");
        uLightSpecularColor = glGetUniformLocation(program, "uLightSpecularColor");
        uLightPos = glGetUniformLocation(program, "uLightPos");
        uLightSpot = glGetUniformLocation(program, "uLightSpot");
        uLightRange = glGetUniformLocation(program, "uLightRange");
    }

    static String substituteShaderConstants(String source, DrawList bounds) {
        return source.replace("%CX%", Float.toString(bounds.centerX()))
                .replace("%CY%", Float.toString(bounds.centerY()))
                .replace("%CZ%", Float.toString(bounds.centerZ()))
                .replace("%EXT%", Float.toString(bounds.extent()))
                // The shader's arrays and the renderer's upload buffers are sized by this one number.
                .replace("%MAX_LIGHTS%", Integer.toString(RenderScene.MAX_EVALUATED_LIGHTS));
    }

    private static int compileShader(int type, String source) {
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) {
            String log = glGetShaderInfoLog(shader);
            glDeleteShader(shader);
            throw new IllegalStateException("Shader compile failed: " + log);
        }
        return shader;
    }

    @Override
    public void close() {
        buffers.dispose();
        if (program != 0) {
            glDeleteProgram(program);
            program = 0;
        }
        if (backgroundProgram != 0) {
            glDeleteProgram(backgroundProgram);
            backgroundProgram = 0;
        }
        if (backgroundVertexArray != 0) {
            glDeleteVertexArrays(backgroundVertexArray);
            backgroundVertexArray = 0;
        }
        if (backgroundBuffer != 0) {
            glDeleteBuffers(backgroundBuffer);
            backgroundBuffer = 0;
        }
        if (gizmoProgram != 0) {
            glDeleteProgram(gizmoProgram);
            gizmoProgram = 0;
        }
        if (gizmoVertexArray != 0) {
            glDeleteVertexArrays(gizmoVertexArray);
            gizmoVertexArray = 0;
        }
        if (gizmoBuffer != 0) {
            glDeleteBuffers(gizmoBuffer);
            gizmoBuffer = 0;
        }
        if (gridProgram != 0) {
            glDeleteProgram(gridProgram);
            gridProgram = 0;
        }
        if (gridVertexArray != 0) {
            glDeleteVertexArrays(gridVertexArray);
            gridVertexArray = 0;
        }
        if (gridBuffer != 0) {
            glDeleteBuffers(gridBuffer);
            gridBuffer = 0;
        }
        if (overlayProgram != 0) {
            glDeleteProgram(overlayProgram);
            overlayProgram = 0;
        }
        if (overlayVertexArray != 0) {
            glDeleteVertexArrays(overlayVertexArray);
            overlayVertexArray = 0;
        }
        if (overlayBuffer != 0) {
            glDeleteBuffers(overlayBuffer);
            overlayBuffer = 0;
        }
        MemoryUtil.memFree(matrixBuffer);
        MemoryUtil.memFree(normalMatrixBuffer);
        MemoryUtil.memFree(lightTypeBuffer);
        MemoryUtil.memFree(lightDirBuffer);
        MemoryUtil.memFree(lightColorBuffer);
        MemoryUtil.memFree(lightSpecularColorBuffer);
        MemoryUtil.memFree(lightPosBuffer);
        MemoryUtil.memFree(lightSpotBuffer);
        MemoryUtil.memFree(lightRangeBuffer);
    }
}
