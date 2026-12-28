# MixinRuntime

## 安装

在 Minecraft 1.20.1、Forge 47.3.0 和 JDK 17 环境下，将 `MixinRuntime-mc1.20.1-1.1.jar` 放入实例的 `mods` 目录。无需单独安装 ForgeTurbo 或在 `mods` 中放入 Agent。

Forge 在加载语言提供器时发现内嵌的启动器。启动器将 `MixinRuntimeAgent.jar` 解压到游戏实例根目录，使用同一套 Java 启动短时辅助进程。辅助进程仅向启动它的父 JVM 加载自身 Jar，最多等待 30 秒。Agent 只保存 `Instrumentation`，由 Mixin 插件在游戏类加载器就绪后注册转换器。

## 兼容性与排查

- 日志出现 `MixinRuntime agent attached before game class loading` 表示自动挂载成功。`MixinRuntimePlugin Loaded.` 表示运行时转换器已完成注册。
- JVM 禁止动态加载、缺少 `jdk.attach` 或限制启动子进程时，启动器会记录警告并跳过运行时注入。依赖这些注入的模组可能无法正常工作。
- 可在启动器的 JVM 参数中添加 `-javaagent:MixinRuntimeAgent.jar`，前提是工作目录为实例根目录，且该文件已经解压。也可以指定绝对路径。启动器检测到本项目的预加载 Agent 后会跳过自动挂载。
- `-Dmixinruntime.attach=false` 可关闭自动挂载。已通过 `-javaagent` 加载的 Agent 仍可使用。
- 重新打包时请保留主 Jar 的 `MixinConfigs: mr.mixins.json`、`META-INF/jarjar/metadata.json` 和内嵌的启动器 Jar。

## 跨层 Mixin 白名单

MixinRuntime 默认**不会**将所有指向父模块层（如 `MC-BOOTSTRAP` / `PLUGIN`）的 Mixin 无条件转发进 Mixin 流水线，而是按 **Mixin 全限定类名** 控制放行，优先级为：

`deny` > `allow` > `@CrossLayer` > 默认拒绝

- **自研 Mod**：在需要跨层的 Mixin 类上添加 `@CrossLayer`（`cn.ksmcbrigade.mr.api.CrossLayer`，`RetentionPolicy.CLASS`，可 `compileOnly` 依赖）。
- **第三方 Mod**：首次启动会自动生成 `config/mixinruntime/whitelist.json`：

```json
{
  "allow": [],
  "deny": []
}
```

  例如需要手动放行 FastEvent 时，将 `"zank.mods.fast_event.mixin.MixinASMEventHandler"` 加入 `"allow"`；若要禁止某个带 `@CrossLayer` 的 Mixin，将其类名写入 `"deny"`。
- **双道拦截**：目标类至少有一个被放行的 Mixin 指向时才会转发，进入 Mixin 后仍会在 `IExtension.preApply` 阶段移除同一父层目标类上未放行的其他 Mixin（不影响 `GAME` 层正常 Mixin）。
- **运行时 API**：代码主动调用 `MixinUtils.getMixins(...)` 或 `MixinUtils.reapply(...)` 时会直接放行本次显式请求的 Mixin。
- 被拦截的跨层 Mixin 会在日志中输出警告，指明 Mixin 类名、目标类与放行方式。

## 并发和类加载

- 父加载器目标的补丁在 Mixin 配置验证完成后预先计算。父加载器定义类时只核对加载器和原始字节，避免持有类加载锁时再进入 Mixin。若目标类提前加载，或其他 Agent 已修改输入字节，本次会保留传入的字节。转换错误会暂存，在 Mod 初始化或运行时更新结束时输出。
- `getMixins` 和 `reapply` 遇到并发更新或从 Mixin 处理器回调重入时会抛出 `IllegalStateException`。请在当前处理结束后再提交更新，避免在类加载回调中等待其他更新线程。
- `-Dmixinruntime.debug=true` 仅开启调试设置。需要 Mixin 自带的热替换功能时，单独指定 `-Dmixin.hotSwap=true`。

## 构建和验证

`gradlew build` 生成位于 `build/libs` 的单个 Mod Jar。`checkAgentBootstrap` 验证自动挂载和重复初始化，`checkRetransformation` 验证预加载、并发读取字节码和异常清理。两项验证均已接入 `check`。
