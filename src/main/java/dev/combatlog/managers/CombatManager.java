package dev.combatlog.managers;

import dev.combatlog.CombatLogPlugin;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Manages all combat tags.
 *
 * Folia note: Each player runs their combat countdown on their own region scheduler
 * (entity scheduler), which is the correct pattern for Folia.
 *
 * Shutdown safety: The plugin tracks whether the server is shutting down.
 * If it is, players are NOT killed on disconnect — this covers crashes and restarts.
 */
public class CombatManager {

    private final CombatLogPlugin plugin;

    /** Maps player UUID → their active combat entry */
    private final Map<UUID, CombatEntry> combatMap = new ConcurrentHashMap<>();

    /** Set to true during onDisable so disconnect handling skips kill logic */
    private volatile boolean serverShuttingDown = false;

    public CombatManager(CombatLogPlugin plugin) {
        this.plugin = plugin;
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Public API
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Tag both the attacker and the victim into combat.
     * Safe to call from any thread.
     */
    public void tagPlayers(Player attacker, Player victim) {
        if (attacker != null && !attacker.hasPermission("combatlog.bypass")) {
            tagPlayer(attacker);
        }
        if (victim != null && !victim.hasPermission("combatlog.bypass")) {
            tagPlayer(victim);
        }
    }

    /**
     * Tag a single player into combat (or reset their timer if already tagged).
     */
    public void tagPlayer(Player player) {
        UUID uuid = player.getUniqueId();
        boolean wasAlreadyTagged = combatMap.containsKey(uuid);

        // Cancel existing task if any
        CombatEntry existing = combatMap.get(uuid);
        if (existing != null) {
            existing.cancelTask();
        }

        int duration = plugin.getConfig().getInt("combat-duration", 20);
        CombatEntry entry = new CombatEntry(duration);

        // Schedule the per-second countdown on the player's entity scheduler (Folia-safe)
        ScheduledTask task = player.getScheduler().runAtFixedRate(
                plugin,
                scheduledTask -> tickCombat(player, uuid),
                null,   // retired callback (player left the world mid-task)
                1L,     // initial delay in ticks
                20L     // period: 20 ticks = 1 second
        );

        if (task == null) {
            // Player's scheduler rejected the task (likely not in a valid region yet)
            // Try again via global scheduler as fallback
            Bukkit.getGlobalRegionScheduler().runAtFixedRate(
                    plugin,
                    t -> {
                        Player p = Bukkit.getPlayer(uuid);
                        if (p == null || !p.isOnline()) {
                            t.cancel();
                            return;
                        }
                        tickCombat(p, uuid);
                    },
                    1L,
                    20L
            );
            // Use a dummy entry; we won't have the task ref but the global scheduler handles it
            combatMap.put(uuid, new CombatEntry(duration));
        } else {
            entry.setTask(task);
            combatMap.put(uuid, entry);
        }

        if (!wasAlreadyTagged) {
            // Send initial "you are now in combat" message
            String msg = plugin.getConfig().getString("messages.tagged",
                    "&cYou are now in combat! You have &e{seconds} seconds &cbefore you are safe.");
            msg = msg.replace("{seconds}", String.valueOf(duration));
            sendMessage(player, msg);

            if (plugin.getConfig().getBoolean("play-sound-on-tag", true)) {
                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 0.5f);
            }
        }
    }

    /**
     * Remove a player from combat immediately (e.g., on death).
     */
    public void removeFromCombat(UUID uuid) {
        CombatEntry entry = combatMap.remove(uuid);
        if (entry != null) {
            entry.cancelTask();
        }
    }

    /**
     * @return true if the player is currently in combat.
     */
    public boolean isInCombat(UUID uuid) {
        return combatMap.containsKey(uuid);
    }

    /**
     * @return seconds remaining in combat, or 0 if not in combat.
     */
    public int getSecondsRemaining(UUID uuid) {
        CombatEntry entry = combatMap.get(uuid);
        return entry != null ? entry.getSecondsRemaining() : 0;
    }

