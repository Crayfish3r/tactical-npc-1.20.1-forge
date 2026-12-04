package dev.zuma.tacticalnpc;

import com.mojang.authlib.GameProfile;
import com.tacz.guns.api.event.common.EntityHurtByGunEvent;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.gun.FireMode;
import com.tacz.guns.entity.EntityKineticBullet;
import dev.zuma.tacticalnpc.api.SpawnMemberSpec;
import dev.zuma.tacticalnpc.api.TacticalNpcWorldApi;
import dev.zuma.tacticalnpc.api.WorldNpcSpawnRequest;
import dev.zuma.tacticalnpc.api.WorldNpcSpawnResult;
import dev.zuma.tacticalnpc.combat.CombatTargets;
import dev.zuma.tacticalnpc.compat.SbwGrenades;
import dev.zuma.tacticalnpc.core.NpcDifficulty;
import dev.zuma.tacticalnpc.core.OrderState;
import dev.zuma.tacticalnpc.entity.NpcEntities;
import dev.zuma.tacticalnpc.entity.TacticalNpcEntity;
import dev.zuma.tacticalnpc.runtime.NpcTeams;
import dev.zuma.tacticalnpc.runtime.RuntimeRegistry;
import io.netty.buffer.Unpooled;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.LogicalSide;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.apache.commons.lang3.tuple.Pair;

@PrefixGameTestTemplate(false)
public final class WorldNpcApiTests {
    private static final ResourceLocation SKIN = new ResourceLocation("utopia:textures/entity/npc/street_bandit.png");

    @GameTest(templateNamespace = TacticalNpcAiMod.ID, template = "wide_arena", batch = "world-npc-01-placement")
    public static void validatesActualPositionBeforeAdmission(GameTestHelper h) {
        setup(h);
        h.runAtTickTime(5, () -> {
            var level = h.getLevel();
            UUID encounter = UUID.randomUUID();
            int loaded = level.getChunkSource().getLoadedChunksCount();
            var remote = request(h, encounter, "glock_17", FireMode.SEMI, new Vec3(20000000, 80, 20000000),
                    at -> { throw new AssertionError("unloaded origin reached guard"); }, p -> false);
            var result = TacticalNpcWorldApi.spawn(remote);
            h.assertTrue(result.status() == WorldNpcSpawnResult.Status.NO_SPACE && result.npcId() == null
                    && loaded == level.getChunkSource().getLoadedChunksCount()
                    && level.getChunkSource().getChunkNow(1250000, 1250000) == null, "unloaded origin must not load a chunk");

            var origin = at(h, 32, 32);
            h.setBlock(new BlockPos(32, 1, 32), Blocks.MAGMA_BLOCK);
            var checked = new AtomicReference<Vec3>();
            var admitted = new AtomicBoolean();
            Consumer<EntityJoinLevelEvent> probe = e -> {
                if (e.getEntity() instanceof TacticalNpcEntity npc && encounter.equals(npc.encounterId()))
                    admitted.set(true);
            };
            MinecraftForge.EVENT_BUS.addListener(probe);
            try {
                var denied = TacticalNpcWorldApi.spawn(request(h, encounter, "glock_17", FireMode.SEMI, origin,
                        point -> { checked.set(point); return origin.equals(point); }, p -> false));
                h.assertTrue(denied.status() == WorldNpcSpawnResult.Status.POSITION_DENIED && denied.npcId() == null
                        && checked.get() != null && !origin.equals(checked.get()) && !admitted.get()
                        && level.getScoreboard().getPlayerTeam("world-bandits") == null, "guard rejects relocated entity before admission");
                var npc = spawn(h, request(h, encounter, "glock_17", null, origin, checked.get()::equals, p -> false));
                h.assertTrue(admitted.get() && npc.position().equals(checked.get()), "admitted position is the one accepted by the guard");
                h.assertTrue(TacticalNpcWorldApi.remove(level, encounter, npc.getUUID()), "cleanup by encounter ID");
            } finally {
                MinecraftForge.EVENT_BUS.unregister(probe);
            }
            h.succeed();
        });
    }

