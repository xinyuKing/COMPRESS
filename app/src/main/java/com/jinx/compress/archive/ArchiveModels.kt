package com.jinx.compress.archive

enum class DetectedArchiveType(val label: String, val canExtract: Boolean = true) {
    ZIP("ZIP"),
    ZIP_FAMILY("ZIP 系列安装包"),
    SEVEN_Z("7Z"),
    RAR("RAR"),
    RAR5_UNSUPPORTED("RAR5", canExtract = false),
    TAR("TAR"),
    AR("AR"),
    ARJ("ARJ"),
    CPIO("CPIO"),
    DUMP("DUMP"),
    GZIP("GZIP"),
    BZIP2("BZIP2"),
    XZ("XZ"),
    LZMA("LZMA"),
    LZ("Z"),
    DEFLATE("DEFLATE"),
    LZ4("LZ4"),
    ZSTANDARD("Zstandard"),
    UNKNOWN("未知格式", canExtract = false),
}

data class DetectionResult(
    val type: DetectedArchiveType,
    val label: String,
    val note: String? = null,
)

data class ExtractionSummary(
    val detection: DetectionResult,
    val fileCount: Int,
    val directoryCount: Int,
)

data class CompressionSummary(
    val format: OutputArchiveFormat,
    val archiveSizeBytes: Long,
)

enum class OutputArchiveFormat(
    val label: String,
    val extension: String,
    val supportsPassword: Boolean,
) {
    ZIP("ZIP", ".zip", true),
    SEVEN_Z("7Z", ".7z", true),
    TAR("TAR", ".tar", false),
    TAR_GZ("TAR.GZ", ".tar.gz", false),
    TAR_BZ2("TAR.BZ2", ".tar.bz2", false),
    TAR_XZ("TAR.XZ", ".tar.xz", false),
}
