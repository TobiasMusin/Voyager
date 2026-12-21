package io.github.tomusin.voyager.core.render;

/**
 * The view one captured frame is drawn from.
 *
 * <p>A host that renders the same part from several cameras - the four or eight views a drawing is
 * built from, a turntable of thumbnails - would otherwise have to hand the window's camera over to
 * each view and put it back afterwards, which races with whoever is orbiting the picture at the time.
 * A capture asked for with a view of its own never touches the window's camera at all.</p>
 *
 * <p>{@link #framing()} says who decides where the eye is. {@link FramingMode#AUTO} is what
 * {@link RendererHandle#capture(int, int)} does today: the scene is framed for the aspect of the
 * frame being captured, so a square thumbnail of a wide part is not letterboxed.
 * {@link FramingMode#MANUAL} draws from {@link #pose()} exactly as given, which is what a saved
 * camera means.</p>
 *
 * @param pose       where the eye is, in scene units
 * @param projection how the scene is flattened
 * @param framing    who owns the camera for this frame
 */
public record CaptureView(CameraPose pose, Projection projection, FramingMode framing) {

    public CaptureView {
        if (pose == null || projection == null || framing == null) {
            throw new IllegalArgumentException(
                    "A capture view needs a pose, a projection and a framing mode");
        }
    }
}
