package com.jinx.compress.archive

import com.github.junrar.Junrar
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.CompressionLevel
import net.lingala.zip4j.model.enums.CompressionMethod
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.ArchiveEntry
import org.apache.commons.compress.archivers.ArchiveInputStream
import org.apache.commons.compress.archivers.ArchiveStreamFactory
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.CompressorException
import org.apache.commons.compress.compressors.CompressorStreamFactory
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream

class ArchiveService {

    fun detect(file: File): DetectionResult {
        val signature = readSignature(file, 12)
        if (SevenZFile.matches(signature, signature.size)) {
            return DetectionResult(DetectedArchiveType.SEVEN_Z, "7Z")
        }
        if (matches(signature, RAR5_SIGNATURE)) {
            return DetectionResult(
                type = DetectedArchiveType.RAR5_UNSUPPORTED,
                label = "RAR5",
                note = "当前集成的纯 Java 方案暂不支持 RAR5，传统 RAR4 可以解压。",
            )
        }
        if (matches(signature, RAR4_SIGNATURE)) {
            return DetectionResult(
                type = DetectedArchiveType.RAR,
                label = "RAR",
                note = "RAR 支持取决于压缩包版本，传统 RAR4 更稳定。",
            )
        }
        if (looksLikeZip(signature)) {
            return detectZipFamily(file.name)
        }

        buffered(file).use { input ->
            try {
                return mapArchiveType(ArchiveStreamFactory.detect(input))
            } catch (_: Exception) {
                input.reset()
            }

            try {
                return mapCompressorType(CompressorStreamFactory.detect(input))
            } catch (_: Exception) {
                input.reset()
            }
        }

        return DetectionResult(DetectedArchiveType.UNKNOWN, "未知格式", "无法根据文件头识别归档类型。")
    }

    fun extractAuto(
        sourceArchive: File,
        outputDir: File,
        password: String?,
        depth: Int = 0,
    ): ExtractionSummary {
        require(depth <= 4) { "检测到异常嵌套层级，已停止继续解压。" }
        outputDir.mkdirs()

        val detection = detect(sourceArchive)
        when (detection.type) {
            DetectedArchiveType.ZIP,
            DetectedArchiveType.ZIP_FAMILY,
            -> extractZip(sourceArchive, outputDir, password)

            DetectedArchiveType.SEVEN_Z -> extractSevenZ(sourceArchive, outputDir, password)
            DetectedArchiveType.RAR -> extractRar(sourceArchive, outputDir, password)
            DetectedArchiveType.RAR5_UNSUPPORTED -> {
                throw IllegalArgumentException(detection.note ?: "当前不支持此 RAR 版本。")
            }

            DetectedArchiveType.TAR,
            DetectedArchiveType.AR,
            DetectedArchiveType.ARJ,
            DetectedArchiveType.CPIO,
            DetectedArchiveType.DUMP,
            -> extractArchiveStream(sourceArchive, outputDir, detection)

            DetectedArchiveType.GZIP,
            DetectedArchiveType.BZIP2,
            DetectedArchiveType.XZ,
            DetectedArchiveType.LZMA,
            DetectedArchiveType.LZ,
            DetectedArchiveType.DEFLATE,
            DetectedArchiveType.LZ4,
            DetectedArchiveType.ZSTANDARD,
            -> extractCompressedLayer(sourceArchive, outputDir, detection, password, depth)

            DetectedArchiveType.UNKNOWN -> {
                throw IllegalArgumentException("未识别到可解压的格式。")
            }
        }

        return countExtraction(outputDir, detection)
    }

    fun compress(
        stagedEntries: List<File>,
        format: OutputArchiveFormat,
        outputFile: File,
        password: String?,
    ): CompressionSummary {
        require(stagedEntries.isNotEmpty()) { "请先选择要压缩的文件或文件夹。" }
        outputFile.parentFile?.mkdirs()

        when (format) {
            OutputArchiveFormat.ZIP -> createZip(stagedEntries, outputFile, password)
            OutputArchiveFormat.SEVEN_Z -> createSevenZ(stagedEntries, outputFile, password)
            OutputArchiveFormat.TAR -> createTarVariant(stagedEntries, outputFile, null)
            OutputArchiveFormat.TAR_GZ -> createTarVariant(stagedEntries, outputFile, CompressorStreamFactory.GZIP)
            OutputArchiveFormat.TAR_BZ2 -> createTarVariant(stagedEntries, outputFile, CompressorStreamFactory.BZIP2)
            OutputArchiveFormat.TAR_XZ -> createTarVariant(stagedEntries, outputFile, CompressorStreamFactory.XZ)
        }

        return CompressionSummary(format = format, archiveSizeBytes = outputFile.length())
    }

