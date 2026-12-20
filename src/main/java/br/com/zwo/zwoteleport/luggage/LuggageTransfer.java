package br.com.zwo.zwoteleport.luggage;

import br.com.serpens.eventlink.api.Bagagem;
import br.com.serpens.eventlink.api.BagagemApi;
import br.com.zwo.zwoteleport.config.Settings;
import br.com.zwo.zwoteleport.message.Messages;
import br.com.zwo.zwoteleport.storage.AtomicFiles;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.logging.Level;

/**
 * Takes a player's inventory to another server and back, on top of the SerpensEventLink "bagagem".
 * EventLink owns the items and their state machine; this class only decides when to capture on the
 * sending server and when to claim on the receiving one. Every failure keeps the player out.
 */
public final class LuggageTransfer {

    /** Used as event id and reference on both sides, so no other EventLink event can claim it. */
    static final String LUGGAGE_ID = "warpvip";
    static final String BYPASS = "zwo.luggage.bypass";
    private static final String CHANNEL = "BungeeCord";

    private final Plugin plugin;
    private final Messages messages;
    private final Supplier<Settings> settings;
    private final Predicate<UUID> inCombat;

    /** Origin: one token per trip, so a timer from an earlier trip cannot end a newer one. */
    private final Map<UUID, Object> leaving = new HashMap<>();
    private static final long HURT_WAIT_MILLIS = 5_000L;
    private static final long RETRY_WAIT_MILLIS = 30_000L;
    /** Origin: transfer ids already captured and still waiting for the connection. */
    private final Map<UUID, String> inTransit = new HashMap<>();
    /** Origin: trip cancelled by damage, items not back yet. */
    private final Set<UUID> shielded = new HashSet<>();
    private final Map<UUID, Long> lastHurt = new HashMap<>();
    private final Map<UUID, Long> retryAt = new HashMap<>();
    /** Destination: connection tokens of players who may not act yet. */
    private final Map<UUID, Object> waiting = new HashMap<>();
    private final Set<UUID> carrying = new HashSet<>();

    /** Origin: who left with luggage and has not come back. Kept on disk to survive restarts. */
    private final Set<UUID> away = new HashSet<>();
    private final Path awayFile;
    private final Consumer<Player> toSpawn;

    public LuggageTransfer(Plugin plugin, Messages messages, Supplier<Settings> settings, Predicate<UUID> inCombat,
                           Consumer<Player> toSpawn) {
        this.plugin = plugin;
        this.messages = messages;
        this.settings = settings;
        this.inCombat = inCombat;
        this.toSpawn = toSpawn;
        this.awayFile = plugin.getDataFolder().toPath().resolve("luggage-away.txt");
        loadAway();
        Bukkit.getMessenger().registerOutgoingPluginChannel(plugin, CHANNEL);
    }

    boolean isWaiting(UUID player) {
        return waiting.containsKey(player);
    }

    /** Destination: the player has, or is about to receive, luggage that must not leak here. */
    boolean isCarrying(UUID player) {
        return waiting.containsKey(player) || carrying.contains(player);
    }

    /** Origin: EventLink still holds this player's inventory. */
    boolean isHeld(UUID player) {
        BagagemApi api = api();
        return api != null && api.isLocked(player);
    }

    private BagagemApi api() {
        if (!Bukkit.getPluginManager().isPluginEnabled("SerpensEventLink")) {
            return null;
        }
        return Bagagem.get();
    }

    // ------------------------------------------------------------------ origin

    /** Captures the inventory and only then asks the proxy to move the player. */
    public void send(Player player) {
        UUID id = player.getUniqueId();
        String server = settings.get().luggage().server();
        if (player.hasPermission(BYPASS)) {
            connect(player, server);
            return;
        }
        if (leaving.containsKey(id)) {
            return;
        }
        BagagemApi api = api();
        if (api == null) {
            messages.send(player, "luggage.unavailable");
            return;
        }
        if (api.isLocked(id)) {
            messages.send(player, "luggage.pending");
            return;
        }
        long now = System.currentTimeMillis();
        if (unsafe(player) || retryAt.getOrDefault(id, 0L) > now) {
            messages.send(player, "luggage.not-now");
            return;
        }
        Object trip = new Object();
        leaving.put(id, trip);
        player.leaveVehicle();
        // Closing first lets any open menu give its items back before the snapshot is taken.
        player.closeInventory();
        Bukkit.getScheduler().runTaskLater(plugin, () -> capture(player, server, trip), 2L);
    }