    @GameTest(templateNamespace = TacticalNpcAiMod.ID, template = "wide_arena", batch = "world-npc-02-loadout", timeoutTicks = 400)
    public static void equipsPinnedPresetsAndReloadsFiniteReserve(GameTestHelper h) {
        setup(h);
        var actors = new ArrayList<TacticalNpcEntity>();
        var targets = new ArrayList<AtomicReference<ServerPlayer>>();
        var names = List.of("glock_17", "uzi", "aa12");
        var modes = List.of(FireMode.SEMI, FireMode.AUTO, FireMode.SEMI);
        h.runAtTickTime(5, () -> {
            var invalid = TacticalNpcWorldApi.spawn(request(h, UUID.randomUUID(), "aa12", FireMode.BURST,
                    at(h, 30, 30), p -> true, p -> false));
            h.assertTrue(invalid.status() == WorldNpcSpawnResult.Status.INVALID_WEAPON && invalid.npcId() == null, invalid.diagnostic());
            if (net.minecraftforge.fml.ModList.get().isLoaded("superbwarfare"))
                h.assertTrue(SbwGrenades.available(), "pinned SBW grenade backend must be active in the SBW runtime");
            for (int i = 0; i < names.size(); i++) {
                var target = new AtomicReference<ServerPlayer>();
                targets.add(target);
                var request = request(h, UUID.randomUUID(), names.get(i), modes.get(i),
                        at(h, 28, 24 + i * 8), p -> true, p -> p == target.get());
                var npc = spawn(h, request);
                actors.add(npc);
                var stack = npc.getMainHandItem();
                var gun = IGun.getIGunOrNull(stack);
                h.assertTrue(gun.getGunId(stack).equals(request.loadout().weapon())
                        && gun.getFireMode(stack) == modes.get(i) && gun.getDummyAmmoAmount(stack) == 7
                        && gun.getCurrentAmmoCount(stack) == 0 && !gun.hasBulletInBarrel(stack)
                        && npc.needCheckAmmo() && npc.difficulty() == NpcDifficulty.DEFAULT
                        && npc.runtime().orderState().radius() == 12, "initial loadout " + names.get(i));
                h.assertTrue(SbwGrenades.stock(npc) == 0 && !npc.grenadesEnabled()
                        && !npc.getPersistentData().contains("tacticalnpc_rgo_stock"), "no grenade stock assigned");
            }
            h.assertTrue(actors.get(0).getTeam() == actors.get(1).getTeam()
                    && NpcTeams.allied(actors.get(0), actors.get(1))
                    && actors.get(0).runtime().squadId().equals(actors.get(1).runtime().squadId()),
                    "separate calls and encounter IDs share scoreboard alliance and squad");
        });
        h.runAtTickTime(170, () -> {
            for (int i = 0; i < actors.size(); i++) {
                var npc = actors.get(i);
                var stack = npc.getMainHandItem();
                var gun = IGun.getIGunOrNull(stack);
                int rounds = gun.getCurrentAmmoCount(stack) + (gun.hasBulletInBarrel(stack) ? 1 : 0);
                h.assertTrue(rounds == 7 && gun.getDummyAmmoAmount(stack) == 0 && npc.controller().reloads() == 1,
                        "one native reload consumes seven reserve rounds: " + gun.getGunId(stack) + " loaded=" + rounds);
                var feet = at(h, 28, 24 + i * 8);
                npc.moveTo(feet.x, feet.y, feet.z, -90, 0);
                npc.setYHeadRot(-90);
                npc.setOrder(OrderState.Kind.DEFEND_AREA, 4);
                var player = player(h, 38 + i);
                player.moveTo(at(h, 38, 24 + i * 8));
                player.setInvulnerable(true);
                targets.get(i).set(player);
            }
        });
        h.runAtTickTime(340, () -> {
            for (int i = 0; i < actors.size(); i++) {
                var npc = actors.get(i);
                h.assertTrue(ProjectileProbe.count(npc.getUUID()) > 0 && npc.controller().reloads() == 1,
                        "native shot from finite preset " + names.get(i) + ": " + npc.controller().fireDiagnostics());
                TacticalNpcWorldApi.remove(h.getLevel(), npc.encounterId(), npc.getUUID());
                targets.get(i).get().discard();
            }
            h.succeed();
        });
    }

