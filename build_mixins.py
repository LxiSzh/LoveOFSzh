"""
Build the complete Mixins.java by merging hooks from Mixins.java and Util.java.
Rules:
  1. For each (clazz, method, mode) triple, keep EXACTLY ONE hook
  2. If the same triple exists in BOTH, use Util.java's version
  3. If only in Util.java, copy it in
  4. If only in Mixins.java, keep it
Also move renderForcedDeathScreen, forcedDeathScreen, forcedDeathLastNano from Util to Mixins.
"""
import re, os

BASE = r"D:\LX\Ms\Workspace\LoveOFSzh"
MIXINS_PATH = os.path.join(BASE, "src", "main", "java", "com", "lx", "loveofszh", "mixin", "Mixins.java")
UTIL_PATH = os.path.join(BASE, "src", "main", "java", "com", "lx", "loveofszh", "util", "Util.java")


def read_lines(path):
    with open(path, 'r', encoding='utf-8') as f:
        return f.readlines()


def extract_hooks(lines, source_label):
    """Extract @LxMixinPlus annotated methods with their full text."""
    hooks = []
    i = 0
    while i < len(lines):
        stripped = lines[i].strip()
        if stripped.startswith('@LxMixinPlus'):
            ann_start = i
            ann_lines = [lines[i].rstrip()]
            brace_depth = ann_lines[0].count('(') - ann_lines[0].count(')')
            while brace_depth > 0 and i + 1 < len(lines):
                i += 1
                ann_lines.append(lines[i].rstrip())
                brace_depth += lines[i].count('(') - lines[i].count(')')
            ann_end = i

            full_ann = ' '.join(s.strip() for s in ann_lines)
            clazz_m = re.search(r'clazz\s*=\s*"([^"]+)"', full_ann)
            method_m = re.search(r'method\s*=\s*"([^"]+)"', full_ann)
            mode_m = re.search(r'mode\s*=\s*Mode\.(\w+)', full_ann)

            clazz = clazz_m.group(1) if clazz_m else 'UNKNOWN'
            method = method_m.group(1) if method_m else 'UNKNOWN'
            mode = mode_m.group(1) if mode_m else 'OVERRIDE'

            key = f'{clazz}||{method}||{mode}'

            # Find method body
            i = ann_end + 1
            while i < len(lines) and (lines[i].strip() == '' or lines[i].strip().startswith('//') or lines[i].strip().startswith('/*') or lines[i].strip().startswith('*') or lines[i].strip().startswith('@Suppress')):
                i += 1

            method_start = i
            sig_line = lines[i]

            # Find opening brace
            if '{' in sig_line:
                brace_start_line = i
            else:
                i += 1
                while i < len(lines) and '{' not in lines[i]:
                    i += 1
                brace_start_line = i

            # Find matching closing brace
            depth = 0
            j = brace_start_line
            started = False
            while j < len(lines):
                for ch in lines[j]:
                    if ch == '{':
                        depth += 1
                        started = True
                    elif ch == '}':
                        depth -= 1
                if started and depth == 0:
                    break
                j += 1
            method_end = j + 1

            full_text = ''.join(lines[ann_start:method_end])
            leading_blank = ''
            if ann_start > 0 and lines[ann_start - 1].strip() == '':
                leading_blank = '\n'

            hooks.append({
                'key': key,
                'clazz': clazz,
                'method': method,
                'mode': mode,
                'text': leading_blank + full_text,
                'source': source_label,
            })

            i = method_end
        else:
            i += 1
    return hooks


mixins_lines = read_lines(MIXINS_PATH)
util_lines = read_lines(UTIL_PATH)

mixins_hooks = extract_hooks(mixins_lines, 'mixins')
util_hooks = extract_hooks(util_lines, 'util')

print(f"Mixins hooks: {len(mixins_hooks)}")
print(f"Util hooks: {len(util_hooks)}")

# Dedup: Util wins
dedup = {}
for h in util_hooks:
    dedup[h['key']] = h
for h in mixins_hooks:
    if h['key'] not in dedup:
        dedup[h['key']] = h

print(f"Total unique hooks: {len(dedup)}")

# Sort by (clazz, method, mode)
sorted_hooks = sorted(dedup.values(), key=lambda h: (h['clazz'], h['method'], h['mode']))

