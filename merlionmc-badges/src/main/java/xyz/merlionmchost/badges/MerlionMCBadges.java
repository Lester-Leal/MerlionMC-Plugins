package xyz.merlionmchost.badges;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.HoverEvent;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.command.RemoteConsoleCommandSender;
import org.bukkit.entity.Display;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerResourcePackStatusEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.util.Vector;

/**
 * MerlionMC badge tags: each verified player's MerlionMC badge as a small icon beside their name. Who has which badge
 * comes from badges.yml (written by MerlionMC); a check every quarter second keeps every tag and view in step, which
 * also covers deaths, respawns, world changes, game modes and logins without an event for each.
 */
public final class MerlionMCBadges extends JavaPlugin implements Listener {
    private BadgeFile badges;
    private Trust trust;
    private PackSender packs;
    private Nametags tags;
    private int tick;

    @Override
    public void onEnable() {
        if (!new File(getDataFolder(), "badges.yml").exists()) saveResource("badges.yml", false);
        badges = new BadgeFile(new File(getDataFolder(), "badges.yml"));
        badges.refresh();
        trust = new Trust(getLogger());
        packs = new PackSender(getLogger());
        tags = new Nametags(this);
        // A crash or kill may have left our team behind (it's saved with the world): start clean.
        tags.clear();
        Bukkit.getPluginManager().registerEvents(this, this);
        for (Player p : Bukkit.getOnlinePlayers()) packs.offer(p, badges.packUrl(), badges.packHash(), badges.packRequired());
        Bukkit.getScheduler().runTaskTimer(this, this::syncAll, 20L, 5L);
        getLogger().info("MerlionMCBadges " + getDescription().getVersion() + " enabled: " + badges.size() + " players with a badge"
                + (badges.packHash() == null ? " (no icon pack set, so names show plain)" : ""));
    }

    @Override
    public void onDisable() {
        if (tags != null) tags.clear();
    }

    private void syncAll() {
        if (++tick % 20 == 0 && badges.refresh()) getLogger().info("badges.yml changed: " + badges.size() + " players with a badge");
        for (Player p : Bukkit.getOnlinePlayers()) tags.sync(p, badgeOf(p));
        tags.views(packs::hasLoaded);
    }

    /** The badge to show for this player, or null: none listed, or they aren't verified yet. */
    String badgeOf(Player p) {
        return switch (trust.verify(p)) {
            case BY_UUID -> badges.byUuid(p.getUniqueId());
            case BY_NAME -> badges.byName(p.getName());
            case NO -> { Session s = session(p); yield s == null ? null : s.badge; }
        };
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        packs.offer(e.getPlayer(), badges.packUrl(), badges.packHash(), badges.packRequired());
    }

