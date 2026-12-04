package dev.zuma.tacticalnpc.combat;

import dev.zuma.tacticalnpc.config.ServerConfig;
import dev.zuma.tacticalnpc.core.ActionArbiter.WeaponAction;
import dev.zuma.tacticalnpc.core.AimCommand;
import dev.zuma.tacticalnpc.core.CombatDecision;
import dev.zuma.tacticalnpc.core.CombatSnapshot;
import dev.zuma.tacticalnpc.core.MovementCommand;
import dev.zuma.tacticalnpc.core.Observation;
import dev.zuma.tacticalnpc.core.OrderState;
import dev.zuma.tacticalnpc.core.TacticalIntent;
import dev.zuma.tacticalnpc.runtime.NpcRuntimeAdapter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.phys.Vec3;

import static dev.zuma.tacticalnpc.combat.ActionGeometry.*;
import static dev.zuma.tacticalnpc.combat.VisibilitySensor.Los.*;

/** Samples local, visible building entrances and holds a defensible position inside. */
final class BuildingDefense {
    private static final int SEARCH_RADIUS = 8;
    private static final int SEARCH_BATCH = 6;
    private static final int ENTRY_TICKS = 160;
    private static final int HOLD_BEFORE_PEEK = 24;
    private static final int PEEK_TICKS = 24;
    private static final List<BlockPos> OFFSETS = offsets();

    private record Room(BlockPos portal, Direction inward, boolean door, Vec3 approach, Vec3 inside,
                        Vec3 cover, Vec3 peek, Vec3 entrance, Vec3 exterior) {}
    private enum Phase { APPROACH, CROSS, INTERIOR, ENTER, HOLD, PEEK }

    private final ActionGeometry geometry;
    private final MovementExecutor movement;
    private BlockPos searchOrigin;
    private int cursor;
    private long nextScan, nextCheck, expires, phaseSince, peekArrivedAt;
    private BlockPos previousPortal;
    private long revisitAt;
    private Room room;
    private Phase phase;
    private Vec3 lastThreat;

    BuildingDefense(NpcRuntimeAdapter runtime, MovementExecutor movement) {
        geometry = new ActionGeometry(runtime);
        this.movement = movement;
    }

    boolean active() { return room != null; }
    boolean precisePeek() { return room != null && phase == Phase.PEEK; }
    boolean insideRoom() { return room != null && phase != Phase.APPROACH && phase != Phase.CROSS; }
    BlockPos crossingDoor(MovementCommand command) {
        return room != null && phase == Phase.CROSS && room.door() && vector(room.inside()).equals(command.destination())
                ? room.portal() : null;
    }
    Direction inward() { return room == null ? null : room.inward(); }

    boolean consider(Observation contact, long tick) {
        if (room != null || contact != null && !contact.visible() || tick < nextScan) return false;
        var npc = geometry.runtime.entity();
        var order = geometry.runtime.orderState().kind();
        if (order != OrderState.Kind.ASSAULT && order != OrderState.Kind.DEFEND_AREA) return false;
        var position = npc.blockPosition();
        if (!geometry.loaded(position)) return false;
        if (searchOrigin == null || searchOrigin.distSqr(position) > 25) {
            searchOrigin = position;
            cursor = 0;
        }
        nextScan = tick + 2;
        var budget = AiWorkBudget.of(geometry.level);
        Vec3 threat=contact==null?null:vec(contact.position());
        int batch=contact==null?SEARCH_BATCH:4;
        for (int count = 0; count < batch && cursor < OFFSETS.size(); count++) {
            if (!budget.candidate(npc.getUUID())) break;
            var column = searchOrigin.offset(OFFSETS.get(cursor));
            for(int dy=-1;dy<=1;dy++) {
                var portal=new BlockPos(column.getX(), position.getY()+dy, column.getZ());
                if(portal.distSqr(position)>SEARCH_RADIUS*SEARCH_RADIUS)continue;
                if(tick<revisitAt && portal.equals(previousPortal))continue;
                if(inspect(portal,threat,tick))return false;
                if(room!=null) {
                    setPhase(Phase.APPROACH,tick);
                    lastThreat=threat;
                    expires=tick+ENTRY_TICKS;
                    nextCheck=tick+16;
                    return true;
                }
            }
            cursor++;
        }
        if (cursor == OFFSETS.size()) {
            cursor = 0;
            nextScan = tick + 40;
        }
        return false;
    }

