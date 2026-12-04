package dev.zuma.tacticalnpc.compat;

import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import com.tacz.guns.api.event.common.GunFireEvent;
import dev.zuma.tacticalnpc.combat.TacticalCombatGoal;
import dev.zuma.tacticalnpc.entity.TacticalNpcEntity;
import dev.zuma.tacticalnpc.runtime.RuntimeRegistry;
import java.util.ArrayDeque;
import java.util.Objects;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.ProjectileImpactEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.LogicalSide;

public final class ShotSafetyEvents {
    private static final String DRONE_TARGET="tacticalnpc_drone_target";
    private static final String ENCOUNTER_PROJECTILE="tacticalnpc_encounter_projectile";
    private record CompanionBlast(UUID owner, Vec3 position, long tick) {}
    private final WeakHashMap<ServerLevel,ArrayDeque<CompanionBlast>> companionBlasts=new WeakHashMap<>();

    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void grenadeImpact(ProjectileImpactEvent event) {
        var grenade=event.getProjectile();
        if(grenade.level() instanceof ServerLevel && SbwGrenades.marked(grenade) &&
                event.getRayTraceResult() instanceof EntityHitResult hit && !SbwGrenades.mayHarm(grenade,hit.getEntity()) &&
                event.getImpactResult()==ProjectileImpactEvent.ImpactResult.DEFAULT)
            event.setImpactResult(ProjectileImpactEvent.ImpactResult.SKIP_ENTITY);
    }

    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void detonate(net.minecraftforge.event.level.ExplosionEvent.Detonate event) {
        if(!(event.getLevel() instanceof ServerLevel level))return;
        var source=event.getExplosion().getDirectSourceEntity();
        if(source instanceof Projectile grenade && SbwGrenades.marked(source)) {
            event.getAffectedEntities().removeIf(victim->!SbwGrenades.mayHarm(grenade,victim));
            if(SbwGrenades.hasCompanionBlast(grenade)) {
                // SBW 0.8.9 follows its custom detonation synchronously with a vanilla blast at mid-step.
                var pending=companionBlasts.computeIfAbsent(level,ignored->new ArrayDeque<>());
                pending.removeIf(blast->blast.tick()!=level.getGameTime());
                if(pending.size()>=128)pending.removeFirst();
                var owner=grenade.getOwner();
                pending.addLast(new CompanionBlast(owner==null?null:owner.getUUID(),
                        grenade.position().add(grenade.getDeltaMovement().scale(.5)),level.getGameTime()));
            }
            return;
        }
        if(event.getExplosion().getClass()==Explosion.class) {
            var pending=companionBlasts.get(level);
            if(pending!=null) {
                var owner=source==null?null:source.getUUID();
                Vec3 center=event.getExplosion().getPosition();
                if(pending.removeIf(blast->blast.tick()==level.getGameTime() && Objects.equals(blast.owner(),owner) &&
                        center.distanceToSqr(blast.position())<1e-8))
                    event.getAffectedEntities().removeIf(victim->!SbwGrenades.mayHarm(source,null,victim));
            }
        }
        if(!(source instanceof com.tacz.guns.entity.EntityKineticBullet bullet) || !bullet.getTags().contains("tactical_projectile"))return;
        var owner=bullet.getOwner();
        // Filtering this native list precedes BOTH hurt() and velocity/player impulse writes.
        event.getAffectedEntities().removeIf(victim->!(owner instanceof LivingEntity living) || !living.isAlive() || living.isRemoved() ||
            RuntimeRegistry.adapt(living)==null || !managedDamageAllowed(owner,bullet,victim) || !(victim instanceof LivingEntity target) ||
            !dev.zuma.tacticalnpc.combat.CombatTargets.eligible(RuntimeRegistry.adapt(living).entity(),target));
    }
    @SubscribeEvent public void death(net.minecraftforge.event.entity.living.LivingDeathEvent event) {
        if(event.getEntity().level() instanceof net.minecraft.server.level.ServerLevel level){
            dev.zuma.tacticalnpc.combat.TransitionResources.forget(level,event.getEntity().getUUID());
            for(var goal:RuntimeRegistry.activeIn(level)) goal.forget(event.getEntity().getUUID());
        }
    }
    @SubscribeEvent public void starting(net.minecraftforge.event.server.ServerStartingEvent event) { GunSupport.verifyResources(event.getServer().getResourceManager()); }
    @SubscribeEvent public void reload(net.minecraftforge.event.OnDatapackSyncEvent event) {
        if(event.getPlayer()==null) GunSupport.verifyResources(event.getPlayerList().getServer().getResourceManager());
    }
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public void fire(GunFireEvent event) {
        if (event.getLogicalSide() != LogicalSide.SERVER) return;
        TacticalCombatGoal goal = RuntimeRegistry.active(event.getShooter());
        if (event.getShooter() instanceof TacticalNpcEntity npc && npc.encounterOwned()
                && (goal == null || npc.expiredEncounter())) {
            event.setCanceled(true);
            return;
        }
        if(event.getShooter() instanceof dev.zuma.tacticalnpc.entity.TacticalNpcEntity npc && (npc.ownerMatchId()!=null || npc.invalidMatchBinding()) &&
                (goal==null || npc.invalidMatchBinding() || !dev.zuma.tacticalnpc.api.MatchNpcRegistry.of(npc.getServer()).isActive(npc.ownerMatchId()))){event.setCanceled(true);return;}
        if (goal != null) {
            if(!goal.allowNativeFire())event.setCanceled(true);
            else goal.authorizeNativeRound();
        }
    }
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public void hurt(EntityHurtByGunEvent.Pre event) {
        if (event.getLogicalSide() != LogicalSide.SERVER) return;
        var bullet=event.getBullet();
        if(bullet!=null && bullet.getTags().contains("tactical_projectile") && SbwDrones.isDrone(event.getHurtEntity())) {
            var attacker=event.getAttacker();var drone=event.getHurtEntity();var pilot=SbwDrones.pilot(drone);
            var runtime=attacker==null?null:RuntimeRegistry.adapt(attacker);
            var data=bullet.getPersistentData();
            if(runtime==null || !attacker.isAlive() || !data.hasUUID(DRONE_TARGET) || !data.getUUID(DRONE_TARGET).equals(drone.getUUID()) ||
                    !managedDamageAllowed(attacker,bullet,pilot) || !dev.zuma.tacticalnpc.combat.CombatTargets.eligible(runtime.entity(),pilot))
                event.setCanceled(true);
            return;
        }
        if(!managedDamageAllowed(event.getAttacker(),event.getBullet(),event.getHurtEntity())){event.setCanceled(true);return;}
        // Remember the projectile's ownership even after tag removal: a bullet in flight is still ours.
        if (event.getBullet() == null || !event.getBullet().getTags().contains("tactical_projectile")) return;
        // TaCZ legitimately supplies null when Projectile.getOwner cannot resolve an unloaded owner.
        // Without a faction authority, reject damage from our orphan rather than lose ally protection.
        var runtime=event.getAttacker()==null?null:RuntimeRegistry.adapt(event.getAttacker());
        if(runtime==null) {event.setCanceled(true);return;}
        if (!(event.getHurtEntity() instanceof LivingEntity victim) ||
                !dev.zuma.tacticalnpc.combat.CombatTargets.eligible(runtime.entity(),victim)) event.setCanceled(true);
    }
    @SubscribeEvent(priority=EventPriority.HIGHEST)
    public void rejectExpiredEncounter(EntityJoinLevelEvent event) {
        if (event.getLevel() instanceof ServerLevel level
                && event.getEntity() instanceof TacticalNpcEntity npc && npc.expiredEncounter()) {
            // A saved copy has no live policy. Reject it before tracking or ticking.
            if (level.getEntity(npc.getUUID()) == null)
                level.getScoreboard().removePlayerFromTeam(npc.getScoreboardName());
            event.setCanceled(true);
        }
    }

    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void projectile(EntityJoinLevelEvent event) {
        if (event.getLevel().isClientSide || event.isCanceled()) return;
        if (event.getEntity() instanceof com.tacz.guns.entity.EntityKineticBullet bullet
                && bullet.getOwner() instanceof TacticalNpcEntity npc)
            markEncounterProjectile(npc, bullet);
        if(event.getEntity() instanceof com.tacz.guns.entity.EntityKineticBullet round && round.getOwner() instanceof dev.zuma.tacticalnpc.entity.TacticalNpcEntity npc && npc.ownerMatchId()!=null){
            round.addTag("tactical_projectile");round.getPersistentData().putUUID("tacticalnpc_match",npc.ownerMatchId());
            if(!dev.zuma.tacticalnpc.api.MatchNpcRegistry.of(npc.getServer()).isActive(npc.ownerMatchId())){event.setCanceled(true);return;}
        }
        if(event.getEntity() instanceof com.tacz.guns.entity.EntityKineticBullet round && round.getOwner() instanceof LivingEntity source)
            dev.zuma.tacticalnpc.combat.GunHearing.deliver(source);
        if (event.getEntity() instanceof com.tacz.guns.entity.EntityKineticBullet bullet &&
                bullet.getOwner() instanceof LivingEntity npc && RuntimeRegistry.active(npc) != null) {
            var goal=RuntimeRegistry.active(npc);
            bullet.addTag("tactical_projectile");
            var drone=goal.droneRoundTarget();
            if(drone!=null)bullet.getPersistentData().putUUID(DRONE_TARGET,drone);
            goal.recordProjectile(event.getLevel().getGameTime());
        }
    }
    static void markEncounterProjectile(TacticalNpcEntity owner, Entity projectile) {
        if (owner.encounterOwned()) {
            projectile.getPersistentData().putBoolean(ENCOUNTER_PROJECTILE, true);
            projectile.addTag("tactical_projectile");
        }
    }