    @GameTest(templateNamespace = TacticalNpcAiMod.ID, template = "wide_arena", batch = "world-npc-03-policy", timeoutTicks = 240)
    public static void policyRecheckedForNativeInFlightRound(GameTestHelper h) {
        setup(h);
        h.runAtTickTime(5, () -> {
            var victim = player(h, 40);
            var outsider = player(h, 44);
            // Keep the unadmitted body out of the firing corridor until the hit check.
            outsider.moveTo(at(h, 44, 40));
            var safeZone = new AtomicBoolean();
            var callbackFails = new AtomicBoolean();
            var npc = spawn(h, request(h, UUID.randomUUID(), "glock_17", FireMode.SEMI, at(h, 30, 32), p -> true, p -> {
                if (callbackFails.get()) throw new IllegalStateException("fixture policy failure");
                return p == victim && !safeZone.get();
            }));
            h.assertTrue(CombatTargets.eligible(npc, victim) && !CombatTargets.eligible(npc, outsider), "policy admits only this player");
            victim.setGameMode(GameType.CREATIVE);
            h.assertFalse(CombatTargets.eligible(npc, victim), "creative is ineligible");
            victim.setGameMode(GameType.SPECTATOR);
            h.assertFalse(CombatTargets.eligible(npc, victim), "spectator is ineligible");
            victim.setGameMode(GameType.SURVIVAL);
            callbackFails.set(true);
            h.assertFalse(CombatTargets.eligible(npc, victim), "callback failure denies targeting");
            callbackFails.set(false);
            outsider.setGameMode(GameType.CREATIVE);
            victim.setInvulnerable(true);
            var hand = npc.getMainHandItem();
            var gun = IGun.getIGunOrNull(hand);
            gun.setCurrentAmmoCount(hand, 16);
            gun.setBulletInBarrel(hand, true);
            var round = new AtomicReference<EntityKineticBullet>();
            Consumer<EntityJoinLevelEvent> capture = e -> {
                if (e.getEntity() instanceof EntityKineticBullet bullet && bullet.getOwner() == npc)
                    round.compareAndSet(null, bullet);
            };
            MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, EntityJoinLevelEvent.class, capture);
            h.runAtTickTime(185, () -> {
                MinecraftForge.EVENT_BUS.unregister(capture);
                var bullet = round.get();
                h.assertTrue(bullet != null && ProjectileProbe.count(npc.getUUID()) > 0,
                        "native TaCZ round was launched: " + npc.controller().fireDiagnostics());
                h.assertFalse(postHit(h, bullet, npc, victim), "outside safe zone damage is permitted");
                outsider.setGameMode(GameType.SURVIVAL);
                h.assertTrue(postHit(h, bullet, npc, outsider), "unadmitted bystander is protected");
                safeZone.set(true);
                h.assertTrue(!CombatTargets.eligible(npc, victim) && postHit(h, bullet, npc, victim),
                        "entering safe zone revokes target and existing round's hit");
                h.assertTrue(postHit(h, bullet, null, victim), "orphan encounter round fails closed");
                safeZone.set(false);
                TacticalNpcWorldApi.remove(h.getLevel(), npc.encounterId(), npc.getUUID());
                h.assertTrue(postHit(h, bullet, npc, victim), "retained reference to removed shooter cannot authorize damage");
                victim.discard();
                outsider.discard();
                h.succeed();
            });
        });
    }

    @GameTest(templateNamespace = TacticalNpcAiMod.ID, template = "wide_arena", batch = "world-npc-04-lifecycle")
    public static void cleanupRejectsSavedCopiesAndExposesDeathLoadout(GameTestHelper h) {
        setup(h);
        h.runAtTickTime(5, () -> {
            UUID encounter = UUID.randomUUID();
            var npc = spawn(h, request(h, encounter, "glock_17", FireMode.SEMI, at(h, 31, 32), p -> true, p -> false));
            UUID id = npc.getUUID();
            h.assertTrue(!TacticalNpcWorldApi.remove(h.getLevel(), UUID.randomUUID(), id) && npc.isAlive(), "wrong encounter cannot remove NPC");
            var saved = new CompoundTag();
            h.assertTrue(npc.save(saved), "temporary marker can be written by native chunk storage");
            var uses = new int[1];
            Consumer<LivingDeathEvent> death = e -> { if (TacticalNpcWorldApi.isOwnedBy(e.getEntity(), encounter)) uses[0]++; };
            MinecraftForge.EVENT_BUS.addListener(death);
            try {
                h.assertTrue(TacticalNpcWorldApi.remove(h.getLevel(), encounter, id) && uses[0] == 0
                        && !TacticalNpcWorldApi.remove(h.getLevel(), encounter, id), "discard is idempotent and skips death");
            } finally {
                MinecraftForge.EVENT_BUS.unregister(death);
            }
            var copy = (TacticalNpcEntity) EntityType.loadEntityRecursive(saved, h.getLevel(), entity -> entity);
            h.assertTrue(copy != null && copy.expiredEncounter() && copy.encounterId().equals(encounter), "saved policy cannot be restored");
            h.assertTrue(!h.getLevel().addFreshEntity(copy) && h.getLevel().getEntity(id) == null
                    && RuntimeRegistry.active(copy) == null, "saved NPC cannot be admitted");

            var dying = spawn(h, request(h, encounter, "glock_17", FireMode.SEMI, at(h, 33, 32), p -> true, p -> false));
            var hand = dying.getMainHandItem();
            IGun.getIGunOrNull(hand).setCurrentAmmoCount(hand, 3);
            dying.setDropChance(EquipmentSlot.MAINHAND, 2);
            Consumer<LivingDeathEvent> snapshot = event -> {
                if (event.getEntity() != dying) return;
                var equipped = TacticalNpcWorldApi.equippedWeapon(dying, encounter).orElseThrow();
                h.assertTrue(equipped.stack() != hand && equipped.stack().save(new CompoundTag()).equals(hand.save(new CompoundTag()))
                        && equipped.ammoId().equals(new ResourceLocation("tacz:9mm")),
                        "actual mutated hand stack and ammo ID available to death handler");
                uses[0]++;
            };
            MinecraftForge.EVENT_BUS.addListener(snapshot);
            try {
                dying.hurt(h.getLevel().damageSources().genericKill(), Float.MAX_VALUE);
            } finally {
                MinecraftForge.EVENT_BUS.unregister(snapshot);
            }
            h.assertTrue(uses[0] == 1 && h.getLevel().getEntitiesOfClass(ItemEntity.class,
                    AABB.ofSize(dying.position(), 6, 6, 6), e -> IGun.getIGunOrNull(e.getItem()) != null).isEmpty(),
                    "managed death suppresses even a guaranteed vanilla gun drop");
            dying.discard();
            h.succeed();
        });
    }

    @GameTest(templateNamespace = TacticalNpcAiMod.ID, template = "wide_arena", batch = "world-npc-05-skin")
    public static void skinPersistsAndIsPresentInLateTrackingPacket(GameTestHelper h) {
        setup(h);
        h.runAtTickTime(5, () -> {
            var npc = NpcEntities.NPC.get().create(h.getLevel());
            var clientCopy = NpcEntities.NPC.get().create(h.getLevel());
            h.assertTrue(clientCopy.textureOverride() == null, "legacy/default texture");
            npc.setTextureOverride(SKIN);
            npc.getEntityData().packDirty(); // The first tracking audience already got this update.
            applyMetadata(clientCopy, npc.getEntityData().getNonDefaultValues());
            h.assertTrue(SKIN.equals(clientCopy.textureOverride()), "fresh late-tracking snapshot includes unchanged texture");
            var data = npc.saveWithoutId(new CompoundTag());
            var restored = NpcEntities.NPC.get().create(h.getLevel());
            restored.load(data);
            h.assertTrue(SKIN.equals(restored.textureOverride()) && !restored.encounterOwned(), "persistent NPC retains texture in NBT");
            data.getCompound("tacticalnpc").remove("texture");
            restored.load(data);
            h.assertTrue(restored.textureOverride() == null, "old saved data uses scoreboard fallback");
            npc.setTextureOverride(null);
            applyMetadata(clientCopy, npc.getEntityData().packDirty());
            h.assertTrue(clientCopy.textureOverride() == null, "cleared override is synchronized");
            h.succeed();
        });
    }

    private static void applyMetadata(TacticalNpcEntity receiver,
                                      List<net.minecraft.network.syncher.SynchedEntityData.DataValue<?>> values) {
        var buffer = new FriendlyByteBuf(Unpooled.buffer());
        try {
            new ClientboundSetEntityDataPacket(receiver.getId(), values).write(buffer);
            receiver.getEntityData().assignValues(new ClientboundSetEntityDataPacket(buffer).packedItems());
        } finally {
            buffer.release();
        }
    }

    private static void setup(GameTestHelper h) {
        ScenarioIsolation.begin(h);
        for (int x = 20; x < 50; x++) for (int z = 20; z < 44; z++) {
            h.setBlock(new BlockPos(x, 1, z), Blocks.STONE);
            for (int y = 2; y <= 5; y++) h.setBlock(new BlockPos(x, y, z), Blocks.AIR);
        }
    }

    private static Vec3 at(GameTestHelper h, int x, int z) {
        return h.absoluteVec(new Vec3(x + .5, 2, z + .5));
    }

    private static WorldNpcSpawnRequest request(GameTestHelper h, UUID encounter, String gun, FireMode mode,
                                               Vec3 origin, Predicate<Vec3> placement, Predicate<ServerPlayer> targets) {
        var spec = new SpawnMemberSpec(new ResourceLocation("tacz", gun), TacticalNpcEntity.AmmoPolicy.FINITE,
                7, OrderState.Kind.DEFEND_AREA, 12, NpcDifficulty.DEFAULT);
        return new WorldNpcSpawnRequest(h.getLevel(), origin, -90, 0, spec, mode, "world-bandits", SKIN,
                encounter, placement, targets, false, true);
    }

    private static TacticalNpcEntity spawn(GameTestHelper h, WorldNpcSpawnRequest request) {
        var result = TacticalNpcWorldApi.spawn(request);
        h.assertTrue(result.success(), result.diagnostic());
        return (TacticalNpcEntity) h.getLevel().getEntity(result.npcId());
    }

    private static ServerPlayer player(GameTestHelper h, int x) {
        var player = new FakePlayer(h.getLevel(), new GameProfile(UUID.randomUUID(), "world-target-" + x));
        player.setGameMode(GameType.SURVIVAL);
        player.moveTo(at(h, x, 32));
        h.getLevel().addNewPlayer(player);
        return player;
    }

    private static boolean postHit(GameTestHelper h, EntityKineticBullet bullet, TacticalNpcEntity shooter, ServerPlayer player) {
        var source = h.getLevel().damageSources().generic();
        var id = new ResourceLocation("tacz:glock_17");
        return MinecraftForge.EVENT_BUS.post(new EntityHurtByGunEvent.Pre(bullet, player, shooter, id, id,
                5, Pair.of(source, source), false, 1, LogicalSide.SERVER));
    }
}
