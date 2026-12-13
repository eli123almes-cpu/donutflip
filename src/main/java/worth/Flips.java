package worth;

import com.google.gson.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.CompletableFuture;

import static com.mojang.brigadier.arguments.StringArgumentType.*;
import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.*;

public class Flips implements ClientModInitializer {
    record Sale(double each, long time) {}
    record Row(String id, double sell, double change, int sales) {}

    static final Path DIR = FabricLoader.getInstance().getConfigDir();
    static final Properties CFG = new Properties(); // API key and your order prices
    static volatile List<Row> rows = List.of();
    static volatile String status = "Press Refresh";
    static volatile boolean loading, open;

    @Override
    public void onInitializeClient() {
        try (var in = Files.newInputStream(DIR.resolve("flips.properties"))) { CFG.load(in); }
        catch (Exception ignored) {}
        ClientCommandRegistrationCallback.EVENT.register((d, a) -> d.register(literal("flips")
            .executes(c -> { open = true; return 1; })
            .then(literal("key").then(argument("key", greedyString()).executes(c -> {
                CFG.setProperty("key", getString(c, "key").trim());
                save();
                c.getSource().sendFeedback(Component.literal("API key saved."));
                return 1;
            })))));
        KeyMapping bind = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.donutflips.open",
            InputConstants.Type.KEYSYM, InputConstants.KEY_RSHIFT,
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("donutflips", "main"))));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (bind.consumeClick()) open = true;
            if (open) { open = false; mc.setScreen(new FlipScreen()); }
        });
    }

    static void save() {
        try (var out = Files.newOutputStream(DIR.resolve("flips.properties"))) { CFG.store(out, null); }
        catch (Exception e) { status = "Could not save settings"; }
    }

    static void refresh() {
        String key = CFG.getProperty("key", "");
        if (key.isEmpty()) { status = "Run /api in game, then /flips key <key>"; return; }
        if (loading) return;
        loading = true;
        status = "Loading recent sales...";
        CompletableFuture.runAsync(() -> {
            try (var http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()) {
                Map<String, List<Sale>> sales = new HashMap<>();
                for (int page = 1; page <= 10; page++) {
                    var req = HttpRequest.newBuilder(URI.create("https://api.donutsmp.net/v1/auction/transactions/" + page))
                        .header("Authorization", "Bearer " + key).timeout(Duration.ofSeconds(15)).build();
                    var res = http.send(req, HttpResponse.BodyHandlers.ofString());
                    if (res.statusCode() != 200) throw new Exception("API error " + res.statusCode());
                    for (JsonElement e : JsonParser.parseString(res.body()).getAsJsonObject().getAsJsonArray("result")) {
                        JsonObject o = e.getAsJsonObject(), item = o.getAsJsonObject("item");
                        int count = Math.max(1, item.get("count").getAsInt());
                        sales.computeIfAbsent(item.get("id").getAsString(), k -> new ArrayList<>())
                            .add(new Sale(o.get("price").getAsDouble() / count, o.get("unixMillisDateSold").getAsLong()));
                    }
                }
                List<Row> out = new ArrayList<>();
                sales.forEach((id, list) -> {
                    if (list.size() < 4) return; // too few sales to mean anything
                    list.sort(Comparator.comparingLong(Sale::time));
                    int half = list.size() / 2;
                    double before = median(list.subList(0, half));
                    double now = median(list.subList(half, list.size()));
                    out.add(new Row(id, now, before > 0 ? (now - before) / before * 100 : 0, list.size()));
                });
                rows = out;
                status = out.size() + " items. Order prices are the ones you enter.";
            } catch (Exception e) {
                status = "Failed: " + e.getMessage();
            } finally {
                loading = false;
            }
        });
    }

    static double median(List<Sale> list) {
        double[] v = list.stream().mapToDouble(Sale::each).sorted().toArray();
        return (v[(v.length - 1) / 2] + v[v.length / 2]) / 2;
    }

    static double order(Row r) {
        try { return Double.parseDouble(CFG.getProperty(r.id(), "0")); }
        catch (NumberFormatException e) { return 0; }
    }

    static String money(double v) {
        double a = Math.abs(v);
        if (a >= 1e9) return String.format("%.2fB", v / 1e9);
        if (a >= 1e6) return String.format("%.2fM", v / 1e6);
        if (a >= 1e3) return String.format("%.1fK", v / 1e3);
        return String.format("%.0f", v);
    }

    static class FlipScreen extends Screen {
        private static final int PER_PAGE = 8;
        private int page;
        private String selected;
        private int tab, ticks;
        private static final String[] TABS = {"Best Flips", "Went Up", "Went Down"};
        private EditBox price;
        private List<Row> shown = List.of(), seen;

        FlipScreen() { super(Component.literal("DonutSMP Values")); refresh(); }

        @Override
        protected void init() {
            seen = rows;
            Comparator<Row> order = tab == 1 ? Comparator.comparingDouble(Row::change).reversed()
                : tab == 2 ? Comparator.comparingDouble(Row::change)
                : Comparator.comparingDouble((Row r) -> order(r) > 0 ? (r.sell() - order(r)) / order(r) : -Double.MAX_VALUE)
                    .thenComparingDouble(Row::change).reversed();
            shown = seen.stream().sorted(order).toList();
            page = Math.max(0, Math.min(page, (shown.size() - 1) / PER_PAGE));
            int left = width / 2 - 140;
            for (int t = 0; t < TABS.length; t++) {
                int n = t;
                addRenderableWidget(Button.builder(Component.literal(TABS[t]), b -> {
                    tab = n;
                    page = 0;
                    rebuildWidgets();
                }).bounds(left - 76, 36 + t * 24, 70, 20).build()).active = tab != t;
            }
            for (int i = 0; i < PER_PAGE && page * PER_PAGE + i < shown.size(); i++) {
                Row r = shown.get(page * PER_PAGE + i);
                addRenderableWidget(Button.builder(Component.literal("Set"), b -> {
                    selected = r.id();
                    rebuildWidgets();
                }).bounds(left + 328, 36 + i * 20, 32, 18).build());
            }
            int y = 36 + PER_PAGE * 20 + 4;
            addRenderableWidget(Button.builder(Component.literal("<"), b -> { page--; rebuildWidgets(); }).bounds(left, y, 20, 20).build());
            addRenderableWidget(Button.builder(Component.literal(">"), b -> { page++; rebuildWidgets(); }).bounds(left + 24, y, 20, 20).build());
            addRenderableWidget(Button.builder(Component.literal("Refresh"), b -> refresh()).bounds(left + 48, y, 60, 20).build());
            price = addRenderableWidget(new EditBox(font, left + 190, y, 100, 20, Component.literal("Order price")));
            if (selected != null) price.setValue(CFG.getProperty(selected, ""));
            addRenderableWidget(Button.builder(Component.literal("Save"), b -> {
                if (selected == null) return;
                try {
                    CFG.setProperty(selected, Double.toString(Double.parseDouble(price.getValue().trim())));
                    save();
                    rebuildWidgets();
                } catch (NumberFormatException e) { status = "Enter a plain number"; }
            }).bounds(left + 296, y, 64, 20).build());
        }

        @Override
        public void tick() {
            ticks++;
            if (seen != rows) rebuildWidgets();
        }

        @Override
        public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
            int left = width / 2 - 140, x0 = left - 82, x1 = left + 366;
            g.fill(x0, 2, x1, 228, 0xEE0A0414);
            g.fill(x0, 2, x1, 3, 0xFF22E5FF);
            g.fill(x0, 227, x1, 228, 0xFF22E5FF);
            for (int i = 0; i < 60; i++) { // drifting stars
                int sx = x0 + Math.floorMod(i * 97 + ticks / (2 + i % 4), x1 - x0);
                int sy = 4 + Math.floorMod(i * 53, 220);
                g.fill(sx, sy, sx + 1, sy + 1, 0x99D6EEFF);
            }
            super.render(g, mouseX, mouseY, delta);
            g.drawString(font, "DonutSMP Values", left - 76, 10, 0xFF22E5FF);
            g.drawString(font, font.plainSubstrByWidth(status, 340), left + 20, 10, 0xFFAAAAAA);
            g.drawString(font, "Esc to close", left - 76, 212, 0xFF777799);
            String[] heads = {"Item", "Sells for", "Trend", "Your order", "Profit"};
            int[] x = {20, 125, 175, 220, 280};
            for (int i = 0; i < heads.length; i++) g.drawString(font, heads[i], left + x[i], 24, 0xFFAAAAAA);
            for (int i = 0; i < PER_PAGE && page * PER_PAGE + i < shown.size(); i++) {
                Row r = shown.get(page * PER_PAGE + i);
                int y = 41 + i * 20;
                ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.getOptional(Identifier.parse(r.id())).orElse(Items.BARRIER));
                g.renderItem(stack, left, y - 4);
                String name = font.plainSubstrByWidth(stack.getHoverName().getString(), 100);
                double cost = order(r), profit = r.sell() - cost;
                g.drawString(font, name, left + 20, y, r.id().equals(selected) ? 0xFFFFFF55 : 0xFFFFFFFF);
                g.drawString(font, money(r.sell()), left + 125, y, 0xFFFFFFFF);
                g.drawString(font, String.format("%+.0f%%", r.change()), left + 175, y, r.change() >= 0 ? 0xFF55FF55 : 0xFFFF5555);
                g.drawString(font, cost > 0 ? money(cost) : "-", left + 220, y, 0xFFFFFFFF);
                g.drawString(font, cost > 0 ? money(profit) : "-", left + 280, y, profit >= 0 ? 0xFF55FF55 : 0xFFFF5555);
            }
        }
    }
}
