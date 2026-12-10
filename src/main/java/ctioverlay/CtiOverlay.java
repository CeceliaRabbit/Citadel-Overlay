package ctioverlay;

import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import com.mojang.brigadier.arguments.StringArgumentType;
import java.util.Set;
import java.util.TreeSet;
import net.minecraft.commands.SharedSuggestionProvider;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.world.WorldRenderEvents;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.blaze3d.platform.InputConstants;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.resources.Identifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class CtiOverlay implements ClientModInitializer {
    static final Logger LOG = LoggerFactory.getLogger("cti-overlay");

    private static final class Config {
        boolean enabled = true;
        int range = 32;
        /** Group names are drawn only within this distance; icons out to range. */
        int textRange = 12;
        /** Also write material, health and age on markers within textRange. */
        boolean verbose;
        /** While true, the mod never clicks for you. */
        boolean combat;
        /** Last reinforcing mode the server announced. */
        boolean fortifying;
        /** Group name to "#rrggbb". */
        Map<String, String> colors = new HashMap<>();
        /** "#rrggbb" for groups not listed above; null gives each a colour from its name. */
        String defaultColor;
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path DIR = FabricLoader.getInstance().getConfigDir().resolve("cti-overlay");
    private static final Path CONFIG_FILE = DIR.resolve("config.json");

    private static Config config = new Config();
    private static String server;
    private static Store store;
    private static Connection db;
    private static boolean dbTried;
    private static int ticks;
    private static Frustum frustum;
    /** One thread for all database work, so it stays in order and off the game thread. */
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "cti-overlay-db");
        thread.setDaemon(true);
        return thread;
    });

    @Override
    public void onInitializeClient() {
        loadConfig();
        AutoCheck.fortifying = config.fortifying;

        KeyMapping toggle = key("key.cti-overlay.toggle");
        KeyMapping clear = key("key.cti-overlay.clear");
        KeyMapping verbose = key("key.cti-overlay.verbose");
        KeyMapping combat = key("key.cti-overlay.combat");
        ClientPlayConnectionEvents.JOIN.register((handler, sender, mc) -> AutoCheck.reset());

        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (toggle.consumeClick()) toggle();
            while (clear.consumeClick()) clear();
            while (verbose.consumeClick()) toggleVerbose();
            while (combat.consumeClick()) toggleCombat();
            AutoCheck.tick(mc, config.combat);
            if (++ticks % 40 == 0 && store != null && mc.level != null && mc.player != null) {
                BlockPos at = mc.player.blockPosition();
                store.keepOnly(dimension(mc), at.getX() >> 4, at.getZ() >> 4, columnRadius() + 2);
            }
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(mc -> {
            try {
                // Let queued writes finish before closing.
                IO.shutdown();
                if (!IO.awaitTermination(5, TimeUnit.SECONDS)) LOG.warn("Some readings were not saved");
                if (db != null) db.close();
            } catch (SQLException | InterruptedException e) {
                LOG.error("Could not close the database", e);
            }
        });
        WorldRenderEvents.BEFORE_TRANSLUCENT.register(CtiOverlay::draw);

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, access) -> dispatcher.register(
            ClientCommandManager.literal("ctio")
                .then(ClientCommandManager.literal("toggle").executes(c -> { toggle(); return 1; }))
                .then(ClientCommandManager.literal("clear")
                    .executes(c -> { clear(); return 1; })
                    // One number is a cube; three are the reach along x, y and z.
                    .then(ClientCommandManager.argument("x", IntegerArgumentType.integer(0, 100_000)).executes(c -> {
                        int r = IntegerArgumentType.getInteger(c, "x");
                        clearArea(r, r, r);
                        return 1;
                    }).then(ClientCommandManager.argument("y", IntegerArgumentType.integer(0, 100_000))
                        .then(ClientCommandManager.argument("z", IntegerArgumentType.integer(0, 100_000)).executes(c -> {
                            clearArea(IntegerArgumentType.getInteger(c, "x"), IntegerArgumentType.getInteger(c, "y"),
                                IntegerArgumentType.getInteger(c, "z"));
                            return 1;
                        })))))
                .then(ClientCommandManager.literal("undo").executes(c -> { undo(); return 1; }))
                .then(ClientCommandManager.literal("purge")
                    .executes(c -> {
                        say("This permanently deletes every marker AND the reply history for this server."
                            + " Type /ctio purge confirm to do it.");
                        return 1;
                    })
                    .then(ClientCommandManager.literal("confirm").executes(c -> { purge(); return 1; })))
                .then(ClientCommandManager.literal("range")
                    .then(ClientCommandManager.argument("blocks", IntegerArgumentType.integer(4, 128)).executes(c -> {
                        config.range = IntegerArgumentType.getInteger(c, "blocks");
                        saveConfig();
                        say("Range " + config.range + " blocks");
                        return 1;
                    })))
                .then(ClientCommandManager.literal("verbose").executes(c -> { toggleVerbose(); return 1; }))
                .then(ClientCommandManager.literal("combat").executes(c -> { toggleCombat(); return 1; }))
                .then(ClientCommandManager.literal("color")
                    .then(ClientCommandManager.argument("group", StringArgumentType.string())
                        .suggests((c, builder) -> SharedSuggestionProvider.suggest(knownGroups(), builder))
                        .then(ClientCommandManager.argument("color", StringArgumentType.greedyString())
                            .suggests((c, builder) -> SharedSuggestionProvider.suggest(colorSuggestions(), builder))
                            .executes(c -> {
                                setColor(StringArgumentType.getString(c, "group"),
                                    StringArgumentType.getString(c, "color").trim());
                                return 1;
                            }))))
                .then(ClientCommandManager.literal("textrange")
                    .then(ClientCommandManager.argument("blocks", IntegerArgumentType.integer(0, 128)).executes(c -> {
                        config.textRange = IntegerArgumentType.getInteger(c, "blocks");
                        saveConfig();
                        say("Group names within " + config.textRange + " blocks");
                        return 1;
                    })))));
    }

    /** Called with every system message the server sends, including ones other mods later hide. */
    public static void onServerMessage(Component message) {
        Minecraft mc = Minecraft.getInstance();
        Store current = store();
        if (current == null || mc.level == null) return;
        String line = ChatFormatting.stripFormatting(message.getString());
        AutoCheck.onServerLine(line);
        if (config.fortifying != AutoCheck.fortifying) {
            config.fortifying = AutoCheck.fortifying;
            saveConfig();
        }
        Reply reply = Reply.parse(line, hover(message));
        if (reply != null) current.apply(dimension(mc), reply, System.currentTimeMillis());
    }

    private static String hover(Component component) {
        if (component.getStyle().getHoverEvent() instanceof HoverEvent.ShowText text) return text.value().getString();
        for (Component sibling : component.getSiblings()) {
            String found = hover(sibling);
            if (found != null) return found;
        }
        return null;
    }

    /** The store for the connected server, or null in singleplayer and replays. */
    private static Store store() {
        ServerData data = Minecraft.getInstance().getCurrentServer();
        if (data == null) return null;
        String name = data.ip.toLowerCase().replaceAll("[^a-z0-9.-]", "_");
        if (!name.equals(server)) {
            server = name;
            store = new Store(database(), name, IO, Minecraft.getInstance());
        }
        return store;
    }

    private static Connection database() {
        if (!dbTried) {
            dbTried = true;
            try {
                db = Store.open(DIR.resolve("cti.db"));
            } catch (Exception e) {
                LOG.error("Could not open the database; readings will be lost on exit", e);
            }
        }
        return db;
    }

    public static void setFrustum(Frustum current) {
        frustum = current;
    }

    private static int columnRadius() {
        return (config.range >> 4) + 1;
    }

    private static String dimension(Minecraft mc) {
        return mc.level.dimension().identifier().toString();
    }

    private static final int FULL_BRIGHT = 0xF000F0;
    /** Citadel reinforcement name to the texture of the item that makes it. */
    private static final Map<String, Identifier> ICONS = Map.of(
        "Stone", texture("block/stone"),
        "Netherbrick", texture("item/nether_brick"),
        "Iron", texture("item/iron_ingot"),
        "Gold", texture("item/gold_ingot"),
        "Diamond", texture("item/diamond"),
        "GildedBlackstone", texture("block/gilded_blackstone"),
        "Bedrock", texture("block/bedrock"));

    private static Identifier texture(String path) {
        return Identifier.withDefaultNamespace("textures/" + path + ".png");
    }

    private record Icon(Matrix4f face, int tint) {}

    /** A line of text to draw, with the transform of the face it belongs to. */
    private record Words(Matrix4f face, String text, float y, float maxScale, int rgb) {}

    /**
     * Paints an icon, and nearby a group name, just outside each face turned towards the camera.
     * Both are depth tested, so faces against other blocks are hidden without the mod reading any
     * block. All icons of one material are drawn together, then all text, to save draw calls.
     */
    private static void draw(WorldRenderContext context) {
        Minecraft mc = Minecraft.getInstance();
        if (!config.enabled || mc.level == null || mc.player == null || mc.options.hideGui) return;
        Store current = store();
        if (current == null) return;
        Vec3 camera = context.worldState().cameraRenderState.pos;
        BlockPos from = mc.player.blockPosition();
        double limit = (double) config.range * config.range;
        double textLimit = (double) config.textRange * config.textRange;
        String dimension = dimension(mc);
        PoseStack matrices = context.matrices();
        Map<Identifier, List<Icon>> icons = new HashMap<>();
        List<Words> words = new ArrayList<>();

        int radius = columnRadius();
        for (int cx = (from.getX() >> 4) - radius; cx <= (from.getX() >> 4) + radius; cx++) {
            for (int cz = (from.getZ() >> 4) - radius; cz <= (from.getZ() >> 4) + radius; cz++) {
                Map<Store.Pos, Store.Entry> blocks = current.column(dimension, cx, cz);
                if (blocks == null || blocks.isEmpty()) continue;
                for (Map.Entry<Store.Pos, Store.Entry> mark : blocks.entrySet()) {
                    Store.Pos at = mark.getKey();
                    double dx = at.x() - from.getX(), dy = at.y() - from.getY(), dz = at.z() - from.getZ();
                    double distance = dx * dx + dy * dy + dz * dz;
                    if (distance > limit) continue;
                    if (frustum != null && !frustum.isVisible(new AABB(at.x(), at.y(), at.z(),
                        at.x() + 1, at.y() + 1, at.z() + 1))) continue;
                    collect(mc, matrices, camera, at, mark.getValue(), distance <= textLimit, icons, words);
                }
            }
        }

        MultiBufferSource buffers = context.consumers();
        icons.forEach((icon, faces) -> {
            VertexConsumer quad = buffers.getBuffer(RenderTypes.text(icon));
            for (Icon mark : faces) {
                vertex(quad, mark, -0.165F, -0.06F, 0, 1);
                vertex(quad, mark, 0.165F, -0.06F, 1, 1);
                vertex(quad, mark, 0.165F, 0.27F, 1, 0);
                vertex(quad, mark, -0.165F, 0.27F, 0, 0);
            }
        });
        for (Words line : words) text(mc.font, buffers, line);
    }

    private static void collect(Minecraft mc, PoseStack matrices, Vec3 camera, Store.Pos at, Store.Entry entry,
                                boolean near, Map<Identifier, List<Icon>> icons, List<Words> words) {
        double x = at.x() + 0.5 - camera.x, y = at.y() + 0.5 - camera.y, z = at.z() + 0.5 - camera.z;
        Identifier icon = entry.type() == null ? null : ICONS.get(entry.type());
        int tint = tint(entry.group());
        for (Direction face : Direction.values()) {
            // The camera must be in front of the face.
            if (x * face.getStepX() + y * face.getStepY() + z * face.getStepZ() >= -0.5) continue;
            matrices.pushPose();
            matrices.translate(x, y, z);
            // Turn so that +Z points out of the face. Top and bottom text follows the player.
            if (face.getAxis().isHorizontal()) {
                matrices.mulPose(Axis.YP.rotationDegrees(-face.toYRot()));
            } else {
                matrices.mulPose(Axis.YP.rotationDegrees(-mc.player.getDirection().getOpposite().toYRot()));
                matrices.mulPose(Axis.XP.rotationDegrees(face == Direction.UP ? -90 : 90));
            }
            matrices.translate(0, 0, 0.505);
            Matrix4f pose = new Matrix4f(matrices.last().pose());
            matrices.popPose();

            if (icon != null) {
                icons.computeIfAbsent(icon, i -> new ArrayList<>()).add(new Icon(pose, tint));
            } else {
                // No known texture (for example Aluminium, a custom item): write the name instead.
                words.add(new Words(pose, entry.type() == null ? "?" : entry.type(), 0.1F, 0.019F, 0xFFFFFF));
            }
            if (near) {
                String group = entry.group() == null ? "No access" : entry.group();
                words.add(new Words(pose, group, -0.16F, config.verbose ? 0.015F : 0.019F, colour(entry.group())));
                if (config.verbose) {
                    words.add(new Words(pose, Objects.requireNonNullElse(entry.type(), "type ?"),
                        -0.27F, 0.011F, 0xFFFFFF));
                    words.add(new Words(pose, Objects.requireNonNullElse(entry.health(), "health ?"),
                        -0.37F, 0.011F, 0xFFFFFF));
                    words.add(new Words(pose, age(entry.time()) + " ago", -0.46F, 0.011F, 0xBBBBBB));
                }
            }
        }
    }

    private static void vertex(VertexConsumer quad, Icon mark, float x, float y, float u, float v) {
        quad.addVertex(mark.face(), x, y, 0).setColor(mark.tint()).setUv(u, v).setLight(FULL_BRIGHT);
    }

    /** Centred text with its middle at the given height, shrunk if needed to fit on the face. */
    private static void text(Font font, MultiBufferSource buffers, Words words) {
        int width = font.width(words.text());
        float scale = Math.min(words.maxScale(), 0.7F / Math.max(1, width));
        Matrix4f pose = new Matrix4f(words.face()).translate(0, words.y(), 0).scale(scale, -scale, scale);
        font.drawInBatch(words.text(), -width / 2F, -4, 0xFF000000 | words.rgb(), false, pose, buffers,
            Font.DisplayMode.POLYGON_OFFSET, 0x90000000, FULL_BRIGHT);
    }

    private static String age(long time) {
        long seconds = Math.max(0, (System.currentTimeMillis() - time) / 1000);
        if (seconds < 60) return seconds + "s";
        if (seconds < 3600) return seconds / 60 + "m";
        if (seconds < 86400) return seconds / 3600 + "h";
        return seconds / 86400 + "d";
    }

    /** The group's colour; white for blocks you have no access to. */
    private static int colour(String group) {
        if (group == null) return 0xFFFFFF;
        for (Map.Entry<String, String> chosen : config.colors.entrySet()) {
            if (chosen.getKey().equalsIgnoreCase(group)) {
                Integer rgb = parseColor(chosen.getValue());
                if (rgb != null) return rgb;
            }
        }
        Integer fallback = parseColor(config.defaultColor);
        if (fallback != null) return fallback;
        float hue = (float) ((group.hashCode() & 0xFFFF) * 0.6180339887 % 1.0);
        return java.awt.Color.HSBtoRGB(hue, 0.85F, 1.0F) & 0xFFFFFF;
    }

    /** Icon tint: the group colour mixed with some white, so the material stays recognisable. */
    private static int tint(String group) {
        int rgb = colour(group);
        int mixed = 0xFF000000;
        for (int shift = 0; shift <= 16; shift += 8) {
            int channel = (rgb >> shift) & 0xFF;
            mixed |= (channel + (255 - channel) / 4) << shift;
        }
        return mixed;
    }

    /** Accepts "#rrggbb", "rrggbb" or a chat colour name such as "red"; null if it is none of these. */
    private static Integer parseColor(String text) {
        if (text == null) return null;
        if (text.matches("#?[0-9a-fA-F]{6}")) return Integer.parseInt(text.replace("#", ""), 16);
        ChatFormatting named = ChatFormatting.getByName(text);
        return named == null ? null : named.getColor();
    }

    /** group "default" means every group without its own colour; color "reset" removes a setting. */
    private static void setColor(String group, String color) {
        boolean reset = color.equalsIgnoreCase("reset");
        Integer rgb = parseColor(color);
        if (!reset && rgb == null) {
            say("Unknown colour \"" + color + "\". Use #rrggbb, a name such as red, or reset");
            return;
        }
        String value = reset ? null : String.format("#%06x", rgb);
        if (group.equalsIgnoreCase("default")) {
            config.defaultColor = value;
        } else {
            config.colors.keySet().removeIf(name -> name.equalsIgnoreCase(group));
            if (value != null) config.colors.put(group, value);
        }
        saveConfig();
        say("Colour for " + group + ": " + (value == null ? "reset" : value));
    }

    private static Set<String> knownGroups() {
        Set<String> names = new TreeSet<>(config.colors.keySet());
        names.add("default");
        Store current = store();
        if (current != null) names.addAll(current.loadedGroups());
        return names;
    }

    private static List<String> colorSuggestions() {
        List<String> names = new ArrayList<>(ChatFormatting.getNames(true, false));
        names.add("reset");
        return names;
    }

    private static KeyMapping key(String name) {
        // Unbound by default so they cannot clash with existing keys.
        return KeyBindingHelper.registerKeyBinding(new KeyMapping(
            name, InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), KeyMapping.Category.MISC));
    }

    private static void toggle() {
        config.enabled = !config.enabled;
        saveConfig();
        say("Overlay " + (config.enabled ? "on" : "off"));
    }

    private static void toggleVerbose() {
        config.verbose = !config.verbose;
        saveConfig();
        say("Verbose mode " + (config.verbose ? "on" : "off"));
    }

    private static void toggleCombat() {
        config.combat = !config.combat;
        saveConfig();
        say(config.combat ? "Combat mode ON: no automatic clicks" : "Combat mode off: /ctf placements are checked");
    }

    private static void clear() {
        Store current = store();
        if (current == null) return;
        current.clear(removed -> say(removed < 0 ? "Clear failed; see the log"
            : "Cleared " + removed + " markers. /ctio undo brings them back"));
    }

    private static void clearArea(int rx, int ry, int rz) {
        Minecraft mc = Minecraft.getInstance();
        Store current = store();
        if (current == null || mc.level == null || mc.player == null) return;
        BlockPos at = mc.player.blockPosition();
        current.clearArea(dimension(mc), at.getX(), at.getY(), at.getZ(), rx, ry, rz, removed -> say(removed < 0
            ? "Clear failed; see the log"
            : "Cleared " + removed + " markers within " + rx + " " + ry + " " + rz
                + (removed > 0 ? ". /ctio undo brings them back" : "")));
    }

    private static void undo() {
        Store current = store();
        if (current == null) return;
        current.undo(restored -> say(restored < 0 ? "Undo failed; see the log"
            : restored == 0 ? "Nothing to undo" : "Restored the last clear (" + restored + " markers)"));
    }

    private static void purge() {
        Store current = store();
        if (current == null) {
            say("Join the server first");
            return;
        }
        current.purge(ok -> say(ok ? "Purged this server's markers and history"
            : "Purge FAILED or is incomplete; see the log"));
    }

    private static void say(String text) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(Component.literal("[CTI Overlay] " + text), false);
    }

    private static void loadConfig() {
        if (!Files.exists(CONFIG_FILE)) {
            saveConfig();
            return;
        }
        try {
            Config loaded = GSON.fromJson(Files.readString(CONFIG_FILE), Config.class);
            if (loaded != null) config = loaded;
            if (config.colors == null) config.colors = new HashMap<>();
        } catch (IOException | RuntimeException e) {
            LOG.error("Could not read {}; using defaults", CONFIG_FILE, e);
        }
    }

    private static void saveConfig() {
        try {
            Files.createDirectories(DIR);
            Files.writeString(CONFIG_FILE, GSON.toJson(config));
        } catch (IOException e) {
            LOG.error("Could not save {}", CONFIG_FILE, e);
        }
    }
}
