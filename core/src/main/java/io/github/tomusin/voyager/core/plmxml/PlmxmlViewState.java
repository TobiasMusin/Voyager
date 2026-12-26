package io.github.tomusin.voyager.core.plmxml;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import io.github.tomusin.voyager.core.Light;
import io.github.tomusin.voyager.core.LightKind;
import io.github.tomusin.voyager.core.hub.RenderScene;
import io.github.tomusin.voyager.core.render.CameraPose;
import io.github.tomusin.voyager.core.render.Projection;

/**
 * Was Voyager zusätzlich in die Strukturdatei schreibt, damit dasselbe Bild
 * wieder aufgeht: die eigene Kamera, die eigenen Lampen, die eigene
 * Blickrichtung und die beiden Kennungen des Wirts.
 *
 * <p>Alles davon reist in {@code UserValue}-Einträgen, deren Titel mit
 * {@code voyager:} beginnt. Die Strukturdatei kennt diese Titel nicht und muss
 * sie nicht kennen: Sie sind ganz normale benannte Werte, deshalb braucht es
 * keine eigene Schemaerweiterung und keine fremde Datei.
 *
 * <p>Beim Lesen gilt: Ein Eintrag, den Voyager nicht selbst geschrieben hat,
 * wird nie weggeworfen. {@link #applyTo} überschreibt nur die eigenen Titel.
 *
 * @param hostId       die Kennung, unter der der Wirt das Teil anspricht
 * @param pathId       die Kennung, die der Wirt für den Pfad durch den Baum vergibt
 * @param pose         die Kamera, wie Voyager sie meint
 * @param projection   die Projektion dazu
 * @param lights       die Lampen, die Voyager gesetzt hat
 * @param upAxis       die Blickrichtung, die Voyager als oben annimmt
 * @param displayStyle der Anzeigestil, den der Wirt als Namen mitgibt
 */