    private void capture(Player player, String server, Object trip) {
        UUID id = player.getUniqueId();
        BagagemApi api = api();
        if (leaving.get(id) != trip) {
            return;
        }
        if (!player.isOnline() || api == null || api.isLocked(id) || unsafe(player)) {
            leaving.remove(id);
            if (player.isOnline()) {
                messages.send(player, "luggage.not-now");
            }
            return;
        }
        api.capture(player, LUGGAGE_ID, LUGGAGE_ID).whenComplete((transfer, error) -> {
            if (error != null) {
                leaving.remove(id, trip);
                plugin.getLogger().log(Level.WARNING, "Bagagem: captura de " + player.getName() + " recusada", error);
                if (player.isOnline()) {
                    messages.send(player, "luggage.unavailable");
                }
                return;
            }
            if (!player.isOnline() || leaving.get(id) != trip) {
                // EventLink gives the items back on the next join.
                leaving.remove(id, trip);
                api.abandon(transfer, "saiu");
                return;
            }
            setAway(id, true);
            inTransit.put(id, transfer);
            connect(player, server);
            long wait = settings.get().luggage().connectTimeoutSeconds() * 20L;
            Bukkit.getScheduler().runTaskLater(plugin, () -> {
                if (leaving.remove(id, trip) && player.isOnline()) {
                    inTransit.remove(id);
                    api.abandon(transfer, "nao-conectou");
                    setAway(id, false);
                    messages.send(player, "luggage.connect-failed");
                }
            }, wait);
        });
    }

