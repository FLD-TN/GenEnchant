package com.dex.genenchant;

import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Weapon skins (owner 11/12/2026). A skin is owned for good with the permission genenchant.skin.&lt;id&gt; (like armor
 * trims), given by right-clicking its voucher. In the Enchant menu ("Áp dụng Skin") an owned skin goes on any weapon of
 * its type, as many as the player likes: the weapon takes the skin's 3D model (ItemsAdder) and name, and gets the
 * skin's bonus - a potion effect while held in the main hand and / or % more damage dealt to players (GenCore
 * DamageBonus, summed with the GenItems sets). The skin stays on the weapon when it is dropped or traded.
 */
public final class Skins implements Listener, GenMenuApi.SkinLook, GenMenuApi.DamageBonus {

    /** One skin of skins.yml. */
    public record Skin(String id, String name, List<String> types, String model, int customModelData,
                       Map<PotionEffectType, Integer> potions, double damageVsPlayers, List<String> buffs) {
        public boolean fits(Material m) {
            return types.contains(typeOf(m));
        }
    }

    private final GenEnchantPlugin plugin;
    private final NamespacedKey skinKey;
    private final NamespacedKey voucherKey;
    private final NamespacedKey prevModelKey;
    private final NamespacedKey prevNameKey;
    private final NamespacedKey prevLoreKey;
    private volatile Map<String, Skin> skins = Map.of();
    private volatile Cfg file;
    /** player -> the effects this plugin gave (type -> amplifier), to take them away when the weapon leaves the hand. */
    private final Map<UUID, Map<PotionEffectType, Integer>> given = new HashMap<>();
    /** Skins whose ItemsAdder item was missing, warned once (menus draw icons often). */
    private final java.util.Set<String> warned = java.util.concurrent.ConcurrentHashMap.newKeySet();
    /**
     * player -> skins unlocked a moment ago: LuckPerms applies the permission a little later, so a second voucher
     * clicked in that time is not used up and the menu shows the skin as owned at once.
     */
    private final Map<UUID, java.util.Set<String>> justUnlocked = new HashMap<>();
    private BukkitTask task;

    Skins(GenEnchantPlugin plugin) {
        this.plugin = plugin;
        this.skinKey = new NamespacedKey(plugin, "skin");
        this.voucherKey = new NamespacedKey(plugin, "skin-voucher");
        this.prevModelKey = new NamespacedKey(plugin, "skin-prev-model");
        this.prevNameKey = new NamespacedKey(plugin, "skin-prev-name");
        this.prevLoreKey = new NamespacedKey(plugin, "skin-prev-lore");
    }

    // ------------------------------------------------------------------ config

    void load() {
        Cfg c = Cfg.load(plugin, "skins.yml");
        file = c;
        Map<String, Skin> out = new LinkedHashMap<>();
        for (String id : c.keys("skins")) {
            Cfg s = c.section("skins." + id);
            if (s == null) continue;
            String key = id.toLowerCase(Locale.ROOT);
            List<String> types = new ArrayList<>();
            for (String t : s.list("applies-to")) types.add(t.trim().toUpperCase(Locale.ROOT));
            if (types.isEmpty()) types.add("SWORD");
            // potion: 'strength:0' (one) or potions: ['strength:0', 'speed:0'] (several, 12/12/2026)
            List<String> specs = new ArrayList<>(s.list("potions"));
            String one = s.str("potion", "").trim();
            if (!one.isEmpty()) specs.add(one);
            Map<PotionEffectType, Integer> potions = new LinkedHashMap<>();
            for (String pot : specs) {
                if (pot == null || pot.isBlank()) continue;
                String[] p = pot.trim().split(":", 2);
                PotionEffectType type = Registry.EFFECT.get(NamespacedKey.minecraft(p[0].trim().toLowerCase(Locale.ROOT)));
                if (type == null) {
                    plugin.getLogger().warning("skins.yml " + id + ": unknown potion " + p[0]);
                    continue;
                }
                int amp = 0;
                try {
                    amp = p.length > 1 ? Math.max(0, Integer.parseInt(p[1].trim())) : 0;
                } catch (NumberFormatException ignored) {
                    // level I
                }
                potions.put(type, amp);
            }
            out.put(key, new Skin(key, s.str("name", "&f" + id), List.copyOf(types), s.str("model", "").trim(),
                    s.integer("custom-model-data", 0), Map.copyOf(potions), Math.max(0, s.num("damage-vs-players", 0)),
                    s.list("buffs")));
        }
        skins = out;
        warned.clear();
        restartTask();
    }

