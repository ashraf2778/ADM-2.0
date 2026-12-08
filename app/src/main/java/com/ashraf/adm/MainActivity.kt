package com.ashraf.adm

import android.os.Bundle
import android.content.Intent
import android.os.SystemClock
import com.ashraf.adm.worker.DownloadWorkScheduler
import com.ashraf.adm.controller.ActiveDownloadRegistry
import kotlinx.coroutines.CancellationException
import com.ashraf.adm.data.repository.DownloadRepository
import com.ashraf.adm.data.entity.DownloadEntity
import com.ashraf.adm.data.database.DownloadDatabaseProvider
import com.ashraf.adm.engine.storage.DownloadStorage
import com.ashraf.adm.engine.storage.StorageDirectories
import com.ashraf.adm.engine.storage.StorageResolver
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.ashraf.adm.ui.browser.BrowserTab
import com.ashraf.adm.ui.files.openDownloadedFile
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import java.io.File
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Background = Color(0xFF0B1020)
private val Panel = Color(0xFF151D31)
private val PanelLight = Color(0xFF1D2940)
private val Accent = Color(0xFF5B8CFF)
private val Muted = Color(0xFF91A0B8)
private val White = Color(0xFFF4F7FF)
private val Green = Color(0xFF36D69A)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Accent,
                    background = Background,
                    surface = Panel,
                    onBackground = White,
                    onSurface = White
                )
            ) {
                AdmHomeScreen(initialUrl = extractIncomingUrl(intent))
            }
        }
    }
}

