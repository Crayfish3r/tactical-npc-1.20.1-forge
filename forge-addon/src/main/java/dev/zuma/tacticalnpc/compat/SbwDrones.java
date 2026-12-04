package dev.zuma.tacticalnpc.compat;

import dev.zuma.tacticalnpc.TacticalNpcAiMod;
import dev.zuma.tacticalnpc.combat.CombatTargets;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.registries.ForgeRegistries;

/** Optional SBW 0.8.9-final boundary. The per-level index contains only loaded drone IDs. */
@Mod.EventBusSubscriber(modid=TacticalNpcAiMod.ID)
public final class SbwDrones {
    private static final ResourceLocation DRONE=new ResourceLocation("superbwarfare","drone");
    private static final Map<ServerLevel,Index> LEVELS=new WeakHashMap<>();
    private record Backend(Class<? extends Entity> type,Method pilot,Method health) {}
    private static Backend backend;

    private static final class Index {
        final ArrayList<UUID> ids=new ArrayList<>();
        final Map<UUID,Integer> slots=new HashMap<>();
        void add(UUID id) { if(slots.putIfAbsent(id,ids.size())==null)ids.add(id); }
        void remove(UUID id) {
            Integer slot=slots.remove(id);
            if(slot==null)return;
            UUID last=ids.remove(ids.size()-1);
            if(slot<ids.size()){ids.set(slot,last);slots.put(last,slot);}
        }
    }

    private SbwDrones() {}

    public static void initialize() {
        var mod=ModList.get().getModContainerById("superbwarfare").orElse(null);
        if(mod==null || !mod.getModInfo().getVersion().toString().equals("0.8.9"))return;
        try {
            var type=Class.forName("com.atsuishio.superbwarfare.entity.vehicle.DroneEntity",false,
                    mod.getMod().getClass().getClassLoader()).asSubclass(Entity.class);
            var pilot=type.getMethod("getController");var health=type.getMethod("getHealth");
            if(pilot.getReturnType()!=Entity.class || health.getReturnType()!=float.class || !ForgeRegistries.ENTITY_TYPES.containsKey(DRONE))
                throw new IllegalStateException("SBW drone signatures or registry changed");
            backend=new Backend(type,pilot,health);
            TacticalNpcAiMod.LOGGER.info("Verified SBW 0.8.9 drone registry and pilot API");
        } catch(ReflectiveOperationException | RuntimeException | LinkageError ex) {
            TacticalNpcAiMod.LOGGER.warn("NPC drone targeting disabled because SBW API verification failed",ex);
        }
    }

    @SubscribeEvent(priority=EventPriority.LOWEST)
    public static void loaded(EntityJoinLevelEvent event) {
        if(event.getLevel() instanceof ServerLevel level && DRONE.equals(ForgeRegistries.ENTITY_TYPES.getKey(event.getEntity().getType())))
            LEVELS.computeIfAbsent(level,key->new Index()).add(event.getEntity().getUUID());
    }

    @SubscribeEvent
    public static void removed(EntityLeaveLevelEvent event) {
        if(event.getLevel() instanceof ServerLevel level && DRONE.equals(ForgeRegistries.ENTITY_TYPES.getKey(event.getEntity().getType()))) {
            var index=LEVELS.get(level);
            if(index!=null)index.remove(event.getEntity().getUUID());
        }
    }

    @SubscribeEvent
    public static void unloaded(LevelEvent.Unload event) {
        if(event.getLevel() instanceof ServerLevel level)LEVELS.remove(level);
    }

    public static boolean isDrone(Entity entity) {
        return entity!=null && backend!=null && entity.getClass()==backend.type();
    }

    public static int count(ServerLevel level) {
        var index=backend==null?null:LEVELS.get(level);
        return index==null?0:index.ids.size();
    }

    public static Entity at(ServerLevel level,int index) { return level.getEntity(LEVELS.get(level).ids.get(index)); }

    public static Player pilot(Entity drone) {
        var api=backend;
        if(api==null || !isDrone(drone) || drone.isRemoved())return null;
        try {
            if((float)api.health().invoke(drone)<=0)return null;
            return api.pilot().invoke(drone) instanceof Player player && player.level()==drone.level()?player:null;
        } catch(ReflectiveOperationException | RuntimeException | LinkageError ex) {
            backend=null;
            TacticalNpcAiMod.LOGGER.warn("NPC drone targeting disabled during SBW pilot lookup",ex);
            return null;
        }
    }

    public static boolean hostile(PathfinderMob npc,Entity drone) {
        return drone!=null && drone.level()==npc.level() && CombatTargets.eligible(npc,pilot(drone));
    }
}
