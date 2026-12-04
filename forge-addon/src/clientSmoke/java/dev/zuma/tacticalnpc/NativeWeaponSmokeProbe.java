package dev.zuma.tacticalnpc;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.entity.IGunOperator;
import com.tacz.guns.api.event.common.GunFinishReloadEvent;
import com.tacz.guns.api.event.common.GunFirePostEvent;
import com.tacz.guns.api.event.common.GunReloadEvent;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.client.sound.GunSoundInstance;
import dev.zuma.tacticalnpc.client.NpcClient;
import dev.zuma.tacticalnpc.entity.TacticalNpcEntity;
import java.nio.file.Files;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.client.event.sound.PlaySoundEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.fml.common.Mod;

@Mod.EventBusSubscriber(modid = TacticalNpcAiMod.ID, value = Dist.CLIENT)
public final class NativeWeaponSmokeProbe {
    private static boolean initialized, enabled, reloading, loaded, aimed, changedPose, sound;
    private static int ticks, stopAt, reloads, completions, shots, renders;
    private static float holdingArm = Float.NaN;

    private static boolean actor(LivingEntity entity) {
        return enabled && entity instanceof TacticalNpcEntity npc && npc.getCustomName() != null
                && NativeWeaponSmokeFixture.ACTOR.equals(npc.getCustomName().getString());
    }

    @SubscribeEvent public static void reload(GunReloadEvent event) {
        if (event.getLogicalSide() == LogicalSide.CLIENT && actor(event.getEntity())) reloads++;
    }

    @SubscribeEvent public static void finished(GunFinishReloadEvent event) {
        if (event.getLogicalSide() == LogicalSide.CLIENT && actor(event.getEntity())) completions++;
    }

    @SubscribeEvent public static void shot(GunFirePostEvent event) {
        if (event.getLogicalSide() == LogicalSide.CLIENT && actor(event.getShooter())) shots++;
    }

    @SubscribeEvent public static void sound(PlaySoundEvent event) {
        if (enabled && event.getSound() instanceof GunSoundInstance gun && gun.getRegistryName() != null
                && gun.getRegistryName().toString().equals("tacz:ak47/ak47_shoot_3p")) sound = true;
    }

    @SubscribeEvent public static void render(RenderLivingEvent.Post<?, ?> event) {
        if (!actor(event.getEntity()) || !(event.getRenderer() instanceof NpcClient.Renderer renderer)) return;
        var stack = event.getEntity().getMainHandItem();
        var gun = IGun.getIGunOrNull(stack);
        if (gun == null || !NativeWeaponSmokeFixture.WEAPON.equals(gun.getGunId(stack))
                || TimelessAPI.getGunDisplay(stack).isEmpty()) return;
        renders++;
        var operator = IGunOperator.fromLivingEntity(event.getEntity());
        reloading |= operator.getSynReloadState().getStateType().isReloading();
        loaded |= gun.getCurrentAmmoCount(stack) > 0;
        float progress = operator.getSynAimingProgress();
        float arm = renderer.getModel().rightArm.xRot;
        if (progress == 0) holdingArm = arm;
        if (progress > .4f) {
            aimed = true;
            changedPose |= Math.abs(arm - holdingArm) > .05f;
        }
    }

    @SubscribeEvent public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var client = Minecraft.getInstance();
        if (client.level == null) return;
        if (!initialized) {
            enabled = Files.exists(client.gameDirectory.toPath().resolve(NativeWeaponSmokeFixture.MARKER));
            initialized = true;
        }
        if (!enabled) return;
        ticks++;
        if (stopAt != 0 && ticks >= stopAt) {
            client.stop();
        } else if (stopAt == 0 && reloading && loaded && aimed && changedPose && sound
                && reloads == 1 && completions == 1 && shots == 1 && renders > 10) {
            Screenshot.grab(client.gameDirectory, "tacz-native-weapon-smoke.png", client.getMainRenderTarget(),
                    message -> TacticalNpcAiMod.LOGGER.info("TACZ_NATIVE_CLIENT_SCREENSHOT {}", message.getString()));
            TacticalNpcAiMod.LOGGER.info("TACZ_NATIVE_CLIENT_PASS renders={} reload={} finish={} shot={} adsPose=true sound=true",
                    renders, reloads, completions, shots);
            stopAt = ticks + 20;
        } else if (stopAt == 0 && ticks >= 460) {
            TacticalNpcAiMod.LOGGER.error("TACZ_NATIVE_CLIENT_FAIL renders={} reloading={} loaded={} reload={} finish={} shot={} aimed={} pose={} sound={}",
                    renders, reloading, loaded, reloads, completions, shots, aimed, changedPose, sound);
            client.stop();
        }
    }
}
