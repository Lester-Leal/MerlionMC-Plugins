package xyz.merlionmchost.auth;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.ChatFormatting;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.rcon.RconConsoleSource;
import xyz.merlionmchost.auth.mixin.SourceStackAccess;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.List;

/**
 * /mmauth for the server console and RCON (how the MerlionMC dashboard calls it), with exactly the Paper plugin's
 * output (AdminCommand there), so the dashboard's Players tab works the same on both:
 *   mmauth list [page] | mmauth json [page] | mmauth reset <player> | mmauth code <player>
 * Never for players, operators included: whoever can reset an account and get its code could take that name over.
 */
final class FabricAdminCommand {
    private FabricAdminCommand() {}

    static boolean consoleOrRcon(CommandSourceStack src) {
        CommandSource s = ((SourceStackAccess) src).merlionmcauth$source();
        return s instanceof MinecraftServer || s instanceof RconConsoleSource;
    }

    static void register(CommandDispatcher<CommandSourceStack> d, MerlionMCAuthFabric mod) {
        d.register(Commands.literal("mmauth")
                .requires(FabricAdminCommand::consoleOrRcon)
                .executes(ctx -> {
                    usage(ctx.getSource());
                    return 1;
                })
                .then(Commands.argument("args", StringArgumentType.greedyString())
                        .executes(ctx -> {
                            run(ctx.getSource(), mod, StringArgumentType.getString(ctx, "args").trim().split("\\s+"));
                            return 1;
                        })));
    }

    private static void run(CommandSourceStack src, MerlionMCAuthFabric mod, String[] args) {
        AccountStore store = mod.store;
        if (store == null) {
            say(src, "MMAUTH-ERROR the account database isn't open");
            return;
        }
        try {
            if (args.length >= 1 && (args[0].equalsIgnoreCase("list") || args[0].equalsIgnoreCase("json"))) {
                list(src, mod, store, args[0].equalsIgnoreCase("json"), parsePage(args.length >= 2 ? args[1] : "1"));
                return;
            }
            if (args.length == 2 && (args[0].equalsIgnoreCase("reset") || args[0].equalsIgnoreCase("unregister"))) {
                reset(src, mod, store, args[1]);
                return;
            }
            if (args.length == 2 && args[0].equalsIgnoreCase("code")) {
                issueCode(src, store, args[1]);
                return;
            }
        } catch (Exception e) {
            MerlionMCAuthFabric.LOG.error("mmauth {}", String.join(" ", args), e);
            say(src, "MMAUTH-ERROR " + e.getClass().getSimpleName());
            return;
        }
        usage(src);
    }

    private static void usage(CommandSourceStack src) {
        say(src, "Use: /mmauth list [page] | /mmauth json [page] | /mmauth reset <player> | /mmauth code <player>");
    }

    private static int parsePage(String s) {
        try {
            return Math.max(1, Math.min(100_000, Integer.parseInt(s)));
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    private static void list(CommandSourceStack src, MerlionMCAuthFabric mod, AccountStore store, boolean json, int page) throws Exception {
        int total = store.count();
        List<AccountStore.Account> accounts = store.list((page - 1) * AdminJson.PAGE_SIZE, AdminJson.PAGE_SIZE);
        if (json) {
            say(src, AdminJson.page(accounts, total, page, name -> mod.server.getPlayerList().getPlayerByName(name) != null));
            return;
        }
        int pages = Math.max(1, (total + AdminJson.PAGE_SIZE - 1) / AdminJson.PAGE_SIZE);
        List<String> lines = new java.util.ArrayList<>();
        lines.add(total + " registered " + (total == 1 ? "account" : "accounts") + " (page " + page + " of " + pages + "):");
        SimpleDateFormat date = new SimpleDateFormat("yyyy-MM-dd HH:mm");
        for (AccountStore.Account a : accounts) {
            lines.add(" - " + a.displayName() + "  registered " + date.format(new Date(a.registeredAt())) + ", last login " + date.format(new Date(a.lastLoginAt())));
        }
        say(src, lines.toArray(String[]::new));
    }

    private static String newCode(AccountStore store, String name) throws Exception {
        String code = OwnerCodes.generate();
        store.putCode(name, OwnerCodes.hash(code), System.currentTimeMillis() + OwnerCodes.VALID_MS);
        return code;
    }

    private static void issueCode(CommandSourceStack src, AccountStore store, String name) throws Exception {
        if (store.find(name).isPresent()) {
            say(src, "MMAUTH-EXISTS " + name + " already has an account. Use /mmauth reset " + name + " if they forgot their password.");
            return;
        }
        String code = newCode(store, name);
        MerlionMCAuthFabric.LOG.info("A registration code for {} was issued by {}", name, src.getTextName());
        say(src, "MMAUTH-OK Give this code to " + name + ". It works once, for 24 hours: /register <code> <password> <password>",
                "MMAUTH-CODE " + code);
    }

    private static void reset(CommandSourceStack src, MerlionMCAuthFabric mod, AccountStore store, String name) throws Exception {
        if (!store.delete(name)) {
            say(src, "MMAUTH-NOT-FOUND No account called " + name);
            return;
        }
        String code = newCode(store, name);
        ServerPlayer online = mod.server.getPlayerList().getPlayerByName(name);
        if (online == null) for (ServerPlayer p : mod.server.getPlayerList().getPlayers()) if (MerlionMCAuthFabric.name(p).equalsIgnoreCase(name)) online = p;
        if (online != null) {
            online.connection.disconnect(Component.literal("Your password was reset by the server owner. Ask them for your code, then rejoin and type /register <code> <password> <password>.").withStyle(ChatFormatting.YELLOW));
        }
        MerlionMCAuthFabric.LOG.info("Account {} was reset by {}", name, src.getTextName());
        say(src, "MMAUTH-OK Reset " + name + ". Give them this code. It works once, for 24 hours: /register <code> <password> <password>",
                "MMAUTH-CODE " + code);
    }

    /**
     * Several lines as ONE message with line breaks: vanilla RCON (unlike Paper's) runs separate messages together,
     * and the dashboard reads "MMAUTH-CODE ..." from the start of a line.
     */
    private static void say(CommandSourceStack src, String... lines) {
        src.sendSystemMessage(Component.literal(String.join("\n", lines)));
    }
}
