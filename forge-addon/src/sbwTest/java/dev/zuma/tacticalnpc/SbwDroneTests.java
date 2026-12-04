package dev.zuma.tacticalnpc;

import com.mojang.authlib.GameProfile;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.entity.EntityKineticBullet;
import dev.zuma.tacticalnpc.compat.GunSupport;
import dev.zuma.tacticalnpc.compat.SbwDrones;
import dev.zuma.tacticalnpc.core.OrderState;
import dev.zuma.tacticalnpc.entity.NpcEntities;
import dev.zuma.tacticalnpc.runtime.RuntimeRegistry;
import java.util.ArrayList;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import net.minecraftforge.registries.ForgeRegistries;

@Mod.EventBusSubscriber(modid=TacticalNpcAiMod.ID)
@PrefixGameTestTemplate(false)
public final class SbwDroneTests {
    private static Probe active;
    private static final class Probe {
        final UUID npc;
        final Entity drone;
        final ArrayList<Vec3> bearings=new ArrayList<>();
        final ArrayList<Long> ticks=new ArrayList<>();
        boolean testHit;
        boolean directed;
        int hitEvents;
        int canceledHits;
        Probe(UUID npc,Entity drone){this.npc=npc;this.drone=drone;}
    }

    @SubscribeEvent(priority=EventPriority.LOWEST)
    public static void joined(EntityJoinLevelEvent event) {
        var probe=active;
        if(probe==null || !(event.getEntity() instanceof EntityKineticBullet round) || round.getOwner()==null ||
                !round.getOwner().getUUID().equals(probe.npc))return;
        probe.bearings.add(round.getDeltaMovement().normalize());
        probe.ticks.add(event.getLevel().getGameTime());
        if(probe.testHit) {
            // Control the real round's bearing in this separate damage phase so the tiny
            // vehicle hitbox cannot make verification depend on the randomized spread.
            var center=probe.drone.getBoundingBox().getCenter();
            var direction=center.subtract(round.position()).normalize();
            var origin=center.subtract(direction);
            round.setPos(origin.x,origin.y,origin.z);
            var delta=center.subtract(round.position());
            round.setDeltaMovement(delta.normalize().scale(round.getDeltaMovement().length()));
            probe.directed=true;
        }
    }

    @SubscribeEvent(priority=EventPriority.MONITOR,receiveCanceled=true)
    public static void impact(EntityHurtByGunEvent.Pre event) {
        var probe=active;
        if(probe!=null && event.getHurtEntity()==probe.drone && event.getAttacker()!=null &&
                event.getAttacker().getUUID().equals(probe.npc)) {
            probe.hitEvents++;
            if(event.isCanceled())probe.canceledHits++;
        }
    }

