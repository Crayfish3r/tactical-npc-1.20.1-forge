package dev.zuma.tacticalnpc.api;

import com.tacz.guns.api.item.gun.FireMode;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * One temporary independent NPC. Both callbacks run on the server thread and must
 * be fast and side-effect free, including no chunk loads. A failing callback denies permission.
 * The position check receives the selected safe feet position immediately before admission.
 */
public record WorldNpcSpawnRequest(ServerLevel level, Vec3 origin, float yaw, float pitch,
                                   SpawnMemberSpec loadout, @Nullable FireMode fireMode,
                                   String team, @Nullable ResourceLocation texture,
                                   UUID encounterId, Predicate<Vec3> canSpawnAt,
                                   Predicate<ServerPlayer> canAttackPlayer,
                                   boolean grenadesEnabled, boolean suppressEquipmentDrops) {
    public WorldNpcSpawnRequest {
        Objects.requireNonNull(level);
        Objects.requireNonNull(origin);
        Objects.requireNonNull(loadout);
        Objects.requireNonNull(team);
        Objects.requireNonNull(encounterId);
        Objects.requireNonNull(canSpawnAt);
        Objects.requireNonNull(canAttackPlayer);
    }
}