    /** Returns true when a ray has been deferred and this candidate should be revisited. */
    private boolean inspect(BlockPos portal, Vec3 threat,long tick) {
        if(!geometry.loaded(portal))return false;
        var npc = geometry.runtime.entity();
        var state=geometry.level.getBlockState(portal);
        Vec3 towardDoor=center(portal).subtract(npc.position());
        if(state.getBlock() instanceof DoorBlock) {
            if(!RouteInteractions.VANILLA.supports(geometry.level,portal))return false;
            Direction inward=state.getValue(DoorBlock.FACING);
            if(towardDoor.x*inward.getStepX()+towardDoor.z*inward.getStepZ()<0)inward=inward.getOpposite();
            return inspectEntry(portal,inward,true,threat,tick);
        }
        if(!state.isAir() || !geometry.level.getBlockState(portal.above()).isAir())return false;
        Direction x=towardDoor.x>=0?Direction.EAST:Direction.WEST;
        Direction z=towardDoor.z>=0?Direction.SOUTH:Direction.NORTH;
        Direction primary=Math.abs(towardDoor.x)>=Math.abs(towardDoor.z)?x:z;
        Direction secondary=primary==x?z:x;
        for(var inward:List.of(primary,secondary)) {
            if(openFrame(portal,inward) && inspectEntry(portal,inward,false,threat,tick))return true;
            if(room!=null)return false;
        }
        return false;
    }

    private boolean inspectEntry(BlockPos door,Direction inward,boolean nativeDoor,Vec3 threat,long tick) {
        var npc=geometry.runtime.entity();
        var approachBlock = door.relative(inward.getOpposite());
        var approach = geometry.standing(approachBlock);
        var inside = geometry.standing(door.relative(inward));
        var peek = geometry.standing(door.relative(inward, 2));
        BlockPos exteriorBlock=door.relative(inward.getOpposite(),2);
        Vec3 exterior=approach;
        if(roofed(approachBlock))exterior=roofed(exteriorBlock)?null:geometry.standing(exteriorBlock);
        if (exterior == null || approach == null || inside == null || peek == null ||
                !roofed(BlockPos.containing(inside)) || !roofed(BlockPos.containing(peek)) ||
                !geometry.permits(npc.position(), approach) || !geometry.permits(approach, inside) || !geometry.permits(inside, peek)) return false;

        var entrance = center(door).add(0, npc.getEyeHeight(), 0);
        Vec3 outerFace = entrance.add(-inward.getStepX() * .55, 0, -inward.getStepZ() * .55);
        var sight = NpcSightRay.trace(npc, npc.getEyePosition(), outerFace, false).los();
        if (sight != CLEAR) return sight == DEFERRED;

        Vec3 outsideView=exterior.add(-2*inward.getStepX(),npc.getEyeHeight(),-2*inward.getStepZ());
        for (Direction side : List.of(inward.getClockWise(), inward.getCounterClockWise())) {
            Vec3 previous=peek;
            for(int width=1;width<=2;width++) {
                BlockPos corner=BlockPos.containing(peek).relative(side,width);
                var cover=geometry.standing(corner);
                if(cover==null || !roofed(corner) || !geometry.permits(previous,cover))break;
                previous=cover;
                var protection=protection(cover,threat==null?outsideView:threat,door);
                if(protection==DEFERRED)return true;
                if(protection==BLOCKED && reserve(cover,tick)) {
                    room=new Room(door,inward,nativeDoor,approach,inside,cover,peek,entrance,outsideView);
                    return false;
                }
            }
        }
        return false;
    }

    private boolean openFrame(BlockPos portal,Direction inward){
        if(!lintel(portal) || geometry.standing(portal)==null)return false;
        var side=inward.getClockWise();
        return frameEdge(portal,side) && frameEdge(portal,side.getOpposite());
    }

    private boolean lintel(BlockPos portal) {
        if(!geometry.loaded(portal))return false;
        BlockPos lintel=portal.above(2);
        return geometry.level.getBlockState(lintel).isFaceSturdy(geometry.level,lintel,Direction.DOWN);
    }

    private boolean frameEdge(BlockPos portal,Direction side) {
        var adjacent=portal.relative(side);
        return jamb(adjacent,side.getOpposite()) || lintel(adjacent) && geometry.standing(adjacent)!=null &&
                jamb(adjacent.relative(side),side.getOpposite());
    }

