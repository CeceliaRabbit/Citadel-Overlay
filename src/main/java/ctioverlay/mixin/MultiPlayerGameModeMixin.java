package ctioverlay.mixin;

import ctioverlay.AutoCheck;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.BlockHitResult;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MultiPlayerGameMode.class)
public class MultiPlayerGameModeMixin {
    // Notices when your own right click uses up a block from your hand.
    @Inject(method = "useItemOn", at = @At("HEAD"))
    private void ctiOverlay$before(LocalPlayer player, InteractionHand hand, BlockHitResult hit,
                                   CallbackInfoReturnable<InteractionResult> info) {
        AutoCheck.beforeUse(player, hand);
    }

    @Inject(method = "useItemOn", at = @At("RETURN"))
    private void ctiOverlay$after(LocalPlayer player, InteractionHand hand, BlockHitResult hit,
                                  CallbackInfoReturnable<InteractionResult> info) {
        AutoCheck.afterUse(player, hand);
    }
}
