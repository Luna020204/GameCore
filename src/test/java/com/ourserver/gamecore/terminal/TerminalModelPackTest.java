package com.ourserver.gamecore.terminal;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The slabbyte resource pack as Minecraft 26.3 reads it: every file parses, every texture a model
 * names exists, the barrel item definition falls back to the vanilla barrel, the minimal body stays
 * simple, the neon layer holds only the letters and the LED, and the Blockbench sources match.
 */
class TerminalModelPackTest {

    private static final Path PACK = Path.of("resourcepacks/slabbyte");
    private static final Path MODELS = PACK.resolve("assets/slabbyte/models/item");
    private static final Path BODY = MODELS.resolve("sell_terminal_mk1.json");
    private static final Path ITEM = PACK.resolve("assets/minecraft/items/barrel.json");
    private static final Path SOURCES = Path.of("resourcepacks/source");
    private static final List<String> FACES = List.of("north", "east", "south", "west", "up", "down");

    private static JsonObject json(Path path) throws IOException {
        return JsonParser.parseString(Files.readString(path)).getAsJsonObject();
    }

    private static double[] numbers(JsonArray array) {
        double[] values = new double[array.size()];
        for (int i = 0; i < values.length; i++) {
            values[i] = array.get(i).getAsDouble();
        }
        return values;
    }

    private static BufferedImage texture(String id) throws IOException {
        return ImageIO.read(PACK.resolve("assets/slabbyte/textures/" + id.substring("slabbyte:".length()) + ".png").toFile());
    }

    private static Path neonModel(TerminalNeon.Display display) throws IOException {
        JsonObject item = json(ITEM).getAsJsonObject("model");
        for (JsonElement entry : item.getAsJsonArray("cases")) {
            if (entry.getAsJsonObject().get("when").getAsString().equals(display.modelKey())) {
                String path = entry.getAsJsonObject().getAsJsonObject("model").get("model").getAsString();
                return MODELS.resolve(path.substring("slabbyte:item/".length()) + ".json");
            }
        }
        throw new AssertionError("no model for " + display);
    }

    private static JsonObject element(JsonObject model, String name) {
        for (JsonElement entry : model.getAsJsonArray("elements")) {
            if (entry.getAsJsonObject().get("name").getAsString().equals(name)) {
                return entry.getAsJsonObject();
            }
        }
        throw new AssertionError("no element " + name);
    }

    @Test
    void thePackIsForMinecraft26Point3() throws IOException {
        JsonObject pack = json(PACK.resolve("pack.mcmeta")).getAsJsonObject("pack");

        assertEquals(97, pack.get("min_format").getAsInt(), "26.3's resource pack format");
        assertEquals(97, pack.get("max_format").getAsInt());
    }

    @Test
    void onlyTheBarrelItemDefinitionLeavesTheSlabbyteNamespace() throws IOException {
        Path assets = PACK.resolve("assets");
        try (Stream<Path> files = Files.walk(assets)) {
            for (Path file : files.filter(Files::isRegularFile).toList()) {
                String relative = assets.relativize(file).toString().replace('\\', '/');
                assertTrue(relative.startsWith("slabbyte/") || relative.equals("minecraft/items/barrel.json"), relative);
            }
        }
    }

