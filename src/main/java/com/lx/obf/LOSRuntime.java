package com.lx.obf;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * LOS 混淆运行时支持类。
 *
 * 该类位于主 sourceSet，会经过 ProGuard 重命名（类名 + 方法名）。
 * LOSPostObf 通过 mapping.txt 解析重命名后的类名和方法名，emit 字节码时使用映射后的名字。
 *
 * 注意：不要修改编译期的全限定名（com.lx.obf.LOSRuntime）和方法签名，
 *       否则会破坏 LOSPostObf 中硬编码的原始名字查找逻辑。
 *
 * 该类只提供反射调用支持；字符串解密逻辑内联在每个类的 __los_dX 方法中，
 * 不再依赖本类的 decrypt 方法（避免单点破解）。
 */
public final class LOSRuntime {

    /** 反射 Method 缓存：key = "owner#name#desc" → Method 对象 */
    private static final Map<String, Method> METHOD_CACHE = new ConcurrentHashMap<>();

    private LOSRuntime() {}

    /**
     * 反射调用静态方法。所有参数由调用方装箱为 Object[]。
     *
     * @param className 目标类全限定名（用 . 分隔）
     * @param methodName 方法名
     * @param desc 方法描述符（用于精确匹配重载，如 "(I)V"）
     * @param args 已装箱的参数数组
     * @return 方法返回值（静态方法返回 void 时返回 null）
     */
    public static Object invokeStatic(String className, String methodName, String desc, Object[] args)
            throws Throwable {
        String key = className + "#" + methodName + "#" + desc;
        Method m = METHOD_CACHE.get(key);
        if (m == null) {
            try {
                Class<?> cls = Class.forName(className);
                Class<?>[] paramTypes = parseParamTypes(desc, cls.getClassLoader());
                m = findMethod(cls, methodName, paramTypes);
                m.setAccessible(true);
                METHOD_CACHE.put(key, m);
            } catch (Throwable t) {
                throw new RuntimeException("invokeStatic resolve failed: " + key, t);
            }
        }
        try {
            return m.invoke(null, args);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            throw ite.getCause();
        }
    }

    /**
     * 反射调用实例方法。receiver 是隐式 this，args 是显式参数。
     *
     * @param receiver 接收者对象（this）
     * @param className 目标类全限定名（用于解析 Method）
     * @param methodName 方法名
     * @param desc 方法描述符
     * @param args 已装箱的参数数组
     * @return 方法返回值（void 时返回 null）
     */
    public static Object invokeVirtual(Object receiver, String className, String methodName,
                                       String desc, Object[] args) throws Throwable {
        String key = className + "#" + methodName + "#" + desc;
        Method m = METHOD_CACHE.get(key);
        if (m == null) {
            try {
                Class<?> cls = Class.forName(className);
                Class<?>[] paramTypes = parseParamTypes(desc, cls.getClassLoader());
                m = findMethod(cls, methodName, paramTypes);
                m.setAccessible(true);
                METHOD_CACHE.put(key, m);
            } catch (Throwable t) {
                throw new RuntimeException("invokeVirtual resolve failed: " + key, t);
            }
        }
        try {
            return m.invoke(receiver, args);
        } catch (java.lang.reflect.InvocationTargetException ite) {
            throw ite.getCause();
        }
    }

    /**
     * 在 cls 及其父类链中查找指定方法（含继承方法、public/protected/private）。
     * getDeclaredMethod 只查当前类声明的方法，不查继承的方法；
     * 对于 LOSRuntime 反射化调用（如父类 Entity/RenderTarget 的方法），需要遍历父类。
     */
    private static Method findMethod(Class<?> cls, String methodName, Class<?>[] paramTypes)
            throws NoSuchMethodException {
        Class<?> c = cls;
        while (c != null && c != Object.class) {
            try {
                return c.getDeclaredMethod(methodName, paramTypes);
            } catch (NoSuchMethodException ignored) {
                // 当前类没有，继续找父类
            }
            c = c.getSuperclass();
        }
        // 最后尝试接口（default 方法）
        c = cls;
        while (c != null) {
            for (Class<?> iface : c.getInterfaces()) {
                try {
                    return iface.getDeclaredMethod(methodName, paramTypes);
                } catch (NoSuchMethodException ignored) {
                    // 接口没有，继续
                }
            }
            c = c.getSuperclass();
        }
        throw new NoSuchMethodException(cls.getName() + "." + methodName + descOf(paramTypes));
    }

