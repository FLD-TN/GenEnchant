package com.dex.genenchant;

import com.dex.gencore.GenCorePlugin;
import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.menu.MenuTab;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.gui.Gui;
import com.dex.gencore.gui.Icons;
import com.dex.gencore.item.CustomEnchants;
import com.dex.gencore.util.Numbers;
import com.dex.gencore.util.Text;
import com.dex.gencore.util.Tiers;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.permissions.PermissionAttachmentInfo;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * {@code enchant} (Pika "Select an item..." / "Select an enchantment..." / "Upgrading X..."). A click on an item of
 * the inventory moves it into the menu (slot 5); it goes back to the inventory when the menu is closed, another tab
 * is opened, slot 5 is clicked or another item is picked - the menu keeps nothing. Slots: 12-16 / 21-25 the item's
 * enchantments (gray panes when none), 29 help / the chosen enchantment, 30-34 / 39-43 its levels (gray bundles
 * before one is chosen; then a pane per level, amount = level: lime owned, yellow next, red locked), 49 remove
 * (Pika "Remove an enchantment..." then "Confirm removal..."), 50 armor trims (armor only), 51 repair.
 * Pickaxes have GenPvP's own Strength I - V (1 more hit on protection blocks per level, {@link CustomEnchants}).
 */
public final class EnchantTab implements MenuTab {

    /** enchant-menu.layout (content 5 x 7): I item, E enchantments, N information, L levels. */
    private com.dex.gencore.gui.Layout layout() {
        return com.dex.gencore.gui.Layout.tab(gui(), "enchant-menu");
    }

    private static final int REMOVE_SLOT = 49;
    private static final int TRIMS_SLOT = 50;
    private static final int REPAIR_SLOT = 51;

    /** An enchantment of the menu: vanilla, or one of GenPvP's own ({@code vanilla == null}). */
    private record Ench(String key, Enchantment vanilla) {
    }

    private final GenEnchantPlugin plugin;
    /** viewer -> the item placed in the menu (taken out of the inventory). */
    private final Map<UUID, ItemStack> held = new HashMap<>();
    private final Map<UUID, String> chosen = new HashMap<>();

    public EnchantTab(GenEnchantPlugin plugin) {
        this.plugin = plugin;
    }

