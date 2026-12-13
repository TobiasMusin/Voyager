package io.github.tomusin.voyager.pmi;

/**
 * A PMI property atom: a key/value pair with a hidden flag on each half.
 * <p>
 * Properties hang off model views, off generic entities and off the PMI Manager element itself.
 * The 10.6 figure gives the hidden flags as U32, but the writers in the wild emit a single byte
 * each, which is what {@link PmiManagerContent} reads.
 *
 * @param key         the property name, e.g. {@code AspectRatio} or {@code style}
 * @param keyHidden   true when the writer marked the key hidden
 * @param value       the property value, always textual
 * @param valueHidden true when the writer marked the value hidden
 */
public record PmiProperty(String key, boolean keyHidden, String value, boolean valueHidden) {
}
