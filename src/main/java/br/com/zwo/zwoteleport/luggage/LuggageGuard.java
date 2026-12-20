package br.com.zwo.zwoteleport.luggage;

import br.com.zwo.zwoteleport.config.Settings;
import br.com.zwo.zwoteleport.message.Messages;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.Tag;
import org.bukkit.block.Block;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.Cancellable;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.hanging.HangingBreakByEntityEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerBucketFillEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerFishEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemConsumeEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.BlockInventoryHolder;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Keeps items from being duplicated or left behind while EventLink is involved.
 *
 * <p>Destination: nothing may leave the inventory except by being used up (no drops, containers,
 * placing, entities or shortcut commands). Origin: the same world actions are refused while the
 * inventory is still held by EventLink, and a death in that window cannot wipe the returned items.
 */
public final class LuggageGuard implements Listener {

    private final Plugin plugin;
    private final LuggageTransfer transfer;
    private final Messages messages;
    private final Supplier<Settings> settings;
    private final boolean destination;
    private final Map<UUID, Long> fullWarned = new HashMap<>();

    public LuggageGuard(Plugin plugin, LuggageTransfer transfer, Messages messages, Supplier<Settings> settings) {
        this.plugin = plugin;
        this.transfer = transfer;
        this.messages = messages;
        this.settings = settings;
        this.destination = settings.get().luggage().role() == Settings.LuggageRole.DESTINATION;
    }

    private boolean restricted(Player player) {
        // Operators work on the destination without limits, even while carrying.
        return destination ? transfer.isCarrying(player.getUniqueId()) && !player.isOp()
            : transfer.isHeld(player.getUniqueId());
    }

    private boolean waiting(Player player) {
        return transfer.isWaiting(player.getUniqueId());
    }

