package com.jinx.compress

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Compress
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Unarchive
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jinx.compress.archive.OutputArchiveFormat
import com.jinx.compress.ui.CompressionSource
import com.jinx.compress.ui.ExtractionResult
import com.jinx.compress.ui.MainUiState
import com.jinx.compress.ui.MainViewModel
import com.jinx.compress.ui.StatusTone

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val uiState by viewModel.uiState.collectAsStateWithLifecycle()

            val openArchiveLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocument(),
            ) { uri ->
                uri?.let {
                    persistReadPermission(it)
                    viewModel.onArchiveSelected(it, openedExternally = false)
                }
            }

            val openFilesLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenMultipleDocuments(),
            ) { uris ->
                uris.forEach(::persistReadPermission)
                viewModel.onCompressionFilesSelected(uris)
            }

            val openFolderLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocumentTree(),
            ) { uri ->
                uri?.let {
                    persistReadWritePermission(it)
                    viewModel.onCompressionFolderSelected(it)
                }
            }

            val chooseOutputFolderLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.OpenDocumentTree(),
            ) { uri ->
                uri?.let {
                    persistReadWritePermission(it)
                    viewModel.onOutputTreeSelected(it)
                }
            }

            val createArchiveLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("application/octet-stream"),
            ) { uri ->
                uri?.let(viewModel::startCompression)
            }

            Surface(modifier = Modifier.fillMaxSize()) {
                CompressScreen(
                    uiState = uiState,
                    onPickArchive = { openArchiveLauncher.launch(arrayOf("*/*")) },
                    onPickOutputFolder = { chooseOutputFolderLauncher.launch(null) },
                    onPickCompressFiles = { openFilesLauncher.launch(arrayOf("*/*")) },
                    onPickCompressFolder = { openFolderLauncher.launch(null) },
                    onExtract = viewModel::startExtraction,
                    onFormatSelected = viewModel::onCompressionFormatSelected,
                    onPasswordChanged = viewModel::onPasswordChanged,
                    onOpenExtractionLocation = ::openExtractionLocation,
                    onCreateArchive = { createArchiveLauncher.launch(viewModel.suggestedArchiveName()) },
                )
            }
        }

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        if (intent == null) {
            return
        }
        when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let { uri ->
                viewModel.onArchiveSelected(uri, openedExternally = true)
            }

            Intent.ACTION_SEND -> extractSharedUri(intent)?.let { uri ->
                viewModel.onArchiveSelected(uri, openedExternally = true)
            }

            Intent.ACTION_SEND_MULTIPLE -> extractSharedUris(intent).firstOrNull()?.let { uri ->
                viewModel.onArchiveSelected(uri, openedExternally = true)
            }
        }
    }

    private fun persistReadPermission(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun persistReadWritePermission(uri: Uri) {
        runCatching {
            contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun extractSharedUri(intent: Intent): Uri? {
        return intent.getParcelableExtra(Intent.EXTRA_STREAM)
    }

    @Suppress("DEPRECATION")
    private fun extractSharedUris(intent: Intent): List<Uri> {
        return intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM) ?: emptyList()
    }

    private fun openExtractionLocation(result: ExtractionResult) {
        val targetUri = result.openUri ?: return
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(targetUri, DocumentsContract.Document.MIME_TYPE_DIR)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
        runCatching {
            startActivity(intent)
        }.onFailure {
            Toast.makeText(this, "当前设备暂不支持直接打开该目录，请按路径前往。", Toast.LENGTH_SHORT).show()
        }
    }
}

private enum class HomePage(
    val title: String,
    val subtitle: String,
) {
    EXTRACTION(
        title = "解压",
        subtitle = "输出目录和解压操作集中在这一页",
    ),
    COMPRESSION(
        title = "压缩",
        subtitle = "可选密码和压缩操作集中在这一页",
    ),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompressScreen(
    uiState: MainUiState,
    onPickArchive: () -> Unit,
    onPickOutputFolder: () -> Unit,
    onPickCompressFiles: () -> Unit,
    onPickCompressFolder: () -> Unit,
    onExtract: () -> Unit,
    onFormatSelected: (OutputArchiveFormat) -> Unit,
    onPasswordChanged: (String) -> Unit,
    onOpenExtractionLocation: (ExtractionResult) -> Unit,
    onCreateArchive: () -> Unit,
) {
    val context = LocalContext.current
    var currentPage by rememberSaveable { mutableStateOf(HomePage.EXTRACTION) }

    LaunchedEffect(uiState.extractionResult?.completedAtMillis) {
        uiState.extractionResult?.let {
            currentPage = HomePage.EXTRACTION
            Toast.makeText(context, "解压成功", Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(uiState.selectedArchive?.uri) {
        if (uiState.selectedArchive?.openedExternally == true) {
            currentPage = HomePage.EXTRACTION
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            Text("Compress")
                            Text(
                                text = currentPage.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    },
                )
                TabRow(selectedTabIndex = currentPage.ordinal) {
                    HomePage.entries.forEach { page ->
                        Tab(
                            selected = currentPage == page,
                            onClick = { currentPage = page },
                            text = { Text(page.title) },
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                StatusCard(uiState)
            }
            when (currentPage) {
                HomePage.EXTRACTION -> {
                    item {
                        OutputFolderCard(
                            label = uiState.outputTreeLabel,
                            onPickOutputFolder = onPickOutputFolder,
                        )
                    }
                    item {
                        ExtractionCard(
                            uiState = uiState,
                            onPickArchive = onPickArchive,
                            onExtract = onExtract,
                            onOpenExtractionLocation = onOpenExtractionLocation,
                        )
                    }
                }

                HomePage.COMPRESSION -> {
                    item {
                        PasswordCard(
                            value = uiState.password,
                            onValueChange = onPasswordChanged,
                        )
                    }
                    item {
                        CompressionCard(
                            uiState = uiState,
                            onPickCompressFiles = onPickCompressFiles,
                            onPickCompressFolder = onPickCompressFolder,
                            onFormatSelected = onFormatSelected,
                            onCreateArchive = onCreateArchive,
                        )
                    }
                }
            }
            item {
                SupportCard()
            }
        }
    }
}

@Composable
private fun StatusCard(uiState: MainUiState) {
    val (icon, containerColor, contentColor) = when (uiState.status.tone) {
        StatusTone.NEUTRAL -> Triple(
            Icons.Rounded.Info,
            MaterialTheme.colorScheme.surfaceVariant,
            MaterialTheme.colorScheme.onSurfaceVariant,
        )

        StatusTone.WORKING -> Triple(
            Icons.Rounded.AutoAwesome,
            MaterialTheme.colorScheme.secondaryContainer,
            MaterialTheme.colorScheme.onSecondaryContainer,
        )

        StatusTone.SUCCESS -> Triple(
            Icons.Rounded.CheckCircle,
            MaterialTheme.colorScheme.primaryContainer,
            MaterialTheme.colorScheme.onPrimaryContainer,
        )

        StatusTone.WARNING -> Triple(
            Icons.Rounded.WarningAmber,
            MaterialTheme.colorScheme.tertiaryContainer,
            MaterialTheme.colorScheme.onTertiaryContainer,
        )

        StatusTone.ERROR -> Triple(
            Icons.Rounded.ErrorOutline,
            MaterialTheme.colorScheme.errorContainer,
            MaterialTheme.colorScheme.onErrorContainer,
        )
    }

    Card(
        colors = CardDefaults.cardColors(
            containerColor = containerColor,
            contentColor = contentColor,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
            )
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = uiState.status.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = uiState.status.detail,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun OutputFolderCard(
    label: String,
    onPickOutputFolder: () -> Unit,
) {
    InfoCard(
        title = "输出目录",
        subtitle = "建议先选择一次，之后从 QQ 打开压缩包可以更顺手地一键解压。",
        icon = Icons.Rounded.FolderOpen,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(modifier = Modifier.height(12.dp))
        OutlinedButton(onClick = onPickOutputFolder) {
            Icon(Icons.Rounded.Folder, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("选择输出目录")
        }
    }
}

@Composable
private fun PasswordCard(
    value: String,
    onValueChange: (String) -> Unit,
) {
    InfoCard(
        title = "可选密码",
        subtitle = "用于解压加密 ZIP / 7Z / 部分 RAR，也可给 ZIP 与 7Z 压缩包加密。",
        icon = Icons.Rounded.Lock,
    ) {
        OutlinedTextField(
            modifier = Modifier.fillMaxWidth(),
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            label = { Text("密码") },
            visualTransformation = PasswordVisualTransformation(),
        )
    }
}

@Composable
private fun ExtractionCard(
    uiState: MainUiState,
    onPickArchive: () -> Unit,
    onExtract: () -> Unit,
    onOpenExtractionLocation: (ExtractionResult) -> Unit,
) {
    val archive = uiState.selectedArchive
    val extractionResult = uiState.extractionResult
    InfoCard(
        title = "解压",
        subtitle = "自动识别压缩包类型，不需要手动选格式。",
        icon = Icons.Rounded.Unarchive,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AssistChip(
                onClick = onPickArchive,
                label = { Text("选择压缩包") },
                leadingIcon = {
                    Icon(Icons.Rounded.FileOpen, contentDescription = null)
                },
            )
            if (archive?.openedExternally == true) {
                AssistChip(
                    onClick = {},
                    label = { Text("来自外部打开") },
                    leadingIcon = {
                        Icon(Icons.Rounded.Description, contentDescription = null)
                    },
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        if (archive == null) {
            Text(
                text = "还没有选中压缩包。你可以在这里手动选择，也可以从 QQ / 文件管理器里用“其他应用打开”直接交给本应用。",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            Text(
                text = archive.displayName,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = archive.detection?.let {
                    buildString {
                        append("识别结果：")
                        append(it.label)
                        it.note?.let { note ->
                            append("；")
                            append(note)
                        }
                    }
                } ?: "识别结果：正在分析",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(14.dp))
            Button(
                onClick = onExtract,
                enabled = !uiState.isBusy,
            ) {
                Icon(Icons.Rounded.Unarchive, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("开始解压")
            }

            extractionResult?.let { result ->
                Spacer(modifier = Modifier.height(16.dp))
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "解压成功",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${result.archiveName} 已解压，共 ${result.fileCount} 个文件。",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = "跳转路径",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                        SelectionContainer {
                            Text(
                                text = result.jumpPath,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                        Text(
                            text = result.locationHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.82f),
                        )
                        if (result.canOpenLocation) {
                            OutlinedButton(onClick = { onOpenExtractionLocation(result) }) {
                                Icon(Icons.Rounded.FolderOpen, contentDescription = null)
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("打开位置")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CompressionCard(
    uiState: MainUiState,
    onPickCompressFiles: () -> Unit,
    onPickCompressFolder: () -> Unit,
    onFormatSelected: (OutputArchiveFormat) -> Unit,
    onCreateArchive: () -> Unit,
) {
    InfoCard(
        title = "压缩",
        subtitle = "支持文件、多文件和文件夹压缩，生成 ZIP / 7Z / TAR 系列归档。",
        icon = Icons.Rounded.Compress,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onPickCompressFiles) {
                Icon(Icons.Rounded.Description, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("选择文件")
            }
            OutlinedButton(onClick = onPickCompressFolder) {
                Icon(Icons.Rounded.Folder, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text("选择文件夹")
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Text(
            text = when (val source = uiState.compressionSource) {
                is CompressionSource.Files -> "当前来源：${source.names.first()}${if (source.names.size > 1) " 等 ${source.names.size} 项" else ""}"
                is CompressionSource.Folder -> "当前来源：${source.displayName}"
                null -> "当前来源：未选择"
            },
            style = MaterialTheme.typography.bodyMedium,
        )

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutputArchiveFormat.entries.forEach { format ->
                FilterChip(
                    selected = format == uiState.compressionFormat,
                    onClick = { onFormatSelected(format) },
                    label = { Text(format.label) },
                )
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            onClick = onCreateArchive,
            enabled = !uiState.isBusy && uiState.compressionSource != null,
        ) {
            Icon(Icons.Rounded.Archive, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("生成压缩包")
        }
    }
}

@Composable
private fun SupportCard() {
    InfoCard(
        title = "格式范围",
        subtitle = "尽量覆盖常见与偏冷门归档格式，读写能力分开说明。",
        icon = Icons.Rounded.Info,
    ) {
        val lines = listOf(
            "解压：ZIP、APK/JAR/XAPK/APKS/APKM、7Z、TAR、GZIP、BZIP2、XZ、LZMA、CPIO、AR、ARJ、DUMP 等。",
            "RAR：集成了传统 RAR 方案，但现代 RAR5 仍可能无法处理，这是当前纯 Java 生态的主要限制。",
            "压缩：ZIP、7Z、TAR、TAR.GZ、TAR.BZ2、TAR.XZ。",
            "外部打开：支持 `ACTION_VIEW / ACTION_SEND`，从 QQ、文件管理器或分享菜单都能把压缩包交给本应用。",
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            lines.forEach { line ->
                Text(
                    text = line,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun InfoCard(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
                Column {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            content()
        }
    }
}