    private Cfg gui() {
        return plugin.gui();
    }

    public List<Skin> all() {
        return List.copyOf(skins.values());
    }

    public Skin get(String id) {
        return id == null ? null : skins.get(id.toLowerCase(Locale.ROOT));
    }

    /** SWORD, AXE, BOW... of a material (the part after the last '_'; PICKAXE stays PICKAXE). */
    static String typeOf(Material m) {
        String n = m.name();
        int cut = n.lastIndexOf('_');
        return cut < 0 ? n : n.substring(cut + 1);
    }

    /** Some skin fits the item's type. */
    public boolean anyFits(Material m) {
        for (Skin s : skins.values()) if (s.fits(m)) return true;
        return false;
    }

    public boolean owns(Player p, String id) {
        if (p.hasPermission("genenchant.skin." + id)) return true;
        java.util.Set<String> recent = justUnlocked.get(p.getUniqueId());
        return recent != null && recent.contains(id);
    }

    /** The weapon carries a skin tag, even one no longer in skins.yml (so it can still be taken off). */
    public boolean tagged(ItemStack item) {
        return item != null && item.hasItemMeta()
                && item.getItemMeta().getPersistentDataContainer().has(skinKey, PersistentDataType.STRING);
    }

    /** The skin on a weapon, null when none (or no longer in skins.yml). */
    public Skin skinOf(ItemStack item) {
        if (item == null || !item.hasItemMeta()) return null;
        return get(item.getItemMeta().getPersistentDataContainer().get(skinKey, PersistentDataType.STRING));
    }

    // ------------------------------------------------------------------ texts

    /** "Kiếm, Rìu" of the skin's types (gui.yml enchant-skins.types). */
    public String typeNames(Skin s) {
        List<String> out = new ArrayList<>();
        for (String t : s.types()) out.add(gui().str("enchant-skins.types." + t, t));
        return String.join(gui().str("enchant-skins.types-separator", "&7, &e"), out);
    }

    /** Lines of a list where a line holding only %buffs% becomes the skin's buff lines (with a bullet). */
    public List<String> withBuffs(List<String> lines, Skin s, Object... ph) {
        String bullet = gui().str("enchant-skins.buff-line", "&7&l◦&7 %buff%");
        List<String> out = new ArrayList<>();
        for (String line : lines) {
            if (line.trim().equals("%buffs%")) {
                for (String b : s.buffs()) out.add(Text.fill(bullet, "buff", b));
            } else {
                out.add(Text.fill(line, ph));
            }
        }
        return out;
    }

    @Override
    public String name(ItemStack item) {
        Skin s = skinOf(item);
        return s == null ? null : s.name();
    }

    @Override
    public List<String> lore(ItemStack item) {
        // GenItems draws one extra block of lines through SkinLook: the skin, then Sách Phá Giới Hạn (12/12/2026)
        List<String> out = new ArrayList<>();
        Skin s = skinOf(item);
        if (s != null) out.addAll(withBuffs(gui().list("enchant-skins.item-lore"), s, "name", s.name()));
        if (plugin.limitBreak() != null) out.addAll(plugin.limitBreak().lore(item));
        return out;
    }

    // ------------------------------------------------------------------ the model

