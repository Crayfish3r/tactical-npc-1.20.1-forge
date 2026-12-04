package dev.zuma.tacticalnpc.combat;

import dev.zuma.tacticalnpc.compat.SbwDrones;
import dev.zuma.tacticalnpc.config.ServerConfig;
import dev.zuma.tacticalnpc.core.Frame;
import dev.zuma.tacticalnpc.core.WeaponProfile;
import dev.zuma.tacticalnpc.core.WeaponState;
import java.util.UUID;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.phys.Vec3;

/** An independent visual track for the SBW vehicle. Never becomes ground-target memory. */
final class DroneFire {
    private static final double RANGE=5*16;
    private static final int SCAN_PAGE=8, SCAN_INTERVAL=10;
    private record Permit(Frame frame,UUID target) {}
    private final PathfinderMob npc;
    private final VisibilitySensor sensor;
    private UUID target;
    private int cursor,roundsLeft;
    private long nextScan,readyAt;
    private float yawOffset,pitchOffset;
    private Permit permit;

    DroneFire(PathfinderMob npc,VisibilitySensor sensor) {this.npc=npc;this.sensor=sensor;}

    boolean due(long tick) {return target!=null || tick>=nextScan && SbwDrones.count((ServerLevel)npc.level())>0;}

    Vec3 observe(long tick) {
        permit=null;
        var level=(ServerLevel)npc.level();
        if(target!=null) {
            var drone=level.getEntity(target);
            if(eligible(drone)) {
                var point=drone.getBoundingBox().getCenter();
                var sight=NpcSightRay.trace(npc,npc.getEyePosition(),point,true).los();
                if(sight==VisibilitySensor.Los.CLEAR)return scattered(point);
                if(sight==VisibilitySensor.Los.DEFERRED)return null;
            }
            clearContact();
        }
        int count=SbwDrones.count(level);
        if(count==0 || tick<nextScan)return null;
        var budget=AiWorkBudget.of(level);
        if(!budget.query(npc.getUUID(),false))return null;
        nextScan=tick+SCAN_INTERVAL;
        for(int checked=0;checked<Math.min(count,SCAN_PAGE);checked++) {
            cursor=Math.floorMod(cursor,count);
            var drone=SbwDrones.at(level,cursor);
            if(eligible(drone)) {
                var point=drone.getBoundingBox().getCenter();
                var sight=NpcSightRay.trace(npc,npc.getEyePosition(),point,false).los();
                if(sight==VisibilitySensor.Los.DEFERRED)return null;
                if(sight==VisibilitySensor.Los.CLEAR) {
                    target=drone.getUUID();
                    readyAt=tick+ServerConfig.reaction();
                    roundsLeft=nextBurstSize();
                    varyAim();
                    return scattered(point);
                }
            }
            cursor++;
        }
        return null;
    }

    private boolean eligible(Entity drone) {
        return drone!=null && !drone.isInvisible() && npc.distanceToSqr(drone)<=RANGE*RANGE && SbwDrones.hostile(npc,drone);
    }

    private int nextBurstSize() {return 2+npc.getRandom().nextInt(3);}

    private void varyAim() {
        yawOffset=(npc.getRandom().nextBoolean()?1:-1)*(2+4*npc.getRandom().nextFloat());
        pitchOffset=(npc.getRandom().nextFloat()-.5f)*8;
    }

    private Vec3 scattered(Vec3 point) {
        var eye=npc.getEyePosition();var delta=point.subtract(eye);
        float yaw=(float)(Math.toDegrees(Math.atan2(delta.z,delta.x))-90);
        float pitch=(float)-Math.toDegrees(Math.atan2(delta.y,delta.horizontalDistance()));
        return eye.add(Vec3.directionFromRotation(pitch+pitchOffset,yaw+yawOffset).scale(delta.length()));
    }

    boolean arm(Frame frame,WeaponState gun) {
        var drone=((ServerLevel)npc.level()).getEntity(target);
        if(drone==null || frame.tick()<readyAt || gun.effectiveRange()<npc.distanceTo(drone))return false;
        permit=new Permit(frame,target);
        return true;
    }

    UUID permittedTarget() {return permit==null?null:permit.target();}

    boolean allowsRound(long tick,long generation,WeaponState gun) {
        if(permit==null || tick<readyAt || tick-permit.frame().tick()>1 || permit.frame().generation()!=generation ||
                !gun.supported() || gun.busy() || gun.profile().kind()==WeaponProfile.Kind.RPG)return false;
        var level=(ServerLevel)npc.level();
        var drone=level.getEntity(permit.target());
        if(!eligible(drone))return false;
        Vec3 eye=npc.getEyePosition(),point=drone.getBoundingBox().getCenter(),delta=point.subtract(eye);
        Vec3 barrel=Vec3.directionFromRotation(npc.getXRot(),npc.getYHeadRot());
        if(delta.length()>gun.effectiveRange() || delta.normalize().dot(barrel)<Math.cos(Math.toRadians(12)))return false;
        Vec3 end=eye.add(barrel.scale(delta.length()));
        return sensor.los(npc,point,true)==VisibilitySensor.Los.CLEAR && sensor.los(npc,end,true)==VisibilitySensor.Los.CLEAR &&
                !sensor.occupied(npc,null,point,gun) && !sensor.occupied(npc,null,end,gun);
    }

    void round(long tick) {
        if(--roundsLeft==0) {
            readyAt=tick+6+npc.getRandom().nextInt(13);
            roundsLeft=nextBurstSize();
        }
        varyAim();
    }

    void clearContact() {target=null;permit=null;}

    void defer(long tick) {clearContact();nextScan=Math.max(nextScan,tick+SCAN_INTERVAL);}
}