# --- Build the final file ---
out = []

# Package
out.append('package com.lx.loveofszh.mixin;\n')
out.append('\n')

# Imports
imports = [
    'import com.lx.loveofszh.ReClasses.Client.ClientGodPlayer;',
    'import com.lx.loveofszh.ReClasses.Server.ServerGodPlayer;',
    'import com.lx.loveofszh.client.render.cosmic.LOSBakedModelRenderer;',
    'import com.lx.loveofszh.client.render.cosmic.LOSModels;',
    'import com.lx.loveofszh.client.render.cosmic.LOSSwordTooltipRenderer;',
    'import com.lx.loveofszh.client.render.postprocess.LOSPostProcessPipeline;',
    'import com.lx.loveofszh.entity.LxEntity;',
    'import com.lx.loveofszh.entity.LxFilterEntityGetter;',
    'import com.lx.loveofszh.init.LOSItems;',
    'import com.lx.loveofszh.item.DeathItem;',
    'import com.lx.loveofszh.item.LoveOFSzhSword;',
    'import com.lx.loveofszh.item.SetHealthItem;',
    'import com.lx.loveofszh.renderer.LxEntityRenderer;',
    'import com.lx.loveofszh.service.MixinNext.Call;',
    'import com.lx.loveofszh.service.MixinNext.LxMixinPlus;',
    'import com.lx.loveofszh.service.MixinNext.Mode;',
    'import com.lx.loveofszh.util.Util;',
    'import com.mojang.blaze3d.vertex.PoseStack;',
    'import net.minecraft.client.Minecraft;',
    'import net.minecraft.client.gui.Gui;',
    'import net.minecraft.client.gui.GuiGraphics;',
    'import net.minecraft.client.gui.components.BossHealthOverlay;',
    'import net.minecraft.client.gui.screens.Screen;',
    'import net.minecraft.client.multiplayer.ClientLevel;',
    'import net.minecraft.client.multiplayer.ClientPacketListener;',
    'import net.minecraft.client.particle.ParticleEngine;',
    'import net.minecraft.client.player.LocalPlayer;',
    'import net.minecraft.client.renderer.GameRenderer;',
    'import net.minecraft.client.renderer.LevelRenderer;',
    'import net.minecraft.client.renderer.MultiBufferSource;',
    'import net.minecraft.client.renderer.entity.EntityRenderDispatcher;',
    'import net.minecraft.client.renderer.entity.EntityRenderer;',
    'import net.minecraft.client.renderer.entity.ItemRenderer;',
    'import net.minecraft.client.renderer.item.CompassItemPropertyFunction;',
    'import net.minecraft.client.renderer.texture.TextureManager;',
    'import net.minecraft.commands.CommandSourceStack;',
    'import net.minecraft.core.BlockPos;',
    'import net.minecraft.core.registries.BuiltInRegistries;',
    'import net.minecraft.resources.ResourceLocation;',
    'import net.minecraft.server.level.ServerLevel;',
    'import net.minecraft.server.level.ServerPlayer;',
    'import net.minecraft.util.AbortableIterationConsumer;',
    'import net.minecraft.world.damagesource.DamageSource;',
    'import net.minecraft.world.entity.Entity;',
    'import net.minecraft.world.entity.EntitySelector;',
    'import net.minecraft.world.entity.EquipmentSlot;',
    'import net.minecraft.world.entity.HumanoidArm;',
    'import net.minecraft.world.entity.InteractionHand;',
    'import net.minecraft.world.entity.LivingEntity;',
    'import net.minecraft.world.entity.MoverType;',
    'import net.minecraft.world.entity.item.ItemEntity;',
    'import net.minecraft.world.entity.player.Inventory;',
    'import net.minecraft.world.entity.player.Player;',
    'import net.minecraft.world.inventory.AbstractContainerMenu;',
    'import net.minecraft.world.item.ItemDisplayContext;',
    'import net.minecraft.world.item.ItemStack;',
    'import net.minecraft.world.level.Level;',
    'import net.minecraft.world.level.entity.*;',
    'import net.minecraft.world.level.material.Fluid;',
    'import net.minecraft.world.phys.AABB;',
    'import net.minecraft.world.phys.Vec3;',
    'import net.minecraftforge.client.ForgeHooksClient;',
    'import net.minecraftforge.client.gui.overlay.ForgeGui;',
    'import org.jetbrains.annotations.Nullable;',
    '',
    'import java.util.Collection;',
    'import java.util.Collections;',
    'import java.util.List;',
    'import java.util.UUID;',
    'import java.util.function.Consumer;',
    'import java.util.function.Predicate;',
]
for imp in imports:
    out.append(imp + '\n')

