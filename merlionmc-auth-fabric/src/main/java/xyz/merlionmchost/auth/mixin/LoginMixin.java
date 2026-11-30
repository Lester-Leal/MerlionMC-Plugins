package xyz.merlionmchost.auth.mixin;

import com.mojang.authlib.GameProfile;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.server.network.ServerLoginPacketListenerImpl;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import xyz.merlionmchost.auth.MerlionMCAuthFabric;

/**
 * The pre-login checks (MerlionMCAuthFabric.preLogin), on the server thread, before Minecraft looks for a player with
 * the same name: in offline mode that check kicks the old connection, which a troll could use on real players.
 */
@Mixin(ServerLoginPacketListenerImpl.class)
public abstract class LoginMixin {
    @Shadow @Final private Connection connection;

    @Shadow public abstract void disconnect(Component reason);

    @Inject(method = "verifyLoginAndFinishConnectionSetup", at = @At("HEAD"), cancellable = true)
    private void merlionmcauth$preLogin(GameProfile profile, CallbackInfo ci) {
        Component refused = MerlionMCAuthFabric.preLogin(profile, connection);
        if (refused != null) {
            disconnect(refused);
            ci.cancel();
        }
    }
}
