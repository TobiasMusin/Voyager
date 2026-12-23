package io.github.tomusin.voyager.swt;

import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Layout;

/**
 * Flows a toolbar's controls in rows, keeping related controls on one row.
 *
 * <p>
 * A plain {@link org.eclipse.swt.layout.RowLayout} wraps wherever it runs out of
 * room, which leaves a caption at the end of a row with the combo it names at the
 * start of the next, and can strand a whole cluster on its own row. This layout
 * flows in units instead, and picks the coarsest unit the room allows:
 *
 * <ol>
 * <li>a <em>group</em> — the run of controls between two separators, with its
 * separator travelling at its head;</li>
 * <li>an <em>atom</em> — a text label together with the control it names, and a
 * separator together with whatever follows it;</li>
 * <li>a single control, for the case where not even an atom fits.</li>
 * </ol>
 *
 * The coarsest granularity that both fits the room and needs as few rows as any
 * other wins, so a wide view shows tidy rule-separated clusters, a narrow one
 * stays compact, and a label is never parted from the control it names.
 *
 * <p>
 * Once the row count is known, the width limit is lowered — by binary search — to
 * the narrowest limit that still reaches it. Greedy packing alone fills the first
 * row and strands the rest, which is what makes a wide toolbar look lopsided.
 *
 * <p>
 * Every control stays a direct child of the panel — no nested composites — so the
 * panel's tests, and anything else that reads {@link Composite#getChildren()},
 * keep working.
 *
 * <p>
 * The layout only measures. The panel itself is sized and positioned by
 * {@link OverlayLayout}, which places it at the top-left of the canvas it floats
 * on.
 */
final class GroupedFlowLayout extends Layout {

    /**
     * A size a control is given rather than the one it asks for. A slider's own
     * preference is uselessly small and a colour swatch has no preference at all,
     * so the panel states what it wants; {@code SWT.DEFAULT} leaves a dimension
     * to the control.
     */
    record Fixed(int width, int height) {
    }

    /**
     * Marks a label as the name of the cluster of controls that follows it.
     *
     * <p>A title is not a member of the flow: it takes no width of its own and never starts a row of its
     * own. It is drawn in the {@code band} of pixels reserved above the row its group sits in, left-aligned
     * over the first control of that group. Naming the groups therefore costs the toolbar the few pixels of
     * height it would otherwise have spent on the gap between rows, and nothing of its width.</p>
     */
    record Head(int band) {
    }

    private final int spacing;
    private final int marginWidth;
    private final int marginHeight;
    private final int maxWidth;

    GroupedFlowLayout(int spacing, int marginWidth, int marginHeight, int maxWidth) {
        this.spacing = spacing;
        this.marginWidth = marginWidth;
        this.marginHeight = marginHeight;
        this.maxWidth = maxWidth;
    }

    /**
     * Asks to be as wide as the room the rows were packed into, not as wide as the
     * widest row that came out of it. {@link OverlayLayout} hands the panel back
     * the width it asked for, and the layout then packs at that width; asking for
     * anything narrower would have it re-pack in less room than it planned for and
     * fall into an extra row.
     */
    @Override
    protected Point computeSize(Composite composite, int wHint, int hHint, boolean flushCache) {
        int room = available(wHint);
        Rows rows = bestRows(composite, room);
        int width = Math.min(room, rows.limit()) + 2 * marginWidth;
        return new Point(width, rows.height());
    }

