package ctioverlay.mixin;

import ctioverlay.CtiOverlay;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Reads the packet, so only real server messages are seen, never ones made by client mods.
@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {
    @Inject(method = "handleSystemChat", at = @At("HEAD"))
    private void ctiOverlay$systemChat(ClientboundSystemChatPacket packet, CallbackInfo ci) {
        // The first call arrives on the network thread and is rescheduled; take the second.
        if (Minecraft.getInstance().isSameThread() && !packet.overlay()) {
            CtiOverlay.onServerMessage(packet.content());
        }
    }
}
