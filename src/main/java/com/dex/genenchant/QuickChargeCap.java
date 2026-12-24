package com.dex.genenchant;

import com.dex.gencore.GenCorePlugin;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

/**
 * Owner 22/12/2026: Quick Charge of crossbows at most II, IV since 24/12/2026. A crossbow that already has more (bought before, anvil)
 * is lowered to the cap of config.yml enchant.items.crossbow.quick_charge: on join, when held, and when the player
 * starts loading it (that click is cancelled once, so the load never runs at the old speed).
 */
final class QuickChargeCap implements Listener {

    private final GenEnchantPlugin plugin;
    private final Enchantment quickCharge;

    QuickChargeCap(GenEnchantPlugin plugin) {
        this.plugin = plugin;
        Enchantment e = null;
        try {
            e = Registry.ENCHANTMENT.get(NamespacedKey.minecraft("quick_charge"));
        } catch (Throwable ignored) {
            // no such enchantment
        }
        this.quickCharge = e;
    }

    private int cap() {
        return Math.max(1, plugin.cfg().integer("enchant.items.crossbow.quick_charge", 4));
    }

    /** Lowers Quick Charge of one item to the cap. True when it was changed. */
    private boolean clamp(ItemStack item) {
        if (quickCharge == null || item == null || item.getType() != Material.CROSSBOW) return false;
        int cap = cap();
        if (item.getEnchantmentLevel(quickCharge) <= cap) return false;
        item.removeEnchantment(quickCharge);
        item.addUnsafeEnchantment(quickCharge, cap);
        try {
            GenCorePlugin.instance().itemStyle().restyle(item);
        } catch (RuntimeException | LinkageError ignored) {
            // GenCore without item style: the enchantment is lowered anyway
        }
        return true;
    }

    /** Whole inventory (storage, armour, off hand). True when any crossbow was changed. */
    private boolean clampAll(Player p) {
        PlayerInventory inv = p.getInventory();
        ItemStack[] all = inv.getContents();
        boolean any = false;
        for (int i = 0; i < all.length; i++) {
            ItemStack it = all[i];
            if (clamp(it)) {
                inv.setItem(i, it);
                any = true;
            }
        }
        return any;
    }

    private void tell(Player p) {
        plugin.send(p, "quick-charge-capped", "level", EnchantTab.roman(cap()));
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        if (clampAll(p)) tell(p);
    }

    /** The slot switched to: next tick, when the hand has changed. */
    @EventHandler(ignoreCancelled = true)
    public void onHeld(PlayerItemHeldEvent event) {
        Player p = event.getPlayer();
        int slot = event.getNewSlot();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (!p.isOnline()) return;
            ItemStack it = p.getInventory().getItem(slot);
            if (clamp(it)) {
                p.getInventory().setItem(slot, it);
                tell(p);
            }
        });
    }

    @EventHandler(ignoreCancelled = true)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        Player p = event.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (p.isOnline() && clampAll(p)) tell(p);
        });
    }

    /** Starting to load a crossbow that still has more: lowered, and this click does not start the load. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onUse(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        if (event.getHand() == null) return;
        Player p = event.getPlayer();
        ItemStack it = p.getInventory().getItem(event.getHand());
        if (!clamp(it)) return;
        p.getInventory().setItem(event.getHand(), it);
        event.setUseItemInHand(Event.Result.DENY);
        event.setCancelled(true);
        tell(p);
    }
}
