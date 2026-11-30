package xyz.merlionmchost.auth.mixin;

import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandSignedPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xyz.merlionmchost.auth.Lockout;

/**
 * Everything a client can make its player do, refused until they log in (Lockout): moving, using and placing,
 * attacking and interacting, inventories, dropping, picking blocks, books and signs, recipes, sprinting and elytra,
 * chat, and every command except the login ones (their tab completion too). Packets arrive on the network thread
 * first; refusing them there means they never reach the game.
 */
@Mixin(ServerGamePacketListenerImpl.class)
public abstract class GameListenerMixin {
    @Shadow public ServerPlayer player;

    @Inject(method = {
            "handleMovePlayer", "handleContainerClick", "handlePlayerAction", "handleUseItemOn", "handleUseItem",
            "handleInteract", "handlePickItemFromBlock", "handlePickItemFromEntity", "handleRenameItem", "handleEditBook",
            "handleSignUpdate", "handlePlaceRecipe", "handleContainerButtonClick", "handlePlayerCommand",
            "handleCustomCommandSuggestions"
    }, at = @At("HEAD"), cancellable = true)
    private void merlionmcauth$locked(CallbackInfo ci) {
        if (Lockout.locked(player)) ci.cancel();
    }

    @Inject(method = "handleChat", at = @At("HEAD"), cancellable = true)
    private void merlionmcauth$chat(CallbackInfo ci) {
        if (Lockout.locked(player)) {
            Lockout.tell(player, "Log in first: /login <password>");
            ci.cancel();
        }
    }

    @Inject(method = "handleChatCommand", at = @At("HEAD"), cancellable = true)
    private void merlionmcauth$command(ServerboundChatCommandPacket packet, CallbackInfo ci) {
        if (Lockout.refusesCommand(player, packet.command())) ci.cancel();
    }

    @Inject(method = "handleSignedChatCommand", at = @At("HEAD"), cancellable = true)
    private void merlionmcauth$signedCommand(ServerboundChatCommandSignedPacket packet, CallbackInfo ci) {
        if (Lockout.refusesCommand(player, packet.command())) ci.cancel();
    }
}
