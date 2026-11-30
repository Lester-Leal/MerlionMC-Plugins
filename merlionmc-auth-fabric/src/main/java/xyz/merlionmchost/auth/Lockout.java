package xyz.merlionmchost.auth;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Player;

import java.util.Locale;

/** What the mixins ask: is this player still at the login prompt, and may they run this command? */
public final class Lockout {
    private Lockout() {}

    public static boolean locked(Player player) {
        return player instanceof ServerPlayer p && MerlionMCAuthFabric.locked(p);
    }

    /** Only /login and /register (and their short forms) before logging in; anything else is refused with a hint. */
    public static boolean refusesCommand(ServerPlayer player, String command) {
        if (!locked(player)) return false;
        String first = command.trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
        if (first.contains(":")) first = first.substring(first.indexOf(':') + 1); // "merlionmcauth:login" is still login
        if (FabricAuthCommands.NAMES.contains(first) && !first.equals("changepassword")) return false;
        tell(player, "Log in first: /login <password>");
        return true;
    }

    /** From a network thread: sent on the server thread. */
    public static void tell(ServerPlayer player, String text) {
        player.level().getServer().execute(() -> player.sendSystemMessage(Component.literal(text).withStyle(ChatFormatting.RED)));
    }
}
