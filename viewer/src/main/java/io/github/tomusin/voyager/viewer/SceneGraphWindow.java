package io.github.tomusin.voyager.viewer;

import java.awt.BorderLayout;
import java.awt.Dimension;
import java.awt.event.MouseEvent;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Consumer;

import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JFileChooser;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTree;
import javax.swing.SpinnerModel;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingConstants;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;
import javax.swing.tree.DefaultMutableTreeNode;
import javax.swing.tree.DefaultTreeCellRenderer;

import io.github.tomusin.voyager.core.Attributes;
import io.github.tomusin.voyager.core.JtSceneWriter;
import io.github.tomusin.voyager.core.JtWriter;
import io.github.tomusin.voyager.core.export.GltfExporter;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.hub.RenderSceneNode;
import io.github.tomusin.voyager.core.hub.SceneSession;

/** Swing control surface for inspecting and controlling the retained render scene. */
final class SceneGraphWindow {
    private volatile JFrame frame;
    private Consumer<RenderScene.Change> sceneListener;

    private SceneGraphWindow() {
    }

    static SceneGraphWindow show(RenderScene scene, Runnable resetCamera, Consumer<Boolean> setCoordinateColors,
            Consumer<Boolean> setFaces, Consumer<Boolean> setEdges, Consumer<Boolean> setVertices) {
        SceneGraphWindow window = new SceneGraphWindow();
        SwingUtilities.invokeLater(() -> window.createAndShow(scene, resetCamera, setCoordinateColors, setFaces, setEdges,
                setVertices));
        return window;
    }

    void close() {
        SwingUtilities.invokeLater(() -> {
            if (frame != null) frame.dispose();
        });
    }