    private boolean jamb(BlockPos feet,Direction face){
        return geometry.loaded(feet) && geometry.level.getBlockState(feet).isFaceSturdy(geometry.level,feet,face) &&
                geometry.level.getBlockState(feet.above()).isFaceSturdy(geometry.level,feet.above(),face);
    }

    private boolean reserve(Vec3 point,long tick){
        var runtime=geometry.runtime;
        return runtime.squadId()==null || SquadRuntime.of(geometry.level).claim(runtime.squadId(),runtime.entity().getUUID(),vector(point),tick);
    }

    CombatDecision plan(CombatSnapshot snapshot, CombatDecision ordered, CombatDecision combat, boolean enabled) {
        if (room == null) return ordered;
        long tick = snapshot.self().frame().tick();
        boolean visible = snapshot.targetVisible();
        if (!enabled || ordered.intent() == TacticalIntent.RETREAT || tick > expires || movement.blocked(tick) ||
                !roomStillUsable() || !reserve(room.cover(),tick)) {
            abandon(tick);
            return ordered;
        }
        if(visible){
            lastThreat=vec(snapshot.observation().position());
            if(phase==Phase.HOLD || phase==Phase.PEEK)expires=tick+ServerConfig.BUILDING_HOLD.get();
        }
        if (tick >= nextCheck) {
            var protection = protection(room.cover(),lastThreat==null?room.exterior():lastThreat,room.portal());
            if (protection == CLEAR) {
                abandon(tick);
                return ordered;
            }
            nextCheck = tick + (protection == DEFERRED ? 4 : 16);
        }
        if(phase==Phase.APPROACH && arrived(room.approach()))setPhase(Phase.CROSS,tick);
        if(phase==Phase.CROSS && arrived(room.inside()) && !movement.actionActive())setPhase(Phase.INTERIOR,tick);
        if(phase==Phase.INTERIOR && arrived(room.peek()))setPhase(Phase.ENTER,tick);
        if (phase == Phase.ENTER && arrived(room.cover())) {
            setPhase(lastThreat==null?Phase.PEEK:Phase.HOLD,tick);
            expires=tick+ServerConfig.BUILDING_HOLD.get();
        }
        if(phase==Phase.APPROACH || phase==Phase.CROSS) {
            return decision(ordered,TacticalIntent.TAKE_COVER,"enter building",phase==Phase.APPROACH?room.approach():room.inside(),
                    MovementCommand.Locomotion.RELOCATION,WeaponAction.NONE,false,doorway());
        }
        if (phase == Phase.INTERIOR || phase == Phase.ENTER) {
            return decision(ordered,TacticalIntent.TAKE_COVER,"enter building",phase==Phase.INTERIOR?room.peek():room.cover(),
                    MovementCommand.Locomotion.WALK,WeaponAction.NONE,false,AimCommand.none());
        }

        var weapon = combat.weaponAction();
        boolean maintenance = weapon == WeaponAction.RELOAD || weapon == WeaponAction.BOLT;
        boolean weaponBusy=snapshot.weapon().supported() && snapshot.weapon().busy();
        if (phase == Phase.PEEK && (maintenance || weaponBusy ||
                lastThreat!=null && peekArrivedAt >= 0 && tick - peekArrivedAt >= PEEK_TICKS)) setPhase(Phase.HOLD, tick);
        if (phase == Phase.HOLD && arrived(room.cover()) && !maintenance && !weaponBusy &&
                (lastThreat==null || snapshot.weapon().rounds()>0) && tick - phaseSince >= HOLD_BEFORE_PEEK) setPhase(Phase.PEEK, tick);

        if (phase == Phase.PEEK) {
            var npc = geometry.runtime.entity();
            boolean atPeek = npc.onGround() && npc.position().distanceToSqr(room.peek()) < MovementExecutor.PRECISE_ARRIVAL_SQUARED;
            if (atPeek && peekArrivedAt < 0) peekArrivedAt = tick;
            boolean fire = atPeek && visible && combat.firePermitted();
            AimCommand aim = visible ? combat.aim() : doorway();
            return decision(ordered, TacticalIntent.PEEK, "watch building entrance", atPeek ? null : room.peek(),
                    MovementCommand.Locomotion.PEEK, fire ? WeaponAction.SHOOT : WeaponAction.NONE, fire, aim);
        }
        boolean atCover = arrived(room.cover());
        return decision(ordered, TacticalIntent.HOLD, "hold inside building", atCover ? null : room.cover(),
                MovementCommand.Locomotion.WALK, atCover && maintenance ? weapon : WeaponAction.NONE, false, doorway());
    }