    @EventHandler
    public void onPack(PlayerResourcePackStatusEvent e) {
        packs.status(e);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onTeleport(PlayerTeleportEvent e) {
        tags.dismount(e.getPlayer());
    }

    private static final TextColor STAFF_GREEN = TextColor.color(0x22c08a);

    /**
     * MerlionMC staff only: the STAFF pill before their chat messages (a green [Staff] for players without the icon pack),
     * with a hover saying who they are. Wraps the chat format already set, so a server's own chat plugin keeps its layout.
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onChat(AsyncChatEvent e) {
        if (!isStaff(e.getPlayer())) return;
        ChatRenderer inner = e.renderer();
        e.renderer((source, name, message, viewer) ->
                // Siblings under an empty parent: only the pill uses the badge font.
                Component.text().append(staffTag(viewer)).append(Component.space()).append(inner.render(source, name, message, viewer)).build());
    }

    /** Holds the Staff badge (and didn't hide their badge), and is verified like any badge holder. */
    private boolean isStaff(Player p) {
        return switch (trust.verify(p)) {
            case BY_UUID -> badges.staffByUuid(p.getUniqueId());
            case BY_NAME -> badges.staffByName(p.getName());
            case NO -> { Session s = session(p); yield s != null && s.staff; }
        };
    }

    private Component staffTag(Audience viewer) {
        Component hover = Component.text("MerlionMC Staff", STAFF_GREEN).append(Component.newline()).append(Component.text("Official MerlionMC team member", NamedTextColor.GRAY));
        boolean pill = viewer instanceof Player v && packs.hasLoaded(v);
        Component tag = pill ? Component.text(Glyphs.STAFF_PILL, NamedTextColor.WHITE).font(Glyphs.FONT) : Component.text("[Staff]", STAFF_GREEN);
        return tag.hoverEvent(HoverEvent.showText(hover));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        tags.remove(e.getPlayer());
        tags.seeSelf.remove(e.getPlayer().getUniqueId());
        packs.forget(e.getPlayer());
        sessions.remove(e.getPlayer().getUniqueId());
        sessionPending.remove(e.getPlayer().getUniqueId());
    }

    /**
     * A link code a verified player typed, waiting for MerlionMC to collect it (/mmbadges claim over RCON). `conflict`:
     * a second, different player typed the same code (someone copied it, e.g. from a stream), so it links nobody.
     */
    private record Claim(UUID uuid, String name, String mode, long at, boolean conflict, int entity) {}

    /**
     * A badge shown for one session only (offline mode without MerlionMCAuth, where names can't be trusted): granted by
     * MerlionMC after the player proved who they are with a dashboard code, tied to that login (entity ids change every
     * join), never saved, and gone when they leave. Someone joining later under the same name gets nothing.
     */
    private record Session(String badge, boolean staff, int entity) {}
    private final Map<UUID, Session> sessions = new ConcurrentHashMap<>();
    /** Session codes MerlionMC collected and may now grant: player -> the login (entity id) that typed the code. */
    private final Map<UUID, Integer> sessionPending = new ConcurrentHashMap<>();

    private Session session(Player p) {
        Session s = sessions.get(p.getUniqueId());
        return s != null && s.entity == p.getEntityId() ? s : null;
    }
    private static final long CLAIM_MS = 10 * 60_000L;
    private final Map<String, Claim> claims = new ConcurrentHashMap<>();

    /**
     * /merlionmc link CODE: the code from the MerlionMC dashboard. Only from a verified player: online mode or Bedrock
     * (linked by UUID everywhere), or logged in with MerlionMCAuth on an offline server (linked by name, on this server only).
     */
    private boolean link(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) return msg(sender, "Players only.");
        if (args.length < 2 || !args[1].matches("[A-Za-z0-9]{6}")) return msg(sender, "Usage: /merlionmc link <code>. Get the code on merlionmchost.xyz: Dashboard > Badges > Link Minecraft account.");
        String mode = switch (trust.verify(p)) {
            case BY_UUID -> trust.isBedrock(p) ? "bedrock" : "online";
            case BY_NAME -> "auth";
            case NO -> trust.sessionOnly() ? "session" : null;
        };
        if (mode == null) return msg(sender, Bukkit.getOnlineMode() ? "Couldn't verify your account." : "Log in first (/login), then link. Servers without MerlionMCAuth can't link Java accounts.");
        long now = System.currentTimeMillis();
        String code = args[1].toUpperCase(java.util.Locale.ROOT);
        // One pending code per player (their newest), and none older than 10 minutes.
        claims.entrySet().removeIf(e -> now - e.getValue().at > CLAIM_MS || (e.getValue().uuid.equals(p.getUniqueId()) && !e.getKey().equals(code)));
        Claim before = claims.get(code);
        boolean conflict = before != null && (before.conflict || !before.uuid.equals(p.getUniqueId()));
        claims.put(code, new Claim(p.getUniqueId(), p.getName(), mode, now, conflict, p.getEntityId()));
        return msg(sender, mode.equals("session")
                ? "Got it. Now click \"I typed it\" on the MerlionMC dashboard. This server can't verify names, so your badge shows here until you leave."
                : "Got it. Now click \"I typed it\" on the MerlionMC dashboard to finish linking.");
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String sub = args.length == 0 ? "" : args[0].toLowerCase(java.util.Locale.ROOT);
        if (command.getName().equals("merlionmc")) {
            return sub.equals("link") ? link(sender, args) : msg(sender, "/merlionmc link <code>: link this Minecraft account to MerlionMC, to show your badge.");
        }
        switch (sub) {
            case "claim" -> {
                // MerlionMC asking over RCON whether a code was typed here: "ok <uuid> <name> <mode>", "conflict" or "none".
                // Used once. Console and RCON only: a command block or another plugin must not collect someone's code.
                if (!(sender instanceof ConsoleCommandSender) && !(sender instanceof RemoteConsoleCommandSender)) return msg(sender, "This is for MerlionMC itself.");
                Claim c = args.length < 2 ? null : claims.remove(args[1].toUpperCase(java.util.Locale.ROOT));
                boolean fresh = c != null && System.currentTimeMillis() - c.at <= CLAIM_MS;
                if (fresh && !c.conflict && c.mode.equals("session")) sessionPending.put(c.uuid, c.entity);
                sender.sendMessage(!fresh ? "none" : c.conflict ? "conflict" : "ok " + c.uuid + " " + c.name + " " + c.mode);
                return true;
            }
            case "session" -> {
                // MerlionMC granting a one-session badge after a "session" claim: /mmbadges session <uuid> <badge> <staff 0|1>.
                // Answers "ok", or "gone" when that login left (a rejoin under the name is a different login).
                if (!(sender instanceof ConsoleCommandSender) && !(sender instanceof RemoteConsoleCommandSender)) return msg(sender, "This is for MerlionMC itself.");
                if (args.length < 4 || Glyphs.of(args[2]) == null) { sender.sendMessage("bad"); return true; }
                UUID id;
                try { id = UUID.fromString(args[1]); } catch (IllegalArgumentException e) { sender.sendMessage("bad"); return true; }
                Integer entity = sessionPending.remove(id);
                Player p = Bukkit.getPlayer(id);
                if (entity == null || p == null || p.getEntityId() != entity) { sender.sendMessage("gone"); return true; }
                sessions.put(id, new Session(args[2], args[3].equals("1"), entity));
                msg(p, "Your MerlionMC badge shows on this server until you leave.");
                sender.sendMessage("ok");
                return true;
            }
            case "self" -> {
                if (!(sender instanceof Player p)) return msg(sender, "Players only.");
                boolean on = tags.seeSelf.add(p.getUniqueId()) || !tags.seeSelf.remove(p.getUniqueId());
                String badge = badgeOf(p);
                return msg(sender, (on ? "You now see your own tag (press F5)." : "Your own tag is hidden again.")
                        + (badge == null ? " You have no badge to show right now." : "")
                        + (packs.hasLoaded(p) ? "" : " You haven't loaded the icon pack, so you'll see your name without the icon."));
            }
            case "gallery" -> {
                if (!sender.hasPermission("merlionmcbadges.admin")) return msg(sender, "Only operators can do that.");
                if (!(sender instanceof Player p)) return msg(sender, "Players only.");
                gallery(p);
                return msg(sender, "Every badge icon is in front of you for 60 seconds.");
            }
            case "reload" -> {
                if (!sender.hasPermission("merlionmcbadges.admin")) return msg(sender, "Only operators can do that.");
                badges.refresh();
                return msg(sender, "Reloaded: " + badges.size() + " players with a badge, " + tags.count() + " tags showing.");
            }
            default -> {
                return msg(sender, "/mmbadges self: see your own badge tag (F5). Operators: /mmbadges gallery, /mmbadges reload.");
            }
        }
    }

