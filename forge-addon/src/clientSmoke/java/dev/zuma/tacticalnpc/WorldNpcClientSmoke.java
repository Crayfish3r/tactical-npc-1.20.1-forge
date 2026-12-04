package dev.zuma.tacticalnpc;

import dev.zuma.tacticalnpc.client.NpcClient;
import dev.zuma.tacticalnpc.entity.TacticalNpcEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.HexFormat;

@Mod.EventBusSubscriber(modid = TacticalNpcAiMod.ID, value = Dist.CLIENT)
public final class WorldNpcClientSmoke {
    private static final String SHA256 = "a9e91b85f75490bf65ccb965cf609036cacc461dcdf771f8e8e394d7e4068fd2";
    private static final ResourceLocation BLUE = new ResourceLocation("tacticalnpcai:textures/entity/npc/military_skin_blue.png");
    private static String actor;
    private static boolean fallback;
    private static int ticks, stopAt;
    private static boolean initialized, enabled;

    @SubscribeEvent public static void rendered(RenderLivingEvent.Post<?, ?> event) {
        if (!enabled || !(event.getEntity() instanceof TacticalNpcEntity npc)
                || !(event.getRenderer() instanceof NpcClient.Renderer renderer) || npc.getCustomName() == null) return;
        switch (npc.getCustomName().getString()) {
            case "world_npc_external_skin" -> {
                if (actor == null && WorldNpcDedicatedSmoke.SKIN.equals(npc.textureOverride())
                        && WorldNpcDedicatedSmoke.SKIN.equals(renderer.getTextureLocation(npc))) {
                    try (var stream = Minecraft.getInstance().getResourceManager().getResourceOrThrow(WorldNpcDedicatedSmoke.SKIN).open()) {
                        var hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes()));
                        if (!hash.equals(SHA256)) throw new IllegalStateException("PNG bytes differ from original");
                        actor = npc.getUUID().toString();
                    } catch (Exception ex) {
                        throw new IllegalStateException("Could not verify external skin", ex);
                    }
                }
            }
            case "world_npc_missing_skin" -> fallback |= WorldNpcDedicatedSmoke.MISSING.equals(npc.textureOverride())
                    && BLUE.equals(renderer.getTextureLocation(npc));
        }
    }

    @SubscribeEvent public static void tick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        var client = Minecraft.getInstance();
        if (client.level == null) return;
        if (!initialized) {
            enabled = Files.exists(client.gameDirectory.toPath().resolve(WorldNpcDedicatedSmoke.MARKER));
            initialized = true;
        }
        if (!enabled) return;
        ticks++;
        if (stopAt != 0 && ticks >= stopAt) {
            client.stop();
        } else if (stopAt == 0 && ticks > 60 && actor != null && fallback) {
            Screenshot.grab(client.gameDirectory, "world-npc-skin.png", client.getMainRenderTarget(),
                    message -> TacticalNpcAiMod.LOGGER.info("WORLD_NPC_SKIN_SCREENSHOT {}", message.getString()));
            TacticalNpcAiMod.LOGGER.info("WORLD_NPC_SKIN_PASS lateTracked={} pngSha256={} missingFallback=blue", actor, SHA256);
            stopAt = ticks + 40;
        } else if (ticks > 480) {
            TacticalNpcAiMod.LOGGER.error("WORLD_NPC_SKIN_FAIL external={} fallback={}", actor, fallback);
            client.stop();
        }
    }
}
