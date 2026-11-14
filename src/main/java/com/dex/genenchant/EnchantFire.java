package com.dex.genenchant;

import com.dex.gencore.config.Cfg;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.AbstractArrow;
import org.bukkit.entity.Entity;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.inventory.ItemStack;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Fire of Fire Aspect / Flame above the vanilla levels (GenPvP: Fire Aspect V, Flame V): the burning time never goes
 * above {@code enchant-fire.<kind>.max-seconds} (vanilla), but every fire tick hurts more with the level
 * ({@code enchant-fire.<kind>.damage}: multiplier per level).
 */
public final class EnchantFire implements Listener {

    private record Burn(double multiplier, long until) {
    }

    private final GenEnchantPlugin plugin;
    private final Map<UUID, Burn> burning = new HashMap<>();

    public EnchantFire(GenEnchantPlugin plugin) {
        this.plugin = plugin;
    }

    private Cfg c() {
        return plugin.cfg();
    }

    private static Enchantment ench(String key) {
        return Registry.ENCHANTMENT.get(NamespacedKey.minecraft(key));
    }

    private double multiplier(String kind, int level) {
        List<String> list = c().list("enchant-fire." + kind + ".damage");
        if (list.isEmpty()) return 1 + 0.25 * (level - 1);
        try {
            return Double.parseDouble(list.get(Math.min(level, list.size()) - 1).trim());
        } catch (NumberFormatException ex) {
            return 1;
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onCombust(EntityCombustByEntityEvent event) {
        if (!c().bool("enchant-fire.enabled", true) || !(event.getEntity() instanceof LivingEntity victim)) return;
        Entity by = event.getCombuster();
        String kind;
        int level;
        if (by instanceof Player p) {
            kind = "fire-aspect";
            level = p.getInventory().getItemInMainHand().getEnchantmentLevel(ench("fire_aspect"));
        } else if (by instanceof AbstractArrow arrow) {
            kind = "flame";
            ItemStack bow = arrow.getWeapon();
            level = bow == null ? 0 : bow.getEnchantmentLevel(ench("flame"));
        } else {
            return;
        }
        if (level <= 0) return;
        long now = System.currentTimeMillis();
        burning.values().removeIf(b -> b.until() < now);
        float max = (float) c().num("enchant-fire." + kind + ".max-seconds", kind.equals("flame") ? 5 : 8);
        if (event.getDuration() > max) event.setDuration(max);
        burning.put(victim.getUniqueId(), new Burn(multiplier(kind, level),
                System.currentTimeMillis() + (long) (Math.max(max, event.getDuration()) * 1000) + 1000));
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onFire(EntityDamageEvent event) {
        if (event.getCause() != EntityDamageEvent.DamageCause.FIRE_TICK) return;
        Burn b = burning.get(event.getEntity().getUniqueId());
        if (b == null) return;
        if (b.until() < System.currentTimeMillis()) {
            burning.remove(event.getEntity().getUniqueId());
            return;
        }
        event.setDamage(event.getDamage() * b.multiplier());
    }

    @EventHandler
    public void onDeath(EntityDeathEvent event) {
        burning.remove(event.getEntity().getUniqueId());
    }

    @EventHandler
    public void onQuit(org.bukkit.event.player.PlayerQuitEvent event) {
        burning.remove(event.getPlayer().getUniqueId());
    }
}