    /** Puts the skin's model on the meta: ia:&lt;namespace:id&gt; copies the ItemsAdder item's model, else an item model key. */
    void applyModel(ItemMeta meta, Skin s) {
        NamespacedKey model = null;
        int cmd = s.customModelData();
        if (s.model().startsWith("ia:")) {
            ItemStack ia = itemsAdder(s.model().substring(3));
            if (ia != null && ia.hasItemMeta()) {
                ItemMeta im = ia.getItemMeta();
                model = im.hasItemModel() ? im.getItemModel() : ia.getType().getKey();
                // the whole component (ItemsAdder may use floats or strings), unless skins.yml sets a number
                if (cmd == 0 && im.hasCustomModelDataComponent()) {
                    meta.setCustomModelDataComponent(im.getCustomModelDataComponent());
                }
            } else if (warned.add(s.id())) {
                plugin.getLogger().warning("Skin " + s.id() + ": ItemsAdder item " + s.model().substring(3)
                        + " not found (ItemsAdder missing, not loaded yet, or /iazip not run)");
            }
        } else if (!s.model().isEmpty()) {
            model = NamespacedKey.fromString(s.model().toLowerCase(Locale.ROOT));
        }
        if (model != null) meta.setItemModel(model);
        if (cmd != 0) meta.setCustomModelData(cmd);
    }

    /** CustomStack.getInstance(id).getItemStack() of ItemsAdder, by reflection (no hard dependency). */
    private ItemStack itemsAdder(String id) {
        if (!Bukkit.getPluginManager().isPluginEnabled("ItemsAdder")) return null;
        try {
            Class<?> cs = Class.forName("dev.lone.itemsadder.api.CustomStack");
            Object stack = cs.getMethod("getInstance", String.class).invoke(null, id);
            return stack == null ? null : (ItemStack) cs.getMethod("getItemStack").invoke(stack);
        } catch (ReflectiveOperationException | LinkageError ex) {
            return null;
        }
    }

    // ------------------------------------------------------------------ apply / remove

    /** A copy of the weapon with the skin on ({@code s == null} takes the skin off). */
    public ItemStack withSkin(ItemStack item, Skin s) {
        ItemStack out = item.clone();
        ItemMeta meta = out.getItemMeta();
        if (meta == null) return out;
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        boolean had = pdc.has(skinKey, PersistentDataType.STRING);
        // the look before the first skin: given back when the skin comes off
        if (!had) {
            pdc.set(prevModelKey, PersistentDataType.STRING, meta.hasItemModel() ? meta.getItemModel().toString() : "");
            try {
                if (meta.hasCustomModelData()) pdc.set(new NamespacedKey(plugin, "skin-prev-cmd"),
                        PersistentDataType.INTEGER, meta.getCustomModelData());
            } catch (RuntimeException ignored) {
                // a model data of strings / flags only: nothing to give back as a number
            }
        }
        // without GenItems the name / lore are written here, so the old ones are kept to give back
        boolean styled = GenMenuApi.gearStyler() != null;
        if (!styled && !had) {
            var gson = GsonComponentSerializer.gson();
            if (meta.hasDisplayName()) pdc.set(prevNameKey, PersistentDataType.STRING, gson.serialize(meta.displayName()));
            List<Component> oldLore = meta.lore();
            if (oldLore != null && !oldLore.isEmpty()) {
                StringBuilder sb = new StringBuilder();
                for (Component c : oldLore) sb.append(gson.serialize(c)).append('\n');
                pdc.set(prevLoreKey, PersistentDataType.STRING, sb.toString());
            }
        }
        if (s == null) {
            pdc.remove(skinKey);
            String prev = pdc.get(prevModelKey, PersistentDataType.STRING);
            meta.setItemModel(prev == null || prev.isEmpty() ? null : NamespacedKey.fromString(prev));
            NamespacedKey cmdKey = new NamespacedKey(plugin, "skin-prev-cmd");
            Integer prevCmd = pdc.get(cmdKey, PersistentDataType.INTEGER);
            meta.setCustomModelData(prevCmd);
            pdc.remove(prevModelKey);
            pdc.remove(cmdKey);
            if (!styled) {
                var gson = GsonComponentSerializer.gson();
                String n = pdc.get(prevNameKey, PersistentDataType.STRING);
                meta.displayName(n == null ? null : gson.deserialize(n));
                String l = pdc.get(prevLoreKey, PersistentDataType.STRING);
                List<Component> lore = new ArrayList<>();
                if (l != null) for (String line : l.split("\n")) if (!line.isEmpty()) lore.add(gson.deserialize(line));
                meta.lore(lore.isEmpty() ? null : lore);
            }
            pdc.remove(prevNameKey);
            pdc.remove(prevLoreKey);
        } else {
            pdc.set(skinKey, PersistentDataType.STRING, s.id());
            // a skin over another: back to the old look first, then the new model
            String prev = pdc.get(prevModelKey, PersistentDataType.STRING);
            meta.setItemModel(prev == null || prev.isEmpty() ? null : NamespacedKey.fromString(prev));
            meta.setCustomModelData(pdc.get(new NamespacedKey(plugin, "skin-prev-cmd"), PersistentDataType.INTEGER));
            applyModel(meta, s);
            if (!styled) {
                meta.displayName(Text.color(s.name()).decoration(TextDecoration.ITALIC, false));
                List<Component> lore = new ArrayList<>();
                for (String line : lore(withId(out, s))) lore.add(Text.color(line).decoration(TextDecoration.ITALIC, false));
                meta.lore(lore);
            }
        }
        out.setItemMeta(meta);
        var styler = GenMenuApi.gearStyler();
        if (styler != null) styler.restyle(out);
        return out;
    }

