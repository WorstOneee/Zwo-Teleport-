package br.com.zwo.zwoteleport.luggage;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.logging.Level;

/** Asks CombatLogX, when present, whether a player is fighting. Reflection: no build dependency. */
public final class CombatLogXHook {

    private static final String API = "com.github.sirblobman.combatlogx.api.";

    private CombatLogXHook() {
    }

    public static boolean inCombat(UUID id) {
        Plugin combat = Bukkit.getPluginManager().getPlugin("CombatLogX");
        Player player = Bukkit.getPlayer(id);
        if (combat == null || !combat.isEnabled() || player == null) {
            return false;
        }
        try {
            ClassLoader loader = combat.getClass().getClassLoader();
            Object manager = Class.forName(API + "ICombatLogX", false, loader).getMethod("getCombatManager").invoke(combat);
            return (boolean) Class.forName(API + "manager.ICombatManager", false, loader)
                .getMethod("isInCombat", Player.class).invoke(manager, player);
        } catch (ReflectiveOperationException error) {
            // Unknown is treated as fighting: better no trip than items hidden from a fight.
            Bukkit.getLogger().log(Level.SEVERE, "ZwoTeleport: não foi possível consultar o CombatLogX.", error);
            return true;
        }
    }
}
