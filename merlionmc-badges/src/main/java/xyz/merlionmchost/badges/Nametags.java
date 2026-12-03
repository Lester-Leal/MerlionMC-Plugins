package xyz.merlionmchost.badges;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.scoreboard.Scoreboard;
import org.bukkit.scoreboard.Team;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * The tag above a badge holder's head: "[icon] Name" in place of the game's own nametag. It's two text displays riding
 * the player: one with the icon, shown to players who loaded the icon pack, and one with the plain name for everyone
 * else, so nobody sees an empty box. The game's nametag is hidden through a scoreboard team. The holder never sees
 * their own tag (like the game's nametag), unless they turn it on with /mmbadges self. Where TAB manages nametags, TAB is
 * asked to hide the game's nametag instead (TabHook), since its own teams would override ours.
 */
final class Nametags {
    static final String TEAM = "mm_badges";
    /** Above the head, where the game draws its own nametag. */
    private static final float LIFT = 0.3f;

    private record Tag(String badge, TextDisplay icon, TextDisplay plain) {}

    private final Plugin plugin;
    private final Logger log;
    private final Map<UUID, Tag> tags = new HashMap<>();
    private final Set<UUID> warnedTeam = ConcurrentHashMap.newKeySet();
    final Set<UUID> seeSelf = ConcurrentHashMap.newKeySet();
    private final TabHook tab;
    /** Players whose game nametag we asked TAB to hide, so only those are shown again. */
    private final Set<UUID> tabHidden = ConcurrentHashMap.newKeySet();

    Nametags(Plugin plugin) {
        this.plugin = plugin;
        this.log = plugin.getLogger();
        this.tab = TabHook.find(log);
    }

    private Team team() {
        Scoreboard board = Bukkit.getScoreboardManager().getMainScoreboard();
        Team t = board.getTeam(TEAM);
        if (t == null) {
            t = board.registerNewTeam(TEAM);
            t.setOption(Team.Option.NAME_TAG_VISIBILITY, Team.OptionStatus.NEVER);
        }
        return t;
    }

    /** Whether the game's nametag can be hidden: the player isn't in another plugin's team (joining ours would move them). */
    private boolean claimNametag(Player p) {
        if (tab != null) {
            switch (tab.set(p, true)) {
                case HIDDEN -> {
                    tabHidden.add(p.getUniqueId());
                    return true;
                }
                case NOT_READY -> {
                    return false; // TAB loads the player in a moment; the next check tries again
                }
                case NOT_MANAGED -> {} // TAB's nametags are off: our own team below works
            }
        }
        Team current = Bukkit.getScoreboardManager().getMainScoreboard().getEntryTeam(p.getName());
        if (current != null && !current.getName().equals(TEAM)) {
            if (warnedTeam.add(p.getUniqueId()))
                log.info(p.getName() + " is in the team \"" + current.getName() + "\" (another plugin), so their badge tag is left off");
            return false;
        }
        if (current == null) team().addEntry(p.getName());
        return true;
    }

    /** Brings one player's tag up to date: created, replaced, or removed. `badge` null = no tag. */
    void sync(Player p, String badge) {
        boolean show = badge != null && !p.isDead() && p.getGameMode() != GameMode.SPECTATOR && !p.hasPotionEffect(PotionEffectType.INVISIBILITY);
        Tag tag = tags.get(p.getUniqueId());
        if (!show) {
            remove(p);
            return;
        }
        boolean intact = tag != null && tag.badge.equals(badge) && riding(tag.icon, p) && riding(tag.plain, p);
        if (intact) {
            boolean sneaking = p.isSneaking();
            // Sneaking, like the game's nametag: hidden behind walls.
            if (tag.icon.isSeeThrough() == sneaking) {
                tag.icon.setSeeThrough(!sneaking);
                tag.plain.setSeeThrough(!sneaking);
            }
            return;
        }
        remove(p);
        if (!claimNametag(p)) return;
        String glyph = Glyphs.of(badge);
        Component name = Component.text(p.getName(), NamedTextColor.WHITE);
        // Siblings under an empty parent: only the icon uses the badge font (a child would inherit it and turn the name into boxes).
        TextDisplay icon = spawn(p, Component.text().append(Component.text(glyph, NamedTextColor.WHITE).font(Glyphs.FONT)).append(Component.text(" ")).append(name).build());
        TextDisplay plain = spawn(p, name);
        tags.put(p.getUniqueId(), new Tag(badge, icon, plain));
    }

    private static boolean riding(Entity e, Player p) {
        return e.isValid() && p.equals(e.getVehicle());
    }

    private TextDisplay spawn(Player p, Component text) {
        TextDisplay d = p.getWorld().spawn(p.getLocation(), TextDisplay.class);
        d.setPersistent(false);
        d.text(text);
        d.setBillboard(Display.Billboard.CENTER);
        d.setShadowed(false);
        d.setSeeThrough(true);
        d.setDefaultBackground(true);
        d.setTransformation(new Transformation(new Vector3f(0, LIFT, 0), new AxisAngle4f(), new Vector3f(1, 1, 1), new AxisAngle4f()));
        // Hidden from everyone until views() decides who sees which version (same tick, before it reaches any client).
        for (Player o : Bukkit.getOnlinePlayers()) o.hideEntity(plugin, d);
        p.addPassenger(d);
        return d;
    }

    /** Shows each viewer the right version of every tag: icon if they loaded the pack, plain name if not, none of their own. */
    void views(java.util.function.Predicate<Player> hasPack) {
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            boolean icons = hasPack.test(viewer);
            for (Map.Entry<UUID, Tag> e : tags.entrySet()) {
                boolean own = e.getKey().equals(viewer.getUniqueId()) && !seeSelf.contains(viewer.getUniqueId());
                set(viewer, e.getValue().icon, !own && icons);
                set(viewer, e.getValue().plain, !own && !icons);
            }
        }
    }

    private void set(Player viewer, Entity e, boolean visible) {
        if (viewer.canSee(e) == visible) return;
        if (visible) viewer.showEntity(plugin, e);
        else viewer.hideEntity(plugin, e);
    }

    /** Before a teleport: get off the player (a player carrying passengers can fail to teleport); sync puts it back. */
    void dismount(Player p) {
        Tag tag = tags.get(p.getUniqueId());
        if (tag == null) return;
        p.removePassenger(tag.icon);
        p.removePassenger(tag.plain);
    }

    void remove(Player p) {
        if (tab != null && tabHidden.remove(p.getUniqueId())) tab.set(p, false);
        Tag tag = tags.remove(p.getUniqueId());
        if (tag != null) {
            tag.icon.remove();
            tag.plain.remove();
        }
        Team t = Bukkit.getScoreboardManager().getMainScoreboard().getTeam(TEAM);
        if (t != null && t.hasEntry(p.getName())) t.removeEntry(p.getName());
    }

    /** Everything off: tags removed and the team gone, so no nametag stays hidden after the plugin stops. */
    void clear() {
        if (tab != null) {
            for (UUID id : tabHidden) {
                Player p = Bukkit.getPlayer(id);
                if (p != null) tab.set(p, false);
            }
            tabHidden.clear();
        }
        for (Tag tag : tags.values()) {
            tag.icon.remove();
            tag.plain.remove();
        }
        tags.clear();
        Team t = Bukkit.getScoreboardManager().getMainScoreboard().getTeam(TEAM);
        if (t != null) t.unregister();
    }

    int count() {
        return tags.size();
    }
}
