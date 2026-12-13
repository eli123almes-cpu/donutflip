package worth;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.loader.api.FabricLoader;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.component.ItemLore;
import java.util.regex.*;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.nio.file.*;
import java.util.*;

import static net.fabricmc.fabric.api.client.command.v2.ClientCommandManager.*;

public class Flips implements ClientModInitializer {
    record Row(String id, double sell, double change) {}

    static final Path DIR = FabricLoader.getInstance().getConfigDir();
    static final Properties CFG = new Properties(); // API key and your order prices
    static final Properties DATA = new Properties(); // scanned prices
    static final Pattern MONEY = Pattern.compile("\\$\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*([kmbt]?)");
    static final String SMALL = "ᴀʙᴄᴅᴇꜰɢʜɪᴊᴋʟᴍɴᴏᴘǫʀꜱᴛᴜᴠᴡʏᴢ", PLAIN = "abcdefghijklmnopqrstuvwyz";
    static List<Row> rows = List.of();
    static String status = "Open /ah or /orders to scan prices";
    static boolean open;
    private int ticks;

    @Override
    public void onInitializeClient() {
        try (var in = Files.newInputStream(DIR.resolve("flips.properties"))) { CFG.load(in); }
        catch (Exception ignored) {}
        try (var in = Files.newInputStream(DIR.resolve("flips-data.properties"))) { DATA.load(in); }
        catch (Exception ignored) {}
        rebuildRows();
        ClientCommandRegistrationCallback.EVENT.register((d, a) -> d.register(literal("flips")
            .executes(c -> { open = true; return 1; })));
        KeyMapping bind = KeyBindingHelper.registerKeyBinding(new KeyMapping("key.donutflips.open",
            InputConstants.Type.KEYSYM, InputConstants.KEY_RSHIFT,
            KeyMapping.Category.register(Identifier.fromNamespaceAndPath("donutflips", "main"))));
        ClientTickEvents.END_CLIENT_TICK.register(mc -> {
            while (bind.consumeClick()) open = true;
            if (++ticks % 10 == 0) scan(mc);
            if (open) { open = false; mc.setScreen(new FlipScreen()); }
        });
    }

    static void save() {
        try (var out = Files.newOutputStream(DIR.resolve("flips.properties"))) { CFG.store(out, null); }
        catch (Exception e) { status = "Could not save settings"; }
    }

    // Only reads menus you have opened yourself. Never clicks or sends anything.
    static void scan(Minecraft mc) {
        if (mc.player == null || !(mc.screen instanceof AbstractContainerScreen<?> screen)) return;
        String title = plain(screen.getTitle().getString());
        boolean ah = title.contains("auction");
        if (!ah && !title.contains("order")) return;
        Map<String, Double> found = new HashMap<>();
        StringBuilder debug = new StringBuilder("Title: " + title + "\n");
        for (Slot slot : screen.getMenu().slots) {
            ItemStack stack = slot.getItem();
            if (slot.container == mc.player.getInventory() || stack.isEmpty()) continue;
            ItemLore lore = stack.get(DataComponents.LORE);
            if (lore == null) continue;
            String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
            debug.append(id).append(" x").append(stack.getCount()).append('\n');
            double price = 0;
            for (Component line : lore.lines()) {
                String text = plain(line.getString());
                debug.append("  ").append(text).append('\n');
                Matcher m = MONEY.matcher(text);
                if (!m.find()) continue;
                boolean labelled = text.contains(ah ? "price" : "each");
                if (price > 0 && !labelled) continue;
                double value = Double.parseDouble(m.group(1).replace(",", ""));
                value *= switch (m.group(2)) { case "k" -> 1e3; case "m" -> 1e6; case "b" -> 1e9; case "t" -> 1e12; default -> 1; };
                // Auction prices are for the whole stack. Order prices are already per item.
                price = ah && !text.contains("each") ? value / stack.getCount() : value;
                if (labelled) break;
            }
            // Cheapest listing to sell against, highest order to beat.
            if (price > 0) found.merge(id, price, ah ? Math::min : Math::max);
        }
        try { Files.writeString(DIR.resolve("flips-debug.txt"), debug); }
        catch (Exception ignored) {}
        if (found.isEmpty()) return;
        long now = System.currentTimeMillis();
        found.forEach((id, price) -> {
            String key = (ah ? "ah|" : "order|") + id;
            String[] old = DATA.getProperty(key, "0,0,0").split(","); // current, previous, window start
            double cur = Double.parseDouble(old[0]), prev = Double.parseDouble(old[1]);
            long start = Long.parseLong(old[2]);
            if (now - start > 600_000) { prev = cur; cur = price; start = now; }
            else cur = ah ? Math.min(cur, price) : Math.max(cur, price);
            DATA.setProperty(key, cur + "," + prev + "," + start);
        });
        try (var out = Files.newOutputStream(DIR.resolve("flips-data.properties"))) { DATA.store(out, null); }
        catch (Exception e) { status = "Could not save prices"; }
        rebuildRows();
    }

    static String plain(String s) {
        StringBuilder b = new StringBuilder();
        for (char c : s.toCharArray()) {
            int i = SMALL.indexOf(c);
            b.append(i >= 0 ? PLAIN.charAt(i) : Character.toLowerCase(c));
        }
        return b.toString();
    }

