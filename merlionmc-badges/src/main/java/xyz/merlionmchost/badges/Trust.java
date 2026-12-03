package xyz.merlionmchost.badges;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

/**
 * Whose badge can be shown: we must be sure the player is who their name says. Online mode: Mojang checked them.
 * Bedrock (Floodgate): Xbox checked them. Offline mode: only after they log in with MerlionMCAuth; without it, nobody.
 * Both plugins are optional and looked up by reflection, so this plugin has no build dependency on them.
 */
final class Trust {
    private final Plugin auth;
    private final Method isLoggedIn;
    private final Object floodgate;
    private final Method isBedrock;

    Trust(Logger log) {
        Plugin a = Bukkit.getPluginManager().getPlugin("MerlionMCAuth");
        Method login = null;
        if (a != null && a.isEnabled()) {
            try {
                login = a.getClass().getMethod("isLoggedIn", Player.class);
            } catch (ReflectiveOperationException e) {
                log.warning("MerlionMCAuth is installed but too old to tell who has logged in; offline-mode badges stay hidden");
            }
        }
        auth = login == null ? null : a;
        isLoggedIn = login;

        Object api = null;
        Method bedrock = null;
        if (Bukkit.getPluginManager().isPluginEnabled("floodgate")) {
            try {
                Class<?> c = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
                api = c.getMethod("getInstance").invoke(null);
                bedrock = c.getMethod("isFloodgatePlayer", UUID.class);
            } catch (ReflectiveOperationException | LinkageError e) {
                log.warning("Floodgate is installed but its API couldn't be used; Bedrock players are treated like Java players");
            }
        }
        floodgate = api;
        isBedrock = bedrock;

        if (!Bukkit.getOnlineMode()) {
            log.info(auth == null
                    ? "Offline mode without MerlionMCAuth: names can't be trusted, so only Bedrock players' badges show"
                    : "Offline mode: a player's badge shows once they log in with MerlionMCAuth");
        }
    }

    boolean isBedrock(Player p) {
        if (isBedrock == null) return false;
        try {
            return (boolean) isBedrock.invoke(floodgate, p.getUniqueId());
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    /** Whether the player is verified, and if so whether their badge is listed by UUID (true) or by name (false). */
    Verified verify(Player p) {
        if (Bukkit.getOnlineMode() || isBedrock(p)) return Verified.BY_UUID;
        if (auth == null) return Verified.NO;
        try {
            return (boolean) isLoggedIn.invoke(auth, p) ? Verified.BY_NAME : Verified.NO;
        } catch (ReflectiveOperationException e) {
            return Verified.NO;
        }
    }

    /**
     * Offline mode with no MerlionMCAuth: no name can be trusted, so a badge can only be shown for one session, after the
     * player proves who they are with a dashboard code (only someone signed in to that MerlionMC account has it).
     */
    boolean sessionOnly() {
        return !Bukkit.getOnlineMode() && auth == null;
    }

    enum Verified { NO, BY_UUID, BY_NAME }
}