public record PlmxmlViewState(
        String hostId,
        String pathId,
        CameraPose pose,
        Projection projection,
        List<Light> lights,
        RenderScene.UpAxis upAxis,
        String displayStyle) {

    /** Titel der eigenen Werte in der Datei. */
    public static final String HOST_ID = "voyager:hostId";
    public static final String PATH_ID = "voyager:pathId";
    public static final String CAMERA = "voyager:camera";
    public static final String LIGHTS = "voyager:lights";
    public static final String UP_AXIS = "voyager:upAxis";
    public static final String DISPLAY_STYLE = "voyager:displayStyle";

    public PlmxmlViewState {
        lights = lights == null ? List.of() : List.copyOf(lights);
    }

    public static PlmxmlViewState empty() {
        return new PlmxmlViewState(null, null, null, null, List.of(), null, null);
    }

    /**
     * @return true, wenn dieser Zustand nichts enthält, also auch nichts in die
     *         Datei geschrieben werden muss
     */
    public boolean isEmpty() {
        return hostId == null && pathId == null && pose == null && projection == null
                && lights.isEmpty() && upAxis == null && displayStyle == null;
    }

    /**
     * Liest die eigenen Werte aus einem Element. Fehlende Titel sind kein
     * Fehler: Ein Element ohne diese Werte hat einfach keinen gespeicherten
     * Zustand.
     */
    public static PlmxmlViewState read(PlmxmlElement element) {
        Map<String, String> values = new LinkedHashMap<>();
        for (PlmxmlElement value : element.userValues()) {
            // Der erste Eintrag gewinnt; Voyager schreibt jeden Titel genau einmal.
            values.putIfAbsent(value.attribute("title").orElse(""),
                    value.attribute("value").orElse(""));
        }
        CameraPose pose = null;
        Projection projection = null;
        String camera = values.get(CAMERA);
        if (camera != null && !camera.isBlank()) {
            Map<String, String> fields = parseFields(camera);
            // Eine Distanz von null oder weniger ist als Ansicht sinnlos; 1 steht für
            // "in der Datei stand nichts Brauchbares".
            float distance = floatField(fields, "distance", 1.0f);
            pose = new CameraPose(
                    floatField(fields, "pivotX", 0.0f),
                    floatField(fields, "pivotY", 0.0f),
                    floatField(fields, "pivotZ", 0.0f),
                    distance > 0.0f ? distance : 1.0f,
                    floatField(fields, "rotationX", CameraPose.DEFAULT_ROTATION_X),
                    floatField(fields, "rotationY", CameraPose.DEFAULT_ROTATION_Y),
                    // Eine Ansicht ohne diesen Titel wurde vor dem Roll gespeichert - oder von einem
                    // Betrachter gefahren, der keinen Roll haben kann. Beides heißt: kein Roll.
                    floatField(fields, "rotationZ", 0.0f));
            projection = readProjection(fields);
        }
        String lights = values.get(LIGHTS);
        return new PlmxmlViewState(
                values.get(HOST_ID),
                values.get(PATH_ID),
                pose,
                projection,
                lights == null ? List.of() : readLights(lights),
                readUpAxis(values.get(UP_AXIS)),
                values.get(DISPLAY_STYLE));
    }

    /**
     * Schreibt die eigenen Werte in ein Element und lässt alles andere, also
     * jeden fremden Titel und jedes fremde Attribut, unangetastet.
     */
    public PlmxmlElement applyTo(PlmxmlElement element) {
        if (hostId != null) {
            element = element.withUserValue(HOST_ID, hostId);
        }
        if (pathId != null) {
            element = element.withUserValue(PATH_ID, pathId);
        }
        if (pose != null) {
            element = element.withUserValue(CAMERA, writeCamera(pose, projection));
        } else if (projection != null) {
            element = element.withUserValue(CAMERA, writeCamera(null, projection));
        }
        if (!lights.isEmpty()) {
            element = element.withUserValue(LIGHTS, writeLights(lights));
        }
        if (upAxis != null) {
            element = element.withUserValue(UP_AXIS, upAxis.name());
        }
        if (displayStyle != null) {
            element = element.withUserValue(DISPLAY_STYLE, displayStyle);
        }
        return element;
    }

    // ---------------------------------------------------------------- Kamera

    private static Projection readProjection(Map<String, String> fields) {
        String kind = fields.get("projection");
        if (kind == null) {
            return null;
        }
        return switch (kind) {
            // Die Datei hält den Öffnungswinkel in Bogenmaß, Voyager rechnet mit Grad.
            case "perspective" -> Projection.perspective(
                    (float) Math.toDegrees(floatField(fields, "fov", 0.698_131_7f)));
            case "orthographic" -> Projection.orthographic(floatField(fields, "viewHeight", 100.0f));
            default -> throw new PlmxmlParseException(
                    "Unbekannte Projektion \"" + kind + "\" in \"" + fields + "\".");
        };
    }

    private static String writeCamera(CameraPose pose, Projection projection) {
        StringBuilder out = new StringBuilder();
        if (pose != null) {
            append(out, "pivotX", pose.pivotX());
            append(out, "pivotY", pose.pivotY());
            append(out, "pivotZ", pose.pivotZ());
            append(out, "distance", pose.distance());
            append(out, "rotationX", pose.rotationX());
            append(out, "rotationY", pose.rotationY());
            // Ein Roll von null ist die Regel, nicht die Ausnahme: jede vom Betrachter gefahrene
            // Ansicht hat keinen. Ihn nur bei Abweichung zu schreiben hält alte Dateien unverändert.
            if (pose.rotationZ() != 0.0f) {
                append(out, "rotationZ", pose.rotationZ());
            }
        }
        if (projection instanceof Projection.Perspective perspective) {
            append(out, "projection", "perspective");
            // Hier wird aus Grad Bogenmaß, damit die Datei ihre eigene Einheit behält.
            append(out, "fov", (float) Math.toRadians(perspective.fovDegrees()));
        } else if (projection instanceof Projection.Orthographic orthographic) {
            append(out, "projection", "orthographic");
            append(out, "viewHeight", orthographic.viewHeight());
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- Lampen

    private static List<Light> readLights(String text) {
        List<Light> lights = new ArrayList<>();
        for (String entry : splitOn(text, '|')) {
            if (entry.isBlank()) {
                continue;
            }
            lights.add(readLight(parseFields(entry)));
        }
        return lights;
    }

    private static Light readLight(Map<String, String> fields) {
        float[] color = floatArrayField(fields, "color", 3, new float[] {1.0f, 1.0f, 1.0f});
        // Eine Lampe ohne specColor sheint in ihrer eigenen Farbe -- so liest sich jede alte Datei,
        // und genau so handhabt es das Original: eine Lampe trägt genau eine Farbe.
        float[] specColor = floatArrayField(fields, "specColor", 3, color.clone());
        String kind = fields.get("kind");
        return switch (kind == null ? "" : kind) {
            case "directional" -> {
                // direction zeigt bei Voyager immer zum Leuchtkörper zurück. Eine
                // PLMXML-DirectionalLight meint dasselbe; eine PositionalLight meint
                // die Gegenrichtung und muss vor diesem Format negiert werden.
                float[] dir = floatArrayField(fields, "dir", 3, new float[] {0.0f, 0.0f, 1.0f});
                Light light = Light.directional(dir[0], dir[1], dir[2], color[0], color[1], color[2])
                        .withSpecularColour(specColor[0], specColor[1], specColor[2]);
                yield booleanField(fields, "head", false) ? light.withHeadMounted(true) : light;
            }
            case "point" -> {
                float[] pos = floatArrayField(fields, "pos", 3, new float[3]);
                Light light = Light.point(pos[0], pos[1], pos[2], color[0], color[1], color[2],
                        floatField(fields, "range", 0.0f))
                        .withSpecularColour(specColor[0], specColor[1], specColor[2]);
                yield booleanField(fields, "head", false) ? light.withHeadMounted(true) : light;
            }
            case "spot" -> {
                float[] pos = floatArrayField(fields, "pos", 3, new float[3]);
                float[] dir = floatArrayField(fields, "dir", 3, new float[] {0.0f, 0.0f, -1.0f});
                Light light = Light.spot(pos[0], pos[1], pos[2], dir[0], dir[1], dir[2],
                        color[0], color[1], color[2],
                        floatField(fields, "range", 0.0f),
                        floatField(fields, "innerAngle", 30.0f),
                        floatField(fields, "outerAngle", 45.0f))
                        .withSpecularColour(specColor[0], specColor[1], specColor[2]);
                yield booleanField(fields, "head", false) ? light.withHeadMounted(true) : light;
            }
            default -> throw new PlmxmlParseException("Unbekannte Lampenart \"" + kind + "\".");
        };
    }

    private static String writeLights(List<Light> lights) {
        StringBuilder out = new StringBuilder();
        for (Light light : lights) {
            if (!out.isEmpty()) {
                out.append('|');
            }
            append(out, "kind", switch (light.kind()) {
                case DIRECTIONAL -> "directional";
                case POINT -> "point";
                case SPOT -> "spot";
            });
            if (light.kind() != LightKind.POINT) {
                append(out, "dir", light.directionX(), light.directionY(), light.directionZ());
            }
            if (light.kind() != LightKind.DIRECTIONAL) {
                append(out, "pos", light.positionX(), light.positionY(), light.positionZ());
            }
            append(out, "color", light.red(), light.green(), light.blue());
            // Nur bei Abweichung schreiben: eine Lampe sheint in ihrer eigenen Farbe, das ist der
            // Normalfall, und alte Dateien bleiben unverändert lesbar.
            if (light.specularRed() != light.red() || light.specularGreen() != light.green()
                    || light.specularBlue() != light.blue()) {
                append(out, "specColor", light.specularRed(), light.specularGreen(),
                        light.specularBlue());
            }
            // Nur bei Abweichung schreiben: alte Dateien bleiben unverändert lesbar.
            if (light.headMounted()) {
                append(out, "head", "true");
            }
            if (light.kind() != LightKind.DIRECTIONAL) {
                append(out, "range", light.range());
            }
            if (light.kind() == LightKind.SPOT) {
                append(out, "innerAngle", light.innerAngleDegrees());
                append(out, "outerAngle", light.outerAngleDegrees());
            }
        }
        return out.toString();
    }

    // ------------------------------------------------------- Zahlenwerte lesen

    private static Map<String, String> parseFields(String text) {
        Map<String, String> fields = new LinkedHashMap<>();
        for (String entry : splitOn(text, ';')) {
            if (entry.isBlank()) {
                continue;
            }
            int equals = entry.indexOf('=');
            if (equals < 0) {
                throw new PlmxmlParseException("In \"" + text + "\" fehlt ein \"=\" in \""
                        + entry + "\".");
            }
            fields.put(entry.substring(0, equals).trim(), entry.substring(equals + 1).trim());
        }
        return fields;
    }

    private static List<String> splitOn(String text, char separator) {
        List<String> parts = new ArrayList<>();
        int start = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == separator) {
                parts.add(text.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(text.substring(start));
        return parts;
    }

    private static float floatField(Map<String, String> fields, String name, float fallback) {
        String value = fields.get(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        try {
            return Float.parseFloat(value);
        } catch (NumberFormatException e) {
            throw new PlmxmlParseException("Der Wert \"" + value + "\" für \"" + name
                    + "\" ist keine Zahl.");
        }
    }

    private static float[] floatArrayField(Map<String, String> fields, String name, int count,
            float[] fallback) {
        String value = fields.get(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String[] parts = value.trim().split("\\s*,\\s*");
        if (parts.length != count) {
            throw new PlmxmlParseException("Für \"" + name + "\" werden " + count
                    + " Zahlen erwartet, gefunden: \"" + value + "\".");
        }
        float[] out = new float[count];
        for (int i = 0; i < count; i++) {
            try {
                out[i] = Float.parseFloat(parts[i]);
            } catch (NumberFormatException e) {
                throw new PlmxmlParseException("Der Wert \"" + parts[i] + "\" für \"" + name
                        + "\" ist keine Zahl.");
            }
        }
        return out;
    }

    private static RenderScene.UpAxis readUpAxis(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return RenderScene.UpAxis.valueOf(value.trim());
        } catch (IllegalArgumentException e) {
            throw new PlmxmlParseException("Unbekannte Blickrichtung \"" + value + "\"; erwartet ist eine von "
                    + java.util.Arrays.toString(RenderScene.UpAxis.values()) + ".");
        }
    }

    private static boolean booleanField(Map<String, String> fields, String name, boolean fallback) {
        String value = fields.get(name);
        if (value == null || value.isBlank()) {
            return fallback;
        }
        String trimmed = value.trim();
        if ("true".equalsIgnoreCase(trimmed)) {
            return true;
        }
        if ("false".equalsIgnoreCase(trimmed)) {
            return false;
        }
        throw new PlmxmlParseException("Feld \"" + name + "\" erwartet \"true\" oder \"false\", war \""
                + value + "\".");
    }

    private static void append(StringBuilder out, String name, float... values) {
        if (!out.isEmpty() && out.charAt(out.length() - 1) != '|' && out.charAt(out.length() - 1) != ';') {
            out.append(';');
        }
        out.append(name).append('=');
        for (int i = 0; i < values.length; i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(PlmxmlTransforms.real(values[i]));
        }
    }

    private static void append(StringBuilder out, String name, String value) {
        if (!out.isEmpty() && out.charAt(out.length() - 1) != '|' && out.charAt(out.length() - 1) != ';') {
            out.append(';');
        }
        out.append(name).append('=').append(value);
    }
}
