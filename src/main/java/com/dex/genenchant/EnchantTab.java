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
 * {@code enchant} (Pika "Chọn vật phẩm..." / "Chọn phù phép..." / "Upgrading X..."). A click on an item of
 * the inventory picks it: the menu shows a copy (slot 5), the real item stays in its slot and every change is
 * written onto it - nothing to give back, nothing to lose or duplicate. Slots: 12-16 / 21-25 the item's
 * enchantments (gray panes when none), 29 help / the chosen enchantment, 30-34 / 39-43 its levels (gray bundles
 * before one is chosen; then a pane per level, amount = level: lime owned, yellow next, red locked), 48 remove
 * (Pika "Gỡ phù phép..." then "Xác nhận gỡ..."), 49 weapon skins (owner 11/12/2026), 50 armor trims (armor only),
 * 51 repair.
 * Pickaxes have GenPvP's own Strength I - V (1 more hit on protection blocks per level, {@link CustomEnchants}).
 */
public final class EnchantTab implements MenuTab {

    /** enchant-menu.layout (content 5 x 7): I item, E enchantments, N information, L levels. */
    private com.dex.gencore.gui.Layout layout() {
        return com.dex.gencore.gui.Layout.tab(gui(), "enchant-menu");
    }

    private static final int REMOVE_SLOT = 48;
    private static final int SKINS_SLOT = 49;
    private static final int TRIMS_SLOT = 50;
    private static final int REPAIR_SLOT = 51;

    /** An enchantment of the menu: vanilla, or one of GenPvP's own ({@code vanilla == null}). */
    private record Ench(String key, Enchantment vanilla) {
    }