out.append('\n')

# Class javadoc and declaration
out.append('/**\n')
out.append(' * LxMixinPlus 宿主类：原 SpongePowered @Mixin 内类全部迁移为 {@link LxMixinPlus} 静态方法。\n')
out.append(' * 与 Util.java 互为双保险，MixinNext 注入时两宿主类合并扫描。\n')
out.append(' */\n')
out.append('public class Mixins {\n')
out.append('\n')

# Static state fields
out.append('    // ==================== 静态状态（原分散在各内类中的字段） ====================\n')
out.append('\n')
out.append('    /** GameRendererBloomMixin 日志 */\n')
out.append('    private static final org.apache.logging.log4j.Logger BLOOM_LOGGER =\n')
out.append('            org.apache.logging.log4j.LogManager.getLogger("LOS-Bloom");\n')
out.append('\n')
out.append('    /** LOSTimeStopLevelMixin 诊断标记 */\n')
out.append('    private static boolean dayTimeDiag;\n')
out.append('\n')
out.append('    /** 强制死亡 Screen 的缓存实例（Dead 期间复用） */\n')
out.append('    private static com.lx.loveofszh.ReClasses.Client.DeathScreen forcedDeathScreen;\n')
out.append('\n')
out.append('    /** 强制死亡 Screen 帧去重时间戳 */\n')
out.append('    private static long forcedDeathLastNano = -1L;\n')
out.append('\n')
out.append('    // ==================== AMH 状态 ====================\n')
out.append('\n')
out.append('    private static volatile boolean amhGated;\n')
out.append('    private static int amhInitTicks;\n')
out.append('    private static final int AMH_MIN_LOAD_TICKS = 60;\n')
out.append('\n')

# Hooks
out.append('    // ==================== @LxMixinPlus hooks ====================\n')
out.append('\n')

for i, h in enumerate(sorted_hooks):
    # Indent the hook text (4 spaces for class body)
    text = h['text']
    # Add a section comment for major class transitions
    if i > 0 and h['clazz'] != sorted_hooks[i-1]['clazz']:
        out.append('    // --- ' + h['clazz'] + ' ---\n')
        out.append('\n')
    # The hook text comes with its own leading newline and annotation; indent each line
    for line in text.split('\n'):
        if line.strip() == '':
            out.append('\n')
        else:
            out.append('    ' + line + '\n')
    out.append('\n')

# Helper methods
out.append('    // ==================== 辅助方法 ====================\n')
out.append('\n')

# enforceDeathScreen
out.append('    private static void enforceDeathScreen() {\n')
out.append('        if (!com.lx.loveofszh.item.DeathItem.Dead) return;\n')
out.append('        try {\n')
out.append('            Minecraft mc = Minecraft.getInstance();\n')
out.append('            Screen cur = mc.screen;\n')
out.append('            if (cur instanceof com.lx.loveofszh.ReClasses.Client.DeathScreen) return;\n')
out.append('            if (forcedDeathScreen == null) {\n')
out.append('                forcedDeathScreen = new com.lx.loveofszh.ReClasses.Client.DeathScreen();\n')
out.append('            }\n')
out.append('            mc.screen = forcedDeathScreen;\n')
out.append('            forcedDeathScreen.init(mc, mc.getWindow().getGuiScaledWidth(),\n')
out.append('                    mc.getWindow().getGuiScaledHeight());\n')
out.append('            mc.mouseHandler.releaseMouse();\n')
out.append('        } catch (Throwable ignored) {\n')
out.append('        }\n')
out.append('    }\n')
out.append('\n')

