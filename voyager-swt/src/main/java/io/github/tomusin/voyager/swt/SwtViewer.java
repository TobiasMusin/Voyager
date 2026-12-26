package io.github.tomusin.voyager.swt;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionAdapter;
import org.eclipse.swt.events.SelectionEvent;
import org.eclipse.swt.layout.FillLayout;
import org.eclipse.swt.layout.GridData;
import org.eclipse.swt.layout.GridLayout;
import org.eclipse.swt.layout.RowLayout;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Display;
import org.eclipse.swt.widgets.FileDialog;
import org.eclipse.swt.widgets.Label;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.eclipse.swt.widgets.MessageBox;
import org.eclipse.swt.widgets.Shell;

import io.github.tomusin.voyager.core.GltfFile;
import io.github.tomusin.voyager.core.JtFile;
import io.github.tomusin.voyager.core.JtParseException;
import io.github.tomusin.voyager.core.JtReadOptions;
import io.github.tomusin.voyager.core.JtSnapshot;
import io.github.tomusin.voyager.core.PlmxmlFile;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.plmxml.MaterialLibrary;
import io.github.tomusin.voyager.core.hub.SceneFiles;
import io.github.tomusin.voyager.core.hub.SceneSession;

/**
 * Voyager as its own SWT application: a shell with {@link VoyagerView} filling it and a menu that
 * opens and saves files.
 *
 * <p>This is not a second viewer. It is the same widgets an RCP host would embed, wrapped in the
 * smallest possible application so the SWT route can be started, tried and screenshot without writing
 * a host first. Everything a real host owns — the workbench, the editor part, the save commands — is
 * faked here by one shell and two menu items.</p>
 *
 * <p>One file is open at a time, because {@link RenderScene} is built once from its sessions and the
 * CLI already covers whole directories. Opening another file replaces the scene.</p>
 *
 * <p>Run it with the jar from {@code mvn package -Prelease-swt-jar}, which carries the SWT fragment
 * and the natives. Running it from Maven instead needs the fragment on the classpath, since the
 * fragment is {@code provided} for an embedding host. It needs the same flags as the GLFW viewer,
 * {@code --enable-native-access=ALL-UNNAMED}, and an OpenGL 3.3 core context, so it is Windows-only
 * for now.</p>
 */
public final class SwtViewer {

    private static final String[] FILTER_EXTENSIONS = {"*.jt", "*.glb", "*.gltf", "*.*"};
    private static final String[] FILTER_NAMES = {"JT file", "Binary glTF", "glTF", "All files"};

    private final Display display;
    private final Shell shell;
    private final Composite content;
    private final Label status;

    private final List<JtSnapshot> open = new ArrayList<>();
    private final List<MenuItem> upAxisItems = new ArrayList<>();
    private VoyagerView view;

    public static void main(String[] args) {
        List<Path> files = new ArrayList<>();
        for (String arg : args) {
            if (arg.equals("--help") || arg.equals("-h")) {
                System.out.println("usage: voyager-swt [file.jt | file.glb ...]");
                return;
            }
            files.add(Path.of(arg));
        }
        SwtViewer app = new SwtViewer();
        for (Path file : files) {
            if (app.open(file) != null) {
                break; // the first file that loads wins; the rest were probably a whole directory
            }
        }
        app.run();
    }

