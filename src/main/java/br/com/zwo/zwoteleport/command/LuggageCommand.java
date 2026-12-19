package br.com.zwo.zwoteleport.command;

import br.com.zwo.zwoteleport.config.Settings;
import br.com.zwo.zwoteleport.luggage.LuggageTransfer;
import br.com.zwo.zwoteleport.message.Messages;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.function.Supplier;

/** {@code /zwoviajar <player>} on the sending server (console) and {@code /newera} on the receiving one. */
public final class LuggageCommand implements TabExecutor {

    private final LuggageTransfer transfer;
    private final Messages messages;
    private final Supplier<Settings> settings;

    public LuggageCommand(LuggageTransfer transfer, Messages messages, Supplier<Settings> settings) {
        this.transfer = transfer;
        this.messages = messages;
        this.settings = settings;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        Settings.LuggageRole role = settings.get().luggage().role();
        if (command.getName().equals("newera")) {
            if (sender instanceof Player player && transfer != null && role == Settings.LuggageRole.DESTINATION) {
                transfer.goBack(player);
            }
            return true;
        }
        if (!(sender instanceof ConsoleCommandSender) && !(sender instanceof RemoteConsoleCommandSender)
            && !sender.hasPermission("zwo.luggage.send")) {
            messages.send(sender, "general.no-permission");
            return true;
        }
        Player target = args.length == 1 ? Bukkit.getPlayerExact(args[0]) : null;
        if (target == null) {
            messages.send(sender, "general.invalid-usage", "usage", "/zwoviajar <jogador>");
        } else if (transfer == null || role != Settings.LuggageRole.ORIGIN) {
            sender.sendMessage("ZwoTeleport: luggage.role não é origin neste servidor.");
        } else {
            transfer.send(target);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        return List.of();
    }
}
