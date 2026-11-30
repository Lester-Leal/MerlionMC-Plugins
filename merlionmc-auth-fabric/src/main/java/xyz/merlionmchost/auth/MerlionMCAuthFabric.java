package xyz.merlionmchost.auth;

import com.mojang.authlib.GameProfile;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.FakePlayer;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ChatFormatting;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import xyz.merlionmchost.auth.mixin.CommonListenerAccess;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * MerlionMCAuth for Fabric. Same rules as the Paper plugin (MerlionMCAuth.java there): everyone who hasn't logged in
 * this session is held (FabricHolding) and locked down (mixins in xyz.merlionmchost.auth.mixin and the Fabric API
 * callbacks below). Fails closed: if the account database can't be opened, nobody can join.
 *
 * One difference: Fabric servers on MerlionMC see every player coming from the gateway's private address (only Paper
 * reads the PROXY header with the real one). Where the address is private, each connection counts as its own
 * "address" (clientKey), so one player's wrong passwords can't block everyone; the per-account delay still slows
 * password guessing to a crawl.
 */
public final class MerlionMCAuthFabric implements ModInitializer {
    static final int LOGIN_SECONDS = 60;
    static final Logger LOG = LoggerFactory.getLogger("MerlionMCAuth");
    static MerlionMCAuthFabric instance;

    private final Set<UUID> loggedIn = ConcurrentHashMap.newKeySet();
    // Names (lower case) of players online and logged in, readable from the pre-login check.
    private final Set<String> loggedInNames = ConcurrentHashMap.newKeySet();
    // Names (lower case) waiting at the login prompt, and the connection each is waiting from.
    private final Map<String, String> waitingFrom = new ConcurrentHashMap<>();
    // Waiting names someone else tried to join as from another connection: only then is sitting on the name until the
    // timeout treated as squatting. A real player who is just slow to type is never blocked from coming back.
    private final Set<String> contested = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> deadline = new ConcurrentHashMap<>();
    private final Map<UUID, Vec3> heldAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> firstPlayed = new ConcurrentHashMap<>();
    final LoginGuard guard = new LoginGuard();
    AccountStore store;
    MinecraftServer server;
    private FabricAuthCommands commands;
    // Bedrock players verified by Floodgate; "never" when Floodgate isn't installed.
    private Predicate<UUID> isBedrock = id -> false;
    private int ticks;

