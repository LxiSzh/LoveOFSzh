# ============================================================
# LoveOFSzh ProGuard 配置
# 输入: build/reobfJar/output.jar (SRG 名字)
# 输出: build/obf/proguard-output.jar
# Mapping: build/obf/mapping.txt
#
# 策略（用户要求：推倒重来，改为 Service 层加载 + Native 解密，必须能正常运行）：
#   - 关闭类名/方法名/字段名重命名（-dontobfuscate），保留原名：
#     * native 端 JNI 名称 mangling (Java_com_lx_loveofszh_service_TransformService_*)
#       依赖原名才能解析，重命名会破坏 native 绑定
#     * 字节级加密 + Service 层解密已足以对抗静态分析，无需再叠名字混淆
#   - 保留结构必需项（@Mod、@Shadow、@SubscribeEvent、native、enum、service 层）
#   - 第三方库（非 com/lx）整体 keep，保持原类名/字节不变
#   - 具体的加密/伪目录由 LOSPostObf 后置脚本完成
# ============================================================

# ---- Java 17 兼容 ----
-dontwarn java.lang.invoke.StringConcatFactory
-dontwarn javax.annotation.**

# ---- 总体策略 ----
# 不删除未使用代码（避免误删反射调用、Mixin targets）
-dontshrink
# 不优化（避免破坏 Mixin 注入点定位）
-dontoptimize
# 不预验证
-dontpreverify
# 关闭类名/方法名/字段名混淆：字节级加密由 LOSPostObf + native 解密承担
-dontobfuscate

# ---- 保留属性 ----
# 保留行号表/局部变量表：避免 ProGuard 剥掉第三方库与 com/lx 的调试信息导致整体体积缩小
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, Deprecated, RuntimeVisibleAnnotations, RuntimeInvisibleAnnotations, RuntimeVisibleParameterAnnotations, RuntimeInvisibleParameterAnnotations, AnnotationDefault, LineNumberTable, LocalVariableTable, SourceFile
-renamesourcefileattribute ''

# ============================================================
# 结构必需保留（最小集合）
# ============================================================

# ---- @Mod 主类：保留类名 + public 构造函数 ----
-keep @net.minecraftforge.fml.common.Mod class * {
    public <init>(...);
}

# ---- 运行时支持类（被主入口直接引用，跨类重命名会破坏调用链）----
-keep class com.lx.obf.** { *; }

# ---- Mixin @Shadow 字段名必须保留（与 MC 类字段匹配）----
-keepclassmembers @org.spongepowered.asm.mixin.Mixin class * {
    @org.spongepowered.asm.mixin.Shadow <fields>;
}

# ---- @SubscribeEvent 方法保留（Forge 反射调用）----
-keepclassmembers class * {
    @net.minecraftforge.eventbus.api.SubscribeEvent <methods>;
}

# ---- native 方法保留 ----
-keepclasseswithmembernames class * {
    native <methods>;
}

# ---- Enum 特殊处理 ----
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ---- service 层整体 keep（LAYER SERVICE 的 ModuleClassLoader 对新包名有类加载问题）----
-keep class com.lx.loveofszh.service.** { *; }
# 2026-09-26 包重排后，启动/框架层拆到了 bytecode / jni / core，一并保持原名
-keep class com.lx.loveofszh.bytecode.** { *; }
-keep class com.lx.loveofszh.jni.** { *; }
-keep class com.lx.loveofszh.core.** { *; }

# ---- LOSRuntime 允许重命名类名/方法名，但保持 invokeStatic/invokeVirtual 可跨包调用 ----
-keep,allowobfuscation class com.lx.obf.LOSRuntime {
    public static *** invokeStatic(...);
    public static *** invokeVirtual(...);
}

# ============================================================
# 第三方库（非 com/lx）整体保留：保持原类名，不做任何重命名
# ============================================================
-keep class !com.lx.** { *; }
-dontwarn org.jetbrains.**
-dontwarn net.fabricmc.**

# ---- 不警告（com/lx 内部跨引用）----
-dontwarn com.lx.**
-dontwarn org.spongepowered.**
-dontwarn net.minecraft.**
-dontwarn net.minecraftforge.**

# ---- 输出 ----
# mapping 和 seeds 由 Gradle task 通过 -printmapping 参数指定