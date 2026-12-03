package xyz.merlionmchost.badges;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;

/**
 * TAB (the tab list and nametag plugin) puts every player in its own nametag teams, sent straight to each client, so our
 * team can't hide the game's nametag there: it would show under the badge tag. When TAB manages nametags, we ask it to
 * hide them instead (its API: NameTagManager.hideNameTag / showNameTag). Looked up by reflection: TAB is optional.
 */
final class TabHook {
    enum Result { HIDDEN, NOT_READY, NOT_MANAGED }

    private final Object api;
    private final Method getPlayer, getNameTags, hide, show;

    private TabHook(Object api, Method getPlayer, Method getNameTags, Method hide, Method show) {
        this.api = api;
        this.getPlayer = getPlayer;
        this.getNameTags = getNameTags;
        this.hide = hide;
        this.show = show;
    }

    /** The hook, or null when TAB isn't installed or its API isn't the one we know. */
    static TabHook find(Logger log) {
        if (!Bukkit.getPluginManager().isPluginEnabled("TAB")) return null;
        try {
            Class<?> apiClass = Class.forName("me.neznamy.tab.api.TabAPI");
            Class<?> tabPlayer = Class.forName("me.neznamy.tab.api.TabPlayer");
            Class<?> nameTags = Class.forName("me.neznamy.tab.api.nametag.NameTagManager");
            TabHook hook = new TabHook(apiClass.getMethod("getInstance").invoke(null), apiClass.getMethod("getPlayer", UUID.class),
                    apiClass.getMethod("getNameTagManager"), nameTags.getMethod("hideNameTag", tabPlayer), nameTags.getMethod("showNameTag", tabPlayer));
            log.info("TAB found: it hides the game's nametag under badge tags");
            return hook;
        } catch (ReflectiveOperationException | LinkageError e) {
            log.warning("TAB is installed but its API couldn't be used; badge holders may show two nametags (" + e + ")");
            return null;
        }
    }

    /** TAB's nametag manager, or null when TAB's nametag feature (scoreboard-teams) is off: then our own team works. */
    private Object nameTags() throws ReflectiveOperationException {
        return getNameTags.invoke(api);
    }

    /** Hides (or shows again) the player's game nametag through TAB. */
    Result set(Player p, boolean hidden) {
        try {
            Object manager = nameTags();
            if (manager == null) return Result.NOT_MANAGED;
            Object tp = getPlayer.invoke(api, p.getUniqueId());
            if (tp == null) return Result.NOT_READY; // TAB hasn't loaded this player yet (just joined)
            (hidden ? hide : show).invoke(manager, tp);
            return Result.HIDDEN;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return Result.NOT_MANAGED;
        }
    }
}
