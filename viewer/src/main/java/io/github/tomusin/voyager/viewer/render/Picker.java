package io.github.tomusin.voyager.viewer.render;

import org.joml.Matrix4f;
import org.joml.Vector3f;

import io.github.tomusin.voyager.core.hub.RenderMesh;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;

/**
 * Finds the node drawn at a point in a surface, so that clicking the 3D view can move the selection
 * in the scene graph.
 *
 * <p>It is the reverse of drawing: the same {@link Camera} pose and the same {@link DrawList} that
 * produced the pixels are turned back into a ray, which is tested against the triangles the renderer
 * would have submitted. No OpenGL is involved, so it runs headless and works before a widget has a
 * context.</p>
 *
 * <p>The ray is tested against both faces of a triangle. A front-face-only test would let a click
 * through the near wall of a closed shell land on whatever sits behind it, which is not what a click
 * on a solid part means.</p>
 */
public final class Picker {

    private Picker() {
    }

    /**
     * @param draw   the frame that is on screen, from {@link DrawList#from(io.github.tomusin.voyager.core.hub.RenderScene)}
     * @param camera the camera that drew it
     * @param width  viewport width in pixels, the same value the frame was drawn with
     * @param height viewport height in pixels
     * @param x      pixel column from the left edge
     * @param y      pixel row from the top edge
     * @return the nearest node under the point, or {@code null} when the point is off the geometry,
     *         off the surface, or over geometry that belongs to no node
     */
    public static RenderSceneNode pickAt(DrawList draw, Camera camera, int width, int height, int x, int y) {
        if (width <= 0 || height <= 0) {
            return null; // nothing was drawn, so there is nothing to pick
        }
        if (x < 0 || y < 0 || x >= width || y >= height) {
            return null;
        }

        // Framing is part of drawing, and picking has to ask the same question the pixels answered.
        camera.frame(draw.centerX(), draw.centerY(), draw.centerZ(), draw.extent(),
                draw.sizeX(), draw.sizeY(), draw.sizeZ());

        Matrix4f view = camera.viewMatrix(new Matrix4f());
        Matrix4f projection = camera.projectionMatrix(new Matrix4f(), (float) width / height);
        Matrix4f modelViewProjection = projection.mul(view, new Matrix4f());
        Matrix4f unproject = new Matrix4f();
        if (modelViewProjection.invert(unproject) == null) {
            return null; // a collapsed frustum has no ray to cast
        }

        // The centre of the pixel, in normalised device coordinates, with y flipped because rows
        // count down from the top while device coordinates count up from the bottom.
        float ndcX = 2.0f * (x + 0.5f) / width - 1.0f;
        float ndcY = 1.0f - 2.0f * (y + 0.5f) / height;

        Vector3f origin = unproject.transformProject(ndcX, ndcY, -1.0f, new Vector3f());
        Vector3f far = unproject.transformProject(ndcX, ndcY, 1.0f, new Vector3f());
        float dirX = far.x - origin.x;
        float dirY = far.y - origin.y;
        float dirZ = far.z - origin.z;
        float length = (float) Math.sqrt(dirX * dirX + dirY * dirY + dirZ * dirZ);
        if (!(length > 0.0f)) {
            return null;
        }
        dirX /= length;
        dirY /= length;
        dirZ /= length;

        RenderSceneNode nearestNode = null;
        float nearestDistance = Float.MAX_VALUE;
        Scratch scratch = new Scratch();

        for (DrawList.Entry entry : draw.entries()) {
            if (entry.node() == null) {
                continue; // bare coordinate arrays belong to no node, so they cannot be selected
            }
            float distance = hitDistance(entry, origin, dirX, dirY, dirZ, scratch);
            if (distance >= 0.0f && distance < nearestDistance) {
                nearestDistance = distance;
                nearestNode = entry.node();
            }
        }
        return nearestNode;
    }

