package io.github.tomusin.voyager.swt;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.DoubleConsumer;
import java.util.function.DoubleSupplier;
import java.util.function.Supplier;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.swt.SWT;
import org.eclipse.swt.accessibility.AccessibleListener;
import org.eclipse.swt.graphics.Image;
import org.eclipse.swt.graphics.Point;
import org.eclipse.swt.graphics.RGB;
import org.eclipse.swt.graphics.Rectangle;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.widgets.Button;
import org.eclipse.swt.widgets.ColorDialog;
import org.eclipse.swt.widgets.Combo;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Control;
import org.eclipse.swt.widgets.Event;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Listener;
import org.eclipse.swt.widgets.Shell;
import org.eclipse.swt.widgets.Slider;
import org.eclipse.swt.widgets.Text;

import io.github.tomusin.voyager.core.NodeMaterial;
import io.github.tomusin.voyager.core.Units;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.plmxml.MaterialLibrary;
import io.github.tomusin.voyager.core.plmxml.MaterialPresets;
import io.github.tomusin.voyager.core.render.AntiAliasing;
import io.github.tomusin.voyager.core.render.MarqueeScope;
import io.github.tomusin.voyager.core.render.Projection;
import io.github.tomusin.voyager.core.render.ShadingMode;
import io.github.tomusin.voyager.swt.ViewerIcons.Glyph;

/**
 * The controls that act on the selection, as a widget of their own.
 *
 * <p>This is the third part of a Voyager view, alongside {@link SceneGraphPanel} (the scene tree) and
 * {@link Viewer3DPanel} (the render canvas). It used to live under the tree, which meant every button
 * and slider was height the tree did not get, and a host that wanted the controls somewhere else had
 * to tear the tree panel apart to get them. Here the three parts are separate composites over one
 * {@link RenderScene}, and a host is free to place each where it wants — {@link VoyagerView} floats
 * this one on top of the render canvas, which is where the controls are useful.</p>
 *
 * <h2>Rows of groups</h2>
 *
 * <p>The controls flow left to right and wrap into as many rows as the width allows. A single long row
 * would ask for more width than a floated panel owns, and a fixed number of columns makes every
 * control cost a row of height. Wrapping means the same controls read as two rows in a wide viewport
 * and four in a narrow one, with nothing cut off either way.</p>
 *
 * <p>The grouping is kept in Java rather than built as nested composites. A composite would hold a label
 * and the control it names together, but it would also refuse to fold: a group wider than the view would
 * simply be cut off, which is the one thing the paragraph above promises not to do. So every control is
 * a child of this panel, {@link #separator()} marks where one group ends and the next begins, and the
 * buttons within a group are made the same size as each other — see {@link #equaliseButtons()}.</p>
 *
 * <p>{@link GroupedFlowLayout} reads those separators and folds a whole group at a time, which is what
 * keeps a caption above the control it names instead of at the end of the row before it.</p>
 *
 * <h2>Keeping in step</h2>
 *
 * <p>Like the tree, this panel subscribes to the scene, so a spread opened by a keyboard shortcut or a
 * colour set by a host shows up here without the host wiring anything. Those notifications arrive on
 * whichever thread made the change and are marshalled onto the display's UI thread.</p>
 */
public final class SceneControlsPanel extends Composite {

    /**
     * How far the spread track reaches, as a percentage of the model's own size. The scene itself caps a
     * factor at twice the model's extent, so the far end of the track is well past what is still worth
     * drawing; the typed field goes further still, and the scene decides what that means.
     */
    private static final int SPREAD_TRACK_PERCENT = 10000;

    /**
     * The steps of the spread track. The position is not a percentage but a step along a curve, which
     * is what puts the fine control at the near end — see {@link #factorAt(int)}.
     */
    private static final int SPREAD_SLIDER_STEPS = 200;

    /** How wide the typed field of the spread menu is. */
    private static final int SPREAD_FIELD_WIDTH = 90;

    /**
     * The widest the panel asks to be, however much room it is given.
     *
     * <p>Left to its own devices the panel takes every pixel it is offered and folds wherever the edge
     * of the window happens to fall, which strands a group alone on a row of its own with the rest of
     * the toolbar empty beside it. Asking for a width instead puts the break between two groups that
     * were always meant to be apart, and the toolbar then reads about the same however wide the window
     * is. The cap is generous on purpose: the room the canvas is offered is what usually decides how
     * many rows there are, and the groups are built in an order that packs into rows of nearly equal
     * length, so the cap only matters to a host that gives the panel a very wide cell.</p>
     */
    private static final int MAX_WIDTH = 1620;

    /**
     * The units offered in the picker: the metric ones a CAD file is likely to use, plus the inch
     * family. A file in any other unit is served by leaving this on millimetre and having the host set
     * the scale itself.
     */
    private static final Units[] UNITS = {Units.MICROMETRE, Units.MILLIMETRE, Units.CENTIMETRE,
            Units.METRE, Units.THOU, Units.INCH, Units.FOOT};

    private RenderScene scene;
    private final Consumer<RenderScene.Change> changeListener;
    /** Whether a refresh is already waiting in the queue, so a burst of changes costs one. */
    private final AtomicBoolean refreshQueued = new AtomicBoolean();

    private Combo upAxis;
    private Combo fileUnit;
    private Combo antiAliasing;
    /**
     * The ground grid tick, or {@code null} before it exists.
     *
     * <p>The grid is the 3D widget's state rather than the scene's, so this panel can neither read it
     * from the scene nor change it by itself; {@link #setGroundGridToggle(Consumer)} hands it the widget
     * it is allowed to talk to.</p>
     */
    private Button groundGrid;
    private Consumer<Boolean> groundGridSink;
    /** True while the tick is being set from the view, so the two do not chase each other. */
    private boolean applyingGrid;
    /**
     * The popup behind the Settings button, made the first time it is opened and hidden again when it
     * loses the mouse. {@code null} until it has been opened once.
     */
    private Shell settingsPopup;
    /** True while the settings panel is open, so opening and closing it are each done once. */
    private boolean settingsOpen;
    /** The button whose face shows whether the Settings popup is open. */
    private Button settingsButton;
    /** The interaction modes as one toggle button each, in {@link RenderScene.InteractionMode}'s order. */
    private Button[] modeButtons;
    /** The glyph behind each mode button, so the active one can be highlighted and the rest not. */
    private Glyph[] modeGlyphs;
    /**
     * The box-select toggle, painted like the mode buttons because it answers the same question: what
     * does a left drag on the canvas do.
     *
     * <p>It is not one of {@link RenderScene}'s interaction modes — a band selects, it does not
     * manipulate — so the scene has no state to read it from. It is the 3D widget's state, and
     * {@link #setMarqueeToggle(Consumer)} hands the button the widget it is allowed to talk to.</p>
     */
    private Button marqueeButton;
    private Consumer<Boolean> marqueeSink;
    /** Whether box select is on as far as this panel knows. */
    private boolean marqueeSelected;
    /** True while the toggle is being set from the view, so the two do not chase each other. */
    private boolean applyingMarquee;
    /** What the box-select toggle is called, in its caption and to a screen reader. */
    private static final String MARQUEE_LABEL = "Box";

    /**
     * The words for the two answers to "what did the band pick", in the order {@link MarqueeScope}
     * lists them.
     */
    private static final String[] SCOPE_LABELS = {"Parts only", "Parts and groups", "Groups only"};

    /** The combo in the settings panel that says what a band picks. */
    private Combo marqueeScopeCombo;
    /** The scope the panel is showing, which is the view's answer rather than the scene's. */
    private MarqueeScope marqueeScopeValue = MarqueeScope.LEAVES;
    /** True while the combo is being set from the view, so the two do not chase each other. */
    private boolean applyingMarqueeScope;
    /** Where a change of scope is sent, which is the 3D widget rather than the scene. */
    private Consumer<MarqueeScope> marqueeScopeSink;

    /**
     * The words for the two ways a face can be lit, in the order {@link ShadingMode} lists them.
     *
     * <p>"Smooth" and "Flat" are the words every CAD and modelling tool uses, and both are ordinary
     * English, so nothing has to be explained. The order follows the enum so the combo index is the
     * enum ordinal.</p>
     */
    private static final String[] SHADING_LABELS = {"Smooth", "Flat"};

    /** The combo in the settings panel that says how the faces are lit. */
    private Combo shadingCombo;
    /** How the faces are lit as far as this panel knows, which is the 3D widget's answer. */
    private ShadingMode shadingValue = ShadingMode.defaultMode();
    /** True while the combo is being set from the view, so the two do not chase each other. */
    private boolean applyingShading;
    /** Where a change of shading goes, which is the 3D widget rather than the scene. */
    private Consumer<ShadingMode> shadingSink;

    /**
     * The words for the two ways of flattening the scene, in the order the combo lists them.
     *
     * <p>Spelled out rather than abbreviated, because "Ortho" is jargon a person meeting the viewer for
     * the first time has no way to decode, and the two words are short enough to fit.</p>
     */
    private static final String[] PROJECTION_LABELS = {"Perspective", "Orthographic"};

    /** The combo in the settings panel that says how the scene is flattened. */
    private Combo projectionCombo;
    /** How the scene is flattened as far as this panel knows, or {@code null} for the viewer's default. */
    private Projection projectionValue;
    /** True while the combo is being set from the view, so the two do not chase each other. */
    private boolean applyingProjection;
    /** Where the request to change projection goes, which is the 3D widget rather than the scene. */
    private Runnable projectionToggle;
    /** Where the projection currently in force is asked for. */
    private Supplier<Projection> projectionRead;

    /**
     * The angle a perspective view opens by, in degrees. The same number under a parallel projection
     * stands for the height it implies at the current distance, which is what lets one control serve
     * both projections.
     */
    private static final int MINIMUM_FIELD_OF_VIEW = (int) Projection.MINIMUM_FIELD_OF_VIEW_DEGREES;
    private static final int MAXIMUM_FIELD_OF_VIEW = (int) Projection.MAXIMUM_FIELD_OF_VIEW_DEGREES;

