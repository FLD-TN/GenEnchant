package com.dex.genenchant;

import com.dex.gencore.config.Cfg;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.PrepareSmithingEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.inventory.meta.trim.TrimMaterial;
import org.bukkit.inventory.meta.trim.TrimPattern;

import java.util.List;
import java.util.Locale;

/**
 * Armor trims (owner 30/11/2026): a pattern is owned for good with the permission genenchant.trim.<id> (only from
 * vouchers), every colour is free, only Netherite armor, put on in the Enchant menu (smithing tables cannot).
 */
public final class Trims implements Listener {

    /** The 18 patterns of 1.21.11, in menu order. */
    public static final List<String> PATTERNS = List.of("rib", "tide", "dune", "silence", "flow", "snout", "eye", "ward",
            "bolt", "coast", "host", "sentry", "raiser", "spire", "wayfinder", "shaper", "wild", "vex");
    /** The trim materials (colours). */
    public static final List<String> COLORS = List.of("quartz", "iron", "netherite", "redstone", "copper", "gold",
            "emerald", "diamond", "lapis", "amethyst", "resin");

    private final GenEnchantPlugin plugin;

    Trims(GenEnchantPlugin plugin) {
        this.plugin = plugin;
    }

    public static boolean owns(Player p, String id) {
        return p.hasPermission("genenchant.trim." + id);
    }

    public static TrimPattern pattern(String id) {
        try {
            return RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_PATTERN).get(NamespacedKey.minecraft(id));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static TrimMaterial material(String id) {
        try {
            return RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_MATERIAL).get(NamespacedKey.minecraft(id));
        } catch (RuntimeException ex) {
            return null;
        }
    }

    public static ArmorTrim current(ItemStack item) {
        return item != null && item.getItemMeta() instanceof ArmorMeta am && am.hasTrim() ? am.getTrim() : null;
    }

    public static Material icon(String pattern) {
        Material m = Material.matchMaterial(pattern.toUpperCase(Locale.ROOT) + "_ARMOR_TRIM_SMITHING_TEMPLATE");
        return m == null ? Material.PAPER : m;
    }

    public static Material colorIcon(String color) {
        Material m = Material.matchMaterial(switch (color) {
            case "iron", "copper", "gold", "netherite" -> color.toUpperCase(Locale.ROOT) + "_INGOT";
            case "lapis" -> "LAPIS_LAZULI";
            case "amethyst" -> "AMETHYST_SHARD";
            case "resin" -> "RESIN_BRICK";
            default -> color.toUpperCase(Locale.ROOT);
        });
        return m == null ? Material.PAPER : m;
    }

    /** gui.yml enchant-trims.names.<id> (colour included). */
    public static String name(Cfg gui, String id) {
        return gui.str("enchant-trims.names." + id, "&f" + Character.toUpperCase(id.charAt(0)) + id.substring(1));
    }

    public static String colorName(Cfg gui, String id) {
        return gui.str("enchant-trims.colors." + id, "&f" + id);
    }

    public static String colorName(Cfg gui, ArmorTrim trim) {
        for (String id : COLORS) if (trim.getMaterial().equals(material(id))) return colorName(gui, id);
        return "";
    }

    /** Trims come only from vouchers: a smithing table cannot put one on (config.yml trims.block-smithing). */
    @EventHandler
    public void onSmith(PrepareSmithingEvent event) {
        if (!plugin.cfg().bool("trims.block-smithing", true)) return;
        ItemStack t = event.getInventory().getInputTemplate();
        if (t != null && t.getType().name().endsWith("_ARMOR_TRIM_SMITHING_TEMPLATE")) event.setResult(null);
    }
}
