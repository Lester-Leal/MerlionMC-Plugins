package xyz.merlionmchost.badges.mixin;

import java.util.function.Predicate;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.OutgoingChatMessage;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.PlayerList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import xyz.merlionmchost.badges.MerlionMCBadgesFabric;

/**
 * The STAFF pill before a staff member's name in chat, chosen per receiver (pill with the icon pack, [Staff] without).
 * Only the sender's name in the chat decoration changes, which isn't part of the signed message, so chat stays valid.
 */
@Mixin(PlayerList.class)
public abstract class ChatMixin {
    @Redirect(
            method = "broadcastChatMessage(Lnet/minecraft/network/chat/PlayerChatMessage;Ljava/util/function/Predicate;Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/network/chat/ChatType$Bound;)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;sendChatMessage(Lnet/minecraft/network/chat/OutgoingChatMessage;ZLnet/minecraft/network/chat/ChatType$Bound;)V"))
    private void merlionmcbadges$staffPill(ServerPlayer receiver, OutgoingChatMessage message, boolean filtered, ChatType.Bound bound,
            PlayerChatMessage original, Predicate<ServerPlayer> filter, ServerPlayer sender, ChatType.Bound originalBound) {
        receiver.sendChatMessage(message, filtered, MerlionMCBadgesFabric.chatName(sender, receiver, bound));
    }
}
