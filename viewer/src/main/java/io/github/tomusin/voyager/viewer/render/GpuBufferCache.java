package io.github.tomusin.voyager.viewer.render;

import io.github.tomusin.voyager.core.hub.RenderMesh;

import java.util.IdentityHashMap;
import java.util.Set;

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
 * <p>Every method needs a current OpenGL context on the calling thread.</p>
 */
final class GpuBufferCache {

    private final IdentityHashMap<RenderMesh, GpuMesh> meshes = new IdentityHashMap<>();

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
            if (mesh.ibo() != 0) {
                glDeleteBuffers(mesh.ibo());
            }
        }
        meshes.clear();
    }

    private static GpuMesh upload(RenderMesh mesh) {
        int vao = glGenVertexArrays();
        glBindVertexArray(vao);

        int vbo = glGenBuffers();
        glBindBuffer(GL_ARRAY_BUFFER, vbo);
        glBufferData(GL_ARRAY_BUFFER, mesh.positions(), GL_STATIC_DRAW);
        glVertexAttribPointer(0, 3, GL_FLOAT, false, 0, 0);
        glEnableVertexAttribArray(0);

        int[] indices = mesh.triangleIndices();
        int ibo = 0;
        if (indices.length > 0) {
            ibo = glGenBuffers();
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, ibo);
            glBufferData(GL_ELEMENT_ARRAY_BUFFER, indices, GL_STATIC_DRAW);
        }

        glBindVertexArray(0);
        return new GpuMesh(vao, vbo, ibo, mesh.vertexCount(), indices.length);
    }

    /**
     * @param vao              vertex array to bind before drawing
     * @param vbo              position buffer, kept so it can be released
     * @param ibo              index buffer, 0 when the node has no topology
     * @param vertexCount      how many positions were uploaded
     * @param triangleIndexCount how many indices were uploaded
     */
    record GpuMesh(int vao, int vbo, int ibo, int vertexCount, int triangleIndexCount) {

        boolean hasTopology() {
            return triangleIndexCount > 0;
        }

        void drawPoints() {
            glDrawArrays(GL_POINTS, 0, vertexCount);
        }
    }
}