    private void createAndShow(RenderScene scene, Runnable resetCamera, Consumer<Boolean> setCoordinateColors,
            Consumer<Boolean> setFaces, Consumer<Boolean> setEdges, Consumer<Boolean> setVertices) {
        frame = new JFrame("JT Scene Graph");
        frame.setDefaultCloseOperation(JFrame.DISPOSE_ON_CLOSE);

        DefaultMutableTreeNode root = new DefaultMutableTreeNode("JT Scene");
        for (RenderSceneNode sceneRoot : scene.roots()) {
            root.add(createTreeNode(sceneRoot));
        }
        JTree tree = new JTree(root) {
            @Override
            public String getToolTipText(MouseEvent event) {
                var path = getPathForLocation(event.getX(), event.getY());
                if (path == null) return null;
                Object value = ((DefaultMutableTreeNode) path.getLastPathComponent()).getUserObject();
                return value instanceof RenderSceneNode node ? createTooltip(node) : null;
            }
        };
        ToolTipManager.sharedInstance().registerComponent(tree);
        tree.setRootVisible(false);
        tree.setCellRenderer(new SceneNodeRenderer());
        for (int row = 0; row < tree.getRowCount(); row++) tree.expandRow(row);
        JLabel selection = new JLabel("No node selected", SwingConstants.LEFT);
        JLabel status = new JLabel("No edits", SwingConstants.LEFT);
        tree.addTreeSelectionListener(event -> {
            Object value = ((DefaultMutableTreeNode) event.getPath().getLastPathComponent()).getUserObject();
            RenderSceneNode node = value instanceof RenderSceneNode sceneNode ? sceneNode : null;
            scene.select(node);
        });

        // Everything that changes the hub has to refresh the tree, the labels and the status line,
        // because the drawing is now driven by the same edits an export writes. The scene reports the
        // changes, so no button has to remember to refresh anything, and a change made elsewhere -
        // the viewer's keyboard shortcuts, say - lands here too.
        Runnable refresh = () -> {
            RenderSceneNode selected = scene.selectedNode();
            selection.setText(selected == null ? "No node selected" : selected.label());
            int edits = scene.editCount();
            status.setText(edits == 0 ? "No edits" : edits + (edits == 1 ? " edited node" : " edited nodes"));
            tree.repaint();
        };
        // A change can arrive from the viewer's window thread, so hop onto the Swing thread.
        sceneListener = change -> SwingUtilities.invokeLater(refresh);
        scene.addListener(sceneListener);
        frame.addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosed(WindowEvent event) {
                scene.removeListener(sceneListener);
            }
        });

        JButton visibility = new JButton("Toggle Visibility");
        visibility.addActionListener(event -> scene.toggleSelectedVisibility());
        JButton resetNode = new JButton("Reset Node");
        resetNode.addActionListener(event -> scene.resetSelected());
        JButton resetAll = new JButton("Reset All");
        resetAll.addActionListener(event -> scene.discardAllEdits());
        JButton save = new JButton("Save");
        save.addActionListener(event -> save(scene, status));

        SpinnerModel stepModel = new SpinnerNumberModel(1.0, 0.001, 10000.0, 0.5);
        JSpinner step = new JSpinner(stepModel);
        step.setToolTipText("How far a move button slides the selected node");
        step.setMaximumSize(new Dimension(70, 26));
        step.setMinimumSize(new Dimension(70, 26));
        JPanel move = new JPanel();
        move.add(new JLabel("Move"));
        move.add(step);
        addAxisButton(move, scene, stepModel, "-X", -1, 0, 0);
        addAxisButton(move, scene, stepModel, "+X", 1, 0, 0);
        addAxisButton(move, scene, stepModel, "-Y", 0, -1, 0);
        addAxisButton(move, scene, stepModel, "+Y", 0, 1, 0);
        addAxisButton(move, scene, stepModel, "-Z", 0, 0, -1);
        addAxisButton(move, scene, stepModel, "+Z", 0, 0, 1);

        JPanel controls = new JPanel();
        JButton reset = new JButton("Reset Camera");
        reset.addActionListener(event -> resetCamera.run());
        JCheckBox coordinateColors = new JCheckBox("Coordinates");
        coordinateColors.addActionListener(event -> setCoordinateColors.accept(coordinateColors.isSelected()));
        JCheckBox faces = new JCheckBox("Faces", true);
        faces.addActionListener(event -> setFaces.accept(faces.isSelected()));
        JCheckBox edges = new JCheckBox("Edges", true);
        edges.addActionListener(event -> setEdges.accept(edges.isSelected()));
        JCheckBox vertices = new JCheckBox("Vertices", true);
        vertices.addActionListener(event -> setVertices.accept(vertices.isSelected()));
        controls.add(reset);
        controls.add(coordinateColors);
        controls.add(faces);
        controls.add(edges);
        controls.add(vertices);
        controls.add(visibility);

        JPanel editRow = new JPanel();
        editRow.add(move);
        editRow.add(resetNode);
        editRow.add(resetAll);
        editRow.add(save);

        JPanel south = new JPanel();
        south.setLayout(new BoxLayout(south, BoxLayout.Y_AXIS));
        JPanel statusRow = new JPanel(new BorderLayout());
        statusRow.add(status, BorderLayout.WEST);
        statusRow.add(Box.createHorizontalGlue(), BorderLayout.CENTER);
        south.add(controls);
        south.add(editRow);
        south.add(statusRow);

        JPanel content = new JPanel(new BorderLayout(6, 6));
        content.setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));
        content.add(new JScrollPane(tree), BorderLayout.CENTER);
        content.add(selection, BorderLayout.NORTH);
        content.add(south, BorderLayout.SOUTH);
        frame.setContentPane(content);
        frame.setMinimumSize(new Dimension(420, 360));
        frame.setSize(560, 640);
        frame.setLocationByPlatform(true);
        frame.setVisible(true);
    }

    private static void addAxisButton(JPanel move, RenderScene scene, SpinnerModel stepModel,
            String text, int dx, int dy, int dz) {
        JButton button = new JButton(text);
        button.addActionListener(event -> {
            double amount = ((Number) stepModel.getValue()).doubleValue();
            scene.nudgeSelected((float) (dx * amount), (float) (dy * amount), (float) (dz * amount));
        });
        move.add(button);
    }

    /**
     * Writes the scene back out. The extension typed in the dialog decides the format: a {@code .jt}
     * name goes out as a JT, anything else as glTF.
     */
    private void save(RenderScene scene, JLabel status) {
        JFileChooser chooser = new JFileChooser();
        chooser.setDialogTitle("Save scene");
        SceneSession session = scene.sessions().get(0);
        Path suggested = suggestedTarget(session);
        if (suggested != null) {
            chooser.setSelectedFile(new File(suggested.toString()));
        }
        if (chooser.showSaveDialog(frame) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        Path target = chooser.getSelectedFile().toPath();
        try {
            writeScene(session, target);
            status.setText("Saved " + target.getFileName());
        } catch (IOException | RuntimeException exception) {
            status.setText("Save failed: " + exception.getMessage());
        }
    }

    /**
     * Writes the session to {@code target}, choosing the format from the extension: a {@code .jt} name
     * goes out as a JT, anything else as glTF. A scene read as a JT has source segments to rebuild
     * from; an imported one has none, so its file is authored from scratch.
     */
    static void writeScene(SceneSession session, Path target) throws IOException {
        if (!target.getFileName().toString().toLowerCase().endsWith(".jt")) {
            GltfExporter.export(session, target);
        } else if (session.snapshot().isJtBacked()) {
            JtWriter.writeHub(session, target);
        } else {
            JtSceneWriter.writeSnapshot(session, target);
        }
    }

    /**
     * Where a save would go by default: next to the source file with an {@code -edited} suffix, so a
     * save never overwrites the file that is open. A glTF import is offered as glTF, since that is
     * the format it arrived in.
     */
    private static Path suggestedTarget(SceneSession session) {
        Path source = session.snapshot().path();
        if (source == null) {
            return null;
        }
        String name = source.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String base = dot < 0 ? name : name.substring(0, dot);
        String extension = session.snapshot().isJtBacked() ? (dot < 0 ? ".jt" : name.substring(dot)) : ".glb";
        Path parent = source.toAbsolutePath().getParent();
        return parent == null ? Path.of(base + "-edited" + extension) : parent.resolve(base + "-edited" + extension);
    }

    private static DefaultMutableTreeNode createTreeNode(RenderSceneNode sceneNode) {
        DefaultMutableTreeNode treeNode = new DefaultMutableTreeNode(sceneNode);
        for (RenderSceneNode child : sceneNode.children()) {
            treeNode.add(createTreeNode(child));
        }
        return treeNode;
    }

    private static String createTooltip(RenderSceneNode node) {
        StringBuilder tooltip = new StringBuilder("<html><b>")
                .append(escapeHtml(node.label()))
                .append("</b><br>ID: ").append(node.objectId())
                .append("<br>Type: ").append(escapeHtml(node.nodeType()))
                .append("<br>Geometry: ").append(node.hasGeometry() ? "yes" : "no")
                .append("<br>Visible: ").append(node.visible() ? "yes" : "no");
        Attributes attributes = node.sourceNode().attributes();
        if (!attributes.isEmpty()) {
            tooltip.append("<br><br><b>Attributes</b>");
            for (Map.Entry<String, String> attribute : attributes.asMap().entrySet()) {
                tooltip.append("<br>").append(escapeHtml(attribute.getKey())).append(": ")
                        .append(escapeHtml(attribute.getValue()));
            }
        }
        return tooltip.append("</html>").toString();
    }

    private static String escapeHtml(String value) {
        if (value == null) return "&lt;null&gt;";
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private static final class SceneNodeRenderer extends DefaultTreeCellRenderer {
        @Override
        public java.awt.Component getTreeCellRendererComponent(JTree tree, Object value, boolean selected,
                boolean expanded, boolean leaf, int row, boolean hasFocus) {
            JLabel label = (JLabel) super.getTreeCellRendererComponent(tree, value, selected, expanded, leaf, row,
                    hasFocus);
            Object object = ((DefaultMutableTreeNode) value).getUserObject();
            if (object instanceof RenderSceneNode node) {
                label.setText((node.visible() ? "[visible] " : "[hidden] ") + node.label());
            }
            return label;
        }
    }
}