@Composable
private fun AdmHomeScreen(initialUrl: String? = null) {
    val downloadContext = LocalContext.current
    val downloadScope = rememberCoroutineScope()
    var url by remember { mutableStateOf(initialUrl.orEmpty()) }
    var browserUrl by remember { mutableStateOf(initialUrl.orEmpty()) }
    var selectedFilter by remember { mutableStateOf("All") }

    val downloadDao = remember(downloadContext) {
        DownloadDatabaseProvider.getDatabase(downloadContext).downloadDao()
    }
    val storageDirectories = remember(downloadContext) {
        StorageDirectories.create(downloadContext)
    }
    val downloadStorage = remember(downloadContext) {
        DownloadStorage(StorageResolver(storageDirectories))
    }
    val downloads by downloadDao.observeAllDownloads()
        .collectAsState(initial = emptyList())

    val visibleDownloads = remember(downloads, selectedFilter) {
        when (selectedFilter) {
            "Queued" -> downloads.filter { it.status == DownloadEntity.STATUS_QUEUED }
            "Downloading" -> downloads.filter { it.status == DownloadEntity.STATUS_DOWNLOADING }
            "Completed" -> downloads.filter { it.status == DownloadEntity.STATUS_COMPLETED }
            "Failed" -> downloads.filter { it.status == DownloadEntity.STATUS_FAILED }
            "Paused" -> downloads.filter { it.status == DownloadEntity.STATUS_PAUSED }
            else -> downloads
        }
    }
    var selectedTab by remember { mutableStateOf("Downloads") }
    var message by remember { mutableStateOf<String?>(null) }

    fun queueUrl(rawUrl: String, suggestedName: String? = null, requestCookie: String? = null, requestReferer: String? = null) {
        val cleanUrl = rawUrl.trim()
        val host = runCatching { Uri.parse(cleanUrl).host.orEmpty().lowercase() }.getOrDefault("")
        when {
            cleanUrl.isBlank() -> message = "Please enter a download URL"
            !cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://") ->
                message = "Please enter a valid HTTP or HTTPS URL"
            host == "youtube.com" || host.endsWith(".youtube.com") || host == "youtu.be" ->
                message = "YouTube page links are streaming pages, not direct files. ADM can download direct file URLs exposed by a website, but cannot convert a YouTube page link."
            host == "t.me" || host.endsWith(".t.me") || host == "telegram.me" ->
                message = "Telegram post links are pages. Open the post in ADM Browser and tap its actual file download link."
            else -> downloadScope.launch {
                try {
                    val repository = DownloadRepository(
                        DownloadDatabaseProvider.getDatabase(downloadContext).downloadDao()
                    )
                    val pathName = Uri.parse(cleanUrl).lastPathSegment
                    val rawName = suggestedName?.takeIf { it.isNotBlank() } ?: pathName
                    val safeName = rawName
                        ?.substringAfterLast('/')
                        ?.replace(Regex("[\\\\/:*?\"<>|]"), "_")
                        ?.takeIf { it.isNotBlank() && it != "." && it != ".." }
                        ?: "download_${System.currentTimeMillis()}"
                    val downloadId = repository.addDownload(
                        DownloadEntity(url = cleanUrl, fileName = safeName, requestCookie = requestCookie, requestReferer = requestReferer)
                    )
                    DownloadWorkScheduler.enqueue(downloadContext)
                    message = "Download #$downloadId added to queue"
                    url = cleanUrl
                } catch (error: Exception) {
                    message = "Could not queue download: ${error.message}"
                }
            }
        }
    }

    fun pauseItem(id: Long) {
        downloadScope.launch {
            val job = ActiveDownloadRegistry.requestStop(
                id, DownloadEntity.STATUS_PAUSED
            )
            if (job != null) {
                job.cancel(CancellationException("Paused by user"))
            } else {
                downloadDao.pauseIfPending(id)
            }
        }
    }

    fun resumeItem(id: Long) {
        downloadScope.launch {
            if (downloadDao.requeueIfStatus(
                    id, DownloadEntity.STATUS_PAUSED
                ) == 1
            ) {
                DownloadWorkScheduler.enqueue(downloadContext)
            }
        }
    }

    fun retryItem(id: Long) {
        downloadScope.launch {
            if (downloadDao.requeueIfStatus(
                    id, DownloadEntity.STATUS_FAILED
                ) == 1
            ) {
                DownloadWorkScheduler.enqueue(downloadContext)
            }
        }
    }

    fun cancelItem(id: Long) {
        downloadScope.launch {
            val job = ActiveDownloadRegistry.requestStop(
                id, DownloadEntity.STATUS_CANCELLED
            )
            if (job != null) {
                job.cancel(CancellationException("Cancelled by user"))
            } else {
                downloadDao.cancelIfPending(id)
            }
        }
    }

    fun deleteItem(id: Long) {
        downloadScope.launch {
            try {
                val job = ActiveDownloadRegistry.requestStop(
                    id, DownloadEntity.STATUS_CANCELLED
                )
                if (job != null) {
                    job.cancel(CancellationException("Download deleted by user"))
                    job.join()
                } else {
                    downloadDao.cancelIfPending(id)
                }
                downloadDao.deleteDownload(id)
                downloadStorage.deleteDownloadStagingFiles(id)
                message = "Download #$id deleted"
            } catch (error: Exception) {
                message = "Could not delete download: ${error.message}"
            }
        }
    }

    val filters = listOf("All", "Queued", "Downloading", "Completed", "Failed", "Paused")

    Scaffold(
        containerColor = Background,
        snackbarHost = {
            SnackbarHost(hostState = remember { SnackbarHostState() })
        },
        bottomBar = {
            NavigationBar(
                containerColor = Panel,
                contentColor = White
            ) {
                listOf(
                    "Downloads" to "↓",
                    "Browser" to "◎",
                    "Files" to "▤",
                    "Settings" to "⚙"
                ).forEach { (name, symbol) ->
                    NavigationBarItem(
                        selected = selectedTab == name,
                        onClick = {
                            selectedTab = name
                            message = null
                        },
                        icon = {
                            Text(symbol, fontSize = 21.sp)
                        },
                        label = {
                            Text(name, fontSize = 11.sp)
                        },
                        colors = NavigationBarItemDefaults.colors(
                            selectedIconColor = Accent,
                            selectedTextColor = Accent,
                            indicatorColor = Accent.copy(alpha = 0.15f),
                            unselectedIconColor = Muted,
                            unselectedTextColor = Muted
                        )
                    )
                }
            }
        }
    ) { padding ->
        if (selectedTab == "Downloads") {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(Background)
                .padding(padding)
                .padding(horizontal = 18.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Spacer(Modifier.height(18.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .background(Accent, RoundedCornerShape(14.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "A",
                        color = Color.White,
                        fontSize = 27.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                }

                Spacer(Modifier.width(12.dp))

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        "ADM 2.0",
                        color = White,
                        fontSize = 23.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        "Advanced Download Manager",
                        color = Muted,
                        fontSize = 12.sp
                    )
                }

                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .background(Panel, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Text("⚙", color = White, fontSize = 20.sp)
                }
            }

            Spacer(Modifier.height(24.dp))

            Text(
                "Your downloads",
                color = White,
                fontSize = 21.sp,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(13.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SummaryCard(
                    title = "ACTIVE",
                    value = downloads.count {
                        it.status == DownloadEntity.STATUS_DOWNLOADING
                    }.toString(),
                    detail = "Currently downloading",
                    modifier = Modifier.weight(1f),
                    accent = Accent
                )
                SummaryCard(
                    title = "IN QUEUE",
                    value = downloads.count {
                        it.status == DownloadEntity.STATUS_QUEUED
                    }.toString(),
                    detail = "Waiting to start",
                    modifier = Modifier.weight(1f),
                    accent = Green
                )
            }

            Spacer(Modifier.height(22.dp))

            Text(
                "Add new download",
                color = White,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Panel, RoundedCornerShape(16.dp))
                    .padding(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("↗", color = Muted, fontSize = 21.sp)
                Spacer(Modifier.width(8.dp))

                TextField(
                    value = url,
                    onValueChange = { url = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            "Paste download URL",
                            color = Muted,
                            fontSize = 14.sp
                        )
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri
                    ),
                    colors = TextFieldDefaults.colors(
                        focusedTextColor = White,
                        unfocusedTextColor = White,
                        focusedContainerColor = Color.Transparent,
                        unfocusedContainerColor = Color.Transparent,
                        focusedIndicatorColor = Color.Transparent,
                        unfocusedIndicatorColor = Color.Transparent,
                        cursorColor = Accent
                    )
                )
            }

            Spacer(Modifier.height(10.dp))

            Button(
                onClick = { queueUrl(url) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Accent
                )
            ) {
                Text(
                    "+  Add to Queue",
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            message?.let {
                Text(
                    it,
                    color = if (it.startsWith("Download engine")) Green else Muted,
                    fontSize = 12.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            Spacer(Modifier.height(24.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "Download list",
                    color = White,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "${downloads.size} ${if (downloads.size == 1) "file" else "files"}",
                    color = Muted,
                    fontSize = 12.sp
                )
            }

            Spacer(Modifier.height(12.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                filters.forEach { filter ->
                    FilterChip(
                        selected = selectedFilter == filter,
                        onClick = { selectedFilter = filter },
                        label = { Text(filter, fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = Accent.copy(alpha = 0.2f),
                            selectedLabelColor = White,
                            labelColor = Muted
                        ),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selectedFilter == filter,
                            borderColor = PanelLight,
                            selectedBorderColor = Accent
                        )
                    )
                }
            }

            Spacer(Modifier.height(12.dp))

            if (visibleDownloads.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 220.dp)
                        .background(Panel, RoundedCornerShape(18.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(24.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(76.dp)
                                .background(Accent.copy(alpha = 0.13f), CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            Text("↓", color = Accent, fontSize = 38.sp)
                        }
                        Spacer(Modifier.height(16.dp))
                        Text(
                            if (downloads.isEmpty()) "No downloads yet"
                            else "No ${selectedFilter.lowercase()} downloads",
                            color = White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(7.dp))
                        Text(
                            if (downloads.isEmpty())
                                "Paste a link above to add your first download."
                            else
                                "Downloads matching this filter will appear here.",
                            color = Muted,
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            lineHeight = 20.sp
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    visibleDownloads.forEach { download ->
                        DownloadListItem(
                            download = download,
                            onOpenLink = {
                                if (download.status == DownloadEntity.STATUS_COMPLETED) {
                                    val expectedName = download.fileName
                                    val expectedBase = File(expectedName).nameWithoutExtension
                                    val expectedExtension = File(expectedName).extension
                                    val completedFile = storageDirectories.downloads.listFiles()
                                        ?.firstOrNull { candidate ->
                                            candidate.isFile && (
                                                candidate.name == expectedName ||
                                                (candidate.nameWithoutExtension.startsWith("$expectedBase (") &&
                                                    candidate.extension.equals(expectedExtension, ignoreCase = true))
                                            )
                                        }
                                    if (completedFile != null) {
                                        openDownloadedFile(downloadContext, completedFile)
                                    } else {
                                        message = "Completed file was not found in the ADM Downloads folder."
                                    }
                                } else {
                                    browserUrl = download.url
                                    selectedTab = "Browser"
                                }
                            },
                            onPause = { pauseItem(download.id) },
                            onResume = { resumeItem(download.id) },
                            onRetry = { retryItem(download.id) },
                            onCancel = { cancelItem(download.id) },
                            onDelete = { deleteItem(download.id) }
                        )
                    }
                }
            }
            Spacer(Modifier.height(14.dp))
        }
        } else {
            when (selectedTab) {
                "Files" -> FilesTab(
                    directory = storageDirectories.downloads,
                    onOpenFile = { file -> openDownloadedFile(downloadContext, file) }
                )
                "Browser" -> BrowserTab(
                    initialUrl = browserUrl,
                    onQueueDownload = { downloadUrl, fileName, cookie, referer -> queueUrl(downloadUrl, fileName, cookie, referer) },
                    onMessage = { message = it }
                )
                "Settings" -> SectionTab(
                    title = "Settings",
                    description = "Download settings controls are not implemented yet."
                )
            }
        }
    }
}

@Composable
private fun FilesTab(
    directory: File,
    onOpenFile: (File) -> Unit
) {
    var files by remember(directory) { mutableStateOf(emptyList<File>()) }

    LaunchedEffect(directory) {
        while (true) {
            files = directory.listFiles()
                ?.filter { it.isFile && !it.name.startsWith(".") }
                ?.sortedByDescending { it.lastModified() }
                .orEmpty()
            delay(1_000L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Background)
            .padding(20.dp)
    ) {
        Text("Downloaded files", color = White, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text("Files saved by ADM 2.0", color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(6.dp))
        Text(directory.absolutePath, color = Muted, fontSize = 10.sp)
        Spacer(Modifier.height(18.dp))

        if (files.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxWidth().weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Text("No downloaded files yet", color = Muted, textAlign = TextAlign.Center)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(files, key = { it.absolutePath }) { file ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(Panel, RoundedCornerShape(12.dp))
                            .clickable { onOpenFile(file) }
                            .padding(14.dp)
                    ) {
                        Text(file.name, color = White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            "${formatDownloadBytes(file.length())} • ${java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(file.lastModified()))}",
                            color = Muted,
                            fontSize = 11.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionTab(title: String, description: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Background)
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(title, color = White, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(12.dp))
        Text(description, color = Muted, fontSize = 14.sp, textAlign = TextAlign.Center, lineHeight = 21.sp)
    }
}

@Composable
private fun DownloadListItem(
    download: DownloadEntity,
    onOpenLink: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onCancel: () -> Unit,
    onDelete: () -> Unit
) {
    var speedBytesPerSecond by remember(download.id) { mutableLongStateOf(0L) }
    var lastSampleBytes by remember(download.id) { mutableLongStateOf(download.downloadedBytes) }
    var lastSampleAt by remember(download.id) { mutableLongStateOf(SystemClock.elapsedRealtime()) }

    LaunchedEffect(download.id, download.downloadedBytes, download.status) {
        val now = SystemClock.elapsedRealtime()
        if (download.status == DownloadEntity.STATUS_DOWNLOADING) {
            val elapsed = (now - lastSampleAt).coerceAtLeast(1L)
            val received = (download.downloadedBytes - lastSampleBytes).coerceAtLeast(0L)
            speedBytesPerSecond = if (received > 0L) {
                received * 1_000L / elapsed
            } else {
                0L
            }
        } else {
            speedBytesPerSecond = 0L
        }
        lastSampleBytes = download.downloadedBytes
        lastSampleAt = now
    }

    val progress = if (download.totalBytes > 0L) {
        (download.downloadedBytes.toFloat() / download.totalBytes.toFloat())
            .coerceIn(0f, 1f)
    } else {
        0f
    }

    val statusLabel = download.status.lowercase()
        .replaceFirstChar { it.uppercase() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Panel, RoundedCornerShape(14.dp))
            .clickable { onOpenLink() }
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    download.fileName,
                    color = White,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    statusLabel,
                    color = when (download.status) {
                        DownloadEntity.STATUS_COMPLETED -> Green
                        DownloadEntity.STATUS_FAILED -> Color(0xFFFF7777)
                        DownloadEntity.STATUS_DOWNLOADING -> Accent
                        else -> Muted
                    },
                    fontSize = 11.sp
                )
            }
            Text(
                if (download.totalBytes > 0L) "${(progress * 100).toInt()}%" else "—",
                color = White,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold
            )
        }

        Spacer(Modifier.height(10.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .background(PanelLight, RoundedCornerShape(5.dp))
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(progress)
                    .height(5.dp)
                    .background(Accent, RoundedCornerShape(5.dp))
            )
        }

        Spacer(Modifier.height(7.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (download.totalBytes > 0L) {
                    "${formatDownloadBytes(download.downloadedBytes)} / ${formatDownloadBytes(download.totalBytes)}"
                } else {
                    "${formatDownloadBytes(download.downloadedBytes)} downloaded"
                },
                modifier = Modifier.weight(1f),
                color = Muted,
                fontSize = 11.sp
            )
            if (download.status == DownloadEntity.STATUS_DOWNLOADING) {
                Text(
                    "↓ ${formatDownloadBytes(speedBytesPerSecond)}/s",
                    color = Accent,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold
                )
            }
        }

        download.errorMessage?.takeIf { it.isNotBlank() }?.let { error ->
            Spacer(Modifier.height(5.dp))
            Text(
                error,
                color = Color(0xFFFF7777),
                fontSize = 11.sp,
                maxLines = 2
            )
        }

        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            when (download.status) {
                DownloadEntity.STATUS_QUEUED,
                DownloadEntity.STATUS_DOWNLOADING -> {
                    OutlinedButton(
                        onClick = onPause,
                        modifier = Modifier.weight(1f)
                    ) { Text("Pause") }
                }
                DownloadEntity.STATUS_PAUSED -> {
                    Button(
                        onClick = onResume,
                        modifier = Modifier.weight(1f)
                    ) { Text("Resume") }
                }
                DownloadEntity.STATUS_FAILED -> {
                    Button(
                        onClick = onRetry,
                        modifier = Modifier.weight(1f)
                    ) { Text("Retry") }
                }
            }

            if (download.status != DownloadEntity.STATUS_COMPLETED &&
                download.status != DownloadEntity.STATUS_CANCELLED
            ) {
                OutlinedButton(
                    onClick = onCancel,
                    modifier = Modifier.weight(1f)
                ) { Text("Cancel") }
            }
            OutlinedButton(
                onClick = onDelete,
                modifier = Modifier.weight(1f)
            ) { Text("Delete") }
        }
    }
}

private fun formatDownloadBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val units = listOf("KB", "MB", "GB", "TB")
    var value = bytes.toDouble()
    var index = -1
    do {
        value /= 1024.0
        index++
    } while (value >= 1024.0 && index < units.lastIndex)

    return String.format(java.util.Locale.US, "%.1f %s", value, units[index])
}

@Composable
private fun SummaryCard(
    title: String,
    value: String,
    detail: String,
    modifier: Modifier = Modifier,
    accent: Color
) {
    Column(
        modifier = modifier
            .background(Panel, RoundedCornerShape(16.dp))
            .padding(15.dp)
    ) {
        Text(
            title,
            color = Muted,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp
        )
        Spacer(Modifier.height(7.dp))
        Text(
            value,
            color = accent,
            fontSize = 29.sp,
            fontWeight = FontWeight.Bold
        )
        Spacer(Modifier.height(3.dp))
        Text(detail, color = Muted, fontSize = 10.sp)
    }
}


private fun extractIncomingUrl(intent: Intent?): String? {
    if (intent == null) return null
    val sharedText = when (intent.action) {
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
        Intent.ACTION_VIEW -> intent.dataString
        else -> null
    }.orEmpty()
    return Regex("https?://[^\\s<>\\\"']+")
        .find(sharedText)
        ?.value
        ?.trimEnd('.', ',', ')', ']', '!')
}
