package lab.target;

import java.io.IOException;
import java.nio.file.*;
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

public final class TargetPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private final Map<UUID, TargetDomain.State> states = new HashMap<>();
    private final ArrayDeque<Runnable> sameTickQueue = new ArrayDeque<>();
    private long tick, logicalTask;
    private long cooldown;
    private TargetDomain.Variant variant;
    private TruthLog truth;
    private Path stateFile;
    private static final class Menu implements InventoryHolder {
        private Inventory inventory;
        public Inventory getInventory() { return inventory; }
    }
    @Override public void onEnable() {
        if (getServer().getPluginManager().getPlugin("LabReconstruction") != null || getServer().getPluginManager().getPlugin("LabBaseline") != null) {
            getLogger().severe("Load target OR reconstruction, never both.");
            getServer().getPluginManager().disablePlugin(this); return;
        }
        saveDefaultConfig();
        variant = TargetDomain.Variant.valueOf(getConfig().getString("variant", "A"));
        cooldown = Math.max(1, getConfig().getLong("cooldown-ticks", 100));
        stateFile = getDataFolder().toPath().resolve("state.yml");
        try {
            Path root = Path.of("").toAbsolutePath();
            Path truthPath = root.resolve(getConfig().getString("truth-path", "truth/target-truth.jsonl")).normalize();
            if (!truthPath.startsWith(root.resolve("truth"))) throw new IOException("truth-path must be under server-root/truth");
            truth = new TruthLog(truthPath);
        } catch (IOException error) { throw new IllegalStateException("Cannot establish isolated truth output", error); }
        loadState();
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("lab")).setExecutor(this);
        int task = getServer().getScheduler().runTaskTimer(this, () -> tick++, 1, 1).getTaskId();
        truth.event(tick, "task_create", "server", "tick_clock=" + task);
        truth.event(tick, "plugin_enable", "server", "variant=" + variant + ";cooldown=" + cooldown + ";LOCAL_TEST_ONLY");
    }
    @Override public void onDisable() {
        if (truth == null) return;
        saveState();
        getServer().getScheduler().cancelTasks(this);
        truth.event(tick, "plugin_disable", "server", "tasks_cancelled");
        try { truth.close(); } catch (IOException error) { getLogger().warning(error.getClass().getSimpleName()); }
    }
    private TargetDomain.State state(Player player) { return states.computeIfAbsent(player.getUniqueId(), ignored -> new TargetDomain.State()); }
    private String actor(Player player) { return truth.anonymous(player.getUniqueId()); }
    private void branch(Player player, String value) { truth.event(tick, "handler_branch", actor(player), value + ";variant=" + variant); }
    private boolean permitted(Player player) { return state(player).allowed && player.hasPermission("lab.use"); }
    @EventHandler public void use(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_AIR && event.getAction() != Action.RIGHT_CLICK_BLOCK) return;
        Player player = event.getPlayer();
        if (event.getHand() != EquipmentSlot.HAND) { branch(player, "use.offhand_ignored"); return; }
        if (event.getItem() == null || event.getItem().getType() != Material.COMPASS) { branch(player, "use.wrong_item"); return; }
        // Vanilla marks right-click-air as cancelled when it has no vanilla action; do not skip that event.
        event.setCancelled(true);
        if (!permitted(player)) { branch(player, "use.denied"); player.sendMessage("LAB_DENIED"); return; }
        Runnable open = () -> {
            Menu holder = new Menu();
            holder.inventory = Bukkit.createInventory(holder, 27, "Lab Rewards");
            holder.inventory.setItem(13, new ItemStack(Material.DIAMOND));
            player.openInventory(holder.inventory);
            branch(player, "use.menu_open");
        };
        dispatch(player, "open", open);
    }
    @EventHandler public void click(InventoryClickEvent event) {
        if (!(event.getInventory().getHolder() instanceof Menu)) return;
        event.setCancelled(true);
        if (!(event.getWhoClicked() instanceof Player player)) return;
        if (event.getRawSlot() != 13 || event.getClick() != ClickType.LEFT) { branch(player, "click.non_reward_or_non_left"); return; }
        dispatch(player, "claim", () -> {
            TargetDomain.State value = state(player);
            TargetDomain.Result result = permitted(player) ? TargetDomain.claim(value, variant, tick, cooldown) : TargetDomain.Result.DENIED;
            branch(player, "click." + result.name().toLowerCase(Locale.ROOT));
            if (result == TargetDomain.Result.REWARD) {
                player.getInventory().addItem(new ItemStack(Material.DIAMOND)).values().forEach(item -> player.getWorld().dropItemNaturally(player.getLocation(), item));
                truth.event(tick, "state_change", actor(player), "claimed=" + value.claimed + ";next_claim_tick=" + value.nextClaimTick + ";rewards=" + value.rewards);
                saveState();
            }
            player.sendMessage("LAB_" + result);
        });
    }
    // B uses a same-handler queue for domain effects, plus a deferred audit-only task.
    // This intentionally changes source scheduling without inserting a 1-tick visible divergence.
    private void dispatch(Player player, String operation, Runnable effect) {
        if (variant != TargetDomain.Variant.B) { branch(player, "dispatch.direct." + operation); effect.run(); return; }
        long id = ++logicalTask;
        truth.event(tick, "task_create", actor(player), "logical=" + id + ";same_tick_queue." + operation);
        sameTickQueue.add(effect);
        while (!sameTickQueue.isEmpty()) sameTickQueue.remove().run();
        truth.event(tick, "task_complete", actor(player), "logical=" + id + ";same_tick_domain_effect");
        String anonymous = actor(player);
        int actual = getServer().getScheduler().runTask(this, () -> truth.event(tick, "task_complete", anonymous, "audit_only_for_logical=" + id)).getTaskId();
        truth.event(tick, "task_create", anonymous, "bukkit=" + actual + ";audit_only;no_visible_or_domain_effect");
    }
    @EventHandler public void drag(InventoryDragEvent event) {
        if (event.getInventory().getHolder() instanceof Menu) { event.setCancelled(true); truth.event(tick, "handler_branch", "anonymous", "drag.cancelled"); }
    }
    @EventHandler public void close(InventoryCloseEvent event) {
        if (event.getInventory().getHolder() instanceof Menu && event.getPlayer() instanceof Player player) branch(player, "close.no_state_change");
    }
    @EventHandler public void join(PlayerJoinEvent event) {
        Player player = event.getPlayer(); boolean fresh = !states.containsKey(player.getUniqueId()); state(player);
        if (fresh) { player.getInventory().setItem(0, new ItemStack(Material.COMPASS)); player.getInventory().setItem(1, new ItemStack(Material.STONE)); saveState(); }
        truth.event(tick, "state_restore", actor(player), "join;claimed=" + state(player).claimed + ";remaining=" + Math.max(0, state(player).nextClaimTick - tick));
    }
    @EventHandler public void quit(PlayerQuitEvent event) { saveState(); branch(event.getPlayer(), "quit.persist_no_reset"); }
    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 2 && args[0].equalsIgnoreCase("variant")) {
            if (!sender.hasPermission("lab.admin")) { sender.sendMessage("LAB_ADMIN_REQUIRED"); return true; }
            try {
                variant = TargetDomain.Variant.valueOf(args[1].toUpperCase(Locale.ROOT));
                getConfig().set("variant", variant.name()); saveConfig();
                truth.event(tick, "state_change", "admin", "variant=" + variant + ";LOCAL_TEST_ONLY;no_implicit_reset");
                sender.sendMessage("LAB_VARIANT " + variant);
            } catch (IllegalArgumentException invalid) { sender.sendMessage("LAB_VARIANT A|B|C"); }
            return true;
        }
        if (!(sender instanceof Player player)) { sender.sendMessage("LAB_PLAYER_ONLY"); return true; }
        TargetDomain.State value = state(player);
        if (args.length == 1 && args[0].equalsIgnoreCase("reset")) {
            player.closeInventory(); value.reset(); player.getInventory().clear();
            player.getInventory().setItem(0, new ItemStack(Material.COMPASS)); player.getInventory().setItem(1, new ItemStack(Material.STONE));
            player.getInventory().setHeldItemSlot(0);
            truth.event(tick, "state_change", actor(player), "explicit_reset;inventory_cleared;role=allowed;claimed=false"); saveState(); player.sendMessage("LAB_RESET"); return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("role") && (args[1].equalsIgnoreCase("allowed") || args[1].equalsIgnoreCase("denied"))) {
            value.allowed = args[1].equalsIgnoreCase("allowed"); saveState();
            truth.event(tick, "state_change", actor(player), "role=" + args[1].toLowerCase(Locale.ROOT)); player.sendMessage("LAB_ROLE " + args[1].toLowerCase(Locale.ROOT)); return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("status")) { player.sendMessage("LAB_STATUS role=" + (value.allowed ? "allowed" : "denied") + " claimed=" + value.claimed + " remaining=" + Math.max(0, value.nextClaimTick - tick)); return true; }
        return false;
    }
    private void loadState() {
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(stateFile.toFile());
        for (String id : yaml.getKeys(false)) {
            try {
                UUID uuid = UUID.fromString(id); TargetDomain.State value = new TargetDomain.State();
                value.allowed = yaml.getBoolean(id + ".allowed", true); value.claimed = yaml.getBoolean(id + ".claimed");
                value.nextClaimTick = Math.max(0, yaml.getLong(id + ".remaining")); value.rewards = yaml.getLong(id + ".rewards"); states.put(uuid, value);
            } catch (IllegalArgumentException invalid) { getLogger().warning("Ignoring invalid private state entry"); }
        }
    }
    private void saveState() {
        YamlConfiguration yaml = new YamlConfiguration();
        states.forEach((uuid, value) -> {
            String id = uuid.toString(); yaml.set(id + ".allowed", value.allowed); yaml.set(id + ".claimed", value.claimed);
            yaml.set(id + ".remaining", Math.max(0, value.nextClaimTick - tick)); yaml.set(id + ".rewards", value.rewards);
        });
        try { Files.createDirectories(stateFile.getParent()); yaml.save(stateFile.toFile()); }
        catch (IOException failure) { throw new IllegalStateException("Persistence failed", failure); }
    }
}