    static void rebuildRows() {
        List<Row> out = new ArrayList<>();
        for (String key : DATA.stringPropertyNames()) {
            if (!key.startsWith("ah|")) continue;
            String[] v = DATA.getProperty(key).split(",");
            double cur = Double.parseDouble(v[0]), prev = Double.parseDouble(v[1]);
            out.add(new Row(key.substring(3), cur, prev > 0 ? (cur - prev) / prev * 100 : 0));
        }
        rows = out;
        if (!out.isEmpty()) status = out.size() + " items scanned";
    }

    static double order(Row r) {
        String scanned = DATA.getProperty("order|" + r.id(), "0").split(",")[0];
        try { return Double.parseDouble(CFG.getProperty(r.id(), scanned)); }
        catch (NumberFormatException e) { return 0; }
    }

    // CHECK = the gap is so big that the order price was probably read wrong or is stale.
    static String verdict(Row r) {
        double cost = order(r);
        if (cost <= 0) return "?";
        if (r.sell() <= cost) return "SKIP";
        if (r.sell() > cost * 10) return "CHECK";
        return r.sell() >= cost * 1.15 ? "FLIP" : "MAYBE";
    }

    static int rank(Row r) {
        return switch (verdict(r)) { case "FLIP" -> 0; case "MAYBE" -> 1; case "CHECK" -> 2; case "?" -> 3; default -> 4; };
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

        FlipScreen() { super(Component.literal("DonutSMP Values")); }

        @Override
        protected void init() {
            seen = rows;
            Comparator<Row> order = tab == 1 ? Comparator.comparingDouble(Row::change).reversed()
                : tab == 2 ? Comparator.comparingDouble(Row::change)
                : Comparator.comparingInt((Row r) -> rank(r))
                    .thenComparingDouble(r -> order(r) - r.sell()); // biggest profit first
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
            addRenderableWidget(Button.builder(Component.literal("Clear"), b -> { DATA.clear(); rows = List.of(); status = "Cleared. Open /ah again"; rebuildWidgets(); }).bounds(left + 48, y, 60, 20).build());
            price = addRenderableWidget(new EditBox(font, left + 190, y, 100, 20, Component.literal("Order price")));
            if (selected != null) price.setValue(CFG.getProperty(selected, ""));
            addRenderableWidget(Button.builder(Component.literal("Save"), b -> {
                if (selected == null) return;
                if (price.getValue().isBlank()) { CFG.remove(selected); save(); rebuildWidgets(); return; }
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
            g.fill(x0, 2, x1, 242, 0xEE0A0414);
            g.fill(x0, 2, x1, 3, 0xFF22E5FF);
            g.fill(x0, 241, x1, 242, 0xFF22E5FF);
            for (int i = 0; i < 60; i++) { // drifting stars
                int sx = x0 + Math.floorMod(i * 97 + ticks / (2 + i % 4), x1 - x0);
                int sy = 4 + Math.floorMod(i * 53, 220);
                g.fill(sx, sy, sx + 1, sy + 1, 0x99D6EEFF);
            }
            super.render(g, mouseX, mouseY, delta);
            g.drawString(font, "DonutSMP Values", left - 76, 10, 0xFF22E5FF);
            g.drawString(font, font.plainSubstrByWidth(status, 340), left + 20, 10, 0xFFAAAAAA);
            g.drawString(font, "Esc to close", left - 76, 212, 0xFF777799);
            Row best = rows.stream().filter(r -> verdict(r).equals("FLIP"))
                .max(Comparator.comparingDouble(r -> r.sell() - order(r))).orElse(null);
            String tip = best == null ? "No good flip found yet. Scan more of /ah and /orders."
                : "Best flip: " + best.id().replace("minecraft:", "").replace('_', ' ')
                    + " (about $" + money(best.sell() - order(best)) + " profit each)";
            g.drawString(font, tip, left - 76, 228, 0xFF55FF55);
            String[] heads = {"Item", "Sells", "Up/Down", "Order", "Profit", "Flip?"};
            int[] x = {20, 104, 144, 196, 244, 294};
            for (int i = 0; i < heads.length; i++) g.drawString(font, heads[i], left + x[i], 24, 0xFFAAAAAA);
            for (int i = 0; i < PER_PAGE && page * PER_PAGE + i < shown.size(); i++) {
                Row r = shown.get(page * PER_PAGE + i);
                int y = 41 + i * 20;
                ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.getOptional(Identifier.parse(r.id())).orElse(Items.BARRIER));
                g.renderItem(stack, left, y - 4);
                String name = font.plainSubstrByWidth(stack.getHoverName().getString(), 80);
                double cost = order(r), profit = r.sell() - cost;
                g.drawString(font, name, left + 20, y, r.id().equals(selected) ? 0xFFFFFF55 : 0xFFFFFFFF);
                g.drawString(font, money(r.sell()), left + 104, y, 0xFFFFFFFF);
                double diff = r.sell() - r.sell() / (1 + r.change() / 100);
                g.drawString(font, diff == 0 ? "-" : (diff > 0 ? "+" : "") + money(diff), left + 144, y,
                    diff > 0 ? 0xFF55FF55 : diff < 0 ? 0xFFFF5555 : 0xFFAAAAAA);
                g.drawString(font, cost > 0 ? money(cost) : "-", left + 196, y, 0xFFFFFFFF);
                g.drawString(font, cost > 0 ? money(profit) : "-", left + 244, y, profit >= 0 ? 0xFF55FF55 : 0xFFFF5555);
                String call = verdict(r);
                g.drawString(font, call, left + 294, y, switch (call) {
                    case "FLIP" -> 0xFF55FF55; case "SKIP" -> 0xFFFF5555; case "?" -> 0xFFAAAAAA; default -> 0xFFFFD75E; });
            }
        }
    }
}