    private Cfg gui() {
        return plugin.gui();
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    @Override
    public String id() {
        return "enchant";
    }

    @Override
    public ItemStack icon(Player viewer) {
        return Icons.of(gui(), "tabs.enchant", Material.ENCHANTED_BOOK, "max",
                rankCap(viewer) == Integer.MAX_VALUE ? "VI" : roman(rankCap(viewer)));
    }

    @Override
    public String title(Player viewer) {
        UUID u = viewer.getUniqueId();
        if (held.get(u) == null) return gui().str("enchant-menu.title-pick", "Select an item...");
        Ench e = chosen.containsKey(u) ? ench(chosen.get(u)) : null;
        if (e == null) return gui().str("enchant-menu.title-enchant", "Select an enchantment...");
        return Text.fill(gui().str("enchant-menu.title-upgrading", "Upgrading %name%..."), "name", name(e));
    }

    // ------------------------------------------------------------------ the held item

    private ItemStack item(Player p) {
        return held.get(p.getUniqueId());
    }

    /**
     * Crash safety: the item in the menu is also written to the player's saved data at once (and after every
     * change), so a client crash, a lost connection or a server crash never loses it - it comes back on the next
     * join ({@link #recover}).
     */
    public static final String SAVED_KEY = "enchant-held";

    private void save(Player p) {
        ItemStack it = held.get(p.getUniqueId());
        GenMenuApi.profile(p.getUniqueId(), SAVED_KEY, it == null ? null
                : java.util.Base64.getEncoder().encodeToString(it.serializeAsBytes()));
    }

    /** Gives the held item back (inventory, else the mailbox) and forgets the choices. */
    private void giveBack(Player p) {
        UUID u = p.getUniqueId();
        ItemStack it = held.remove(u);
        chosen.remove(u);
        if (it == null || it.getType().isAir()) return;
        deliver(plugin, p, it);
        // written with the item back in the inventory before the menu copy is forgotten (crash: never lost)
        if (p.isOnline()) p.saveData();
        GenMenuApi.profile(u, SAVED_KEY, null);
    }

    /** Into the inventory; what does not fit goes to the mailbox (never dropped: the player may be leaving). */
    private static void deliver(GenEnchantPlugin plugin, Player p, ItemStack it) {
        Map<Integer, ItemStack> left = p.getInventory().addItem(it);
        if (left.isEmpty()) return;
        GenMenuApi.mail(p.getUniqueId(), plugin.gui().str("enchant-menu.mail-sender", "Enchanting"),
                new ArrayList<>(left.values()));
        plugin.send(p, "enchant-returned-mail");
    }

    /** On join: an item left in the menu by a crash comes back. */
    public static void recover(GenEnchantPlugin plugin, Player p) {
        String v = GenMenuApi.profile(p.getUniqueId(), SAVED_KEY);
        if (v == null || v.isEmpty()) return;
        GenMenuApi.profile(p.getUniqueId(), SAVED_KEY, null);
        try {
            ItemStack it = ItemStack.deserializeBytes(java.util.Base64.getDecoder().decode(v));
            deliver(plugin, p, it);
            plugin.send(p, "enchant-recovered");
        } catch (RuntimeException ex) {
            plugin.getLogger().severe("Could not give back the enchanting item of " + p.getName() + ": " + v);
        }
    }

    @Override
    public void left(Player viewer) {
        giveBack(viewer);
    }

    @Override
    public void clickInventory(Player viewer, int slot, ItemStack item, ClickType click, Pane pane) {
        if (item == null || item.getType().isAir()) return;
        // GenCore items cannot be enchanted, except generator pickaxes
        if (GenCorePlugin.instance().items().kind(item) != null && !GenCorePlugin.instance().items().is(item, com.dex.gencore.item.GenItems.Kind.PICKAXE)) return;
        if (offered(item).isEmpty()) {
            plugin.send(viewer, "enchant-not-enchantable");
            plugin.sounds().error(viewer);
            return;
        }
        if (slot < 0 || slot >= viewer.getInventory().getSize()) return;
        ItemStack taken = viewer.getInventory().getItem(slot);
        if (taken == null || taken.getType().isAir()) return;
        giveBack(viewer);
        held.put(viewer.getUniqueId(), taken);
        save(viewer);
        viewer.getInventory().setItem(slot, null);
        viewer.saveData();
        plugin.sounds().click(viewer);
        pane.redraw();
    }

    // ------------------------------------------------------------------ enchantments

    private Ench ench(String key) {
        if (CustomEnchants.isCustom(key)) return new Ench(key, null);
        Enchantment e = vanilla(key);
        return e == null ? null : new Ench(e.getKey().getKey(), e);
    }

    private static Enchantment vanilla(String key) {
        try {
            return Registry.ENCHANTMENT.get(NamespacedKey.minecraft(key.trim().toLowerCase(Locale.ROOT)));
        } catch (Throwable t) {
            return null;
        }
    }

    private static int level(ItemStack item, Ench e) {
        return e.vanilla() != null ? item.getEnchantmentLevel(e.vanilla()) : CustomEnchants.level(item, e.key());
    }

    private static void setLevel(ItemStack item, Ench e, int level) {
        if (e.vanilla() == null) {
            CustomEnchants.set(item, e.key(), level);
            return;
        }
        item.removeEnchantment(e.vanilla());
        if (level > 0) item.addUnsafeEnchantment(e.vanilla(), level);
    }

    /** A vanilla enchantment of the item that cannot go with {@code e}, {@code null} when none. */
    private static Enchantment conflict(ItemStack item, Ench e) {
        if (e.vanilla() == null) return null;
        for (Enchantment has : item.getEnchantments().keySet()) {
            if (!has.equals(e.vanilla()) && has.conflictsWith(e.vanilla())) return has;
        }
        return null;
    }

    /** Enchantments on the item (vanilla ones, then GenPvP's own). */
    private List<Ench> applied(ItemStack item) {
        List<Ench> out = new ArrayList<>();
        for (Enchantment e : item.getEnchantments().keySet()) out.add(new Ench(e.getKey().getKey(), e));
        if (CustomEnchants.strength(item) > 0) out.add(new Ench(CustomEnchants.STRENGTH, null));
        return out;
    }

    private int tier(Player p) {
        int tier = 0;
        for (PermissionAttachmentInfo i : p.getEffectivePermissions()) {
            if (!i.getValue() || !i.getPermission().startsWith("gencore.enchant.tier.")) continue;
            try {
                tier = Math.max(tier, Integer.parseInt(i.getPermission().substring("gencore.enchant.tier.".length())));
            } catch (NumberFormatException ignored) {
                // not a number
            }
        }
        return tier;
    }

    /** Pika: no rank limit - every level can be bought ({@code enchant.rank-limit: true} brings the limit back). */
    private int rankCap(Player p) {
        if (!cfg().bool("enchant.rank-limit", false)) return Integer.MAX_VALUE;
        return plugin.maxEnchantLevel(tier(p));
    }

    /** Type of an item for {@code enchant.items}: helmet, sword, bow... */
    public static String type(Material m) {
        String n = m.name();
        for (String t : new String[]{"HELMET", "CHESTPLATE", "LEGGINGS", "BOOTS", "SWORD", "PICKAXE", "AXE", "SHOVEL",
                "HOE", "SPEAR"}) {
            if (n.endsWith("_" + t)) return t.toLowerCase(Locale.ROOT);
        }
        if (n.equals("TURTLE_HELMET")) return "helmet";
        return n.toLowerCase(Locale.ROOT);
    }

    private Map<Ench, Integer> offered(ItemStack item) {
        Map<Ench, Integer> out = new LinkedHashMap<>();
        Cfg list = cfg().section("enchant.items." + type(item.getType()));
        if (list == null) return out;
        for (String key : list.keys()) {
            Ench e = ench(key);
            if (e == null || out.size() >= layout().count('E')) continue;
            int max = e.vanilla() != null ? e.vanilla().getMaxLevel() : 5;
            out.put(e, Math.max(1, list.integer(key, max)));
        }
        return out;
    }

    /** Base price: {@code enchant.prices.<key>} list (level I, II...), else {@code enchant.default-prices}. */
    private double basePrice(Ench e, int level) {
        List<String> list = cfg().list("enchant.prices." + e.key());
        if (list.isEmpty()) list = cfg().list("enchant.default-prices");
        if (list.isEmpty()) return plugin.enchantPrice(e.key(), level);
        String v = list.get(Math.min(level, list.size()) - 1);
        try {
            return Double.parseDouble(v.trim());
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    /** Percent off this week ({@code enchant.discount}: week -> percent, highest week not above the current). */
    private double discount() {
        if (!GenMenuApi.discounts()) return 0;
        Cfg d = cfg().section("enchant.discount");
        if (d == null) return 0;
        TreeMap<Integer, Double> t = new TreeMap<>();
        for (String k : d.keys()) {
            try {
                t.put(Integer.parseInt(k.trim()), d.num(k, 0));
            } catch (NumberFormatException ignored) {
                // skip
            }
        }
        Map.Entry<Integer, Double> e = t.floorEntry(GenMenuApi.week());
        return e == null ? 0 : Math.max(0, Math.min(100, e.getValue()));
    }

    private double price(Ench e, int level) {
        return basePrice(e, level) * (100 - discount()) / 100.0;
    }

    /** Money back for removing {@code e} entirely: {@code remove-refund-percent} of every level's price. */
    private double refund(ItemStack item, Ench e) {
        double total = 0;
        for (int l = 1; l <= level(item, e); l++) total += price(e, l);
        return total * Math.max(0, cfg().num("enchant.remove-refund-percent", 10)) / 100.0;
    }

    private String color(Ench e) {
        return gui().str("enchant-menu.enchants." + e.key() + ".color", "&b");
    }

    private String name(Ench e) {
        return gui().str("enchant-menu.enchants." + e.key() + ".name", pretty(e.key()));
    }

    // ------------------------------------------------------------------ drawing

    @Override
    public void render(Player viewer, int page, Pane pane) {
        var lay = layout();
        final int ITEM_SLOT = lay.slot('I');
        final int INFO_SLOT = lay.slot('N');
        final int[] ENCHANT_SLOTS = lay.all('E');
        final int[] LEVEL_SLOTS = lay.all('L');
        UUID u = viewer.getUniqueId();
        ItemStack item = item(viewer);
        ItemStack noEnchant = Icons.filler(Icons.material(gui().str("enchant-menu.enchant-filler",
                "GRAY_STAINED_GLASS_PANE"), Material.GRAY_STAINED_GLASS_PANE));
        ItemStack bundle = Icons.of(gui(), "enchant-menu.level-empty", Material.GRAY_BUNDLE);
        if (item == null) {
            pane.content(ITEM_SLOT, Icons.of(gui(), "enchant-menu.no-item", Material.ITEM_FRAME), null);
            for (int s : ENCHANT_SLOTS) pane.content(s, noEnchant, null);
            pane.content(INFO_SLOT, Icons.of(gui(), "enchant-menu.info-no-item", Material.BOOK), null);
            for (int s : LEVEL_SLOTS) pane.content(s, bundle, null);
            return;
        }
        pane.content(ITEM_SLOT, selectedItem(item), click -> {
            giveBack(viewer);
            pane.redraw();
        });
        Map<Ench, Integer> offered = offered(item);
        Ench chosenE = chosen.containsKey(u) ? ench(chosen.get(u)) : null;
        if (chosenE != null && !offered.containsKey(chosenE)) chosenE = null;
        int i = 0;
        for (Map.Entry<Ench, Integer> en : offered.entrySet()) {
            Ench e = en.getKey();
            Object[] ph = {"name", name(e), "color", color(e), "max", roman(en.getValue())};
            List<String> lore = new ArrayList<>(Text.fill(gui().list("enchant-menu.enchant.lore-top"), ph));
            lore.addAll(Text.fill(gui().list("enchant-menu.enchants." + e.key() + ".description"), ph));
            lore.add("");
            lore.addAll(Text.fill(gui().list("enchant-menu.enchant.lore-click"), ph));
            pane.content(ENCHANT_SLOTS[i++], Icons.of(Material.ENCHANTED_BOOK,
                    Text.fill(gui().str("enchant-menu.enchant.name", "%color%%name% &fI - %max%"), ph), lore), click -> {
                chosen.put(u, e.key());
                plugin.sounds().click(viewer);
                pane.redraw();
            });
        }
        for (; i < ENCHANT_SLOTS.length; i++) pane.content(ENCHANT_SLOTS[i], noEnchant, null);
        if (chosenE == null) {
            pane.content(INFO_SLOT, Icons.of(gui(), "enchant-menu.info-pick", Material.BOOK), null);
            for (int s : LEVEL_SLOTS) pane.content(s, bundle, null);
        } else {
            renderLevels(viewer, item, chosenE, offered.get(chosenE), pane);
        }
        pane.slot(REMOVE_SLOT, Icons.of(gui(), "enchant-menu.remove", Material.GRINDSTONE,
                "refund", Numbers.format(cfg().num("enchant.remove-refund-percent", 10))), click -> {
            if (applied(item).isEmpty()) {
                plugin.send(viewer, "enchant-none-to-remove");
                plugin.sounds().error(viewer);
                return;
            }
            plugin.sounds().click(viewer);
            pane.sub().open(new RemoveMenu(viewer, pane.sub()));
        });
        String t = type(item.getType());
        boolean armor = t.equals("helmet") || t.equals("chestplate") || t.equals("leggings") || t.equals("boots");
        if (armor) pane.slot(TRIMS_SLOT, Icons.of(gui(), "enchant-menu.trims", Material.SMITHING_TABLE), click -> {
            String cmd = cfg().str("enchant.trims-command", "");
            if (cmd.isBlank()) {
                plugin.send(viewer, "enchant-trims-soon");
                return;
            }
            viewer.closeInventory();
            Bukkit.dispatchCommand(viewer, Text.fill(cmd, "player", viewer.getName()));
        });
        int damage = item.getItemMeta() instanceof Damageable d ? d.getDamage() : 0;
        double cost = damage * cfg().num("enchant.repair-cost-per-point", 50);
        pane.slot(REPAIR_SLOT, Icons.of(gui(), damage <= 0 ? "enchant-menu.repair-full" : "enchant-menu.repair",
                Material.ANVIL, "cost", Numbers.money(cost), "damage", damage), click -> {
            if (damage > 0) repair(viewer, cost, pane);
        });
    }

    private void renderLevels(Player viewer, ItemStack item, Ench e, int max, Pane pane) {
        var lay = layout();
        final int INFO_SLOT = lay.slot('N');
        final int[] LEVEL_SLOTS = lay.all('L');
        int current = level(item, e);
        int cap = rankCap(viewer);
        Enchantment conflict = conflict(item, e);
        pane.content(INFO_SLOT, Icons.of(gui(), "enchant-menu.info-chosen", Material.ENCHANTED_BOOK,
                "name", name(e), "color", color(e)), null);
        double off = discount();
        for (int i = 0; i < LEVEL_SLOTS.length && i < max; i++) {
            int level = i + 1;
            double price = price(e, level);
            boolean afford = GenMenuApi.money().balance(viewer) >= price;
            String state = level <= current ? "owned" : conflict != null ? "conflict" : level > cap ? "locked"
                    : level == current + 1 ? (afford ? "buy" : "poor") : "previous";
            String priceText = off > 0
                    ? Text.fill(gui().str("enchant-menu.price-discount", "&c&m%base%&r &a%price%"),
                    "base", Numbers.money(basePrice(e, level)), "price", Numbers.money(price))
                    : Text.fill(gui().str("enchant-menu.price", "&a%price%"), "price", Numbers.money(price));
            Object[] ph = {"name", name(e), "color", color(e), "level", roman(level), "price", priceText,
                    "conflict", conflict == null ? "" : name(new Ench(conflict.getKey().getKey(), conflict))};
            Material m = switch (state) {
                case "owned" -> Material.LIME_STAINED_GLASS_PANE;
                case "buy", "poor" -> Material.YELLOW_STAINED_GLASS_PANE;
                default -> Material.RED_STAINED_GLASS_PANE;
            };
            ItemStack icon = Icons.of(gui(), "enchant-menu.level-" + state, m, ph);
            icon.setAmount(level);
            pane.content(LEVEL_SLOTS[i], icon, click -> {
                if (click == ClickType.LEFT && level(item, e) + 1 == level && level <= rankCap(viewer)) {
                    buy(viewer, e, level, pane);
                }
            });
        }
    }

    private ItemStack selectedItem(ItemStack item) {
        List<String> lore = new ArrayList<>(gui().list("enchant-menu.selected.lore-top"));
        List<Ench> on = applied(item);
        if (on.isEmpty()) {
            lore.addAll(gui().list("enchant-menu.selected.none"));
        } else {
            for (Ench e : on) {
                lore.add(Text.fill(gui().str("enchant-menu.selected.line", "&7| %color%%name% %level%"),
                        "color", color(e), "name", name(e), "level", level(item, e)));
            }
        }
        lore.addAll(gui().list("enchant-menu.selected.lore-bottom"));
        return Icons.withLore(item, Tiers.color(gui(), item.getType()) + Tiers.pretty(item.getType()), lore);
    }

    // ------------------------------------------------------------------ actions

    private void buy(Player p, Ench e, int level, Pane pane) {
        ItemStack item = item(p);
        if (item == null || plugin.denyInCombat(p)) return;
        Enchantment has = conflict(item, e);
        if (has != null) {
            plugin.send(p, "enchant-conflict", "enchant", name(new Ench(has.getKey().getKey(), has)));
            plugin.sounds().error(p);
            return;
        }
        double price = price(e, level);
        if (!GenMenuApi.money().take(p, price)) {
            plugin.send(p, "not-enough-money", "price", Numbers.money(price),
                    "balance", Numbers.money(GenMenuApi.money().balance(p)));
            plugin.sounds().error(p);
            return;
        }
        setLevel(item, e, level);
        GenCorePlugin.instance().itemStyle().restyle(item);
        save(p);
        plugin.send(p, "enchanted", "enchant", color(e) + name(e), "level", roman(level),
                "price", Numbers.money(price));
        plugin.sounds().success(p);
        pane.redraw();
    }

    /** Removes an enchantment entirely (Pika), part of what its levels cost back. */
    private void removeAll(Player p, Ench e) {
        ItemStack item = item(p);
        if (item == null || level(item, e) <= 0) return;
        double refund = refund(item, e);
        setLevel(item, e, 0);
        GenCorePlugin.instance().itemStyle().restyle(item);
        save(p);
        GenMenuApi.money().give(p, refund);
        plugin.send(p, "enchant-removed-all", "enchant", color(e) + name(e), "refund", Numbers.money(refund));
        plugin.sounds().success(p);
    }

    private void repair(Player p, double cost, Pane pane) {
        if (plugin.denyInCombat(p)) return;
        ItemStack item = item(p);
        if (item == null || !(item.getItemMeta() instanceof Damageable d)) return;
        if (!GenMenuApi.money().take(p, cost)) {
            plugin.send(p, "not-enough-money", "price", Numbers.money(cost),
                    "balance", Numbers.money(GenMenuApi.money().balance(p)));
            plugin.sounds().error(p);
            return;
        }
        d.setDamage(0);
        item.setItemMeta(d);
        GenCorePlugin.instance().itemStyle().restyle(item);
        save(p);
        plugin.send(p, "enchant-repaired", "price", Numbers.money(cost));
        plugin.sounds().success(p);
        pane.redraw();
    }

    // ------------------------------------------------------------------ remove menus (Pika)

    /** A menu of this tab outside the main frame; closing it (not moving to another one) gives the item back. */
    private abstract class Sub extends Gui {
        final SubMenus nav;
        private boolean moving;

        Sub(Player viewer, SubMenus nav) {
            super(viewer);
            this.nav = nav;
        }

        void go(Gui next) {
            moving = true;
            nav.open(next);
        }

        void back() {
            moving = true;
            nav.back();
        }

        @Override
        protected void closed() {
            if (!moving) nav.abandoned();
            moving = true;
        }
    }

    /** "Remove an enchantment...": the item on top, one book per enchantment from slot 10. */
    private final class RemoveMenu extends Sub {
        RemoveMenu(Player viewer, SubMenus nav) {
            super(viewer, nav);
        }

        @Override
        protected int rows() {
            return com.dex.gencore.gui.Layout.menu(gui(), "enchant-remove").rows(4);
        }

        @Override
        protected String title() {
            return gui().str("enchant-remove.title", "Remove an enchantment...");
        }

        @Override
        protected void draw() {
            ItemStack item = item(viewer);
            if (item == null) return;
            var l = com.dex.gencore.gui.Layout.menu(gui(), "enchant-remove");
            set(l.slot('I'), selectedItem(item), null);
            int[] slots = l.all('O');
            int i = 0;
            for (Ench e : applied(item)) {
                if (i >= slots.length) break;
                Object[] ph = {"name", name(e), "color", color(e), "level", roman(level(item, e)),
                        "refund", Numbers.money(refund(item, e))};
                set(slots[i++], Icons.of(gui(), "enchant-remove.entry", Material.ENCHANTED_BOOK, ph),
                        click -> go(new ConfirmRemove(viewer, nav, e)));
            }
        }
    }

    /** "Confirm removal...": 11 confirm, 15 cancel (back to the remove menu). */
    private final class ConfirmRemove extends Sub {
        private final Ench ench;

        ConfirmRemove(Player viewer, SubMenus nav, Ench ench) {
            super(viewer, nav);
            this.ench = ench;
        }

        @Override
        protected int rows() {
            return com.dex.gencore.gui.Layout.menu(gui(), "enchant-remove.confirm-menu").rows(3);
        }

        @Override
        protected String title() {
            return gui().str("enchant-remove.confirm-title", "Confirm removal...");
        }

        @Override
        protected void draw() {
            ItemStack item = item(viewer);
            if (item == null) return;
            Object[] ph = {"name", name(ench), "color", color(ench), "level", roman(level(item, ench)),
                    "refund", Numbers.money(refund(item, ench))};
            var l = com.dex.gencore.gui.Layout.menu(gui(), "enchant-remove.confirm-menu");
            set(l.slot('I'), selectedItem(item), null);
            set(l.slot('Y'), Icons.of(gui(), "enchant-remove.confirm", Material.LIME_STAINED_GLASS_PANE, ph), click -> {
                removeAll(viewer, ench);
                ItemStack now = item(viewer);
                if (now != null && !applied(now).isEmpty()) {
                    go(new RemoveMenu(viewer, nav));
                } else {
                    plugin.send(viewer, "enchant-none-to-remove");
                    back();
                }
            });
            set(l.slot('N'), Icons.of(gui(), "enchant-remove.cancel", Material.RED_STAINED_GLASS_PANE, ph), click -> {
                plugin.sounds().click(viewer);
                go(new RemoveMenu(viewer, nav));
            });
        }
    }

    private static String pretty(String key) {
        StringBuilder sb = new StringBuilder();
        for (String part : key.split("_")) {
            if (part.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(part.charAt(0))).append(part.substring(1));
        }
        return sb.toString();
    }

    static String roman(int n) {
        String[] r = {"-", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX", "X"};
        return n >= 0 && n < r.length ? r[n] : String.valueOf(n);
    }
}
