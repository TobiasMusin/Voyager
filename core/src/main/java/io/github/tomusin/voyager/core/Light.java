package io.github.tomusin.voyager.core;

/**
 * One light in a scene: where it is, which way it points, and what colour it brings.
 *
 * <h2>How many lights actually reach the picture</h2>
 *
 * <p>A scene may register <b>any number</b> of lights. At most {@code maxLights} of them contribute to
 * a frame — by default eight, raisable to sixteen through
 * {@link io.github.tomusin.voyager.core.hub.RenderScene#setMaxLights(int)} — and <b>which</b> ones is decided per frame by
 * distance from the middle of what is being drawn. A file with five hundred lamps therefore draws the
 * nearest handful and quietly ignores the rest; that is a property of a forward renderer that evaluates
 * lights per fragment, not a bug to be fixed by raising the cap. A host whose requirement is that every
 * lamp visibly contribute needs baked ambient light or light probes instead, and has to say so before
 * the scene is built.</p>
 *
 * <h2>Direction convention</h2>
 *
 * <p>{@link #directionX()} is always <b>the way the light travels from the surface towards its
 * source</b>, which is the vector a shading equation wants. That is not how every file spells it: a
 * PLMXML {@code DirectionalLight} already points towards the light, while a {@code PositionalLight}
 * points the way it <i>shines</i>, so the reader negates that one on the way in. Keeping the convention
 * inside this type is what lets the shader use the vector without knowing which file format produced
 * it.</p>
 *
 * <p>Positions are in scene units — file units times {@code modelScale} — the same units the camera and
 * the geometry are in.</p>
 *
 * <h2>Head-mounted lights</h2>
 *
 * <p>A light with {@link #headMounted()} set is fixed to the camera rather than to the world: its
 * direction is turned through the camera's own orientation every frame, so the rig follows the eye and
 * a face that is lit while you look at it from the front stays lit when you walk around the back.
 * That is how a viewer that hangs its lamps on the headset lights a part, and it is the only way a
 * four-lamp rig keeps every part of a large assembly readable whichever way the view is turned. A
 * scene that registers none of these — which is every scene that does not ask for them — lights its
 * world the way it always
 * did.</p>
 *
 * @param kind              what kind of light this is
 * @param directionX        towards the source, x; a unit vector, or all zeros for a light that points
 *                          nowhere and therefore contributes nothing
 * @param directionY        towards the source, y
 * @param directionZ        towards the source, z
 * @param positionX         where the light is, x; unused for a {@link LightKind#DIRECTIONAL} light
 * @param positionY         where the light is, y
 * @param positionZ         where the light is, z
 * @param red               red component of the light's colour, in [0,1]; this is the light's
 *                          <b>diffuse</b> colour, the one that lights the body of a surface
 * @param green             green component, in [0,1]
 * @param blue              blue component, in [0,1]
 * @param specularRed       red component of the light's <b>specular</b> colour, in [0,1]; the sheen a
 *                          surface throws is filtered by this rather than by the diffuse colour. A file
 *                          states one colour per lamp, and that colour filters both terms, so the
 *                          factories leave this equal to {@link #red()}; a host that knows a lamp sheens
 *                          differently says so with {@link #withSpecularColour(float, float, float)}
 * @param specularGreen     green component of the light's specular colour, in [0,1]
 * @param specularBlue      blue component of the light's specular colour, in [0,1]
 * @param range             distance at which the light has faded out, in scene units;
 *                          zero or less means it never fades with distance
 * @param innerAngleDegrees for a spot, the cone inside which it shines at full strength
 * @param outerAngleDegrees for a spot, the cone outside which it shines not at all
 * @param headMounted       whether the light rides with the camera instead of standing in the world;
 *                          only its direction is moved, so a head-mounted point or spot keeps its
 *                          position where the file put it
 */