    private final GenEnchantPlugin plugin;
    /** viewer -> the picked inventory slot (the item itself never leaves the inventory). */
    private final Map<UUID, Pick> held = new HashMap<>();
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
        if (item(viewer) == null) return gui().str("enchant-menu.title-pick", "Chọn vật phẩm...");
        Ench e = chosen.containsKey(u) ? ench(chosen.get(u)) : null;
        if (e == null) return gui().str("enchant-menu.title-enchant", "Chọn phù phép...");
        return Text.fill(gui().str("enchant-menu.title-upgrading", "Nâng cấp %name%..."), "name", name(e));
    }

    // ------------------------------------------------------------------ the picked item

    /** The inventory slot picked in the menu and how the item looked then. */
    private record Pick(int slot, ItemStack snapshot) {
    }

    /**
     * The real item stays in its inventory slot (owner 22/11/2026): the menu only shows a copy and every change is
     * written straight onto the real item. Nothing leaves the inventory, so a crash or a full inventory never loses
     * it and the copy in the menu cannot be duplicated. While a menu is open no click can move the item
     * ({@link com.dex.gencore.gui.GuiListener} cancels them all); each change checks it is still the same item.
     */
    private ItemStack item(Player p) {
        UUID u = p.getUniqueId();
        Pick pk = held.get(u);
        if (pk == null) return null;
        ItemStack real = pk.slot() < p.getInventory().getSize() ? p.getInventory().getItem(pk.slot()) : null;
        if (real == null || real.getAmount() != pk.snapshot().getAmount() || !real.isSimilar(pk.snapshot())) {
            held.remove(u);
            chosen.remove(u);
            return null;
        }
        return real;
    }

    /** Writes the changed copy into the item's slot. */
    private void store(Player p, ItemStack changed) {
        Pick pk = held.get(p.getUniqueId());
        if (pk == null) return;
        p.getInventory().setItem(pk.slot(), changed);
        held.put(p.getUniqueId(), new Pick(pk.slot(), changed.clone()));
    }

    /** Forgets the picked item and the choices (the item never left the inventory). */
    private void release(Player p) {
        held.remove(p.getUniqueId());
        chosen.remove(p.getUniqueId());
    }

    /** Older versions kept the item in the menu: one left by a crash comes back on join. */
    public static final String SAVED_KEY = "enchant-held";

    public static void recover(GenEnchantPlugin plugin, Player p) {
        String v = GenMenuApi.profile(p.getUniqueId(), SAVED_KEY);
        if (v == null || v.isEmpty()) return;
        GenMenuApi.profile(p.getUniqueId(), SAVED_KEY, null);
        try {
            ItemStack it = ItemStack.deserializeBytes(java.util.Base64.getDecoder().decode(v));
            GenMenuApi.deliver(p.getUniqueId(), List.of(it));
            plugin.send(p, "enchant-recovered");
        } catch (RuntimeException ex) {
            plugin.getLogger().severe("Could not give back the enchanting item of " + p.getName() + ": " + v);
        }
    }

    @Override
    public void left(Player viewer) {
        release(viewer);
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
        ItemStack real = viewer.getInventory().getItem(slot);
        if (real == null || real.getType().isAir()) return;
        release(viewer);
        held.put(viewer.getUniqueId(), new Pick(slot, real.clone()));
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

    /** Level of an enchantment key on an item (vanilla or GenPvP's own). */
    static int levelOf(ItemStack item, String key) {
        if (CustomEnchants.isCustom(key)) return CustomEnchants.level(item, key);
        Enchantment e = vanilla(key);
        return e == null ? 0 : item.getEnchantmentLevel(e);
    }

    static Enchantment vanillaOf(String key) {
        return vanilla(key);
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
    private Enchantment conflict(ItemStack item, Ench e) {
        if (e.vanilla() == null) return null;
        for (Enchantment has : item.getEnchantments().keySet()) {
            if (!has.equals(e.vanilla()) && has.conflictsWith(e.vanilla()) && !allowedTogether(has, e.vanilla())) return has;
        }
        return null;
    }

    /**
     * {@code enchant.allow-together}: pairs vanilla calls conflicting that may sit on one item anyway (owner
     * 01/12/2026, like Pika: Multishot + Piercing on a crossbow; the game runs both fine once they are on it).
     */
    private boolean allowedTogether(Enchantment a, Enchantment b) {
        String ka = a.getKey().getKey();
        String kb = b.getKey().getKey();
        for (String pair : cfg().list("enchant.allow-together")) {
            String p = pair.toLowerCase(java.util.Locale.ROOT).replace("[", "").replace("]", "").replace(" ", "");
            String[] two = p.split("[,+]");
            if (two.length != 2) continue;
            if ((two[0].equals(ka) && two[1].equals(kb)) || (two[0].equals(kb) && two[1].equals(ka))) return true;
        }
        return false;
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

    // ------------------------------------------------------------------ rank of the top levels (owner 01/12/2026)

    /**
     * Rank needed for a level (no Xu, so it is not pay-to-win: rank + money): {@code enchant.rank-levels}. Level V:
     * {@code level-5.<enchant>} (one rank, or one per item type with {@code default}), else {@code level-5.default}.
     * Level VI and above: {@code level-6...} when written, else the rank after level V's on the ladder. Null = none.
     */
    String neededRank(ItemStack item, Ench e, int level) {
        Cfg r = cfg().section("enchant.rank-levels");
        if (r == null || !r.bool("enabled", true)) return null;
        String type = type(item.getType());
        // levels.<enchant>: { <level>: <rank> } (or per item type { boots: {..} }): the rank of the highest written
        // level not above this one; an enchant written here follows only this (owner 01/12/2026: Fire Aspect IV Hero)
        Cfg per = r.section("levels." + e.key());
        if (per != null || r.fileHas("levels." + e.key()) || r.has("levels." + e.key())) {
            Cfg byType = per == null ? null : per.section(type);
            Cfg map = byType != null && !byType.keys().isEmpty() ? byType : per;
            String best = null;
            int bestLevel = 0;
            if (map != null) {
                for (String k : map.keys()) {
                    int l;
                    try {
                        l = Integer.parseInt(k.trim());
                    } catch (NumberFormatException ex) {
                        continue;
                    }
                    if (l <= level && l > bestLevel) {
                        bestLevel = l;
                        best = map.str(k, null);
                    }
                }
            }
            return best == null || best.isBlank() ? null : best;
        }
        if (level < 5) return null;
        String five = rankFor(r, "level-5", e.key(), type, "hero");
        if (level == 5) return five;
        String six = rankFor(r, "level-6", e.key(), type, null);
        if (six != null && !six.isBlank()) return six;
        List<String> ladder = r.list("ladder");
        int i = ladder.indexOf(five);
        return i >= 0 && i + 1 < ladder.size() ? ladder.get(i + 1) : five;
    }

    private static String rankFor(Cfg r, String level, String key, String type, String fallback) {
        String node = level + "." + key;
        String def = r.str(level + ".default", fallback);
        // a map per item type ({ boots: hero, ... }) only when it really has keys: GenCore's section() also answers
        // for a plain value of the server's file ("sharpness: champion"), which then fell back to the default
        Cfg perType = r.section(node);
        if (perType != null && !perType.keys().isEmpty()) {
            return r.str(node + "." + type, r.str(node + ".default", def));
        }
        return r.str(node, def);
    }

    /** Has the rank (or a higher one: LuckPerms groups inherit, {@code rank-levels.permission}). */
    boolean hasRank(Player p, String rank) {
        if (rank == null) return true;
        String perm = cfg().str("enchant.rank-levels.permission", "gencore.kit.%rank%").replace("%rank%", rank);
        return p.hasPermission(perm);
    }

    /** {@code enchant.xu-prices.<enchant>.<level>}: Xu that replace the rank for that level, 0 = no Xu way. */
    long xuPrice(Ench e, int level) {
        return cfg().longValue("enchant.xu-prices." + e.key() + "." + level, 0);
    }

    /** Exactly as the /ranks menu shows it (GenShop), else rank-levels.names. */
    String rankName(String rank) {
        String shop;
        try {
            shop = GenMenuApi.rankName(rank);
        } catch (LinkageError olderGenCore) {
            // GenCore older than the rank name lookup: the names of config.yml
            shop = null;
        }
        return shop != null ? shop : cfg().str("enchant.rank-levels.names." + rank, rank);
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
        // owner 01/12/2026: removing gives no money back (kit / boss / voucher gear came enchanted for free, removing
        // its enchants printed money); enchant.remove-refund-percent is no longer used
        return 0;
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
            drawFooter(viewer, null, pane);
            return;
        }
        pane.content(ITEM_SLOT, selectedItem(item), click -> {
            release(viewer);
            pane.redraw();
        });
        Map<Ench, Integer> offered = offered(item);
        Ench chosenE = chosen.containsKey(u) ? ench(chosen.get(u)) : null;
        if (chosenE != null && !offered.containsKey(chosenE)) chosenE = null;
        int i = 0;
        for (Map.Entry<Ench, Integer> en : offered.entrySet()) {
            Ench e = en.getKey();
            Object[] ph = {"name", name(e), "color", color(e),
                    "max", roman(plugin.limitBreak().unlocked(item, e.key(), en.getValue()))};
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
        drawFooter(viewer, item, pane);
    }

    /**
     * Remove / trims / repair (owner 30/11/2026): always shown so players know what they are; without an item a
     * click says to pick one, each button says why it cannot be used.
     */
    private void drawFooter(Player viewer, ItemStack item, Pane pane) {
        pane.slot(REMOVE_SLOT, Icons.of(gui(), "enchant-menu.remove", Material.GRINDSTONE,
                "refund", Numbers.format(cfg().num("enchant.remove-refund-percent", 10))), click -> {
            if (item == null) {
                pickFirst(viewer);
                return;
            }
            if (applied(item).isEmpty()) {
                plugin.send(viewer, "enchant-none-to-remove");
                plugin.sounds().error(viewer);
                return;
            }
            plugin.sounds().click(viewer);
            pane.sub().open(new RemoveMenu(viewer, pane.sub()));
        });
        pane.slot(SKINS_SLOT, Icons.of(gui(), "enchant-menu.skins", Material.NETHERITE_SWORD), click -> {
            if (item == null) {
                pickFirst(viewer);
                return;
            }
            if (!plugin.skins().anyFits(item.getType())) {
                plugin.send(viewer, "skin-weapon-only");
                plugin.sounds().error(viewer);
                return;
            }
            plugin.sounds().click(viewer);
            pane.sub().open(new SkinMenu(viewer, pane.sub()));
        });
        pane.slot(TRIMS_SLOT, Icons.of(gui(), "enchant-menu.trims", Material.SMITHING_TABLE), click -> {
            if (item == null) {
                pickFirst(viewer);
                return;
            }
            if (!isArmor(item.getType())) {
                plugin.send(viewer, "trim-armor-only");
                plugin.sounds().error(viewer);
                return;
            }
            if (!trimTier(item.getType())) {
                plugin.send(viewer, "trim-tier-only");
                plugin.sounds().error(viewer);
                return;
            }
            plugin.sounds().click(viewer);
            pane.sub().open(new TrimMenu(viewer, pane.sub()));
        });
        int damage = item != null && item.getItemMeta() instanceof Damageable d ? d.getDamage() : 0;
        double cost = damage * cfg().num("enchant.repair-cost-per-point", 50);
        String repairIcon = item == null ? "enchant-menu.repair-empty" : damage <= 0 ? "enchant-menu.repair-full"
                : "enchant-menu.repair";
        pane.slot(REPAIR_SLOT, Icons.of(gui(), repairIcon, Material.ANVIL, "cost", Numbers.money(cost), "damage", damage),
                click -> {
                    if (item == null) {
                        pickFirst(viewer);
                    } else if (!(item.getItemMeta() instanceof Damageable)) {
                        plugin.send(viewer, "enchant-repair-cannot");
                        plugin.sounds().error(viewer);
                    } else if (damage <= 0) {
                        plugin.send(viewer, "enchant-repair-full");
                        plugin.sounds().error(viewer);
                    } else {
                        repair(viewer, cost, pane);
                    }
                });
    }

    private void pickFirst(Player p) {
        plugin.send(p, "enchant-pick-first");
        plugin.sounds().error(p);
    }

    /**
     * Owner 06/12/2026: trims go on iron armor and better (config.yml trims.armor-materials, default IRON, DIAMOND,
     * NETHERITE; leather, chainmail, gold, turtle no).
     */
    private boolean trimTier(Material m) {
        String name = m.name();
        int cut = name.indexOf('_');
        String tier = cut < 0 ? name : name.substring(0, cut);
        java.util.List<String> tiers = cfg().list("trims.armor-materials");
        if (tiers.isEmpty()) tiers = java.util.List.of("IRON", "DIAMOND", "NETHERITE");
        for (String t : tiers) {
            if (t != null && t.trim().equalsIgnoreCase(tier)) return true;
        }
        return false;
    }

    static boolean isArmor(Material m) {
        String t = type(m);
        return t.equals("helmet") || t.equals("chestplate") || t.equals("leggings") || t.equals("boots");
    }

    private void renderLevels(Player viewer, ItemStack item, Ench e, int max, Pane pane) {
        var lay = layout();
        final int INFO_SLOT = lay.slot('N');
        final int[] LEVEL_SLOTS = lay.all('L');
        int current = level(item, e);
        int cap = rankCap(viewer);
        // Sách Phá Giới Hạn (12/12/2026): levels above /enchants' own shown up to limit-break.max, opened by books
        int base = max;
        int open = plugin.limitBreak().unlocked(item, e.key(), base);
        int limit = plugin.limitBreak().max(e.key());
        if (limit > base) max = limit;
        Enchantment conflict = conflict(item, e);
        pane.content(INFO_SLOT, Icons.of(gui(), "enchant-menu.info-chosen", Material.ENCHANTED_BOOK,
                "name", name(e), "color", color(e)), null);
        double off = discount();
        for (int i = 0; i < LEVEL_SLOTS.length && i < max; i++) {
            int level = i + 1;
            double over = level > base ? plugin.limitBreak().price(e.key(), level, base) : -1;
            double price = over >= 0 ? over * (100 - off) / 100.0 : price(e, level);
            boolean afford = GenMenuApi.money().balance(viewer) >= price;
            String need = neededRank(item, e, level);
            long xuCost = xuPrice(e, level);
            String state = level <= current ? "owned" : conflict != null ? "conflict" : level > open ? "limit"
                    : level > cap ? "locked"
                    : level == current + 1 ? (!hasRank(viewer, need) ? (xuCost > 0 ? "xu" : "rank") : afford ? "buy" : "poor")
                    : "previous";
            String priceText = off > 0
                    ? Text.fill(gui().str("enchant-menu.price-discount", "&c&m%base%&r &a%price%"),
                    "base", Numbers.money(over >= 0 ? over : basePrice(e, level)), "price", Numbers.money(price))
                    : Text.fill(gui().str("enchant-menu.price", "&a%price%"), "price", Numbers.money(price));
            Object[] ph = {"name", name(e), "color", color(e), "level", roman(level), "price", priceText,
                    "conflict", conflict == null ? "" : name(new Ench(conflict.getKey().getKey(), conflict)),
                    "rank", need == null ? "" : rankName(need), "xu", Numbers.grouped(xuCost)};
            Material m = switch (state) {
                case "owned" -> Material.LIME_STAINED_GLASS_PANE;
                case "buy", "poor", "rank", "xu" -> Material.YELLOW_STAINED_GLASS_PANE;
                case "limit" -> Material.PURPLE_STAINED_GLASS_PANE;
                default -> Material.RED_STAINED_GLASS_PANE;
            };
            ItemStack icon = Icons.of(gui(), "enchant-menu.level-" + state, m, ph);
            icon.setAmount(level);
            pane.content(LEVEL_SLOTS[i], icon, click -> {
                if (click == ClickType.LEFT && level(item, e) + 1 == level && level <= rankCap(viewer)
                        && level <= plugin.limitBreak().unlocked(item(viewer), e.key(), base)) {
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
        if (level > plugin.limitBreak().unlocked(item, e.key(), offered(item).getOrDefault(e, 0))) {
            plugin.send(p, "limit-need-book", "enchant", color(e) + name(e), "level", roman(level));
            plugin.sounds().error(p);
            return;
        }
        // owner 01/12/2026: level V needs its rank, level VI a higher one (always with money, never Xu)
        String need = neededRank(item, e, level);
        boolean payXu = false;
        if (!hasRank(p, need)) {
            // owner 01/12/2026: some levels (Infinity) can be bought with Xu instead of having the rank
            long xu = xuPrice(e, level);
            if (xu <= 0) {
                plugin.send(p, "enchant-need-rank", "rank", rankName(need), "enchant", color(e) + name(e), "level", roman(level));
                plugin.sounds().error(p);
                return;
            }
            if (!GenMenuApi.takeXu(p, xu)) return;
            payXu = true;
        }
        int base = offered(item).getOrDefault(e, 0);
        double over = level > base ? plugin.limitBreak().price(e.key(), level, base) * (100 - discount()) / 100.0 : -1;
        double price = payXu ? 0 : over >= 0 ? over : price(e, level);
        // GenTutorial: the first level of one enchant per item is free during the tutorial
        if (level == 1 && GenMenuApi.money().balance(p) >= 0
                && GenMenuApi.tutorialFree(p, "enchant:" + item.getType().name() + ":" + e.key())) price = 0;
        if (!GenMenuApi.money().take(p, price)) {
            plugin.send(p, "not-enough-money", "price", Numbers.money(price),
                    "balance", Numbers.money(GenMenuApi.money().balance(p)));
            plugin.sounds().error(p);
            return;
        }
        ItemStack changed = item.clone();
        setLevel(changed, e, level);
        GenCorePlugin.instance().itemStyle().restyle(changed);
        store(p, changed);
        plugin.send(p, "enchanted", "enchant", color(e) + name(e), "level", roman(level),
                "price", Numbers.money(price));
        GenMenuApi.tutorialEvent(p, "enchant:" + changed.getType().name() + ":" + e.key());
        plugin.sounds().success(p);
        pane.redraw();
    }

    /** Removes an enchantment entirely (Pika), part of what its levels cost back. */
    private void removeAll(Player p, Ench e) {
        ItemStack item = item(p);
        if (item == null || level(item, e) <= 0) return;
        double refund = refund(item, e);
        ItemStack changed = item.clone();
        setLevel(changed, e, 0);
        GenCorePlugin.instance().itemStyle().restyle(changed);
        store(p, changed);
        plugin.send(p, "enchant-removed-all", "enchant", color(e) + name(e), "refund", Numbers.money(refund));
        plugin.sounds().success(p);
    }

    private void repair(Player p, double cost, Pane pane) {
        if (plugin.denyInCombat(p)) return;
        ItemStack real = item(p);
        if (real == null) return;
        ItemStack item = real.clone();
        if (!(item.getItemMeta() instanceof Damageable d)) return;
        if (!GenMenuApi.money().take(p, cost)) {
            plugin.send(p, "not-enough-money", "price", Numbers.money(cost),
                    "balance", Numbers.money(GenMenuApi.money().balance(p)));
            plugin.sounds().error(p);
            return;
        }
        d.setDamage(0);
        item.setItemMeta(d);
        GenCorePlugin.instance().itemStyle().restyle(item);
        store(p, item);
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

    /** "Gỡ phù phép...": the item on top, one book per enchantment from slot 10. */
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
            return gui().str("enchant-remove.title", "Gỡ phù phép...");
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

    /** "Xác nhận gỡ...": 11 confirm, 15 cancel (back to the remove menu). */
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
            return gui().str("enchant-remove.confirm-title", "Xác nhận gỡ...");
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

    // ------------------------------------------------------------------ armor trims (owner 30/11/2026)

    /** "Hoạ tiết giáp...": the item on top, every pattern (owned / on the item / not owned), back, remove trim. */
    private final class TrimMenu extends Sub {
        TrimMenu(Player viewer, SubMenus nav) {
            super(viewer, nav);
        }

        @Override
        protected int rows() {
            return com.dex.gencore.gui.Layout.menu(gui(), "enchant-trims").rows(6);
        }

        @Override
        protected String title() {
            return gui().str("enchant-trims.title", "Hoạ tiết giáp...");
        }

        @Override
        protected void draw() {
            ItemStack item = item(viewer);
            if (item == null) return;
            var l = com.dex.gencore.gui.Layout.menu(gui(), "enchant-trims");
            set(l.slot('I'), selectedItem(item), null);
            org.bukkit.inventory.meta.trim.ArmorTrim cur = Trims.current(item);
            int[] slots = l.all('T');
            int i = 0;
            for (String id : Trims.PATTERNS) {
                var pattern = Trims.pattern(id);
                if (pattern == null || i >= slots.length) continue;
                boolean owned = Trims.owns(viewer, id);
                boolean on = cur != null && cur.getPattern().equals(pattern);
                String state = on ? "entry-current" : owned ? "entry-owned" : "entry-locked";
                Object[] ph = {"name", Trims.name(gui(), id), "color", cur == null ? "" : Trims.colorName(gui(), cur)};
                set(slots[i++], Icons.of(gui(), "enchant-trims." + state, Trims.icon(id), ph), click -> {
                    if (!Trims.owns(viewer, id)) {
                        plugin.send(viewer, "trim-locked", "name", Trims.name(gui(), id));
                        plugin.sounds().error(viewer);
                        return;
                    }
                    plugin.sounds().click(viewer);
                    go(new TrimColorMenu(viewer, nav, id));
                });
            }
            set(l.slot('R'), Icons.of(gui(), cur == null ? "enchant-trims.remove-none" : "enchant-trims.remove",
                    Material.BARRIER), click -> {
                if (Trims.current(item(viewer)) == null) {
                    plugin.send(viewer, "trim-none");
                    plugin.sounds().error(viewer);
                    return;
                }
                setTrim(viewer, null, null);
                plugin.send(viewer, "trim-removed");
                plugin.sounds().success(viewer);
                draw();
            });
            set(l.slot('B'), Icons.of(gui(), "enchant-trims.back", Material.ARROW), click -> {
                plugin.sounds().click(viewer);
                back();
            });
        }
    }

    // ------------------------------------------------------------------ weapon skins (owner 11/12/2026)

    /** "Skin trang bị...": the weapon on top, every skin (owned / on the weapon / not owned), back, remove skin. */
    private final class SkinMenu extends Sub {
        SkinMenu(Player viewer, SubMenus nav) {
            super(viewer, nav);
        }

        @Override
        protected int rows() {
            return com.dex.gencore.gui.Layout.menu(gui(), "enchant-skins").rows(4);
        }

        @Override
        protected String title() {
            return gui().str("enchant-skins.title", "Skin trang bị...");
        }

        @Override
        protected void draw() {
            ItemStack item = item(viewer);
            if (item == null) return;
            Skins skins = plugin.skins();
            var l = com.dex.gencore.gui.Layout.menu(gui(), "enchant-skins");
            set(l.slot('I'), selectedItem(item), null);
            Skins.Skin cur = skins.skinOf(item);
            int[] slots = l.all('S');
            int i = 0;
            for (Skins.Skin s : skins.all()) {
                if (i >= slots.length) break;
                boolean owned = skins.owns(viewer, s.id());
                boolean fits = s.fits(item.getType());
                boolean on = cur != null && cur.id().equals(s.id());
                String state = on ? "entry-current" : !owned ? "entry-locked" : !fits ? "entry-wrong-type" : "entry-owned";
                String path = "enchant-skins." + state;
                Object[] ph = {"name", s.name(), "types", skins.typeNames(s)};
                ItemStack icon = skins.icon(fits ? item.getType() : Material.NETHERITE_SWORD, s,
                        Text.fill(gui().str(path + ".name", "%name%"), ph), skins.withBuffs(gui().list(path + ".lore"), s, ph));
                set(slots[i++], icon, click -> {
                    if (!skins.owns(viewer, s.id())) {
                        plugin.send(viewer, "skin-locked", "name", s.name());
                        plugin.sounds().error(viewer);
                        return;
                    }
                    ItemStack real = item(viewer);
                    if (real == null) return;
                    if (!s.fits(real.getType())) {
                        plugin.send(viewer, "skin-wrong-type", "name", s.name(), "types", skins.typeNames(s));
                        plugin.sounds().error(viewer);
                        return;
                    }
                    Skins.Skin now = skins.skinOf(real);
                    if (now != null && now.id().equals(s.id())) {
                        plugin.send(viewer, "skin-already", "name", s.name());
                        plugin.sounds().error(viewer);
                        return;
                    }
                    store(viewer, skins.withSkin(real, s));
                    plugin.send(viewer, "skin-applied", "name", s.name());
                    plugin.sounds().success(viewer);
                    draw();
                });
            }
            set(l.slot('R'), Icons.of(gui(), !skins.tagged(item) ? "enchant-skins.remove-none" : "enchant-skins.remove",
                    Material.BARRIER), click -> {
                ItemStack real = item(viewer);
                if (real == null) return;
                if (!skins.tagged(real)) {
                    plugin.send(viewer, "skin-none");
                    plugin.sounds().error(viewer);
                    return;
                }
                store(viewer, skins.withSkin(real, null));
                plugin.send(viewer, "skin-removed");
                plugin.sounds().success(viewer);
                draw();
            });
            set(l.slot('B'), Icons.of(gui(), "enchant-skins.back", Material.ARROW), click -> {
                plugin.sounds().click(viewer);
                back();
            });
        }
    }

    /** "Chọn màu...": every trim material (all free), a click puts the trim on the item. */
    private final class TrimColorMenu extends Sub {
        private final String pattern;

        TrimColorMenu(Player viewer, SubMenus nav, String pattern) {
            super(viewer, nav);
            this.pattern = pattern;
        }

        @Override
        protected int rows() {
            return com.dex.gencore.gui.Layout.menu(gui(), "enchant-trims.color-menu").rows(4);
        }

        @Override
        protected String title() {
            return Text.fill(gui().str("enchant-trims.color-title", "Chọn màu %name%..."), "name",
                    Text.plain(Trims.name(gui(), pattern)));
        }

        @Override
        protected void draw() {
            ItemStack item = item(viewer);
            if (item == null) return;
            var l = com.dex.gencore.gui.Layout.menu(gui(), "enchant-trims.color-menu");
            set(l.slot('I'), selectedItem(item), null);
            org.bukkit.inventory.meta.trim.ArmorTrim cur = Trims.current(item);
            int[] slots = l.all('C');
            int i = 0;
            for (String id : Trims.COLORS) {
                var mat = Trims.material(id);
                if (mat == null || i >= slots.length) continue;
                boolean on = cur != null && cur.getMaterial().equals(mat) && cur.getPattern().equals(Trims.pattern(pattern));
                Object[] ph = {"name", Trims.name(gui(), pattern), "color", Trims.colorName(gui(), id)};
                set(slots[i++], Icons.of(gui(), on ? "enchant-trims.color-current" : "enchant-trims.color",
                        Trims.colorIcon(id), ph), click -> {
                    if (!Trims.owns(viewer, pattern)) return;
                    setTrim(viewer, pattern, id);
                    plugin.send(viewer, "trim-applied", ph);
                    plugin.sounds().success(viewer);
                    go(new TrimMenu(viewer, nav));
                });
            }
            set(l.slot('B'), Icons.of(gui(), "enchant-trims.back", Material.ARROW), click -> {
                plugin.sounds().click(viewer);
                go(new TrimMenu(viewer, nav));
            });
        }
    }

    /** Puts the trim on the real item ({@code pattern == null} takes it off). */
    private void setTrim(Player p, String pattern, String color) {
        ItemStack real = item(p);
        if (real == null || !(real.getItemMeta() instanceof org.bukkit.inventory.meta.ArmorMeta am)) return;
        if (pattern == null) {
            am.setTrim(null);
        } else {
            var pat = Trims.pattern(pattern);
            var mat = Trims.material(color);
            if (pat == null || mat == null) return;
            am.setTrim(new org.bukkit.inventory.meta.trim.ArmorTrim(mat, pat));
        }
        ItemStack changed = real.clone();
        changed.setItemMeta(am);
        store(p, changed);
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