    /** A throwaway copy carrying only the skin id, for reading its lore before the meta is written. */
    private ItemStack withId(ItemStack base, Skin s) {
        ItemStack t = new ItemStack(base.getType());
        ItemMeta m = t.getItemMeta();
        if (m != null) {
            m.getPersistentDataContainer().set(skinKey, PersistentDataType.STRING, s.id());
            t.setItemMeta(m);
        }
        return t;
    }

    /** The skin's look on a menu icon (the model of the skin on the given material). */
    public ItemStack icon(Material base, Skin s, String name, List<String> lore) {
        ItemStack it = com.dex.gencore.gui.Icons.of(base, name, lore);
        ItemMeta meta = it.getItemMeta();
        if (meta != null) {
            applyModel(meta, s);
            meta.addItemFlags(ItemFlag.values());
            it.setItemMeta(meta);
        }
        return it;
    }

    // ------------------------------------------------------------------ vouchers

    /** A voucher of the skin (gui.yml enchant-skins.voucher). */
    public ItemStack voucher(Skin s, int amount) {
        String path = "enchant-skins.voucher";
        Material m = com.dex.gencore.gui.Icons.material(gui().str(path + ".material", "PAPER"), Material.PAPER);
        List<String> lore = withBuffs(gui().list(path + ".lore"), s, "name", s.name(), "types", typeNames(s));
        ItemStack it = new ItemStack(m, Math.max(1, Math.min(64, amount)));
        ItemMeta meta = it.getItemMeta();
        if (meta == null) return it;
        meta.displayName(Text.color(Text.fill(gui().str(path + ".name", "&8[&#9DBCE4Skin&8] %name%"), "name", s.name()))
                .decoration(TextDecoration.ITALIC, false));
        List<Component> comps = new ArrayList<>();
        for (String l : lore) comps.add(Text.color(l).decoration(TextDecoration.ITALIC, false));
        meta.lore(comps);
        applyModel(meta, s);
        if (gui().bool(path + ".glint", false)) meta.setEnchantmentGlintOverride(true);
        meta.addItemFlags(ItemFlag.values());
        meta.getPersistentDataContainer().set(voucherKey, PersistentDataType.STRING, s.id());
        meta.setMaxStackSize(64);
        it.setItemMeta(meta);
        return it;
    }

