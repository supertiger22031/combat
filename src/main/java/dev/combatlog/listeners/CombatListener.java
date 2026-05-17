package dev.combatlog.listeners;

import dev.combatlog.CombatLogPlugin;
import dev.combatlog.managers.CombatManager;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.entity.*;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.projectiles.ProjectileSource;

/**
 * Listens for all relevant combat events and delegates to CombatManager.
 *
 * Covered triggers:
 *  - Melee (sword, axe, fist, trident, etc.)
 *  - Bow / crossbow arrows
 *  - Thrown tridents
 *  - Snowballs, eggs, fishing rod hook (all projectiles that originate from a player)
 *
 * Explicitly NOT covered (per spec):
 *  - End Crystals  → damage cause filtered out
 *  - Respawn Anchors → damage cause filtered out
 */
public class CombatListener implements Listener {

    private final CombatLogPlugin plugin;
    private final CombatManager combatManager;

    public CombatListener(CombatLogPlugin plugin) {
        this.plugin = plugin;
        this.combatManager = plugin.getCombatManager();
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Combat tagging
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Fires whenever an entity damages another entity.
     * We filter to only cases where a Player is involved on the attacking side,
     * and the victim is also a Player.
     */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamage(EntityDamageByEntityEvent event) {
        // We only care about player-vs-player
        if (!(event.getEntity() instanceof Player victim)) return;

        Player attacker = resolveAttacker(event.getDamager());
        if (attacker == null) return;

        // Skip self-damage
        if (attacker.equals(victim)) return;

        // Skip end crystal damage
        if (event.getDamager() instanceof EnderCrystal) return;

        // Skip respawn anchor explosions (BlockExplosion / EntityExplosion by world)
        // These are caught by checking the damager type
        if (isCrystalOrAnchorDamage(event)) return;

        // Tag both players
        combatManager.tagPlayers(attacker, victim);

        // Send a "tagged by" message to the victim (only once when newly tagged)
        if (!combatManager.isInCombat(victim.getUniqueId())) {
            // Note: tagPlayers already tags them; this message goes out if they weren't already in combat.
            // We send it regardless as an informational reminder.
        }
        sendTaggedByMessage(victim, attacker);
        sendTaggedByMessage(attacker, victim);
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Death — remove combat tag
    // ─────────────────────────────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        combatManager.removeFromCombat(event.getEntity().getUniqueId());
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Disconnect — kill if in combat (unless server is shutting down)
    // ─────────────────────────────────────────────────────────────────────────

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onPlayerQuit(PlayerQuitEvent event) {
        combatManager.handleDisconnect(event.getPlayer());
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Helpers
    // ─────────────────────────────────────────────────────────────────────────

    /**
     * Given a damager entity, resolve the responsible Player.
     * Handles:
     *   - Direct melee (Player)
     *   - Arrows/projectiles shot by a Player
     *   - Thrown tridents
     *   - Fishing hook
     */
    private Player resolveAttacker(Entity damager) {
        // Direct melee
        if (damager instanceof Player player) {
            return player;
        }

        // Projectile (arrow, trident, snowball, egg, fireball, etc.)
        if (damager instanceof Projectile projectile) {
            ProjectileSource shooter = projectile.getShooter();
            if (shooter instanceof Player player) {
                return player;
            }
        }

        // Fishing hook
        if (damager instanceof FishHook hook) {
            if (hook.getOwner() instanceof Player player) {
                return player;
            }
        }

        return null;
    }

    /**
     * Returns true if the damage was from an End Crystal or Respawn Anchor.
     * End crystal entities are of type EnderCrystal.
     * Respawn anchor explosions come as a BlockExplosion-style event with no specific entity,
     * but in 1.21 anchors show as BLOCK_EXPLOSION. We check the damage cause.
     */
    private boolean isCrystalOrAnchorDamage(EntityDamageByEntityEvent event) {
        Entity damager = event.getDamager();

        // End Crystal direct explosion
        if (damager instanceof EnderCrystal) return true;

        // Explosion entities that were caused by a crystal or anchor
        // In 1.21, damage from a respawn anchor is EntityDamageEvent.DamageCause.BLOCK_EXPLOSION
        // but comes through EntityDamageByEntityEvent when the source block triggers it.
        // Check the cause on the original event.
        switch (event.getCause()) {
            case BLOCK_EXPLOSION:
                // Could be anchor — block it to be safe (anchors only in the nether,
                // but we exclude all block explosions from tagging to be safe)
                return true;
            default:
                break;
        }

        return false;
    }

    private void sendTaggedByMessage(Player receiver, Player other) {
        // Only send the "tagged by" message if it's a fresh tag OR a refresh
        String msg = plugin.getConfig().getString("messages.tagged-by",
                "&cYou entered combat with &e{player}&c!");
        msg = msg.replace("{player}", other.getName());
        Component component = LegacyComponentSerializer.legacyAmpersand().deserialize(msg);
        receiver.sendMessage(component);
    }
}
