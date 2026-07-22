package com.lx.loveofszh.client.render.cosmic;
import com.mojang.blaze3d.shaders.Shader;
import com.mojang.blaze3d.shaders.Uniform;
import org.lwjgl.opengl.GL20;
import org.lwjgl.system.MemoryUtil;
import java.nio.FloatBuffer;
public class LOSCosmicUniform extends Uniform {
    private final FloatBuffer buffer;
    private float[] cache;
    private boolean dirty = true;
    public LOSCosmicUniform(String name, int count, Shader parent) {
        super(name, Uniform.getTypeFromString("mat2"), count, parent);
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
        this.cache = values.clone();
        this.dirty = true;
    }
    @Override
    public void set(float v) {
        throw new UnsupportedOperationException("LOSCosmicUniform only supports set(float[])");
    }
    @Override
    public void set(int v) {
        throw new UnsupportedOperationException("LOSCosmicUniform only supports set(float[])");
    }
    @Override
    public void set(float v1, float v2) {
        throw new UnsupportedOperationException("LOSCosmicUniform only supports set(float[])");
    }
    @Override
    public void set(float v1, float v2, float v3) {
        throw new UnsupportedOperationException("LOSCosmicUniform only supports set(float[])");
    }
    @Override
    public void set(float v1, float v2, float v3, float v4) {
        throw new UnsupportedOperationException("LOSCosmicUniform only supports set(float[])");
    }
    @Override
    public void set(int v1, int v2, int v3, int v4) {
        throw new UnsupportedOperationException("LOSCosmicUniform only supports set(float[])");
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