    @Test
    void theBarrelItemOnlyChangesForTheTerminalKeysAndOtherwiseStaysVanilla() throws IOException {
        JsonObject model = json(ITEM).getAsJsonObject("model");

        assertEquals("minecraft:select", model.get("type").getAsString());
        assertEquals("minecraft:custom_model_data", model.get("property").getAsString());
        assertEquals(0, model.get("index").getAsInt());
        java.util.Map<String, String> cases = new java.util.HashMap<>();
        for (JsonElement entry : model.getAsJsonArray("cases")) {
            cases.put(entry.getAsJsonObject().get("when").getAsString(),
                    entry.getAsJsonObject().getAsJsonObject("model").get("model").getAsString());
        }
        assertEquals(1 + TerminalNeon.Display.values().length, cases.size());
        assertEquals("slabbyte:item/sell_terminal_mk1", cases.get(TerminalModel.MODEL_KEY), "the body keeps its key");
        for (TerminalNeon.Display display : TerminalNeon.Display.values()) {
            String path = cases.get(display.modelKey());
            assertTrue(path != null && path.startsWith("slabbyte:item/sell_terminal_mk1_neon"), display.name());
            assertTrue(Files.exists(MODELS.resolve(path.substring("slabbyte:item/".length()) + ".json")), path);
        }
        assertEquals("minecraft:block/barrel", model.getAsJsonObject("fallback").get("model").getAsString(),
                "plain barrels and players without the pack");
    }
    @Test
    void everyTextureExistsAndTheBodyUsesFewQuietColours() throws IOException {
        Set<Integer> bodyColours = new HashSet<>();
        List<Path> models = new java.util.ArrayList<>(List.of(BODY));
        for (TerminalNeon.Display display : TerminalNeon.Display.values()) {
            models.add(neonModel(display));
        }
        for (Path model : models) {
            JsonObject textures = json(model).getAsJsonObject("textures");
            for (String key : textures.keySet()) {
                String id = textures.get(key).getAsString();
                assertTrue(id.startsWith("slabbyte:block/sell_terminal_mk1/"), id);
                BufferedImage image = texture(id);
                assertEquals(image.getWidth(), image.getHeight(), id);
                if (model == BODY) {
                    assertEquals(16, image.getWidth(), id);
                    for (int x = 0; x < 16; x++) {
                        for (int y = 0; y < 16; y++) {
                            bodyColours.add(image.getRGB(x, y));
                        }
                    }
                }
            }
        }
        assertTrue(json(BODY).getAsJsonObject("textures").size() <= 7, "a handful of textures");
        assertTrue(bodyColours.size() <= 14, "metal greys and dark glass only: " + bodyColours.size());
        for (int argb : bodyColours) {
            int r = (argb >> 16) & 0xFF, g = (argb >> 8) & 0xFF, b = argb & 0xFF;
            assertTrue(Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) < 40,
                    "the body has no strong colour, so only the neon stands out: " + Integer.toHexString(argb));
        }
    }

    @ParameterizedTest
    @EnumSource(TerminalNeon.Display.class)
    void eachScreenIsItsWordInItsOwnColourInsideTheScreen(TerminalNeon.Display display) throws IOException {
        JsonObject model = json(neonModel(display));
        BufferedImage neon = texture(model.getAsJsonObject("textures").get("neon_" + display.name().toLowerCase(java.util.Locale.ROOT)).getAsString());
        assertEquals(32, neon.getWidth(), "twice the detail, so the letters stay sharp");
        // The letter pane shows texels 0-21 x 0-8 (uv 0,0 to 11,4.5); the LED is at 25-28.
        double[] uv = numbers(element(model, "letters").getAsJsonObject("faces").getAsJsonObject("south").getAsJsonArray("uv"));
        assertEquals(List.of(0.0, 0.0, 11.0, 4.5), List.of(uv[0], uv[1], uv[2], uv[3]));
        int letters = 0;
        int halo = 0;
        int minX = 32, maxX = -1;
        for (int x = 0; x < 32; x++) {
            for (int y = 0; y < 32; y++) {
                int argb = neon.getRGB(x, y);
                int alpha = argb >>> 24;
                boolean led = x >= 25 && x <= 28 && y >= 25 && y <= 28;
                if (alpha == 0 || led) {
                    continue;
                }
                assertTrue(x <= 21 && y <= 8, display + ": a pixel outside the screen at " + x + "," + y);
                assertEquals(display.rgb(), argb & 0xFFFFFF, display + " has one colour, halo included");
                if (alpha == 255) {
                    letters++;
                    minX = Math.min(minX, x);
                    maxX = Math.max(maxX, x);
                } else {
                    halo++;
                }
            }
        }
        assertTrue(letters >= 30, display + ": " + letters + " letter pixels");
        assertTrue(halo > letters / 2, display + ": a soft halo around the strokes");
        assertTrue(minX >= 1 && maxX <= 20, display + ": the halo fits on both sides");
        assertTrue(Math.abs((minX - 1) - (20 - maxX)) <= 1, display + ": centred on the screen");
        int green = 0;
        for (int x = 25; x <= 28; x++) {
            for (int y = 25; y <= 28; y++) {
                if (neon.getRGB(x, y) >>> 24 == 255) {
                    green++;
                }
            }
        }
        assertEquals(4, green, "the same LED on every screen");
    }

    @Test
    void sellKeepsItsFourLettersAndSoldIsRed() throws IOException {
        assertEquals(0xFF4545, TerminalNeon.Display.SOLD.rgb());
        assertTrue(Files.exists(MODELS.resolve("sell_terminal_mk1_neon.json")), "the first neon model name is kept for SELL");
    }
    @Test
    void theBodyIsSimpleAndCoversTheWholeBarrel() throws IOException {
        JsonObject body = json(BODY);
        JsonArray elements = body.getAsJsonArray("elements");
        assertTrue(elements.size() <= 10, elements.size() + " elements: minimal");
        Set<String> textures = body.getAsJsonObject("textures").keySet();
        for (JsonElement entry : elements) {
            JsonObject element = entry.getAsJsonObject();
            String name = element.get("name").getAsString();
            double[] from = numbers(element.getAsJsonArray("from"));
            double[] to = numbers(element.getAsJsonArray("to"));
            for (int axis = 0; axis < 3; axis++) {
                assertTrue(from[axis] <= to[axis], name);
                assertTrue(from[axis] >= -0.3 && to[axis] <= 16.3, name + " sticks out: " + from[axis] + ".." + to[axis]);
            }
            for (String face : element.getAsJsonObject("faces").keySet()) {
                assertTrue(FACES.contains(face), name + " " + face);
                JsonObject f = element.getAsJsonObject("faces").getAsJsonObject(face);
                assertTrue(textures.contains(f.get("texture").getAsString().substring(1)), name + " " + face);
                for (double value : numbers(f.getAsJsonArray("uv"))) {
                    assertTrue(value >= 0 && value <= 16, name + " " + face);
                }
            }
        }
        JsonObject casing = element(body, "casing");
        assertEquals(List.of(0.0, 0.0, 0.0, 16.0, 16.0, 16.0), List.of(numbers(casing.getAsJsonArray("from"))[0],
                numbers(casing.getAsJsonArray("from"))[1], numbers(casing.getAsJsonArray("from"))[2],
                numbers(casing.getAsJsonArray("to"))[0], numbers(casing.getAsJsonArray("to"))[1], numbers(casing.getAsJsonArray("to"))[2]));
        assertEquals(Set.copyOf(FACES), casing.getAsJsonObject("faces").keySet(), "every side of the barrel is covered");
        assertTrue(TerminalModel.SCALE > 1.0f);
        for (String detail : List.of("screen", "intake", "led_bezel", "trim_nw", "trim_ne", "trim_sw", "trim_se")) {
            element(body, detail);
        }
    }

    @Test
    void theNeonLayerSitsJustInFrontOfTheScreenAndTheLed() throws IOException {
        JsonObject body = json(BODY);
        for (TerminalNeon.Display display : TerminalNeon.Display.values()) {
        JsonObject neon = json(neonModel(display));
        assertEquals(2, neon.getAsJsonArray("elements").size(), "only the letters and the LED");
        JsonObject letters = element(neon, "letters");
        JsonObject led = element(neon, "status_led");
        JsonObject screen = element(body, "screen");
        JsonObject bezel = element(body, "led_bezel");

        assertTrue(numbers(letters.getAsJsonArray("from"))[2] > numbers(screen.getAsJsonArray("to"))[2], "in front of the glass, not in it");
        assertTrue(numbers(led.getAsJsonArray("from"))[2] > numbers(bezel.getAsJsonArray("to"))[2]);
        assertTrue(numbers(letters.getAsJsonArray("from"))[0] >= numbers(screen.getAsJsonArray("from"))[0]
                && numbers(letters.getAsJsonArray("to"))[0] <= numbers(screen.getAsJsonArray("to"))[0], "within the screen's width");
        assertTrue(numbers(letters.getAsJsonArray("from"))[1] >= numbers(screen.getAsJsonArray("from"))[1]
                && numbers(letters.getAsJsonArray("to"))[1] <= numbers(screen.getAsJsonArray("to"))[1], "within the screen's height");
        for (JsonObject pane : List.of(letters, led)) {
            assertEquals(Set.of("south"), pane.getAsJsonObject("faces").keySet(), "a flat pane facing out of the front");
        }
        for (JsonElement entry : neon.getAsJsonArray("elements")) {
            assertFalse(entry.getAsJsonObject().has("light_emission"), "items ignore it; the plugin lights this layer");
        }
        }
    }

    @Test
    void theModelsHaveDisplaySettingsForHandsAndInventory() throws IOException {
        JsonObject display = json(BODY).getAsJsonObject("display");
        for (String context : List.of("gui", "ground", "fixed", "thirdperson_righthand", "firstperson_righthand")) {
            assertTrue(display.has(context), context);
        }
    }

    @Test
    void theBlockbenchSourcesMatchTheShippedModels() throws IOException {
        List<String> names = new java.util.ArrayList<>(List.of("sell_terminal_mk1"));
        for (TerminalNeon.Display display : TerminalNeon.Display.values()) {
            names.add(neonModel(display).getFileName().toString().replace(".json", ""));
        }
        for (String name : names) {
            JsonObject project = json(SOURCES.resolve(name + ".bbmodel"));
            JsonObject model = json(MODELS.resolve(name + ".json"));
            assertEquals("java_block", project.getAsJsonObject("meta").get("model_format").getAsString());
            assertEquals(model.getAsJsonArray("elements").size(), project.getAsJsonArray("elements").size(), name);
            for (JsonElement texture : project.getAsJsonArray("textures")) {
                assertTrue(texture.getAsJsonObject().get("source").getAsString().startsWith("data:image/png;base64,"));
            }
        }
        try (Stream<Path> files = Files.list(SOURCES)) {
            assertEquals(1 + TerminalNeon.Display.values().length, files.count(), "one source per model, none left over");
        }
    }
}