    /**
     * Called when a player disconnects. If they are in combat, kill them.
     * If the server is shutting down, skip the kill.
     */
    public void handleDisconnect(Player player) {
        UUID uuid = player.getUniqueId();
        if (!isInCombat(uuid)) return;

        removeFromCombat(uuid);

        if (serverShuttingDown) {
            // Server restart/crash — do NOT punish the player
            plugin.getLogger().info("[CombatLog] Server shutting down — skipping kill for " + player.getName());
            return;
        }

        // Player intentionally logged out during combat — kill them
        killCombatLogger(player);
    }

    /**
     * Called from onDisable. Sets the shutdown flag so no players are killed.
     */
    public void onServerShutdown() {
        serverShuttingDown = true;
        // Cancel all tasks gracefully
        for (CombatEntry entry : combatMap.values()) {
            entry.cancelTask();
        }
        combatMap.clear();
    }

    public void reloadConfig() {
        // Config is read live from getConfig() calls, nothing to cache here
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Internal helpers
    // ─────────────────────────────────────────────────────────────────────────

    private void tickCombat(Player player, UUID uuid) {
        if (!player.isOnline()) {
            // Player is gone but disconnect event hasn't fired yet (shouldn't normally happen)
            removeFromCombat(uuid);
            return;
        }

        CombatEntry entry = combatMap.get(uuid);
        if (entry == null) {
            return; // Was removed externally
        }

        int remaining = entry.decrementAndGet();

        if (remaining <= 0) {
            // Combat expired naturally
            removeFromCombat(uuid);
            String msg = plugin.getConfig().getString("messages.untagged",
                    "&aYou are no longer in combat. You are safe!");
            sendMessage(player, msg);
            sendActionBar(player, ""); // Clear action bar

            if (plugin.getConfig().getBoolean("play-sound-on-untag", true)) {
                player.playSound(player.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1.2f);
            }
        } else {
            // Send action bar countdown
            String actionBarMsg = plugin.getConfig().getString(
                    "messages.actionbar-combat", "&c⚔ Combat: &e{seconds}s &cremaining");
            actionBarMsg = actionBarMsg.replace("{seconds}", String.valueOf(remaining));
            sendActionBar(player, actionBarMsg);
        }
    }

    private void killCombatLogger(Player player) {
        // Run the kill on the player's entity scheduler to be Folia-safe
        player.getScheduler().run(plugin, task -> {
            if (!player.isOnline()) return;

            String deathMsg = plugin.getConfig().getString("messages.logout-kill",
                    "&cYou were killed for logging out during combat!");
            // Player is offline so we can't send them a message directly,
            // but we can store it and send on rejoin if desired.
            // For now we just kill them.
            player.setHealth(0.0);

            // Broadcast to online players
            if (plugin.getConfig().getBoolean("broadcast-on-combatlog", true)) {
                String broadcast = plugin.getConfig().getString(
                        "messages.combatlog-broadcast",
                        "&e{player} &ctried to combat log and was killed!");
                broadcast = broadcast.replace("{player}", player.getName());
                final String finalBroadcast = broadcast;
                Bukkit.getOnlinePlayers().forEach(p -> sendMessage(p, finalBroadcast));
            }
        }, null);
    }

    private void sendMessage(Player player, String message) {
        Component component = LegacyComponentSerializer.legacyAmpersand().deserialize(message);
        player.sendMessage(component);
    }

    private void sendActionBar(Player player, String message) {
        Component component = message.isEmpty()
                ? Component.empty()
                : LegacyComponentSerializer.legacyAmpersand().deserialize(message);
        player.sendActionBar(component);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Inner class: CombatEntry
    // ─────────────────────────────────────────────────────────────────────────

    private static class CombatEntry {
        private int secondsRemaining;
        private ScheduledTask task;

        CombatEntry(int seconds) {
            this.secondsRemaining = seconds;
        }

        int decrementAndGet() {
            return --secondsRemaining;
        }

        int getSecondsRemaining() {
            return secondsRemaining;
        }

        void setTask(ScheduledTask task) {
            this.task = task;
        }

        void cancelTask() {
            if (task != null && task.getExecutionState() != ScheduledTask.ExecutionState.CANCELLED) {
                task.cancel();
            }
        }
    }
}
