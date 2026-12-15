package io.github.tomusin.voyager.viewer.render;

/**
 * The GLSL 330 programs the renderer compiles.
 *
 * <p>They are text blocks rather than resources so that the module needs no resource loading and
 * native image needs no resource configuration. The {@code %CX% %CY% %CZ% %EXT%} placeholders are
 * filled with the scene centre and extent at compile time, which is what keeps the shader's point
 * sizes and highlight thresholds meaningful whatever units the CAD file is in.</p>
 */
public record Shaders(String vertex, String fragment) {

    public static final Shaders DEFAULT = new Shaders("""
            #version 330 core
            layout(location = 0) in vec3 aPos;
            uniform mat4 uModel;
            uniform mat4 uView;
            uniform mat4 uProj;
            void main() {
                gl_Position = uProj * uView * uModel * vec4(aPos, 1.0);
                gl_PointSize = max(2.0, %EXT% * 0.01);
            }
            """, """
            #version 330 core
            out vec4 FragColor;
            uniform int uSelected;
            void main() {
                if (uSelected == 1)
                    FragColor = vec4(1.0, 0.6, 0.1, 1.0);
                else
                    FragColor = vec4(0.85, 0.87, 0.9, 1.0);
            }
            """);
}
