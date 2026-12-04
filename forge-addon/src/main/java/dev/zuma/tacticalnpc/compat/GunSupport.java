package dev.zuma.tacticalnpc.compat;

import com.tacz.guns.api.TimelessAPI;
import com.tacz.guns.api.item.IGun;
import com.tacz.guns.api.item.builder.GunItemBuilder;
import com.tacz.guns.api.item.gun.FireMode;
import com.tacz.guns.resource.index.CommonGunIndex;
import java.util.Set;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import org.luaj.vm2.LuaValue;

/** Conservative contract: native kinetic shooting, no arbitrary Lua shooting/property hooks. */
public final class GunSupport {
    public enum Support { KINETIC, EXPLOSIVE, UNSUPPORTED }
    public static Support support(ItemStack stack, CommonGunIndex index) {
        if(!rejection(stack,index).isEmpty())return Support.UNSUPPORTED;
        return "rpg".equals(index.getType())?Support.EXPLOSIVE:Support.KINETIC;
    }
    /** Explicitly audited family; IDs alone never grant support. */
    public static boolean explosive(CommonGunIndex index) {
        return "rpg".equals(index.getType()) && index.getGunData().getAmmoId().equals(new ResourceLocation("tacz:rpg_rocket"));
    }
    public static String projectileRejection(CommonGunIndex index, com.tacz.guns.resource.pojo.data.gun.ExplosionData explosion,
                                               com.tacz.guns.resource.pojo.data.gun.Ignite ignite) {
        if(ignite!=null && (ignite.isIgniteBlock() || ignite.isIgniteEntity()))return "incendiary projectile unsupported";
        if(explosion!=null && explosion.isExplode()) {
            if(!explosive(index))return "unaudited explosive projectile family";
            if(!Float.isFinite(explosion.getRadius()) || explosion.getRadius()<=0 || explosion.getRadius()>8)return "explosion radius outside audited safety bound";
        } else if(explosive(index))return "RPG requires native explosion metadata";
        return "";
    }
    private static volatile boolean auditedReloadScript;
    private static long resourceGeneration;
    public static long resourceGeneration(){return resourceGeneration;}
    private static final ResourceLocation RELOAD_SCRIPT = new ResourceLocation("tacz", "xmag_reload_logic");
    // The pinned 1.2.0 script leaves open-bolt rounds in the magazine.
    private static final String RELOAD_SCRIPT_SHA256 = "A064DE5966E9855C0967319F3EFC6894A402E0A2D419BBFA8AC7562EED5B489C";
    private static final Set<String> MAINTENANCE = Set.of("start_reload", "tick_reload", "interrupt_reload", "start_bolt", "tick_bolt");
    public static String rejection(ItemStack stack, CommonGunIndex index) {
        IGun gun = IGun.getIGunOrNull(stack);
        if(stack.getItem().getClass()!=com.tacz.guns.item.ModernKineticGunItem.class) return "unaudited gun item implementation";
        var data = index.getGunData();
        if (gun == null || gun.useInventoryAmmo(stack)) return "inventory-fed or non-TaCZ weapon";
        if (data.getChargeData(gun.getFireMode(stack)) != null) return "charge unsupported";
        if ("rpg".equals(index.getType()) && (!explosive(index) || gun.getFireMode(stack)!=FireMode.SEMI || index.getBulletData().getBulletAmount()!=1 || data.getBolt()!=com.tacz.guns.resource.pojo.data.gun.Bolt.OPEN_BOLT))return "unaudited RPG mechanism";
        String projectile=projectileRejection(index,index.getBulletData().getExplosionData(),index.getBulletData().getIgnite());
        if(!projectile.isEmpty())return projectile;
        if (index.getBulletData().getIgnite().isIgniteEntity() || index.getBulletData().getIgnite().isIgniteBlock()) return "incendiary projectile unsupported";
        if (!data.getFireModeSet().contains(gun.getFireMode(stack))) return "fire mode absent from GunData.fireModeSet";
        var script = index.getScript();
        if (data.getScript() != null || script != null) {
            if(!RELOAD_SCRIPT.equals(data.getScript()) || !auditedReloadScript || script == null)
                return "Lua script not verified against pinned default pack: " + data.getScript();
            LuaValue key = LuaValue.NIL;
            while (true) {
                var entry = script.next(key);
                key = entry.arg1();
                if (key.isnil()) break;
                if (!MAINTENANCE.contains(key.tojstring())) return "unaudited Lua hook: " + key.tojstring();
            }
        }
        if (data.hasHeatData()) return "heat-dependent spread not audited";
        return "";
    }
    public static void verifyResources(net.minecraft.server.packs.resources.ResourceManager manager) {
        resourceGeneration++;
        auditedReloadScript=false;
        try {
            var resource=manager.getResource(new ResourceLocation("tacz:scripts/xmag_reload_logic.lua"));
            if(resource.isPresent()) {
                try(var stream=resource.get().open()) {
                    String digest=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(stream.readAllBytes()));
                    auditedReloadScript=digest.equalsIgnoreCase(RELOAD_SCRIPT_SHA256);
                }
            }
        } catch(java.io.IOException | java.security.NoSuchAlgorithmException ex) {
            dev.zuma.tacticalnpc.TacticalNpcAiMod.LOGGER.warn("Could not verify pinned TaCZ reload script",ex);
        }
        dev.zuma.tacticalnpc.TacticalNpcAiMod.LOGGER.info("Pinned TaCZ xmag reload script verified: {}",auditedReloadScript);
    }
    public static FireMode preferredMode(CommonGunIndex index) {
        var modes = index.getGunData().getFireModeSet();
        if (modes.contains(FireMode.AUTO)) return FireMode.AUTO;
        if (modes.contains(FireMode.SEMI)) return FireMode.SEMI;
        if (modes.contains(FireMode.BURST)) return FireMode.BURST;
        throw new IllegalArgumentException("No supported native fire mode");
    }
    public static ItemStack create(ResourceLocation id) {
        return create(id, null);
    }
    public static ItemStack create(ResourceLocation id, FireMode requestedMode) {
        var index = TimelessAPI.getCommonGunIndex(id).orElseThrow(() -> new IllegalArgumentException("Unknown gun " + id));
        var mode = requestedMode == null ? preferredMode(index) : requestedMode;
        if (mode == FireMode.UNKNOWN || !index.getGunData().getFireModeSet().contains(mode))
            throw new IllegalArgumentException(id + ": fire mode " + mode + " is absent from GunData.fireModeSet");
        ItemStack stack = GunItemBuilder.create().setId(id).setAmmoCount(0).setAmmoInBarrel(false)
                .setFireMode(mode).build();
        String reason = rejection(stack, index);
        if (!reason.isEmpty()) throw new IllegalArgumentException(id + ": " + reason);
        return stack;
    }
    private GunSupport() {}
}
