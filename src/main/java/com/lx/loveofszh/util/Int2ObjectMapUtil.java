package com.lx.loveofszh.util;
import it.unimi.dsi.fastutil.HashCommon;
import it.unimi.dsi.fastutil.ints.Int2ObjectLinkedOpenHashMap;
import java.lang.reflect.AccessibleObject;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.List;
public final class Int2ObjectMapUtil<V> {
    private static final List<String> blackField = List.of("values", "keys", "entries", "map");
    private static final long LOWER_32_MASK = 4294967295L;
    private static final long UPPER_32_MASK = -4294967296L;
    private transient int[] key;
    private transient V[] value;
    private transient int mask;
    private transient boolean containsNullKey;
    private transient int first = -1;
    private transient int last = -1;
    private transient long[] link;
    private transient int n;
    private transient int maxFill;
    private transient int minN;
    private int size;
    private float f;
    private final Int2ObjectLinkedOpenHashMap<V> map;
    private Int2ObjectMapUtil(Int2ObjectLinkedOpenHashMap<V> map) {
        this.map = map;
        try {
            Field[] fields = Int2ObjectMapUtil.class.getDeclaredFields();
            AccessibleObject.setAccessible(fields, true);
            Field[] var3 = fields;
            int var4 = fields.length;
            int copiedCount = 0;
            for(int var5 = 0; var5 < var4; ++var5) {
                Field field = var3[var5];
                if (!Modifier.isStatic(field.getModifiers()) && !blackField.contains(field.getName())) {
                    try {
                        Field field1 = Int2ObjectLinkedOpenHashMap.class.getDeclaredField(field.getName());
                        field1.setAccessible(true);
                        field.set(this, field1.get(this.map));
                        copiedCount++;
                    } catch (NoSuchFieldException e) {
                        System.err.println("[Int2ObjectMapUtil] field '" + field.getName()
                                + "' not found in Int2ObjectLinkedOpenHashMap (fastutil upgrade or SRG obfuscation change?)");
                    } catch (IllegalAccessException e) {
                        System.err.println("[Int2ObjectMapUtil] field '" + field.getName() + "' access error: " + e);
                    }
                }
            }
            if (copiedCount == 0) {
                throw new RuntimeException("Int2ObjectMapUtil: no fields copied from Int2ObjectLinkedOpenHashMap, "
                        + "fastutil internal structure may have changed");
            }
        } catch (RuntimeException var8) {
            throw var8;
        }
    }
    public static <K> Int2ObjectMapUtil<K> getInstance(Int2ObjectLinkedOpenHashMap<K> map) {
        return new Int2ObjectMapUtil(map);
    }
    public Int2ObjectMapUtil<V> remove(int k) {
        if (k == 0) {
            return this.containsNullKey ? this.removeNullEntry() : this;
        } else {
            int[] key = this.key;
            int curr;
            int pos;
            if ((curr = key[pos = HashCommon.mix(k) & this.mask]) == 0) {
                return this;
            } else if (k == curr) {
                return this.removeEntry(pos);
            } else {
                while((curr = key[pos = pos + 1 & this.mask]) != 0) {
                    if (k == curr) {
                        return this.removeEntry(pos);
                    }
                }
                return this;
            }
        }
    }
    public Int2ObjectLinkedOpenHashMap<V> synchronize() {
        try {
            Field[] fields = Int2ObjectLinkedOpenHashMap.class.getDeclaredFields();
            AccessibleObject.setAccessible(fields, true);
            Field[] var2 = fields;
            int var3 = fields.length;
            int copiedCount = 0;
            for(int var4 = 0; var4 < var3; ++var4) {
                Field field = var2[var4];
                if (!Modifier.isStatic(field.getModifiers()) && !blackField.contains(field.getName())) {
                    try {
                        Field field1 = Int2ObjectMapUtil.class.getDeclaredField(field.getName());
                        field1.setAccessible(true);
                        field.set(this.map, field1.get(this));
                        copiedCount++;
                    } catch (NoSuchFieldException e) {
                        System.err.println("[Int2ObjectMapUtil] field '" + field.getName()
                                + "' not found in Int2ObjectMapUtil (field renamed?)");
                    } catch (IllegalAccessException e) {
                        System.err.println("[Int2ObjectMapUtil] field '" + field.getName() + "' access error: " + e);
                    }
                }
            }
            if (copiedCount == 0) {
                throw new RuntimeException("Int2ObjectMapUtil.synchronize: no fields copied back");
            }
        } catch (RuntimeException var7) {
            throw var7;
        }
        return this.map;
    }
    private Int2ObjectMapUtil<V> removeNullEntry() {
        this.containsNullKey = false;
        this.value[this.n] = null;
        --this.size;
        this.fixPointers(this.n);
        if (this.n > this.minN && this.size < this.maxFill / 4 && this.n > 16) {
            this.rehash(this.n / 2);
        }
        return this;
    }
    private void rehash(int newN) {
        int[] key = this.key;
        V[] value = this.value;
        int mask = newN - 1;
        int[] newKey = new int[newN + 1];
        V[] newValue = (V[]) new Object[newN + 1];
        int i = this.first;
        int prev = -1;
        int newPrev = -1;
        long[] link = this.link;
        long[] newLink = new long[newN + 1];
        this.first = -1;
        int t;
        for(int j = this.size; j-- != 0; prev = t) {
            int pos;
            if (key[i] == 0) {
                pos = newN;
            } else {
                for(pos = HashCommon.mix(key[i]) & mask; newKey[pos] != 0; pos = pos + 1 & mask) {
                }
            }
            newKey[pos] = key[i];
            newValue[pos] = value[i];
            if (prev != -1) {
                newLink[newPrev] ^= (newLink[newPrev] ^ (long)pos & LOWER_32_MASK) & LOWER_32_MASK;
                newLink[pos] ^= (newLink[pos] ^ ((long)newPrev & LOWER_32_MASK) << 32) & UPPER_32_MASK;
                newPrev = pos;
            } else {
                newPrev = this.first = pos;
                newLink[pos] = -1L;
            }
            t = i;
            i = (int)link[i];
        }
        this.link = newLink;
        this.last = newPrev;
        if (newPrev != -1) {
            newLink[newPrev] |= LOWER_32_MASK;
        }
        this.n = newN;
        this.mask = mask;
        this.maxFill = HashCommon.maxFill(this.n, this.f);
        this.key = newKey;
        this.value = newValue;
    }
    private void fixPointers(int i) {
        if (this.size == 0) {
            this.first = this.last = -1;
        } else {
            if (this.first == i) {
                this.first = (int)this.link[i];
                if (0 <= this.first) {
                    this.link[this.first] |= UPPER_32_MASK;
                }
            } else if (this.last == i) {
                this.last = (int)(this.link[i] >>> 32);
                if (0 <= this.last) {
                    this.link[this.last] |= LOWER_32_MASK;
                }
            } else {
                long linki = this.link[i];
                int prev = (int)(linki >>> 32);
                int next = (int)linki;
                this.link[prev] ^= (this.link[prev] ^ linki & LOWER_32_MASK) & LOWER_32_MASK;
                this.link[next] ^= (this.link[next] ^ linki & UPPER_32_MASK) & UPPER_32_MASK;
            }
        }
    }
    private Int2ObjectMapUtil<V> removeEntry(int pos) {
        this.value[pos] = null;
        --this.size;
        this.fixPointers(pos);
        this.shiftKeys(pos);
        if (this.n > this.minN && this.size < this.maxFill / 4 && this.n > 16) {
            this.rehash(this.n / 2);
        }
        return this;
    }
    private void shiftKeys(int pos) {
        int[] key = this.key;
        while(true) {
            int last = pos;
            pos = pos + 1 & this.mask;
            int curr;
            while(true) {
                if ((curr = key[pos]) == 0) {
                    key[last] = 0;
                    this.value[last] = null;
                    return;
                }
                int slot = HashCommon.mix(curr) & this.mask;
                if (last <= pos) {
                    if (last >= slot || slot > pos) {
                        break;
                    }
                } else if (last >= slot && slot > pos) {
                    break;
                }
                pos = pos + 1 & this.mask;
            }
            key[last] = curr;
            this.value[last] = this.value[pos];
            this.fixPointers(pos, last);
        }
    }
    private void fixPointers(int s, int d) {
        if (this.size == 1) {
            this.first = this.last = d;
            this.link[d] = -1L;
        } else {
            if (this.first == s) {
                this.first = d;
                this.link[(int)this.link[s]] ^= (this.link[(int)this.link[s]] ^ ((long)d & LOWER_32_MASK) << 32) & UPPER_32_MASK;
                this.link[d] = this.link[s];
            } else if (this.last == s) {
                this.last = d;
                this.link[(int)(this.link[s] >>> 32)] ^= (this.link[(int)(this.link[s] >>> 32)] ^ (long)d & LOWER_32_MASK) & LOWER_32_MASK;
                this.link[d] = this.link[s];
            } else {
                long links = this.link[s];
                int prev = (int)(links >>> 32);
                int next = (int)links;
                this.link[prev] ^= (this.link[prev] ^ (long)d & LOWER_32_MASK) & LOWER_32_MASK;
                this.link[next] ^= (this.link[next] ^ ((long)d & LOWER_32_MASK) << 32) & UPPER_32_MASK;
                this.link[d] = links;
            }
        }
    }
}