    /**
     * Distance from the ray origin to the closest triangle of {@code entry} the ray crosses, or -1.
     *
     * <p>The ray, not the geometry, is transformed: one matrix inversion per node instead of one
     * multiply per vertex. The distance is measured back in scene space, because a node scaled
     * differently would otherwise report a parameter that is not comparable with its neighbour's.</p>
     */
    private static float hitDistance(DrawList.Entry entry, Vector3f origin, float dirX, float dirY, float dirZ,
            Scratch scratch) {
        Matrix4f model = new Matrix4f().set(entry.modelMatrix());
        if (model.invert(scratch.toMesh) == null) {
            return -1.0f; // a degenerate transform draws nothing pickable either
        }
        scratch.toMesh.transformPosition(origin, scratch.localOrigin);
        scratch.toMesh.transformDirection(new Vector3f(dirX, dirY, dirZ), scratch.localDirection);

        float[] positions = entry.mesh().positions();
        if (!crossesBoundingBox(positions, scratch)) {
            return -1.0f;
        }

        float best = -1.0f;
        int[] indices = entry.mesh().triangleIndices();
        for (int i = 0; i + 2 < indices.length; i += 3) {
            float t = rayTriangle(scratch.localOrigin, scratch.localDirection,
                    positions, indices[i], indices[i + 1], indices[i + 2], scratch);
            if (t >= 0.0f && (best < 0.0f || t < best)) {
                best = t;
            }
        }
        if (best < 0.0f) {
            return -1.0f;
        }

        Vector3f hit = scratch.localOrigin.add(best * scratch.localDirection.x,
                best * scratch.localDirection.y, best * scratch.localDirection.z, scratch.hit);
        model.transformPosition(hit, scratch.hit);
        float dx = scratch.hit.x - origin.x;
        float dy = scratch.hit.y - origin.y;
        float dz = scratch.hit.z - origin.z;
        return (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
    }

    /** Slab test against the box around the mesh's own vertices. */
    private static boolean crossesBoundingBox(float[] positions, Scratch scratch) {
        float minX = Float.MAX_VALUE, minY = Float.MAX_VALUE, minZ = Float.MAX_VALUE;
        float maxX = -Float.MAX_VALUE, maxY = -Float.MAX_VALUE, maxZ = -Float.MAX_VALUE;
        for (int i = 0; i + 2 < positions.length; i += 3) {
            float px = positions[i], py = positions[i + 1], pz = positions[i + 2];
            if (!Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(pz)) {
                continue;
            }
            if (px < minX) minX = px;
            if (py < minY) minY = py;
            if (pz < minZ) minZ = pz;
            if (px > maxX) maxX = px;
            if (py > maxY) maxY = py;
            if (pz > maxZ) maxZ = pz;
        }
        if (minX > maxX) {
            return false; // no usable vertex, so nothing to hit
        }

        Vector3f o = scratch.localOrigin;
        Vector3f d = scratch.localDirection;
        float enter = Float.NEGATIVE_INFINITY, leave = Float.POSITIVE_INFINITY;
        enter = Math.max(enter, slabEnter(o.x, d.x, minX, maxX));
        leave = Math.min(leave, slabLeave(o.x, d.x, minX, maxX));
        enter = Math.max(enter, slabEnter(o.y, d.y, minY, maxY));
        leave = Math.min(leave, slabLeave(o.y, d.y, minY, maxY));
        enter = Math.max(enter, slabEnter(o.z, d.z, minZ, maxZ));
        leave = Math.min(leave, slabLeave(o.z, d.z, minZ, maxZ));
        return enter <= leave && leave >= 0.0f;
    }

    private static float slabEnter(float o, float d, float min, float max) {
        if (d == 0.0f) {
            return (o < min || o > max) ? Float.POSITIVE_INFINITY : Float.NEGATIVE_INFINITY;
        }
        float t1 = (min - o) / d;
        float t2 = (max - o) / d;
        return Math.min(t1, t2);
    }

    private static float slabLeave(float o, float d, float min, float max) {
        if (d == 0.0f) {
            return (o < min || o > max) ? Float.NEGATIVE_INFINITY : Float.POSITIVE_INFINITY;
        }
        float t1 = (min - o) / d;
        float t2 = (max - o) / d;
        return Math.max(t1, t2);
    }

    /** Möller-Trumbore: the parameter along the ray where it crosses a triangle, or -1. */
    private static float rayTriangle(Vector3f o, Vector3f d, float[] positions, int a, int b, int c, Scratch scratch) {
        int ia = a * 3, ib = b * 3, ic = c * 3;
        if (ia + 2 >= positions.length || ib + 2 >= positions.length || ic + 2 >= positions.length) {
            return -1.0f; // an index past the vertex array is a corrupt mesh, not a hit
        }
        float ax = positions[ia], ay = positions[ia + 1], az = positions[ia + 2];
        float e1x = positions[ib] - ax, e1y = positions[ib + 1] - ay, e1z = positions[ib + 2] - az;
        float e2x = positions[ic] - ax, e2y = positions[ic + 1] - ay, e2z = positions[ic + 2] - az;

        float px = d.y * e2z - d.z * e2y;
        float py = d.z * e2x - d.x * e2z;
        float pz = d.x * e2y - d.y * e2x;
        float determinant = e1x * px + e1y * py + e1z * pz;
        // Both signs are accepted on purpose: a triangle is hit from either side.
        if (!Float.isFinite(determinant) || Math.abs(determinant) < 1e-12f) {
            return -1.0f; // the ray runs along the triangle's plane
        }

        float tx = o.x - ax, ty = o.y - ay, tz = o.z - az;
        float u = (tx * px + ty * py + tz * pz) / determinant;
        if (u < 0.0f || u > 1.0f) {
            return -1.0f;
        }
        float qx = ty * e1z - tz * e1y;
        float qy = tz * e1x - tx * e1z;
        float qz = tx * e1y - ty * e1x;
        float v = (d.x * qx + d.y * qy + d.z * qz) / determinant;
        if (v < 0.0f || u + v > 1.0f) {
            return -1.0f;
        }
        float t = (e2x * qx + e2y * qy + e2z * qz) / determinant;
        return t >= 0.0f ? t : -1.0f;
    }

    /** Reusable working buffers; picking runs on one UI thread, so they need no synchronisation. */
    private static final class Scratch {
        final Matrix4f toMesh = new Matrix4f();
        final Vector3f localOrigin = new Vector3f();
        final Vector3f localDirection = new Vector3f();
        final Vector3f hit = new Vector3f();
    }
}