    /** 仅用于异常消息的可读描述 */
    private static String descOf(Class<?>[] paramTypes) {
        StringBuilder sb = new StringBuilder("(");
        for (int i = 0; i < paramTypes.length; i++) {
            if (i > 0) sb.append(", ");
            sb.append(paramTypes[i].getName());
        }
        return sb.append(")").toString();
    }

    /**
     * 解析方法描述符中的参数类型。
     * 描述符格式：(I)V → {int.class}
     *            (Ljava/lang/String;I)V → {String.class, int.class}
     *            ()V → {}
     */
    private static Class<?>[] parseParamTypes(String desc, ClassLoader loader) {
        if (desc == null || desc.length() < 2 || desc.charAt(0) != '(') {
            return new Class<?>[0];
        }
        int end = desc.indexOf(')');
        if (end < 0) return new Class<?>[0];
        String paramPart = desc.substring(1, end);
        java.util.List<Class<?>> types = new java.util.ArrayList<>();
        int i = 0;
        while (i < paramPart.length()) {
            char c = paramPart.charAt(i);
            switch (c) {
                case 'Z': types.add(boolean.class); i++; break;
                case 'B': types.add(byte.class); i++; break;
                case 'C': types.add(char.class); i++; break;
                case 'S': types.add(short.class); i++; break;
                case 'I': types.add(int.class); i++; break;
                case 'J': types.add(long.class); i++; break;
                case 'F': types.add(float.class); i++; break;
                case 'D': types.add(double.class); i++; break;
                case 'L': {
                    int semi = paramPart.indexOf(';', i);
                    if (semi < 0) throw new IllegalArgumentException("bad desc: " + desc);
                    String clsName = paramPart.substring(i + 1, semi).replace('/', '.');
                    try {
                        types.add(Class.forName(clsName, false, loader));
                    } catch (ClassNotFoundException e) {
                        throw new RuntimeException("param class not found: " + clsName, e);
                    }
                    i = semi + 1;
                    break;
                }
                case '[': {
                    int arrStart = i;
                    while (i < paramPart.length() && paramPart.charAt(i) == '[') i++;
                    int dims = i - arrStart;  // [ 的数量，必须在跳过元素类型之前计算
                    char elem = paramPart.charAt(i);
                    Class<?> elemType;
                    if (elem == 'L') {
                        int semi = paramPart.indexOf(';', i);
                        String clsName = paramPart.substring(i + 1, semi).replace('/', '.');
                        try {
                            elemType = Class.forName(clsName, false, loader);
                        } catch (ClassNotFoundException e) {
                            throw new RuntimeException(e);
                        }
                        i = semi + 1;
                    } else {
                        elemType = primitiveClass(elem);
                        i++;
                    }
                    Class<?> arrType = elemType;
                    for (int d = 0; d < dims; d++) {
                        arrType = arrType.arrayType();
                    }
                    types.add(arrType);
                    break;
                }
                default:
                    throw new IllegalArgumentException("bad desc char: " + c + " in " + desc);
            }
        }
        return types.toArray(new Class<?>[0]);
    }

    private static Class<?> primitiveClass(char c) {
        switch (c) {
            case 'Z': return boolean.class;
            case 'B': return byte.class;
            case 'C': return char.class;
            case 'S': return short.class;
            case 'I': return int.class;
            case 'J': return long.class;
            case 'F': return float.class;
            case 'D': return double.class;
            default: throw new IllegalArgumentException("not primitive: " + c);
        }
    }
}
