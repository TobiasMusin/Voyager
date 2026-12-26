# voyager

voyager is a work-in-progress jt reader for jt version 10 and related files.

it can parse the scene graph, link some geometry to tree nodes, reconstruct selected topology, and export triangle meshes to gltf 2.0.

this project was mainly built as a learning and experimentation exercise, so it is not intended to be treated as production software.

this repository is being published as an honest snapshot of the current state. it is not a complete jt implementation.

## what works

- reads jt files and builds an internal scene graph
- parses node types, attributes, and some metadata-related structures
- links available shape lod geometry to tree nodes through late-loaded shape references
- reconstructs indexed triangle topology for supported topologically compressed ShapeLOD data
- carries authored vertex normals through to the export, un-welding the mesh on its vertex and
  normal corners, and rescales them to unit length as glTF 2.0 requires (`--normals raw` keeps
  the stored magnitude)
- exports indexed triangle meshes to a `.glb` or `.gltf` file
- writes the binary gltf container by default, streaming the vertex data into a `BIN` chunk, so
  no separate `.bin` file is needed and the payload is never held in memory
- reads a `.glb` or `.gltf` file back into a format-neutral scene graph (`--import`, the
  `GltfImporter` in `io.github.tomusin.voyager.core.scene`); the payload stays off heap and is
  addressed through the document's own accessor, buffer view and buffer indirection, so a 250 MB
  file imports at the same memory ceiling as a small one
