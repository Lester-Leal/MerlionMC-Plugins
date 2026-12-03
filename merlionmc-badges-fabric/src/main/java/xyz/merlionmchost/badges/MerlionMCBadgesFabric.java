package xyz.merlionmchost.badges;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.arguments.StringArgumentType;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.protocol.common.ClientboundResourcePackPushPacket;
import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.rcon.RconConsoleSource;
import net.minecraft.world.scores.PlayerTeam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import xyz.merlionmchost.badges.mixin.SourceStackAccess;

/**
 * MerlionMC badge tags on Fabric: each verified player's badge as a small icon before their name (nametag and tab list),
 * and a STAFF pill before MerlionMC staff members' chat messages. Who has which badge comes from badges.yml (written by
 * MerlionMC). The icon is a team prefix sent only to players who loaded the icon pack, so nobody sees an empty box; the
 * server's own scoreboard is never touched. Players already in a server team keep it (their icon is left off).
 */
public final class MerlionMCBadgesFabric implements ModInitializer {
    static final Logger LOG = LoggerFactory.getLogger("MerlionMCBadges");
    /** Our pack's id, the same as the Paper plugin's, so clients cache it once. */
    static final UUID PACK_ID = UUID.nameUUIDFromBytes("merlionmc:badges".getBytes(StandardCharsets.UTF_8));
    // Shown under "This server recommends (or requires) a custom resource pack" in the player's game.
    private static final String ASK = "Show MerlionMC badges beside player names? It's a tiny one-time download (a few KB).";
    private static final String REQUIRED = "This server shows MerlionMC badges beside player names. The pack is tiny (a few KB) and downloads once.";
    private static final int STAFF_GREEN = 0x22c08a;
    private static final long CLAIM_MS = 10 * 60_000L;

    static MerlionMCBadgesFabric instance;
    private MinecraftServer server;
    private BadgeFile badges;
    private final Set<UUID> packLoaded = ConcurrentHashMap.newKeySet();
    /** What each viewer was sent: holder -> badge. */
    private final Map<UUID, Map<UUID, String>> sent = new HashMap<>();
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
    private final Map<String, Claim> claims = new ConcurrentHashMap<>();
    private Method authLocked; // MerlionMCAuthFabric.locked(ServerPlayer): true until the player logs in
    private Object floodgate;
    private Method isFloodgatePlayer;
    private int tick;

