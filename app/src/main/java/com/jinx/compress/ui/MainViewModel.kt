package com.jinx.compress.ui

import android.app.Application
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.jinx.compress.archive.ArchiveService
import com.jinx.compress.archive.DetectionResult
import com.jinx.compress.archive.OutputArchiveFormat
import com.jinx.compress.storage.DirectoryExportResult
import com.jinx.compress.storage.StorageHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val storageHelper = StorageHelper(application)
    private val archiveService = ArchiveService()
    private val preferences = application.getSharedPreferences(PREFS_NAME, Application.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    init {
        restoreOutputTree()
    }

    fun onPasswordChanged(value: String) {
        _uiState.update { it.copy(password = value) }
    }

    fun onCompressionFormatSelected(format: OutputArchiveFormat) {
        _uiState.update { state ->
            state.copy(compressionFormat = format)
        }
    }

    fun onArchiveSelected(uri: Uri, openedExternally: Boolean) {
        val displayName = storageHelper.queryDisplayName(uri)
        _uiState.update { state ->
            state.copy(
                selectedArchive = SelectedArchive(
                    uri = uri,
                    displayName = displayName,
                    openedExternally = openedExternally,
                    detection = null,
                ),
                extractionResult = null,
                status = UiStatus(
                    tone = StatusTone.WORKING,
                    title = "正在识别压缩包",
                    detail = displayName,
                ),
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            inspectArchive(uri, displayName, openedExternally)
        }
    }

    fun onCompressionFilesSelected(uris: List<Uri>) {
        if (uris.isEmpty()) {
            return
        }
        val names = uris.map(storageHelper::queryDisplayName)
        _uiState.update { state ->
            state.copy(
                compressionSource = CompressionSource.Files(uris = uris, names = names),
                status = UiStatus(
                    tone = StatusTone.NEUTRAL,
                    title = "已选择待压缩文件",
                    detail = summaryForNames(names),
                ),
            )
        }
    }

    fun onCompressionFolderSelected(treeUri: Uri) {
        val label = DocumentFile.fromTreeUri(getApplication(), treeUri)?.name ?: "folder"
        _uiState.update { state ->
            state.copy(
                compressionSource = CompressionSource.Folder(treeUri = treeUri, displayName = label),
                status = UiStatus(
                    tone = StatusTone.NEUTRAL,
                    title = "已选择待压缩文件夹",
                    detail = label,
                ),
            )
        }
    }

    fun onOutputTreeSelected(treeUri: Uri) {
        val label = DocumentFile.fromTreeUri(getApplication(), treeUri)?.name ?: "外部目录"
        preferences.edit()
            .putString(KEY_OUTPUT_TREE_URI, treeUri.toString())
            .putString(KEY_OUTPUT_TREE_LABEL, label)
            .apply()
        _uiState.update { state ->
            state.copy(
                outputTreeUri = treeUri,
                outputTreeLabel = label,
                status = UiStatus(
                    tone = StatusTone.SUCCESS,
                    title = "输出目录已更新",
                    detail = label,
                ),
            )
        }
    }

    fun startExtraction() {
        val state = _uiState.value
        val selectedArchive = state.selectedArchive ?: run {
            pushError("请先选择一个压缩包。")
            return
        }
        if (state.isBusy) {
            return
        }

        _uiState.update {
            it.copy(
                isBusy = true,
                extractionResult = null,
                status = UiStatus(
                    tone = StatusTone.WORKING,
                    title = "正在解压",
                    detail = selectedArchive.displayName,
                ),
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val workspace = storageHelper.createWorkspace("extract")
            try {
                val sourceFile = File(workspace, selectedArchive.displayName)
                storageHelper.copyUriToFile(selectedArchive.uri, sourceFile)

                val extractedDir = File(workspace, "extracted").apply { mkdirs() }
                val password = state.password.takeIf { it.isNotBlank() }
                val summary = archiveService.extractAuto(sourceFile, extractedDir, password)
                val outputRootName = archiveService.suggestExtractionFolderName(selectedArchive.displayName)
                val destination = storageHelper.copyDirectoryToPreferredLocation(
                    sourceDir = extractedDir,
                    preferredTreeUri = state.outputTreeUri,
                    outputRootName = outputRootName,
                )
                val extractionResult = buildExtractionResult(
                    archiveName = selectedArchive.displayName,
                    fileCount = summary.fileCount,
                    destination = destination,
                    savedToScopedStorage = state.outputTreeUri == null,
                )
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        extractionResult = extractionResult,
                        status = UiStatus(
                            tone = StatusTone.SUCCESS,
                            title = "解压成功",
                            detail = "已解压 ${summary.fileCount} 个文件，路径：${extractionResult.jumpPath}",
                        ),
                    )
                }
            } catch (exception: Exception) {
                handleFailure("解压失败", exception)
            } finally {
                workspace.deleteRecursively()
            }
        }
    }

    fun startCompression(targetUri: Uri) {
        val state = _uiState.value
        val compressionSource = state.compressionSource ?: run {
            pushError("请先选择要压缩的文件或文件夹。")
            return
        }
        if (state.isBusy) {
            return
        }

        _uiState.update {
            it.copy(
                isBusy = true,
                status = UiStatus(
                    tone = StatusTone.WORKING,
                    title = "正在创建压缩包",
                    detail = suggestedArchiveName(),
                ),
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val workspace = storageHelper.createWorkspace("compress")
            try {
                val stagingDir = File(workspace, "staging").apply { mkdirs() }
                val stagedEntries = when (compressionSource) {
                    is CompressionSource.Files -> storageHelper.stageSelectedFiles(compressionSource.uris, stagingDir)
                    is CompressionSource.Folder -> listOf(storageHelper.stageTree(compressionSource.treeUri, stagingDir))
                }

                val localArchive = File(workspace, suggestedArchiveName())
                val password = state.password.takeIf {
                    it.isNotBlank() && state.compressionFormat.supportsPassword
                }
                val summary = archiveService.compress(
                    stagedEntries = stagedEntries,
                    format = state.compressionFormat,
                    outputFile = localArchive,
                    password = password,
                )
                storageHelper.copyFileToUri(localArchive, targetUri)
                val outputName = storageHelper.queryDisplayName(targetUri)

                val extraNote = if (!state.compressionFormat.supportsPassword && state.password.isNotBlank()) {
                    "；所选格式不支持密码，已按无密码导出"
                } else {
                    ""
                }
                _uiState.update {
                    it.copy(
                        isBusy = false,
                        status = UiStatus(
                            tone = StatusTone.SUCCESS,
                            title = "压缩完成",
                            detail = "已生成 $outputName，大小 ${summary.archiveSizeBytes / 1024} KB$extraNote",
                        ),
                    )
                }
            } catch (exception: Exception) {
                handleFailure("压缩失败", exception)
            } finally {
                workspace.deleteRecursively()
            }
        }
    }

    fun suggestedArchiveName(): String {
        val state = _uiState.value
        val baseName = when (val source = state.compressionSource) {
            is CompressionSource.Files -> {
                if (source.names.size == 1) {
                    source.names.first().substringBeforeLast('.', source.names.first())
                } else {
                    "compressed_${source.names.size}_items"
                }
            }

            is CompressionSource.Folder -> source.displayName
            null -> "archive"
        }
        return sanitizeBaseName(baseName) + state.compressionFormat.extension
    }

    private fun inspectArchive(uri: Uri, displayName: String, openedExternally: Boolean) {
        val workspace = storageHelper.createWorkspace("inspect")
        try {
            val sourceFile = File(workspace, displayName)
            storageHelper.copyUriToFile(uri, sourceFile)
            val detection = archiveService.detect(sourceFile)
            _uiState.update { state ->
                state.copy(
                    selectedArchive = SelectedArchive(
                        uri = uri,
                        displayName = displayName,
                        openedExternally = openedExternally,
                        detection = detection,
                    ),
                    status = UiStatus(
                        tone = if (detection.type.canExtract) StatusTone.SUCCESS else StatusTone.WARNING,
                        title = if (openedExternally) "已接收外部文件" else "压缩包已就绪",
                        detail = buildDetectionDetail(displayName, detection),
                    ),
                )
            }
        } catch (exception: Exception) {
            _uiState.update { state ->
                state.copy(
                    selectedArchive = SelectedArchive(
                        uri = uri,
                        displayName = displayName,
                        openedExternally = openedExternally,
                        detection = null,
                    ),
                    status = UiStatus(
                        tone = StatusTone.ERROR,
                        title = "识别失败",
                        detail = humanMessage(exception),
                    ),
                )
            }
        } finally {
            workspace.deleteRecursively()
        }
    }

    private fun restoreOutputTree() {
        val uriString = preferences.getString(KEY_OUTPUT_TREE_URI, null) ?: return
        val label = preferences.getString(KEY_OUTPUT_TREE_LABEL, "外部目录") ?: "外部目录"
        runCatching { Uri.parse(uriString) }
            .onSuccess { uri ->
                _uiState.update { state ->
                    state.copy(outputTreeUri = uri, outputTreeLabel = label)
                }
            }
    }

    private fun buildExtractionResult(
        archiveName: String,
        fileCount: Int,
        destination: DirectoryExportResult,
        savedToScopedStorage: Boolean,
    ): ExtractionResult {
        return ExtractionResult(
            archiveName = archiveName,
            fileCount = fileCount,
            jumpPath = destination.displayPath,
            openUri = destination.openUri,
            locationHint = if (savedToScopedStorage) {
                "当前保存到应用下载目录。若希望一键跳转到文件管理器，建议先在上方设置输出目录。"
            } else {
                "可直接点击“打开位置”继续查看解压结果。"
            },
            completedAtMillis = System.currentTimeMillis(),
        )
    }

    private fun handleFailure(title: String, exception: Exception) {
        _uiState.update {
            it.copy(
                isBusy = false,
                extractionResult = null,
                status = UiStatus(
                    tone = StatusTone.ERROR,
                    title = title,
                    detail = humanMessage(exception),
                ),
            )
        }
    }

    private fun pushError(message: String) {
        _uiState.update {
            it.copy(
                status = UiStatus(
                    tone = StatusTone.ERROR,
                    title = "操作未完成",
                    detail = message,
                ),
            )
        }
    }

    private fun buildDetectionDetail(displayName: String, detection: DetectionResult): String {
        return buildString {
            append(displayName)
            append(" -> ")
            append(detection.label)
            detection.note?.let {
                append("，")
                append(it)
            }
        }
    }

    private fun humanMessage(exception: Exception): String {
        val raw = exception.message.orEmpty()
        val name = exception::class.java.simpleName
        return when {
            raw.contains("password", ignoreCase = true) -> "压缩包需要密码，或者输入的密码不正确。"
            name.contains("UnsupportedRarV5", ignoreCase = true) -> "当前版本暂不支持 RAR5，传统 RAR4 更稳定。"
            name.contains("ZipException", ignoreCase = true) && raw.contains("encrypted", ignoreCase = true) -> "这是加密 ZIP，请先输入正确密码。"
            raw.isNotBlank() -> raw
            else -> "发生未知错误：$name"
        }
    }

    private fun summaryForNames(names: List<String>): String {
        return if (names.size == 1) {
            names.first()
        } else {
            "${names.first()} 等 ${names.size} 项"
        }
    }

    private fun sanitizeBaseName(value: String): String {
        return value
            .replace('/', '_')
            .replace('\\', '_')
            .replace(':', '_')
            .ifBlank { "archive" }
    }

    private companion object {
        const val PREFS_NAME = "compress_preferences"
        const val KEY_OUTPUT_TREE_URI = "output_tree_uri"
        const val KEY_OUTPUT_TREE_LABEL = "output_tree_label"
    }
}

data class MainUiState(
    val selectedArchive: SelectedArchive? = null,
    val extractionResult: ExtractionResult? = null,
    val compressionSource: CompressionSource? = null,
    val compressionFormat: OutputArchiveFormat = OutputArchiveFormat.ZIP,
    val outputTreeUri: Uri? = null,
    val outputTreeLabel: String = "未设置，默认回落到应用下载目录",
    val password: String = "",
    val isBusy: Boolean = false,
    val status: UiStatus = UiStatus(
        tone = StatusTone.NEUTRAL,
        title = "准备就绪",
        detail = "支持从 QQ 等应用打开压缩包并自动识别格式。",
    ),
)

data class SelectedArchive(
    val uri: Uri,
    val displayName: String,
    val openedExternally: Boolean,
    val detection: DetectionResult?,
)

data class ExtractionResult(
    val archiveName: String,
    val fileCount: Int,
    val jumpPath: String,
    val openUri: Uri?,
    val locationHint: String,
    val completedAtMillis: Long,
) {
    val canOpenLocation: Boolean
        get() = openUri != null
}

sealed interface CompressionSource {
    data class Files(
        val uris: List<Uri>,
        val names: List<String>,
    ) : CompressionSource

    data class Folder(
        val treeUri: Uri,
        val displayName: String,
    ) : CompressionSource
}

data class UiStatus(
    val tone: StatusTone,
    val title: String,
    val detail: String,
)

enum class StatusTone {
    NEUTRAL,
    WORKING,
    SUCCESS,
    WARNING,
    ERROR,
}