    /**
     * Someone back from the other server goes to spawn instead of where they left, which may be
     * inside the portal that sent them.
     */
    void cameBack(Player player) {
        if (!away.contains(player.getUniqueId())) {
            return;
        }
        setAway(player.getUniqueId(), false);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (player.isOnline()) {
                toSpawn.accept(player);
            }
        }, 2L);
    }

    private void loadAway() {
        if (!Files.exists(awayFile)) {
            return;
        }
        try {
            for (String line : Files.readAllLines(awayFile, StandardCharsets.UTF_8)) {
                if (!line.isBlank()) {
                    away.add(UUID.fromString(line.trim()));
                }
            }
        } catch (IOException | IllegalArgumentException error) {
            plugin.getLogger().warning("Não foi possível ler luggage-away.txt: " + error.getMessage());
        }
    }

    private void setAway(UUID player, boolean gone) {
        if (gone ? !away.add(player) : !away.remove(player)) {
            return;
        }
        StringBuilder text = new StringBuilder();
        away.forEach(id -> text.append(id).append('\n'));
        try {
            AtomicFiles.write(awayFile, text.toString(), false);
        } catch (IOException error) {
            plugin.getLogger().warning("Não foi possível gravar luggage-away.txt: " + error.getMessage());
        }
    }

    /** Someone who could lose items to a fight or a fall right now must not put them away. */
    private boolean unsafe(Player player) {
        UUID id = player.getUniqueId();
        return player.isDead() || player.isSleeping() || player.getFireTicks() > 0 || player.getFallDistance() > 3
            || player.isInLava() || inCombat.test(id)
            || System.currentTimeMillis() - lastHurt.getOrDefault(id, 0L) < HURT_WAIT_MILLIS;
    }

    void hurt(UUID player) {
        lastHurt.put(player, System.currentTimeMillis());
    }

    /**
     * Origin: damage during a trip cancels it and returns the items at once. Until they are back the
     * player takes and deals no damage, so there is never a fight without the items at stake.
     *
     * @return true when this damage must not happen
     */
    boolean shield(Player player) {
        UUID id = player.getUniqueId();
        String transfer = inTransit.remove(id);
        BagagemApi api = transfer == null ? null : api();
        if (api != null) {
            leaving.remove(id);
            shielded.add(id);
            retryAt.put(id, System.currentTimeMillis() + RETRY_WAIT_MILLIS);
            setAway(id, false);
            api.abandon(transfer, "dano");
            messages.send(player, "luggage.cancelled");
            return true;
        }
        if (shielded.contains(id)) {
            if (isHeld(id)) {
                return true;
            }
            shielded.remove(id);
        }
        // Still before the capture: the trip is simply dropped and the damage is real.
        leaving.remove(id);
        return false;
    }

    /** Origin: true while the player's inventory is away, so their own attacks do not count. */
    boolean disarmed(UUID player) {
        return inTransit.containsKey(player) || shielded.contains(player) && isHeld(player);
    }

    // ------------------------------------------------------------------ destination

    void arrive(Player player) {
        if (player.hasPermission(BYPASS)) {
            return;
        }
        UUID id = player.getUniqueId();
        Object token = new Object();
        waiting.put(id, token);
        Bukkit.getScheduler().runTaskLater(plugin, () -> claim(player, token), 5L);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            if (waiting.get(id) == token) {
                sendBack(player, "luggage.unavailable");
            }
        }, settings.get().luggage().connectTimeoutSeconds() * 20L);
    }

    private void claim(Player player, Object token) {
        UUID id = player.getUniqueId();
        if (waiting.get(id) != token || !player.isOnline()) {
            return;
        }
        BagagemApi api = api();
        if (api == null) {
            sendBack(player, "luggage.unavailable");
            return;
        }
        api.claim(player, LUGGAGE_ID, LUGGAGE_ID).whenComplete((claim, error) -> {
            // Gone already: EventLink returns the luggage by itself.
            if (waiting.get(id) != token || !player.isOnline()) {
                return;
            }
            if (error != null) {
                plugin.getLogger().warning("Bagagem: " + player.getName() + " sem bagagem para receber: " + error.getMessage());
                if (player.isOp()) {
                    // Operators may join directly (/server) and stay without luggage.
                    waiting.remove(id);
                    return;
                }
                sendBack(player, "luggage.no-luggage");
                return;
            }
            if (!player.isOp()) {
                player.setGameMode(GameMode.ADVENTURE);
            }
            // Marks the transfer as in use: from now on what is in the inventory is what goes back.
            api.fighting(claim.transferId(), LUGGAGE_ID, player.getInventory().getContents())
                .whenComplete((marked, failure) -> {
                    if (waiting.get(id) != token || !player.isOnline()) {
                        return;
                    }
                    if (failure != null || !Boolean.TRUE.equals(marked)) {
                        sendBack(player, "luggage.unavailable");
                        return;
                    }
                    carrying.add(id);
                    waiting.remove(id);
                    messages.send(player, "luggage.arrived");
                });
        });
    }

    private void sendBack(Player player, String message) {
        if (!player.isOnline()) {
            return;
        }
        UUID id = player.getUniqueId();
        Object token = waiting.get(id);
        messages.send(player, message);
        goBack(player);
        Bukkit.getScheduler().runTaskLater(plugin, () -> {
            // Still here: never leave someone playing without their luggage.
            if (player.isOnline() && token != null && waiting.get(id) == token) {
                player.kick(messages.component("luggage.no-luggage"));
            }
        }, 100L);
    }

    public void goBack(Player player) {
        connect(player, settings.get().luggage().returnServer());
    }

    /** EventLink itself returns the inventory on quit; here we only forget the player. */
    void quit(UUID player) {
        leaving.remove(player);
        inTransit.remove(player);
        shielded.remove(player);
        waiting.remove(player);
        carrying.remove(player);
    }

    private void connect(Player player, String server) {
        try (ByteArrayOutputStream bytes = new ByteArrayOutputStream(); DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeUTF("Connect");
            out.writeUTF(server);
            player.sendPluginMessage(plugin, CHANNEL, bytes.toByteArray());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