    public SwtViewer() {
        display = new Display();
        shell = new Shell(display);
        shell.setText("Voyager (SWT)");
        shell.setSize(1400, 900);
        shell.setLayout(new FillLayout());

        // The view gets everything but a strip at the bottom. A FillLayout would split the shell
        // in half and leave the status line owning the right-hand side of the window.
        Composite body = new Composite(shell, SWT.NONE);
        GridLayout column = new GridLayout(1, false);
        column.marginWidth = 0;
        column.marginHeight = 0;
        column.verticalSpacing = 0;
        body.setLayout(column);

        content = new Composite(body, SWT.NONE);
        content.setLayout(new FillLayout());
        GridData viewSpace = new GridData(SWT.FILL, SWT.FILL, true, true);
        content.setLayoutData(viewSpace);

        Composite south = new Composite(body, SWT.NONE);
        RowLayout row = new RowLayout();
        row.marginWidth = 0;
        row.marginTop = 2;
        row.marginBottom = 2;
        row.spacing = 0;
        south.setLayout(row);
        south.setLayoutData(new GridData(SWT.FILL, SWT.BOTTOM, false, false));
        status = new Label(south, SWT.NONE);
        status.setText("Open a .jt or .glb file.");

        // The menu is the whole "host" of this application: it is what an RCP host would supply.
        Menu bar = new Menu(shell, SWT.BAR);
        Menu file = new Menu(shell, SWT.DROP_DOWN);
        MenuItem fileCascade = new MenuItem(bar, SWT.CASCADE);
        fileCascade.setText("&File");
        fileCascade.setMenu(file);
        menuItem(file, "&Open...", SWT.MOD1 + 'O', event -> chooseAndOpen());
        menuItem(file, "&Save...", SWT.MOD1 + 'S', event -> save());
        new MenuItem(file, SWT.SEPARATOR);
        menuItem(file, "E&xit", 0, event -> shell.close());
        Menu viewMenu = new Menu(shell, SWT.DROP_DOWN);
        MenuItem viewCascade = new MenuItem(bar, SWT.CASCADE);
        viewCascade.setText("&View");
        viewCascade.setMenu(viewMenu);
        menuItem(viewMenu, "Fit &all", 0, event -> {
            if (view != null) {
                view.viewer().fitAll();
            }
        });
        menuItem(viewMenu, "&Reset camera", 0, event -> {
            if (view != null) {
                view.viewer().resetView();
            }
        });
        Menu upAxisMenu = new Menu(shell, SWT.DROP_DOWN);
        MenuItem upAxisCascade = new MenuItem(viewMenu, SWT.CASCADE);
        upAxisCascade.setText("&Up axis");
        upAxisCascade.setMenu(upAxisMenu);
        for (RenderScene.UpAxis axis : RenderScene.UpAxis.values()) {
            MenuItem item = new MenuItem(upAxisMenu, SWT.RADIO);
            item.setText(axis.label());
            item.setData(axis);
            item.addListener(SWT.Selection, event -> {
                if (view != null && item.getSelection()) {
                    view.scene().setUpAxis(axis);
                    view.viewer().fitAll();
                }
            });
            upAxisItems.add(item);
        }
        new MenuItem(viewMenu, SWT.SEPARATOR);
        menuItem(viewMenu, "&Flip upside down", 0, event -> {
            if (view != null) {
                view.scene().flipUpsideDown();
                view.viewer().fitAll();
                syncUpAxisMenu();
            }
        });
        MenuItem gridItem = new MenuItem(viewMenu, SWT.CHECK);
        gridItem.setText("&Ground grid");
        gridItem.addListener(SWT.Selection, event -> {
            if (view != null) {
                view.viewer().setGroundGrid(gridItem.getSelection());
                view.controls().setGroundGridSelected(gridItem.getSelection());
            }
        });
        // The key in the 3D widget switches the grid too, so the tick is read from the widget each time
        // the menu opens rather than remembered here.
        viewMenu.addListener(SWT.Show, event -> gridItem.setSelection(
                view != null && view.viewer().groundGrid()));
        Menu help = new Menu(shell, SWT.DROP_DOWN);
        MenuItem helpCascade = new MenuItem(bar, SWT.CASCADE);
        helpCascade.setText("&Help");
        helpCascade.setMenu(help);
        menuItem(help, "&Keys", 0, event -> showKeys());
        shell.setMenuBar(bar);
    }

    /** Shows the window and returns when it closes. */
    public void run() {
        shell.open();
        while (!shell.isDisposed()) {
            if (!display.readAndDispatch()) {
                display.sleep();
            }
        }
        closeAll();
    }

    // ---------------------------------------------------------------- the menus

    private void chooseAndOpen() {
        FileDialog dialog = new FileDialog(shell, SWT.OPEN);
        dialog.setText("Open");
        dialog.setFilterExtensions(FILTER_EXTENSIONS);
        dialog.setFilterNames(FILTER_NAMES);
        String chosen = dialog.open();
        if (chosen != null) {
            open(Path.of(chosen));
        }
    }

    private void save() {
        if (view == null) {
            report("Nothing is open.");
            return;
        }
        SceneSession session = view.scene().sessions().get(0);
        Path suggested = SceneFiles.suggestedTarget(session);
        FileDialog dialog = new FileDialog(shell, SWT.SAVE);
        dialog.setText("Save");
        dialog.setFilterExtensions(FILTER_EXTENSIONS);
        dialog.setFilterNames(FILTER_NAMES);
        if (suggested != null) {
            dialog.setFilterPath(suggested.toAbsolutePath().getParent().toString());
            dialog.setFileName(suggested.getFileName().toString());
        }
        String chosen = dialog.open();
        if (chosen == null) {
            return;
        }
        try {
            Path target = Path.of(chosen);
            SceneFiles.write(session, target);
            status.setText("Wrote " + target);
        } catch (IOException | JtParseException failure) {
            report("Could not write " + chosen + ": " + failure.getMessage());
        }
    }

