package dev.combatlog;

import dev.combatlog.listeners.CombatListener;
import dev.combatlog.managers.CombatManager;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.plugin.java.JavaPlugin;

public class CombatLogPlugin extends JavaPlugin {

    private static CombatLogPlugin instance;
    private CombatManager combatManager;

    @Override
    public void onEnable() {
        instance = this;
        saveDefaultConfig();

        combatManager = new CombatManager(this);

        getServer().getPluginManager().registerEvents(new CombatListener(this), this);

        getLogger().info("CombatLog enabled! Folia-compatible combat tag system active.");
    }

    @Override
    public void onDisable() {
        // When server shuts down, cancel all timers WITHOUT killing players.
        // This distinguishes a server crash/stop from a player-initiated disconnect.
        if (combatManager != null) {
            combatManager.onServerShutdown();
        }
        getLogger().info("CombatLog disabled. All combat tags cleared safely (no kills on shutdown).");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (command.getName().equalsIgnoreCase("combatlog")) {
            if (!sender.hasPermission("combatlog.admin")) {
                sender.sendMessage(colorize("&cYou don't have permission to use this command."));
                return true;
            }
            if (args.length > 0 && args[0].equalsIgnoreCase("reload")) {
                reloadConfig();
                combatManager.reloadConfig();
                sender.sendMessage(colorize("&aCombatLog config reloaded!"));
            } else {
                sender.sendMessage(colorize("&eUsage: /combatlog reload"));
            }
            return true;
        }
        return false;
    }

    public static CombatLogPlugin getInstance() {
        return instance;
    }

    public CombatManager getCombatManager() {
        return combatManager;
    }

    public static String colorize(String message) {
        return message.replace("&", "§");
    }
}
