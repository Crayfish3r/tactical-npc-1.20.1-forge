package dev.zuma.tacticalnpc;

import com.tacz.guns.api.entity.ShootResult;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.gun.FireMode;
import dev.zuma.tacticalnpc.compat.GunSupport;
import dev.zuma.tacticalnpc.entity.NpcEntities;
import dev.zuma.tacticalnpc.entity.TacticalNpcEntity;
import java.nio.file.Files;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Drive real native weapon operations after the observing client starts tracking the NPC. */
@Mod.EventBusSubscriber(modid = TacticalNpcAiMod.ID)
public final class NativeWeaponSmokeFixture {
    static final String MARKER = "tacz-weapon-smoke";
    static final String ACTOR = "tactical_native_weapon_smoke";
    static final ResourceLocation WEAPON = new ResourceLocation("tacz:ak47");
    private static TacticalNpcEntity npc;
    private static int start, stage;

    static boolean enabled(MinecraftServer server) {
        return Files.exists(server.getServerDirectory().toPath().resolve(MARKER));
    }

    @SubscribeEvent public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getEntity() instanceof ServerPlayer player) || !enabled(player.server)) return;
        var level = player.serverLevel();
        var origin = level.getSharedSpawnPos().atY(120);
        for (int x = -6; x <= 8; x++) for (int z = -7; z <= 3; z++) {
            level.setBlockAndUpdate(origin.offset(x, -1, z), Blocks.STONE.defaultBlockState());
            for (int y = 0; y < 4; y++) {
                var block = x == 8 ? Blocks.STONE : Blocks.AIR;
                level.setBlockAndUpdate(origin.offset(x, y, z), block.defaultBlockState());
            }
        }
        level.setDayTime(6000);
        player.setGameMode(GameType.CREATIVE);
        player.teleportTo(level, origin.getX() + .5, origin.getY(), origin.getZ() + .5, 180, 0);
        npc = NpcEntities.NPC.get().create(level);
        npc.setNoAi(true);
        npc.moveTo(origin.getX() + .5, origin.getY(), origin.getZ() - 3.5, -90, 0);
        npc.setYHeadRot(-90);
        npc.setAmmoPolicy(TacticalNpcEntity.AmmoPolicy.FINITE, 7);
        var gun = GunSupport.create(WEAPON, FireMode.SEMI);
        npc.setItemSlot(EquipmentSlot.MAINHAND, gun);
        npc.runtime().onEquip(gun);
        if (!level.addFreshEntity(npc)) throw new IllegalStateException("Native weapon smoke NPC rejected");
        npc.setCustomName(Component.literal(ACTOR));
        start = player.server.getTickCount();
        stage = 0;
    }

    @SubscribeEvent public static void tick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END || npc == null || stage > 3) return;
        var nativeGun = npc.runtime().operator();
        int elapsed = event.getServer().getTickCount() - start;
        if (stage == 0 && elapsed >= 35) {
            nativeGun.draw(npc::getMainHandItem);
            stage = 1;
        } else if (stage == 1 && elapsed >= 60 && nativeGun.getSynDrawCoolDown() == 0) {
            nativeGun.reload();
            if (!nativeGun.getDataHolder().reloadStateType.isReloading()) throw new IllegalStateException("Native reload declined");
            stage = 2;
        } else if (stage == 2 && !nativeGun.getDataHolder().reloadStateType.isReloading()) {
            var stack = npc.getMainHandItem();
            var gun = IGun.getIGunOrNull(stack);
            if (gun.getCurrentAmmoCount(stack) != 6 || !gun.hasBulletInBarrel(stack) || gun.getDummyAmmoAmount(stack) != 0)
                throw new IllegalStateException("Native closed-bolt reload did not account for seven rounds");
            nativeGun.aim(true);
            stage = 3;
        } else if (stage == 3 && nativeGun.getSynAimingProgress() > .8f) {
            var result = nativeGun.shoot(npc::getXRot, npc::getYHeadRot);
            if (result != ShootResult.SUCCESS) throw new IllegalStateException("Native shot declined: " + result);
            stage = 4;
        }
    }
}
