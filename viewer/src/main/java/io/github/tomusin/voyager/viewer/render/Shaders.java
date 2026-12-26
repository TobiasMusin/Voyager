package io.github.tomusin.voyager.viewer.render;

/**
 * The GLSL 330 programs the renderer compiles.
 *
 * <p>They are text blocks rather than resources so that the module needs no resource loading and
 * native image needs no resource configuration. The {@code %CX% %CY% %CZ% %EXT%} placeholders are
 * filled with the scene centre and extent at compile time, which is what keeps the coordinate
 * colours and the point sizes meaningful whatever units the CAD file is in.</p>
 *
 * <p>The uniform names are a contract with {@link Renderer}, which looks them up by name. A name the
 * renderer does not know comes back as location {@code -1}, its upload is silently ignored, and the
 * picture is wrong in a way no exception reports — so {@link ShadersTest} checks the names match.</p>
 */
public record Shaders(String vertex, String fragment, Background background, Gizmo gizmo, Grid grid,
        Overlay overlay) {

    /**
     * The program that paints the space behind the part.
     *
     * <p>It is a separate program rather than a branch in the main one because it has nothing in
     * common with drawing geometry: no model matrix, no lights, no normals, and it is measured in
     * screen corners instead of world units. Keeping it apart also keeps the main fragment shader
     * free of a uniform no triangle ever reads.</p>
     */
    public record Background(String vertex, String fragment) {
    }

    /**
     * The program that paints the move and scale handles.
     *
     * <p>Separate from the geometry program for the same reason the backdrop is: a handle has no
     * material, no lights and no selection tint, and it is painted semi-transparent over everything.
     * Routing it through the main program would add a branch every triangle pays for and uniforms no
     * triangle reads.</p>
     */
    public record Gizmo(String vertex, String fragment) {
    }

    /**
     * The program that paints the ground grid under the part.
     *
     * <p>Unlit and unshaded: a grid is a measuring aid, and a grid that darkens as it turns away from
     * a lamp of the file stops being readable. Its one uniform is the fade distance, which is what
     * lets the lines thin out towards the horizon instead of ending on a hard edge.</p>
     */
    public record Grid(String vertex, String fragment) {
    }

    /**
     * The program that paints a screen-space outline over the finished frame.
     *
     * <p>It is the marquee the widget drags: a rectangle the viewer drew with the mouse, which has
     * nothing to do with the camera, the scene's units or the lights. Its vertices are already device
     * pixels, so the only uniform is the viewport size that turns them into clip space — which is why
     * a host that swaps the program only has to agree on that one name.</p>
     */
    public record Overlay(String vertex, String fragment) {
    }

    /**
     * The full-screen quad's gradient.
     *
     * <p>The blend factor comes out of the vertex position rather than {@code gl_FragCoord}: the quad
     * is in clip space, so {@code y} already runs from -1 at the bottom edge to +1 at the top one, and
     * the shader needs no viewport height to agree with the window it is being drawn into.</p>
     */
    public static final Background DEFAULT_BACKGROUND = new Background("""
            #version 330 core
            layout(location = 0) in vec2 aCorner;
            out float vBlend;
            void main() {
                gl_Position = vec4(aCorner, 0.0, 1.0);
                vBlend = (aCorner.y + 1.0) * 0.5;
            }
            """, """
            #version 330 core
            in float vBlend;
            uniform vec4 uBackgroundBottom;
            uniform vec4 uBackgroundTop;
            out vec4 fragColor;
            void main() {
                fragColor = mix(uBackgroundBottom, uBackgroundTop, vBlend);
            }
            """);

    public Shaders(String vertex, String fragment) {
        this(vertex, fragment, DEFAULT_BACKGROUND, DEFAULT_GIZMO, DEFAULT_GRID, DEFAULT_OVERLAY);
    }

    public Shaders(String vertex, String fragment, Background background) {
        this(vertex, fragment, background, DEFAULT_GIZMO, DEFAULT_GRID, DEFAULT_OVERLAY);
    }

    public Shaders(String vertex, String fragment, Background background, Gizmo gizmo) {
        this(vertex, fragment, background, gizmo, DEFAULT_GRID, DEFAULT_OVERLAY);
    }

    public Shaders(String vertex, String fragment, Background background, Gizmo gizmo, Grid grid) {
        this(vertex, fragment, background, gizmo, grid, DEFAULT_OVERLAY);
    }

    /**
     * The handles painted over the part in move and scale mode.
     *
     * <p>Each vertex carries its own colour, so one draw call covers all six handles. The single
     * light direction only brightens the faces turned towards the viewer; a handle has no material
     * and must read the same whatever the file's lighting looks like.</p>
     */
    public static final Gizmo DEFAULT_GIZMO = new Gizmo("""
            #version 330 core
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec3 aNormal;
            layout(location = 2) in vec4 aColor;
            uniform mat4 uMVP;
            out vec4 vColor;
            out vec3 vNormal;
            void main() {
                gl_Position = uMVP * vec4(aPos, 1.0);
                vColor = aColor;
                vNormal = aNormal;
            }
            """, """
            #version 330 core
            in vec4 vColor;
            in vec3 vNormal;
            uniform vec3 uLightDir;
            out vec4 fragColor;
            void main() {
                // abs() so a face pointing away from the lamp is not left black: the handle is
                // decoration, and a handle that vanishes on one side is a handle you cannot see.
                float shade = 0.72 + 0.28 * abs(dot(normalize(vNormal), normalize(uLightDir)));
                fragColor = vec4(vColor.rgb * shade, vColor.a);
            }
            """);

    /**
     * The ground grid.
     *
     * <p>Every vertex carries its own colour, so the two axis lines through the origin and the plain
     * grid around them go down in one draw call. The alpha the vertex carries is scaled by how far the
     * point sits from the middle of the scene: a grid that keeps its full strength out to the horizon
     * turns into moire and hides the part it is meant to be under, while a hard circular edge reads as
     * a disc. The fade is therefore a uniform distance rather than a per-line decision.</p>
     */
    public static final Grid DEFAULT_GRID = new Grid("""
            #version 330 core
            layout(location = 0) in vec3 aPos;
            layout(location = 1) in vec4 aColor;
            uniform mat4 uMVP;
            out vec4 vColor;
            out vec3 vWorldPos;
            void main() {
                gl_Position = uMVP * vec4(aPos, 1.0);
                vColor = aColor;
                vWorldPos = aPos;
            }
            """, """
            #version 330 core
            in vec4 vColor;
            in vec3 vWorldPos;
            uniform vec3 uFadeOrigin;
            uniform float uFadeRadius;
            out vec4 fragColor;
            void main() {
                // The fade is measured per fragment, not per vertex: a grid line runs the full width of
                // the grid, so both of its endpoints are at the faded outer edge and interpolating the
                // alpha between them would leave the line invisible right through the middle.
                float travelled = length(vWorldPos - uFadeOrigin) / max(uFadeRadius, 1e-6);
                float alpha = vColor.a * (1.0 - smoothstep(0.45, 1.0, travelled));
                // A line that has faded out is dropped rather than painted transparent: the grid writes
                // depth, so an invisible fragment left behind would still hide the part behind it.
                if (alpha < 0.02) discard;
                fragColor = vec4(vColor.rgb, alpha);
            }
            """);

    /**
     * The marquee the viewer drags over the picture to select what is inside it.
     *
     * <p>The vertices arrive in device pixels, the same coordinates the widget's mouse events use, so
     * the widget never has to know how a window maps to a framebuffer beyond its own scale factor. The
     * rectangle is a filled band rather than a line because a core-profile driver refuses a line width
     * above one, and a one-pixel band over a bright assembly is hard to see.</p>
     */
    public static final Overlay DEFAULT_OVERLAY = new Overlay("""
            #version 330 core
            layout(location = 0) in vec2 aPixel;
            layout(location = 1) in vec4 aColor;
            uniform vec2 uViewport;
            out vec4 vColor;
            void main() {
                // Device pixels run from the top left, clip space from the bottom left with both axes
                // in -1..1, so y is flipped here rather than by the caller.
                gl_Position = vec4(aPixel.x / uViewport.x * 2.0 - 1.0,
                                   1.0 - aPixel.y / uViewport.y * 2.0, 0.0, 1.0);
                vColor = aColor;
            }
            """, """
            #version 330 core
            in vec4 vColor;
            out vec4 fragColor;
            void main() {
                fragColor = vColor;
            }
            """);

    public static final Shaders DEFAULT = new Shaders("""
            #version 330 core
            layout(location = 0) in vec3 aPos;
            // The normal the file authored for this corner, when it authored any. Attribute 1 is
            // disabled rather than fed zeros for a mesh without them; see uHasAuthoredNormal.
            layout(location = 1) in vec3 aNormal;
            uniform mat4 uMVP;
            uniform mat4 uModel;
            // Normals do not transform like points: a part stretched along one axis has to have its
            // normals stretched the other way, or a scaled fillet stops being lit where it curves.
            uniform mat3 uNormalMatrix;
            out vec3 vWorldPos;
            out vec3 vAuthoredNormal;
            void main() {
                vec4 world = uModel * vec4(aPos, 1.0);
                gl_Position = uMVP * world;
                vWorldPos = world.xyz;
                vAuthoredNormal = uNormalMatrix * aNormal;
                gl_PointSize = max(2.0, %EXT% * 0.01);
            }
            """, """
            #version 330 core
            in vec3 vWorldPos;
            in vec3 vAuthoredNormal;
            uniform vec3 uCameraPosition;
            uniform vec3 uViewDirection;
            uniform int uParallelView;
            uniform int uCoordinateColorMode;
            uniform int uSelected;
            uniform vec4 uBaseColor;
            // 0 interpolates the normals the file authored per triangle corner, 1 uses the plane of
            // each triangle. Which one a host asks for is a look; whether it is possible at all is
            // decided by uHasAuthoredNormal, because a mesh with no authored normals has nothing to
            // interpolate and inventing them would round off every crease in the part.
            uniform int uShadingMode;
            uniform int uHasAuthoredNormal;
            // The reflection the file authored: ambient floor, specular colour, self-lit colour and
            // the specular exponent. Uploading them rather than hardcoding a plastic response is
            // what makes two differently authored parts look different.
            uniform vec3 uAmbientColor;
            uniform vec3 uSpecularColor;
            uniform vec3 uEmissionColor;
            uniform float uShininess;
            // The ambient the host asks for over the file's own. One leaves the authored floor alone;
            // a renderer that adds its own ambient over the material's states it here.
            uniform float uGlobalAmbient;

            // The light arrays are sized by the scene model, not by a second number that can drift:
            // %MAX_LIGHTS% is replaced with RenderScene.MAX_EVALUATED_LIGHTS when the program is built.
            const int MAX_LIGHTS = %MAX_LIGHTS%;
            uniform int uLightCount;
            uniform int uLightType[MAX_LIGHTS];
            uniform vec3 uLightDir[MAX_LIGHTS];
            uniform vec3 uLightColor[MAX_LIGHTS];
            // The light's own specular colour. The fixed-function model this shader follows filters the
            // sheen by the light's specular colour and the diffuse by the light's diffuse colour. A file
            // states one colour per lamp and applies it to both, so the readers leave this equal to the
            // light's colour; it is a separate uniform only so a host can light a body one colour and
            // sheen it another.
            uniform vec3 uLightSpecularColor[MAX_LIGHTS];
            uniform vec3 uLightPos[MAX_LIGHTS];
            uniform vec2 uLightSpot[MAX_LIGHTS];
            uniform float uLightRange[MAX_LIGHTS];
            out vec4 fragColor;
            void main() {
                if (uCoordinateColorMode != 0) {
                    vec3 coordinateColor = (vWorldPos - vec3(%CX%, %CY%, %CZ%)) / %EXT% * 0.5 + 0.5;
                    fragColor = vec4(coordinateColor, uBaseColor.a);
                    return;
                }

                // A parallel projection has no eye, so a view vector measured from the surface is
                // meaningless; every ray runs along the view axis instead.
                vec3 viewDirection = uParallelView != 0 ? uViewDirection
                    : normalize(uCameraPosition - vWorldPos);

                vec3 normal;
                if (uShadingMode == 0 && uHasAuthoredNormal != 0) {
                    // The surface the tessellation came from, interpolated across the triangle. A file
                    // that stores one normal per corner rather than one per face is stating that
                    // surface, which is why a coarse patch of triangles can read as a smooth solid.
                    //
                    // The normal is then made to face the viewer rather than taken from the winding:
                    // a tessellation whose triangles are wound inconsistently - which a JT file can
                    // carry, because the shading never needed the winding - would otherwise light half
                    // the part from behind.
                    normal = normalize(vAuthoredNormal);
                    if (dot(normal, viewDirection) < 0.0) {
                        normal = -normal;
                    }
                } else {
                    // The plane of the triangle itself, read off how it landed on the screen. This is
                    // the only normal a mesh without authored normals has, and it is the honest answer
                    // when a host wants to see where the tessellation actually put its triangles.
                    normal = normalize(cross(dFdx(vWorldPos), dFdy(vWorldPos)));
                    if (!gl_FrontFacing) normal = -normal;
                }

                vec3 baseColor = uBaseColor.rgb;
                if (uSelected != 0) {
                    baseColor = mix(baseColor, vec3(1.0, 0.58, 0.10), 0.48);
                }
                vec3 color;

                if (uLightCount == 0) {
                    // The studio look a scene with no registered lights has always had. Kept verbatim so
                    // that adding lights to the scene model cannot change a file that defines none.
                    vec3 studioSpecular = mix(vec3(0.18), baseColor, 0.55);
                    vec3 keyLightDirection = normalize(vec3(-0.45, 0.65, 0.55));
                    vec3 fillLightDirection = normalize(vec3(0.38, -0.42, -0.58));
                    vec3 keyHalfVector = normalize(keyLightDirection + viewDirection);
                    vec3 fillHalfVector = normalize(fillLightDirection + viewDirection);
                    float diffuse = max(dot(normal, keyLightDirection), 0.0)
                        + max(dot(normal, fillLightDirection), 0.0) * 0.28;
                    float specular = pow(max(dot(normal, keyHalfVector), 0.0), 72.0)
                        + pow(max(dot(normal, fillHalfVector), 0.0), 72.0) * 0.12;
                    color = baseColor * (0.14 + diffuse * 0.86) + studioSpecular * specular * 0.55;
                } else {
                    // The floor the author set, not a constant: a file that asks for 0.2 ambient has to
                    // sit 0.2 above black, which is the difference between a coloured part and a dark one.
                    // The ambient colour is the floor's own colour, not a second filter over the diffuse:
                    // an author who sets a blue ambient on a blue part means a blue floor, and one who
                    // sets ambient 0 means black no matter how bright the diffuse is. Multiplying the
                    // diffuse in squares the hue, so a part authored blue-grey comes out washed toward
                    // its own diffuse colour instead.
                    color = uAmbientColor * uGlobalAmbient + uEmissionColor;
                    for (int i = 0; i < MAX_LIGHTS; i++) {
                        if (i >= uLightCount) break;
                        vec3 toLight;
                        float strength = 1.0;
                        if (uLightType[i] == 0) {
                            toLight = uLightDir[i];
                        } else {
                            vec3 towardsLight = uLightPos[i] - vWorldPos;
                            float distanceToLight = length(towardsLight);
                            if (distanceToLight <= 0.0) continue;
                            toLight = towardsLight / distanceToLight;
                            if (uLightRange[i] > 0.0) {
                                float fade = 1.0 - clamp(distanceToLight / uLightRange[i], 0.0, 1.0);
                                strength *= fade * fade;
                            }
                            if (uLightType[i] == 2) {
                                // The lamp shines along -uLightDir, so a surface straight ahead of it
                                // gives a dot product of 1. The cone is uploaded as cosines because a
                                // per-fragment cos() of an angle in degrees is work nobody asked for.
                                float cone = dot(uLightDir[i], toLight);
                                float inner = uLightSpot[i].x;
                                float outer = uLightSpot[i].y;
                                if (cone >= inner) {
                                    // also covers a degenerate cone, where inner == outer
                                } else if (cone <= outer) {
                                    strength = 0.0;
                                } else {
                                    strength *= (cone - outer) / max(inner - outer, 1e-6);
                                }
                            }
                        }
                        if (strength <= 0.0) continue;
                        float diffuse = max(dot(normal, toLight), 0.0);
                        vec3 halfVector = normalize(toLight + viewDirection);
                        // The exponent the file stored, so an authored 15 draws the broad sheen its author
                        // set rather than a tight plastic dot. max() guards a raw upload the same way
                        // NodeShading's constructor does.
                        float specular = pow(max(dot(normal, halfVector), 0.0), max(uShininess, 1.0));
                        color += baseColor * diffuse * uLightColor[i] * strength
                            + uSpecularColor * specular * uLightSpecularColor[i] * strength;
                    }
                }
                fragColor = vec4(color, uBaseColor.a);
            }
            """);
}