    @Override
    public void onInitialize() {
        instance = this;
        badges = new BadgeFile(FabricLoader.getInstance().getConfigDir().resolve("merlionmcbadges").resolve("badges.yml"));
        badges.refresh();
        if (FabricLoader.getInstance().isModLoaded("merlionmcauth")) {
            try {
                authLocked = Class.forName("xyz.merlionmchost.auth.MerlionMCAuthFabric").getMethod("locked", ServerPlayer.class);
            } catch (ReflectiveOperationException e) {
                LOG.warn("MerlionMCAuth is installed but too old to tell who has logged in; offline-mode badges stay hidden");
            }
        }
        if (FabricLoader.getInstance().isModLoaded("floodgate")) {
            try {
                Class<?> c = Class.forName("org.geysermc.floodgate.api.FloodgateApi");
                floodgate = c.getMethod("getInstance").invoke(null);
                isFloodgatePlayer = c.getMethod("isFloodgatePlayer", UUID.class);
            } catch (ReflectiveOperationException | LinkageError e) {
                LOG.warn("Floodgate is installed but its API couldn't be used; Bedrock players are treated like Java players");
            }
        }
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> {
            dispatcher.register(literal("merlionmc")
                    .then(literal("link").then(argument("code", StringArgumentType.word()).executes(c -> link(c.getSource(), StringArgumentType.getString(c, "code"))))));
            dispatcher.register(literal("mmbadges")
                    .then(literal("claim").then(argument("code", StringArgumentType.word()).executes(c -> claim(c.getSource(), StringArgumentType.getString(c, "code")))))
                    .then(literal("session").then(argument("uuid", StringArgumentType.word()).then(argument("badge", StringArgumentType.word()).then(argument("staff", StringArgumentType.word())
                            .executes(c -> grantSession(c.getSource(), StringArgumentType.getString(c, "uuid"), StringArgumentType.getString(c, "badge"), StringArgumentType.getString(c, "staff")))))))
                    .then(literal("reload").requires(MerlionMCBadgesFabric::consoleOrRcon).executes(c -> {
                        badges.refresh();
                        c.getSource().sendSuccess(() -> Component.literal("Reloaded: " + badges.size() + " players with a badge."), false);
                        return 1;
                    })));
        });
        ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> {
            server = s;
            offerPack(handler.player);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, s) -> {
            packLoaded.remove(handler.player.getUUID());
            sent.remove(handler.player.getUUID());
            sessions.remove(handler.player.getUUID());
            sessionPending.remove(handler.player.getUUID());
        });
        ServerTickEvents.END_SERVER_TICK.register(s -> {
            server = s;
            if (++tick % 100 == 0 && badges.refresh()) LOG.info("badges.yml changed: {} players with a badge", badges.size());
            if (tick % 20 == 0) syncTeams(s);
        });
        LOG.info("MerlionMCBadges enabled: {} players with a badge", badges.size());
    }

    static String name(ServerPlayer p) {
        return p.getGameProfile().name();
    }

    // ---- Trust: whose badge can be shown (same rules as the Paper plugin) ----

    private boolean isBedrock(ServerPlayer p) {
        if (isFloodgatePlayer == null) return false;
        try {
            return (boolean) isFloodgatePlayer.invoke(floodgate, p.getUUID());
        } catch (ReflectiveOperationException e) {
            return false;
        }
    }

    /** "online", "bedrock" (listed by UUID), "auth" (by name, after MerlionMCAuth login), or null when unverified. */
    private String mode(ServerPlayer p) {
        if (server != null && server.usesAuthentication()) return "online";
        if (isBedrock(p)) return "bedrock";
        if (authLocked == null) return null;
        try {
            return (boolean) authLocked.invoke(null, p) ? null : "auth";
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /** Offline mode with no MerlionMCAuth: no name can be trusted, so badges only show for one proven session. */
    private boolean sessionOnly() {
        return server != null && !server.usesAuthentication() && authLocked == null;
    }

    private Session session(ServerPlayer p) {
        Session s = sessions.get(p.getUUID());
        return s != null && s.entity == p.getId() ? s : null;
    }

    private String badgeOf(ServerPlayer p) {
        String m = mode(p);
        if (m == null) {
            Session s = session(p);
            return s == null ? null : s.badge;
        }
        return m.equals("auth") ? badges.byName(name(p)) : badges.byUuid(p.getUUID());
    }

    private boolean isStaff(ServerPlayer p) {
        String m = mode(p);
        if (m == null) {
            Session s = session(p);
            return s != null && s.staff;
        }
        return m.equals("auth") ? badges.staffByName(name(p)) : badges.staffByUuid(p.getUUID());
    }

    // ---- The icon pack ----

    private void offerPack(ServerPlayer p) {
        String sha1 = badges.packSha1();
        if (badges.packUrl().isEmpty() || sha1 == null) return;
        boolean required = badges.packRequired();
        p.connection.send(new ClientboundResourcePackPushPacket(PACK_ID, badges.packUrl(), sha1, required, Optional.of(Component.literal(required ? REQUIRED : ASK))));
    }

    /** From PackStatusMixin: remembers who loaded our pack. */
    public static void onPack(ServerPlayer p, ServerboundResourcePackPacket packet) {
        MerlionMCBadgesFabric m = instance;
        if (m == null || !PACK_ID.equals(packet.id())) return;
        switch (packet.action()) {
            case SUCCESSFULLY_LOADED -> m.packLoaded.add(p.getUUID());
            case DECLINED, FAILED_DOWNLOAD, INVALID_URL, FAILED_RELOAD, DISCARDED -> m.packLoaded.remove(p.getUUID());
            default -> {}
        }
    }

    // ---- Nametag and tab list icons: a team prefix per holder, sent only to players with the pack ----

    private static String teamName(UUID holder) {
        return "mmb" + holder.toString().replace("-", "").substring(0, 12);
    }

    private PlayerTeam team(MinecraftServer s, UUID holder, String name, String badge) {
        PlayerTeam t = new PlayerTeam(s.getScoreboard(), teamName(holder)); // never added to the server's scoreboard
        if (badge != null) {
            // Siblings under an empty parent: only the icon uses the badge font.
            t.setPlayerPrefix(Component.empty().append(Component.literal(Glyphs.of(badge)).withStyle(Style.EMPTY.withFont(Glyphs.FONT).withColor(0xFFFFFF))).append(Component.literal(" ")));
            t.getPlayers().add(name);
        }
        return t;
    }

    private void syncTeams(MinecraftServer s) {
        Map<UUID, ServerPlayer> holders = new HashMap<>();
        Map<UUID, String> badgeOf = new HashMap<>();
        for (ServerPlayer p : s.getPlayerList().getPlayers()) {
            String b = badgeOf(p);
            if (b == null || s.getScoreboard().getPlayersTeam(name(p)) != null) continue; // another team owns their nametag
            holders.put(p.getUUID(), p);
            badgeOf.put(p.getUUID(), b);
        }
        for (ServerPlayer viewer : s.getPlayerList().getPlayers()) {
            Map<UUID, String> was = sent.computeIfAbsent(viewer.getUUID(), k -> new HashMap<>());
            Map<UUID, String> want = packLoaded.contains(viewer.getUUID()) ? badgeOf : Map.of();
            for (Map.Entry<UUID, String> e : new ArrayList<>(was.entrySet())) {
                if (e.getValue().equals(want.get(e.getKey()))) continue;
                viewer.connection.send(ClientboundSetPlayerTeamPacket.createRemovePacket(team(s, e.getKey(), null, null)));
                was.remove(e.getKey());
            }
            for (Map.Entry<UUID, String> e : want.entrySet()) {
                if (was.containsKey(e.getKey())) continue;
                viewer.connection.send(ClientboundSetPlayerTeamPacket.createAddOrModifyPacket(team(s, e.getKey(), name(holders.get(e.getKey())), e.getValue()), true));
                was.put(e.getKey(), e.getValue());
            }
        }
    }

    // ---- The STAFF pill in chat ----

    /** From ChatMixin: the sender's name as this receiver sees it, with the STAFF pill (or a green [Staff]) for staff. */
    public static ChatType.Bound chatName(ServerPlayer sender, ServerPlayer receiver, ChatType.Bound bound) {
        MerlionMCBadgesFabric m = instance;
        if (m == null || sender == null || !m.isStaff(sender)) return bound;
        Style hover = Style.EMPTY.withHoverEvent(new HoverEvent.ShowText(Component.literal("MerlionMC Staff").withColor(STAFF_GREEN)
                .append(Component.literal("\nOfficial MerlionMC team member").withColor(0xAAAAAA))));
        MutableComponent tag = m.packLoaded.contains(receiver.getUUID())
                ? Component.literal(Glyphs.STAFF_PILL).withStyle(hover.withFont(Glyphs.FONT).withColor(0xFFFFFF))
                : Component.literal("[Staff]").withStyle(hover.withColor(STAFF_GREEN));
        return new ChatType.Bound(bound.chatType(), Component.empty().append(tag).append(Component.literal(" ")).append(bound.name()), bound.targetName());
    }

    // ---- Linking ----

    /** /merlionmc link CODE: the code from the MerlionMC dashboard, from a verified player. */
    private int link(CommandSourceStack source, String raw) {
        ServerPlayer p = source.getPlayer();
        if (p == null) return reply(source, "Players only.");
        if (!raw.matches("[A-Za-z0-9]{6}")) return reply(source, "Usage: /merlionmc link <code>. Get the code on merlionmchost.xyz: Dashboard > Badges > Link Minecraft account.");
        String mode = mode(p);
        if (mode == null && sessionOnly()) mode = "session";
        if (mode == null) return reply(source, "Log in first (/login), then link. Servers without MerlionMCAuth can't link Java accounts.");
        long now = System.currentTimeMillis();
        String code = raw.toUpperCase(Locale.ROOT);
        // One pending code per player (their newest), none older than 10 minutes. A code typed by two players links nobody.
        claims.entrySet().removeIf(e -> now - e.getValue().at > CLAIM_MS || (e.getValue().uuid.equals(p.getUUID()) && !e.getKey().equals(code)));
        Claim before = claims.get(code);
        boolean conflict = before != null && (before.conflict || !before.uuid.equals(p.getUUID()));
        claims.put(code, new Claim(p.getUUID(), name(p), mode, now, conflict, p.getId()));
        return reply(source, mode.equals("session")
                ? "Got it. Now click \"I typed it\" on the MerlionMC dashboard. This server can't verify names, so your badge shows here until you leave."
                : "Got it. Now click \"I typed it\" on the MerlionMC dashboard to finish linking.");
    }

    /** MerlionMC asking over RCON whether a code was typed here: "ok <uuid> <name> <mode>", "conflict" or "none". Used once. */
    private int claim(CommandSourceStack source, String code) {
        if (!consoleOrRcon(source)) return reply(source, "This is for MerlionMC itself.");
        Claim c = claims.remove(code.toUpperCase(Locale.ROOT));
        boolean fresh = c != null && System.currentTimeMillis() - c.at <= CLAIM_MS;
        if (fresh && !c.conflict && c.mode.equals("session")) sessionPending.put(c.uuid, c.entity);
        String out = !fresh ? "none" : c.conflict ? "conflict" : "ok " + c.uuid + " " + c.name + " " + c.mode;
        source.sendSuccess(() -> Component.literal(out), false);
        return 1;
    }

    /**
     * MerlionMC granting a one-session badge after a "session" claim. Answers "ok", or "gone" when that login left (a
     * rejoin under the name is a different login), or "bad".
     */
    private int grantSession(CommandSourceStack source, String uuid, String badge, String staff) {
        if (!consoleOrRcon(source)) return reply(source, "This is for MerlionMC itself.");
        String out;
        UUID id = null;
        try { id = UUID.fromString(uuid); } catch (IllegalArgumentException e) { /* bad */ }
        if (id == null || Glyphs.of(badge) == null) out = "bad";
        else {
            Integer entity = sessionPending.remove(id);
            ServerPlayer p = server == null ? null : server.getPlayerList().getPlayer(id);
            if (entity == null || p == null || p.getId() != entity) out = "gone";
            else {
                sessions.put(id, new Session(badge, staff.equals("1"), entity));
                p.sendSystemMessage(Component.literal("Your MerlionMC badge shows on this server until you leave.").withColor(0x55FFFF));
                out = "ok";
            }
        }
        String reply = out;
        source.sendSuccess(() -> Component.literal(reply), false);
        return 1;
    }

    /** The server console or RCON (MerlionMC), not a player, command block or other mod. */
    static boolean consoleOrRcon(CommandSourceStack source) {
        CommandSource who = ((SourceStackAccess) source).merlionmcbadges$source();
        return who instanceof MinecraftServer || who instanceof RconConsoleSource;
    }

    private static int reply(CommandSourceStack source, String text) {
        source.sendSuccess(() -> Component.literal(text).withColor(0x55FFFF), false);
        return 1;
    }
}
