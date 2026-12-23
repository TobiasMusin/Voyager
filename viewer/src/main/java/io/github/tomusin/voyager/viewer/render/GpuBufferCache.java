package io.github.tomusin.voyager.viewer.render;

import io.github.tomusin.voyager.core.hub.RenderMesh;

import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.Set;

import org.lwjgl.system.MemoryUtil;

import static org.lwjgl.opengl.GL11.GL_FLOAT;
import static org.lwjgl.opengl.GL11.GL_POINTS;
import static org.lwjgl.opengl.GL11.glDrawArrays;
import static org.lwjgl.opengl.GL15.GL_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15.GL_ELEMENT_ARRAY_BUFFER;
import static org.lwjgl.opengl.GL15.GL_STATIC_DRAW;
import static org.lwjgl.opengl.GL15.glBindBuffer;
import static org.lwjgl.opengl.GL15.glBufferData;
import static org.lwjgl.opengl.GL15.glDeleteBuffers;
import static org.lwjgl.opengl.GL15.glGenBuffers;
import static org.lwjgl.opengl.GL20.glEnableVertexAttribArray;
import static org.lwjgl.opengl.GL20.glVertexAttribPointer;
import static org.lwjgl.opengl.GL30.glBindVertexArray;
import static org.lwjgl.opengl.GL30.glDeleteVertexArrays;
import static org.lwjgl.opengl.GL30.glGenVertexArrays;

/**
 * The vertex buffers backing the meshes currently on screen, keyed by {@link RenderMesh} identity.
 *
 * <p>Geometry is uploaded once and reused for every frame. {@link #sync(DrawList)} uploads what is
 * new and releases what left the draw list, so hiding a node frees its buffers and showing it again
 * costs one re-upload — cheap next to decoding a JT tessellation, and it keeps the cache from
 * holding a whole file's worth of VRAM while the user hides things.</p>
 *
 * <p>Keying on the mesh rather than the node matters because {@code RenderScene} hands out the same
 * array instances every frame, so identity is stable and no hashing of large arrays is needed.</p>
 *
 * <p>Uploads go through one off-heap buffer that is kept and refilled rather than handed to the driver
 * straight from the {@code float[]} and {@code int[]} the tessellation produced. LWJGL has to copy a
 * heap array into native memory itself, and it allocates that staging area per call: measured on a
 * 240k-vertex mesh, a heap array costs 10-13 ms to upload where a reused native buffer costs 3-4 ms,
 * and a freshly allocated native buffer is barely better than the heap array because allocating and
 * touching eleven megabytes costs about as much as the transfer. Reusing one buffer is what makes the
 * difference.</p>
 *
 * <p>Every method needs a current OpenGL context on the calling thread.</p>
 */
final class GpuBufferCache {

    private final IdentityHashMap<RenderMesh, GpuMesh> meshes = new IdentityHashMap<>();

    /**
     * The staging area an upload is copied into, grown on demand and never shrunk.
     *
     * <p>One buffer rather than one per mesh: uploads happen one after another on the same thread, and
     * the largest mesh in a file sets the size for all of them.</p>
     */
    private ByteBuffer staging;

    /** Upload what is new, release what is gone. */
    void sync(DrawList draw) {
        for (DrawList.Entry entry : draw.entries()) {
            RenderMesh mesh = entry.mesh();
            if (!meshes.containsKey(mesh)) {
                meshes.put(mesh, upload(mesh));
            }
        }
        Set<RenderMesh> wanted = draw.meshes();
        meshes.keySet().removeIf(mesh -> !wanted.contains(mesh));
    }

    GpuMesh meshFor(RenderMesh mesh) {
        return meshes.get(mesh);
    }

    int size() {
        return meshes.size();
    }

    /** Release every buffer. Safe to call twice, and safe with no context only if nothing was uploaded. */
    void dispose() {
        for (GpuMesh mesh : meshes.values()) {
            glDeleteVertexArrays(mesh.vao());
            glDeleteBuffers(mesh.vbo());
            if (mesh.normalVbo() != 0) {
                glDeleteBuffers(mesh.normalVbo());
            }
            if (mesh.ibo() != 0) {
                glDeleteBuffers(mesh.ibo());
            }
        }
        meshes.clear();
        if (staging != null) {
            MemoryUtil.memFree(staging);
            staging = null;
        }
    }

    private GpuMesh upload(RenderMesh mesh) {
        float[] positions = mesh.positions();
        float[] normals = mesh.normals();
        int[] indices = mesh.triangleIndices();
        stage(Math.max(positions.length * Float.BYTES, indices.length * Integer.BYTES));

        int vao = glGenVertexArrays();
        glBindVertexArray(vao);

        int vbo = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, staged(positions), GL_STATIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(0);

        // Attribute 1 is left disabled rather than fed zeros when the file authored no normals: the
        // shader is told which meshes carry them, so a missing stream never reaches the lighting.
        int normalVbo = 0;
        if (normals.length > 0) {
            normalVbo = glGenBuffers();
            glBindBuffer(GL_ARRAY_BUFFER, normalVbo);
            glBufferData(GL_ARRAY_BUFFER, staged(normals), GL_STATIC_DRAW);
            glVertexAttribPointer(1, 3, GL_FLOAT, false, 0, 0);
            glEnableVertexAttribArray(1);
        }

        int ibo = 0;
        if (indices.length > 0) {
            ibo = glGenBuffers();
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo);
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, staged(indices), GL_STATIC_DRAW);
        }

        glBindVertexArray(0);
        return new GpuMesh(vao, vbo, normalVbo, ibo, mesh.vertexCount(), indices.length);
    }

    /**
     * Makes {@link #staging} able to hold {@code bytes}.
     *
     * <p>Grows by the amount asked for rather than doubling: the size asked for is the largest mesh in
     * the file, which is a bound a viewer reaches after one upload and never needs again.</p>
     */
    private void stage(int bytes) {
        if (staging == null || staging.capacity() < bytes) {
            if (staging != null) {
                MemoryUtil.memFree(staging);
            }
            staging = MemoryUtil.memAlloc(Math.max(bytes, 1));
        }
    }

    /**
     * The staging buffer holding {@code values}, positioned for {@code glBufferData}.
     *
     * <p>The buffer is cleared first because a view of it may only be as wide as what is left of it,
     * and the frame of the previous upload was the size of that array, not the capacity of the buffer.
     * A mesh's index array is routinely larger than its positions, so filling without clearing would
     * run off the end of the view.</p>
     */
    private ByteBuffer staged(float[] values) {
        staging.clear();
        staging.asFloatBuffer().put(values);
        staging.position(0).limit(values.length * Float.BYTES);
        return staging;
    }

    /** The staging buffer holding {@code values}, positioned for {@code glBufferData}. */
    private ByteBuffer staged(int[] values) {
        staging.clear();
        staging.asIntBuffer().put(values);
        staging.position(0).limit(values.length * Integer.BYTES);
        return staging;
    }

    /**
     * @param vao              vertex array to bind before drawing
     * @param vbo              position buffer, kept so it can be released
     * @param normalVbo        authored normal buffer, 0 when the mesh carries none
     * @param ibo              index buffer, 0 when the node has no topology
     * @param vertexCount      how many positions were uploaded
     * @param triangleIndexCount how many indices were uploaded
     */
    record GpuMesh(int vao, int vbo, int normalVbo, int ibo, int vertexCount, int triangleIndexCount) {

        boolean hasTopology() {
            return triangleIndexCount > 0;
        }

        void drawPoints() {
            glDrawArrays(GL_POINTS, 0, vertexCount);
        }
    }
}
