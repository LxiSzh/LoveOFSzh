package com.lx.loveofszh.client.render.postprocess;

import com.lx.loveofszh.init.LOSItems;
import com.lx.loveofszh.item.LoveOFSzhSword;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

public final class LOSParticleRenderer {
    private static final List<Particle> PARTICLES = new ArrayList<>();
    private static final List<Shockwave> SHOCKWAVES = new ArrayList<>();
    private static long lastTime;

    private LOSParticleRenderer() {
    }

    public static void spawnSwing() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        for (int i = 0; i < 72; i++) {
            float t = i / 71.0F;
            float x = 0.42F + t * 0.46F + random.nextFloat(-0.035F, 0.035F);
            float y = 0.76F - t * 0.58F + random.nextFloat(-0.035F, 0.035F);
            addParticle(x, y, random.nextFloat(-0.09F, 0.09F), random.nextFloat(-0.16F, 0.04F),
                    random.nextFloat(0.55F, 1.05F), random.nextFloat(6.0F, 14.0F), t);
        }
    }

    public static void spawnShockwave() {
        SHOCKWAVES.add(new Shockwave(0.56F, 0.58F, 0.0F, 1.25F, 0.0F));
        SHOCKWAVES.add(new Shockwave(0.56F, 0.58F, 0.035F, 1.55F, 0.12F));
        for (int i = 0; i < 80; i++) {
            double angle = Math.PI * 2.0 * i / 80.0;
            float speed = ThreadLocalRandom.current().nextFloat(0.18F, 0.55F);
            addParticle(0.56F, 0.58F, (float) Math.cos(angle) * speed, (float) Math.sin(angle) * speed,
                    ThreadLocalRandom.current().nextFloat(0.55F, 1.1F), ThreadLocalRandom.current().nextFloat(7.0F, 15.0F), i / 80.0F);
        }
    }

    public static void render(float partialTick) {
        Minecraft mc = Minecraft.getInstance();
        if (LoveOFSzhSword.FuckRender || mc.player == null || mc.level == null) {
            clear();
            return;
        }
        long now = System.nanoTime();
        float dt = lastTime == 0L ? 0.016F : Math.min(0.05F, (now - lastTime) / 1_000_000_000.0F);
        lastTime = now;
        spawnAmbient(dt, mc);
        update(dt);
        if (PARTICLES.isEmpty() && SHOCKWAVES.isEmpty()) return;

        int width = mc.getMainRenderTarget().width;
        int height = mc.getMainRenderTarget().height;
        Matrix4f oldProjection = new Matrix4f(RenderSystem.getProjectionMatrix());
        VertexSorting oldSorting = RenderSystem.getVertexSorting();
        RenderSystem.setProjectionMatrix(new Matrix4f().setOrtho(0.0F, width, height, 0.0F, -100.0F, 100.0F), VertexSorting.ORTHOGRAPHIC_Z);
        RenderSystem.getModelViewStack().pushPose();
        RenderSystem.getModelViewStack().setIdentity();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setShader(GameRenderer::getPositionColorShader);
        RenderSystem.disableDepthTest();
        RenderSystem.depthMask(false);
        RenderSystem.enableBlend();
        RenderSystem.blendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE);

        BufferBuilder buffer = Tesselator.getInstance().getBuilder();
        buffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
        for (Particle particle : PARTICLES) drawParticle(buffer, particle, width, height);
        BufferUploader.drawWithShader(buffer.end());

        if (!SHOCKWAVES.isEmpty()) {
            BufferBuilder ringBuffer = Tesselator.getInstance().getBuilder();
            ringBuffer.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_COLOR);
            for (Shockwave shockwave : SHOCKWAVES) drawRing(ringBuffer, shockwave, width, height);
            BufferUploader.drawWithShader(ringBuffer.end());
        }

        RenderSystem.defaultBlendFunc();
        RenderSystem.disableBlend();
        RenderSystem.depthMask(true);
        RenderSystem.enableDepthTest();
        RenderSystem.getModelViewStack().popPose();
        RenderSystem.applyModelViewMatrix();
        RenderSystem.setProjectionMatrix(oldProjection, oldSorting);
        mc.getMainRenderTarget().bindWrite(true);
    }

    private static void spawnAmbient(float dt, Minecraft mc) {
        ItemStack main = mc.player.getMainHandItem();
        ItemStack off = mc.player.getOffhandItem();
        if (main.getItem() != LOSItems.LOVEOFSZH.get() && off.getItem() != LOSItems.LOVEOFSZH.get()) return;
        if (ThreadLocalRandom.current().nextFloat() < dt * 18.0F) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            addParticle(random.nextFloat(0.52F, 0.78F), random.nextFloat(0.35F, 0.73F),
                    random.nextFloat(-0.025F, 0.025F), random.nextFloat(-0.09F, -0.025F),
                    random.nextFloat(0.55F, 1.1F), random.nextFloat(2.5F, 6.5F), random.nextFloat());
        }
    }

    private static void update(float dt) {
        Iterator<Particle> particles = PARTICLES.iterator();
        while (particles.hasNext()) {
            Particle p = particles.next();
            p.age += dt;
            p.x += p.vx * dt;
            p.y += p.vy * dt;
            p.vy += 0.035F * dt;
            if (p.age >= p.life) particles.remove();
        }
        Iterator<Shockwave> waves = SHOCKWAVES.iterator();
        while (waves.hasNext()) {
            Shockwave wave = waves.next();
            wave.age += dt;
            wave.radius += dt * wave.speed;
            if (wave.age >= 0.7F) waves.remove();
        }
    }

    private static void drawParticle(BufferBuilder buffer, Particle p, int width, int height) {
        float alpha = Mth.clamp(1.0F - p.age / p.life, 0.0F, 1.0F);
        float pulse = 0.7F + 0.3F * (float) Math.sin((p.age * 22.0F + p.hue * 6.28F));
        float size = p.size * pulse;
        float x = p.x * width;
        float y = p.y * height;
        int rgb = java.awt.Color.HSBtoRGB((p.hue + p.age * 0.35F) % 1.0F, 0.75F, 1.0F);
        float r = ((rgb >> 16) & 255) / 255.0F, g = ((rgb >> 8) & 255) / 255.0F, b = (rgb & 255) / 255.0F;
        vertex(buffer, x - size, y - size, r, g, b, 0.18F * alpha);
        vertex(buffer, x + size, y - size, r, g, b, 0.18F * alpha);
        vertex(buffer, x + size, y + size, r, g, b, 0.18F * alpha);
        vertex(buffer, x - size, y + size, r, g, b, 0.18F * alpha);

        float core = size * 0.55F;
        vertex(buffer, x - core, y - core, r, g, b, alpha);
        vertex(buffer, x + core, y - core, r, g, b, alpha);
        vertex(buffer, x + core, y + core, r, g, b, alpha);
        vertex(buffer, x - core, y + core, r, g, b, alpha);
    }

    private static void drawRing(BufferBuilder buffer, Shockwave wave, int width, int height) {
        float alpha = Mth.clamp(1.0F - wave.age / 0.7F, 0.0F, 1.0F);
        float outer = wave.radius * Math.min(width, height);
        float inner = Math.max(0.0F, outer - 5.0F - wave.age * 12.0F);
        int segments = 64;
        for (int i = 0; i < segments; i++) {
            double a0 = Math.PI * 2.0 * i / segments;
            double a1 = Math.PI * 2.0 * (i + 1) / segments;
            int rgb = java.awt.Color.HSBtoRGB((i / (float) segments + wave.hue) % 1.0F, 0.8F, 1.0F);
            float r = ((rgb >> 16) & 255) / 255.0F, g = ((rgb >> 8) & 255) / 255.0F, b = (rgb & 255) / 255.0F;
            float cx = wave.x * width, cy = wave.y * height;
            vertex(buffer, cx + (float) Math.cos(a0) * inner, cy + (float) Math.sin(a0) * inner, r, g, b, alpha * 0.25F);
            vertex(buffer, cx + (float) Math.cos(a0) * outer, cy + (float) Math.sin(a0) * outer, r, g, b, alpha);
            vertex(buffer, cx + (float) Math.cos(a1) * outer, cy + (float) Math.sin(a1) * outer, r, g, b, alpha);
            vertex(buffer, cx + (float) Math.cos(a1) * inner, cy + (float) Math.sin(a1) * inner, r, g, b, alpha * 0.25F);
        }
    }

    private static void vertex(BufferBuilder buffer, float x, float y, float r, float g, float b, float a) {
        buffer.vertex(x, y, 0.0F).color(r, g, b, a).endVertex();
    }

    private static void addParticle(float x, float y, float vx, float vy, float life, float size, float hue) {
        if (PARTICLES.size() < 500) PARTICLES.add(new Particle(x, y, vx, vy, life, size, hue));
    }

    public static void clear() {
        PARTICLES.clear();
        SHOCKWAVES.clear();
        lastTime = 0L;
    }

    private static final class Particle {
        float x, y, vx, vy, age;
        final float life, size, hue;

        Particle(float x, float y, float vx, float vy, float life, float size, float hue) {
            this.x = x;
            this.y = y;
            this.vx = vx;
            this.vy = vy;
            this.life = life;
            this.size = size;
            this.hue = hue;
        }
    }

    private static final class Shockwave {
        final float x, y, speed, hue;
        float radius, age;

        Shockwave(float x, float y, float radius, float speed, float hue) {
            this.x = x;
            this.y = y;
            this.radius = radius;
            this.speed = speed;
            this.hue = hue;
        }
    }
}
