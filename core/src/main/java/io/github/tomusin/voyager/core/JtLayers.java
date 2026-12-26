package io.github.tomusin.voyager.core;

import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/** JT memberships and named filter results for one occurrence. Missing data makes no visibility decision. */
public record JtLayers(String membership, String activeFilter, Map<String, String> filters) {
    /**
     * The name a host uses when it wants the file to decide: every occurrence is judged by the filter
     * its own {@code ACTIVELAYERFILTER::} names, which is what the old renderer did with the
     * {@code [Standardfilter]} pseudo-filter.
     */
    public static final String ACTIVE_FILTER = "[Standardfilter]";

    private static final Pattern KEY = Pattern.compile("(?:LAYER|ACTIVELAYERFILTER|LAYERFILTER[0-9]+)::");
    private static final Pattern IDS = Pattern.compile("[0-9]+(?:\\s*,\\s*[0-9]+)*");

    public JtLayers {
        filters = Collections.unmodifiableMap(new LinkedHashMap<>(filters));
    }

    /** Walk from leaf to root: a nearer declaration takes precedence over an inherited one. */
    public static void collect(Map<String, String> values, Attributes attributes, List<MetadataStore.Property> properties) {
        attributes.asMap().forEach((key, value) -> {
            if (isLayerKey(key)) {
                values.putIfAbsent(key, value);
            }
        });
        for (var property : properties) {
            if (isLayerKey(property.key())) {
                values.putIfAbsent(property.key(), property.value());
            }
        }
    }

    public static boolean isLayerKey(String key) {
        return (key.startsWith("LAYER") || key.startsWith("ACTIVELAYER")) && KEY.matcher(key).matches();
    }

    static Attributes inheritedBy(NodeHandle shape, Map<NodeHandle, List<NodeHandle>> instances) {
        Map<String, String> values = new LinkedHashMap<>();
        collectPath(shape, instances, new HashSet<>(), values);
        return Attributes.of(values);
    }

    private static void collectPath(NodeHandle node, Map<NodeHandle, List<NodeHandle>> instances,
            Set<NodeHandle> path, Map<String, String> values) {
        while (node != null && path.add(node)) {
            collect(values, node.attributes(), node.properties());
            var parents = instances.get(node);
            if (parents == null) {
                node = node.parent();
            } else if (parents.size() == 1) {
                node = parents.getFirst();
            } else {
                // PLMXML grafts one mesh per definition. Only inherit values common to all its placements.
                Map<String, String> common = new LinkedHashMap<>();
                for (var parent : parents) {
                    Map<String, String> inherited = new LinkedHashMap<>();
                    collectPath(parent, instances, new HashSet<>(path), inherited);
                    if (parent == parents.getFirst()) {
                        common.putAll(inherited);
                    } else {
                        common.entrySet().retainAll(inherited.entrySet());
                    }
                }
                common.forEach(values::putIfAbsent);
                return;
            }
        }
    }

    public static JtLayers resolve(Map<String, String> values) {
        String membership = values.getOrDefault("LAYER::", "").strip();
        String active = values.getOrDefault("ACTIVELAYERFILTER::", "").strip();
        Map<String, String> filters = new LinkedHashMap<>();
        values.forEach((key, definition) -> {
            int equals = definition.indexOf('=');
            if (key.startsWith("LAYERFILTER") && equals > 0) {
                filters.put(definition.substring(0, equals).strip(), definition.substring(equals + 1).strip());
            }
        });
        return new JtLayers(membership, active, filters);
    }

    /** Empty when there is no applicable numeric JT rule, not the same as an explicit exclusion. */
    public Optional<Boolean> includedIn(String name) {
        String ids = filters.get(name);
        if (ids == null || !IDS.matcher(membership).matches() || !IDS.matcher(ids).matches()) {
            return Optional.empty();
        }
        return Optional.of(!Collections.disjoint(List.of(membership.split("\\s*,\\s*")), List.of(ids.split("\\s*,\\s*"))));
    }

    /** The verdict under the filter this occurrence names as active, which is the file's own answer. */
    public Optional<Boolean> matches() {
        return activeFilter.isEmpty() ? Optional.empty() : includedIn(activeFilter);
    }

    /**
     * The verdict for a host that asked for {@code names}, in the order it asked.
     *
     * <p>Filters are additive, which is what "show me the tooling and the fasteners" means: one
     * inclusion is enough, and a name the occurrence has no rule for neither includes nor excludes
     * it. Only when every asked name decided to exclude does the occurrence go away, so a file with
     * no layer data at all keeps drawing everything.</p>
     *
     * <p>{@code useActiveFilterAsBackup} adds the occurrence's own active filter to the question,
     * which is how {@code [Standardfilter]} works: the file decides part by part.</p>
     */
    public Optional<Boolean> decide(List<String> names, boolean useActiveFilterAsBackup) {
        Optional<Boolean> active = useActiveFilterAsBackup || names.contains(ACTIVE_FILTER) ? matches() : Optional.empty();
        if (active.isPresent() && active.get()) {
            return active;
        }
        for (String name : names) {
            if (name.equals(ACTIVE_FILTER)) {
                continue;
            }
            Optional<Boolean> verdict = includedIn(name);
            if (verdict.isPresent() && verdict.get()) {
                return verdict;
            }
        }
        if (active.isPresent()) {
            return active;
        }
        for (String name : names) {
            if (!name.equals(ACTIVE_FILTER)) {
                Optional<Boolean> verdict = includedIn(name);
                if (verdict.isPresent()) {
                    return verdict;
                }
            }
        }
        return Optional.empty();
    }
}
