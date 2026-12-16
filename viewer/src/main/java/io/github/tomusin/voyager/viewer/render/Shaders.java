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
public record Shaders(String vertex, String fragment) {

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
                vec3 keyLightDirection = normalize(vec3(-0.45, 0.65, 0.55));
                vec3 fillLightDirection = normalize(vec3(0.38, -0.42, -0.58));
                // A parallel projection has no eye, so a view vector measured from the surface is
                // meaningless; every ray runs along the view axis instead.
                vec3 viewDirection = uParallelView != 0 ? uViewDirection
                    : normalize(uCameraPosition - vWorldPos);
                vec3 keyHalfVector = normalize(keyLightDirection + viewDirection);
                vec3 fillHalfVector = normalize(fillLightDirection + viewDirection);
                float diffuse = max(dot(normal, keyLightDirection), 0.0)
                    + max(dot(normal, fillLightDirection), 0.0) * 0.28;
                float specular = pow(max(dot(normal, keyHalfVector), 0.0), 72.0)
                    + pow(max(dot(normal, fillHalfVector), 0.0), 72.0) * 0.12;
                vec3 baseColor = uBaseColor.rgb;
                vec3 metallicSpecular = mix(vec3(0.18), baseColor, 0.55);
                vec3 color = baseColor * (0.14 + diffuse * 0.86) + metallicSpecular * specular * 0.55;
                fragColor = vec4(color, uBaseColor.a);
            }
            """);
}
