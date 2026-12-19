package br.com.zwo.zwoteleport.listener;

import br.com.zwo.zwoteleport.config.Settings;
import br.com.zwo.zwoteleport.message.Messages;
import br.com.zwo.zwoteleport.warp.WarpService;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;

/**
 * Keeps players without permission out of restricted worlds, whatever moved them there: this
 * plugin, another plugin, a command or logging in again after a VIP expired.
 */
public final class RestrictedWorldListener implements Listener {

    private final Plugin plugin;
    private final WarpService warps;
    private final Messages messages;
    private final Supplier<Settings> settings;

    public RestrictedWorldListener(Plugin plugin, WarpService warps, Messages messages, Supplier<Settings> settings) {
        this.plugin = plugin;
        this.warps = warps;
        this.messages = messages;
        this.settings = settings;
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        World to = event.getTo() == null ? null : event.getTo().getWorld();
        if (to == null || to.equals(event.getFrom().getWorld()) || allowed(event.getPlayer(), to)) {
            return;
        }
        event.setCancelled(true);
        messages.send(event.getPlayer(), "restricted-world.denied");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChangedWorld(PlayerChangedWorldEvent event) {
        eject(event.getPlayer(), true);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (player.isOnline()) {
                // Silent: a first login spawns in the main world before the player chose to go anywhere.
                eject(player, false);
            }
        });
    }

    private boolean allowed(Player player, World world) {
        return settings.get().restrictedWorlds().allows(world.getName(), player::hasPermission);
    }

    private void eject(Player player, boolean notify) {
        if (allowed(player, player.getWorld())) {
            return;
        }
        Location fallback = warps.get(settings.get().restrictedWorlds().fallbackWarp())
            .flatMap(warps::location)
            .orElseGet(() -> Bukkit.getWorlds().get(0).getSpawnLocation());
        player.teleportAsync(fallback);
        if (notify) {
            messages.send(player, "restricted-world.denied");
        }
    }
}