    @GameTest(templateNamespace=TacticalNpcAiMod.ID,template="arena",batch="sbw-06-drone",timeoutTicks=380)
    public static void scatteredTaCzFireAtHostileDroneWithinFiveChunks(GameTestHelper h) {
        ScenarioIsolation.begin(h);
        var level=h.getLevel();
        var forced=new ArrayList<ChunkPos>();
        for(int x=999;x<=1005;x++)for(int z=999;z<=1000;z++)
            if(level.setChunkForced(x,z,true))forced.add(new ChunkPos(x,z));
        var start=new Vec3(16000.5,120,16000.5);
        for(int x=15990;x<=16086;x++)for(int z=15997;z<=16003;z++)
            level.setBlock(new BlockPos(x,119,z),Blocks.BEDROCK.defaultBlockState(),2);
        wall(h,15997,Blocks.STONE);
        var npc=NpcEntities.NPC.get().create(level);
        npc.moveTo(start.x,start.y,start.z,-90,0);npc.setYHeadRot(-90);npc.setYBodyRot(-90);
        npc.setOrder(OrderState.Kind.HOLD_POSITION,6);
        npc.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED).setBaseValue(0);
        var stack=GunSupport.create(new ResourceLocation("tacz:ak47"));
        var gun=IGun.getIGunOrNull(stack);gun.setCurrentAmmoCount(stack,30);gun.setBulletInBarrel(stack,true);
        npc.setItemSlot(EquipmentSlot.MAINHAND,stack);npc.addTag(RuntimeRegistry.TAG);
        level.addFreshEntity(npc);
        var pilot=new FakePlayer(level,new GameProfile(UUID.randomUUID(),"sbw-air-pilot"));
        pilot.setGameMode(GameType.SURVIVAL);pilot.setInvulnerable(true);
        pilot.moveTo(15992.5,120,16000.5);level.addNewPlayer(pilot);
        var type=ForgeRegistries.ENTITY_TYPES.getValue(new ResourceLocation("superbwarfare","drone"));
        var drone=type.create(level);
        linkPilot(drone,pilot);
        Vec3[] location={start.add(82,4,0)};
        pin(drone,location[0]);level.addFreshEntity(drone);
        var probe=new Probe(npc.getUUID(),drone);
        active=probe;
        var side=level.getScoreboard().addPlayerTeam("air-allies");
        level.getScoreboard().addPlayerToTeam(npc.getScoreboardName(),side);
        int[] beforeQuiet={0};float[] beforeImpact={0};
        h.onEachTick(()->pin(drone,location[0]));
        h.runAtTickTime(85,()->{
            h.assertTrue(SbwDrones.pilot(drone)==pilot,"verified SBW drone resolves the live controller");
            h.assertTrue(npc.tickCount>25 && drone.tickCount>25,"both entities tick before measuring range: "+npc.tickCount+"/"+drone.tickCount);
            h.assertTrue(probe.ticks.isEmpty(),"no fire outside 80 blocks: rounds="+probe.ticks.size()+" npc="+npc.position()+" drone="+drone.position()+" observation="+npc.controller().observation());
            location[0]=start.add(78,4,0);pin(drone,location[0]);
        });
        h.runAtTickTime(195,()->{
            h.assertTrue(probe.ticks.size()>=4,"real TaCZ fire at 78 blocks: shots="+probe.ticks.size()+" "+npc.controller().decision());
            var facing=location[0].subtract(npc.getEyePosition()).normalize();
            h.assertTrue(probe.bearings.stream().allMatch(dir->dir.dot(facing)>.85) &&
                    probe.bearings.stream().map(dir->Math.round(dir.z*100)).distinct().count()>1,"scattered native rounds still point toward the drone");
            h.assertTrue(java.util.stream.IntStream.range(1,probe.ticks.size()).anyMatch(i->probe.ticks.get(i)-probe.ticks.get(i-1)>=6),
                    "real air fire has pauses between volleys");
            h.assertTrue(npc.controller().observation()==null,"drone track does not fabricate player sight");
            wall(h,16040,Blocks.STONE);beforeQuiet[0]=probe.ticks.size();
        });
        h.runAtTickTime(230,()->{
            h.assertTrue(probe.ticks.size()==beforeQuiet[0],"solid wall stops air fire");
            level.getScoreboard().addPlayerToTeam(pilot.getScoreboardName(),side);
            wall(h,16040,Blocks.AIR);
            level.setBlock(new BlockPos(16010,121,16000),Blocks.BEDROCK.defaultBlockState(),2);
            location[0]=start.add(10,2,0);pin(drone,location[0]);
        });
        h.runAtTickTime(265,()->{
            h.assertTrue(probe.ticks.size()==beforeQuiet[0],"same-team drone does not trigger fire");
            beforeImpact[0]=health(drone);
            gun.setCurrentAmmoCount(stack,30);
            probe.testHit=true;
            level.getScoreboard().removePlayerFromTeam(pilot.getScoreboardName(),side);
        });
        h.succeedWhen(()->{
            h.assertTrue(probe.directed && health(drone)<beforeImpact[0],"native drone damage: aimed="+probe.directed+
                    " impact events="+probe.hitEvents+" canceled="+probe.canceledHits+" health="+health(drone)+"/"+beforeImpact[0]+
                    " rounds="+probe.ticks.size()+" eligible="+SbwDrones.hostile(npc,drone)+" drone="+drone.position());
            active=null;npc.discard();pilot.discard();drone.discard();
            forced.forEach(chunk->level.setChunkForced(chunk.x,chunk.z,false));
        });
    }

    private static void wall(GameTestHelper h,int x,net.minecraft.world.level.block.Block block){
        for(int y=120;y<=130;y++)for(int z=15994;z<=16006;z++)
            h.getLevel().setBlock(new BlockPos(x,y,z),block.defaultBlockState(),2);
    }

    private static void pin(Entity drone,Vec3 point){drone.setPos(point);drone.setDeltaMovement(Vec3.ZERO);}

    @SuppressWarnings("unchecked")
    private static void linkPilot(Entity drone,FakePlayer pilot) {
        try {
            var key=(EntityDataAccessor<String>)drone.getClass().getField("CONTROLLER").get(null);
            drone.getEntityData().set(key,pilot.getStringUUID());
        } catch(ReflectiveOperationException ex) {throw new AssertionError(ex);}
    }

    private static float health(Entity drone){
        try {return (float)drone.getClass().getMethod("getHealth").invoke(drone);}
        catch(ReflectiveOperationException ex) {throw new AssertionError(ex);}
    }
}
