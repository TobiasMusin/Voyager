package io.github.tomusin.voyager.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/**
 * What a light guarantees about its own numbers.
 *
 * <p>The shader uses these floats without checking them, so the checks live here: a direction that is
 * not unit length changes how bright a surface is, an out-of-range colour clips to white, and a spot
 * whose inner cone is wider than its outer one would divide by a negative number in the shader's
 * ramp. A file is allowed to state all of those, so the type repairs them on the way in.</p>
 */
class LightTest {

    @Test
    void aDirectionIsNormalisedSoBrightnessDoesNotDependOnHowTheFileWroteIt() {
        Light light = Light.directional(0.0f, 0.0f, 5.0f, 1.0f, 1.0f, 1.0f);
        assertEquals(0.0f, light.directionX(), 1e-6f);
        assertEquals(0.0f, light.directionY(), 1e-6f);
        assertEquals(1.0f, light.directionZ(), 1e-6f);
    }

    @Test
    void aDirectionOfZeroStaysZeroAndTheLightContributesNothing() {
        Light light = new Light(LightKind.DIRECTIONAL, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                1.0f, 1.0f, 1.0f, 0.0f, 0.0f, 180.0f);
        assertEquals(0.0f, light.directionX());
        assertEquals(0.0f, light.directionY());
        assertEquals(0.0f, light.directionZ());
    }

    @Test
    void coloursOutsideZeroToOneAreClippedRatherThanPassedThrough() {
        Light light = new Light(LightKind.DIRECTIONAL, 1.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f,
                -3.0f, 7.0f, Float.NaN, 0.0f, 0.0f, 180.0f);
        assertEquals(0.0f, light.red());
        assertEquals(1.0f, light.green());
        assertEquals(0.0f, light.blue(), "a NaN colour is no colour at all");
    }

    @Test
    void aRangeIsEitherPositiveAndFiniteOrZeroMeaningItNeverFades() {
        assertEquals(0.0f, Light.point(0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, -5.0f).range());
        assertEquals(0.0f, Light.point(0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, Float.POSITIVE_INFINITY).range());
        assertEquals(25.0f, Light.point(0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 1.0f, 25.0f).range());
    }

    @Test
    void aSpotNeverEndsWithAnInnerConeWiderThanItsOuterOne() {
        Light turned = Light.spot(0.0f, 0.0f, 0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 1.0f, 1.0f, 0.0f,
                120.0f, 40.0f);
        assertEquals(40.0f, turned.outerAngleDegrees());
        assertEquals(40.0f, turned.innerAngleDegrees(),
                "an inner cone wider than the outer one would invert the shader's ramp");

        Light huge = Light.spot(0.0f, 0.0f, 0.0f, 0.0f, -1.0f, 0.0f, 1.0f, 1.0f, 1.0f, 0.0f,
                500.0f, 500.0f);
        assertEquals(180.0f, huge.outerAngleDegrees());
        assertEquals(180.0f, huge.innerAngleDegrees());
    }

    @Test
    void onlyTheLightsWithAPositionAreMeasuredForDistance() {
        assertFalse(Light.directional(0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f).isLocal());
        assertTrue(Light.point(1.0f, 2.0f, 3.0f, 1.0f, 1.0f, 1.0f, 10.0f).isLocal());
        assertTrue(Light.spot(1.0f, 2.0f, 3.0f, 0.0f, -1.0f, 0.0f, 1.0f, 1.0f, 1.0f, 10.0f, 20.0f, 30.0f)
                .isLocal());
    }

    @Test
    void aHeadMountedLightRidesWithTheCameraRatherThanStandingInTheWorld() {
        Light worldFixed = Light.directional(-1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f);
        assertFalse(worldFixed.headMounted(), "a light is fixed to the world unless a host says otherwise");

        Light head = Light.headMountedDirectional(-1.0f, 1.0f, 1.0f, 1.0f, 1.0f, 1.0f);
        assertTrue(head.headMounted());
        assertEquals(worldFixed.directionX(), head.directionX(), 1e-6f,
                "riding with the camera must not change the direction the host gave");
        assertEquals(worldFixed.red(), head.red(), 1e-6f);

        Light turned = worldFixed.withHeadMounted(true);
        assertTrue(turned.headMounted());
        assertEquals(head.directionX(), turned.directionX(), 1e-6f);
        assertEquals(head.directionY(), turned.directionY(), 1e-6f);
        assertEquals(head.directionZ(), turned.directionZ(), 1e-6f);

        Light back = head.withHeadMounted(false);
        assertFalse(back.headMounted());
        assertEquals(head.directionX(), back.directionX(), 1e-6f);
    }

    @Test
    void aLightSheensInItsOwnColourUnlessAHostSaysOtherwise() {
        // A PLMXML light states a single colour, and the original applies that one colour to both the
        // body of a surface and the sheen it throws. The split exists so a host can do better, not so a
        // plain lamp loses its highlight.
        Light light = Light.directional(-1.0f, 1.0f, 1.0f, 0.4f, 0.5f, 0.6f);
        assertEquals(0.4f, light.specularRed(), 1e-6f);
        assertEquals(0.5f, light.specularGreen(), 1e-6f);
        assertEquals(0.6f, light.specularBlue(), 1e-6f,
                "a lamp with no sheen colour of its own sheens in the colour it was given");

        Light sheen = light.withSpecularColour(0.25f, 0.5f, -1.0f);
        assertEquals(0.25f, sheen.specularRed(), 1e-6f);
        assertEquals(0.5f, sheen.specularGreen(), 1e-6f);
        assertEquals(0.0f, sheen.specularBlue(), "the specular colour is clipped like the diffuse one");
        assertEquals(0.4f, sheen.red(), 1e-6f, "setting the sheen colour leaves the light's colour alone");
        assertEquals(sheen.directionX(), light.directionX(), 1e-6f);

        Light head = Light.headMountedDirectional(-1.0f, 1.0f, 1.0f, 0.4f, 0.5f, 0.6f)
                .withSpecularColour(1.0f, 1.0f, 1.0f);
        assertEquals(1.0f, head.withHeadMounted(false).specularRed(), 1e-6f,
                "changing the camera-riding flag must not drop the sheen colour");
        assertEquals(0.4f, Light.headMountedDirectional(-1.0f, 1.0f, 1.0f, 0.4f, 0.5f, 0.6f)
                .specularRed(), 1e-6f, "a head-mounted lamp sheens in its own colour too");
    }

    @Test
    void aSpotKeepsTheDirectionItWasGivenWhichIsTowardsTheLamp() {
        // The cone axis is stored in this type's convention, pointing back at the lamp. A file that
        // states the way the lamp shines - which is what a positional light does - is negated by the
        // reader on the way in, not here.
        Light lampAbovePointingDown = Light.spot(0.0f, 100.0f, 0.0f, 0.0f, 1.0f, 0.0f, 1.0f, 1.0f, 1.0f,
                0.0f, 20.0f, 30.0f);
        assertEquals(1.0f, lampAbovePointingDown.directionY(), 1e-6f,
                "the axis points from the scene back up to the lamp, so the cone opens downwards");
        assertEquals(100.0f, lampAbovePointingDown.positionY());
    }
}