# createLxOnlyEntityGetter
out.append('    private static LevelEntityGetter<Entity> createLxOnlyEntityGetter(Player player) {\n')
out.append('        return new LevelEntityGetter<>() {\n')
out.append('            @Override\n')
out.append('            public @Nullable Entity get(int i) {\n')
out.append('                if (player.getId() == i) return player;\n')
out.append('                for (LxEntity e : LxEntity.ALL_INSTANCES) {\n')
out.append('                    if (e.getId() == i) return e;\n')
out.append('                }\n')
out.append('                return null;\n')
out.append('            }\n')
out.append('\n')
out.append('            @Override\n')
out.append('            public @Nullable Entity get(UUID uuid) {\n')
out.append('                if (player.getUUID().equals(uuid)) return player;\n')
out.append('                for (LxEntity e : LxEntity.ALL_INSTANCES) {\n')
out.append('                    if (e.getUUID().equals(uuid)) return e;\n')
out.append('                }\n')
out.append('                return null;\n')
out.append('            }\n')
out.append('\n')
out.append('            @Override\n')
out.append('            public Iterable<Entity> getAll() {\n')
out.append('                java.util.List<Entity> list = new java.util.ArrayList<>();\n')
out.append('                list.add(player);\n')
out.append('                for (LxEntity e : LxEntity.ALL_INSTANCES) list.add(e);\n')
out.append('                return list;\n')
out.append('            }\n')
out.append('\n')
out.append('            @Override\n')
out.append('            public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> c) {\n')
out.append('                U u = test.tryCast(player);\n')
out.append('                if (u != null) c.accept(u);\n')
out.append('                for (LxEntity e : LxEntity.ALL_INSTANCES) {\n')
out.append('                    U u2 = test.tryCast(e);\n')
out.append('                    if (u2 != null) c.accept(u2);\n')
out.append('                }\n')
out.append('            }\n')
out.append('\n')
out.append('            @Override\n')
out.append('            public void get(AABB aabb, Consumer<Entity> consumer) {\n')
out.append('                if (aabb.contains(player.position())) consumer.accept(player);\n')
out.append('                for (LxEntity e : LxEntity.ALL_INSTANCES) {\n')
out.append('                    if (aabb.contains(e.position())) consumer.accept(e);\n')
out.append('                }\n')
out.append('            }\n')
out.append('\n')
out.append('            @Override\n')
out.append('            public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB aabb, AbortableIterationConsumer<U> c) {\n')
out.append('                if (aabb.contains(player.position())) {\n')
out.append('                    U u = test.tryCast(player);\n')
out.append('                    if (u != null) c.accept(u);\n')
out.append('                }\n')
out.append('                for (LxEntity e : LxEntity.ALL_INSTANCES) {\n')
out.append('                    if (aabb.contains(e.position())) {\n')
out.append('                        U u = test.tryCast(e);\n')
out.append('                        if (u != null) c.accept(u);\n')
out.append('                    }\n')
out.append('                }\n')
out.append('            }\n')
out.append('        };\n')
out.append('    }\n')
out.append('\n')

# renderForcedDeathScreen (moved from Util.java)
out.append('    /**\n')
out.append('     * 手动渲染强制死亡 Screen（DeathItem/DeathItem1）。\n')
out.append('     * 完全不依赖 mc.screen / setScreen 渲染路径。\n')
out.append('     * 双 Mixin 冗余：本方法同时被两套 mixin 的 GameRenderer.render 钩子调用。\n')
out.append('     */\n')
out.append('    public static void renderForcedDeathScreen(float partialTick, long nanoTime) {\n')
out.append('        try {\n')
out.append('            if (!com.lx.loveofszh.item.DeathItem.Dead) {\n')
out.append('                forcedDeathLastNano = -1L;\n')
out.append('                return;\n')
out.append('            }\n')
out.append('            if (nanoTime == forcedDeathLastNano) return; // 同帧已渲染（两套钩子去重）\n')
out.append('            forcedDeathLastNano = nanoTime;\n')
out.append('            Minecraft mc = Minecraft.getInstance();\n')
out.append('            if (forcedDeathScreen == null) {\n')
out.append('                forcedDeathScreen = new com.lx.loveofszh.ReClasses.Client.DeathScreen();\n')
out.append('            }\n')
out.append('            com.mojang.blaze3d.systems.RenderSystem.enableBlend();\n')
out.append('            com.mojang.blaze3d.systems.RenderSystem.disableDepthTest();\n')
out.append('            double mx = mc.mouseHandler.xpos() * (double) mc.getWindow().getGuiScaledWidth()\n')
out.append('                    / (double) mc.getWindow().getScreenWidth();\n')
out.append('            double my = mc.mouseHandler.ypos() * (double) mc.getWindow().getGuiScaledHeight()\n')
out.append('                    / (double) mc.getWindow().getScreenHeight();\n')
out.append('            net.minecraft.client.gui.GuiGraphics gg =\n')
out.append('                    new net.minecraft.client.gui.GuiGraphics(mc, mc.renderBuffers().bufferSource());\n')
out.append('            forcedDeathScreen.render(gg, (int) mx, (int) my, partialTick);\n')
out.append('            gg.flush();\n')
out.append('            com.mojang.blaze3d.systems.RenderSystem.enableDepthTest();\n')
out.append('            mc.mouseHandler.releaseMouse();\n')
out.append('        } catch (Throwable ignored) {\n')
out.append('        }\n')
out.append('    }\n')
out.append('\n')