    /** The track that sets the field of view, spanning exactly the angles the viewer accepts. */
    private Slider fieldOfViewSlider;
    /** The field the field of view is typed into. */
    private Text fieldOfViewField;
    /** The angle as far as this panel knows. */
    private float fieldOfViewValue = Projection.DEFAULT_FIELD_OF_VIEW_DEGREES;
    /** True while the track and field are being set from the view, so the two do not chase each other. */
    private boolean applyingFieldOfView;
    /** Where a change of angle goes, which is the 3D widget rather than the scene. */
    private DoubleConsumer fieldOfViewSink;
    /** Where the angle currently in force is asked for. */
    private DoubleSupplier fieldOfViewRead;
    /**
     * The captioned push buttons of the group being built, so they can be made the same size as each
     * other once the group is finished.
     */
    private List<CaptionedButton> captioned = new ArrayList<>();
    /** The captioned buttons of every group, one list per group, in the order the groups were built. */
    private final List<List<CaptionedButton>> captionedGroups = new ArrayList<>();
    /**
     * The size every mode button was painted at, so the active one can be repainted with its highlight
     * without changing the row's shape.
     */
    private GroupedFlowLayout.Fixed modeButtonSize;
    /** Which {@link #captionedGroups} entry holds the mode buttons, the group {@link #modeButtonSize} belongs to. */
    private int modeGroup;
    /**
     * The size the colour button was painted at, so its drop can be repainted in the chosen colour
     * without changing the row's shape.
     */
    private GroupedFlowLayout.Fixed colourButtonSize;
    /** Which {@link #captionedGroups} entry holds the colour buttons, the group {@link #colourButtonSize} belongs to. */
    private int colourGroup;

    /** A push button and the picture it was asked for, kept until the sizes are settled. */
    private record CaptionedButton(Button button, Glyph glyph, String name) {
    }

    /**
     * A yes/no control drawn as a captioned button, kept so its picture can be repainted whenever the
     * answer changes.
     *
     * <p>The size is filled in by {@link #equaliseButtons()} once the group's width is known; until then
     * there is no picture of the right shape to hand the button.</p>
     */
    private static final class Tick {
        final Button button;
        final Glyph glyph;
        final String name;
        int width;
        int height;

        Tick(Button button, Glyph glyph, String name) {
            this.button = button;
            this.glyph = glyph;
            this.name = name;
        }
    }

    /** The yes/no controls, so their faces can be repainted when their answer changes. */
    private final List<Tick> ticks = new ArrayList<>();

    /** The pictures on this panel's buttons: made once, shared, freed with the panel. */
    private final ViewerIcons icons;
    private Button spreadButton;
    private Button spreadAll;
    private Combo spreadAxis;
    private Combo spreadMode;
    private Combo spreadList;
    private Button removeSpread;
    private int spreadIndex = -1;

    /**
     * The menu the Spread button opens. A slider on the toolbar cannot answer the two questions that
     * matter about a spread — "how far", with no ceiling, and "exactly how much" — so they move into a
     * menu of their own, the same way the picture settings did.
     */
    private Shell spreadPopup;
    private boolean spreadOpen;

    /**
     * The slider of the spread menu. Its position is a logarithmic step rather than the factor itself,
     * which is what lets it reach from a hair's width to a hundred times the model without the middle
     * of the track becoming useless.
     */
    private Slider spreadSlider;

    /**
     * The field of the spread menu, where a number is typed rather than dragged. It is the only way to
     * ask for a spread further than the track reaches.
     */
    private Text spreadField;
    /**
     * The button that opens the colour picker. Its picture is repainted whenever the colour changes, so
     * the drop it shows is the colour it is about to apply.
     */
    private Button colourButton;
    /**
     * The colour-carrying picture the colour button is showing, or {@code null} while it shows one of the
     * shared pictures.
     *
     * <p>A picture per colour is not worth caching — a user trying out shades would leave an image behind
     * for each — so this one is made on demand and freed here before the next is asked for.</p>
     */
    private Image colourPicture;
    private Button colourSubtree;

    /**
     * The button that opens the material list. A material is a colour <i>and</i> a reflection, so it is
     * not the same question the colour swatch answers, and it gets a control of its own.
     */
    private Button materialButton;
    /** The popup behind the material button, filled in each time it opens. */
    private Shell materialPopup;
    /** The names on offer, one row each. Qualified because {@code java.util.List} is already in scope. */
    private org.eclipse.swt.widgets.List materialRows;
    /** True while the material panel is open, so opening and closing it are each done once. */
    private boolean materialOpen;
    /**
     * What a material choice applies to: the host's library when it handed one over, otherwise a few
     * built-in presets so the control is never empty.
     */
    private MaterialLibrary materialLibrary;

    /** True while the slider is being set from the scene, so the two do not chase each other. */
    private boolean applyingSpread;
    /** The material the colour button's drop currently shows, so a refresh that changes nothing makes nothing. */
    private NodeMaterial swatchMaterial;

    private Runnable cameraFit;
    private Runnable cameraFitSelection;

    /**
     * Creates the panel.
     *
     * @param parent the composite to build in
     * @param style  SWT style bits; {@code SWT.NONE} is normal
     * @param scene  the scene to act on, which must outlive the panel
     */
    public SceneControlsPanel(Composite parent, int style, RenderScene scene) {
        super(parent, style);
        this.scene = java.util.Objects.requireNonNull(scene, "scene");
        this.icons = new ViewerIcons(getDisplay());

        setLayout(new GroupedFlowLayout(3, 6, 6, MAX_WIDTH));

        // The order is the order the toolbar reads, and it is also the order the layout packs: rows are
        // cut between whole groups, so arranging the groups to about the same width is what keeps the
        // rows even. The settings of the file live behind one gear rather than in a row of their own,
        // which is what leaves room for the rest of the groups in the first two rows.
        createModeRow();
        createSelectionActions();
        createCameraActions();
        createFileSettingsGroup();
        createViewTogglesRow();
        createSpreadRow();
        createColourRow();
        // Every captioned button is handed a picture of the same size, which is the only way to make
        // their faces match: SWT sizes a push button around its picture and offers no width to set.
        equaliseButtons();
        // The colour button's picture is baked at its final width, so it can only be painted once the
        // group's size is known. Starting from "no colour remembered" forces the first picture.
        swatchMaterial = null;
        syncColour();

        addListener(SWT.Dispose, this::onDispose);
        // A drag in Move mode announces a change per mouse-move event; the controls only have to agree
        // with the scene once per frame, so a burst is collapsed into one refresh.
        changeListener = change -> {
            if (refreshQueued.compareAndSet(false, true)) {
                getDisplay().asyncExec(() -> {
                    refreshQueued.set(false);
                    refresh();
                });
            }
        };
        scene.addListener(changeListener);

        refresh();
    }

    /** Creates the panel with the default style. */
    public SceneControlsPanel(Composite parent, RenderScene scene) {
        this(parent, SWT.NONE, scene);
    }

    /** The scene being acted on. */
    public RenderScene scene() {
        return scene;
    }

    /**
     * Shows {@code scene} instead of the scene the panel was built with, moving the listener over with
     * it, so a host that swaps the part being drawn keeps one panel for all of them.
     *
     * @param scene the scene to act on from now on
     * @throws IllegalStateException when the panel has been disposed
     */
    public void setScene(RenderScene scene) {
        if (isDisposed()) {
            throw new IllegalStateException("This controls panel has been disposed");
        }
        RenderScene next = java.util.Objects.requireNonNull(scene, "scene");
        if (next == this.scene) {
            return;
        }
        closeSpreadPopup();
        spreadIndex = -1;
        this.scene.removeListener(changeListener);
        this.scene = next;
        next.addListener(changeListener);
        refresh();
    }

    /** Hosts with a fixed sample count can display it without offering a conflicting setting. */
    public void setAntiAliasingEditable(boolean editable) {
        antiAliasing.setEnabled(editable);
    }

    // ---------------------------------------------------------------- the rows

    /** What the user does to the selection itself. */
    private void createSelectionActions() {
        separator();
        title("Selection");
        Button visibility = push(Glyph.EYE, "Show or hide the selected elements (H)", "Visible");
        visibility.addListener(SWT.Selection, event -> scene.toggleSelectedVisibility());

        Button resetNode = push(Glyph.RESET,
                "Put the selected elements back the way the file had them (R)", "Reset");
        resetNode.addListener(SWT.Selection, event -> scene.resetSelected());

        Button resetAll = push(Glyph.DISCARD, "Undo every edit made to the whole scene",
                "Discard");
        resetAll.addListener(SWT.Selection, event -> scene.discardAllEdits());
    }

    /** How the user looks at the part. */
    private void createCameraActions() {
        separator();
        title("Camera");
        Button fitAll = push(Glyph.FIT_ALL, "Move in until the part you can see fills the view (F)",
                "Fit all");
        fitAll.addListener(SWT.Selection, event -> {
            if (cameraFit != null) {
                cameraFit.run();
            }
        });

        Button fitSelection = push(Glyph.FIT_SELECTION,
                "Move in until the selected node fills the view (T)", "Focus");
        fitSelection.addListener(SWT.Selection, event -> {
            if (cameraFitSelection != null) {
                cameraFitSelection.run();
            }
        });
    }

    /**
     * What the user has to say about the file, because the file does not say it itself.
     *
     * <p>These settings are asked rarely, they read as a block, and they are the only controls on the
     * toolbar that need a word in front of them to be understood at all: a combo showing nothing but a
     * down arrow says nothing. Left in the row, they were three labels and two wide dropdowns, which
     * made the file's housekeeping the widest thing on the toolbar and pushed the buttons the user
     * actually presses off the edge. So they live behind one button, in a small panel that opens under
     * it, where each can be given a proper label and a comfortable width.</p>
     */
    private void createFileSettingsGroup() {
        separator();
        title("File");
        settingsButton = toggle(Glyph.SETTINGS,
                "How the file is being read: which way up it stands, what its numbers mean, and how "
                        + "smooth its edges are drawn",
                "Settings");
        settingsButton.addListener(SWT.Selection, event -> {
            if (settingsButton.getSelection()) {
                openSettingsPopup();
            } else {
                closeSettingsPopup();
            }
        });
        buildSettingsPopup();
    }

