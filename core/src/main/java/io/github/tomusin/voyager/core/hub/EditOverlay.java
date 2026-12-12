package io.github.tomusin.voyager.core.hub;

import io.github.tomusin.voyager.core.Matrix4x4f;

import java.util.Arrays;
import java.util.function.ObjIntConsumer;

/**
 * The edits of one {@link SceneSession}, keyed by node index.
 *
 * <p>An open-addressing table over the node indices of the snapshot: a session holds only what the
 * user actually changed, so opening a 100 000-node file and hiding one node costs one slot, not a
 * second set of tables. Node indices are never negative, so {@code -1} marks an empty slot and the
 * table needs no separate occupancy bitmap.
 *
 * <p>Not thread-safe. A session belongs to the UI thread that owns the scene.
 */
final class EditOverlay {

    private static final int EMPTY = -1;
    /** Grow before the probe chains get long enough to cost more than a rehash. */
    private static final float LOAD_FACTOR = 0.6f;

    private int[] keys;
    private NodeEdit[] values;
    private int size;

    EditOverlay() {
        this(16);
    }

    private EditOverlay(int capacity) {
        keys = new int[capacity];
        Arrays.fill(keys, EMPTY);
        values = new NodeEdit[capacity];
    }

    /** The edit of a node, or null when the node is untouched. */
    NodeEdit edit(int index) {
        int slot = find(index);
        return slot < 0 ? null : values[slot];
    }

    boolean isHidden(int index) {
        NodeEdit edit = edit(index);
        return edit != null && edit.hidden();
    }

    /** The editor's transform delta for a node, or null when it keeps the file's transform. */
    Matrix4x4f transform(int index) {
        NodeEdit edit = edit(index);
        return edit == null ? null : edit.transform();
    }

    String[] tags(int index) {
        NodeEdit edit = edit(index);
        return edit == null ? null : edit.tags();
    }

    void setHidden(int index, boolean hidden) {
        put(index, hidden, transform(index), tags(index));
    }

    /**
     * Sets the editor's transform delta. A null delta, and the identity, both mean "no change",
     * so they drop the edit rather than store a matrix every consumer then has to multiply by.
     */
    void setTransform(int index, Matrix4x4f delta) {
        Matrix4x4f kept = delta == null || delta.isIdentity() ? null : delta;
        put(index, isHidden(index), kept, tags(index));
    }

    void setTags(int index, String[] tags) {
        String[] kept = tags == null || tags.length == 0 ? null : tags.clone();
        put(index, isHidden(index), transform(index), kept);
    }

    /** Forgets every edit of a node, returning it to exactly what the file says. */
    void clear(int index) {
        int slot = find(index);
        if (slot < 0) {
            return;
        }
        // Reopen the run of probes this slot was part of, otherwise deleting a key in the middle
        // of a chain strands the keys after it.
        values[slot] = null;
        keys[slot] = EMPTY;
        size--;
        int next = (slot + 1) & (keys.length - 1);
        while (keys[next] != EMPTY) {
            int key = keys[next];
            NodeEdit value = values[next];
            keys[next] = EMPTY;
            values[next] = null;
            size--;
            insert(key, value);
            next = (next + 1) & (keys.length - 1);
        }
    }

    /** Forgets every edit, leaving an empty table. */
    void clearAll() {
        Arrays.fill(keys, EMPTY);
        Arrays.fill(values, null);
        size = 0;
    }

    int size() {
        return size;
    }

    /**
     * Calls {@code action} once per edited node, in no particular order. Exporters need to walk the
     * whole overlay rather than probe it node by node; probing every node of a 100 000-node file to
     * find the three edits a user made would cost more than the edits are worth.
     */
    void forEach(ObjIntConsumer<NodeEdit> action) {
        for (int i = 0; i < keys.length; i++) {
            if (keys[i] != EMPTY) {
                action.accept(values[i], keys[i]);
            }
        }
    }

    boolean isEmpty() {
        return size == 0;
    }

    /** Rewrites a slot, and removes it when nothing is left to remember. */
    private void put(int index, boolean hidden, Matrix4x4f transform, String[] tags) {
        checkIndex(index);
        if (!hidden && transform == null && tags == null) {
            clear(index);
            return;
        }
        int slot = findOrInsert(index);
        values[slot] = new NodeEdit(hidden, transform, tags);
    }

    private int find(int index) {
        checkIndex(index);
        int mask = keys.length - 1;
        int slot = mix(index) & mask;
        while (keys[slot] != EMPTY) {
            if (keys[slot] == index) {
                return slot;
            }
            slot = (slot + 1) & mask;
        }
        return -1;
    }

    private int findOrInsert(int index) {
        if ((size + 1) > keys.length * LOAD_FACTOR) {
            rehash(keys.length << 1);
        }
        int mask = keys.length - 1;
        int slot = mix(index) & mask;
        while (keys[slot] != EMPTY) {
            if (keys[slot] == index) {
                return slot;
            }
            slot = (slot + 1) & mask;
        }
        keys[slot] = index;
        size++;
        return slot;
    }

    private void insert(int index, NodeEdit value) {
        int slot = findOrInsert(index);
        values[slot] = value;
    }

    private void rehash(int capacity) {
        int[] oldKeys = keys;
        NodeEdit[] oldValues = values;
        keys = new int[capacity];
        Arrays.fill(keys, EMPTY);
        values = new NodeEdit[capacity];
        size = 0;
        for (int i = 0; i < oldKeys.length; i++) {
            if (oldKeys[i] != EMPTY) {
                insert(oldKeys[i], oldValues[i]);
            }
        }
    }

    /**
     * Spreads consecutive node indices apart. Node indices arrive in runs, and a power-of-two
     * table would otherwise map a run onto consecutive slots and turn every lookup into a walk.
     */
    private static int mix(int index) {
        int h = index * 0x9E3779B9;
        return h ^ (h >>> 16);
    }

    /** Node indices are dense and non-negative; a negative one would collide with {@link #EMPTY}. */
    private static void checkIndex(int index) {
        if (index < 0) {
            throw new IllegalArgumentException("Node index must not be negative: " + index);
        }
    }

    @Override
    public String toString() {
        return "EditOverlay[" + size + " edited node(s)]";
    }
}
