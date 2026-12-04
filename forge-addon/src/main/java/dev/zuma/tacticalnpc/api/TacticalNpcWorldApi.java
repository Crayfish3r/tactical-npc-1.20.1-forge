package dev.zuma.tacticalnpc.api;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import dev.zuma.tacticalnpc.entity.TacticalNpcEntity;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;

/** Server-thread entry points for temporary open-world encounters. */
public final class TacticalNpcWorldApi {
    private TacticalNpcWorldApi() {}

    public static WorldNpcSpawnResult spawn(WorldNpcSpawnRequest request) {
        return NpcSpawnService.spawnWorld(Objects.requireNonNull(request));
    }

    /** Discards this encounter's loaded NPC without invoking death or generating loot. */
    public static boolean remove(ServerLevel level, UUID encounterId, UUID npcId) {
        NpcSpawnService.requireServer(level);
        Objects.requireNonNull(encounterId);
        if (!(level.getEntity(Objects.requireNonNull(npcId)) instanceof TacticalNpcEntity npc)
                || !isOwnedBy(npc, encounterId)) return false;
        npc.discard();
        return true;
    }

    /** Also usable with the dying entity from Forge's LivingDeathEvent. */
    public static boolean isOwnedBy(LivingEntity entity, UUID encounterId) {
        Objects.requireNonNull(encounterId);
        return entity instanceof TacticalNpcEntity npc && encounterId.equals(npc.encounterId());
    }

    public record EquippedWeapon(ItemStack stack, ResourceLocation ammoId) {}

    /** Snapshot of the actual hand stack, including its current TaCZ NBT. Read during LivingDeathEvent. */
    public static Optional<EquippedWeapon> equippedWeapon(LivingEntity entity, UUID encounterId) {
        if (!(entity.level() instanceof ServerLevel level)) throw new IllegalStateException("NPC weapon snapshot requires a server level");
        NpcSpawnService.requireServer(level);
        if (!isOwnedBy(entity, encounterId)) return Optional.empty();
        var stack = entity.getMainHandItem();
        var gun = IGun.getIGunOrNull(stack);
        if (gun == null) return Optional.empty();
        return TimelessAPI.getCommonGunIndex(gun.getGunId(stack))
                .map(index -> new EquippedWeapon(stack.copy(), index.getGunData().getAmmoId()));
    }
}