    /** Right-click a voucher: the skin is owned for good, one voucher used. Owned already = the voucher stays. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        ItemStack it = event.getItem();
        if (it == null || !it.hasItemMeta()) return;
        String id = it.getItemMeta().getPersistentDataContainer().get(voucherKey, PersistentDataType.STRING);
        if (id == null) return;
        event.setCancelled(true);
        Player p = event.getPlayer();
        Skin s = get(id);
        if (s == null) {
            plugin.send(p, "skin-voucher-unknown");
            plugin.sounds().error(p);
            return;
        }
        if (owns(p, s.id())) {
            plugin.send(p, "skin-voucher-owned", "name", s.name());
            plugin.sounds().error(p);
            return;
        }
        if (!Bukkit.getPluginManager().isPluginEnabled("LuckPerms")) {
            plugin.send(p, "skin-voucher-no-perms");
            plugin.sounds().error(p);
            plugin.getLogger().warning("Skin voucher of " + p.getName() + " not used: LuckPerms is not enabled");
            return;
        }
        EquipmentSlot hand = event.getHand() == null ? EquipmentSlot.HAND : event.getHand();
        ItemStack inHand = p.getInventory().getItem(hand);
        if (!inHand.isSimilar(it)) return;
        inHand.setAmount(inHand.getAmount() - 1);
        p.getInventory().setItem(hand, inHand.getAmount() <= 0 ? null : inHand);
        unlock(p.getName(), s.id(), true);
        justUnlocked.computeIfAbsent(p.getUniqueId(), k -> new java.util.HashSet<>()).add(s.id());
        UUID u = p.getUniqueId();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            java.util.Set<String> r = justUnlocked.get(u);
            if (r != null && r.remove(s.id()) && r.isEmpty()) justUnlocked.remove(u);
        }, 20L * 60);
        plugin.send(p, "skin-unlocked", "name", s.name());
        plugin.sounds().success(p);
    }

    /** genenchant.skin.&lt;id&gt; through LuckPerms (permanent). */
    void unlock(String player, String id, boolean give) {
        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "lp user " + player
                + (give ? " permission set genenchant.skin." + id + " true" : " permission unset genenchant.skin." + id));
    }

    // ------------------------------------------------------------------ bonuses

    private Skin held(Player p) {
        return skinOf(p.getInventory().getItemInMainHand());
    }

    @Override
    public double dealt(Player attacker, LivingEntity victim) {
        if (!(victim instanceof Player)) return 0;
        Skin s = held(attacker);
        return s == null || !owns(attacker, s.id()) ? 0 : s.damageVsPlayers();
    }

    @Override
    public double taken(Player victim, Player attacker) {
        return 0;
    }

    private void restartTask() {
        if (task != null) task.cancel();
        long every = Math.max(2, file.longValue("check-ticks", 10));
        task = Bukkit.getScheduler().runTaskTimer(plugin, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) check(p);
        }, every, every);
    }

    void stop() {
        if (task != null) task.cancel();
        task = null;
        for (Player p : Bukkit.getOnlinePlayers()) takeEffect(p);
        given.clear();
    }

    /**
     * The held skin's effects, refreshed while the weapon is in the main hand (short, so they end by themselves on a
     * crash). A stronger or longer effect of the same type (a potion) is left alone.
     */
    private void check(Player p) {
        if (!p.isDead()) {
            stripForeign(p, EquipmentSlot.HAND);
            stripForeign(p, EquipmentSlot.OFF_HAND);
        }
        Skin s = p.isDead() ? null : held(p);
        Map<PotionEffectType, Integer> want = s == null ? Map.of() : s.potions();
        Map<PotionEffectType, Integer> mine = given.get(p.getUniqueId());
        if (mine != null) {
            for (var e : new ArrayList<>(mine.entrySet())) {
                if (!e.getValue().equals(want.get(e.getKey()))) {
                    takeOne(p, e.getKey(), e.getValue());
                    mine.remove(e.getKey());
                }
            }
            if (mine.isEmpty()) given.remove(p.getUniqueId());
        }
        int length = length();
        for (var w : want.entrySet()) {
            PotionEffectType type = w.getKey();
            int amp = w.getValue();
            Map<PotionEffectType, Integer> gave = given.get(p.getUniqueId());
            PotionEffect now = p.getPotionEffect(type);
            boolean ours = now != null && gave != null && Integer.valueOf(amp).equals(gave.get(type))
                    && now.getAmplifier() == amp && now.isAmbient() && !now.isInfinite() && now.getDuration() <= length;
            if (now != null && !ours) {
                // a potion of the player's own: only replaced when weaker and about to end
                if (now.isInfinite() || now.getAmplifier() > amp || now.getDuration() > length) continue;
            }
            if (now == null || !ours || now.getDuration() < length - 20) {
                p.addPotionEffect(new PotionEffect(type, length, amp, true, false, true));
                given.computeIfAbsent(p.getUniqueId(), k -> new HashMap<>()).put(type, amp);
            }
        }
    }

    /**
     * Only the skin's owner may use it (owner 17/12/2026): a weapon skinned by someone else (lent to an owner, skinned,
     * given back) loses the skin as soon as a player who does not own it holds it - back to its old look, no bonus.
     */
    private void stripForeign(Player p, EquipmentSlot slot) {
        ItemStack it = p.getInventory().getItem(slot);
        Skin s = skinOf(it);
        if (s == null || owns(p, s.id())) return;
        p.getInventory().setItem(slot, withSkin(it, null));
        plugin.send(p, "skin-not-owner", "name", s.name());
        plugin.sounds().error(p);
    }

    private int length() {
        return Math.max(40, file.integer("effect-ticks", 60));
    }

    /** Takes one of our effects away (only if it still is ours: same level, short, ambient). */
    private void takeOne(Player p, PotionEffectType type, int amp) {
        PotionEffect now = p.getPotionEffect(type);
        if (now != null && now.getAmplifier() == amp && now.isAmbient() && !now.isInfinite()
                && now.getDuration() <= length()) {
            p.removePotionEffect(type);
        }
    }

    private void takeEffect(Player p) {
        Map<PotionEffectType, Integer> mine = given.remove(p.getUniqueId());
        if (mine == null) return;
        for (var e : mine.entrySet()) takeOne(p, e.getKey(), e.getValue());
    }

    /** Switching the held slot: the effect follows at once (next tick, when the hand has changed). */
    @EventHandler(ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline()) check(p);
        });
    }

    /** A set that gave the same effect came off (GenItems): the skin's effect back at once, not after check-ticks. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onArmor(com.destroystokyo.paper.event.player.PlayerArmorChangeEvent event) {
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (p.isOnline()) check(p);
        }, 2L);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        takeEffect(event.getPlayer());
    }

    /** A voucher is not paper: never a crafting ingredient (book, map, firework...). */
    @EventHandler
    public void onCraft(org.bukkit.event.inventory.PrepareItemCraftEvent event) {
        for (ItemStack it : event.getInventory().getMatrix()) {
            if (isVoucher(it)) {
                event.getInventory().setResult(null);
                return;
            }
        }
    }

    /**
     * Nor into a workstation (cartography table, loom, stonecutter, anvil, grindstone, smithing: Paper fires this
     * for all of them): no result while a voucher is in.
     */
    @EventHandler
    public void onWorkstation(org.bukkit.event.inventory.PrepareInventoryResultEvent event) {
        for (ItemStack it : event.getInventory().getContents()) {
            if (isVoucher(it)) {
                event.setResult(null);
                return;
            }
        }
    }

    public boolean isVoucher(ItemStack it) {
        return it != null && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(voucherKey, PersistentDataType.STRING);
    }
}