    static boolean managedDamageAllowed(Entity attacker,Entity bullet,Entity victim){
        boolean encounterRound = bullet != null && bullet.getPersistentData().getBoolean(ENCOUNTER_PROJECTILE);
        if (attacker instanceof TacticalNpcEntity npc && npc.encounterOwned())
            return victim instanceof LivingEntity living && dev.zuma.tacticalnpc.combat.CombatTargets.eligible(npc,living);
        if (encounterRound) return false;
        var match=bullet!=null && bullet.getPersistentData().hasUUID("tacticalnpc_match")?bullet.getPersistentData().getUUID("tacticalnpc_match"):null;
        if(attacker instanceof dev.zuma.tacticalnpc.entity.TacticalNpcEntity npc && (npc.ownerMatchId()!=null || npc.invalidMatchBinding()))
            return (match==null || match.equals(npc.ownerMatchId())) && victim instanceof LivingEntity living && dev.zuma.tacticalnpc.combat.CombatTargets.eligible(npc,living);
        return match==null; // An unresolved/changed owner must not authorize an in-flight match round.
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void attack(net.minecraftforge.event.entity.living.LivingAttackEvent event){
        if(!event.getEntity().level().isClientSide && !managedDamageAllowed(event.getSource().getEntity(),event.getSource().getDirectEntity(),event.getEntity()))event.setCanceled(true);
    }
    @SubscribeEvent(priority=EventPriority.LOWEST)
    public void finalDamage(net.minecraftforge.event.entity.living.LivingHurtEvent event){
        if(!event.getEntity().level().isClientSide && !managedDamageAllowed(event.getSource().getEntity(),event.getSource().getDirectEntity(),event.getEntity()))event.setCanceled(true);
    }
}