    @Override
    protected void layout(Composite composite, boolean flushCache) {
        Rectangle area = composite.getClientArea();
        Rows rows = bestRows(composite, available(area.width));
        int y = marginHeight;
        for (List<Control> row : rows.rows()) {
            int band = bandOf(row);
            int rowHeight = heightOf(row);
            int rowWidth = widthOf(row, spacing);
            int x = marginWidth + Math.max(0, (area.width - 2 * marginWidth - rowWidth) / 2);
            int zeile = y + band;
            int links = 0;
            int kopf = -1;
            List<Control> titles = new ArrayList<>();
            for (Control control : row) {
                Point size = sizeOf(control);
                if (control.getLayoutData() instanceof Head) {
                    // A title takes no room beside the controls; it is written above them, over the group
                    // it names. Where that group begins is not known until its first control comes along,
                    // so the title waits here.
                    titles.add(control);
                    continue;
                }
                if (!titles.isEmpty()) {
                    // Written from the rule that opens the group rather than from the first button after
                    // it: the rule is the group's left edge, and the button is set back from it by the
                    // spacing, which would otherwise indent every title a step behind its own group.
                    int an = kopf < 0 ? x : kopf + 1;
                    for (Control title : titles) {
                        title.setBounds(an, y, sizeOf(title).x, band);
                    }
                    titles.clear();
                }
                if (isRule(control)) {
                    kopf = x;
                    if (links == 0) {
                        // A rule opens a group, so at the start of a row there is nothing left of it to
                        // divide; it keeps its slot so the rows stay centred the same way, but draws nothing.
                        control.setBounds(x, zeile, 0, 0);
                    } else {
                        control.setBounds(x, zeile, size.x, rowHeight);
                    }
                } else {
                    control.setBounds(x, zeile + (rowHeight - size.y) / 2, size.x, size.y);
                    links++;
                }
                x += size.x + spacing;
            }
            for (Control title : titles) {
                title.setBounds(kopf < 0 ? x : kopf + 1, y, sizeOf(title).x, band);
            }
            y += band + rowHeight + spacing;
        }
    }

    /**
     * The band a row reserves above its controls for the titles of the groups it holds, or zero when it
     * holds none. Rows that carry no title keep the height they had before titles existed.
     */
    private static int bandOf(List<Control> row) {
        int band = 0;
        for (Control control : row) {
            if (control.getLayoutData() instanceof Head head) {
                band = Math.max(band, head.band());
            }
        }
        return band;
    }

    /** The room the rows get, once the margins and the cap are off the width offered. */
    private int available(int widthOffered) {
        int offered = widthOffered == SWT.DEFAULT ? Integer.MAX_VALUE / 4 : widthOffered;
        return Math.max(64, Math.min(offered, maxWidth) - 2 * marginWidth);
    }

    /**
     * Packs the panel's children into rows at the coarsest granularity the room
     * allows that still needs as few rows as any other.
     */
    private Rows bestRows(Composite composite, int available) {
        Rows best = null;
        for (List<List<Control>> units : List.of(groups(composite), atoms(composite))) {
            if (widest(units, spacing) > available) {
                continue;
            }
            Rows rows = Rows.pack(units, available, spacing, marginWidth, marginHeight);
            if (best == null || rows.count() < best.count()) {
                best = rows;
            }
        }
        return best == null
                ? Rows.pack(singles(composite), available, spacing, marginWidth, marginHeight)
                : best;
    }

    /**
     * The separator-delimited clusters, in order. A separator travels with the
     * cluster that follows it, so it is never left alone on a row.
     */
    private static List<List<Control>> groups(Composite composite) {
        List<List<Control>> groups = new ArrayList<>();
        List<Control> current = new ArrayList<>();
        for (Control control : visible(composite)) {
            if (isRule(control)) {
                if (!current.isEmpty()) {
                    groups.add(current);
                }
                current = new ArrayList<>();
            }
            current.add(control);
        }
        if (!current.isEmpty()) {
            groups.add(current);
        }
        return groups;
    }

    /**
     * The same children bound only where binding matters: a text label travels
     * with the control drawn after it, a separator with the control drawn after
     * it, and everything else stands alone.
     */
    private static List<List<Control>> atoms(Composite composite) {
        List<List<Control>> units = new ArrayList<>();
        List<Control> bound = new ArrayList<>();
        for (Control control : visible(composite)) {
            bound.add(control);
            if (namesNext(control)) {
                continue;
            }
            units.add(bound);
            bound = new ArrayList<>();
        }
        if (!bound.isEmpty()) {
            units.add(bound);
        }
        return units;
    }

    /** Every control on its own, for a room too narrow for even an atom. */
    private static List<List<Control>> singles(Composite composite) {
        List<List<Control>> units = new ArrayList<>();
        for (Control control : visible(composite)) {
            units.add(List.of(control));
        }
        return units;
    }

    private static List<Control> visible(Composite composite) {
        List<Control> shown = new ArrayList<>();
        for (Control control : composite.getChildren()) {
            if (control.getVisible()) {
                shown.add(control);
            }
        }
        return shown;
    }

