package io.github.tomusin.voyager.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The attributes attached to a node: material, colour, appearance and the other key/value pairs the
 * logical scene graph hangs off a node. Insertion order is preserved so exports are reproducible.
 */
public final class Attributes {

    /** An attribute that carries no value. */
    public static final Attributes EMPTY = new Attributes(Map.of());

    private final Map<String, String> values;

    private Attributes(Map<String, String> values) {
        this.values = values;
    }

    /** Copies the given map; the result never changes afterwards. */
    public static Attributes of(Map<String, String> values) {
        if (values == null || values.isEmpty()) {
            return EMPTY;
        }
        return new Attributes(Collections.unmodifiableMap(new LinkedHashMap<>(values)));
    }

    /**
     * Concatenates attributes left to right, so a later source wins on a repeated key. Used when a
     * tree assembled from several files wants the outer element's properties to reach the geometry
     * copied in from below.
     */
    public static Attributes merged(Attributes... sources) {
        Map<String, String> combined = new LinkedHashMap<>();
        for (Attributes source : sources) {
            if (source != null) {
                combined.putAll(source.values);
            }
        }
        return of(combined);
    }

    public Map<String, String> asMap() {
        return values;
    }

    public String get(String key) {
        return values.get(key);
    }

    public boolean containsKey(String key) {
        return values.containsKey(key);
    }

    public boolean isEmpty() {
        return values.isEmpty();
    }

    public int size() {
        return values.size();
    }

    @Override
    public String toString() {
        return "Attributes" + values;
    }
}
