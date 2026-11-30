package xyz.merlionmchost.auth.mixin;

import net.minecraft.network.Connection;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A player's network connection: the address limits count by (MerlionMCAuthFabric.clientKey). */
@Mixin(ServerCommonPacketListenerImpl.class)
public interface CommonListenerAccess {
    @Accessor("connection")
    Connection merlionmcauth$connection();
}
