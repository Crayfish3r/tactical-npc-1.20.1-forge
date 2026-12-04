package dev.zuma.tacticalnpc.combat;

import dev.zuma.tacticalnpc.core.*;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import dev.zuma.tacticalnpc.runtime.NpcRuntimeAdapter;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.Vec3;

/** Sole navigation owner. One primary and at most three alternatives per 60-tick recovery. */
public final class MovementExecutor {
    static final double PRECISE_ARRIVAL_SQUARED = .0625;
    private final NpcRuntimeAdapter runtime;
    private final CoverSensor terrain;
    private final ActionRouteExecutor actions;
    private java.util.UUID subject;
    private double actionSpeed=1;
    private final RouteRecovery recovery=new RouteRecovery();
    private MovementCommand.Mode mode;
    private Vec3 destination,checkpoint;
    private Vector3 failedPoint,alternative;
    private long nextPath,checkpointTick;
    private MovementCommand.Locomotion gait;
    private double forward,sideways;
    public MovementExecutor(NpcRuntimeAdapter runtime) {this.runtime=runtime;terrain=new CoverSensor(runtime);actions=new ActionRouteExecutor(runtime);}
    public String actionDiagnostics(){return actions.diagnostics();}
    public ActionRoute.Status actionStatus(){return actions.status();}
    public boolean actionActive(){return actions.active();}
    public void subject(java.util.UUID id){runtime.requireServer();if(!java.util.Objects.equals(subject,id)){actions.cancelSafely();subject=id;}}
    public void orderChanged(long tick){
        runtime.requireServer();actions.cancelSafely();recovery.clear();alternative=null;failedPoint=null;destination=null;
        if(!actions.active())stop(tick);
    }
    public boolean blocked(long tick) {return recovery.status()==RouteRecovery.Status.RECOVERING || recovery.status()==RouteRecovery.Status.EXHAUSTED;}
    public Vector3 failedDestination(long tick) {return failedPoint!=null && recovery.rejected(failedPoint,tick)?failedPoint:null;}
    public RouteRecovery.Status recoveryStatus() {return recovery.status();}
    public void contactRestored() {
        runtime.requireServer();recovery.cancelEpisode();alternative=null;destination=null;if(!actions.active())runtime.entity().getNavigation().stop();
    }
    /** A patrol leg/contact transition cancels the episode, retaining failed-point backoff and budgets. */
    public void patrolLegChanged(){contactRestored();}
    void tacticalLegChanged() {
        runtime.requireServer();
        actions.cancelSafely();
        contactRestored();
    }
    public void apply(MovementCommand command,long tick) {
        apply(command,tick,false);
    }
    void apply(MovementCommand command,long tick,boolean preciseArrival) {
        apply(command,tick,preciseArrival,false,null,null);
    }
    void apply(MovementCommand command,long tick,boolean preciseArrival,boolean insideRoom,BlockPos door,Direction inward) {
        runtime.requireServer();var npc=runtime.entity();var level=(ServerLevel)npc.level();
        // An intentionally immobile entity is not a failed path. Keep weapon/aim authority alive.
        if(npc.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED)<=0){
            actions.stop("immobile");
            npc.getNavigation().stop();npc.getMoveControl().strafe(0,0);npc.setSprinting(false);
            recovery.clear();alternative=null;failedPoint=null;destination=null;mode=MovementCommand.Mode.HOLD;
            return;
        }
        // HOLD supplies speed zero; a committed ladder exit must retain its last walking speed.
        if(command.speed()>0)actionSpeed=command.speed();
        if(actions.active()){
            if(command.locomotion()==MovementCommand.Locomotion.RETREAT)actions.cancelSafely();
            else if(command.mode()==MovementCommand.Mode.NAVIGATE && command.destination()!=null && actions.goal()!=null && command.destination().minus(actions.goal()).lengthSquared()>36)actions.cancelSafely();
            if(actions.active()){
                actions.tick(tick,actionSpeed);
                checkpoint=npc.position();checkpointTick=tick;destination=null;
                if(actions.status()==ActionRoute.Status.FAILURE)fail(actions.goal(),tick);
                return;
            }
        }
        if(door!=null && command.mode()==MovementCommand.Mode.NAVIGATE && npc.onGround()) {
            if(actions.status()==ActionRoute.Status.SUCCESS && command.destination().equals(actions.goal()) &&
                    npc.position().distanceToSqr(vec(command.destination()))<.5) {
                // The crossing can finish between tactical updates. Hold the exit until
                // the building plan advances instead of walking back to the approach.
                halt();return;
            }
            npc.getNavigation().stop();destination=null;
            actions.startDoor(door,inward,vec(command.destination()),tick);
            actions.tick(tick,actionSpeed);
            if(actions.status()==ActionRoute.Status.FAILURE)fail(actions.goal(),tick);
            return;
        }
        if(command.locomotion()==MovementCommand.Locomotion.RETREAT && gait!=command.locomotion()) {
            recovery.clear();alternative=null;destination=null;
            // The replacement path may be budget-deferred; never keep walking the old peek meanwhile.
            npc.getNavigation().stop();checkpoint=npc.position();checkpointTick=tick;nextPath=tick;
        }
        gait=command.locomotion();
        if(recovery.expire(tick)) {npc.getNavigation().stop();destination=null;alternative=null;AiTelemetry.route(level,AiTelemetry.Route.EXHAUSTED);}
        boolean run=command.sprint() && npc.onGround() && !npc.horizontalCollision && destination!=null && !npc.getNavigation().isDone();
        // Slow for the last two metres; release native sprint before combat/ADS.
        if(destination!=null && npc.position().distanceToSqr(destination)<4) run=false;
        npc.setSprinting(runtime.operator().getProcessedSprintStatus(run));
        if(mode!=command.mode()) {
            npc.getNavigation().stop();npc.getMoveControl().strafe(0,0);mode=command.mode();destination=null;checkpoint=npc.position();checkpointTick=tick;
        }
        if(mode==MovementCommand.Mode.HOLD) {
            // Policy canceled the destination (e.g. a defend boundary). End only the episode;
            // destination-specific failure backoff and global path budgets remain in force.
            recovery.cancelEpisode();alternative=null;halt();return;
        }
        if(mode==MovementCommand.Mode.STRAFE) {
            forward=command.forward();sideways=command.sideways()*dev.zuma.tacticalnpc.config.ServerConfig.STRAFE.get();
            if(safeStrafe())npc.getMoveControl().strafe((float)forward,(float)sideways);
            else halt();
            return;
        }
        if(mode!=MovementCommand.Mode.NAVIGATE || command.destination()==null || !npc.onGround()) return;
        Vector3 requested=command.destination();
        if(recovery.status()==RouteRecovery.Status.RECOVERING || recovery.status()==RouteRecovery.Status.EXHAUSTED || recovery.rejected(requested,tick)) {
            if(alternative==null) {
                var before=recovery.status();alternative=recovery.alternative(vector(npc.position()),requested,tick);
                if(before!=RouteRecovery.Status.EXHAUSTED && recovery.status()==RouteRecovery.Status.EXHAUSTED) AiTelemetry.route(level,AiTelemetry.Route.EXHAUSTED);
            }
            if(alternative==null) {npc.getNavigation().stop();npc.setSprinting(false);return;}
            requested=alternative;
        }
        Vec3 point=standingSegment(vec(requested));
        var boundary=terrain.territory();
        if(point==null){
            if(!recovery.rejected(requested,tick) && tick>=nextPath){actions.start(vec(requested),tick);actions.tick(tick,actionSpeed);}
            return;
        }
        if(boundary==null?!terrain.withinOrder(point):!boundary.permitsStep(vector(npc.position()),vector(point))) {fail(requested,tick);return;}
        if(npc.position().distanceToSqr(point)<.5) {
            if(preciseArrival && alternative==null && npc.position().distanceToSqr(point)>=PRECISE_ARRIVAL_SQUARED) {
                // Finish the last fraction of a block after vanilla navigation reaches its wider tolerance.
                var sweep=npc.getBoundingBox().expandTowards(point.subtract(npc.position()));
                if(!level.noCollision(npc,sweep)) {fail(requested,tick);return;}
                npc.getNavigation().stop();
                npc.getMoveControl().setWantedPosition(point.x,point.y,point.z,command.speed());
                return;
            }
            if(alternative!=null) {AiTelemetry.route(level,AiTelemetry.Route.ARRIVED);recovery.accepted();alternative=null;failedPoint=null;}
            // A completed leg must release the previous native move/strafe input.
            // Keep external velocity intact: halt stops control, not knockback.
            halt();
            return;
        }
        if(insideRoom && alternative==null && clearRoomSegment(point)) {
            // The native path start node can still touch the open door after a crossing.
            npc.getNavigation().stop();destination=null;
            npc.getMoveControl().setWantedPosition(point.x,point.y,point.z,command.speed());
            return;
        }
        if(tick-checkpointTick>=20) {
            if(checkpoint!=null && npc.position().distanceToSqr(checkpoint)<.15 && !npc.getNavigation().isDone()) {fail(vector(point),tick);return;}
            checkpoint=npc.position();checkpointTick=tick;
        }
        if(tick<nextPath || destination!=null && destination.distanceToSqr(point)<=1 && !npc.getNavigation().isDone()) {
            npc.getNavigation().setSpeedModifier(command.speed());return;
        }
        boolean recovering=alternative!=null;
        if(!AiWorkBudget.of(level).path(npc.getUUID(),recovering?4:20)) return; // Deferred is not failure.
        nextPath=tick+(recovering?4:20);
        var path=npc.getNavigation().createPath(net.minecraft.core.BlockPos.containing(point),0);
        // A prohibited native detour is an immediate policy failure, not an interaction search.
        if(path!=null && path.canReach() && !terrain.withinOrderPath(path)){fail(vector(point),tick);return;}
        if(path!=null && path.canReach() && safePath(path)) {
            npc.getNavigation().moveTo(path,command.speed());destination=point;
            if(recovering) AiTelemetry.route(level,AiTelemetry.Route.ALTERNATIVE);
        } else {actions.start(point,tick);actions.tick(tick,actionSpeed);}
    }
    private void fail(Vector3 point,long tick) {
        runtime.entity().getNavigation().stop();runtime.entity().setSprinting(false);destination=null;failedPoint=point;alternative=null;
        recovery.fail(point,tick);nextPath=tick+4;
        AiWorkBudget.of((ServerLevel)runtime.entity().level()).pathFailed(runtime.entity().getUUID());
        AiTelemetry.route((ServerLevel)runtime.entity().level(),AiTelemetry.Route.FAILED);
    }
    public void stop(long tick) {runtime.requireServer();actions.stop("controller stopped");subject=null;apply(MovementCommand.hold(),tick);recovery.clear();alternative=null;failedPoint=null;}
    private boolean safePath(net.minecraft.world.level.pathfinder.Path path) {
        if(path.getNodeCount()>128 || !terrain.withinOrderPath(path)) return false;
        for(int i=0;i<path.getNodeCount();i++) {var node=path.getNode(i);if(terrain.safeStanding(new Vec3(node.x+.5,node.y,node.z+.5))==null) return false;}
        return true;
    }
    private boolean clearRoomSegment(Vec3 point) {
        var npc=runtime.entity();var from=npc.position();var delta=point.subtract(from);
        if(delta.lengthSqr()>6.25 || Math.abs(delta.y)>.05 || !VisibilitySensor.loadedSegment((ServerLevel)npc.level(),from,point))return false;
        for(int i=0;i<5;i++) {
            var support=terrain.safeStanding(from.lerp(point,i*.25));
            if(support==null || Math.abs(support.y-from.y)>.05)return false;
        }
        return npc.level().noCollision(npc,npc.getBoundingBox().expandTowards(delta));
    }
    /** Runs every controller tick, including activation/cadence deferrals. No path budget spent. */
    public void guardTerritory() {
        runtime.requireServer();if(actions.active()){
            actions.tick(runtime.entity().level().getGameTime(),actionSpeed);
            if(actions.status()==ActionRoute.Status.FAILURE)fail(actions.goal(),runtime.entity().level().getGameTime());
        }
        var boundary=terrain.territory();if(boundary==null)return;
        var npc=runtime.entity();var path=npc.getNavigation().getPath();
        if(path!=null && !path.isDone() && !terrain.withinOrderPath(path)) {halt();return;}
        if(mode==MovementCommand.Mode.STRAFE && !safeStrafe())halt();
    }
    private boolean safeStrafe() {
        var boundary=terrain.territory();if(boundary==null)return true;
        var npc=runtime.entity();double yaw=Math.toRadians(npc.getYRot());
        Vec3 direction=new Vec3(sideways*Math.cos(yaw)-forward*Math.sin(yaw),0,forward*Math.cos(yaw)+sideways*Math.sin(yaw));
        double length=direction.horizontalDistance();
        if(length<1e-7)return true;
        // Look ahead conservatively; clearance also reserves the body and arrival/coasting space.
        double step=npc.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED)*1.5+.15;
        Vec3 point=npc.position().add(direction.scale(step/length)).add(npc.getDeltaMovement().multiply(2,0,2));
        return boundary.permitsStep(vector(npc.position()),vector(point));
    }
    private void halt() {
        var npc=runtime.entity();npc.getNavigation().stop();npc.getMoveControl().strafe(0,0);
        npc.setSpeed(0);npc.setXxa(0);npc.setZza(0);npc.setSprinting(false);destination=null;
        // Do not erase external knockback velocity or classify a budget deferral as failure.
    }
    /** Keep defend return and free attack legs local to FOLLOW_RANGE and loaded terrain. */
    private Vec3 standingSegment(Vec3 requested) {
        var npc=runtime.entity();var boundary=terrain.territory();
        if(boundary==null && runtime.orderState().kind()!=OrderState.Kind.ASSAULT)return standingEndpoint(requested);
        Vec3 delta=requested.subtract(npc.position());double distance=delta.horizontalDistance();
        double limit=Math.max(1,Math.min(16,npc.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE)/2));
        if(distance<=limit)return standingEndpoint(requested);
        for(double leg=limit;leg>=1;leg/=2) {
            Vec3 guess=npc.position().add(delta.x*leg/distance,0,delta.z*leg/distance);
            Vec3 point=terrain.safeStanding(guess);
            if(point!=null && (boundary==null || boundary.permitsStep(vector(npc.position()),vector(point))))return point;
        }
        return null;
    }
    private Vec3 standingEndpoint(Vec3 requested){
        var point=terrain.safeStanding(requested);var npc=runtime.entity();
        // Observations are body aim points, not feet. On flat terrain a floating player's
        // known torso can be >1 block above any standing node. Try the current floor only
        // after the requested elevation fails, and only within one actor-height plus a step.
        if(point==null && requested.y>=npc.getY() && requested.y-npc.getY()<=npc.getBbHeight()+1)
            point=terrain.safeStanding(new Vec3(requested.x,npc.getY(),requested.z));
        return point;
    }
    private static Vector3 vector(Vec3 v) {return new Vector3(v.x,v.y,v.z);}
    private static Vec3 vec(Vector3 v) {return new Vec3(v.x(),v.y(),v.z());}
}