    private boolean roomStillUsable() {
        var portal=room.portal();var inward=room.inward();
        if(!geometry.loaded(portal) || !usable(room.cover()) || !usable(room.peek()))return false;
        boolean sameDoor=RouteInteractions.VANILLA.supports(geometry.level,portal) &&
                geometry.level.getBlockState(portal).getValue(DoorBlock.FACING).getAxis()==inward.getAxis();
        if(room.door()?!sameDoor:!openFrame(portal,inward))return false;
        Vec3 outside=geometry.standing(portal.relative(inward.getOpposite())),inside=geometry.standing(portal.relative(inward));
        return outside!=null && inside!=null && geometry.permits(outside,inside);
    }

    private boolean usable(Vec3 point) {
        var block = BlockPos.containing(point);
        return geometry.standing(block) != null && roofed(block) && geometry.terrain.withinOrder(point);
    }

    private boolean roofed(BlockPos feet) {
        if(!geometry.loaded(feet))return false;
        for (int height = 2; height <= 4; height++) {
            BlockPos roof = feet.above(height);
            if (geometry.level.getBlockState(roof).isFaceSturdy(geometry.level, roof, Direction.DOWN)) return true;
        }
        return false;
    }

    private VisibilitySensor.Los protection(Vec3 cover, Vec3 threat, BlockPos door) {
        var npc = geometry.runtime.entity();
        var eyes = coverRay(cover.add(0, npc.getEyeHeight(), 0), threat, door);
        return eyes == BLOCKED ? coverRay(cover.add(0, .8, 0), threat, door) : eyes;
    }

    private VisibilitySensor.Los coverRay(Vec3 start, Vec3 threat, BlockPos door) {
        var ray = NpcSightRay.trace(geometry.runtime.entity(), start, threat, false);
        if (door.equals(ray.block()) || door.above().equals(ray.block())) return CLEAR;
        return ray.los();
    }

    private boolean arrived(Vec3 point) {
        var npc = geometry.runtime.entity();
        return npc.onGround() && npc.position().distanceToSqr(point) < .5;
    }

    private AimCommand doorway() { return new AimCommand(AimCommand.Mode.SEARCH, vector(room.entrance())); }

    private void setPhase(Phase next, long tick) {
        phase = next;
        phaseSince = tick;
        peekArrivedAt = -1;
        movement.tacticalLegChanged();
    }

    private static CombatDecision decision(CombatDecision base, TacticalIntent intent, String reason, Vec3 point,
            MovementCommand.Locomotion gait, WeaponAction weapon, boolean fire, AimCommand aim) {
        var move = point == null ? MovementCommand.hold() : MovementCommand.navigate(vector(point), gait);
        return new CombatDecision(intent, fire, reason, weapon, move, aim, base.frame(), base.expires());
    }

    private void abandon(long tick) {
        var portal=room.portal();
        clear();
        previousPortal=portal;
        revisitAt=tick+ServerConfig.BUILDING_HOLD.get();
        nextScan = tick + 80;
        movement.tacticalLegChanged();
    }

    void clear() {
        if(room!=null && geometry.runtime.squadId()!=null)SquadRuntime.of(geometry.level).releaseClaims(geometry.runtime.entity().getUUID());
        room = null;
        lastThreat=null;
        searchOrigin = null;
        cursor = 0;
        nextScan = 0;
        previousPortal=null;
        revisitAt=0;
    }

    private static List<BlockPos> offsets() {
        var result = new ArrayList<BlockPos>();
        for (int x = -SEARCH_RADIUS; x <= SEARCH_RADIUS; x++) {
            for (int z = -SEARCH_RADIUS; z <= SEARCH_RADIUS; z++) {
                if (x * x + z * z <= SEARCH_RADIUS * SEARCH_RADIUS) result.add(new BlockPos(x, 0, z));
            }
        }
        result.sort(Comparator.comparingDouble(BlockPos.ZERO::distSqr));
        return List.copyOf(result);
    }
}
