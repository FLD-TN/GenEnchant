package com.dex.genenchant;

import com.dex.gencore.GenCorePlugin;
import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.inventory.PrepareInventoryResultEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Sách Phá Giới Hạn (owner 12/12/2026): /enchants stops at config.yml enchant.items (Sharpness / Protection VI, rank
 * or not). A book of one enchantment, clicked onto a piece of gear in the player's own inventory, opens one more level
 * of it for that piece only (stored on the item, travels with it) up to {@code limit-break.max}; the level itself is
 * then bought in /enchants with money ({@code limit-break.prices}, the rank of the level before).
 * <p>
 * Protection above V does nothing in vanilla (the armor's protection points cap at 20 = four pieces of V), so every
 * Protection level above V on worn armor takes {@code limit-break.protection-percent} % off damage from players,
 * through GenCore's damage bonus (capped there with the sets and outposts, damage-bonus.max-taken).
 */
public final class LimitBreak implements Listener, GenMenuApi.DamageBonus {

    private final GenEnchantPlugin plugin;
    private final NamespacedKey bookKey;

    public LimitBreak(GenEnchantPlugin plugin) {
        this.plugin = plugin;
        this.bookKey = new NamespacedKey(plugin, "limit-book");
    }

    private Cfg cfg() {
        return plugin.cfg();
    }

    private Cfg gui() {
        return plugin.gui();
    }

    private NamespacedKey extraKey(String ench) {
        return new NamespacedKey(plugin, "limit-" + ench.toLowerCase(Locale.ROOT));
    }

    /** The highest level a book can open for this enchantment, 0 = no books for it. */
    public int max(String ench) {
        return Math.max(0, cfg().integer("limit-break.max." + ench, 0));
    }

    public List<String> enchants() {
        List<String> out = new ArrayList<>();
        for (String k : cfg().keys("limit-break.max")) if (max(k) > 0) out.add(k.toLowerCase(Locale.ROOT));
        return out;
    }

    /** Levels opened by books on this item. */
    public int extra(ItemStack item, String ench) {
        if (item == null || !item.hasItemMeta()) return 0;
        Integer v = item.getItemMeta().getPersistentDataContainer().get(extraKey(ench), PersistentDataType.INTEGER);
        return v == null ? 0 : Math.max(0, v);
    }

    /** /enchants' highest level of this item type (books add real levels above it, nothing is unlocked). */
    public int unlocked(ItemStack item, String ench, int base) {
        return base;
    }

    /** Money for a level above the base, {@code -1} when limit-break.prices does not list it. */
    public double price(String ench, int level, int base) {
        List<String> list = cfg().list("limit-break.prices." + ench);
        int i = level - base - 1;
        if (i < 0 || list.isEmpty()) return -1;
        try {
            return Double.parseDouble(list.get(Math.min(i, list.size() - 1)).trim());
        } catch (NumberFormatException ex) {
            return -1;
        }
    }

    private String name(String ench) {
        return gui().str("enchant-menu.enchants." + ench + ".color", "&b")
                + gui().str("enchant-menu.enchants." + ench + ".name", ench);
    }

    private int base(ItemStack item, String ench) {
        Cfg list = cfg().section("enchant.items." + EnchantTab.type(item.getType()));
        return list == null ? 0 : list.integer(ench, 0);
    }

    // ------------------------------------------------------------------ the book

    public ItemStack book(String ench, int amount) {
        String path = "limit-book";
        Object[] ph = {"enchant", name(ench), "max", EnchantTab.roman(max(ench)), "from", EnchantTab.roman(from(ench))};
        ItemStack it = new ItemStack(com.dex.gencore.gui.Icons.material(gui().str(path + ".material", "ENCHANTED_BOOK"),
                Material.ENCHANTED_BOOK), Math.max(1, Math.min(64, amount)));
        ItemMeta meta = it.getItemMeta();
        meta.displayName(Text.color(Text.fill(gui().str(path + ".name", "&#C9A0FFSách Phá Giới Hạn: %enchant%"), ph))
                .decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        for (String l : Text.fill(gui().list(path + ".lore"), ph)) lore.add(Text.color(l).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        meta.setEnchantmentGlintOverride(true);
        meta.addItemFlags(ItemFlag.values());
        meta.getPersistentDataContainer().set(bookKey, PersistentDataType.STRING, ench);
        meta.setMaxStackSize(64);
        it.setItemMeta(meta);
        return it;
    }

    /** /enchants' highest level of this enchantment over all item types: books work from there. */
    private int from(String ench) {
        int best = 0;
        for (String type : cfg().keys("enchant.items")) best = Math.max(best, cfg().integer("enchant.items." + type + "." + ench, 0));
        return best;
    }

    public String bookOf(ItemStack it) {
        if (it == null || !it.hasItemMeta()) return null;
        return it.getItemMeta().getPersistentDataContainer().get(bookKey, PersistentDataType.STRING);
    }

    /** Cursor = book, clicked = gear, in the player's own inventory screen. */
    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player p)) return;
        String ench = bookOf(event.getCursor());
        if (ench == null) return;
        ItemStack target = event.getCurrentItem();
        if (target == null || target.getType().isAir() || bookOf(target) != null) return;
        if (event.getClick() != ClickType.LEFT && event.getClick() != ClickType.RIGHT) return;
        if (event.getView().getTopInventory().getType() != InventoryType.CRAFTING
                || event.getClickedInventory() == null || event.getClickedInventory().getType() != InventoryType.PLAYER
                || p.getGameMode() == GameMode.CREATIVE) {
            return;
        }
        event.setCancelled(true);
        int base = base(target, ench);
        int max = max(ench);
        Object[] ph = {"enchant", name(ench)};
        if (base <= 0 || max <= 0) {
            plugin.send(p, "limit-wrong-item", ph);
            plugin.sounds().error(p);
            return;
        }
        // 13/12/2026 (owner): the book itself is +1 level, like the +1 Level book, only above /enchants' highest
        int has = EnchantTab.levelOf(target, ench);
        if (has >= max) {
            plugin.send(p, "limit-maxed", "enchant", name(ench), "max", EnchantTab.roman(max));
            plugin.sounds().error(p);
            return;
        }
        if (has < base) {
            plugin.send(p, "limit-need-level", "enchant", name(ench), "level", EnchantTab.roman(base),
                    "has", has <= 0 ? "0" : EnchantTab.roman(has));
            plugin.sounds().error(p);
            return;
        }
        ItemStack changed = target.clone();
        if (!setLevel(changed, ench, has + 1)) {
            plugin.send(p, "limit-wrong-item", ph);
            plugin.sounds().error(p);
            return;
        }
        GenCorePlugin.instance().itemStyle().restyle(changed);
        event.setCurrentItem(changed);
        ItemStack cursor = event.getCursor().clone();
        cursor.setAmount(cursor.getAmount() - 1);
        p.setItemOnCursor(cursor.getAmount() <= 0 ? null : cursor);
        plugin.send(p, "limit-done", "enchant", name(ench), "level", EnchantTab.roman(has + 1),
                "max", EnchantTab.roman(max));
        p.playSound(p.getLocation(), "minecraft:block.enchantment_table.use", 1f, 1.2f);
        plugin.sounds().success(p);
    }

    private static boolean setLevel(ItemStack item, String ench, int level) {
        if (com.dex.gencore.item.CustomEnchants.isCustom(ench)) {
            com.dex.gencore.item.CustomEnchants.set(item, ench, level);
            return true;
        }
        org.bukkit.enchantments.Enchantment e = EnchantTab.vanillaOf(ench);
        if (e == null) return false;
        item.addUnsafeEnchantment(e, level);
        return true;
    }

    /** The book does nothing in the hand (an enchanted book cannot be used anyway; says how to). */
    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent event) {
        if (bookOf(event.getItem()) == null || !event.getAction().isRightClick()) return;
        event.setCancelled(true);
        plugin.send(event.getPlayer(), "limit-how");
    }

    /** Never an ingredient: crafting, anvil, grindstone, smithing... */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onCraft(PrepareItemCraftEvent event) {
        for (ItemStack it : event.getInventory().getMatrix()) {
            if (bookOf(it) != null) {
                event.getInventory().setResult(null);
                return;
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPrepare(PrepareInventoryResultEvent event) {
        for (ItemStack it : event.getInventory().getContents()) {
            if (bookOf(it) != null) {
                event.setResult(null);
                return;
            }
        }
    }

    // ------------------------------------------------------------------ lore on the gear

    /** "Giới hạn Sharpness: VII / IX" lines of the item (only enchantments a book opened). */
    /** Nothing on the item any more (books add real levels, 13/12/2026); kept for Skins.lore. */
    public List<String> lore(ItemStack item) {
        return new ArrayList<>();
    }

    // ------------------------------------------------------------------ Protection above V

    @Override
    public double dealt(Player attacker, LivingEntity victim) {
        return 0;
    }

    @Override
    public double taken(Player victim, Player attacker) {
        double per = cfg().num("limit-break.protection-percent", 0.75);
        int from = cfg().integer("limit-break.protection-from", 5);
        if (per <= 0) return 0;
        Enchantment prot = EnchantTab.vanillaOf("protection");
        if (prot == null) return 0;
        int over = 0;
        for (ItemStack a : victim.getInventory().getArmorContents()) {
            if (a != null) over += Math.max(0, a.getEnchantmentLevel(prot) - from);
        }
        return over * per;
    }
}
