package xyz.merlionmchost.badges.mixin;

import net.minecraft.network.protocol.common.ServerboundResourcePackPacket;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xyz.merlionmchost.badges.MerlionMCBadgesFabric;

/** A player's answer to the icon pack (loaded, declined, failed): only players who loaded it are sent the icons. */
@Mixin(ServerCommonPacketListenerImpl.class)
public abstract class PackStatusMixin {
    @Inject(method = "handleResourcePackResponse", at = @At("HEAD"))
    private void merlionmcbadges$packStatus(ServerboundResourcePackPacket packet, CallbackInfo ci) {
        // The pack is offered once a player is in the game, so the answer arrives on the game listener.
        if ((Object) this instanceof ServerGamePacketListenerImpl game) MerlionMCBadgesFabric.onPack(game.player, packet);
    }
}
