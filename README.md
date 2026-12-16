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

The viewer also opens a **JT Scene Graph** control window. Select a node in the expandable tree to highlight its geometry; use **Toggle Visibility** to hide/show a node and its rendered descendants. Hover a node to inspect its parsed metadata and attributes for debugging.

Viewer controls:

- `C`: toggle coordinate-based colors
- `F`: toggle filled faces
- `E`: toggle triangle edges
- `V`: toggle vertices
- `R`: reset the camera
- `A`: fit the whole model into the window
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

the two halves are one split pane:

```java
RenderScene scene = RenderScene.fromSession(SceneSession.of(JtFile.open(path)));
VoyagerView view = new VoyagerView(parentComposite, SWT.NONE, scene);
```

that is the whole integration. the tree on the left and the renderer on the right already agree with
each other: clicking geometry selects the row, selecting the row highlights the geometry, and the
panel's `Reset camera` and `Fit all` buttons reframe the view's camera.

to arrange them differently — a tree in one view and the 3d view in another, or the renderer in a
dialog — build the two panels over the same scene:

```java
SceneGraphPanel graph = new SceneGraphPanel(treeSite, SWT.NONE, scene);
Viewer3DPanel viewer = new Viewer3DPanel(editorSite, SWT.NONE, scene);
graph.setCameraReset(viewer::resetView);
graph.setCameraFit(viewer::fitAll);
```

the scene is what keeps them in step, not the widgets, so only the two camera calls have to be wired
by hand. a host that changes the scene itself is heard by both panels automatically; if it edits the
`SceneSession` directly instead of going through `RenderScene`, it announces that with
`scene.announce(new RenderScene.Change(...))`.

some cad files are modelled upside down for a y-up viewer: they carry no upright matrix and no origin
tree, so the geometry is only correct once it is turned. that is a statement about the model, not the
camera, so it lives on the scene and survives orbiting:

```java
scene.setUpAxis(RenderScene.UpAxis.NEGATIVE_Y); // or scene.flipUpsideDown()
```

the orientation is composed into the transform used for drawing, bounds and picking, so the tree, the
highlight and `Fit all` all follow it. `fileDisplayTransform()` and the saved session stay faithful to
the file, so a flip never leaks into an export. both panels and the `View` menu expose the choice, and
they stay in step because they read it back from the scene.

saving and exporting stay the host's business — it has its own dialogs and commands — but the rules
behind them are in `core` so a host does not have to re-derive them: `SceneFiles.write(session, target)`
picks the writer from the extension, and `SceneFiles.suggestedTarget(session)` says where a save would
go without overwriting the file that is open.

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