    /**
     * Builds the contents of the settings panel once, and leaves it hidden.
     *
     * <p>Built eagerly rather than on first open so the three combos always exist and {@link #refresh()}
     * can keep them in step with the scene from the start. A setting changed by the host, or by a saved
     * view being restored, has to be showing the moment the panel opens; a panel that only syncs the
     * controls it has already built would open on a value from before.</p>
     */
    private void buildSettingsPopup() {
        settingsPopup = new Shell(getShell(), SWT.TOOL | SWT.ON_TOP);
        settingsPopup.setLayout(new GridLayout(2, false));
        settingsPopup.setBackground(getDisplay().getSystemColor(SWT.COLOR_INFO_BACKGROUND));
        // A file says how its parts sit relative to each other, not which way the thing being modelled
        // stands, so the viewer has to be told. Both controls turn the scene rather than the camera, so
        // the 3D view, any other view of the scene, and the camera framing all follow along.
        settingLabel(settingsPopup, "Up axis");
        upAxis = new Combo(settingsPopup, SWT.READ_ONLY);
        String[] axisLabels = new String[RenderScene.UpAxis.values().length];
        for (int i = 0; i < axisLabels.length; i++) {
            axisLabels[i] = RenderScene.UpAxis.values()[i].label();
        }
        upAxis.setItems(axisLabels);
        upAxis.setLayoutData(settingWidth());
        upAxis.setToolTipText("Which axis of the file points up in the world it was modelled in");
        selectUpAxis();
        upAxis.addListener(SWT.Selection, event -> {
            int chosen = upAxis.getSelectionIndex();
            if (chosen >= 0) {
                scene.setUpAxis(RenderScene.UpAxis.values()[chosen]);
                if (cameraFit != null) {
                    cameraFit.run();
                }
            }
        });

        // "Flip" sits with the up axis rather than out on the toolbar: it is the same question asked the
        // other way round, and it is the only one of the four that is a single press rather than a choice.
        settingLabel(settingsPopup, "Turn it over");
        Button flip = new Button(settingsPopup, SWT.PUSH);
        flip.setText("Flip");
        flip.setLayoutData(settingWidth());
        flip.setToolTipText("Turn the model over, whichever way up it was set");
        flip.addListener(SWT.Selection, event -> {
            scene.flipUpsideDown();
            selectUpAxis();
            if (cameraFit != null) {
                cameraFit.run();
            }
        });

        // A file carries bare numbers and does not reliably say what they mean, so the viewer has to be
        // told. The scale is a display setting only: what the file said, and any export, stay as they are.
        settingLabel(settingsPopup, "File unit");
        fileUnit = new Combo(settingsPopup, SWT.READ_ONLY);
        String[] unitLabels = new String[UNITS.length];
        for (int i = 0; i < unitLabels.length; i++) {
            unitLabels[i] = UNITS[i].label();
        }
        fileUnit.setItems(unitLabels);
        fileUnit.setToolTipText("What one number in the file means. Scaling the view does not change what an export writes");
        selectFileUnit();
        fileUnit.addListener(SWT.Selection, event -> {
            int chosen = fileUnit.getSelectionIndex();
            if (chosen >= 0) {
                scene.setModelScale(UNITS[chosen].factorTo(Units.MILLIMETRE));
                if (cameraFit != null) {
                    cameraFit.run();
                }
            }
        });

        // The stair-steps along a part's silhouette are the first thing a person reads as poor quality.
        // The count is scene state, so a host with its own toolbar can set it too and this combo follows.
        settingLabel(settingsPopup, "Anti-aliasing");
        antiAliasing = new Combo(settingsPopup, SWT.READ_ONLY);
        int[] counts = AntiAliasing.SUPPORTED_SAMPLE_COUNTS;
        String[] countLabels = new String[counts.length];
        for (int i = 0; i < counts.length; i++) {
            countLabels[i] = AntiAliasing.label(counts[i]);
        }
        antiAliasing.setItems(countLabels);
        antiAliasing.setLayoutData(settingWidth());
        antiAliasing.setToolTipText("Samples per pixel along an edge. A machine without multisampling "
                + "draws fewer than asked for");
        selectSampleCount();
        antiAliasing.addListener(SWT.Selection, event -> {
            int chosen = antiAliasing.getSelectionIndex();
            if (chosen >= 0) {
                scene.setSampleCount(counts[chosen]);
            }
        });

        // A band drawn round a pile of parts can be read three ways: it picked the individual parts it
        // touched, it picked the group they sit in as well, or it picked the groups alone. The first is
        // what people want nine times out of ten, because the second lights up half the assembly, so it
        // is the default and the others have to be asked for.
        settingLabel(settingsPopup, "Box select");
        marqueeScopeCombo = new Combo(settingsPopup, SWT.READ_ONLY);
        marqueeScopeCombo.setItems(SCOPE_LABELS);
        marqueeScopeCombo.setLayoutData(settingWidth());
        marqueeScopeCombo.setToolTipText("What a band round parts picks: the parts it touched, the "
                + "group they sit in as well, or the groups alone");
        selectMarqueeScope();
        marqueeScopeCombo.addListener(SWT.Selection, event -> {
            if (applyingMarqueeScope) {
                return;
            }
            int chosen = marqueeScopeCombo.getSelectionIndex();
            if (chosen >= 0) {
                marqueeScopeValue = MarqueeScope.values()[chosen];
                if (marqueeScopeSink != null) {
                    marqueeScopeSink.accept(marqueeScopeValue);
                }
            }
        });

        // How a face is lit is the difference between a part that looks like machined metal and one that
        // looks like folded cardboard: flat shading paints each triangle one colour and shows the
        // tessellation, smooth shading interpolates the normals the file authored and keeps the creases.
        // It is the view's state, not the scene's, so it travels to the 3D widget like the box scope does.
        settingLabel(settingsPopup, "Shading");
        shadingCombo = new Combo(settingsPopup, SWT.READ_ONLY);
        shadingCombo.setItems(SHADING_LABELS);
        shadingCombo.setLayoutData(settingWidth());
        shadingCombo.setToolTipText("Smooth: curved surfaces read as curved, using the normals the file "
                + "authored. Flat: every triangle one colour. Geometry without authored normals is "
                + "always drawn flat");
        selectShadingMode();
        shadingCombo.addListener(SWT.Selection, event -> {
            if (applyingShading) {
                return;
            }
            int chosen = shadingCombo.getSelectionIndex();
            if (chosen >= 0) {
                shadingValue = ShadingMode.values()[chosen];
                if (shadingSink != null) {
                    shadingSink.accept(shadingValue);
                }
            }
        });

        // Whether the eye is a point or the rays are parallel decides how the drawing reads, and people
        // want it both ways: a perspective view to judge what a part looks like, a parallel one to judge
        // proportions and to work from a technical drawing. The switch keeps the part the same size, so
        // pressing it is not something that has to be undone with a zoom.
        settingLabel(settingsPopup, "Projection");        projectionCombo = new Combo(settingsPopup, SWT.READ_ONLY);
        projectionCombo.setItems(PROJECTION_LABELS);
        projectionCombo.setLayoutData(settingWidth());
        projectionCombo.setToolTipText("Perspective: distant parts are smaller, as a camera sees them. "
                + "Orthographic: parallel edges stay parallel, as a drawing shows them");
        projectionCombo.addListener(SWT.Selection, event -> {
            if (applyingProjection) {
                return;
            }
            boolean wantsOrtho = projectionCombo.getSelectionIndex() == 1;
            Projection current = projectionValue;
            boolean isOrtho = current instanceof Projection.Orthographic;
            if (wantsOrtho == isOrtho) {
                return;
            }
            if (projectionToggle != null) {
                projectionToggle.run();
            }
            syncProjection();
        });

        // The angle a lens opens by is the other half of the same question: it is what makes a
        // perspective view look like a wide-angle photograph or a telephoto one. A track alone would cap
        // it at the ends of the track and be useless to someone who knows the number they want, so the
        // typed field sits beside it, as it does for the spread.
        settingLabel(settingsPopup, "Field of view");
        fieldOfViewSlider = new Slider(settingsPopup, SWT.HORIZONTAL);
        fieldOfViewSlider.setMinimum(MINIMUM_FIELD_OF_VIEW);
        fieldOfViewSlider.setMaximum(MAXIMUM_FIELD_OF_VIEW);
        fieldOfViewSlider.setIncrement(1);
        fieldOfViewSlider.setPageIncrement(5);
        GridData fovTrack = new GridData(SWT.FILL, SWT.CENTER, false, false);
        fovTrack.widthHint = 150;
        fieldOfViewSlider.setLayoutData(fovTrack);
        fieldOfViewSlider.setToolTipText("How wide the camera opens. A small angle flattens the scene, a "
                + "large one curves it. The part stays the same size on screen as the angle changes");
        fieldOfViewSlider.addListener(SWT.Selection, event -> {
            if (applyingFieldOfView) {
                return;
            }
            applyFieldOfView(fieldOfViewSlider.getSelection());
        });

        settingLabel(settingsPopup, "Degrees");
        fieldOfViewField = new Text(settingsPopup, SWT.SINGLE | SWT.BORDER);
        GridData fovField = new GridData(SWT.FILL, SWT.CENTER, false, false);
        fovField.widthHint = SPREAD_FIELD_WIDTH;
        fieldOfViewField.setLayoutData(fovField);
        fieldOfViewField.setToolTipText("Type an angle between " + MINIMUM_FIELD_OF_VIEW + " and "
                + MAXIMUM_FIELD_OF_VIEW + " degrees and press Enter");
        fieldOfViewField.addListener(SWT.Traverse, event -> {
            if (event.detail == SWT.TRAVERSE_RETURN) {
                event.doit = false;
                applyTypedFieldOfView();
            }
        });
        fieldOfViewField.addListener(SWT.FocusOut, event -> applyTypedFieldOfView());
        syncProjection();

        // A panel the user cannot get rid of is a window they are stuck with. Escape and a click
        // anywhere outside it are the two ways people reach for, and both have to work.
        settingsPopup.addListener(SWT.Traverse, event -> {
            if (event.detail == SWT.TRAVERSE_ESCAPE) {
                event.doit = false;
                closeSettingsPopup();
            }
        });
        settingsPopup.addListener(SWT.Deactivate, event -> closeSettingsPopup());
    }

