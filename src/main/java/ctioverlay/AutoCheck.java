package ctioverlay;

import ctioverlay.mixin.MinecraftInvoker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.GameType;

/**
 * Outside combat mode: after your right click uses up a block in /ctf or /cta mode, left clicks
 * once so that /cti reports whatever you are then aiming at. At most one click per block used.
 *
 * The click is blind: nothing here reads what is under the crosshair, and it does not check
 * whether it will break something. It is made through vanilla's own left click. It is an ordinary
 * left click, so it attacks an entity if you are aiming at one. Not made while combat mode is on.
 */
public final class AutoCheck {
    /** Wait this many ticks after placing before clicking. */
    private static final int DELAY_TICKS = 2;

    static boolean fortifying;
    /** Ticks since the block was placed, or -1 with nothing waiting. */
    private static int age = -1;

    private static Item usedItem;
    private static int usedCount;

    /** Follows /ctf and /cta through the server's own mode messages. */
    static void onServerLine(String line) {
        for (String start : new String[] {"Switched Citadel mode to ", "You are still in "}) {
            if (line.startsWith(start)) {
                String mode = line.substring(start.length());
                fortifying = mode.startsWith("Fortifying mode") || mode.startsWith("Advanced fortification mode");
            }
        }
    }

    static void reset() {
        age = -1;
    }

    public static void beforeUse(LocalPlayer player, InteractionHand hand) {
        usedItem = player.getItemInHand(hand).getItem();
        usedCount = player.getItemInHand(hand).getCount();
    }

    public static void afterUse(LocalPlayer player, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND || !(usedItem instanceof BlockItem)) return;
        var held = player.getItemInHand(hand);
        int now = held.getItem() == usedItem ? held.getCount() : 0;
        if (now < usedCount) age = 0;
    }

    static void tick(Minecraft mc, boolean combat) {
        if (mc.player == null || age < 0 || ++age <= DELAY_TICKS) return;
        age = -1;
        if (combat || !fortifying || mc.screen != null || mc.gameMode == null
            || mc.gameMode.getPlayerMode() != GameType.SURVIVAL
            || mc.options.keyAttack.isDown()) return;
        ((MinecraftInvoker) mc).ctiOverlay$startAttack();
        mc.gameMode.stopDestroyBlock();
    }
}
