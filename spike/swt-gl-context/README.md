# Spike: an OpenGL core context on an SWT canvas, without GLFW

Throwaway. It answers one question the embedded renderer depends on: can LWJGL create a
**core profile** context on an HWND that SWT owns, using only `lwjgl` + `lwjgl-opengl`
(no `lwjgl-glfw`, no `org.eclipse.swt.opengl.GLCanvas`), and present into that canvas?

## Why not SWT's own GLCanvas

`org.eclipse.swt.opengl.GLCanvas` on win32 calls plain `wglCreateContext`, which yields a legacy
compatibility context: no version, no core profile. It also consumes the HWND's pixel format, and
a pixel format can be set on an HWND only once, so its context and ours cannot share a canvas.

## What it does

`Canvas` (plain `SWT.NONE`) -> `User32.GetDC` -> `ChoosePixelFormat`/`SetPixelFormat` ->
bootstrap `wglCreateContext` -> `wglCreateContextAttribsARB` requesting 3.3 core ->
`GL.createCapabilities()` -> draw on every `SWT.Paint`, present with `GDI32.SwapBuffers`.

`-Fbo` renders into an offscreen framebuffer and `glBlitFramebuffer`s it to the window instead,
which is the fallback route for hosts where embedding a context in the widget is not acceptable.

## Run

`run.ps1` expects SWT 3.125.0 in `..\..\..\spike-libs` (the Maven Central `org.eclipse.swt`
jar is API-only; the win32 fragment jar carries the native code, so both are needed). LWJGL
comes from the local Maven repository. Nothing here is a Maven module on purpose — the spike
must not touch the build.

    .\run.ps1              # window stays open until closed
    .\run.ps1 -Auto 90     # closes after 90 frames, for scripted verification
    .\run.ps1 -Fbo         # offscreen FBO + blit

Expected: the negotiated GL version and profile mask, then a spinning triangle.

## Result

**Yes — the route works.** Run on Windows 11 x64 (10.0.26100), GraalVM JDK 25, LWJGL 3.4.3
(`-Dorg.lwjgl.system.memoryBackend=ffm`), SWT 3.125.0 (Eclipse 4.31 win32 fragment).

Both modes ran 60 frames and exited 0:

```
SPIKE: WGL_ARB_create_context=true WGL_ARB_create_context_profile=true
SPIKE: core context created 0x10001
SPIKE: context profile mask=1 (core bit=1) version=3.3 renderer=<the GL_RENDERER string of whatever GPU ran it>
SPIKE: resized to 618x424
SPIKE: 4096/4096 pixels off clear colour -> geometry drawn
SPIKE: reached 60 frames, closing
SPIKE: GL resources released
SPIKE: done after 60 frames, contextFailed=false
```

With `-Fbo` the same, plus `FBO 640x480 status=complete` and `FBO 618x424 status=complete` —
the offscreen fallback survives a resize too. `mask=1` is `WGL_CONTEXT_CORE_PROFILE_BIT_ARB`,
so this is a real core context, not the legacy one SWT's `GLCanvas` gives you.

What this proves for the embedded renderer:

- No `lwjgl-glfw` and no `org.eclipse.swt.opengl.GLCanvas` are needed. `lwjgl` + `lwjgl-opengl`
  plus GDI/User32 from LWJGL's own `org.lwjgl.system.windows` bindings are enough.
- The context lives on the SWT-owned `Canvas.handle`, so the host controls the widget, the
  layout, the DPI and the lifecycle; Voyager only borrows the `hdc`.
- Resizing the shell is handled: viewport updated, FBO recreated, no context loss.
- Both presentation routes (direct `SwapBuffers`, and FBO + `glBlitFramebuffer`) work, so the
  production renderer can pick one behind a single interface.

## Landmines found (these are the expensive part)

1. **Frames must be driven by `display.timerExec`.** `canvas.redraw()` placed after
   `display.sleep()` never runs — `sleep()` blocks in `WaitMessage` until an event arrives, and
   with nothing painting there are no events. A timer scheduled in the `!readAndDispatch()` idle
   branch also never fires once you redraw each pass.
2. **Never close the shell from inside the `SWT.Paint` listener.** It disposes the canvas under
   the still-unwinding `WM_PAINT`, which surfaces later as `SWTException: Widget is disposed`
   out of `readAndDispatch()`. Set a flag and close from a `timerExec(0, …)`.
3. **The `SWT.Resize` listener fires during `shell.open()`, before the first paint.** Any GL call
   there aborts the JVM with `FATAL ERROR in native method: [LWJGL] No context is current`.
   Guard resize behind a "context ready" flag.
4. **`GL.getCapabilities()` throws instead of returning null** when no context is current, so a
   plain boolean flag is the only safe guard.
5. **`glReadPixels` has to happen before `SwapBuffers`** — after the swap, the buffer being read
   is the one just presented, whose contents Windows leaves undefined. This made the first
   verification reports lie in both directions.
6. **`SWT.DOUBLE_BUFFERED` and `GLCanvas` both consume the HWND pixel format**, which can only be
   set once per HWND. Use plain `SWT.NONE`.

## What it does not prove

The full Voyager draw loop (per-node VBOs, shader templating, depth, selection highlight) over
this context, and how LWJGL's natives load inside Equinox. The first is straightforward work on
the real branch; the second is the other spike.
