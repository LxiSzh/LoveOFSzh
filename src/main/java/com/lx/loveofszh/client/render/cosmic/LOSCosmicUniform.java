package com.lx.loveofszh.client.render.cosmic;

import com.mojang.blaze3d.shaders.Shader;
import com.mojang.blaze3d.shaders.Uniform;
import org.lwjgl.opengl.GL20;
import org.lwjgl.system.MemoryUtil;

import java.nio.FloatBuffer;

/**
 * 自定义Uniform，用于正确上传mat2数组（cosmicuvs）。
 * <p>
 * Minecraft 1.20.1原生Uniform.uploadAsMatrix()调用glUniformMatrix2()，
 * 只能上传单个mat2，无法上传mat2数组。
 * 此类重写upload()，使用GL20.glUniformMatrix2fv()上传整个数组。
 */
public class LOSCosmicUniform extends Uniform {

    private final FloatBuffer buffer;
    private float[] cache;
    private boolean dirty = true;

    public LOSCosmicUniform(String name, int count, Shader parent) {
        super(name, Uniform.getTypeFromString("matrix2x2"), count, parent);
        // 释放父类分配的floatValues，使用自己的buffer
        if (this.floatValues != null) {
            MemoryUtil.memFree(this.floatValues);
            this.floatValues = null;
        }
        this.buffer = MemoryUtil.memAllocFloat(count);
    }

    @Override
    public void set(float[] values) {
        if (values.length != this.getCount()) {
            throw new IllegalArgumentException("Invalid size for uniform '" + this.getName()
                    + "', Expected: " + this.getCount() + ", Got: " + values.length);
        }
        this.cache = values;
        this.dirty = true;
    }

    @Override
    public void upload() {
        if (this.dirty && this.cache != null) {
            this.buffer.clear();
            this.buffer.put(this.cache);
            this.buffer.flip();
            GL20.glUniformMatrix2fv(this.getLocation(), false, this.buffer);
            this.dirty = false;
        }
    }

    @Override
    public void close() {
        MemoryUtil.memFree(this.buffer);
        super.close();
    }
}
