package br.com.zwo.zwoteleport.home;

import org.bukkit.Location;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.permissions.PermissionAttachmentInfo;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * Homes dos jogadores, gravadas em homes.yml. O limite vem da maior permissão
 * {@code zwo.home.limit.<n>} do jogador (os grupos VIP dão 3, 5, 8, 12); sem nenhuma vale {@link #DEFAULT_LIMIT}.
 */
public final class HomeService {

    public static final int DEFAULT_LIMIT = 1;
    public static final String LIMIT_PREFIX = "zwo.home.limit.";
    public static final String UNLIMITED = "zwo.home.unlimited";
    public static final String DEFAULT_NAME = "home";
    private static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,16}");

    /** Posição salva; o mundo é guardado pelo nome. */
    public record Home(String world, double x, double y, double z, float yaw, float pitch) {
        static Home of(Location l) {
            return new Home(l.getWorld().getName(), l.getX(), l.getY(), l.getZ(), l.getYaw(), l.getPitch());
        }
    }

    private final Path file;
    private final Logger logger;
    private final Map<UUID, Map<String, Home>> homes = new ConcurrentHashMap<>();

    public HomeService(Path file, Logger logger) {
        this.file = file;
        this.logger = logger;
        load();
    }

    public static String normalize(String name) {
        return name == null ? "" : name.toLowerCase(Locale.ROOT);
    }

    public static boolean validName(String name) {
        return NAME.matcher(name).matches();
    }

    /** Homes do jogador, na ordem em que foram criadas. */
    public Map<String, Home> of(UUID player) {
        return Collections.unmodifiableMap(homes.getOrDefault(player, Map.of()));
    }

    public int limit(Player player) {
        if (player.hasPermission(UNLIMITED)) {
            return Integer.MAX_VALUE;
        }
        int best = DEFAULT_LIMIT;
        for (PermissionAttachmentInfo info : player.getEffectivePermissions()) {
            best = Math.max(best, limitOf(info.getPermission(), info.getValue()));
        }
        return best;
    }

    /** {@code zwo.home.limit.8} concedida = 8; qualquer outra coisa = 0. */
    static int limitOf(String permission, boolean granted) {
        if (!granted || !permission.startsWith(LIMIT_PREFIX)) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(permission.substring(LIMIT_PREFIX.length())));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    public enum SetResult { CREATED, UPDATED, LIMIT }

    public SetResult set(Player player, String name, int limit) {
        Map<String, Home> own = homes.computeIfAbsent(player.getUniqueId(), id -> new LinkedHashMap<>());
        boolean exists = own.containsKey(name);
        if (!exists && own.size() >= limit) {
            return SetResult.LIMIT;
        }
        own.put(name, Home.of(player.getLocation()));
        save();
        return exists ? SetResult.UPDATED : SetResult.CREATED;
    }

    public boolean delete(UUID player, String name) {
        Map<String, Home> own = homes.get(player);
        if (own == null || own.remove(name) == null) {
            return false;
        }
        if (own.isEmpty()) {
            homes.remove(player);
        }
        save();
        return true;
    }

    // ----------------------------------------------------------- storage

    private void load() {
        if (!Files.isRegularFile(file)) {
            return;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(file.toFile());
        for (String id : y.getKeys(false)) {
            ConfigurationSection player = y.getConfigurationSection(id);
            if (player == null) {
                continue;
            }
            try {
                Map<String, Home> own = new LinkedHashMap<>();
                for (String name : player.getKeys(false)) {
                    ConfigurationSection h = player.getConfigurationSection(name);
                    if (h == null || h.getString("world") == null) {
                        continue;
                    }
                    own.put(name, new Home(h.getString("world"), h.getDouble("x"), h.getDouble("y"), h.getDouble("z"),
                        (float) h.getDouble("yaw"), (float) h.getDouble("pitch")));
                }
                if (!own.isEmpty()) {
                    homes.put(UUID.fromString(id), own);
                }
            } catch (IllegalArgumentException e) {
                logger.warning("homes.yml: entrada inválida ignorada: " + id);
            }
        }
    }

    private synchronized void save() {
        YamlConfiguration y = new YamlConfiguration();
        homes.forEach((id, own) -> own.forEach((name, h) -> {
            String base = id + "." + name + ".";
            y.set(base + "world", h.world());
            y.set(base + "x", h.x());
            y.set(base + "y", h.y());
            y.set(base + "z", h.z());
            y.set(base + "yaw", (double) h.yaw());
            y.set(base + "pitch", (double) h.pitch());
        }));
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, y.saveToString());
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            logger.log(Level.SEVERE, "Falha ao gravar homes.yml", e);
        }
    }
}