    private void showKeys() {
        MessageBox box = new MessageBox(shell, SWT.OK);
        box.setText("Keys");
        box.setMessage("""
                drag           orbit
                middle drag    slide the picture sideways
                alt drag       move the selected elements with the cursor
                alt+shift drag move them towards or away from you
                wheel          zoom
                click          select the node under the cursor
                ctrl click     add or remove a node, to pick several at once
                F / Shift+E / V  filled faces, triangle edges, vertices
                E              spread selected branches; move left/right, X/Y/Z to constrain
                               click or Enter to accept, right click or Escape to cancel
                C              colour by coordinates
                G              the grid on the floor under the part, on or off
                R              reset the camera
                A              fit the scene to the window
                T              fit the selection to the window
                X              spread the selection apart, or put it back
                U              flip the model upside down
                space          toggle the selected node
                up/down        select the next node""");
        box.open();
    }

    // ---------------------------------------------------------------- the scene

    /**
     * Opens {@code file}, replacing whatever is showing.
     *
     * @return null when the file is showing, otherwise the reason it is not
     */
    public String open(Path file) {
        closeAll();
        try {
            JtSnapshot snapshot = GltfFile.isGltf(file.toString())
                    ? GltfFile.open(file)
                    : PlmxmlFile.isPlmxml(file.toString())
                            ? PlmxmlFile.open(file)
                            : JtFile.open(file, JtReadOptions.defaults());
            open.add(snapshot);
            RenderScene scene = RenderScene.fromSession(SceneSession.of(snapshot));
            if (view != null) {
                view.dispose();
            }
            view = new VoyagerView(content, SWT.NONE, scene);
            content.layout(true, true);
            view.controls().setMaterialLibrary(readMaterialLibrary(file));
            syncUpAxisMenu();
            shell.setText("Voyager (SWT) - " + file.getFileName());
            status.setText(snapshot.nodes().size() + " nodes from " + file.getFileName());
            return null;
        } catch (IOException | JtParseException failure) {
            closeAll();
            String reason = failure.getMessage() == null ? failure.toString() : failure.getMessage();
            report("Could not open " + file + ": " + reason);
            return reason;
        }
    }

    /**
    * The materials to offer for this file, or null to fall back to the built-in presets.
    *
     * <p>Voyager has no idea where a host keeps its materials, so the location is the host's to say:
     * {@code VOYAGER_MATERIAL_LIBRARY} names a file or a folder, and failing that the folder holding the
     * opened file is tried, which covers a workspace that ships its materials beside the structure file.
     * Nothing found is not an error: a bare JT file has no library, and the toolbar then offers the
     * presets rather than nothing.</p>
    */
    private MaterialLibrary readMaterialLibrary(Path file) {
       List<Path> candidates = new ArrayList<>();
       String fromEnvironment = System.getenv("VOYAGER_MATERIAL_LIBRARY");
       if (fromEnvironment != null && !fromEnvironment.isBlank()) {
           candidates.add(Path.of(fromEnvironment));
       }
       Path parent = file.toAbsolutePath().getParent();
       if (parent != null) {
           candidates.add(parent);
       }
       for (Path candidate : candidates) {
           try {
               MaterialLibrary library = java.nio.file.Files.isDirectory(candidate)
                       ? MaterialLibrary.openDirectory(candidate)
                       : java.nio.file.Files.isRegularFile(candidate)
                               ? MaterialLibrary.open(candidate)
                               : null;
               if (library != null && !library.entries().isEmpty()) {
                   return library;
               }
           } catch (IOException | RuntimeException failure) {
               // A library the viewer cannot read is a library the viewer does not have. Shouting about
               // it would only alarm someone whose file legitimately ships none.
           }
       }
       return null;
    }

    /**
     * Marks the menu item that matches the open scene. A new file starts with no orientation, and a
     * flip from the 3D view's keyboard changes the scene without asking the menu.
     */
    private void syncUpAxisMenu() {
        RenderScene.UpAxis axis = view == null ? null : view.scene().upAxis();
        for (MenuItem item : upAxisItems) {
            item.setSelection(item.getData() == axis);
        }
    }

    private void closeAll() {
        for (JtSnapshot snapshot : open) {
            snapshot.close();
        }
        open.clear();
    }

    private void report(String message) {
        status.setText(message);
        MessageBox box = new MessageBox(shell, SWT.ICON_ERROR | SWT.OK);
        box.setText("Voyager");
        box.setMessage(message);
        box.open();
    }

    private static MenuItem menuItem(Menu parent, String text, int accelerator,
            java.util.function.Consumer<SelectionEvent> action) {
        MenuItem item = new MenuItem(parent, SWT.PUSH);
        item.setText(text);
        if (accelerator != 0) {
            item.setAccelerator(accelerator);
        }
        item.addSelectionListener(new SelectionAdapter() {
            @Override
            public void widgetSelected(SelectionEvent event) {
                action.accept(event);
            }
        });
        return item;
    }
}
