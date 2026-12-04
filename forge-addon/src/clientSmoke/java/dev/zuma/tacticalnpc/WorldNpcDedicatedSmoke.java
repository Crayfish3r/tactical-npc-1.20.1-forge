package dev.zuma.tacticalnpc;

import com.tacz.guns.api.item.gun.FireMode;
import dev.zuma.tacticalnpc.api.SpawnMemberSpec;
import dev.zuma.tacticalnpc.api.TacticalNpcWorldApi;
import dev.zuma.tacticalnpc.api.WorldNpcSpawnRequest;
import dev.zuma.tacticalnpc.core.NpcDifficulty;
import dev.zuma.tacticalnpc.core.OrderState;
import dev.zuma.tacticalnpc.entity.NpcEntities;
import dev.zuma.tacticalnpc.entity.TacticalNpcEntity;
import dev.zuma.tacticalnpc.runtime.NpcTeams;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

/** Enabled only for the isolated ordinary dedicated-server fixture. */
@Mod.EventBusSubscriber(modid = TacticalNpcAiMod.ID)
public final class WorldNpcDedicatedSmoke {
    static final String MARKER = "world-npc-smoke";
    static final ResourceLocation SKIN = new ResourceLocation("utopia:textures/entity/npc/street_bandit.png");
    static final ResourceLocation MISSING = new ResourceLocation("utopia:textures/entity/npc/fixture_missing.png");
    private static final String TEAM = "dedicated-smoke-bandits";
    private static final ChunkPos REMOTE = new ChunkPos(256, 256);
    private static final Vec3 REMOTE_FEET = new Vec3(4104.5, 101, 4104.5);
    private static int stage, start;
    private static TacticalNpcEntity gone;
    private static UUID control, restartNpc;
    private static Vec3 viewpoint;

    static boolean enabled(MinecraftServer server) {
        return Files.exists(server.getServerDirectory().toPath().resolve(MARKER));
    }

    @SubscribeEvent public static void start(ServerStartedEvent event) throws IOException {
        var server = event.getServer();
        if (!enabled(server)) return;
        var level = server.overworld();
        level.getGameRules().getRule(net.minecraft.world.level.GameRules.RULE_DOMOBSPAWNING).set(false, server);
        level.setDayTime(6000);
        start = server.getTickCount();
        if (!server.isDedicatedServer()) {
            prepareClientScene(level, 120);
            return;
        }
        var ids = server.getServerDirectory().toPath().resolve("world-npc-ids.txt");
        if (Files.exists(ids)) {
            var saved = Files.readAllLines(ids);
            control = UUID.fromString(saved.get(0));
            restartNpc = UUID.fromString(saved.get(1));
            stage = 4;
            require(level.getForcedChunks().contains(REMOTE.toLong()), "fixture ticket persisted");
            return;
        }
        level.setChunkForced(REMOTE.x, REMOTE.z, true);
        stage = 1;
    }

    @SubscribeEvent public static void tick(TickEvent.ServerTickEvent event) throws IOException {
        if (event.phase != TickEvent.Phase.END || stage < 1 || stage > 4) return;
        var server = event.getServer();
        var level = server.overworld();
        int elapsed = server.getTickCount() - start;
        require(elapsed < 1800, "wait timed out at stage " + stage);
        boolean loaded = level.getChunkSource().getChunkNow(REMOTE.x, REMOTE.z) != null
                && level.areEntitiesLoaded(REMOTE.toLong()) && level.shouldTickBlocksAt(REMOTE.toLong());
        if (stage == 1 && loaded) {
            platform(level, REMOTE_FEET);
            gone = managed(level, REMOTE_FEET, SKIN);
            control = manual(level, REMOTE_FEET.add(2, 0, 0), SKIN, "world_npc_control").getUUID();
            level.setChunkForced(REMOTE.x, REMOTE.z, false);
            stage = 2;
        } else if (stage == 2 && gone.isRemoved() && level.getChunkSource().getChunkNow(REMOTE.x, REMOTE.z) == null) {
            require(gone.getRemovalReason() == net.minecraft.world.entity.Entity.RemovalReason.UNLOADED_TO_CHUNK, "native chunk unload");
            require(level.getEntity(gone.getUUID()) == null, "unloaded NPC unavailable");
            TacticalNpcAiMod.LOGGER.info("WORLD_NPC_SMOKE_UNLOADED uuid={}", gone.getUUID());
            level.setChunkForced(REMOTE.x, REMOTE.z, true);
            stage = 3;
        } else if (stage == 3 && loaded && level.getEntity(control) instanceof TacticalNpcEntity normal) {
            require(SKIN.equals(normal.textureOverride()) && level.getEntity(gone.getUUID()) == null, "reloaded manual control and expired encounter absent");
            require(level.getScoreboard().getPlayersTeam(gone.getScoreboardName()) == null, "unloaded encounter membership cleaned");
            restartNpc = managed(level, REMOTE_FEET, SKIN).getUUID();
            Files.write(server.getServerDirectory().toPath().resolve("world-npc-ids.txt"), List.of(control.toString(), restartNpc.toString()));
            TacticalNpcAiMod.LOGGER.info("WORLD_NPC_SMOKE_RELOAD_PASS manual={} expired={} restartFixture={}", control, gone.getUUID(), restartNpc);

            prepareClientScene(level, 101);
            stage = 5;
        } else if (stage == 4 && loaded && level.getEntity(control) instanceof TacticalNpcEntity normal) {
            require(SKIN.equals(normal.textureOverride()) && level.getEntity(restartNpc) == null, "restart preserves only manual control with skin");
            require(level.getScoreboard().getPlayersTeam(restartNpc.toString()) == null, "stale team membership swept on native admission");
            stage = 5;
            TacticalNpcAiMod.LOGGER.info("WORLD_NPC_SMOKE_RESTART_PASS manual={} expired={}", control, restartNpc);
        }
    }

