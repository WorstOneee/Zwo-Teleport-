package br.com.zwo.zwoteleport.listener;

import br.com.zwo.zwoteleport.config.Settings;
import br.com.zwo.zwoteleport.message.Messages;
import br.com.zwo.zwoteleport.warp.WarpService;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.function.Supplier;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.bukkit.plugin.Plugin;

/**
 * Handles players coming from another server: the sender gives them a temporary
 * {@code zwo.arrival.<warp>} permission and this listener takes them to that warp. It can also send
 * players without any of the listed permissions back to another server.
 */
public final class ArrivalListener implements Listener {

    static final String PREFIX = "zwo.arrival.";
    private static final String CHANNEL = "BungeeCord";

    private final Plugin plugin;
    private final WarpService warps;
    private final Messages messages;
    private final Supplier<Settings> settings;

    public ArrivalListener(Plugin plugin, WarpService warps, Messages messages, Supplier<Settings> settings) {
        this.plugin = plugin;
        this.warps = warps;
        this.messages = messages;
        this.settings = settings;
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        if (settings.get().arrival().enabled()) {
            // After other join handlers, so their teleports do not override the destination.
            Bukkit.getScheduler().runTaskLater(plugin, () -> arrive(event.getPlayer()), 10L);
        }
    }

    private void arrive(Player player) {
        if (!player.isOnline()) {
            return;
        }
        Settings.Arrival arrival = settings.get().arrival();
        if (!arrival.allows(player::hasPermission)) {
            messages.send(player, "restricted-world.denied");
            connect(player, arrival.denyServer());
            return;
        }
        // Only explicitly granted nodes: hasPermission would be true for any warp to an operator.
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            String node = info.getPermission();
            if (info.getValue() && node.startsWith(PREFIX)) {
                warps.get(node.substring(PREFIX.length()))
                    .flatMap(warps::location)
                    .ifPresent(player::teleportAsync);
                return;
            }
        }
    }

    private void connect(Player player, String server) {
        if (server.isEmpty()) {
            return;
        }
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF("Connect");
            out.writeUTF(server);
            player.sendPluginMessage(plugin, CHANNEL, bytes.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
