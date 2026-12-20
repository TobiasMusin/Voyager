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
public record Shaders(String vertex, String fragment, Background background) {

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
        this(vertex, fragment, DEFAULT_BACKGROUND);
    }

    public static final Shaders DEFAULT = new Shaders("""
            #version 330 core
            layout(location = 0) in vec3 aPos;
            uniform mat4 uMVP;
            uniform mat4 uModel;
            out vec3 vWorldPos;
            void main() {
                vec4 world = uModel * vec4(aPos, 1.0);
                gl_Position = uMVP * world;
                vWorldPos = world.xyz;
                gl_PointSize = max(2.0, %EXT% * 0.01);
            }
            """, """
            #version 330 core
            in vec3 vWorldPos;
            uniform vec3 uCameraPosition;
            uniform vec3 uViewDirection;
            uniform int uParallelView;
            uniform int uCoordinateColorMode;
            uniform int uSelected;
            uniform vec4 uBaseColor;
            // The reflection the file authored: ambient floor, specular colour, self-lit colour and
            // the specular exponent. Uploading them rather than hardcoding a plastic response is
            // what makes two differently authored parts look different.
            uniform vec3 uAmbientColor;
            uniform vec3 uSpecularColor;
            uniform vec3 uEmissionColor;
            uniform float uShininess;

            // The light arrays are sized by the scene model, not by a second number that can drift:
            // %MAX_LIGHTS% is replaced with RenderScene.MAX_EVALUATED_LIGHTS when the program is built.
            const int MAX_LIGHTS = %MAX_LIGHTS%;
            uniform int uLightCount;
            uniform int uLightType[MAX_LIGHTS];
            uniform vec3 uLightDir[MAX_LIGHTS];
            uniform vec3 uLightColor[MAX_LIGHTS];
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

                if (uSelected != 0) {
                    fragColor = vec4(1.0, 0.58, 0.10, uBaseColor.a);
                    return;
                }

                vec3 normal = normalize(cross(dFdx(vWorldPos), dFdy(vWorldPos)));
                if (!gl_FrontFacing) normal = -normal;
                // A parallel projection has no eye, so a view vector measured from the surface is
                // meaningless; every ray runs along the view axis instead.
                vec3 viewDirection = uParallelView != 0 ? uViewDirection
                    : normalize(uCameraPosition - vWorldPos);
                vec3 baseColor = uBaseColor.rgb;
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
                    color = baseColor * uAmbientColor + uEmissionColor;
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
                        color += (baseColor * diffuse + uSpecularColor * specular)
                            * uLightColor[i] * strength;
                    }
                }
                fragColor = vec4(color, uBaseColor.a);
            }
            """);
}