    fun suggestExtractionFolderName(displayName: String): String {
        val lower = displayName.lowercase()
        val candidates = listOf(
            ".tar.gz",
            ".tar.bz2",
            ".tar.xz",
            ".tgz",
            ".tbz2",
            ".txz",
            ".zip",
            ".7z",
            ".rar",
            ".tar",
            ".gz",
            ".bz2",
            ".xz",
            ".lzma",
            ".zst",
            ".lz4",
            ".apk",
            ".jar",
            ".xapk",
            ".apks",
            ".apkm",
        )
        val stripped = candidates.firstOrNull { lower.endsWith(it) }?.let {
            displayName.dropLast(it.length)
        } ?: displayName.substringBeforeLast('.', displayName)
        return stripped.ifBlank { "unpacked" }
    }

    private fun createZip(entries: List<File>, outputFile: File, password: String?) {
        val zipFile = if (password.isNullOrBlank()) {
            ZipFile(outputFile)
        } else {
            ZipFile(outputFile, password.toCharArray())
        }
        val parameters = ZipParameters().apply {
            compressionMethod = CompressionMethod.DEFLATE
            compressionLevel = CompressionLevel.NORMAL
            if (!password.isNullOrBlank()) {
                isEncryptFiles = true
                encryptionMethod = EncryptionMethod.AES
            }
        }

        entries.sortedBy { it.name.lowercase() }.forEach { entry ->
            if (entry.isDirectory) {
                zipFile.addFolder(entry, ZipParameters(parameters))
            } else {
                zipFile.addFile(entry, ZipParameters(parameters))
            }
        }
    }

    private fun createSevenZ(entries: List<File>, outputFile: File, password: String?) {
        val sevenZ = if (password.isNullOrBlank()) {
            SevenZOutputFile(outputFile)
        } else {
            SevenZOutputFile(outputFile, password.toCharArray())
        }

        sevenZ.use { out ->
            entries.sortedBy { it.name.lowercase() }.forEach { entry ->
                addToSevenZ(out, entry, entry.name)
            }
            out.finish()
        }
    }

    private fun addToSevenZ(out: SevenZOutputFile, file: File, relativeName: String) {
        val entryName = normalizeArchivePath(relativeName, keepTrailingSlash = file.isDirectory)
        val entry = out.createArchiveEntry(file, entryName)
        out.putArchiveEntry(entry)
        if (file.isFile) {
            file.inputStream().use(out::write)
        }
        out.closeArchiveEntry()

        if (file.isDirectory) {
            file.listFiles()
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { child ->
                    addToSevenZ(out, child, "$relativeName/${child.name}")
                }
        }
    }

