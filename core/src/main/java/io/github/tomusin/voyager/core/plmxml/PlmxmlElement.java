package io.github.tomusin.voyager.core.plmxml;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * One element of a PLMXML file, kept exactly as the file wrote it.
 *
 * <p>This is the whole storage model of the package, and it is deliberately blunt: a name, the
 * attributes in file order, the children in file order, and the text between the tags. Nothing is
 * interpreted, so nothing can be lost. A file written by someone else carries elements and attributes
 * Voyager has never heard of — a vendor's own {@code vis:style} on a {@code CompoundRep}, a
 * {@code Relationship} section, a {@code UserValue} holding a part's translated name — and the rule
 * for all of them is the same: read it, hold it, write it back. An element that Voyager understood
 * and quietly rebuilt from its own idea of what the file should contain would cost the host data it
 * was relying on, which is why there is no "known elements" type alongside this one.</p>
 *
 * <p>Names keep the prefix the file used. Splitting {@code vis:style} into a namespace URI and a
 * local name is what makes a file impossible to write back out the same way, so the name is stored
 * as written and {@link #localName()} is used only when Voyager needs to recognise a name.</p>
 *
 * <p>Text is the character data directly inside the element, with the children's own text excluded.
 * PLMXML structure elements either hold children or hold text, never both, so no ordering
 * information is lost by keeping the two apart. Comments and processing instructions are not kept.</p>
 *
 * @param name       element name as written, e.g. {@code PLMXML} or {@code vis:Markup}
 * @param attributes attributes in the order the file gave them, namespace declarations included
 * @param children   child elements in file order
 * @param text       character data directly inside this element, or an empty string
 */
public record PlmxmlElement(String name, List<PlmxmlAttribute> attributes, List<PlmxmlElement> children,
        String text) {

    public PlmxmlElement {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Ein Element braucht einen Namen");
        }
        attributes = List.copyOf(Objects.requireNonNull(attributes, "attributes"));
        children = List.copyOf(Objects.requireNonNull(children, "children"));
        text = text == null ? "" : text;
    }

    public PlmxmlElement(String name, List<PlmxmlAttribute> attributes, List<PlmxmlElement> children) {
        this(name, attributes, children, "");
    }

    /** The name without its namespace prefix. */
    public String localName() {
        int colon = name.indexOf(':');
        return colon < 0 ? name : name.substring(colon + 1);
    }

    /** The value of the attribute called {@code localName}, ignoring any prefix on the file's name. */
    public Optional<String> attribute(String localName) {
        for (PlmxmlAttribute attribute : attributes) {
            if (attribute.localName().equals(localName)) {
                return Optional.of(attribute.value());
            }
        }
        return Optional.empty();
    }

    /** Whether an attribute with this local name is present, even if its value is empty. */
    public boolean hasAttribute(String localName) {
        return attribute(localName).isPresent();
    }

    /** The children whose local name matches, in file order. */
    public List<PlmxmlElement> childrenNamed(String localName) {
        List<PlmxmlElement> matches = new ArrayList<>();
        for (PlmxmlElement child : children) {
            if (child.localName().equals(localName)) {
                matches.add(child);
            }
        }
        return matches;
    }

    /** The first child whose local name matches. */
    public Optional<PlmxmlElement> firstChildNamed(String localName) {
        for (PlmxmlElement child : children) {
            if (child.localName().equals(localName)) {
                return Optional.of(child);
            }
        }
        return Optional.empty();
    }

    /**
     * Every {@code UserValue} in every {@code UserData} child of this element, in file order.
     *
     * <p>A {@code UserValue} with no {@code title} is included with an empty title rather than
     * dropped: such values do appear in real files, and dropping them would break the round trip.</p>
     */
    public List<PlmxmlElement> userValues() {
        List<PlmxmlElement> values = new ArrayList<>();
        for (PlmxmlElement userData : childrenNamed("UserData")) {
            values.addAll(userData.childrenNamed("UserValue"));
        }
        return values;
    }

    /** The value of the {@code UserValue} carrying this title, if one does. Titles match exactly. */
    public Optional<String> userValue(String title) {
        for (PlmxmlElement value : userValues()) {
            if (title.equals(value.attribute("title").orElse(null))) {
                return Optional.of(value.attribute("value").orElse(""));
            }
        }
        return Optional.empty();
    }

    /** This element with the attribute set, replacing an existing one in place or appending a new one. */
    public PlmxmlElement withAttribute(String name, String value) {
        List<PlmxmlAttribute> updated = new ArrayList<>(attributes);
        PlmxmlAttribute replacement = new PlmxmlAttribute(name, value);
        for (int i = 0; i < updated.size(); i++) {
            if (updated.get(i).localName().equals(replacement.localName())) {
                updated.set(i, replacement);
                return new PlmxmlElement(this.name, updated, children, text);
            }
        }
        updated.add(replacement);
        return new PlmxmlElement(this.name, updated, children, text);
    }

    /** This element without any attribute of that local name. Others are left alone. */
    public PlmxmlElement withoutAttribute(String localName) {
        List<PlmxmlAttribute> kept = new ArrayList<>(attributes.size());
        for (PlmxmlAttribute attribute : attributes) {
            if (!attribute.localName().equals(localName)) {
                kept.add(attribute);
            }
        }
        return kept.size() == attributes.size() ? this
                : new PlmxmlElement(this.name, kept, children, text);
    }

    /** This element with its children replaced. */
    public PlmxmlElement withChildren(List<PlmxmlElement> newChildren) {
        return new PlmxmlElement(name, attributes, newChildren, text);
    }

    /** This element with one more child at the end. */
    public PlmxmlElement withAppendedChild(PlmxmlElement child) {
        List<PlmxmlElement> extended = new ArrayList<>(children);
        extended.add(child);
        return new PlmxmlElement(name, attributes, extended, text);
    }

    /** This element with its text replaced. */
    public PlmxmlElement withText(String newText) {
        return new PlmxmlElement(name, attributes, children, newText);
    }

    /**
     * This element with the {@code UserValue} carrying {@code title} set to {@code value}.
     *
     * <p>Every existing {@code UserValue} with the same title is replaced, so a writer cannot leave
     * two values for one key behind; a file with duplicates collapses to the one value being written.
     * If the element has no {@code UserData} child, one is inserted as the first child, because the
     * schema wants metadata before the element's other content.</p>
     */
    public PlmxmlElement withUserValue(String title, String value) {
        List<PlmxmlElement> updated = new ArrayList<>(children.size());
        boolean written = false;
        for (PlmxmlElement child : children) {
            if (!child.localName().equals("UserData")) {
                updated.add(child);
                continue;
            }
            List<PlmxmlElement> values = new ArrayList<>(child.children().size());
            for (PlmxmlElement userValue : child.children()) {
                if (userValue.localName().equals("UserValue")
                        && title.equals(userValue.attribute("title").orElse(null))) {
                    if (!written) {
                        values.add(userValue.withAttribute("value", value));
                        written = true;
                    }
                    // A second UserValue with the same title is folded into the first.
                    continue;
                }
                values.add(userValue);
            }
            if (!written) {
                values.add(new PlmxmlElement("UserValue",
                        List.of(new PlmxmlAttribute("title", title), new PlmxmlAttribute("value", value)),
                        List.of()));
                written = true;
            }
            updated.add(child.withChildren(values));
        }
        if (!written) {
            PlmxmlElement userData = new PlmxmlElement("UserData", List.of(), List.of(
                    new PlmxmlElement("UserValue",
                            List.of(new PlmxmlAttribute("title", title),
                                    new PlmxmlAttribute("value", value)),
                            List.of())));
            updated.add(0, userData);
        }
        return new PlmxmlElement(name, attributes, updated, text);
    }

    /**
     * This element with the {@code UserValue} carrying {@code title} removed.
     *
     * <p>Only a {@code UserValue} Voyager itself wrote is ever removed. Anything else in the file
     * stays, whatever this element looks like without it.</p>
     */
    public PlmxmlElement withoutUserValue(String title) {
        List<PlmxmlElement> updated = new ArrayList<>(children.size());
        for (PlmxmlElement child : children) {
            if (!child.localName().equals("UserData")) {
                updated.add(child);
                continue;
            }
            List<PlmxmlElement> values = new ArrayList<>(child.children().size());
            for (PlmxmlElement userValue : child.children()) {
                if (userValue.localName().equals("UserValue")
                        && title.equals(userValue.attribute("title").orElse(null))) {
                    continue;
                }
                values.add(userValue);
            }
            updated.add(child.withChildren(values));
        }
        return new PlmxmlElement(name, attributes, updated, text);
    }
}
