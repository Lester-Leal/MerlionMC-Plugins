package xyz.merlionmchost.auth.mixin;

import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Who really runs a command: /mmauth is only for the server console and RCON (FabricAdminCommand). */
@Mixin(CommandSourceStack.class)
public interface SourceStackAccess {
    @Accessor("source")
    CommandSource merlionmcauth$source();
}