# PlayerOnlyEntityGetter inner class
out.append('    // ==================== PlayerOnlyEntityGetter ====================\n')
out.append('\n')
out.append('    private static class PlayerOnlyEntityGetter implements LevelEntityGetter<Entity> {\n')
out.append('        private final java.util.List<Player> owners;\n')
out.append('\n')
out.append('        PlayerOnlyEntityGetter(java.util.List<Player> owners) {\n')
out.append('            this.owners = owners;\n')
out.append('        }\n')
out.append('\n')
out.append('        @Override\n')
out.append('        public @Nullable Entity get(int i) {\n')
out.append('            for (Player p : owners) if (p.getId() == i) return p;\n')
out.append('            return null;\n')
out.append('        }\n')
out.append('\n')
out.append('        @Override\n')
out.append('        public @Nullable Entity get(UUID uuid) {\n')
out.append('            for (Player p : owners) if (p.getUUID().equals(uuid)) return p;\n')
out.append('            return null;\n')
out.append('        }\n')
out.append('\n')
out.append('        @Override\n')
out.append('        public Iterable<Entity> getAll() {\n')
out.append('            return Collections.unmodifiableList(owners);\n')
out.append('        }\n')
out.append('\n')
out.append('        @Override\n')
out.append('        public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AbortableIterationConsumer<U> c) {\n')
out.append('            for (Player p : owners) {\n')
out.append('                U u = test.tryCast(p);\n')
out.append('                if (u != null) c.accept(u);\n')
out.append('            }\n')
out.append('        }\n')
out.append('\n')
out.append('        @Override\n')
out.append('        public void get(AABB aabb, Consumer<Entity> c) {\n')
out.append('            for (Player p : owners) if (aabb.contains(p.position())) c.accept(p);\n')
out.append('        }\n')
out.append('\n')
out.append('        @Override\n')
out.append('        public <U extends Entity> void get(EntityTypeTest<Entity, U> test, AABB aabb, AbortableIterationConsumer<U> c) {\n')
out.append('            for (Player p : owners) {\n')
out.append('                if (aabb.contains(p.position())) {\n')
out.append('                    U u = test.tryCast(p);\n')
out.append('                    if (u != null) c.accept(u);\n')
out.append('                }\n')
out.append('            }\n')
out.append('        }\n')
out.append('    }\n')
out.append('}\n')

# Write
out_path = os.path.join(BASE, "src", "main", "java", "com", "lx", "loveofszh", "mixin", "Mixins.java.new")
with open(out_path, 'w', encoding='utf-8', newline='\n') as f:
    f.write(''.join(out))

print(f"\nWrote {out_path}")
print(f"Total @LxMixinPlus annotations: {len(sorted_hooks)}")

# Verify count
content = ''.join(out)
count = len([m.start() for m in re.finditer(r'@LxMixinPlus\b', content)])
print(f"Verified @LxMixinPlus count in output: {count}")

# Print first few hooks for sanity
print("\nFirst 5 hooks:")
for h in sorted_hooks[:5]:
    print(f"  {h['key']} (source={h['source']})")
print("\nLast 5 hooks:")
for h in sorted_hooks[-5:]:
    print(f"  {h['key']} (source={h['source']})")