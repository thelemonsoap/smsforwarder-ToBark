# Android 兼容运行库对应源码

应用为在 Android 6 上使用现代 ZXing，启用了核心库兼容转换，使用 Google Maven 发布的 `com.android.tools:desugar_jdk_libs:2.0.4`。此目录提供该运行库的对应源码、构建文件及原始许可，运行库源码未修改。

- 官方源码：[google/desugar_jdk_libs](https://github.com/google/desugar_jdk_libs)。
- 对应版本准备提交：[ed7b0012869402d8755876723d75cccd6ff652d0](https://github.com/google/desugar_jdk_libs/commit/ed7b0012869402d8755876723d75cccd6ff652d0)。`VERSION_JDK11.txt` 为 2.0.4。
- 源码归档：[desugar_jdk_libs-2.0.4-source.zip](desugar_jdk_libs-2.0.4-source.zip)，以该提交 `git archive` 生成，ZIP 注释含提交号。
- 归档 SHA-256：`f03b82f8e995a1c0a2e5356fd1f196451a17f8601d66c3857c213b13bbba548c`。
- 许可：GNU General Public License version 2 with the Classpath Exception。归档保留 `LICENSE`、`ADDITIONAL_LICENSE_INFO`、`ASSEMBLY_EXCEPTION` 和各源文件版权声明；应用关于页也提供许可文本。

应用源码与本目录一同分发。构建过程由 Android Gradle 插件使用上述官方 Maven 运行库，不需要手动编译此归档。
