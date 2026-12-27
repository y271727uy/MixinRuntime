# MixinRuntime

## 安装

在 Minecraft 1.20.1、Forge 47.3.0 和 JDK 17 环境下，将 `MixinRuntime-mc1.20.1-1.0.jar` 放入实例的 `mods` 目录。无需单独安装 ForgeTurbo 或在 `mods` 中放入 Agent。

Forge 在加载语言提供器时发现内嵌的启动器。启动器将 `MixinRuntimeAgent.jar` 解压到游戏实例根目录，使用同一套 Java 启动短时辅助进程。辅助进程仅向启动它的父 JVM 加载自身 Jar，最多等待 30 秒。Agent 只保存 `Instrumentation`，由 Mixin 插件在游戏类加载器就绪后注册转换器。

## 兼容性与排查

- 日志出现 `MixinRuntime agent attached before game class loading` 表示自动挂载成功。`MixinRuntimePlugin Loaded.` 表示运行时转换器已完成注册。
- JVM 禁止动态加载、缺少 `jdk.attach` 或限制启动子进程时，启动器会记录警告并跳过运行时注入。依赖这些注入的模组可能无法正常工作。
- 可在启动器的 JVM 参数中添加 `-javaagent:MixinRuntimeAgent.jar`，前提是工作目录为实例根目录，且该文件已经解压。也可以指定绝对路径。启动器检测到本项目的预加载 Agent 后会跳过自动挂载。
- `-Dmixinruntime.attach=false` 可关闭自动挂载。已通过 `-javaagent` 加载的 Agent 仍可使用。
- 重新打包时请保留主 Jar 的 `MixinConfigs: mr.mixins.json`、`META-INF/jarjar/metadata.json` 和内嵌的启动器 Jar。

## 构建和验证

`gradlew build` 生成位于 `build/libs` 的单个 Mod Jar。`checkAgentBootstrap` 验证自动挂载和重复初始化，`checkRetransformation` 验证预加载、并发读取字节码和异常清理。两项验证均已接入 `check`。
