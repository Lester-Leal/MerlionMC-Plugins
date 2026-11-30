package xyz.merlionmchost.auth;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * /register, /login and /changepassword, ported from the Paper plugin's AuthCommands with the same rules and words.
 * Password hashing (Argon2id, 19 MiB each) runs on two worker threads with a short queue, so a crowd of bots
 * registering at once can't run the server out of memory: past that, "busy, try again". One request per player at a
 * time. Results come back on the main thread, and only to the exact connection that asked.
 */
final class FabricAuthCommands {
    static final Set<String> NAMES = Set.of("register", "reg", "login", "l", "log", "changepassword");

    private final MerlionMCAuthFabric mod;
    private final Set<UUID> busy = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor hashing = new ThreadPoolExecutor(2, 2, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(32), r -> {
        Thread t = new Thread(r, "MerlionMCAuth-hashing");
        t.setDaemon(true);
        return t;
    });

    FabricAuthCommands(MerlionMCAuthFabric mod) {
        this.mod = mod;
    }

    void shutdown() {
        hashing.shutdownNow();
    }

    void register(CommandDispatcher<CommandSourceStack> d) {
        for (String n : new String[] {"register", "reg"}) d.register(command(n, "Use: /register <password> <same password again>", this::register));
        for (String n : new String[] {"login", "l", "log"}) d.register(command(n, "Use: /login <password>", this::login));
        d.register(command("changepassword", "Use: /changepassword <current password> <new password>", this::changePassword));
    }

    private interface Action {
        void run(ServerPlayer p, String[] args);
    }

    /** One command with everything after its name as words. Never lets an exception escape (it could log the line). */
    private LiteralArgumentBuilder<CommandSourceStack> command(String name, String usage, Action action) {
        return Commands.literal(name)
                .executes(ctx -> run(ctx, name, new String[0], usage, action))
                .then(Commands.argument("args", StringArgumentType.greedyString())
                        .executes(ctx -> run(ctx, name, StringArgumentType.getString(ctx, "args").trim().split("\\s+"), usage, action)));
    }

    private int run(CommandContext<CommandSourceStack> ctx, String name, String[] args, String usage, Action action) {
        ServerPlayer p = ctx.getSource().getPlayer();
        try {
            if (p == null) {
                ctx.getSource().sendFailure(Component.literal("Only players can use this."));
                return 0;
            }
            if (name.equals("changepassword")) {
                if (!mod.isLoggedIn(p)) say(p, "Log in first: /login <password>", ChatFormatting.RED);
                else action.run(p, args);
                return 1;
            }
            if (mod.isLoggedIn(p)) {
                say(p, "You're already logged in.", ChatFormatting.GRAY);
                return 1;
            }
            if (args.length == 0) {
                say(p, usage, ChatFormatting.RED);
                return 1;
            }
            action.run(p, args);
        } catch (Throwable e) {
            MerlionMCAuthFabric.LOG.error("Login command failed for {} ({})", p == null ? "?" : MerlionMCAuthFabric.name(p), name, e);
        }
        return 1;
    }

    /** The welcome line for a held player: log in, register, or ask the owner for a code. Looked up off the main thread. */
    void prompt(ServerPlayer p, boolean playedBefore, long firstPlayed) {
        String name = MerlionMCAuthFabric.name(p);
        AccountStore store = mod.store;
        try {
            hashing.execute(() -> {
                String text;
                try {
                    long now = System.currentTimeMillis();
                    if (store.find(name).isPresent()) text = "Welcome back! Log in with /login <password>";
                    else if (OwnerCodes.needsCode(store.findCode(name).filter(c -> c.expiresAt() > now).isPresent(), playedBefore, firstPlayed, store.installedAt()))
                        text = "This name needs a code from the server owner. Ask them, then type /register <code> <password> <password>";
                    else text = "Welcome! Protect your name: /register <password> <same password again>";
                } catch (Exception e) {
                    MerlionMCAuthFabric.LOG.error("Looking up {}", name, e);
                    return;
                }
                String message = text;
                mod.server.execute(() -> {
                    if (current(p) && !mod.isLoggedIn(p)) say(p, message, ChatFormatting.YELLOW);
                });
            });
        } catch (RejectedExecutionException e) {
            say(p, "Log in with /login <password>, or register with /register <password> <password>", ChatFormatting.YELLOW);
        }
    }