- provides a simple opengl viewer with a retained JT scene graph, per-node visibility, filled faces, triangle edges, and vertices for decoded meshes
- supports parsing one file, multiple files, or a directory of `.jt` files
- supports `parse`, `render`, `export`, and `import` modes
- embeds the 3d view and the scene graph as two SWT widgets, or as one split-pane widget, in any SWT or RCP application (see [embedding the viewer](#embedding-the-viewer))

## what does not work yet

- topology decoding is currently verified on selected JT 10.x fixtures and needs broader format coverage
- uvs and material-aware mesh export are not implemented
- the gltf reader models geometry, nodes and materials but not skins, animations, cameras or
  textures, and there is no way to write a jt file from an imported scene graph yet
- the exported gltf does not preserve the jt node tree hierarchy
- metadata nodes and the node tree are parsed internally, but they are not exported to gltf
- the viewer is experimental and may render incorrectly or incompletely
- some parts of the jt format still depend on interpretation and best-effort assumptions because the official specification is incomplete or inconsistent in places
- there are version-specific workarounds in the reader, especially around segment offsets and jt writer quirks

## requirements

- jdk 25
- apache maven 3.9 or newer
- parsing and export work on any platform with jdk 25 and maven; the lwjgl viewer downloads matching windows, linux, or macos x64 and arm64 natives automatically
- embedding the viewer in an application needs `org.eclipse.swt` 3.125 or newer from the host, and the embedded renderer is windows-only for now (see [embedding the viewer](#embedding-the-viewer))
- for native image builds: a GraalVM for JDK 24 and a platform-native toolchain are required. the `native` profile compiles to release 24, so the plain jdk 25 toolchain is not used there

## build

make sure `java` and `mvn` are available on your path.

```cmd
java -version
mvn -version
```

if you need to point the build to a specific jdk, set `JAVA_HOME` first:

```cmd
set "JAVA_HOME=C:\path\to\jdk-25"
set "PATH=%JAVA_HOME%\bin;%PATH%"
```

On PowerShell:

```powershell
$env:JAVA_HOME = 'C:\path\to\jdk-25'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
```

run the tests:

```cmd
mvn clean test
```

the tests that need jt files run against the fixtures committed in `core/src/main/resources`. to also check a larger corpus, point the property at a directory of `.jt` files:

```cmd
mvn clean test -Dvoyager.fixtures=C:\path\to\jt-folder
```

build the project:

```cmd
mvn clean package
```

that produces the module jars only, which are not runnable on their own. to build the single self-contained jar with the dependencies and the windows and linux lwjgl natives inside, use the `release-jar` profile. it writes `target\Voyager-<version>-all.jar`:

```cmd
mvn clean package -Prelease-jar
```

the `voyager-swt` jar is platform-neutral, but the SWT artifact on maven central is not, so the build picks a platform fragment from a profile: `swt-win32-x86_64` (the default), `swt-gtk-linux-x86_64`, or `swt-gtk-linux-aarch64`. the fragment is `provided`, so it never ends up in any jar, and an rcp application that supplies its own swt can ignore all three.

to run the swt widgets as their own application, build the `release-swt-jar` profile instead. it makes a second self-contained jar, `target\Voyager-<version>-swt-all.jar`, that carries the swt platform fragment and the lwjgl natives of the profiled platform:

```cmd
mvn clean package -Prelease-swt-jar
```

## releases

Each platform release contains a converter archive with one native executable for `parse` and `export`, plus a viewer archive that includes the LWJGL native libraries required by `render`. The release JAR embeds the Windows and Linux LWJGL libraries and can render on either platform with JDK 25.

The release also carries `voyager-<version>-swt.jar`, the standalone SWT viewer built by `release-swt-jar`. It ships the SWT fragment of the platform that built it, so the Windows asset only runs on Windows.

Run the release JAR directly:

```cmd
java --enable-native-access=ALL-UNNAMED -jar voyager-X.Y.Z.jar --render C:\path\to\file.jt
```

a jar built locally with `-Prelease-jar` is named `Voyager-<version>-all.jar` and sits in the repository root `target` folder:

```cmd
java --enable-native-access=ALL-UNNAMED -jar target\Voyager-0.0.1-all.jar --render C:\path\to\file.jt
```

## run

the examples below run the self-contained jar built by `mvn clean package -Prelease-jar`. the module jars from a plain `mvn clean package` are not runnable on their own.

parse a file:

```cmd
java --enable-native-access=ALL-UNNAMED -jar target\Voyager-0.0.1-all.jar --parse C:\path\to\file.jt
```

render a file:

```cmd
java --enable-native-access=ALL-UNNAMED -jar target\Voyager-0.0.1-all.jar --render C:\path\to\file.jt
```

On Linux or macOS, use POSIX paths in the same command.

The viewer starts with a grey Blinn-Phong material and directional light. Rendered shapes retain their JT node identity, so selection and visibility apply to individual nodes rather than the full model.

The window has three parts: the **scene tree** on the left, the **render canvas** on the right, and the **controls** floated over the top-left of the canvas. Select a node in the expandable tree to highlight its geometry; use **Toggle visibility** to hide/show a node and its rendered descendants. Hover a node to inspect its parsed metadata and attributes for debugging. The controls fold into more rows as the window narrows, so nothing is ever cut off.

Viewer controls:

- Left drag: orbit the camera
- Middle drag: slide the picture sideways, keeping the point under the cursor under the cursor
- Alt drag: move the selected node, or nodes, with the cursor
- Alt + Shift drag: move them towards or away from you, along the line of sight
- Wheel: zoom
- Left click: select the node under the cursor
- Ctrl click: add a node to the selection, or take it out again
- Right-click a scene tree row in SWT to expand, collapse, hide or show that branch only.
  **Layer information** lists layer attributes from the row and its descendants, read-only.
- `C`: toggle coordinate-based colors
- `F`: toggle filled faces
- `E` in the SWT viewer or scene tree: spread selected branches. Move right to open, left to close
  with progressively larger adjustments farther from the starting point.
  Press `X`, `Y` or `Z` to constrain motion to a scene axis, or repeat the key to unlock.
  Left click or Enter confirms; right click or Escape cancels.
- `Shift+E` in SWT (`E` in the other viewer): toggle triangle edges
- `V`: toggle vertices
- `R`: reset the camera
- `A`: fit the whole model into the window
- `T`: fit the selected node into the window
- `X`: spread the selected nodes apart, or put them back
- `U`: flip the model upside down
- Up/Down: select the previous/next scene node in tree order
- Space: toggle visibility of the selected node and its rendered descendants
- Escape: close the viewer

the same two widgets can also run as a standalone swt application, which is useful for checking the
embedded route without an rcp workbench. it opens the scene graph and the 3d view in one window:

```cmd
java --enable-native-access=ALL-UNNAMED -jar target\Voyager-0.0.1-swt-all.jar C:\path\to\file.jt
```

its keys are the ones listed above plus `A` for fit all and `U` to flip the model upside down, and
the `View` menu has `Fit all`, `Reset camera`, `Up axis` and `Flip upside down`. the jar carries the
swt fragment of the platform it was built on, so build it with the matching swt profile.

export one file to a specific glb path:

```cmd
java --enable-native-access=ALL-UNNAMED -jar target\Voyager-0.0.1-all.jar --export --output C:\path\to\output.glb C:\path\to\file.jt
```

export multiple files from a directory. a directory argument only yields the `.jt` files directly
inside it, add `--recursive` to descend into subdirectories:

```cmd
java --enable-native-access=ALL-UNNAMED -jar target\Voyager-0.0.1-all.jar --export --output C:\path\to\output-folder C:\path\to\jt-folder
```

when exporting a directory, `--parallel` reads the files concurrently and decodes their segments on one shared thread pool, and `--recursive` also picks up the `.jt` files in subdirectories:

```cmd
java --enable-native-access=ALL-UNNAMED -jar target\Voyager-0.0.1-all.jar --export --parallel --recursive --output C:\path\to\output-folder C:\path\to\jt-folder
```

read a gltf or glb file back into voyager's own scene graph and print a summary of it. in this mode
the arguments are `.glb` and `.gltf` files instead of `.jt` files, and the jt-only options
(`--lod`, `--normals`, `--format`, `--output`, `--render`) do not apply:

```cmd
java --enable-native-access=ALL-UNNAMED -jar target\Voyager-0.0.1-all.jar --import C:\path\to\file.glb
```

## command line options

default mode is parse.

- `-p`, `--parse`  
  parse and print a geometry summary only

- `-r`, `--render`  
  parse and open the 3d viewer

- `-e`, `--export`  
  parse and export the geometry to a `.glb` or `.gltf` file, see `--format`

- `--import`  
  read `.glb` and `.gltf` files into voyager's own scene graph and print a summary of it. the
  arguments are gltf files rather than jt files, and the jt-only options do not apply.

- `-h`, `--help`  
  show help

- `-v`, `--verbose`  
  enable info-level logging

- `--log-level LEVEL`  
  set the log level, for example `debug`, `info`, `warn`, or `error`

- `-o`, `--output PATH`  
  output file or directory for export

- `--lod SPEC`  
  level of detail for `--export`: `finest` (default) writes only the finest non-empty tier of each
  range lod, `all` writes every tier, or a comma-separated list of levels (for example `0,1`)

- `--parallel`  
  read multiple files in parallel, decoding their segments on one shared thread pool

- `--recursive`  
  also collect the input files in the subdirectories of a directory argument. without it only the
  files directly inside the directory are used, so a folder of per-assembly subfolders yields
  nothing. The input files are `.jt` files, or `.glb` and `.gltf` files with `--import`.

- `--threads N`  
  worker count for `--parallel` (default: half the available processors). it also bounds how many
  files are decoded at once. Decoding is CPU-bound and the phases are full of short tasks, so a
  full core-count pool costs noticeably more cpu time for no gain in wall time.

- `--normals MODE`  
  vertex normal magnitude for `--export`: `normalized` (default) rescales the authored normals to
  unit length as glTF 2.0 requires, `raw` writes them exactly as the jt file stores them

- `--format FMT`  
  gltf container for `--export`: `glb` (default) writes the binary container, one `JSON` chunk
  followed by a `BIN` chunk of raw vertex bytes; `gltf` writes the json container with the vertex
  data base64-embedded in a data uri. Without this option the output file's extension decides
  (`.glb` or `.gltf`), falling back to `glb`. Both containers stream the vertex bytes straight to
  disk, so neither holds the payload in memory; the binary container is still about a quarter
  smaller, because base64 expands the data by a third.

## embedding the viewer

the `voyager-swt` module turns the 3d view and the scene graph into ordinary SWT widgets, so an SWT or
RCP application can show them in its own views instead of launching the standalone viewer. the
standalone viewer is unaffected: nothing in `core` or `viewer` knows the module exists, and `voyager-swt`
is never a dependency of either.

the shortest route is the one object the host holds. it reads the file, builds the scene, lays the
widgets out and keeps the camera, the lights and the saved view reachable from one place:

```java
try (VoyagerEmbed embed = VoyagerEmbed.open(parentComposite, SWT.NONE, path)) {
    embed.setLights(List.of(Light.directional(0f, 0f, 1f, 1f, 1f, 1f)));
    embed.fitAll();
}
```

`VoyagerEmbed.forScene(parent, style, scene)` takes a scene the host built itself, and `close()`
throws the widgets away — the renderer goes with them, the scene stays alive for the host.

the three parts are one split pane, and the embed is that pane:

```java
RenderScene scene = RenderScene.fromSession(SceneSession.of(JtFile.open(path)));
VoyagerView view = new VoyagerView(parentComposite, SWT.NONE, scene);
```

that is the whole integration. the tree on the left and the renderer on the right already agree with
each other: clicking geometry selects the row, selecting the row highlights the geometry, and the
controls floated over the canvas act on whatever is selected and reframe the view's camera.
`view.showControls(false)` gets them out of the way; the canvas keeps every pixel either way.

to arrange them differently — a tree in one view and the 3d view in another, or the renderer in a
dialog — build the three panels over the same scene:

```java
SceneGraphPanel graph = new SceneGraphPanel(treeSite, SWT.NONE, scene);
Viewer3DPanel viewer = new Viewer3DPanel(editorSite, SWT.NONE, scene);
SceneControlsPanel controls = new SceneControlsPanel(controlSite, SWT.NONE, scene);
controls.setCameraFit(viewer::fitAll);
controls.setCameraFitSelection(viewer::fitSelection);
```

the scene is what keeps them in step, not the widgets, so only the two camera calls have to be wired
by hand. a host that changes the scene itself is heard by all three parts automatically; if it edits the
`SceneSession` directly instead of going through `RenderScene`, it announces that with
`scene.announce(new RenderScene.Change(...))`.

to float the controls over the renderer rather than giving them a strip of their own, put both in one
composite with `OverlayLayout`: the child without layout data fills the area, the others are pinned to
a corner and asked for their size with the area's width as the hint, which is what folds a long row of
controls into rows that fit.

```java
Composite area = new Composite(site, SWT.NONE);
area.setLayout(new OverlayLayout());
Viewer3DPanel viewer = new Viewer3DPanel(area, SWT.NONE, scene);
SceneControlsPanel controls = new SceneControlsPanel(area, SWT.NONE, scene);
controls.setLayoutData(OverlayData.topLeft());
controls.moveAbove(null); // on Windows a later child is still behind an earlier one
```

some cad files are modelled upside down for a y-up viewer: they carry no upright matrix and no origin
tree, so the geometry is only correct once it is turned. that is a statement about the model, not the
camera, so it lives on the scene and survives orbiting:

```java
scene.setUpAxis(RenderScene.UpAxis.NEGATIVE_Y); // or scene.flipUpsideDown()
```

the orientation is composed into the transform used for drawing, bounds and picking, so the tree, the
highlight and `Fit all` all follow it. `fileDisplayTransform()` and the saved session stay faithful to
the file, so a flip never leaks into an export. the controls and the `View` menu both expose the
choice, and they stay in step because they read it back from the scene.

saving and exporting stay the host's business — it has its own dialogs and commands — but the rules
behind them are in `core` so a host does not have to re-derive them: `SceneFiles.write(session, target)`
picks the writer from the extension, and `SceneFiles.suggestedTarget(session)` says where a save would
go without overwriting the file that is open.

### the camera

the camera has two notations, and both are readable and writable. `cameraPose()` and `setCamera(pose,
projection)` speak the host's language: a pivot, a distance and two angles, all in scene units.
`orbitPose()` answers the same camera as a zoom that is a multiple of the scene's own size, which is
the useful form when a host wants two files of very different sizes to look the same.

`framingMode()` says who owns the camera. `AUTO` reframes on every draw, which is what the standalone
viewers do; `setCamera` switches to `MANUAL` on the caller's behalf, because a host that names a
camera expects it to survive the next frame. `setFramingMode(FramingMode.AUTO)` hands it back.

projection is either `Projection.perspective(fovDegrees)` or `Projection.orthographic(viewHeight)`.
An orthographic camera is sized by the height it shows rather than by a distance, so switching keeps
the part the same size on screen. The fit is measured in the camera's own axes, which is why an
orthographic fit of a long thin assembly is correct from any angle. `fitSelection()` frames the
selection and keeps the orbit where it was, so the part grows in place instead of sliding to the
middle; with nothing selected it behaves like `fitAll()`.

`panBy(dxPixels, dyPixels)` slides the picture sideways by a drag in device pixels, which is what a
middle-drag does in both viewers. It moves the point the camera looks at rather than swinging around
it, so the geometry under the cursor follows the cursor, and it takes the camera out of automatic
framing for the same reason `setCamera` does.

### selection, moving and spreading

the selection is a group, not one node. `RenderScene.selection()` is every selected element in the
order it was picked, and `selectedNode()` is the anchor the tree, the details label and the camera
follow. `setSelection`, `addToSelection`, `toggleSelection` and `clearSelection` change the group;
`setSelection` announces one change rather than one per element, which is what makes restoring a saved
group cheap. In both viewers Ctrl-click adds an element to the group or takes it out again, and in the
tree Shift-click selects the stretch of rows between the anchor and the row clicked.

moving works in two units. `moveSelectedBy(dxPixels, dyPixels)` on the embed slides the group with the
cursor, and the distance a pixel is worth is whatever the camera says at the current zoom, so the parts
stay under the pointer at any magnitude; that is what an Alt-drag does in both viewers. Holding Shift
during the same drag pushes along the line of sight instead, because depth is the one direction a drag
in the view plane cannot express. `moveSelectedByUnits(dx, dy, dz)` speaks model units along the axes of
the scene. Both are recorded as edits, so `resetSelected()` and `discardAllEdits()` undo them and an
export of the edits carries them.

A group moves as one rigid body: the step is applied in scene axes, not in each element's own axes, so
a turned part does not fan off at an angle of its own.

Spread keeps each selected branch rigid, including its children. Select at least two separate
branches; picking both a parent and its child counts once. The SWT Spread menu also offers an axis
selector. **Equal spacing** (default) adds the same extra gap between successive distinct branch
centre positions on each axis, so aligned rows stay aligned. Choose **Proportional** to move parts
according to their distance from the group's bounding-box centre instead.
Use **All** for the whole assembly or **Explode selected and children** to separate the
parts inside a subassembly.
`setExplosionFactor(0.0f)` draws the parts where the file places them; `1.0f` moves each one away from
the middle of the group by roughly the gap between the two nearest parts, which is the separation that
makes a stack readable without scattering it. `explodeSelected()` is the factor-1 shortcut and `X`
toggles it in both viewers. `setExplosionFactor(factor, group)` spreads a particular group — pass
`scene.roots()` for the whole assembly — which is how "explode everything" works without stealing the
user's selection. `setSelectedSpread(factor, axis)` uses the outermost selected nodes, with `null`
for free motion. `explosionTargets()` names the most recent group. Spreading a different group adds a
modifier. Overlapping groups add their displacements, measured from the unspread model. Setting an
axis replaces the previous constraint for the entire current gesture.

In **Spread > Modifier**, pick a previous spread to change its axis or distance, or choose **New**
to add one, even on the same selection. **Remove** deletes only the listed modifier; **Close** clears
all spreads. `scene.spreads()` and `scene.setSpreads(...)` read and replace the list.

### interaction modes and the gizmo

`scene.setInteractionMode(...)` decides what a click on the picture does. `SELECT` only highlights,
which is what both viewers do by default. `TRANSLATE` and `SCALE` also draw a gizmo over the selection
— arrows and plane squares for the first, staves and a centre cube for the second — and the viewer
paints it without being asked, because where the handles are follows from the mode and the selection.

A host wires its mouse to three calls. `beginGizmoDragAt(x, y)` on button-down answers the handle under
the cursor, or null when there is none, which is the signal to fall through to orbit or pan. Every move
of that drag goes to `dragGizmoBy(handle, dxPixels, dyPixels)`, and `endGizmoDrag()` closes it on
release. The amounts are absolute, measured from the pose the selection had when the drag opened, so a
handle pulled out and back restores the original placement exactly. Handles are measured against the
frame last drawn, so a click can never grab a handle that was not on screen, and they are drawn over the
parts because the grab areas are the same shapes — a handle buried behind geometry would otherwise
answer a drag it could not be seen.

### lights

lights are scene state, not view state: `scene.setLights(...)` and `scene.setMaxLights(...)`, reached
from the embed as `setLights` and `setMaxLights`. Any number of lights may be registered; at most
`maxLights` of them (0 to 16, default 8) contribute to a frame, and which ones is decided every frame
by distance from the middle of what is being drawn. With zero lights the image is the flat one the
viewer has always produced, so a host that says nothing about lighting sees no change.

`LightingPresets` names the two rigs worth asking for: `studio()` is that built-in look by name, and
`neutral()` is a single key light to pair with `neutralAmbient()` as the scene's global ambient.

`Light.directional`, `Light.point` and `Light.spot` take no intensity — the colour carries it — and
their direction always points *towards* the light source. A structure file's positional light means
the other way round, so its direction has to be negated before it becomes a `Light`. In the shader the
spot angles arrive as cosines (`uLightSpot` is a `vec2` of cosines, uploaded from java), because the
comparison is a dot product.

### materials

a colour is scene state too, and deliberately **not** an edit. `scene.setMaterial(node, material)` and
`scene.setMaterial(group, material)` put a `NodeMaterial` over what the file said, `materialFor(node)`
is the colour a renderer should draw with, `clearMaterial(node)` lets the file's colour back in and
`clearAllMaterials()` drops every override at once. `materialOverrideCount()` says how many are in
place. An override does not travel down to the children: a file that colours each part individually
would be wiped by one repaint of the assembly, so the controls' **Whole subtree** tick is how a person
asks for that. Because a colour is not an edit, `resetSelected()` and `discardAllEdits()` leave it
alone, and it never shows up in `editCount()` or in an export of the edits.

`setMaterial` on a group announces one `Change` of kind `MATERIAL` rather than one per element, and
setting the colour a node already wears announces nothing. A node from another scene is refused rather
than silently ignored. In the SWT widgets the controls panel has a **Colour** row: a swatch of what
the selection is currently drawing with, **Colour...** for the system picker, **Reset colour**, and the
subtree tick. The embed mirrors all of it as `setMaterial`, `setMaterialOnSelection`, `materialFor`,
`clearMaterial` and `clearAllMaterials`, each of which asks for a redraw.

Opacity travels with the colour: an alpha below 1 makes the element translucent and it is drawn after
the opaque ones, the same way a see-through part in a file is. The picker keeps the alpha the element
already had, so repainting a part does not quietly make it solid.

### anti-aliasing

how many samples an edge gets is scene state: `scene.setSampleCount(int)` and `scene.sampleCount()`.
The counts are `0` (off), `2`, `4`, `8` and `16`; anything else is refused with an `IllegalArgumentException`,
and the default is `8` everywhere. A host may keep a second count of its own for the pictures of a
picture plate and swap it in for the length of a capture.
`AntiAliasing.isSupportedSampleCount(int)`, `AntiAliasing.requireSupportedSampleCount(int)`
and `AntiAliasing.label(int)` are there for a host that wants to build its own picker. Changing the count
announces one `Change` of kind `ANTI_ALIASING`.

A driver decides what it can actually deliver, so the count asked for is a request: the viewer clamps it to
`GL_MAX_SAMPLES` and `Viewer3DPanel.sampleCount()` answers with what was built, which may be lower. A count
cannot be changed in place — the sample storage is allocated with the framebuffer — so a surface that notices
a different count throws its buffers away and rebuilds them on the next resize. That is why the count lives
on the scene rather than on the view: a surface has to know it before it is built, which is before any view
state could be replayed to it.

`EmbeddedRenderer.capture(...)` draws with the scene's count, so a png written by a host is anti-aliased the
same way its window is. `new OffscreenSurface(int)` still takes the count directly for a caller who wants a
fixed one.

### the view state

`viewState()` returns a `PlmxmlViewState`: the camera, the projection, the lights, the up axis and the
scene's own two ids. Where it goes is the host's choice. Written into a structure file it lands in
`UserValue` entries titled `voyager:camera`, `voyager:lights`, `voyager:upAxis`, `voyager:hostId`,
`voyager:pathId` and `voyager:displayStyle`, which need no schema extension because they are ordinary
named values; `PlmxmlDocument.viewState(element)` reads them back and `withViewState(element, state)`
writes them. `apply(state)` skips empty fields, so a state that only holds a camera leaves the lights
alone.

Angles are stored in degrees and the perspective field of view in radians, because that is what the
surrounding files do. The writer is a hand-written character writer rather than a stax one for one
reason: a literal tab, newline or carriage return inside an attribute value is normalised to a space
by any conforming reader, so the writer emits them as numeric character references, and the jdk's
`XMLStreamWriter` cannot produce one inside an attribute at all.

### without a window

`OffscreenSurface` and `RenderFrame` in `io.github.tomusin.voyager.viewer.render` draw a frame into a
framebuffer with no window anywhere and read the pixels back. Voyager never creates a gl context and
never bundles a gl stack: the caller brings an already-current context, and the surface owns only its
framebuffers. `new OffscreenSurface(4)` asks for msaa — 0, 2, 4, 8 or 16, clamped to what the driver
offers — and `setBackgroundColor(r, g, b, a)` decides what is between the triangles, where the alpha
only shows up offscreen: a background at alpha 0 is how a cut-out of the part is written to a png.

```java
try (OffscreenSurface surface = new OffscreenSurface(4)) {
    surface.resize(1600, 1200);
    try (RendererHandle handle = factory.create(scene, surface)) {
        handle.setBackgroundColor(0f, 0f, 0f, 0f);
        handle.draw();
        surface.writePng(new File("part.png"));
    }
}
```

there is no headless mode in the command line tool, and that is deliberate: on windows there is no
`egl`, and creating a context without a window crashes the driver. the invisible-glfw-window route
works but needs a desktop session, and the cpu route needs a 62 MB mesa stack that voyager will not
ship. a host that wants pictures from a build agent brings its own context.

what embedding needs to know:

- `org.eclipse.swt` is a `provided` dependency. an RCP application already supplies its own SWT through
  its target platform, and the version this module compiles against is only what it was built with.
- the module ships no `module-info.java`, because the SWT artifact on maven central is an automatic
  module whose name carries the platform. it has an `Automatic-Module-Name`, so it works on the module
  path and on the classpath.
- the renderer is found with `ServiceLoader`, so `voyager-viewer` has to be on the classpath for the
  widgets to draw. without it the panel fails with a message naming the missing service rather than
  an obscure error.
- the embedded renderer needs an opengl 3.3 core context. on windows it is created on the widget's own
  window handle; there is no linux/glx implementation yet, and no window is ever opened, so glfw is
  not involved. the standalone glfw viewer still runs on windows, linux and macos.
- like every SWT widget the panels are ui-thread only. scene changes from another thread are fine —
  they only queue a repaint.

## limitations

the reader and exporter are intentionally incomplete.

- only positions, authored normals and reconstructed triangle indices are exported to gltf
- topology decoding is incomplete for the broader JT corpus
- the gltf exporter currently writes a flat set of nodes for geometry-bearing objects
- the jt hierarchy is available internally, but it is not preserved in the exported gltf
- some jt files may still fail because the format documentation is incomplete or ambiguous
- some values are inferred from observed file behavior rather than from a perfectly reliable spec

## project status

this repository is useful for:

- inspecting some jt scene graphs
- extracting vertex data
- experimenting with jt structure
- trying out a partial gltf export

it is not yet suitable as a fully reliable jt converter.

## license

see the included license file in the repository root.

## notes for contributors

contributions are welcome, but this repository is currently published as a snapshot and there is no guarantee that suggestions or pull requests will be acted on.

before publishing or extending this repository further, consider:

- removing personal file paths from tests and examples
- keeping generated output out of version control
- reviewing debug or benchmark scripts you do not want to publish
- replacing guesses and format workarounds with documented behavior where possible

## acknowledgements

voyager could generally read and decode some JT 10.x meshes on its own, but it was far from complete and far from stable. the specification is incomplete in places, and some writer behavior differs from the documented format in ways i was not able to decipher alone.

with the publication of [FerroJT](https://github.com/jriegel/FerroJT), Jürgen Riegel's jt reader, i was able to fill a large share of the assumptions that were still missing. it served as the oracle for render parity, which is the only way several of these guesses could ever have been checked. voyager is its own implementation with its own object model, but its understanding of jt was shaped by reading that codebase, and this project would be much further behind without it. thank you, Jürgen.