    /**
     * True only for the vertical rules.
     *
     * <p>The style bit cannot answer this on its own: {@code SWT.TOGGLE} <em>is</em>
     * {@code SWT.SEPARATOR} — SWT defines one as the other — so reading the bit alone calls every
     * yes/no button a rule. A rule at the head of a row is given no room to draw in, so that
     * mistake made the first yes/no button of a row vanish from the toolbar.</p>
     */
    private static boolean isRule(Control control) {
        return control instanceof Label && (control.getStyle() & SWT.SEPARATOR) != 0;
    }

    /** True for the plain text labels and separators that belong with what follows. */
    private static boolean namesNext(Control control) {
        return isRule(control) || control instanceof Label label && !label.getText().isEmpty();
    }


    /** The rows a flow produced, how tall they are, and the limit that produced them. */
    private record Rows(List<List<Control>> rows, int height, int limit) {

        int count() {
            return rows.size();
        }

        /**
         * Flows the units into rows no wider than {@code limit}, then narrows the
         * limit as far as it can without costing a row, so the rows come out even
         * rather than front-loaded.
         */
        static Rows pack(List<List<Control>> units, int limit, int spacing, int marginWidth, int marginHeight) {
            Rows best = flow(units, limit, spacing, marginHeight);
            int low = widest(units, spacing);
            int high = limit;
            while (high - low > 1) {
                int middle = low + (high - low) / 2;
                Rows candidate = flow(units, middle, spacing, marginHeight);
                if (candidate.count() <= best.count()) {
                    high = middle;
                    best = candidate;
                } else {
                    low = middle;
                }
            }
            return best;
        }

        private static Rows flow(List<List<Control>> units, int limit, int spacing, int marginHeight) {
            List<List<Control>> rows = new ArrayList<>();
            List<Control> row = new ArrayList<>();
            int filled = 0;
            for (List<Control> unit : units) {
                int width = widthOf(unit, spacing);
                if (!row.isEmpty() && filled + spacing + width > limit) {
                    rows.add(row);
                    row = new ArrayList<>();
                    filled = 0;
                }
                row.addAll(unit);
                filled = widthOf(row, spacing);
            }
            if (!row.isEmpty()) {
                rows.add(row);
            }
            int tall = 0;
            for (int i = 0; i < rows.size(); i++) {
                tall += bandOf(rows.get(i)) + heightOf(rows.get(i)) + (i > 0 ? spacing : 0);
            }
            return new Rows(rows, tall + 2 * marginHeight, limit);
        }
    }

    /** The width of the widest unit, which is the narrowest a limit can usefully go. */
    private static int widest(List<List<Control>> units, int spacing) {
        int widest = 0;
        for (List<Control> unit : units) {
            widest = Math.max(widest, widthOf(unit, spacing));
        }
        return widest;
    }

    /**
     * The width a run of controls needs, with {@code spacing} between each pair.
     *
     * <p>A title is not part of the run: it is drawn in the band above it, so it neither takes width nor
     * the gap beside it. Leaving its width in would inflate the row it belongs to and could cost the
     * toolbar a row of its own.</p>
     */
    private static int widthOf(List<Control> controls, int spacing) {
        int total = 0;
        int counted = 0;
        for (Control control : controls) {
            if (control.getLayoutData() instanceof Head) {
                continue;
            }
            if (counted++ > 0) {
                total += spacing;
            }
            total += sizeOf(control).x;
        }
        return total;
    }

    private static int heightOf(List<Control> controls) {
        int tallest = 0;
        for (Control control : controls) {
            if (control.getLayoutData() instanceof Head) {
                continue;
            }
            tallest = Math.max(tallest, sizeOf(control).y);
        }
        return tallest;
    }

    /**
     * A control's preferred size, with whatever the panel stated in its
     * {@link Fixed} layout data laid over it.
     */
    private static Point sizeOf(Control control) {
        Point wanted = control.computeSize(SWT.DEFAULT, SWT.DEFAULT, true);
        if (control.getLayoutData() instanceof Fixed fixed) {
            if (fixed.width() != SWT.DEFAULT) {
                wanted.x = fixed.width();
            }
            if (fixed.height() != SWT.DEFAULT) {
                wanted.y = fixed.height();
            }
        }
        return wanted;
    }
}