    /**
     * /register <password> <password>, or /register <code> <password> <password> for a name that needs the owner's
     * one-time code (OwnerCodes): after a reset, or a name that played here before the mod was installed.
     */
    private void register(ServerPlayer p, String[] args) {
        if (args.length != 2 && args.length != 3) {
            say(p, "Use: /register <password> <same password again>", ChatFormatting.RED);
            return;
        }
        String name = MerlionMCAuthFabric.name(p);
        String code = args.length == 3 ? args[0] : null;
        String password = args[args.length - 2];
        String problem = PasswordRules.problem(name, password, args[args.length - 1]);
        if (problem != null) {
            say(p, problem, ChatFormatting.RED);
            return;
        }
        String key = AccountStore.key(name);
        long wait = mod.guard.accountWait(key, System.currentTimeMillis());
        if (code != null && wait > 0) {
            say(p, "Too many wrong codes for this name. Wait " + ((wait + 999) / 1000) + " seconds and try again.", ChatFormatting.RED);
            return;
        }
        String ip = MerlionMCAuthFabric.ipOf(p);
        long firstPlayed = firstPlayedNow(p);
        AccountStore store = mod.store;
        async(p, () -> {
            if (store.find(name).isPresent()) return () -> say(p, "This name is already registered. Use /login <password>.", ChatFormatting.RED);
            long now = System.currentTimeMillis();
            Optional<AccountStore.Code> pending = store.findCode(name).filter(c -> c.expiresAt() > now);
            boolean needsCode = OwnerCodes.needsCode(pending.isPresent(), firstPlayed > 0, firstPlayed, store.installedAt());
            boolean created;
            if (needsCode) {
                if (code == null) return () -> say(p, "This name needs a code from the server owner first. Ask them, then type: /register <code> <password> <password>", ChatFormatting.YELLOW);
                if (pending.isEmpty()) return () -> say(p, "There's no valid code for this name (codes last 24 hours). Ask the server owner for a new one.", ChatFormatting.RED);
                String codeHash = OwnerCodes.hash(code);
                if (!java.security.MessageDigest.isEqual(codeHash.getBytes(), pending.get().hash().getBytes())) return wrongPassword(p, ip);
                created = store.createWithCode(name, codeHash, PasswordHasher.hash(password), ip, now);
                if (created) mod.guard.success(key);
            } else {
                if (code != null) return () -> say(p, "No code needed for this name. Use: /register <password> <same password again>", ChatFormatting.RED);
                created = store.create(name, PasswordHasher.hash(password), ip, now);
            }
            if (!created) return () -> say(p, "This name was just registered. Use /login <password>.", ChatFormatting.RED);
            return () -> {
                mod.markLoggedIn(p);
                MerlionMCAuthFabric.LOG.info("{} registered{}", name, needsCode ? " with the owner's code" : "");
                say(p, "Registered and logged in. Use this password every time you join.", ChatFormatting.GREEN);
            };
        });
    }

    private void login(ServerPlayer p, String[] args) {
        if (args.length != 1) {
            say(p, "Use: /login <password>", ChatFormatting.RED);
            return;
        }
        String name = MerlionMCAuthFabric.name(p);
        String key = AccountStore.key(name);
        long wait = mod.guard.accountWait(key, System.currentTimeMillis());
        if (wait > 0) {
            say(p, "Too many wrong passwords for this name. Wait " + ((wait + 999) / 1000) + " seconds and try again.", ChatFormatting.RED);
            return;
        }
        String password = args[0];
        String ip = MerlionMCAuthFabric.ipOf(p);
        AccountStore store = mod.store;
        async(p, () -> {
            Optional<AccountStore.Account> account = store.find(name);
            if (account.isEmpty()) return () -> say(p, "This name isn't registered yet. Use /register <password> <password>.", ChatFormatting.RED);
            if (!PasswordHasher.verify(password, account.get().hash())) return wrongPassword(p, ip);
            mod.guard.success(key);
            store.recordLogin(name, ip, System.currentTimeMillis());
            return () -> {
                mod.markLoggedIn(p);
                MerlionMCAuthFabric.LOG.info("{} logged in", name);
                say(p, "Logged in. Welcome back!", ChatFormatting.GREEN);
            };
        });
    }

