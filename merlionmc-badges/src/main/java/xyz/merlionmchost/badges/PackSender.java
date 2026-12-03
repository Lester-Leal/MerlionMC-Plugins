package xyz.merlionmchost.badges;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;

/**
 * Offers each player the small badge icon pack and remembers who loaded it: only they are shown the icon; everyone
 * else sees the plain name (never an empty box). From 1.20.3 the pack is sent alongside the server's own pack. On
 * older versions a server can send only one pack, so ours is offered only when the owner hasn't set one.
 */
final class PackSender {
    /** Our pack's id, the same everywhere, so clients cache it once. */
    static final UUID PACK_ID = UUID.nameUUIDFromBytes("merlionmc:badges".getBytes(StandardCharsets.UTF_8));
    // Shown under "This server recommends (or requires) a custom resource pack" in the player's game.
    private static final String ASK = "Show MerlionMC badges beside player names? It's a tiny one-time download (a few KB).";
    private static final String REQUIRED = "This server shows MerlionMC badges beside player names. The pack is tiny (a few KB) and downloads once.";

    private final Logger log;
    private final Method addPack; // Player#addResourcePack(UUID, String, byte[], String, boolean): 1.20.3+
    private final Method statusId; // PlayerResourcePackStatusEvent#getID(): 1.20.3+
    private final Set<UUID> loaded = ConcurrentHashMap.newKeySet();
    private final Set<UUID> offered = ConcurrentHashMap.newKeySet();
    private boolean warnedOld;

    PackSender(Logger log) {
        this.log = log;
        addPack = method(Player.class, "addResourcePack", UUID.class, String.class, byte[].class, String.class, boolean.class);
        statusId = method(PlayerResourcePackStatusEvent.class, "getID");
    }

    private static Method method(Class<?> c, String name, Class<?>... args) {
        try {
            return c.getMethod(name, args);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    boolean hasLoaded(Player p) {
        return loaded.contains(p.getUniqueId());
    }

    /** `required`: the owner's switch (badges.yml pack.required): players who decline can't join. */
    void offer(Player p, String url, byte[] hash, boolean required) {
        if (url.isEmpty() || hash == null) return;
        try {
            if (addPack != null) {
                addPack.invoke(p, PACK_ID, url, hash, required ? REQUIRED : ASK, required);
            } else if (Bukkit.getResourcePack().isEmpty()) {
                p.setResourcePack(url, hash, required ? REQUIRED : ASK, required);
            } else {
                if (!warnedOld) log.info("This version can only send one resource pack and the server already has one: badge icons stay off, names show plain");
                warnedOld = true;
                return;
            }
            offered.add(p.getUniqueId());
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.warning("Couldn't offer the badge pack to " + p.getName() + ": " + e);
        }
    }

    /** Tracks whether the player loaded our pack. Returns true when that changed. */
    boolean status(PlayerResourcePackStatusEvent e) {
        UUID player = e.getPlayer().getUniqueId();
        if (!offered.contains(player)) return false;
        if (statusId != null) {
            try {
                if (!PACK_ID.equals(statusId.invoke(e))) return false;
            } catch (ReflectiveOperationException ignored) {
                return false;
            }
        }
        String s = e.getStatus().name();
        if (s.equals("SUCCESSFULLY_LOADED")) return loaded.add(player);
        if (s.equals("DECLINED") || s.startsWith("FAILED") || s.equals("INVALID_URL") || s.equals("DISCARDED")) return loaded.remove(player);
        return false;
    }

    void forget(Player p) {
        loaded.remove(p.getUniqueId());
        offered.remove(p.getUniqueId());
    }
}
