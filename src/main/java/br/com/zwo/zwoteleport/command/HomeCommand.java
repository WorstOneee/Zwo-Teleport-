package br.com.zwo.zwoteleport.command;

import br.com.zwo.zwoteleport.api.TeleportCause;
import br.com.zwo.zwoteleport.config.Settings;
import br.com.zwo.zwoteleport.home.HomeService;
import br.com.zwo.zwoteleport.message.Messages;
import br.com.zwo.zwoteleport.teleport.Destination;
import br.com.zwo.zwoteleport.teleport.TeleportPlan;
import br.com.zwo.zwoteleport.api.TeleportResult;
import br.com.zwo.zwoteleport.teleport.TeleportService;
import br.com.zwo.zwoteleport.util.NameMatcher;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * /home [nome], /sethome [nome], /delhome &lt;nome&gt; e /homes. O teleporte segue as regras de /warp
 * (warmup, cooldown e bloqueio em combate).
 */
public final class HomeCommand implements TabExecutor {

    public enum Mode { HOME, SET, DELETE, LIST }

    public static final String PERMISSION = "zwo.home";

    private final HomeService homes;
    private final TeleportService teleports;
    private final Messages messages;
    private final Supplier<Settings> settings;
    private final Mode mode;

    public HomeCommand(HomeService homes, TeleportService teleports, Messages messages, Supplier<Settings> settings, Mode mode) {
        this.homes = homes;
        this.teleports = teleports;
        this.messages = messages;
        this.settings = settings;
        this.mode = mode;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Player player = CommandSupport.requirePlayer(sender, messages);
        if (player == null || !CommandSupport.require(player, PERMISSION, messages)) {
            return true;
        }
        switch (mode) {
            case LIST -> list(player);
            case SET -> set(player, args);
            case DELETE -> delete(player, args);
            case HOME -> home(player, args);
        }
        return true;
    }

    private void list(Player player) {
        Map<String, HomeService.Home> own = homes.of(player.getUniqueId());
        int limit = homes.limit(player);
        String max = limit == Integer.MAX_VALUE ? "∞" : Integer.toString(limit);
        if (own.isEmpty()) {
            messages.send(player, "home.list-empty", "max", max);
            return;
        }
        String separator = messages.catalog().raw("home.list-separator");
        messages.send(player, "home.list", "homes", String.join(separator, own.keySet()),
            "count", Integer.toString(own.size()), "max", max);
    }

    private void set(Player player, String[] args) {
        if (args.length > 1) {
            messages.send(player, "general.invalid-usage", "usage", "/sethome [nome]");
            return;
        }
        String name = args.length == 0 ? HomeService.DEFAULT_NAME : HomeService.normalize(args[0]);
        if (!HomeService.validName(name)) {
            messages.send(player, "home.invalid-name");
            return;
        }
        int limit = homes.limit(player);
        switch (homes.set(player, name, limit)) {
            case CREATED -> messages.send(player, "home.created", "home", name);
            case UPDATED -> messages.send(player, "home.updated", "home", name);
            case LIMIT -> messages.send(player, "home.limit", "max", Integer.toString(limit));
        }
    }

    private void delete(Player player, String[] args) {
        if (args.length != 1) {
            messages.send(player, "general.invalid-usage", "usage", "/delhome <nome>");
            return;
        }
        String name = HomeService.normalize(args[0]);
        if (homes.delete(player.getUniqueId(), name)) {
            messages.send(player, "home.deleted", "home", name);
        } else {
            messages.send(player, "home.not-found", "home", args[0]);
        }
    }

    private void home(Player player, String[] args) {
        if (args.length > 1) {
            messages.send(player, "general.invalid-usage", "usage", "/home [nome]");
            return;
        }
        Map<String, HomeService.Home> own = homes.of(player.getUniqueId());
        if (own.isEmpty()) {
            messages.send(player, "home.none");
            return;
        }
        String name;
        if (args.length == 1) {
            name = HomeService.normalize(args[0]);
        } else if (own.size() == 1) {
            name = own.keySet().iterator().next();
        } else if (own.containsKey(HomeService.DEFAULT_NAME)) {
            name = HomeService.DEFAULT_NAME;
        } else {
            list(player);
            return;
        }
        HomeService.Home home = own.get(name);
        if (home == null) {
            messages.send(player, "home.not-found", "home", name);
            return;
        }
        Settings config = settings.get();
        Destination destination = () -> {
            World world = Bukkit.getWorld(home.world());
            if (world == null) {
                return Destination.Resolved.fail(TeleportResult.Reason.WORLD_UNAVAILABLE, "home.unavailable", "home", name);
            }
            return Destination.Resolved.ok(new Location(world, home.x(), home.y(), home.z(), home.yaw(), home.pitch()));
        };
        TeleportPlan plan = new TeleportPlan(
            TeleportCause.WARP,
            destination,
            null,
            null,
            config.warps().useWarmup(),
            true,
            true,
            config.safety().modeFor(TeleportCause.PLUGIN),
            config.safety().respectWorldBorder(),
            "home.teleported",
            new String[] {"home", name},
            true);
        teleports.start(player, plan);
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (mode == Mode.LIST || args.length != 1 || !(sender instanceof Player player)) {
            return List.of();
        }
        return NameMatcher.suggest(new ArrayList<>(homes.of(player.getUniqueId()).keySet()), args[0]);
    }
}
