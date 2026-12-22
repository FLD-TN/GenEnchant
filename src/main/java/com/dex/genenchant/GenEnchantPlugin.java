package com.dex.genenchant;

import com.dex.gencore.GenCorePlugin;
import com.dex.gencore.api.GenMenuApi;
import com.dex.gencore.config.Cfg;
import com.dex.gencore.util.Sounds;
import com.dex.gencore.util.Text;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * GenEnchant: the Enchant tab of the main menu (buy levels, remove enchantments, repair items, Strength of
 * pickaxes) and the fire of Fire Aspect / Flame. Used to be part of GenCore; its settings are taken over on the
 * first start. Gives GenCore the enchant rules (Instant Enchantment Rune).
 */
public final class GenEnchantPlugin extends JavaPlugin implements Listener {

    private volatile Cfg cfg;
    private volatile Cfg gui;
    private volatile Cfg messages;
    private Skins skins;
    private LimitBreak limitBreak;
    private volatile TreeMap<Integer, Integer> tierMax = new TreeMap<>();
    private volatile Map<String, Double> prices = Map.of();
    private volatile double defaultPrice = 5000;

    /**
     * Item types of enchant.items. A server file written before a type was added (fishing_rod, 06/12/2026) still
     * gets it from the jar: section() answers from the bundled copy, keys() takes the server's section whole.
     */
    private List<String> itemTypes() {
        java.util.Set<String> out = new java.util.LinkedHashSet<>(cfg.keys("enchant.items"));
        if (cfg.section("enchant.items.fishing_rod") != null) out.add("fishing_rod");
        return List.copyOf(out);
    }

