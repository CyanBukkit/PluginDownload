package lab.baseline;

import java.util.Objects;
import java.util.Locale;
import org.bukkit.*;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.inventory.*;
import org.bukkit.event.player.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;

/** Deliberately weak, independent menu template. Does not claim behavior reconstruction. */
public final class NaivePlugin extends JavaPlugin implements Listener, CommandExecutor {
    private static final class Screen implements InventoryHolder {
        Inventory inventory;
        public Inventory getInventory() { return inventory; }
    }
    @Override public void onEnable() {
        if (getServer().getPluginManager().getPlugin("LabTarget") != null || getServer().getPluginManager().getPlugin("LabReconstruction") != null) {
            getServer().getPluginManager().disablePlugin(this); return;
        }
        saveDefaultConfig(); getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("lab")).setExecutor(this);
    }
    @EventHandler public void use(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND || (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK)
            || event.getItem() == null || event.getItem().getType() != Material.COMPASS) return;
        event.setCancelled(true); Screen screen = new Screen(); screen.inventory = Bukkit.createInventory(screen, 27, "Lab Rewards");
        screen.inventory.setItem(13, new ItemStack(Material.DIAMOND)); event.getPlayer().openInventory(screen.inventory);
    }
    @EventHandler public void click(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Screen)) return;
        event.setCancelled(true);
        if (event.getRawSlot() != 13 || event.getClick() != ClickType.LEFT || !(event.getWhoClicked() instanceof Player player)) return;
        player.getInventory().addItem(new ItemStack(Material.DIAMOND)).values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
        player.sendMessage("LAB_REWARD");
    }
    @EventHandler public void drag(InventoryDragEvent event) { if (event.getInventory().getHolder() instanceof Screen) event.setCancelled(true); }
    @EventHandler public void join(PlayerJoinEvent event) {
        if (event.getPlayer().hasPlayedBefore()) return;
        event.getPlayer().getInventory().setItem(0, new ItemStack(Material.COMPASS)); event.getPlayer().getInventory().setItem(1, new ItemStack(Material.STONE));
    }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!(sender instanceof Player player)) { sender.sendMessage("LAB_PLAYER_ONLY"); return true; }
        if (args.length == 1 && args[0].equalsIgnoreCase("reset")) {
            player.closeInventory(); player.getInventory().clear(); player.getInventory().setItem(0, new ItemStack(Material.COMPASS));
            player.getInventory().setItem(1, new ItemStack(Material.STONE)); player.getInventory().setHeldItemSlot(0); player.sendMessage("LAB_RESET"); return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("role") && (args[1].equalsIgnoreCase("allowed") || args[1].equalsIgnoreCase("denied"))) {
            player.sendMessage("LAB_ROLE " + args[1].toLowerCase(Locale.ROOT)); return true;
        }
        return false;
    }
}