    private fun createTarVariant(
        entries: List<File>,
        outputFile: File,
        compressorName: String?,
    ) {
        FileOutputStream(outputFile).use { fileStream ->
            val maybeCompressed = wrapCompressor(fileStream, compressorName)
            maybeCompressed.use { wrapped ->
                TarArchiveOutputStream(wrapped).use { tar ->
                    tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                    tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX)
                    tar.setAddPaxHeadersForNonAsciiNames(true)
                    entries.sortedBy { it.name.lowercase() }.forEach { entry ->
                        addToTar(tar, entry, entry.name)
                    }
                    tar.finish()
                }
            }
        }
    }

    private fun addToTar(tar: TarArchiveOutputStream, file: File, relativeName: String) {
        val entryName = normalizeArchivePath(relativeName, keepTrailingSlash = file.isDirectory)
        val entry = tar.createArchiveEntry(file, entryName)
        tar.putArchiveEntry(entry)
        if (file.isFile) {
            file.inputStream().use { input -> input.copyTo(tar) }
        }
        tar.closeArchiveEntry()

        if (file.isDirectory) {
            file.listFiles()
                ?.sortedBy { it.name.lowercase() }
                ?.forEach { child ->
                    addToTar(tar, child, "$relativeName/${child.name}")
                }
        }
    }

    private fun extractZip(sourceArchive: File, outputDir: File, password: String?) {
        val zipFile = if (password.isNullOrBlank()) {
            ZipFile(sourceArchive)
        } else {
            ZipFile(sourceArchive, password.toCharArray())
        }
        zipFile.extractAll(outputDir.absolutePath)
    }

    private fun extractRar(sourceArchive: File, outputDir: File, password: String?) {
        if (password.isNullOrBlank()) {
            Junrar.extract(sourceArchive, outputDir)
        } else {
            Junrar.extract(sourceArchive, outputDir, password)
        }
    }

    private fun extractSevenZ(sourceArchive: File, outputDir: File, password: String?) {
        val sevenZFile = if (password.isNullOrBlank()) {
            SevenZFile(sourceArchive)
        } else {
            SevenZFile(sourceArchive, password.toCharArray())
        }

        sevenZFile.use { sevenZ ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val entry = sevenZ.nextEntry ?: break
                val output = resolveEntryFile(outputDir, entry.name ?: continue, entry.isDirectory)
                if (entry.isDirectory) {
                    output.mkdirs()
                    continue
                }
                output.parentFile?.mkdirs()
                FileOutputStream(output).use { fileOut ->
                    while (true) {
                        val read = sevenZ.read(buffer)
                        if (read <= 0) break
                        fileOut.write(buffer, 0, read)
                    }
                }
            }
        }
    }

    private fun extractArchiveStream(
        sourceArchive: File,
        outputDir: File,
        detection: DetectionResult,
    ) {
        buffered(sourceArchive).use { input ->
            val archiveName = archiveFactoryName(detection.type)
            val archiveStream: ArchiveInputStream<out ArchiveEntry> =
                ArchiveStreamFactory().createArchiveInputStream(archiveName, input)
            archiveStream.use { archive ->
                while (true) {
                    val entry = archive.nextEntry ?: break
                    if (!archive.canReadEntryData(entry)) {
                        continue
                    }
                    writeArchiveEntry(outputDir, archive, entry)
                }
            }
        }
    }

    private fun writeArchiveEntry(
        outputDir: File,
        archiveStream: ArchiveInputStream<out ArchiveEntry>,
        entry: ArchiveEntry,
    ) {
        val output = resolveEntryFile(outputDir, entry.name, entry.isDirectory)
        if (entry.isDirectory) {
            output.mkdirs()
            return
        }
        output.parentFile?.mkdirs()
        FileOutputStream(output).use { fileOut ->
            archiveStream.copyTo(fileOut)
        }
    }

    private fun extractCompressedLayer(
        sourceArchive: File,
        outputDir: File,
        detection: DetectionResult,
        password: String?,
        depth: Int,
    ) {
        val compressorName = compressorFactoryName(detection.type)
        val intermediate = File(sourceArchive.parentFile, deriveDecompressedName(sourceArchive.name, detection.type))

        buffered(sourceArchive).use { input ->
            val compressorInput = CompressorStreamFactory().createCompressorInputStream(compressorName, input)
            compressorInput.use { compressed ->
                FileOutputStream(intermediate).use { output ->
                    compressed.copyTo(output)
                }
            }
        }

        val innerDetection = detect(intermediate)
        if (innerDetection.type == DetectedArchiveType.UNKNOWN) {
            val target = resolveEntryFile(outputDir, intermediate.name, isDirectory = false)
            target.parentFile?.mkdirs()
            intermediate.copyTo(target, overwrite = true)
            intermediate.delete()
            return
        }

        extractAuto(intermediate, outputDir, password, depth + 1)
        intermediate.delete()
    }

    private fun buffered(file: File): BufferedInputStream {
        return BufferedInputStream(FileInputStream(file)).apply {
            mark(128 * 1024)
        }
    }

    private fun readSignature(file: File, size: Int): ByteArray {
        val buffer = ByteArray(size)
        FileInputStream(file).use { input ->
            val count = input.read(buffer)
            return if (count > 0) buffer.copyOf(count) else ByteArray(0)
        }
    }

    private fun detectZipFamily(fileName: String): DetectionResult {
        return when (fileName.substringAfterLast('.', "").lowercase()) {
            "apk", "jar", "xapk", "apks", "apkm" -> DetectionResult(
                type = DetectedArchiveType.ZIP_FAMILY,
                label = fileName.substringAfterLast('.').uppercase() + " (ZIP-based)",
                note = "这是基于 ZIP 的包体，应用会按 ZIP 方式自动解包。",
            )

            else -> DetectionResult(DetectedArchiveType.ZIP, "ZIP")
        }
    }

    private fun countExtraction(outputDir: File, detection: DetectionResult): ExtractionSummary {
        var files = 0
        var dirs = 0
        outputDir.walkTopDown().forEach { file ->
            if (file == outputDir) return@forEach
            if (file.isDirectory) dirs += 1 else files += 1
        }
        return ExtractionSummary(detection = detection, fileCount = files, directoryCount = dirs)
    }

    private fun resolveEntryFile(outputRoot: File, rawName: String, isDirectory: Boolean): File {
        val sanitized = sanitizeRelativePath(rawName)
        require(sanitized.isNotBlank()) { "归档中的条目名称为空或不安全：$rawName" }
        val output = File(outputRoot, sanitized)
        val canonicalRoot = outputRoot.canonicalFile
        val canonicalOutput = output.canonicalFile
        require(canonicalOutput.path.startsWith(canonicalRoot.path)) {
            "检测到可疑路径穿越条目：$rawName"
        }
        if (isDirectory) {
            canonicalOutput.mkdirs()
        }
        return canonicalOutput
    }

    private fun sanitizeRelativePath(rawPath: String): String {
        val normalized = rawPath
            .replace('\\', '/')
            .trim()
            .trimStart('/')

        return normalized
            .split('/')
            .filter { part ->
                part.isNotBlank() && part != "." && part != ".."
            }
            .joinToString("/")
    }

    private fun normalizeArchivePath(path: String, keepTrailingSlash: Boolean): String {
        val normalized = sanitizeRelativePath(path)
        return if (keepTrailingSlash && normalized.isNotEmpty() && !normalized.endsWith('/')) {
            "$normalized/"
        } else {
            normalized
        }
    }

    private fun wrapCompressor(output: OutputStream, compressorName: String?): OutputStream {
        if (compressorName == null) {
            return output
        }
        return try {
            CompressorStreamFactory().createCompressorOutputStream(compressorName, output)
        } catch (exception: CompressorException) {
            throw IOException("当前环境无法创建 $compressorName 压缩输出流。", exception)
        }
    }

    private fun archiveFactoryName(type: DetectedArchiveType): String {
        return when (type) {
            DetectedArchiveType.TAR -> ArchiveStreamFactory.TAR
            DetectedArchiveType.AR -> ArchiveStreamFactory.AR
            DetectedArchiveType.ARJ -> ArchiveStreamFactory.ARJ
            DetectedArchiveType.CPIO -> ArchiveStreamFactory.CPIO
            DetectedArchiveType.DUMP -> ArchiveStreamFactory.DUMP
            else -> error("Unsupported archive input type: $type")
        }
    }

    private fun compressorFactoryName(type: DetectedArchiveType): String {
        return when (type) {
            DetectedArchiveType.GZIP -> CompressorStreamFactory.GZIP
            DetectedArchiveType.BZIP2 -> CompressorStreamFactory.BZIP2
            DetectedArchiveType.XZ -> CompressorStreamFactory.XZ
            DetectedArchiveType.LZMA -> CompressorStreamFactory.LZMA
            DetectedArchiveType.LZ -> CompressorStreamFactory.Z
            DetectedArchiveType.DEFLATE -> CompressorStreamFactory.DEFLATE
            DetectedArchiveType.LZ4 -> CompressorStreamFactory.LZ4_FRAMED
            DetectedArchiveType.ZSTANDARD -> CompressorStreamFactory.ZSTANDARD
            else -> error("Unsupported compressor input type: $type")
        }
    }

    private fun deriveDecompressedName(fileName: String, type: DetectedArchiveType): String {
        val lower = fileName.lowercase()
        return when {
            lower.endsWith(".tgz") -> fileName.dropLast(4) + ".tar"
            lower.endsWith(".tbz2") -> fileName.dropLast(5) + ".tar"
            lower.endsWith(".txz") -> fileName.dropLast(4) + ".tar"
            lower.endsWith(".tar.gz") -> fileName.dropLast(3)
            lower.endsWith(".tar.bz2") -> fileName.dropLast(4)
            lower.endsWith(".tar.xz") -> fileName.dropLast(3)
            lower.endsWith(".gz") -> fileName.dropLast(3)
            lower.endsWith(".bz2") -> fileName.dropLast(4)
            lower.endsWith(".xz") -> fileName.dropLast(3)
            lower.endsWith(".lzma") -> fileName.dropLast(5)
            lower.endsWith(".zst") -> fileName.dropLast(4)
            lower.endsWith(".lz4") -> fileName.dropLast(4)
            lower.endsWith(".z") -> fileName.dropLast(2)
            else -> "decompressed_${type.label.lowercase()}_${fileName.substringBeforeLast('.', fileName)}"
        }.ifBlank { "decompressed.bin" }
    }

    private fun mapArchiveType(archiveType: String): DetectionResult {
        return when (archiveType.lowercase()) {
            ArchiveStreamFactory.TAR -> DetectionResult(DetectedArchiveType.TAR, "TAR")
            ArchiveStreamFactory.AR -> DetectionResult(DetectedArchiveType.AR, "AR")
            ArchiveStreamFactory.ARJ -> DetectionResult(DetectedArchiveType.ARJ, "ARJ")
            ArchiveStreamFactory.CPIO -> DetectionResult(DetectedArchiveType.CPIO, "CPIO")
            ArchiveStreamFactory.DUMP -> DetectionResult(DetectedArchiveType.DUMP, "DUMP")
            ArchiveStreamFactory.ZIP -> DetectionResult(DetectedArchiveType.ZIP, "ZIP")
            ArchiveStreamFactory.SEVEN_Z -> DetectionResult(DetectedArchiveType.SEVEN_Z, "7Z")
            else -> DetectionResult(DetectedArchiveType.UNKNOWN, archiveType)
        }
    }

    private fun mapCompressorType(compressorType: String): DetectionResult {
        return when (compressorType.lowercase()) {
            CompressorStreamFactory.GZIP -> DetectionResult(DetectedArchiveType.GZIP, "GZIP")
            CompressorStreamFactory.BZIP2 -> DetectionResult(DetectedArchiveType.BZIP2, "BZIP2")
            CompressorStreamFactory.XZ -> DetectionResult(DetectedArchiveType.XZ, "XZ")
            CompressorStreamFactory.LZMA -> DetectionResult(DetectedArchiveType.LZMA, "LZMA")
            CompressorStreamFactory.Z -> DetectionResult(DetectedArchiveType.LZ, "Z")
            CompressorStreamFactory.DEFLATE -> DetectionResult(DetectedArchiveType.DEFLATE, "DEFLATE")
            CompressorStreamFactory.LZ4_FRAMED -> DetectionResult(DetectedArchiveType.LZ4, "LZ4")
            CompressorStreamFactory.ZSTANDARD -> DetectionResult(DetectedArchiveType.ZSTANDARD, "Zstandard")
            else -> DetectionResult(DetectedArchiveType.UNKNOWN, compressorType)
        }
    }

    private fun looksLikeZip(signature: ByteArray): Boolean {
        return signature.size >= 4 && ZIP_SIGNATURES.any { matches(signature, it) }
    }

    private fun matches(bytes: ByteArray, signature: ByteArray): Boolean {
        if (bytes.size < signature.size) {
            return false
        }
        return signature.indices.all { index -> bytes[index] == signature[index] }
    }

    private companion object {
        val ZIP_SIGNATURES = listOf(
            byteArrayOf(0x50, 0x4B, 0x03, 0x04),
            byteArrayOf(0x50, 0x4B, 0x05, 0x06),
            byteArrayOf(0x50, 0x4B, 0x07, 0x08),
        )

        val RAR4_SIGNATURE = byteArrayOf(
            0x52,
            0x61,
            0x72,
            0x21,
            0x1A,
            0x07,
            0x00,
        )

        val RAR5_SIGNATURE = byteArrayOf(
            0x52,
            0x61,
            0x72,
            0x21,
            0x1A,
            0x07,
            0x01,
            0x00,
        )
    }
}