    @Override
    public void onEnable() {
        importFromGenCore();
        load();
        EnchantTab tab = new EnchantTab(this);
        GenMenuApi.registerTab(cfg.str("menu.group", "combat"), tab);
        getServer().getPluginManager().registerEvents(new EnchantFire(this), this);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new Trims(this), this);
        getServer().getPluginManager().registerEvents(new QuickChargeCap(this), this);
        skins = new Skins(this);
        skins.load();
        getServer().getPluginManager().registerEvents(skins, this);
        GenMenuApi.setSkinLook(skins);
        GenMenuApi.addDamageBonus(skins);
        limitBreak = new LimitBreak(this);
        getServer().getPluginManager().registerEvents(limitBreak, this);
        GenMenuApi.addDamageBonus(limitBreak);
        // Item Library (/items) > Tiêu hao: one Sách Phá Giới Hạn per enchantment (13/12/2026)
        GenMenuApi.libraryItems("consumables", "genenchant-limit", p -> {
            java.util.List<ItemStack> books = new java.util.ArrayList<>();
            for (String e : limitBreak.enchants()) books.add(limitBreak.book(e, 1));
            return books;
        });
        GenMenuApi.setEnchantRules(new GenMenuApi.EnchantRules() {
            @Override
            public int maxLevel(ItemStack item, String key) {
                Cfg list = cfg.section("enchant.items." + EnchantTab.type(item.getType()));
                // + levels opened on this item by Sách Phá Giới Hạn
                return list == null ? 0 : limitBreak.unlocked(item, key, list.integer(key, 0));
            }

            @Override
            public String displayName(String key) {
                return gui.str("enchant-menu.enchants." + key + ".color", "&b")
                        + gui.str("enchant-menu.enchants." + key + ".name", key);
            }

            // GenPvP's own enchantments (GenItems templates can carry them)
            @Override
            public java.util.List<String> customEnchants() {
                return java.util.List.of(com.dex.gencore.item.CustomEnchants.STRENGTH);
            }

            @Override
            public boolean applyCustom(ItemStack item, String key, int level) {
                if (!com.dex.gencore.item.CustomEnchants.isCustom(key)) return false;
                com.dex.gencore.item.CustomEnchants.set(item, key, level);
                return true;
            }

            @Override
            public int customLevel(ItemStack item, String key) {
                return com.dex.gencore.item.CustomEnchants.level(item, key);
            }

            // +1 Level books (GenCore): every enchantment of config.yml enchant.items and its highest level
            @Override
            public java.util.List<String> enchantKeys() {
                java.util.Set<String> out = new java.util.LinkedHashSet<>();
                for (String type : itemTypes()) {
                    Cfg list = cfg.section("enchant.items." + type);
                    if (list != null) out.addAll(list.keys());
                }
                return java.util.List.copyOf(out);
            }

            @Override
            public int highestLevel(String key) {
                int best = 0;
                for (String type : itemTypes()) {
                    Cfg list = cfg.section("enchant.items." + type);
                    if (list != null) best = Math.max(best, list.integer(key, 0));
                }
                return best;
            }
        });
        var cmd = getCommand("genenchant");
        if (cmd != null) {
            cmd.setExecutor((s, c, l, a) -> {
                if (!s.hasPermission("genenchant.admin")) return true;
                if (a.length > 0 && a[0].equalsIgnoreCase("reload")) {
                    load();
                    skins.load();
                    s.sendMessage(Text.color("&#7CFC9A✔ Đã tải lại config.yml, gui.yml, messages.yml"));
                } else if (a.length >= 4 && a[0].equalsIgnoreCase("trim")
                        && (a[1].equalsIgnoreCase("give") || a[1].equalsIgnoreCase("take"))) {
                    // hoạ tiết = quyền LuckPerms genenchant.trim.<id> (vĩnh viễn); all = cả 18
                    String id = a[3].toLowerCase(java.util.Locale.ROOT);
                    List<String> ids = id.equals("all") ? Trims.PATTERNS : Trims.PATTERNS.contains(id) ? List.of(id) : List.of();
                    if (ids.isEmpty()) {
                        s.sendMessage(Text.color("&#FF6B6B✘ Không có hoạ tiết " + a[3] + ". Có: " + String.join(", ", Trims.PATTERNS)));
                        return true;
                    }
                    boolean give = a[1].equalsIgnoreCase("give");
                    for (String t : ids) {
                        org.bukkit.Bukkit.dispatchCommand(org.bukkit.Bukkit.getConsoleSender(), "lp user " + a[2]
                                + (give ? " permission set genenchant.trim." + t + " true" : " permission unset genenchant.trim." + t));
                    }
                    s.sendMessage(Text.color("&#7CFC9A✔ " + (give ? "Đã cho " : "Đã lấy lại ") + a[2] + " hoạ tiết: "
                            + String.join(", ", ids)));
                } else if (a.length >= 4 && a[0].equalsIgnoreCase("skin")) {
                    skinCommand(s, a);
                } else if (a.length >= 4 && a[0].equalsIgnoreCase("limitbook") && a[1].equalsIgnoreCase("give")) {
                    limitBookCommand(s, a);
                } else {
                    s.sendMessage(Text.color("&#FFD166/genenchant reload &7| &#FFD166/genenchant trim give|take <người> <hoạ tiết|all>"));
                    s.sendMessage(Text.color("&#FFD166/genenchant limitbook give <người> <phù phép> [số lượng] &7(Sách Phá Giới Hạn)"));
                    s.sendMessage(Text.color("&#FFD166/genenchant skin give <người> <skin> [số lượng] &7(phiếu) | "
                            + "&#FFD166/genenchant skin unlock|take <người> <skin|all>"));
                }
                return true;
            });
            cmd.setTabCompleter((s, c, l, a) -> s.hasPermission("genenchant.admin") ? complete(a) : List.of());
        }
    }

    /** Tab suggestions of /genenchant (owner 12/12/2026: admins should not have to guess the arguments). */
    private List<String> complete(String[] a) {
        List<String> out = new java.util.ArrayList<>();
        String sub = a[0].toLowerCase(java.util.Locale.ROOT);
        if (a.length == 1) {
            out.addAll(List.of("reload", "trim", "skin", "limitbook"));
        } else if (sub.equals("limitbook")) {
            if (a.length == 2) out.add("give");
            else if (a.length == 3) out.addAll(onlineNames());
            else if (a.length == 4) out.addAll(limitBreak.enchants());
            else if (a.length == 5) out.addAll(List.of("1", "5", "10"));
        } else if (sub.equals("trim")) {
            if (a.length == 2) out.addAll(List.of("give", "take"));
            else if (a.length == 3) out.addAll(onlineNames());
            else if (a.length == 4) {
                out.add("all");
                out.addAll(Trims.PATTERNS);
            }
        } else if (sub.equals("skin")) {
            String act = a.length > 1 ? a[1].toLowerCase(java.util.Locale.ROOT) : "";
            if (a.length == 2) out.addAll(List.of("give", "unlock", "take"));
            else if (a.length == 3) out.addAll(onlineNames());
            else if (a.length == 4) {
                if (!act.equals("give")) out.add("all");
                for (Skins.Skin k : skins.all()) out.add(k.id());
            } else if (a.length == 5 && act.equals("give")) {
                out.addAll(List.of("1", "5", "10"));
            }
        }
        String last = a[a.length - 1].toLowerCase(java.util.Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(java.util.Locale.ROOT).startsWith(last));
        return out;
    }

    private static List<String> onlineNames() {
        List<String> out = new java.util.ArrayList<>();
        for (Player p : org.bukkit.Bukkit.getOnlinePlayers()) out.add(p.getName());
        return out;
    }

    /** limitbook give &lt;player&gt; &lt;enchant&gt; [n]: Sách Phá Giới Hạn into the inventory (full = mailbox). */
    private void limitBookCommand(org.bukkit.command.CommandSender s, String[] a) {
        Player target = org.bukkit.Bukkit.getPlayerExact(a[2]);
        String ench = a[3].toLowerCase(java.util.Locale.ROOT);
        if (target == null) {
            s.sendMessage(Text.color("&#FF6B6B✘ " + a[2] + " không online"));
            return;
        }
        if (limitBreak.max(ench) <= 0) {
            s.sendMessage(Text.color("&#FF6B6B✘ Không có sách cho " + a[3] + ". Có: " + String.join(", ", limitBreak.enchants())
                    + " &8(&econfig.yml limit-break.max&8)"));
            return;
        }
        int n = 1;
        try {
            if (a.length >= 5) n = Math.max(1, Integer.parseInt(a[4]));
        } catch (NumberFormatException ignored) {
            // 1
        }
        java.util.List<ItemStack> items = new java.util.ArrayList<>();
        for (int left = n; left > 0; left -= 64) items.add(limitBreak.book(ench, Math.min(64, left)));
        for (ItemStack rest : target.getInventory().addItem(items.toArray(new ItemStack[0])).values()) {
            GenMenuApi.deliver(target.getUniqueId(), List.of(rest));
        }
        s.sendMessage(Text.color("&#7CFC9A✔ Đã đưa " + target.getName() + " " + n + " Sách Phá Giới Hạn " + ench));
    }

    /** skin give (vouchers) / unlock / take (the permission straight away). */
    private void skinCommand(org.bukkit.command.CommandSender s, String[] a) {
        String act = a[1].toLowerCase(java.util.Locale.ROOT);
        String id = a[3].toLowerCase(java.util.Locale.ROOT);
        List<String> known = new java.util.ArrayList<>();
        for (Skins.Skin k : skins.all()) known.add(k.id());
        if (act.equals("give")) {
            Player target = org.bukkit.Bukkit.getPlayerExact(a[2]);
            Skins.Skin skin = skins.get(id);
            if (target == null) {
                s.sendMessage(Text.color("&#FF6B6B✘ " + a[2] + " không online"));
            } else if (skin == null) {
                s.sendMessage(Text.color("&#FF6B6B✘ Không có skin " + a[3] + ". Có: " + String.join(", ", known)));
            } else {
                int n = 1;
                try {
                    if (a.length >= 5) n = Math.max(1, Integer.parseInt(a[4]));
                } catch (NumberFormatException ignored) {
                    // 1
                }
                java.util.List<ItemStack> items = new java.util.ArrayList<>();
                for (int left = n; left > 0; left -= 64) items.add(skins.voucher(skin, Math.min(64, left)));
                for (ItemStack rest : target.getInventory().addItem(items.toArray(new ItemStack[0])).values()) {
                    GenMenuApi.deliver(target.getUniqueId(), List.of(rest));
                }
                s.sendMessage(Text.color("&#7CFC9A✔ Đã đưa " + target.getName() + " " + n + " phiếu skin " + skin.id()));
            }
        } else if (act.equals("unlock") || act.equals("take")) {
            List<String> ids = id.equals("all") ? known : known.contains(id) ? List.of(id) : List.of();
            if (ids.isEmpty()) {
                s.sendMessage(Text.color("&#FF6B6B✘ Không có skin " + a[3] + ". Có: " + String.join(", ", known)));
                return;
            }
            boolean give = act.equals("unlock");
            for (String t : ids) skins.unlock(a[2], t, give);
            s.sendMessage(Text.color("&#7CFC9A✔ " + (give ? "Đã mở " : "Đã lấy lại ") + "skin cho " + a[2] + ": "
                    + String.join(", ", ids)));
        } else {
            s.sendMessage(Text.color("&#FFD166/genenchant skin give|unlock|take <người> <skin> ..."));
        }
    }

    @Override
    public void onDisable() {
        if (skins != null) {
            skins.stop();
            try {
                GenMenuApi.setSkinLook(null);
                GenMenuApi.removeDamageBonus(skins);
                GenMenuApi.removeDamageBonus(limitBreak);
            } catch (RuntimeException | LinkageError ignored) {
                // GenCore already gone
            }
        }
        try {
            GenMenuApi.unregisterTab("enchant");
            GenMenuApi.libraryItems("consumables", "genenchant-limit", null);
            GenMenuApi.setEnchantRules(null);
        } catch (RuntimeException ignored) {
            // GenCore already gone
        }
    }

    private void load() {
        cfg = Cfg.load(this, "config.yml");
        gui = Cfg.load(this, "gui.yml");
        messages = Cfg.load(this, "messages.yml");
        TreeMap<Integer, Integer> tiers = new TreeMap<>();
        Cfg t = cfg.section("enchant.tier-max-level");
        if (t != null) {
            for (String k : t.keys()) {
                try {
                    tiers.put(Integer.parseInt(k.trim()), t.integer(k, 1));
                } catch (NumberFormatException ignored) {
                    // not a tier
                }
            }
        }
        if (tiers.isEmpty()) {
            tiers.put(0, 2);
            tiers.put(1, 3);
            tiers.put(3, 4);
            tiers.put(5, 5);
        }
        tierMax = tiers;
        Map<String, Double> p = new java.util.LinkedHashMap<>();
        Cfg pp = cfg.section("enchant.price-per-level");
        if (pp != null) for (String k : pp.keys()) p.put(k.toLowerCase(), pp.num(k, 0));
        prices = p;
        defaultPrice = Math.max(0, cfg.num("enchant.default-price-per-level", 5000));
    }

    /** An item left in the Enchant tab when the player left: given back on join. */
    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        EnchantTab.recover(this, event.getPlayer());
    }

    /**
     * First start next to a GenCore that still had enchanting: its enchant / enchant-fire settings, the enchant texts
     * of gui.yml and messages.yml become GenEnchant's files.
     */
    private void importFromGenCore() {
        File core = new File(getDataFolder().getParentFile(), "GenCore");
        if (!core.isDirectory()) return;
        copySections(new File(core, "config.yml"), "config.yml", List.of("enchant", "enchant-fire"));
        copySections(new File(core, "gui.yml"), "gui.yml", List.of("enchant-menu", "enchant-remove", "tabs.enchant"));
        copySections(new File(core, "messages.yml"), "messages.yml", List.of("not-enough-money", "enchanted",
                "enchant-not-enchantable", "enchant-conflict", "enchant-remove-min",
                "enchant-removed-all", "enchant-none-to-remove", "enchant-removed", "enchant-repaired",
                "enchant-recovered", "enchant-returned-mail"));
    }

    private void copySections(File from, String name, List<String> paths) {
        File to = new File(getDataFolder(), name);
        if (!from.isFile() || to.exists()) return;
        YamlConfiguration old = YamlConfiguration.loadConfiguration(from);
        boolean any = false;
        for (String p : paths) any |= old.contains(p);
        if (!any) return;
        saveResource(name, false);
        YamlConfiguration mine = YamlConfiguration.loadConfiguration(to);
        for (String p : paths) {
            if (!old.contains(p)) continue;
            Object v = old.get(p);
            mine.set(p, null);
            if (v instanceof ConfigurationSection s) {
                for (String k : s.getKeys(true)) if (!s.isConfigurationSection(k)) mine.set(p + "." + k, s.get(k));
            } else {
                mine.set(p, v);
            }
        }
        try {
            mine.save(to);
            getLogger().info("Took " + paths + " of GenCore/" + name);
        } catch (IOException ex) {
            getLogger().warning("Cannot write " + name + ": " + ex.getMessage());
        }
    }

    // ------------------------------------------------------------------ access

    public Cfg cfg() {
        return cfg;
    }

    public Cfg gui() {
        return gui;
    }

    public LimitBreak limitBreak() {
        return limitBreak;
    }

    public Skins skins() {
        return skins;
    }

    public Sounds sounds() {
        return GenCorePlugin.instance().sounds();
    }

    public boolean denyInCombat(Player p) {
        return GenMenuApi.denyInCombat(p);
    }

    /** Highest enchant level a rank tier may buy ({@code enchant.tier-max-level}). */
    public int maxEnchantLevel(int tier) {
        Map.Entry<Integer, Integer> e = tierMax.floorEntry(Math.max(0, tier));
        return e == null ? 1 : e.getValue();
    }

    /** Price of a level when no price list is set: price-per-level x level². */
    public double enchantPrice(String key, int level) {
        double per = prices.getOrDefault(key.toLowerCase(), defaultPrice);
        return per * level * level;
    }

    public void send(Player p, String key, Object... ph) {
        String m = messages.str(key, "");
        if (!m.isEmpty()) p.sendMessage(Text.color((java.util.Set.of("&8&l(&#E09A00&lG&#E6AA1C&le&#ECB938&ln&#F3C954&lP&#F9D870&lv&#FFE88C&lP&8&l)&8 ", "&8(&#E09A00&lG&#E6AA1C&le&#ECB938&ln&#F3C954&lP&#F9D870&lv&#FFE88C&lP&8)&8 ", "&8(&#E09A00&lG&#E6AA1C&le&#ECB938&ln&#F3C954&lP&#F9D870&lv&#FFE88C&lP&8)  ", "&8(&#E09A00G&#E6AA1Ce&#ECB938n&#F3C954P&#F9D870v&#FFE88CP&8) ", "&8(&#E09A00G&#E6AA1CE&#ECB938N&#F3C954P&#F9D870V&#FFE88CP&8) ").contains(messages.str("prefix", "")) ? "&8(&#E09A00&lG&#E6AA1C&le&#ECB938&ln&#F3C954&lP&#F9D870&lv&#FFE88C&lP&8) " : messages.str("prefix", "")) + Text.fill(m, ph)));
    }

    public void actionbar(Player p, String key, Object... ph) {
        String m = messages.str(key, "");
        if (!m.isEmpty()) p.sendActionBar(Text.color(Text.fill(m, ph)));
    }
}
