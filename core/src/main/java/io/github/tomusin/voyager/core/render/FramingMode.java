package io.github.tomusin.voyager.core.render;

/**
 * Who owns the camera: the renderer or the application.
 *
 * <p>A renderer that frames the scene every frame is what a standalone viewer wants — the part is
 * always on screen whatever the user does to the scene. It is wrong for an embedding host that
 * restores a saved view: the host sets a camera, and the next frame would silently move it back to
 * the automatic framing. This enum is the host's way of saying which of the two it wants.</p>
 */
public enum FramingMode {

    /** The renderer frames the scene on every draw. This is the default, and what both viewers use. */
    AUTO,

    /**
     * The application owns the camera. Drawing never reframes it, so a pose the host set survives
     * every frame. Explicit requests — {@link RendererHandle#fitAll()},
     * {@link RendererHandle#fitSelection()}, {@link RendererHandle#rotateBy(float, float)},
     * {@link RendererHandle#zoomBy(float)} — still apply, because the host asked for them.
     */
    MANUAL
}
