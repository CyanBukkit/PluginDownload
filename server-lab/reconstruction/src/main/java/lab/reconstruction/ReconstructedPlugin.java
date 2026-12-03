package lab.reconstruction;

import java.io.*;
import java.util.*;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;

/** Independent jar implementing the published minimal behavior hypothesis, not recovered source. */
public final class ReconstructedPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private final Map<UUID, MinimalMachine> memory = new HashMap<>();
    private long clock, interval;
    private File storage;
    private static final class View implements InventoryHolder {
        Inventory slots;
        public Inventory getInventory() { return slots; }
    }
    @Override public void onEnable() {
        if (getServer().getPluginManager().getPlugin("LabTarget") != null || getServer().getPluginManager().getPlugin("LabBaseline") != null) {
            getLogger().severe("Load reconstruction OR target, never both.");
            getServer().getPluginManager().disablePlugin(this); return;
        }
        saveDefaultConfig(); interval = Math.max(1, getConfig().getLong("cooldown-ticks", 100));
        storage = new File(getDataFolder(), "memory.yml");
        YamlConfiguration persisted = YamlConfiguration.loadConfiguration(storage);
        persisted.getKeys(false).forEach(key -> {
            try {
                MinimalMachine machine = new MinimalMachine(); machine.permission = persisted.getBoolean(key + ".permission", true);
                machine.consumed = persisted.getBoolean(key + ".consumed"); machine.waitUntil = Math.max(0, persisted.getLong(key + ".wait"));
                memory.put(UUID.fromString(key), machine);
            } catch (IllegalArgumentException invalid) { getLogger().warning("Invalid private model memory ignored"); }
        });
        Objects.requireNonNull(getCommand("lab")).setExecutor(this);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, () -> clock++, 1, 1);
    }
    @Override public void onDisable() { if (storage != null) persist(); }
    private MinimalMachine of(Player player) { return memory.computeIfAbsent(player.getUniqueId(), ignored -> new MinimalMachine()); }
    private boolean permitted(Player player) { return of(player).permission && player.hasPermission("lab.use"); }
    @EventHandler public void onInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK)
            || event.getItem() == null || event.getItem().getType() != Material.COMPASS) return;
        event.setCancelled(true); Player player = event.getPlayer();
        if (!permitted(player)) { player.sendMessage("LAB_DENIED"); return; }
        View view = new View(); view.slots = Bukkit.createInventory(view, 27, "Lab Rewards");
        view.slots.setItem(13, new ItemStack(Material.DIAMOND)); player.openInventory(view.slots);
    }
    @EventHandler public void onClick(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof View)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player) || event.getRawSlot() != 13 || event.getClick() != ClickType.LEFT) return;
        String response = permitted(player) ? of(player).selectReward(clock, interval) : "LAB_DENIED";
        if (response.equals("LAB_REWARD")) {
            player.getInventory().addItem(new ItemStack(Material.DIAMOND)).values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item)); persist();
        }
        player.sendMessage(response);
    }
    @EventHandler public void onDrag(InventoryDragEvent event) { if (event.getInventory().getHolder() instanceof View) event.setCancelled(true); }
    @EventHandler public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer(); boolean first = !memory.containsKey(player.getUniqueId()); of(player);
        if (first) { player.getInventory().setItem(0, new ItemStack(Material.COMPASS)); player.getInventory().setItem(1, new ItemStack(Material.STONE)); persist(); }
    }
    @EventHandler public void onQuit(PlayerQuitEvent event) { persist(); }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] words) {
        if (!(sender instanceof Player player)) { sender.sendMessage("LAB_PLAYER_ONLY"); return true; }
        MinimalMachine machine = of(player);
        if (words.length == 1 && words[0].equalsIgnoreCase("reset")) {
            player.closeInventory(); machine.beginNewTrial(); player.getInventory().clear();
            player.getInventory().setItem(0, new ItemStack(Material.COMPASS)); player.getInventory().setItem(1, new ItemStack(Material.STONE)); player.getInventory().setHeldItemSlot(0);
            persist(); player.sendMessage("LAB_RESET"); return true;
        }
        if (words.length == 2 && words[0].equalsIgnoreCase("role") && (words[1].equalsIgnoreCase("allowed") || words[1].equalsIgnoreCase("denied"))) {
            machine.permission = words[1].equalsIgnoreCase("allowed"); persist(); player.sendMessage("LAB_ROLE " + words[1].toLowerCase(Locale.ROOT)); return true;
        }
        if (words.length == 1 && words[0].equalsIgnoreCase("status")) {
            player.sendMessage("LAB_STATUS role=" + (machine.permission ? "allowed" : "denied") + " claimed=" + machine.consumed + " remaining=" + Math.max(0, machine.waitUntil - clock)); return true;
        }
        return false;
    }
    private void persist() {
        YamlConfiguration output = new YamlConfiguration();
        memory.forEach((id, model) -> {
            output.set(id + ".permission", model.permission); output.set(id + ".consumed", model.consumed); output.set(id + ".wait", Math.max(0, model.waitUntil - clock));
        });
        try { output.save(storage); } catch (IOException failure) { throw new IllegalStateException("Model persistence failed", failure); }
    }
}