    /** A word in front of one of a popup's controls. */
    private void settingLabel(Shell popup, String text) {
        Label label = new Label(popup, SWT.NONE);
        label.setText(text);
        label.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));
    }

    /**
     * How wide a control of the settings panel is.
     *
     * <p>Fixed rather than left to the widget, because a combo sizes itself to its longest row and the
     * three of them would then sit at three different widths, which reads as a pile rather than as a
     * list of settings.</p>
     */
    private static GridData settingWidth() {
        GridData data = new GridData(SWT.BEGINNING, SWT.CENTER, false, false);
        data.widthHint = 150;
        return data;
    }

    /** Opens the settings panel under its button, and keeps the button's face lit while it is open. */
    private void openSettingsPopup() {
        if (settingsOpen || settingsPopup == null || settingsPopup.isDisposed()) {
            return;
        }
        settingsOpen = true;
        settingsPopup.pack();
        Point at = settingsButton.getLocation();
        Rectangle button = settingsButton.getBounds();
        Point mapped = settingsPopup.getDisplay().map(getShell(), null, at.x, at.y + button.height + 2);
        settingsPopup.setLocation(mapped);
        // The view may have changed its mind about the projection or the angle since the panel was built —
        // a restored view, or the first frame finally having measured the scene — so the panel reads the
        // truth again on the way in rather than showing what it happened to know at startup.
        syncProjection();
        settingsPopup.setVisible(true);
        // Registered only while it is open: a listener that is always on would be consulted for every
        // click in the application for the sake of a panel that is almost always shut.
        getDisplay().addListener(SWT.MouseDown, outsideClick);
    }

    /** Hides the settings panel again, and the lit face of the button with it. */
    private void closeSettingsPopup() {
        if (!settingsOpen) {
            return;
        }
        settingsOpen = false;
        getDisplay().removeListener(SWT.MouseDown, outsideClick);
        if (settingsPopup != null && !settingsPopup.isDisposed() && settingsPopup.getVisible()) {
            settingsPopup.setVisible(false);
        }
        if (settingsButton != null && !settingsButton.isDisposed() && settingsButton.getSelection()) {
            settingsButton.setSelection(false);
            Tick tick = tickFor(settingsButton);
            if (tick != null) {
                paintTick(tick);
            }
        }
    }

    /**
     * Closes the panel when the mouse is pressed anywhere outside it.
     *
     * <p>{@code SWT.Deactivate} covers the case where the panel had the keyboard and lost it, but a
     * panel the user only points at never becomes the active window, so a click on the 3D view would
     * otherwise leave it standing there. The button that opens the panel is left to its own listener,
     * which is what decides whether a click there opens or closes it.</p>
     */
    private final Listener outsideClick = event -> {
        if (!(event.widget instanceof Control widget)) {
            return;
        }
        // Each panel is left alone when the press landed on the button that owns it — that button's own
        // listener decides whether the panel opens or closes — or anywhere inside the panel itself.
        boolean onSettings = widget == settingsButton
                || (settingsPopup != null && widget.getShell() == settingsPopup);
        boolean onMaterial = widget == materialButton
                || (materialPopup != null && widget.getShell() == materialPopup);
        boolean onSpread = widget == spreadButton
                || (spreadPopup != null && widget.getShell() == spreadPopup);
        if (!onSettings) {
            closeSettingsPopup();
        }
        if (!onMaterial) {
            closeMaterialPopup();
        }
        if (!onSpread) {
            closeSpreadPopup();
        }
    };

    /** Ticks about the picture rather than about the part. */
    private void createViewTogglesRow() {
        separator();
        title("Display");
        // The grid belongs to the view rather than to the scene: it says how the part is being shown,
        // not what the part is, so a host with its own toolbar drives it through the 3D widget and this
        // tick only mirrors that.
        groundGrid = toggle(Glyph.GRID,
                "The measuring grid on the floor under the part", "Grid");
        groundGrid.addListener(SWT.Selection, event -> {
            if (groundGridSink != null && !applyingGrid) {
                groundGridSink.accept(groundGrid.getSelection());
            }
        });
    }

    /**
     * The three interaction modes, one toggle button each, painted like every other button here.
     *
     * <p>Select is the plain behaviour: a click highlights parts and the mouse only ever moves the
     * camera. Move and Scale draw a gizmo over the selection whose handles the mouse can grab, which
     * is why they are offered as a choice rather than always on — a gizmo in the way of a pick is
     * worse than no gizmo when all the user wanted was to select something.</p>
     *
     * <p>A radio group was the obvious widget and was tried: on Windows it draws a small grey dot with
     * the glyph beside it, which neither lines up with the buttons either side of it nor says which
     * mode a drag on the canvas would honour. So the modes are toggles like the rest of the toolbar,
     * and the scene is what keeps them mutually exclusive — see {@link #selectMode()}.</p>
     */
    private void createModeRow() {
        separator();
        title("Tools");
        RenderScene.InteractionMode[] modes = RenderScene.InteractionMode.values();
        modeButtons = new Button[modes.length];
        modeGlyphs = new Glyph[modes.length];
        for (int i = 0; i < modes.length; i++) {
            RenderScene.InteractionMode mode = modes[i];
            Glyph glyph = switch (mode) {
                case SELECT -> Glyph.CURSOR;
                case TRANSLATE -> Glyph.MOVE;
                case SCALE -> Glyph.SCALE;
            };
            Button toggle = new Button(this, SWT.TOGGLE);
            toggle.setToolTipText(switch (mode) {
                case SELECT -> "Click selects parts; the mouse only moves the camera.";
                case TRANSLATE -> "Drag an arrow to move the selection along that axis.";
                case SCALE -> "Drag a staff to stretch the selection along that axis.";
            });
            named(toggle, mode.label());
            captioned.add(new CaptionedButton(toggle, glyph, mode.label()));
            toggle.addListener(SWT.Selection, event -> {
                if (toggle.getSelection()) {
                    scene.setInteractionMode(mode);
                }
                // Clicking the mode that is already on turns its face off, which is not a mode the
                // scene can be in. The row is put back the way the scene says before the next paint.
                selectMode();
            });
            modeButtons[i] = toggle;
            modeGlyphs[i] = glyph;
        }
        // Box select belongs with the modes rather than with the view ticks: it decides what a left
        // drag on the canvas does, which is the same question the three modes answer, and it is painted
        // the same way so the four read as one choice.
        marqueeButton = new Button(this, SWT.TOGGLE);
        marqueeButton.setToolTipText("Drag a band around parts to select them (b). Off: a left drag orbits.");
        named(marqueeButton, MARQUEE_LABEL);
        captioned.add(new CaptionedButton(marqueeButton, Glyph.MARQUEE, MARQUEE_LABEL));
        marqueeButton.addListener(SWT.Selection, event -> {
            if (applyingMarquee) {
                return;
            }
            marqueeSelected = marqueeButton.getSelection();
            if (marqueeSink != null) {
                marqueeSink.accept(marqueeSelected);
            }
            selectMode();
        });
        // The next separator closes this group, so it is the next entry equaliseButtons will walk.
        modeGroup = captionedGroups.size();
    }

    /**
     * The spread group: one button that opens a small menu, and the two controls that act on a spread
     * without needing a number.
     *
     * <p>A slider bolted into the toolbar was what this used to be, and it answered neither of the two
     * questions people actually ask. "How far apart" wants a track with room at both ends — a few
     * percent for a stack of plates, several thousand for a car — and a fixed track spends most of its
     * length on the middle. "Exactly this much" wants a number typed in, which a slider cannot take at
     * all. So the number moves into a menu of its own, the same way the file settings did, and the
     * toolbar keeps a single button plus the current value.</p>
     */
    private void createSpreadRow() {
        separator();
        title("Assembly");
        spreadButton = toggle(Glyph.EXPLODE,
                "Open the selected parts apart from each other", "Spread");
        spreadButton.addListener(SWT.Selection, event -> {
            if (spreadButton.getSelection()) {
                openSpreadPopup();
            } else {
                closeSpreadPopup();
            }
        });
        Button spreadReset = push(Glyph.COLLAPSE, "Close all spreads", "Close");
        spreadReset.addListener(SWT.Selection, event -> scene.setSpreads(List.of()));
        // "All" rather than "Assembly": the group title above already says what is being assembled, and
        // the long word is what made every button in this row wider than the rest of the toolbar.
        spreadAll = toggle(Glyph.STACK,
                "Spread every element in the file, not just the ones selected", "All");
        spreadAll.addListener(SWT.Selection, event -> {
            spreadIndex = -1;
            syncSpread();
        });
        buildSpreadPopup();
    }

    /**
     * Builds the menu the Spread button opens, and leaves it hidden.
     *
     * <p>Built eagerly rather than on first open, so {@link #syncSpread()} can keep the slider and the
     * number in step with the scene from the start — a spread opened by a host, or restored with a saved
     * view, has to be showing the moment the menu opens.</p>
     */
    private void buildSpreadPopup() {
        spreadPopup = new Shell(getShell(), SWT.TOOL | SWT.ON_TOP);
        spreadPopup.setLayout(new GridLayout(2, false));
        spreadPopup.setBackground(getDisplay().getSystemColor(SWT.COLOR_INFO_BACKGROUND));

        settingLabel(spreadPopup, "Modifier");
        spreadList = new Combo(spreadPopup, SWT.READ_ONLY);
        GridData listData = new GridData(SWT.FILL, SWT.CENTER, true, false);
        listData.widthHint = 310;
        spreadList.setLayoutData(listData);
        spreadList.addListener(SWT.Selection, event -> {
            spreadIndex = spreadList.getSelectionIndex() - 1;
            spreadAxis.select(0);
            spreadMode.select(0);
            syncSpread();
        });
        settingLabel(spreadPopup, "Spacing");
        spreadMode = new Combo(spreadPopup, SWT.READ_ONLY);
        spreadMode.setItems("Equal spacing", "Proportional");
        spreadMode.select(0);
        settingLabel(spreadPopup, "Axis");
        spreadAxis = new Combo(spreadPopup, SWT.READ_ONLY);
        spreadAxis.setItems("Free", "X", "Y", "Z");
        spreadAxis.select(0);
        Listener changeLayout = event -> {
            if (spreadIndex >= 0) {
                applySpread(scene.spreads().get(spreadIndex).factor());
            }
        };
        spreadAxis.addListener(SWT.Selection, changeLayout);
        spreadMode.addListener(SWT.Selection, changeLayout);

        settingLabel(spreadPopup, "Distance");
        spreadSlider = new Slider(spreadPopup, SWT.HORIZONTAL);
        spreadSlider.setMinimum(0);
        spreadSlider.setMaximum(SPREAD_SLIDER_STEPS);
        spreadSlider.setIncrement(1);
        spreadSlider.setPageIncrement(SPREAD_SLIDER_STEPS / 10);
        GridData track = new GridData(SWT.FILL, SWT.CENTER, false, false);
        track.widthHint = 200;
        spreadSlider.setLayoutData(track);
        spreadSlider.setToolTipText("How far apart. The track is finer at the near end, where most "
                + "spreads live, and runs out to " + SPREAD_TRACK_PERCENT + "% at the far end.");
        spreadSlider.addListener(SWT.Selection, event -> {
            if (!applyingSpread) {
                applySpread(factorAt(spreadSlider.getSelection()));
            }
        });

        // A track is no use at all once a person knows the number they want, and a track can never reach
        // past its own end. The field takes any number, so a spread can be opened further than the
        // slider would ever go.
        settingLabel(spreadPopup, "Percent");
        spreadField = new Text(spreadPopup, SWT.SINGLE | SWT.BORDER);
        GridData field = new GridData(SWT.FILL, SWT.CENTER, false, false);
        field.widthHint = SPREAD_FIELD_WIDTH;
        spreadField.setLayoutData(field);
        spreadField.setToolTipText("Type a distance as a percentage of the model's own size and press "
                + "Enter. Any number is accepted, however far past the end of the track");
        spreadField.addListener(SWT.Traverse, event -> {
            if (event.detail == SWT.TRAVERSE_RETURN) {
                event.doit = false;
                applyTypedPercent();
            }
        });
        spreadField.addListener(SWT.FocusOut, event -> applyTypedPercent());
        removeSpread = new Button(spreadPopup, SWT.PUSH);
        removeSpread.setText("Remove");
        removeSpread.addListener(SWT.Selection, event -> {
            var next = new ArrayList<>(scene.spreads());
            next.remove(spreadIndex);
            spreadIndex = next.size() - 1;
            scene.setSpreads(next);
            syncSpread();
        });

        spreadPopup.addListener(SWT.Traverse, event -> {
            if (event.detail == SWT.TRAVERSE_ESCAPE) {
                event.doit = false;
                closeSpreadPopup();
            }
        });
        spreadPopup.addListener(SWT.Deactivate, event -> closeSpreadPopup());
    }

    /**
     * The spread a slider position stands for.
     *
     * <p>Square-law rather than linear: the useful range of a spread is a handful of percent to a few
     * times the model, and a linear track spends three quarters of its length on values nobody asks
     * for. Squaring puts the fine control at the near end and still leaves room at the far one.</p>
     */
    private static float factorAt(int position) {
        if (position <= 0) {
            return 0.0f;
        }
        float share = position / (float) SPREAD_SLIDER_STEPS;
        return SPREAD_TRACK_PERCENT / 100.0f * share * share;
    }

    /** The slider position that shows {@code factor}, pinned to the ends of the track. */
    private static int positionFor(float factor) {
        if (factor <= 0.0f) {
            return 0;
        }
        float share = (float) Math.sqrt(factor * 100.0f / SPREAD_TRACK_PERCENT);
        return Math.round(Math.min(1.0f, share) * SPREAD_SLIDER_STEPS);
    }

    /** Reads the typed number and applies it, ignoring anything that is not a number. */
    private void applyTypedPercent() {
        float factor = parsePercent(spreadField.getText());
        if (Float.isNaN(factor)) {
            syncSpread();
            return;
        }
        applySpread(factor);
    }

    /**
     * The number in {@code text} as a spread factor, or NaN when it is not a number.
     *
     * <p>A percent sign and a decimal comma are both accepted, because the field says "percent" and
     * this application runs in locales where a comma is the decimal mark. A factor has to be finite:
     * the scene refuses an infinite one outright, and "Infinity" typed into a field would otherwise
     * look like a value the control had lost.</p>
     */
    private static float parsePercent(String text) {
        String trimmed = text.trim();
        if (trimmed.endsWith("%")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        if (trimmed.isEmpty()) {
            return Float.NaN;
        }
        try {
            float percent = Float.parseFloat(trimmed.replace(',', '.'));
            return Float.isFinite(percent) ? percent / 100.0f : Float.NaN;
        } catch (NumberFormatException notANumber) {
            return Float.NaN;
        }
    }

    private void createColourRow() {
        separator();
        title("Appearance");
        colourButton = push(Glyph.DROPLET,
                "Repaint the selected elements; the file's own colour comes back with clear",
                "Colour");
        colourButton.addListener(SWT.Selection, event -> chooseColour());

        Button clearColour = push(Glyph.COLOUR_RESET,
                "Let the colour the file carries show through again", "Clear");
        clearColour.addListener(SWT.Selection, event -> resetColour());

        colourSubtree = toggle(Glyph.TREE,
                "Repaint everything under the selection as well", "Subtree");

        materialButton = toggle(Glyph.MATERIAL,
                "Give the selected elements a material from the file's library: its colour and the way "
                        + "its surface answers the light",
                "Material");
        materialButton.addListener(SWT.Selection, event -> {
            if (materialButton.getSelection()) {
                openMaterialPopup();
            } else {
                closeMaterialPopup();
            }
        });
        buildMaterialPopup();
        // The next separator closes this group, so it is the next entry equaliseButtons will walk.
        colourGroup = captionedGroups.size();
    }

    // ---------------------------------------------------------------- colours

    /**
     * Opens the colour picker and paints what it applies to.
     *
     * <p>The picker starts from the colour the first target is already drawing with, so the dialog
     * shows the truth rather than a grey that happens to be the fallback.</p>
     */
    private void chooseColour() {
        Collection<RenderSceneNode> targets = colourTargets();
        if (targets.isEmpty()) {
            return;
        }
        ColorDialog dialog = new ColorDialog(getShell());
        dialog.setText("Colour");
        NodeMaterial current = scene.materialFor(targets.iterator().next());
        dialog.setRGB(toSwRgb(current));
        RGB chosen = dialog.open();
        if (chosen == null) {
            return;
        }
        scene.setMaterial(targets, new NodeMaterial(chosen.red / 255.0f, chosen.green / 255.0f,
                chosen.blue / 255.0f, current.alpha()));
    }

    /**
     * Turns a material into the colour SWT expects.
     *
     * <p>SWT does have an {@link RGB} constructor that takes floats, but it measures in hundredths
     * (0 to 100) rather than the [0,1] range a material carries, so {@code new RGB(0.9f, 0.1f, 0.1f)}
     * comes back as 230, 26, 23. Going through 0..255 integers is the only reading that survives.</p>
     */
    private static RGB toSwRgb(NodeMaterial material) {
        return new RGB(Math.round(material.red() * 255.0f),
                Math.round(material.green() * 255.0f),
                Math.round(material.blue() * 255.0f));
    }

    /** Lets the file's colour back in for everything the picker would have painted. */
    private void resetColour() {
        for (RenderSceneNode node : colourTargets()) {
            scene.clearMaterial(node);
            scene.clearShading(node);
        }
    }

    /**
     * What a colour change applies to: the selection, plus its descendants when the tick is on.
     *
     * <p>The scene keeps colours per element rather than pushing them down a subtree, because a file
     * that colours each child individually would be wiped by a repaint of the assembly. The tick is
     * how a person asks for that anyway.</p>
     */
    private Collection<RenderSceneNode> colourTargets() {
        List<RenderSceneNode> picked = scene.selection();
        if (picked.isEmpty()) {
            return List.of();
        }
        if (!colourSubtree.getSelection()) {
            return picked;
        }
        List<RenderSceneNode> all = new ArrayList<>(picked);
        for (RenderSceneNode node : picked) {
            collectSubtree(node, all);
        }
        return all;
    }

    private void collectSubtree(RenderSceneNode node, List<RenderSceneNode> into) {
        for (RenderSceneNode child : node.children()) {
            into.add(child);
            collectSubtree(child, into);
        }
    }

    /**
     * Puts the colour in the button's picture, so the drop shows what the button is about to apply.
     *
     * <p>The picture is made again rather than recoloured: an SWT {@link Image} is immutable once built,
     * and the colour changes far less often than the panel repaints. The old one is freed first, so a
     * user working through a dozen shades leaves one image behind rather than a dozen.</p>
     */
    private void syncColour() {
        Collection<RenderSceneNode> targets = colourTargets();
        if (targets.isEmpty()) {
            swatchMaterial = null;
            showColourPicture(null);
            colourButton.setToolTipText("Repaint the selected elements; the file's own colour comes "
                    + "back with clear");
            return;
        }
        RenderSceneNode first = targets.iterator().next();
        NodeMaterial material = scene.materialFor(first);
        if (material.equals(swatchMaterial)) {
            return;
        }
        swatchMaterial = material;
        showColourPicture(toSwRgb(material));
        colourButton.setToolTipText(String.format(java.util.Locale.ROOT,
                "%d element%s, red %.2f, green %.2f, blue %.2f, alpha %d%%, %s",
                targets.size(), targets.size() == 1 ? "" : "s",
                material.red(), material.green(), material.blue(),
                Math.round(material.alpha() * 100.0f),
                material.equals(first.material()) ? "from the file" : "set by you"));
    }

    /**
     * Hands the colour button the picture it should show: the coloured drop when {@code farbe} names a
     * colour, the shared ink-only picture otherwise.
     */
    private void showColourPicture(RGB farbe) {
        GroupedFlowLayout.Fixed size = colourButtonSize;
        if (size == null || colourButton.isDisposed()) {
            return;
        }
        Image next = farbe == null
                ? icons.image(Glyph.DROPLET, "Colour", size.width(), size.height())
                : icons.colourImage(Glyph.DROPLET, "Colour", size.width(), size.height(), farbe);
        if (next == colourPicture) {
            return;
        }
        colourButton.setImage(next);
        if (colourPicture != null && !colourPicture.isDisposed()) {
            colourPicture.dispose();
        }
        colourPicture = farbe == null ? null : next;
    }

    // ---------------------------------------------------------------- materials

    /**
     * Builds the material panel once and leaves it hidden.
     *
     * <p>A list rather than a combo in the row, for the same reason the file settings went behind the
     * gear: a library holds dozens of names, and a control wide enough to show one of them would be the
     * widest thing on the toolbar. A list also lets a person see several names at once, which is how a
     * material is recognised — "Farbig_Blau_Material Matt" next to "PhantomMAT" tells you something that
     * one of them in a closed box does not.</p>
     */
    private void buildMaterialPopup() {
        materialPopup = new Shell(getShell(), SWT.TOOL | SWT.ON_TOP);
        materialPopup.setLayout(new GridLayout(1, false));
        materialPopup.setBackground(getDisplay().getSystemColor(SWT.COLOR_INFO_BACKGROUND));
        Label heading = new Label(materialPopup, SWT.NONE);
        heading.setText("Material");
        heading.setLayoutData(new GridData(SWT.BEGINNING, SWT.CENTER, false, false));
        materialRows = new org.eclipse.swt.widgets.List(materialPopup, SWT.V_SCROLL | SWT.BORDER);
        GridData rows = new GridData(SWT.FILL, SWT.FILL, false, false);
        rows.widthHint = 230;
        rows.heightHint = 190;
        materialRows.setLayoutData(rows);
        materialRows.setToolTipText("The materials the file's library offers. A material carries a colour "
                + "and the way the surface answers the light");
        materialRows.addListener(SWT.Selection, event -> applyMaterialFromList());

        Button clear = new Button(materialPopup, SWT.PUSH);
        clear.setText("Let the file's own material show");
        clear.setLayoutData(new GridData(SWT.FILL, SWT.CENTER, false, false));
        clear.addListener(SWT.Selection, event -> {
            for (RenderSceneNode node : colourTargets()) {
                scene.clearMaterial(node);
                scene.clearShading(node);
            }
        });

        materialPopup.addListener(SWT.Traverse, event -> {
            if (event.detail == SWT.TRAVERSE_ESCAPE) {
                event.doit = false;
                closeMaterialPopup();
            }
        });
        materialPopup.addListener(SWT.Deactivate, event -> closeMaterialPopup());
    }

    /** Opens the spread menu under its button, and keeps the button's face lit while it is open. */
    private void openSpreadPopup() {
        if (spreadOpen || spreadPopup == null || spreadPopup.isDisposed()) {
            return;
        }
        var modifiers = scene.spreads();
        var selection = scene.spreadSelection();
        spreadIndex = -1;
        if (!spreadAll.getSelection()) {
            for (int i = modifiers.size() - 1; i >= 0; i--) {
                if (selection.size() < 2 || modifiers.get(i).targets().equals(selection)) {
                    spreadIndex = i;
                    break;
                }
            }
        }
        spreadAxis.select(0);
        spreadMode.select(0);
        syncSpread();
        spreadOpen = true;
        spreadPopup.pack();
        Point at = spreadButton.getLocation();
        Rectangle button = spreadButton.getBounds();
        Point mapped = spreadPopup.getDisplay().map(getShell(), null, at.x, at.y + button.height + 2);
        spreadPopup.setLocation(mapped);
        spreadPopup.setVisible(true);
        getDisplay().addListener(SWT.MouseDown, outsideClick);
    }

    /** Hides the spread menu again, and the lit face of the button with it. */
    private void closeSpreadPopup() {
        if (!spreadOpen) {
            return;
        }
        spreadOpen = false;
        getDisplay().removeListener(SWT.MouseDown, outsideClick);
        if (spreadPopup != null && !spreadPopup.isDisposed() && spreadPopup.getVisible()) {
            spreadPopup.setVisible(false);
        }
        if (spreadButton != null && !spreadButton.isDisposed() && spreadButton.getSelection()) {
            spreadButton.setSelection(false);
            Tick tick = tickFor(spreadButton);
            if (tick != null) {
                paintTick(tick);
            }
        }
    }

    /**
     * Puts the names of the current library into the list, and remembers the entries beside them.
     *
     * <p>Filled on open rather than once at build time: a host hands over its library when the file is
     * opened, which is after this panel was built, and a library read from disk can fail and be retried.
     * With nothing configured, the built-in presets are offered, so the control always has something to
     * answer with rather than sitting there empty.</p>
     */
    private void fillMaterialList() {
        MaterialLibrary library = materialLibrary;
        List<MaterialLibrary.Entry> entries = library == null
                ? MaterialPresets.entries()
                : library.entries();
        String[] names = new String[entries.size()];
        for (int i = 0; i < names.length; i++) {
            MaterialLibrary.Entry entry = entries.get(i);
            names[i] = entry.name().isEmpty() ? "(nameless " + (i + 1) + ")" : entry.name();
        }
        materialRows.setItems(names);
        materialRows.setData(entries);
    }

    /** Applies the row the person picked to everything the colour buttons would paint. */
    private void applyMaterialFromList() {
        int chosen = materialRows.getSelectionIndex();
        if (!(materialRows.getData() instanceof List<?> entries) || chosen < 0
                || chosen >= entries.size()) {
            return;
        }
        Collection<RenderSceneNode> targets = colourTargets();
        if (targets.isEmpty()) {
            return;
        }
        MaterialLibrary.Entry entry = (MaterialLibrary.Entry) entries.get(chosen);
        scene.setMaterial(targets, entry.material());
        // A library that states only a colour has nothing to say about gloss; the honest answer then is
        // to drop any reflection override, so the file's own shows through rather than a stale one.
        if (entry.hasShading()) {
            scene.setShading(targets, entry.shading());
        } else {
            for (RenderSceneNode node : targets) {
                scene.clearShading(node);
            }
        }
    }

    /** Opens the material panel under its button, and keeps the button's face lit while it is open. */
    private void openMaterialPopup() {
        if (materialOpen || materialPopup == null || materialPopup.isDisposed()) {
            return;
        }
        fillMaterialList();
        materialOpen = true;
        materialPopup.pack();
        Point at = materialButton.getLocation();
        Rectangle button = materialButton.getBounds();
        Point mapped = materialPopup.getDisplay().map(getShell(), null, at.x, at.y + button.height + 2);
        materialPopup.setLocation(mapped);
        materialPopup.setVisible(true);
        getDisplay().addListener(SWT.MouseDown, outsideClick);
    }

    /** Hides the material panel again, and the lit face of the button with it. */
    private void closeMaterialPopup() {
        if (!materialOpen) {
            return;
        }
        materialOpen = false;
        getDisplay().removeListener(SWT.MouseDown, outsideClick);
        if (materialPopup != null && !materialPopup.isDisposed() && materialPopup.getVisible()) {
            materialPopup.setVisible(false);
        }
        if (materialButton != null && !materialButton.isDisposed() && materialButton.getSelection()) {
            materialButton.setSelection(false);
            Tick tick = tickFor(materialButton);
            if (tick != null) {
                paintTick(tick);
            }
        }
    }

    /**
     * The materials the button offers.
     *
     * <p>Voyager knows nothing about where a host's materials come from, so a host that has a library
     * hands it over here, and the toolbar then offers the names the authoring system used. Until then the
     * built-in presets are offered.</p>
     *
     * @param library the materials to offer, or null to fall back to the presets
     */
    public void setMaterialLibrary(MaterialLibrary library) {
        materialLibrary = library;
    }

    /** The library currently offered, null while the built-in presets are being used. */
    public MaterialLibrary materialLibrary() {
        return materialLibrary;
    }

    // ---------------------------------------------------------------- the spread

    /**
     * Only the explicit All option may open a single root into its parts.
     */
    private void applySpread(float factor) {
        int index = spreadAxis.getSelectionIndex();
        RenderScene.Axis axis = index <= 0 ? null : RenderScene.Axis.values()[index - 1];
        var mode = RenderScene.SpreadMode.values()[spreadMode.getSelectionIndex()];
        var next = new ArrayList<>(scene.spreads());
        if (spreadIndex >= 0) {
            next.set(spreadIndex, new RenderScene.Spread(next.get(spreadIndex).targets(), factor, axis, mode));
        } else if (factor != 0) {
            var group = spreadAll.getSelection() ? scene.assemblySpreadTargets() : scene.spreadSelection();
            if (group.size() < 2) {
                return;
            }
            spreadIndex = next.size();
            next.add(new RenderScene.Spread(group, factor, axis, mode));
        }
        scene.setSpreads(next);
    }

    /** Puts the button, the track and the typed number in step with the scene. */
    private void syncSpread() {
        var modifiers = scene.spreads();
        if (spreadIndex >= modifiers.size()) {
            spreadIndex = -1;
        }
        var current = spreadIndex < 0 ? null : modifiers.get(spreadIndex);
        float factor = current == null ? 0 : current.factor();
        applyingSpread = true;
        try {
            boolean canAdd = spreadAll.getSelection() || scene.spreadSelection().size() >= 2;
            boolean canSpread = canAdd || !modifiers.isEmpty();
            String hilfe = !canSpread
                    ? "Select at least two separate branches, or switch on \"All\""
                    : spreadAll.getSelection()
                            ? "Spread the whole assembly"
                            : "Spread selected branches (E, move mouse, X/Y/Z to constrain)";
            if (spreadButton.isEnabled() != canSpread) {
                spreadButton.setEnabled(canSpread);
            }
            spreadButton.setToolTipText(hilfe);
            if (spreadPopup == null || spreadPopup.isDisposed()) {
                return;
            }
            // A number being typed is the person's, not the scene's. Writing the scene's value into the
            // field mid-typing would replace "1" with "0" the moment a change landed, which makes the
            // field impossible to use.
            String[] items = new String[modifiers.size() + 1];
            items[0] = spreadAll.getSelection() ? "New: whole assembly" : "New: selection";
            for (int i = 0; i < modifiers.size(); i++) {
                var entry = modifiers.get(i);
                String name = entry.targets().getFirst().label();
                items[i + 1] = (i + 1) + ". " + (entry.axis() == null ? "Free" : entry.axis())
                        + " " + Math.round(entry.factor() * 100) + "% · " + entry.targets().size()
                        + " parts: " + name.substring(0, Math.min(24, name.length()));
            }
            if (!Arrays.equals(items, spreadList.getItems())) {
                spreadList.setItems(items);
            }
            spreadList.select(spreadIndex + 1);
            removeSpread.setEnabled(current != null);
            boolean typing = spreadField.isFocusControl();
            if (current != null) {
                RenderScene.Axis axis = current.axis();
                spreadMode.select(current.mode().ordinal());
                spreadAxis.select(axis == null ? 0 : axis.ordinal() + 1);
            }
            spreadMode.setEnabled(canAdd || current != null);
            spreadAxis.setEnabled(canAdd || current != null);
            spreadSlider.setEnabled(canAdd || current != null);
            spreadField.setEnabled(canAdd || current != null);
            if (!typing) {
                spreadSlider.setSelection(positionFor(factor));
                spreadField.setText(Math.round(factor * 100.0f) + "");
            }
            spreadSlider.setToolTipText(hilfe);
            spreadField.setToolTipText("Type a distance as a percentage of the model's own size and "
                    + "press Enter. Any number is accepted, however far past the end of the track");
        } finally {
            applyingSpread = false;
        }
    }

    /** Puts the combo in step with the scene, which matters after a flip or a host's own call. */
    private void selectUpAxis() {
        RenderScene.UpAxis axis = scene.upAxis();
        upAxis.select(axis == null ? -1 : axis.ordinal());
    }

    /** Puts the combo in step with the scene, which matters after a host's own call. */
    private void selectFileUnit() {
        float scale = scene.modelScale();
        for (int i = 0; i < UNITS.length; i++) {
            if (UNITS[i].factorTo(Units.MILLIMETRE) == scale) {
                fileUnit.select(i);
                return;
            }
        }
        fileUnit.select(-1);
    }

    /**
     * Puts the anti-aliasing combo in step with the scene.
     *
     * <p>The scene holds the count that was asked for, not the count the driver agreed to, so the combo
     * always has a match. A host could still set a count the built-in list has dropped; that leaves
     * nothing selected rather than pointing at the wrong row.</p>
     */
    private void selectSampleCount() {
        int[] counts = AntiAliasing.SUPPORTED_SAMPLE_COUNTS;
        int wanted = scene.sampleCount();
        for (int i = 0; i < counts.length; i++) {
            if (counts[i] == wanted) {
                antiAliasing.select(i);
                return;
            }
        }
        antiAliasing.select(-1);
    }

    // ---------------------------------------------------------------- the camera

    /**
     * Lets the panel fit a 3D view it was paired with to its scene. {@link VoyagerView} wires this
     * up; a host that builds the parts itself can pass the same thing through
     * {@link Viewer3DPanel#fitAll()}.
     */
    public void setCameraFit(Runnable fit) {
        this.cameraFit = fit;
    }

    /**
     * Lets the panel move a 3D view in onto the node selected in the tree. {@link VoyagerView} wires
     * this up; a host that builds the parts itself can pass the same thing through
     * {@link Viewer3DPanel#fitSelection()}.
     */
    public void setCameraFitSelection(Runnable fit) {
        this.cameraFitSelection = fit;
    }

    /**
     * Lets the panel switch the ground grid of the 3D view it was paired with.
     *
     * <p>The grid is a property of the view rather than of the scene, so unlike every other control here
     * it has no scene state to read or write; the sink is the widget it belongs to. {@link VoyagerView}
     * wires this up; a host that builds the parts itself can pass the same thing through
     * {@link Viewer3DPanel#setGroundGrid(boolean)}.</p>
     */
    public void setGroundGridToggle(Consumer<Boolean> sink) {
        this.groundGridSink = sink;
    }

    /**
     * Shows the grid tick as checked or unchecked, without acting on anything.
     *
     * <p>For a host that owns the grid — its own toolbar, or a saved setting — so the tick reads the
     * truth instead of contradicting the picture.</p>
     */
    public void setGroundGridSelected(boolean enabled) {
        if (groundGrid == null || groundGrid.getSelection() == enabled) {
            return;
        }
        // The tick's listener would otherwise send the same value back into the widget that just
        // reported it. Harmless, but it makes a host's own setter look like a loop.
        applyingGrid = true;
        groundGrid.setSelection(enabled);
        applyingGrid = false;
        syncTicks();
    }

    /** Whether the grid tick is showing itself checked. */
    public boolean groundGridSelected() {
        return groundGrid != null && groundGrid.getSelection();
    }

    /**
     * Lets the panel switch box select on the 3D view it was paired with.
     *
     * <p>Box select is a property of the view rather than of the scene, so like the ground grid it has
     * no scene state to read or write; the sink is the widget it belongs to. {@link VoyagerView} wires
     * this up; a host that builds the parts itself can pass the same thing through
     * {@link Viewer3DPanel#setMarqueeSelecting(boolean)}.</p>
     */
    public void setMarqueeToggle(Consumer<Boolean> sink) {
        this.marqueeSink = sink;
    }

    /**
     * Shows the box-select toggle lit or unlit, without acting on anything.
     *
     * <p>For a host that owns box select — its own toolbar, or the {@code b} key in the 3D view — so the
     * button reads the truth instead of contradicting what the mouse would do.</p>
     */
    public void setMarqueeSelected(boolean enabled) {
        if (marqueeButton == null || marqueeSelected == enabled) {
            return;
        }
        marqueeSelected = enabled;
        selectMode();
    }

    /** Whether the box-select toggle is showing itself lit. */
    public boolean marqueeSelected() {
        return marqueeButton != null && marqueeButton.getSelection();
    }

    /**
     * Lets the panel change what a box-select band picks.
     *
     * <p>The scope belongs to the 3D view, which is where the band is measured, not to the scene, so
     * there is no scene state to write. {@link VoyagerView} wires this up.</p>
     */
    public void setMarqueeScopeSink(Consumer<MarqueeScope> sink) {
        this.marqueeScopeSink = sink;
    }

    /**
     * Shows one of the two box-select scopes in the settings panel, without acting on anything.
     *
     * <p>For a host that sets the scope itself — a saved preference, or its own toolbar — so the combo
     * reads the truth the moment the panel is opened.</p>
     */
    public void setMarqueeScopeSelected(MarqueeScope scope) {
        marqueeScopeValue = scope == null ? MarqueeScope.LEAVES : scope;
        selectMarqueeScope();
    }

    /** The scope the panel is showing. */
    public MarqueeScope marqueeScopeSelected() {
        return marqueeScopeValue;
    }

    /** Puts the combo in step with the scope the view is using. */
    private void selectMarqueeScope() {
        applyingMarqueeScope = true;
        try {
            marqueeScopeCombo.select(marqueeScopeValue.ordinal());
        } finally {
            applyingMarqueeScope = false;
        }
    }

    /**
     * Lets the panel change how the faces are lit.
     *
     * <p>Shading belongs to the 3D view rather than to the scene: it says how the picture is produced,
     * not what the model is, so two views of one scene can be shaded differently. {@link VoyagerView}
     * wires this up.</p>
     */
    public void setShadingSink(Consumer<ShadingMode> sink) {
        this.shadingSink = sink;
    }

    /**
     * Shows one of the two shading modes in the settings panel, without acting on anything.
     *
     * <p>For a host that chooses the shading itself — a saved preference, or its own toolbar — so the
     * combo reads the truth the moment the panel is opened.</p>
     */
    public void setShadingSelected(ShadingMode mode) {
        shadingValue = mode == null ? ShadingMode.defaultMode() : mode;
        selectShadingMode();
    }

    /** The shading mode the panel is showing. */
    public ShadingMode shadingSelected() {
        return shadingValue;
    }

    /** Puts the combo in step with the shading the view is using. */
    private void selectShadingMode() {
        if (shadingCombo == null || shadingCombo.isDisposed()) {
            return;
        }
        applyingShading = true;
        try {
            shadingCombo.select(shadingValue.ordinal());
        } finally {
            applyingShading = false;
        }
    }

    /**
     * Lets the panel flip between a perspective and a parallel view.
     *
     * <p>The projection belongs to the 3D view rather than to the scene, and the switch has to be sized
     * from the view that is currently drawn, so the panel asks for the flip instead of handing over a
     * projection of its own. {@link VoyagerView} wires this up.</p>
     */
    public void setProjectionToggle(Runnable toggle) {
        this.projectionToggle = toggle;
    }

    /**
     * Shows which projection the view is using, without acting on anything.
     *
     * <p>For a host that chooses the projection itself — a saved preference, or a restored view — so the
     * combo reads the truth the moment the settings panel is opened.</p>
     */
    public void setProjectionSelected(Projection projection) {
        projectionValue = projection;
        syncProjection();
    }

    /** The projection the panel is showing, or {@code null} when nobody has said. */
    public Projection projectionSelected() {
        return projectionValue;
    }

    /** Lets the panel change the field of view. */
    public void setFieldOfViewSink(DoubleConsumer sink) {
        this.fieldOfViewSink = sink;
    }

    /** Tells the panel where to ask for the field of view currently in force. */
    public void setFieldOfViewRead(DoubleSupplier read) {
        this.fieldOfViewRead = read;
        syncFieldOfView();
    }

    /** The angle the panel is showing, in degrees. */
    public float fieldOfViewDegrees() {
        return fieldOfViewValue;
    }

    /** Tells the panel where to ask for the projection currently in force. */
    public void setProjectionRead(Supplier<Projection> read) {
        this.projectionRead = read;
        syncProjection();
    }

    /** Puts the projection combo in step with the projection the view is using. */
    private void syncProjection() {
        if (projectionCombo == null || projectionCombo.isDisposed()) {
            return;
        }
        if (projectionRead != null) {
            Projection read = projectionRead.get();
            if (read != null) {
                projectionValue = read;
            }
        }
        applyingProjection = true;
        try {
            projectionCombo.select(projectionValue instanceof Projection.Orthographic ? 1 : 0);
        } finally {
            applyingProjection = false;
        }
        syncFieldOfView();
    }

    /** Puts the track and the field in step with the angle the view is using. */
    private void syncFieldOfView() {
        if (fieldOfViewSlider == null || fieldOfViewSlider.isDisposed()) {
            return;
        }
        if (fieldOfViewRead != null) {
            float read = (float) fieldOfViewRead.getAsDouble();
            if (Float.isFinite(read)) {
                fieldOfViewValue = Math.min(Math.max(read, MINIMUM_FIELD_OF_VIEW), MAXIMUM_FIELD_OF_VIEW);
            }
        }
        applyingFieldOfView = true;
        try {
            fieldOfViewSlider.setSelection((int) Math.round(fieldOfViewValue));
            fieldOfViewField.setText(Integer.toString(Math.round(fieldOfViewValue)));
        } finally {
            applyingFieldOfView = false;
        }
    }

    /** Sends an angle to the view, ignoring one the view would refuse. */
    private void applyFieldOfView(float degrees) {
        if (!Float.isFinite(degrees)) {
            return;
        }
        float clamped = Math.min(Math.max(degrees, MINIMUM_FIELD_OF_VIEW), MAXIMUM_FIELD_OF_VIEW);
        fieldOfViewValue = clamped;
        if (fieldOfViewSink != null) {
            fieldOfViewSink.accept(clamped);
        }
    }

    /** Reads the typed angle and applies it, putting the field back as it was for anything unparseable. */
    private void applyTypedFieldOfView() {
        float degrees = parseDegrees(fieldOfViewField.getText());
        if (Float.isNaN(degrees)) {
            syncFieldOfView();
            return;
        }
        applyFieldOfView(degrees);
        syncFieldOfView();
    }

    /**
     * The number in {@code text} as an angle in degrees, or NaN when it is not a number.
     *
     * <p>A degree sign and a decimal comma are both accepted, as they are for the spread's percent
     * field: this application runs in locales where a comma is the decimal mark, and the label next to
     * the field says "Degrees" so a person may well repeat the sign in the box.</p>
     */
    private static float parseDegrees(String text) {
        String trimmed = text.trim();
        if (!trimmed.isEmpty() && trimmed.charAt(trimmed.length() - 1) == '°') {
            trimmed = trimmed.substring(0, trimmed.length() - 1).trim();
        }
        if (trimmed.isEmpty()) {
            return Float.NaN;
        }
        try {
            float degrees = Float.parseFloat(trimmed.replace(',', '.'));
            return Float.isFinite(degrees) ? degrees : Float.NaN;
        } catch (NumberFormatException notANumber) {
            return Float.NaN;
        }
    }

    // ---------------------------------------------------------------- keeping in step

    private void refresh() {
        if (isDisposed()) {
            return;
        }
        // A flip from the 3D view's keyboard, or a host calling setUpAxis itself, has to show here too.
        selectUpAxis();
        selectFileUnit();
        selectSampleCount();
        selectMode();
        syncProjection();
        syncSpread();
        syncColour();
    }

    /**
     * Marks the button for the mode the scene is in.
     *
     * <p>The scene is the one that knows, so a host calling {@link RenderScene#setInteractionMode} —
     * or a shortcut key added later — moves the highlight here rather than leaving the two out of step.
     * {@link Button#setSelection} does not notify listeners, so this cannot bounce back into the scene.</p>
     *
     * <p>The buttons are toggles rather than a radio group, so nothing stops two of them being on at
     * once; this is what makes that impossible, and it is also the only place the highlight is painted.
     * A push button's face comes from the widget theme and cannot be tinted, so the "this one is on"
     * colour is painted into the picture — see {@link ViewerIcons#activeImage}.</p>
     */
    private void selectMode() {
        RenderScene.InteractionMode current = scene.interactionMode();
        RenderScene.InteractionMode[] modes = RenderScene.InteractionMode.values();
        for (int i = 0; i < modeButtons.length; i++) {
            boolean active = modes[i] == current;
            modeButtons[i].setSelection(active);
            modeButtons[i].setImage(active
                    ? icons.activeImage(modeGlyphs[i], modes[i].label(),
                            modeButtonSize.width(), modeButtonSize.height())
                    : icons.image(modeGlyphs[i], modes[i].label(),
                            modeButtonSize.width(), modeButtonSize.height()));
        }
        if (marqueeButton == null || modeButtonSize == null) {
            return;
        }
        // The band is not a scene mode, so the scene cannot say whether it is on; the panel remembers
        // what the widget last answered. It is lit the same way the modes are, because a row of four
        // controls where one uses a different "on" colour is worse than no colour at all.
        applyingMarquee = true;
        marqueeButton.setSelection(marqueeSelected);
        applyingMarquee = false;
        marqueeButton.setImage(marqueeSelected
                ? icons.activeImage(Glyph.MARQUEE, MARQUEE_LABEL, modeButtonSize.width(), modeButtonSize.height())
                : icons.image(Glyph.MARQUEE, MARQUEE_LABEL, modeButtonSize.width(), modeButtonSize.height()));
    }

    private void onDispose(Event event) {
        scene.removeListener(changeListener);
        getDisplay().removeListener(SWT.MouseDown, outsideClick);
        // The panel is a window of its own rather than a child of this composite, so it is not swept
        // away with it and would be left on screen over whatever replaced the view.
        if (settingsPopup != null && !settingsPopup.isDisposed()) {
            settingsPopup.dispose();
        }
        if (materialPopup != null && !materialPopup.isDisposed()) {
            materialPopup.dispose();
        }
        if (spreadPopup != null && !spreadPopup.isDisposed()) {
            spreadPopup.dispose();
        }
        icons.dispose();
        if (colourPicture != null && !colourPicture.isDisposed()) {
            colourPicture.dispose();
            colourPicture = null;
        }
    }

    // ---------------------------------------------------------------- Knöpfe

    /**
     * A push button: the glyph with {@code name} painted under it.
     *
     * <p>The word is painted into the picture rather than set as the button's text because SWT draws
     * text beside an image and never below it. It is kept rather than traded for the picture alone:
     * a picture of a camera could be a screenshot, and the tooltip only appears once the mouse is
     * already over the button. What shrinks is the wording, not the meaning — "Reset camera" becomes
     * "Camera" because the camera glyph has already said the rest.</p>
     */
    private Button push(Glyph glyph, String hilfe, String name) {
        Button button = new Button(this, SWT.PUSH);
        button.setImage(icons.image(glyph, name));
        button.setToolTipText(hilfe);
        named(button, name);
        captioned.add(new CaptionedButton(button, glyph, name));
        return button;
    }

    /**
     * A yes/no control drawn exactly like the buttons around it: the glyph, the word under it, and a
     * tick in the corner of the face while the answer is yes.
     *
     * <p>A {@code SWT.CHECK} box was the obvious widget and is what this panel used to use. It was
     * replaced because it draws a small square with the word beside it: it is neither the same shape as
     * its neighbours nor the same height, so a row of them reads as a row of buttons with a few
     * unrelated marks dropped in. The word is also the longest thing in the group — "Whole assembly" —
     * which drags the whole row wider than it needs to be.</p>
     *
     * <p>What is kept is the meaning: {@link Button#getSelection()} still answers the question, so a
     * host driving these through the 3D widget sees no difference.</p>
     */
    private Button toggle(Glyph glyph, String hilfe, String name) {
        Button button = new Button(this, SWT.TOGGLE);
        button.setToolTipText(hilfe);
        named(button, name);
        Tick tick = new Tick(button, glyph, name);
        ticks.add(tick);
        captioned.add(new CaptionedButton(button, glyph, name));
        button.addListener(SWT.Selection, event -> paintTick(tick));
        return button;
    }

    /**
     * Repaints every yes/no control with the face that matches its answer.
     *
     * <p>SWT only draws a toggle's "pressed" state as a slightly darker grey, which next to the lit
     * mode buttons would be impossible to read. The face and the tick are therefore painted into the
     * picture — see {@link ViewerIcons#onImage}.</p>
     */
    private void syncTicks() {
        for (Tick tick : ticks) {
            if (tick.width != 0) {
                paintTick(tick);
            }
        }
    }

    /**
     * Makes the captioned buttons of each group the same size as each other.
     *
     * <p>A push button's face is only ever as big as the picture it is handed, and the pictures differ
     * as wide as their captions do — "Flip" against "Whole assembly". So the panel measures what each
     * button in a group would want, and hands all of them a picture of that group's largest size, glyph
     * and word centred in the extra room. Buttons that sit side by side at different widths read as a
     * pile; buttons of one width with a rule between the clusters read as a row of controls.</p>
     *
     * <p>The size is settled per group rather than for the whole panel on purpose. One width everywhere
     * would make every button as wide as the widest caption on the panel, and the panel would then need
     * a row more than it does.</p>
     *
     * <p>A group is however never allowed to come out narrower than the middle of the panel. A group of
     * one short word — the grid tick, captioned "Grid" — otherwise sits beside rows of long words and
     * reads as a different kind of control, which is what the row matching was meant to stop.</p>
     */
    private void equaliseButtons() {
        closeGroup();
        int height = icons.buttonHeight();
        int[] widthOfGroup = new int[captionedGroups.size()];
        for (int group = 0; group < widthOfGroup.length; group++) {
            int wanted = 0;
            for (CaptionedButton entry : captionedGroups.get(group)) {
                wanted = Math.max(wanted, icons.buttonWidth(entry.name));
            }
            widthOfGroup[group] = wanted;
        }
        // The floor is the middle *button* rather than the middle group: a group of four and a group of
        // one would otherwise count the same, and the lone narrow group would sit a pixel short of the
        // row of wide buttons beside it. So each group's width is entered once per button it holds.
        int[] weighted = new int[captionedGroups.stream().mapToInt(List::size).sum()];
        int at = 0;
        for (int group = 0; group < widthOfGroup.length; group++) {
            for (CaptionedButton entry : captionedGroups.get(group)) {
                weighted[at++] = widthOfGroup[group];
            }
        }
        int floor = medianWidth(weighted);
        for (int group = 0; group < captionedGroups.size(); group++) {
            List<CaptionedButton> buttons = captionedGroups.get(group);
            int width = Math.max(widthOfGroup[group], floor);
            for (CaptionedButton entry : buttons) {
                Tick tick = tickFor(entry.button);
                if (tick == null) {
                    entry.button.setImage(icons.image(entry.glyph, entry.name, width, height));
                } else {
                    tick.width = width;
                    tick.height = height;
                    paintTick(tick);
                }
            }
            if (group == modeGroup) {
                modeButtonSize = new GroupedFlowLayout.Fixed(width, height);
            }
            if (group == colourGroup) {
                colourButtonSize = new GroupedFlowLayout.Fixed(width, height);
            }
        }
    }

    /**
     * The middle of {@code widths}, which is what a group is allowed to be pulled up to.
     *
     * <p>The median rather than the mean or the maximum: it always names a width some group already has,
     * so the panel gains the few pixels a narrow group needs and never grows past the width it already
     * had to lay out.</p>
     */
    private static int medianWidth(int[] widths) {
        if (widths.length == 0) {
            return 0;
        }
        int[] sorted = widths.clone();
        Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    /** The yes/no control behind {@code button}, or {@code null} if it is an ordinary push button. */
    private Tick tickFor(Button button) {
        for (Tick tick : ticks) {
            if (tick.button == button) {
                return tick;
            }
        }
        return null;
    }

    /** Hands a yes/no control the face that matches its answer. */
    private void paintTick(Tick tick) {
        tick.button.setImage(tick.button.getSelection()
                ? icons.onImage(tick.glyph, tick.name, tick.width, tick.height)
                : icons.image(tick.glyph, tick.name, tick.width, tick.height));
    }

    /**
     * Ends the group being built, so the buttons gathered so far are sized among themselves and not
     * against the buttons that come after the rule.
     */
    private void closeGroup() {
        if (!captioned.isEmpty()) {
            captionedGroups.add(List.copyOf(captioned));
            captioned = new ArrayList<>();
        }
    }

    /**
     * Gives a picture-only control a name a screen reader can speak.
     *
     * <p>A button with no text has nothing for accessibility to read, so the "+X" that the
     * arrow used to spell out would simply be gone. SWT answers that question through a
     * listener rather than a setter.</p>
     */
    private static void named(Button button, String name) {
        button.setData(NAME_KEY, name);
        button.getAccessible().addAccessibleListener(AccessibleListener.getNameAdapter(event -> {
            if (event.result == null || event.result.isEmpty()) {
                event.result = name;
            }
        }));
    }

    /** The key a control's spoken name is filed under, see {@link #named(Button, String)}. */
    private static final String NAME_KEY = "voyager.name";

    /**
     * The name {@code control} was given, or the empty string.
     *
     * <p>The words on this panel are painted into the pictures, so {@link Button#getText()} is empty
     * and cannot say which control is which — neither to a screen reader nor to a test. The name is
     * filed on the control instead, and this is how anything outside the panel asks for it.</p>
     */
    static String nameOf(Control control) {
        Object name = control.getData(NAME_KEY);
        return name == null ? "" : name.toString();
    }

    /**
     * A vertical rule between the groups of controls, so the eye sorts them before the
     * brain has read a word. It asks for the height of a row of buttons; the layout then
     * stretches it to the row it actually lands on.
     */
    private void separator() {
        closeGroup();
        Label rule = new Label(this, SWT.SEPARATOR);
        rule.setLayoutData(new GroupedFlowLayout.Fixed(SWT.DEFAULT, icons.captionedHeight() + 10));
    }

    /**
     * Names the group that follows the rule just drawn, in small quiet letters written in the band above
     * the buttons rather than in the row itself.
     *
     * <p>The rule alone already separates the clusters, but it says what is apart without saying what is
     * together: a column of brackets could be "View" or "Camera" or "Show". A title answers that once, and
     * because it is drawn over the group rather than beside it, it costs the toolbar no width at all —
     * which is what leaves room for the buttons in the first place.</p>
     *
     * <p>It is a plain {@link Label} with no text a screen reader is asked to repeat: the buttons it names
     * each speak for themselves, and a group heading would be read out before every one of them.</p>
     */
    private void title(String text) {
        Label heading = new Label(this, SWT.NONE);
        heading.setText(text);
        heading.setFont(icons.titleFont());
        heading.setForeground(getDisplay().getSystemColor(SWT.COLOR_DARK_GRAY));
        heading.setLayoutData(new GroupedFlowLayout.Head(icons.titleHeight()));
    }
}
