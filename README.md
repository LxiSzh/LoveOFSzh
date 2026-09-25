# LoveOFSzh

一个基于 Minecraft Forge 1.20.1 的 mod，包含自定义物品、实体、渲染、Mixin 注入、原生 Native Hook 与自研混淆器。

## 环境要求

- JDK 17（Zulu 17 等）
- Minecraft Forge 1.20.1（47.x）
- Windows（Native DLL 构建依赖 MSVC，见下）

## 构建

```bash
./gradlew build
```

构建产物生成于 `build/reobfJar/output.jar`。

### 原生 DLL 编译

`src/main/native/los_klass_guard.cpp` 需要在 Windows 上使用 MSVC 编译为
`los_klass_guard_x64.dll`，构建任务 `compileNativeDll` 会自动处理并复制到
`src/main/resources`。构建依赖 MinHook（`src/main/native/minhook/`）。

## 目录结构

- `src/main/java/com/lx/loveofszh/` — mod 主体源码
- `src/main/java/com/lx/obf/` — 自研混淆器（LOSPostObf / LOSRuntime / LOSIntegrity 等）
- `src/main/obf/` — 混淆器独立 sourceSet 与 ProGuard 配置
- `src/main/native/` — 原生 C/C++ Hook 源码
- `src/main/resources/` — 资源、Mixin 配置、AT、srg 映射

## 说明

- 仅 `com/lx` 包下的内容为本项目源码；仓库中其他历史内容（第三方资源、
  参考代码、编译产物等）已通过 `.gitignore` 排除，不纳入版本管理。
- 许可证见根目录（默认 All Rights Reserved）。
> 包职责、方法该住哪个类、改前三条硬约束与当前欠账：见 [STRUCTURE.md](STRUCTURE.md)