public record Light(LightKind kind, float directionX, float directionY, float directionZ, float positionX,
        float positionY, float positionZ, float red, float green, float blue,
        float specularRed, float specularGreen, float specularBlue, float range,
        float innerAngleDegrees, float outerAngleDegrees, boolean headMounted) {

    public Light {
        kind = kind == null ? LightKind.DIRECTIONAL : kind;
        float length = (float) Math.sqrt(directionX * directionX + directionY * directionY
                + directionZ * directionZ);
        // A zero-length direction is not repaired into some "sensible" default: the light simply
        // contributes nothing, which is what the file said rather than what a reader guessed.
        if (length > 0.0f) {
            directionX /= length;
            directionY /= length;
            directionZ /= length;
        } else {
            directionX = directionY = directionZ = 0.0f;
        }
        red = clampColour(red);
        green = clampColour(green);
        blue = clampColour(blue);
        specularRed = clampColour(specularRed);
        specularGreen = clampColour(specularGreen);
        specularBlue = clampColour(specularBlue);
        range = Float.isFinite(range) && range > 0.0f ? range : 0.0f;
        outerAngleDegrees = clampAngle(outerAngleDegrees);
        innerAngleDegrees = Math.min(clampAngle(innerAngleDegrees), outerAngleDegrees);
    }

    /**
     * A light that stands in the world and brings one colour, which is what a file's lamps do: a
     * PLMXML light states a single colour, and that colour filters both the body of a surface and the
     * sheen it throws.
     */
    public Light(LightKind kind, float directionX, float directionY, float directionZ, float positionX,
            float positionY, float positionZ, float red, float green, float blue, float range,
            float innerAngleDegrees, float outerAngleDegrees) {
        this(kind, directionX, directionY, directionZ, positionX, positionY, positionZ, red, green, blue,
                red, green, blue, range, innerAngleDegrees, outerAngleDegrees, false);
    }

    /**
     * A light that stands in the world and does bring a sheen colour of its own. A PLMXML light
     * states one colour only, so this is for the hosts that know better.
     */
    public Light(LightKind kind, float directionX, float directionY, float directionZ, float positionX,
            float positionY, float positionZ, float red, float green, float blue,
            float specularRed, float specularGreen, float specularBlue, float range,
            float innerAngleDegrees, float outerAngleDegrees) {
        this(kind, directionX, directionY, directionZ, positionX, positionY, positionZ, red, green, blue,
                specularRed, specularGreen, specularBlue, range, innerAngleDegrees, outerAngleDegrees,
                false);
    }

    /** Light from infinitely far away, in the direction that points towards its source. */
    public static Light directional(float towardsLightX, float towardsLightY, float towardsLightZ,
            float red, float green, float blue) {
        return new Light(LightKind.DIRECTIONAL, towardsLightX, towardsLightY, towardsLightZ,
                0.0f, 0.0f, 0.0f, red, green, blue, 0.0f, 0.0f, 180.0f);
    }

    /**
     * Light from infinitely far away that rides with the camera: the direction is the way it points
     * when the camera looks straight ahead, and it is turned with the view from then on.
     */
    public static Light headMountedDirectional(float towardsLightX, float towardsLightY,
            float towardsLightZ, float red, float green, float blue) {
        return directional(towardsLightX, towardsLightY, towardsLightZ, red, green, blue).withHeadMounted(true);
    }

    /** Light from a point, spreading in every direction, faded out at {@code range}. */
    public static Light point(float x, float y, float z, float red, float green, float blue, float range) {
        return new Light(LightKind.POINT, 0.0f, 0.0f, 0.0f, x, y, z, red, green, blue, range, 0.0f, 180.0f);
    }

    /**
     * Light from a point inside a cone.
     *
     * <p>{@code towardsLightX/Y/Z} is the cone's axis in this type's convention, pointing back towards
     * the lamp. A file that states the way the lamp <i>shines</i> — which is what a PLMXML
     * {@code PositionalLight} does — has to be negated before it gets here.</p>
     *
     * @param range             distance at which the light has faded out, in scene units
     * @param innerAngleDegrees half-angle of the fully lit cone, measured from the axis
     * @param outerAngleDegrees half-angle of the cone outside which the light does nothing
     */
    public static Light spot(float x, float y, float z, float towardsLightX, float towardsLightY,
            float towardsLightZ, float red, float green, float blue, float range, float innerAngleDegrees,
            float outerAngleDegrees) {
        return new Light(LightKind.SPOT, towardsLightX, towardsLightY, towardsLightZ, x, y, z, red, green,
                blue, range, innerAngleDegrees, outerAngleDegrees);
    }

    /** Whether this light has a position the renderer should measure a distance from. */
    public boolean isLocal() {
        return kind.isLocal();
    }

    /** The same light, with the camera-riding flag set as asked. */
    public Light withHeadMounted(boolean value) {
        return new Light(kind, directionX, directionY, directionZ, positionX, positionY, positionZ,
                red, green, blue, specularRed, specularGreen, specularBlue, range, innerAngleDegrees,
                outerAngleDegrees, value);
    }

    /** The same light, with the sheen colour it brings set as asked. */
    public Light withSpecularColour(float red, float green, float blue) {
        return new Light(kind, directionX, directionY, directionZ, positionX, positionY, positionZ,
                this.red, this.green, this.blue, red, green, blue, range, innerAngleDegrees,
                outerAngleDegrees, headMounted);
    }

    private static float clampColour(float value) {
        if (!Float.isFinite(value) || value < 0.0f) {
            return 0.0f;
        }
        return value > 1.0f ? 1.0f : value;
    }

    private static float clampAngle(float value) {
        if (!Float.isFinite(value) || value < 0.0f) {
            return 0.0f;
        }
        return value > 180.0f ? 180.0f : value;
    }
}
