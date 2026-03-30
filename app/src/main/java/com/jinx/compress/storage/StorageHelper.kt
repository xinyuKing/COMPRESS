package com.jinx.compress.storage

import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class DirectoryExportResult(
    val displayPath: String,
    val openUri: Uri? = null,
)

class StorageHelper(private val context: Context) {

    fun createWorkspace(prefix: String): File {
        return File(context.cacheDir, "${prefix}_${System.currentTimeMillis()}").apply {
            mkdirs()
        }
    }

    fun queryDisplayName(uri: Uri): String {
        if (uri.scheme == "file") {
            return File(uri.path.orEmpty()).name.ifBlank { "archive.bin" }
        }

        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) {
                    val name = cursor.getString(index)
                    if (!name.isNullOrBlank()) {
                        return name
                    }
                }
            }

        return uri.lastPathSegment?.substringAfterLast('/') ?: "archive.bin"
    }

    fun copyUriToFile(uri: Uri, targetFile: File) {
        targetFile.parentFile?.mkdirs()
        if (uri.scheme == "file") {
            File(uri.path.orEmpty()).copyTo(targetFile, overwrite = true)
            return
        }

        context.contentResolver.openInputStream(uri)?.use { input ->
            FileOutputStream(targetFile).use { output ->
                input.copyTo(output)
            }
        } ?: error("无法打开输入文件：$uri")
    }

    fun stageSelectedFiles(uris: List<Uri>, stagingDir: File): List<File> {
        stagingDir.mkdirs()
        return uris.map { uri ->
            val target = uniqueFile(stagingDir, queryDisplayName(uri))
            copyUriToFile(uri, target)
            target
        }
    }

    fun stageTree(treeUri: Uri, stagingDir: File): File {
        val treeDoc = requireNotNull(DocumentFile.fromTreeUri(context, treeUri)) {
            "无法读取所选文件夹。"
        }
        val rootName = treeDoc.name?.ifBlank { "folder" } ?: "folder"
        val rootDir = File(stagingDir, sanitizeName(rootName)).apply { mkdirs() }
        copyDocumentTree(treeDoc, rootDir)
        return rootDir
    }

    fun copyDirectoryToPreferredLocation(
        sourceDir: File,
        preferredTreeUri: Uri?,
        outputRootName: String,
    ): DirectoryExportResult {
        return if (preferredTreeUri != null) {
            copyDirectoryToTree(sourceDir, preferredTreeUri, outputRootName)
        } else {
            copyDirectoryToDefaultStorage(sourceDir, outputRootName)
        }
    }

    fun copyDirectoryToDefaultStorage(sourceDir: File, outputRootName: String): DirectoryExportResult {
        val baseDir = context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir
        val exportRoot = uniqueDirectory(File(baseDir, "COMPRESS"), sanitizeName(outputRootName))
        exportRoot.mkdirs()
        copyDirectoryContents(sourceDir, exportRoot)
        return DirectoryExportResult(displayPath = exportRoot.absolutePath)
    }

    fun copyDirectoryToTree(
        sourceDir: File,
        treeUri: Uri,
        outputRootName: String,
    ): DirectoryExportResult {
        val treeDoc = requireNotNull(DocumentFile.fromTreeUri(context, treeUri)) {
            "无法写入目标目录。"
        }
        val outputRoot = uniqueDirectory(treeDoc, sanitizeName(outputRootName))
        copyDirectoryContentsToDocument(sourceDir, outputRoot)
        return DirectoryExportResult(
            displayPath = treeDoc.name?.let { "$it/${outputRoot.name}" } ?: outputRoot.name.orEmpty(),
            openUri = outputRoot.uri,
        )
    }

    fun copyFileToUri(sourceFile: File, targetUri: Uri) {
        context.contentResolver.openOutputStream(targetUri, "w")?.use { output ->
            FileInputStream(sourceFile).use { input ->
                input.copyTo(output)
            }
        } ?: error("无法写入目标文件：$targetUri")
    }

    private fun copyDocumentTree(document: DocumentFile, targetDir: File) {
        document.listFiles().forEach { child ->
            val name = sanitizeName(child.name ?: "item")
            val target = File(targetDir, name)
            if (child.isDirectory) {
                target.mkdirs()
                copyDocumentTree(child, target)
            } else {
                child.uri.let { copyUriToFile(it, target) }
            }
        }
    }

    private fun copyDirectoryContents(sourceDir: File, targetDir: File) {
        sourceDir.listFiles()?.forEach { child ->
            val target = File(targetDir, child.name)
            if (child.isDirectory) {
                target.mkdirs()
                copyDirectoryContents(child, target)
            } else {
                target.parentFile?.mkdirs()
                child.copyTo(target, overwrite = true)
            }
        }
    }

    private fun copyDirectoryContentsToDocument(sourceDir: File, targetDir: DocumentFile) {
        sourceDir.listFiles()?.forEach { child ->
            if (child.isDirectory) {
                val directory = findOrCreateDirectory(targetDir, child.name)
                copyDirectoryContentsToDocument(child, directory)
            } else {
                val extension = child.extension.takeIf { it.isNotBlank() }
                val mime = extension?.let { "application/octet-stream" } ?: "application/octet-stream"
                val fileDoc = targetDir.createFile(mime, child.name) ?: error("无法创建文件：${child.name}")
                context.contentResolver.openOutputStream(fileDoc.uri, "w")?.use { output ->
                    FileInputStream(child).use { input ->
                        input.copyTo(output)
                    }
                } ?: error("无法写入导出文件：${child.name}")
            }
        }
    }

    private fun findOrCreateDirectory(parent: DocumentFile, preferredName: String): DocumentFile {
        parent.findFile(preferredName)?.takeIf { it.isDirectory }?.let { return it }
        return parent.createDirectory(preferredName) ?: error("无法创建目录：$preferredName")
    }

    private fun uniqueDirectory(parent: File, preferredName: String): File {
        var index = 0
        while (true) {
            val candidateName = if (index == 0) preferredName else "$preferredName ($index)"
            val candidate = File(parent, candidateName)
            if (!candidate.exists()) {
                return candidate
            }
            index += 1
        }
    }

    private fun uniqueDirectory(parent: DocumentFile, preferredName: String): DocumentFile {
        var index = 0
        while (true) {
            val candidateName = if (index == 0) preferredName else "$preferredName ($index)"
            val existing = parent.findFile(candidateName)
            if (existing == null) {
                return parent.createDirectory(candidateName)
                    ?: error("无法创建目录：$candidateName")
            }
            if (existing.isDirectory) {
                index += 1
                continue
            }
            index += 1
        }
    }

    private fun uniqueFile(parent: File, preferredName: String): File {
        val cleanName = sanitizeName(preferredName)
        val base = cleanName.substringBeforeLast('.', cleanName)
        val ext = cleanName.substringAfterLast('.', "")
        var index = 0
        while (true) {
            val fileName = buildString {
                append(if (index == 0) base else "$base ($index)")
                if (ext.isNotBlank()) {
                    append('.')
                    append(ext)
                }
            }
            val candidate = File(parent, fileName)
            if (!candidate.exists()) {
                return candidate
            }
            index += 1
        }
    }

    private fun sanitizeName(name: String): String {
        return name
            .replace('/', '_')
            .replace('\\', '_')
            .ifBlank { "item" }
    }
}