    private void deny(Cancellable event, Player player) {
        if (restricted(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        if (destination) {
            transfer.arrive(player);
            return;
        }
        if (player.isDead() && transfer.isHeld(player.getUniqueId())) {
            // Items returned to a dead player would be lost on respawn: respawn first.
            player.spigot().respawn();
        }
        transfer.cameBack(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        transfer.quit(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent event) {
        Player player = event.getPlayer();
        // Carried items are never dropped on death, not even by operators.
        if (!restricted(player) && !(destination && transfer.isCarrying(player.getUniqueId()))) {
            return;
        }
        event.setKeepInventory(true);
        event.getDrops().clear();
        if (destination) {
            event.setKeepLevel(true);
            event.setDroppedExp(0);
        } else {
            Bukkit.getScheduler().runTask(plugin, () -> {
                if (player.isOnline() && player.isDead()) {
                    player.spigot().respawn();
                }
            });
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrop(PlayerDropItemEvent event) {
        deny(event, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Player player) {
            deny(event, player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onOpen(InventoryOpenEvent event) {
        if (!(event.getPlayer() instanceof Player player) || !restricted(player)) {
            return;
        }
        // Only virtual chest menus (the crate screens); every real storage or work block stays shut.
        InventoryHolder holder = event.getInventory().getHolder(false);
        boolean menu = event.getInventory().getType() == InventoryType.CHEST
            && !(holder instanceof BlockInventoryHolder)
            && !(holder instanceof Entity)
            && !(event.getInventory() instanceof DoubleChestInventory);
        if (!menu || waiting(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onClick(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player player && waiting(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onDrag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player player && waiting(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onSwap(PlayerSwapHandItemsEvent event) {
        if (waiting(event.getPlayer())) {
            event.setCancelled(true);
        }
    }

    /** Before crate plugins: no crate opens with an inventory too full to receive the prize. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onInteractEarly(PlayerInteractEvent event) {
        Player player = event.getPlayer();
        if (waiting(player)) {
            event.setCancelled(true);
            return;
        }
        Block block = event.getClickedBlock();
        if (destination && restricted(player) && event.getAction() == Action.RIGHT_CLICK_BLOCK && block != null
            && !harmless(block.getType()) && freeSlots(player) < settings.get().luggage().minFreeSlots()) {
            event.setCancelled(true);
            warnFull(player);
        }
    }

    /** After everyone: whatever no plugin claimed for itself does not happen. */
    @EventHandler(priority = EventPriority.HIGHEST)
    public void onInteractLate(PlayerInteractEvent event) {
        Action action = event.getAction();
        if ((action != Action.RIGHT_CLICK_BLOCK && action != Action.RIGHT_CLICK_AIR) || !restricted(event.getPlayer())) {
            return;
        }
        event.setUseItemInHand(Event.Result.DENY);
        Block block = event.getClickedBlock();
        if (block != null && !harmless(block.getType())) {
            event.setUseInteractedBlock(Event.Result.DENY);
        }
    }

    private static boolean harmless(Material type) {
        return Tag.DOORS.isTagged(type) || Tag.TRAPDOORS.isTagged(type) || Tag.FENCE_GATES.isTagged(type)
            || Tag.BUTTONS.isTagged(type) || type == Material.LEVER;
    }

    /**
     * ExcellentCrates opens a crate even when the click that asked for it was cancelled, so the
     * free-slot rule has to be applied to its own event. An overflowing reward would be dropped on
     * the ground, where nobody carrying luggage can pick it up.
     */
    public void guardCrates() {
        org.bukkit.plugin.Plugin crates = plugin.getServer().getPluginManager().getPlugin("ExcellentCrates");
        if (!destination || crates == null) {
            return;
        }
        try {
            Class<? extends Event> type = Class
                .forName("su.nightexpress.excellentcrates.api.event.CrateOpenEvent", false, crates.getClass().getClassLoader())
                .asSubclass(Event.class);
            Method who = type.getMethod("getPlayer");
            plugin.getServer().getPluginManager().registerEvent(type, this, EventPriority.HIGHEST, (listener, event) -> {
                if (!type.isInstance(event)) {
                    return;
                }
                try {
                    onCrateOpen((Cancellable) event, (Player) who.invoke(event));
                } catch (ReflectiveOperationException e) {
                    ((Cancellable) event).setCancelled(true);
                    plugin.getLogger().log(Level.SEVERE, "Caixa recusada: falha ao ler o evento do ExcellentCrates", e);
                }
            }, plugin);
        } catch (ReflectiveOperationException e) {
            plugin.getLogger().log(Level.SEVERE,
                "ExcellentCrates incompatível: a regra de espaços livres NÃO vale para as caixas", e);
        }
    }

    private void onCrateOpen(Cancellable event, Player player) {
        boolean full = restricted(player) && freeSlots(player) < settings.get().luggage().minFreeSlots();
        if (!waiting(player) && !full) {
            return;
        }
        event.setCancelled(true);
        if (full) {
            warnFull(player);
        }
    }

    /** A click and the opening it causes are refused together; say it once. */
    private void warnFull(Player player) {
        long now = System.currentTimeMillis();
        Long last = fullWarned.put(player.getUniqueId(), now);
        if (last == null || now - last > 1000L) {
            messages.send(player, "luggage.full", "slots", String.valueOf(settings.get().luggage().minFreeSlots()));
        }
    }

    private static int freeSlots(Player player) {
        int free = 0;
        for (ItemStack item : player.getInventory().getStorageContents()) {
            if (item == null || item.isEmpty()) {
                free++;
            }
        }
        return free;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBreak(BlockBreakEvent event) {
        deny(event, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlace(BlockPlaceEvent event) {
        deny(event, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBucketFill(PlayerBucketFillEvent event) {
        deny(event, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBucketEmpty(PlayerBucketEmptyEvent event) {
        deny(event, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onBucketEntity(PlayerBucketEntityEvent event) {
        deny(event, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntity(PlayerInteractEntityEvent event) {
        deny(event, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityAt(PlayerInteractAtEntityEvent event) {
        deny(event, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onArmorStand(PlayerArmorStandManipulateEvent event) {
        deny(event, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onHang(HangingPlaceEvent event) {
        Player player = event.getPlayer();
        if (player != null) {
            deny(event, player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onHangingBreak(HangingBreakByEntityEvent event) {
        if (event.getRemover() instanceof Player player) {
            deny(event, player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onEntityPlace(EntityPlaceEvent event) {
        Player player = event.getPlayer();
        if (player != null) {
            deny(event, player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onProjectile(ProjectileLaunchEvent event) {
        if (event.getEntity().getShooter() instanceof Player player) {
            deny(event, player);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onFish(PlayerFishEvent event) {
        deny(event, event.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onConsume(PlayerItemConsumeEvent event) {
        deny(event, event.getPlayer());
    }

    /**
     * Destination: carriers are never hurt. Origin: damage only cancels a trip in progress, so
     * travelling cannot be used to fight or die without the items.
     */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) {
        if (destination) {
            if (event.getEntity() instanceof Player player && event.getCause() != EntityDamageEvent.DamageCause.VOID) {
                deny(event, player);
            }
            return;
        }
        Player attacker = attacker(event);
        if (attacker != null && transfer.disarmed(attacker.getUniqueId())) {
            event.setCancelled(true);
        } else if (event.getEntity() instanceof Player player && transfer.shield(player)) {
            event.setCancelled(true);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onHurt(EntityDamageEvent event) {
        if (!destination && event.getEntity() instanceof Player player) {
            transfer.hurt(player.getUniqueId());
        }
    }

    private static Player attacker(EntityDamageEvent event) {
        if (!(event instanceof EntityDamageByEntityEvent hit)) {
            return null;
        }
        if (hit.getDamager() instanceof Player player) {
            return player;
        }
        return hit.getDamager() instanceof Projectile shot && shot.getShooter() instanceof Player shooter ? shooter : null;
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onGameMode(PlayerGameModeChangeEvent event) {
        if (destination && event.getNewGameMode() != GameMode.ADVENTURE) {
            deny(event, event.getPlayer());
        }
    }

    /** Only listed commands: /trash, /kit, /give, /ec and the like would move or copy items. */
    @EventHandler(priority = EventPriority.LOWEST)
    public void onCommand(PlayerCommandPreprocessEvent event) {
        Player player = event.getPlayer();
        if (!destination) {
            return;
        }
        String label = event.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        // The way back works for everyone, also for those who came without luggage (bypass, direct join).
        if (settings.get().luggage().returnCommands().contains(label)) {
            event.setCancelled(true);
            transfer.goBack(player);
        } else if (restricted(player) && !settings.get().luggage().allowedCommands().contains(label)) {
            event.setCancelled(true);
            messages.send(player, "luggage.command-blocked");
        }
    }
}