    @SubscribeEvent public static void login(PlayerEvent.PlayerLoggedInEvent event) {
        if (viewpoint == null || !(event.getEntity() instanceof ServerPlayer player) || !enabled(player.server)) return;
        player.setGameMode(GameType.CREATIVE);
        player.teleportTo(player.server.overworld(), viewpoint.x, viewpoint.y, viewpoint.z, 180, 0);
    }

    private static void prepareClientScene(ServerLevel level, int y) {
        var spawn = level.getSharedSpawnPos();
        viewpoint = new Vec3(spawn.getX() + .5, y, spawn.getZ() + .5);
        platform(level, viewpoint.add(0, 0, -3));
        var actor = managed(level, viewpoint.add(-1, 0, -5), SKIN);
        actor.setCustomName(Component.literal("world_npc_external_skin"));
        actor.enterNeutral();
        manual(level, viewpoint.add(1, 0, -5), MISSING, "world_npc_missing_skin");
        require(level.getServer().getPlayerList().getPlayerCount() == 0, "actors must precede the client connection");
        TacticalNpcAiMod.LOGGER.info("WORLD_NPC_SMOKE_CLIENT_READY lateTracked={}", actor.getUUID());
    }

    private static TacticalNpcEntity managed(ServerLevel level, Vec3 point, ResourceLocation texture) {
        var spec = new SpawnMemberSpec(new ResourceLocation("tacz:glock_17"), TacticalNpcEntity.AmmoPolicy.FINITE,
                7, OrderState.Kind.DEFEND_AREA, 6, NpcDifficulty.DEFAULT);
        var result = TacticalNpcWorldApi.spawn(new WorldNpcSpawnRequest(level, point, 0, 0, spec, FireMode.SEMI,
                TEAM, texture, UUID.randomUUID(), point::equals, player -> false, false, true));
        require(result.success(), result.diagnostic());
        return (TacticalNpcEntity) level.getEntity(result.npcId());
    }

    private static TacticalNpcEntity manual(ServerLevel level, Vec3 point, ResourceLocation texture, String label) {
        var npc = NpcEntities.NPC.get().create(level);
        npc.moveTo(point.x, point.y, point.z, 0, 0);
        npc.setTextureOverride(texture);
        require(level.addFreshEntity(npc), "manual control admitted");
        NpcTeams.assign(npc, "2");
        npc.setCustomName(Component.literal(label));
        return npc;
    }

    private static void platform(ServerLevel level, Vec3 point) {
        var center = BlockPos.containing(point);
        for (int x = -4; x <= 4; x++) for (int z = -4; z <= 4; z++) {
            level.setBlockAndUpdate(center.offset(x, -1, z), Blocks.STONE.defaultBlockState());
            for (int y = 0; y < 4; y++) level.setBlockAndUpdate(center.offset(x, y, z), Blocks.AIR.defaultBlockState());
        }
    }

    private static void require(boolean passed, String message) {
        if (!passed) throw new IllegalStateException(message);
    }
}
