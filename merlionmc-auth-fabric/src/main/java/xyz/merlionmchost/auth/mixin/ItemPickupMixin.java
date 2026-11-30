package xyz.merlionmchost.auth.mixin;

import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xyz.merlionmchost.auth.Lockout;

/** Players at the login prompt pick up no items. */
@Mixin(ItemEntity.class)
public abstract class ItemPickupMixin {
    @Inject(method = "playerTouch", at = @At("HEAD"), cancellable = true)
    private void merlionmcauth$pickup(Player player, CallbackInfo ci) {
        if (Lockout.locked(player)) ci.cancel();
    }
}