    @Override
    public void onInitialize() {
        instance = this;
        // First, so nothing typed after this point can leak a password into the logs.
        SensitiveLogFilter.install();
        LOG.debug("held-state attachment: {}", FabricHolding.HELD.identifier()); // registers it while the mod loads
        if (FabricLoader.getInstance().isModLoaded("floodgate")) {
            try {
                FloodgateBedrock floodgate = new FloodgateBedrock();
                isBedrock = floodgate::isBedrock;
                LOG.info("Floodgate found: Bedrock players (verified by Xbox) skip login");
            } catch (Throwable e) {
                // Floodgate present but its API changed: everyone logs in, which is safe.
                LOG.warn("Floodgate is installed but couldn't be used; Bedrock players will log in like everyone else", e);
            }
        }
        commands = new FabricAuthCommands(this);
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, environment) -> {
            commands.register(dispatcher);
            FabricAdminCommand.register(dispatcher, this);
        });
        ServerLifecycleEvents.SERVER_STARTING.register(this::open);
        ServerLifecycleEvents.SERVER_STOPPING.register(s -> close());
        ServerPlayConnectionEvents.JOIN.register((handler, sender, s) -> onJoined(handler.player));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, s) -> onQuit(handler.player));
        ServerTickEvents.END_SERVER_TICK.register(this::tick);
        // The rest of the lockdown is at the packet level (GameListenerMixin): what a client can make its player do.
        PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, blockEntity) -> !(player instanceof ServerPlayer p && locked(p)));
        ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) -> !(entity instanceof ServerPlayer p && locked(p)));
    }

    private void open(MinecraftServer s) {
        server = s;
        try {
            Class.forName("org.sqlite.JDBC"); // bundled (jar-in-jar): register the driver with DriverManager
            Path dir = FabricLoader.getInstance().getConfigDir().resolve("merlionmcauth");
            Files.createDirectories(dir);
            store = new AccountStore(dir.resolve("accounts.db"));
        } catch (Throwable e) {
            LOG.error("Could not open the account database. Players will be refused until this is fixed.", e);
            store = null;
        }
        if (s.usesAuthentication()) {
            LOG.info("This server is in online mode: Mojang already verifies every player, so nobody has to log in. "
                    + "MerlionMCAuth only matters with online mode off.");
        }
        LOG.info("MerlionMCAuth {} enabled", FabricLoader.getInstance().getModContainer("merlionmcauth").map(m -> m.getMetadata().getVersion().getFriendlyString()).orElse("?"));
    }

    private void close() {
        if (server != null) for (ServerPlayer p : server.getPlayerList().getPlayers()) release(p);
        commands.shutdown();
        loggedIn.clear();
        loggedInNames.clear();
        waitingFrom.clear();
        contested.clear();
        SensitiveLogFilter.WAITING.clear();
        if (store != null) {
            try {
                store.close();
            } catch (Exception e) {
                LOG.warn("Closing the account database", e);
            }
        }
    }

    /** Whether this player is still at the login prompt (everything they do is refused). */
    public static boolean locked(ServerPlayer p) {
        MerlionMCAuthFabric m = instance;
        return m != null && !m.loggedIn.contains(p.getUUID());
    }

    boolean isLoggedIn(ServerPlayer p) {
        return loggedIn.contains(p.getUUID());
    }

    /** On the main thread, when /login or /register succeeds (and for players who don't need to log in). */
    void markLoggedIn(ServerPlayer p) {
        loggedIn.add(p.getUUID());
        loggedInNames.add(AccountStore.key(name(p)));
        release(p);
    }

    private void hold(ServerPlayer p) {
        String key = AccountStore.key(name(p));
        waitingFrom.put(key, ipOf(p));
        SensitiveLogFilter.WAITING.add(key);
        FabricHolding.hold(p);
        heldAt.put(p.getUUID(), p.position());
        deadline.put(p.getUUID(), System.currentTimeMillis() + LOGIN_SECONDS * 1000L);
    }

    /** Undoes hold(): after login, on quit (before the player is saved) and when the server stops. */
    private void release(ServerPlayer p) {
        deadline.remove(p.getUUID());
        heldAt.remove(p.getUUID());
        String key = AccountStore.key(name(p));
        waitingFrom.remove(key);
        contested.remove(key);
        SensitiveLogFilter.WAITING.remove(key);
        FabricHolding.release(p);
    }

    /**
     * Before a player joins (just before Minecraft would kick an existing player with the same name): refuse blocked
     * connections, the wrong capitalisation of a registered name, a second connection for a name that's already
     * playing, and a second connection for a name that's waiting at the login prompt from somewhere else. The last two
     * matter because in offline mode a new connection with the same name kicks the old one. Null: let them in.
     */
    public static Component preLogin(GameProfile profile, Connection connection) {
        MerlionMCAuthFabric m = instance;
        if (m == null || m.server == null) return null;
        if (m.store == null) return unavailable();
        if (m.server.usesAuthentication() || m.bedrock(profile.id())) return null; // verified by Mojang or Xbox
        String name = profile.name();
        String key = AccountStore.key(name);
        String ip = clientKey(connection);
        long now = System.currentTimeMillis();
        long blockedMs = m.guard.ipBlockedFor(ip, now);
        if (blockedMs > 0) return red("Too many wrong passwords from your connection. Try again in " + minutes(blockedMs) + ".");
        if (m.guard.squatBlockedFor(key, ip, now) > 0) return red("You can't join as " + name + " from this connection right now. Try again later.");
        if (m.loggedInNames.contains(key)) return red(name + " is already playing on this server. If that's you, wait a moment and join again.");
        String waiting = m.waitingFrom.get(key);
        if (waiting != null && !LoginGuard.ipKey(waiting).equals(LoginGuard.ipKey(ip))) {
            m.contested.add(key);
            return red(name + " is logging in right now. If that's you, try again in a minute.");
        }
        try {
            Optional<AccountStore.Account> account = m.store.find(name);
            String problem = LoginGuard.nameCaseProblem(account.map(AccountStore.Account::displayName).orElse(null), name);
            return problem == null ? null : red(problem);
        } catch (Exception e) {
            LOG.error("Checking {} before join", name, e);
            return unavailable();
        }
    }

    private void onJoined(ServerPlayer p) {
        loggedIn.remove(p.getUUID());
        if (store == null) {
            p.connection.disconnect(unavailable());
            return;
        }
        // Fake players (Carpet's /player bots, other mods' NPCs) have no connection and no person behind them.
        if (p instanceof FakePlayer || p.getClass() != ServerPlayer.class) {
            markLoggedIn(p);
            return;
        }
        if (server.usesAuthentication()) {
            markLoggedIn(p); // Mojang verified this player already
            return;
        }
        if (bedrock(p.getUUID())) {
            markLoggedIn(p);
            LOG.info("{} joined from Bedrock (verified by Xbox): no login needed", name(p));
            p.sendSystemMessage(Component.literal("Signed in with your Xbox account. Have fun!").withStyle(ChatFormatting.GREEN));
            return;
        }
        long first = readFirstPlayed(p);
        firstPlayed.put(p.getUUID(), first);
        hold(p);
        commands.prompt(p, first > 0, first);
    }

    private void onQuit(ServerPlayer p) {
        release(p);
        firstPlayed.remove(p.getUUID());
        if (loggedIn.remove(p.getUUID())) loggedInNames.remove(AccountStore.key(name(p)));
    }

    /** Twice a second: kick who ran out of time, and put back anyone who drifted away from where they're held. */
    private void tick(MinecraftServer s) {
        if (++ticks % 10 != 0) return;
        long now = System.currentTimeMillis();
        for (ServerPlayer p : s.getPlayerList().getPlayers()) {
            if (isLoggedIn(p)) continue;
            Long until = deadline.get(p.getUUID());
            if (until != null && now > until) {
                deadline.remove(p.getUUID());
                String key = AccountStore.key(name(p));
                if (contested.contains(key)) guard.timedOut(key, ipOf(p), now);
                p.connection.disconnect(red("You didn't log in within " + LOGIN_SECONDS + " seconds. Rejoin and type /login <password>."));
                continue;
            }
            Vec3 at = heldAt.get(p.getUUID());
            if (at != null && p.position().distanceToSqr(at) > 0.25) p.connection.teleport(at.x, at.y, at.z, p.getYRot(), p.getXRot());
        }
    }

    /** When the player's data was first saved here (0: never, a new player). Read before they're held. */
    long firstPlayedAtJoin(ServerPlayer p) {
        return firstPlayed.getOrDefault(p.getUUID(), 0L);
    }

    private long readFirstPlayed(ServerPlayer p) {
        try {
            Path file = server.getWorldPath(LevelResource.PLAYER_DATA_DIR).resolve(p.getUUID() + ".dat");
            if (!Files.exists(file)) return 0;
            return Files.readAttributes(file, BasicFileAttributes.class).creationTime().toMillis();
        } catch (Exception e) {
            return 0;
        }
    }

    private boolean bedrock(UUID id) {
        try {
            return isBedrock.test(id);
        } catch (RuntimeException e) {
            LOG.warn("Floodgate check failed for {}; they log in like a Java player", id, e);
            return false;
        }
    }

    static String name(ServerPlayer p) {
        return p.getGameProfile().name();
    }

    /** The address limits count by: the real one, or this connection when it's the gateway's private address. */
    static String clientKey(Connection connection) {
        SocketAddress a = connection.getRemoteAddress();
        if (a instanceof InetSocketAddress in && in.getAddress() != null) {
            var addr = in.getAddress();
            if (!addr.isSiteLocalAddress() && !addr.isLoopbackAddress() && !addr.isLinkLocalAddress()) return addr.getHostAddress();
        }
        return "conn-" + Integer.toHexString(System.identityHashCode(connection));
    }

    static String ipOf(ServerPlayer p) {
        return clientKey(((CommonListenerAccess) p.connection).merlionmcauth$connection());
    }

    static Component red(String text) {
        return Component.literal(text).withStyle(ChatFormatting.RED);
    }

    private static String minutes(long ms) {
        long m = Math.max(1, (ms + 59_999) / 60_000);
        return m + (m == 1 ? " minute" : " minutes");
    }

    static Component unavailable() {
        return red("The login system is unavailable right now. Please tell the server owner.");
    }
}