    private static boolean msg(CommandSender to, String text) {
        to.sendMessage(Component.text(text, NamedTextColor.AQUA));
        return true;
    }

    /** A row of every badge icon with its id, in front of the player, for reviewing the art. Removed after 60 s. */
    private void gallery(Player p) {
        Location eye = p.getEyeLocation();
        Vector forward = eye.getDirection().setY(0).normalize();
        Vector right = new Vector(-forward.getZ(), 0, forward.getX());
        List<TextDisplay> shown = new ArrayList<>();
        int n = Glyphs.ORDER.size();
        for (int i = 0; i < n; i++) {
            String id = Glyphs.ORDER.get(i);
            Location at = eye.clone().add(forward.clone().multiply(4)).add(right.clone().multiply((i - (n - 1) / 2.0) * 0.9)).add(0, (i % 2) * 0.5, 0);
            TextDisplay d = p.getWorld().spawn(at, TextDisplay.class);
            d.setPersistent(false);
            d.setBillboard(Display.Billboard.CENTER);
            d.text(Component.text().append(Component.text(Glyphs.of(id), NamedTextColor.WHITE).font(Glyphs.FONT)).append(Component.newline()).append(Component.text(id, NamedTextColor.GRAY)).build());
            shown.add(d);
        }
        Bukkit.getScheduler().runTaskLater(this, () -> shown.forEach(org.bukkit.entity.Entity::remove), 20L * 60);
    }
}