    private void changePassword(ServerPlayer p, String[] args) {
        if (args.length != 2) {
            say(p, "Use: /changepassword <current password> <new password>", ChatFormatting.RED);
            return;
        }
        String name = MerlionMCAuthFabric.name(p);
        String current = args[0];
        String next = args[1];
        String problem = PasswordRules.problem(name, next, next);
        if (problem != null) {
            say(p, problem, ChatFormatting.RED);
            return;
        }
        if (next.equals(current)) {
            say(p, "That's your current password.", ChatFormatting.RED);
            return;
        }
        String ip = MerlionMCAuthFabric.ipOf(p);
        AccountStore store = mod.store;
        async(p, () -> {
            Optional<AccountStore.Account> account = store.find(name);
            if (account.isEmpty()) return () -> say(p, "This name isn't registered.", ChatFormatting.RED);
            // A wrong current password counts like a wrong login: someone at an unattended computer can't guess at it.
            if (!PasswordHasher.verify(current, account.get().hash())) return wrongPassword(p, ip);
            store.updateHash(name, PasswordHasher.hash(next));
            return () -> {
                MerlionMCAuthFabric.LOG.info("{} changed their password", name);
                say(p, "Password changed. Use the new one from now on.", ChatFormatting.GREEN);
            };
        });
    }

    /** Counts the miss for this connection and account; when the connection is blocked, the player is kicked. */
    private Runnable wrongPassword(ServerPlayer p, String ip) {
        LoginGuard.Miss miss = mod.guard.failure(ip, AccountStore.key(MerlionMCAuthFabric.name(p)), System.currentTimeMillis());
        return () -> {
            MerlionMCAuthFabric.LOG.info("{} typed a wrong password{}", MerlionMCAuthFabric.name(p), miss.ipBlocked() ? " (connection blocked for 10 minutes)" : "");
            if (miss.ipBlocked()) {
                p.connection.disconnect(MerlionMCAuthFabric.red("Too many wrong passwords. Try again in 10 minutes."));
            } else {
                int left = miss.ipTriesLeft();
                say(p, "Wrong password. " + left + (left == 1 ? " try" : " tries") + " left.", ChatFormatting.RED);
            }
        };
    }

    private interface Work {
        Runnable run() throws Exception;
    }

    /** Runs the slow part on the hashing threads, then its result on the main thread for the same connection only. */
    private void async(ServerPlayer p, Work work) {
        UUID id = p.getUUID();
        if (!busy.add(id)) {
            say(p, "Just a moment...", ChatFormatting.GRAY);
            return;
        }
        try {
            hashing.execute(() -> {
                Runnable result;
                try {
                    result = work.run();
                } catch (Exception e) {
                    MerlionMCAuthFabric.LOG.error("Login system error for {}", MerlionMCAuthFabric.name(p), e);
                    result = () -> say(p, "Something went wrong. Please try again.", ChatFormatting.RED);
                } finally {
                    busy.remove(id);
                }
                Runnable done = result;
                // Only this connection: a NEW connection with the same name (same offline UUID) must not be logged in
                // by the old one's password.
                mod.server.execute(() -> {
                    if (current(p)) done.run();
                });
            });
        } catch (RejectedExecutionException e) {
            busy.remove(id);
            say(p, "The server is busy. Please try again in a few seconds.", ChatFormatting.YELLOW);
        }
    }

    /** Whether this exact player object is still the one online (not a later connection with the same name). */
    private boolean current(ServerPlayer p) {
        return !p.hasDisconnected() && mod.server.getPlayerList().getPlayer(p.getUUID()) == p;
    }

    /** The same "first played" prompt() used: read at join, before anything this session was saved. */
    private long firstPlayedNow(ServerPlayer p) {
        return mod.firstPlayedAtJoin(p);
    }

    static void say(ServerPlayer p, String text, ChatFormatting color) {
        p.sendSystemMessage(Component.literal(text).withStyle(color));
    }
}
