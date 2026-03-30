# Compress

一个从零搭建的 Android 压缩/解压应用，重点做了三件事：

- 尽量覆盖更多压缩格式，自动识别后按对应方式解压。
- 支持通过 `QQ`、文件管理器、分享菜单把压缩包直接交给应用处理。
- 同时提供压缩能力，支持输出 `ZIP / 7Z / TAR / TAR.GZ / TAR.BZ2 / TAR.XZ`。

## 已实现能力

### 解压

- `ZIP`
- `APK / JAR / XAPK / APKS / APKM`（按 ZIP 系列自动处理）
- `7Z`
- `RAR`（传统 `RAR4` 更稳定）
- `TAR`
- `GZIP / BZIP2 / XZ / LZMA / Z / DEFLATE / LZ4 / Zstandard`
- `AR / ARJ / CPIO / DUMP`

### 压缩

- `ZIP`
- `7Z`
- `TAR`
- `TAR.GZ`
- `TAR.BZ2`
- `TAR.XZ`

### 其他

- 自动识别压缩包类型，不需要手动选格式。
- 支持密码输入：
  - 解压加密 `ZIP / 7Z / 部分 RAR`
  - 创建加密 `ZIP / 7Z`
- 支持记住输出目录，第一次选好后，从 `QQ` 打开压缩包会顺手很多。

## 已知限制

- `RAR5` 仍可能无法解压。这是当前集成的纯 Java 方案的主要限制，代码里已经做了明确提示。
- 如果没有手动选择输出目录，应用会回落到应用自己的下载目录。

## 从 QQ 打开

1. 在 QQ 里点压缩包。
2. 选择“用其他应用打开”。
3. 选择 `Compress`。
4. 应用会自动识别格式，然后直接点“开始解压”。

## 构建

```powershell
.\gradlew.bat assembleDebug
```

调试 APK 输出位置：

```text
app/build/outputs/apk/debug/app-debug.apk
```

## 主要结构

- `app/src/main/java/com/jinx/compress/MainActivity.kt`
  UI、文件选择器、外部 `Intent` 接入
- `app/src/main/java/com/jinx/compress/ui/MainViewModel.kt`
  页面状态、压缩/解压任务调度
- `app/src/main/java/com/jinx/compress/archive/ArchiveService.kt`
  格式识别、自动解压、压缩输出
- `app/src/main/java/com/jinx/compress/storage/StorageHelper.kt`
  `content://`、SAF、临时文件和输出目录桥接
