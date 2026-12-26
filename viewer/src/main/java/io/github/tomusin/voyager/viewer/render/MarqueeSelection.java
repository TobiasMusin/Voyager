package io.github.tomusin.voyager.viewer.render;

import java.util.ArrayList;
import java.util.List;

import org.joml.Vector2f;
import org.joml.Vector3f;

import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.render.MarqueeScope;

/**
 * Which drawn nodes a rubber-band rectangle covers.
 *
 * <p>A click asks what is nearest one pixel; a rectangle asks what is anywhere inside it. That second
 * question is answered here on bounding boxes rather than on triangles: it is cheap enough to answer on
 * every mouse move of a drag, and it finds a bolt that is mostly hidden behind a panel as soon as any
 * corner of it falls inside the band — which is what a rubber band is for.</p>
 *
 * <p>The projection is {@link Camera#projectPoint}, the mirror image of the unprojection {@link Picker}
 * uses, so a rectangle and a click cannot disagree about the same pixel on the same frame.</p>
 */
final class MarqueeSelection {

    private MarqueeSelection() {
    }

    /**
     * @param draw   the frame the rectangle is being drawn over
     * @param camera the camera that frame was drawn from
     * @param width  surface width in device pixels
     * @param height surface height in device pixels
     * @param scope  how far up the structure the band reaches
     * @return the nodes of the draw list whose projected box overlaps the rectangle, in draw order
     */
    static List<RenderSceneNode> nodesWithin(DrawList draw, Camera camera,
            int width, int height, float x0, float y0, float x1, float y1, MarqueeScope scope) {
        if (draw == null || width <= 0 || height <= 0) {
            return List.of();
        }
        float left = Math.min(x0, x1);
        float right = Math.max(x0, x1);
        float top = Math.min(y0, y1);
        float bottom = Math.max(y0, y1);
        if (right <= left || bottom <= top) {
            return List.of();
        }
        // The camera has to hold the pose the frame was drawn with, and measuring must not change it.
        // Framing is learned: it moves the pivot to the centre of the bounds it is handed and re-derives
        // the zoom from the distance it currently holds. Done on the live camera, a query would reframe
        // the picture it was asked about, so the next band would be measured against pixels that no
        // longer match what the user sees, and the answer would drift with every drag.
        Camera messer = new Camera();
        messer.copyFrom(camera);
        messer.frame(draw.centerX(), draw.centerY(), draw.centerZ(), draw.extent(),
                draw.sizeX(), draw.sizeY(), draw.sizeZ());
        MarqueeScope reichweite = scope == null ? MarqueeScope.LEAVES : scope;

        List<RenderSceneNode> hits = new ArrayList<>();
        DrawList.BoundingBox world = new DrawList.BoundingBox();
        float[] ecken = new float[8 * 3];
        Vector3f punkt = new Vector3f();
        Vector2f pixel = new Vector2f();
        for (DrawList.Entry entry : draw.entries()) {
            // A groups-only band measures every drawn part, because the answer it wants is the group
            // above a covered part, and a group with no geometry of its own is not drawn at all.
            if (entry.node() == null
                    || (reichweite != MarqueeScope.GROUPS_ONLY && !reichweite.includes(entry.node()))) {
                continue;
            }
            world.clear();
            world.addAll(entry.mesh().positions(), entry.modelMatrix());
            if (world.isEmpty()) {
                continue;
            }
            if (ueberlappt(world, ecken, punkt, pixel, messer, width, height, left, top, right, bottom)) {
                RenderSceneNode antwort = reichweite == MarqueeScope.GROUPS_ONLY
                        ? reichweite.groupOf(entry.node())
                        : entry.node();
                if (antwort != null && !hits.contains(antwort)) {
                    hits.add(antwort);
                }
            }
        }
        return hits;
    }

    /**
     * Whether the box's projection touches the rectangle.
     *
     * <p>The eight corners are projected and their pixel extremes taken, which is a conservative test:
     * a box whose projected hull overlaps the rectangle is reported even when the geometry itself misses
     * it. That is the behaviour of every tool of this kind, and it is the forgiving direction — a user
     * who rings an object expects it chosen.</p>
     */
    private static boolean ueberlappt(DrawList.BoundingBox box, float[] ecken, Vector3f punkt,
            Vector2f pixel, Camera camera, int width, int height,
            float left, float top, float right, float bottom) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE;
        boolean sichtbar = false;
        int i = 0;
        for (int x = 0; x <= 1; x++) {
            for (int y = 0; y <= 1; y++) {
                for (int z = 0; z <= 1; z++) {
                    ecken[i++] = (x == 0 ? box.minX() : box.maxX());
                    ecken[i++] = (y == 0 ? box.minY() : box.maxY());
                    ecken[i++] = (z == 0 ? box.minZ() : box.maxZ());
                }
            }
        }
        for (int e = 0; e + 2 < ecken.length; e += 3) {
            punkt.set(ecken[e], ecken[e + 1], ecken[e + 2]);
            if (camera.projectPoint(punkt.x, punkt.y, punkt.z, width, height, pixel) == null) {
                continue; // behind the camera, or clipped out of the picture
            }
            sichtbar = true;
            minX = Math.min(minX, pixel.x);
            maxX = Math.max(maxX, pixel.x);
            minY = Math.min(minY, pixel.y);
            maxY = Math.max(maxY, pixel.y);
        }
        if (!sichtbar) {
            return false;
        }
        return maxX >= left && minX <= right && maxY >= top && minY <= bottom;
    }
}
