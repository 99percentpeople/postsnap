package app.postsnap

import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

enum class ThemeMode(val key: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark");

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.key == key } ?: SYSTEM
    }
}

val LocalDarkTheme = compositionLocalOf { false }

private fun formatStorageSize(bytes: Long): String = when {
    bytes >= 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f GB", bytes / (1024.0 * 1024.0 * 1024.0))
    bytes >= 1024L * 1024L -> String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))
    bytes >= 1024L -> String.format(Locale.US, "%.0f KB", bytes / 1024.0)
    else -> "$bytes B"
}

@Composable
internal fun SettingsScreen(
    album: Album,
    cards: List<Card>,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var transferProgress by remember { mutableStateOf<Pair<String, ExportProgress>?>(null) }
    var showFilterPicker by remember { mutableStateOf(false) }
    var refreshingExtraction by remember { mutableStateOf(false) }
    val localModels by produceState<List<LocalModelPack>>(emptyList(), context) {
        value = withContext(Dispatchers.IO) { LocalModelCatalog.discover(context) }
    }
    val failedSideCount = remember(cards) {
        cards.sumOf { card ->
            (if (card.front.state == "failed") 1 else 0) + (if (card.back?.state == "failed") 1 else 0)
        }
    }
    var checkingUpdate by remember { mutableStateOf(false) }
    var updateNote by remember { mutableStateOf<String?>(null) }
    var availableRelease by remember { mutableStateOf<ReleaseInfo?>(null) }
    var showAvailableDialog by remember { mutableStateOf(false) }
    var downloadingRelease by remember { mutableStateOf<Pair<ReleaseInfo, DownloadProgress>?>(null) }
    var downloadJob by remember { mutableStateOf<Job?>(null) }
    var downloadedRelease by remember { mutableStateOf<DownloadedRelease?>(null) }
    var showInstallConfirm by remember { mutableStateOf(false) }
    var installPermissionGranted by remember { mutableStateOf(canInstallUpdates(context)) }

    val photoCount = remember(cards) { cards.sumOf { 1 + if (it.back != null) 1 else 0 } }
    val storageBytes by produceState<Long?>(null, cards) {
        value = withContext(Dispatchers.IO) {
            cards.sumOf { card ->
                val frontBytes = album.shelf.file(card.front).length() + album.shelf.file(card.front, true).length()
                val backBytes = card.back?.let { album.shelf.file(it).length() } ?: 0L
                frontBytes + backBytes
            }
        }
    }

    val (currentVersionName, appVersion) = remember(context) {
        runCatching {
            val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else {
                @Suppress("DEPRECATION")
                info.versionCode.toLong()
            }
            val name = info.versionName ?: "0.1.0"
            name to "Version $name ($code)"
        }.getOrDefault("0.1.0" to "Version 0.1.0")
    }

    val unknownSourcesLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        val granted = canInstallUpdates(context)
        installPermissionGranted = granted
        val ready = downloadedRelease
        if (granted && ready != null && ready.file.isFile) {
            showInstallConfirm = false
            if (!launchApkInstaller(context, ready.file)) {
                album.message("Couldn't open package installer")
            }
        } else if (!granted) {
            album.message("Allow install permission to update PostSnap")
        }
    }

    fun startDownload(release: ReleaseInfo) {
        if (downloadingRelease != null) return
        showAvailableDialog = false
        downloadingRelease = release to DownloadProgress(0L, release.apkSizeBytes)
        downloadJob = scope.launch {
            try {
                val downloaded = downloadReleaseApk(context, release, currentVersionName) { progress ->
                    downloadingRelease = release to progress
                }
                downloadingRelease = null
                downloadJob = null
                downloadedRelease = downloaded
                updateNote = "Ready to install · ${release.tagName}"
                installPermissionGranted = canInstallUpdates(context)
                showInstallConfirm = true
            } catch (e: CancellationException) {
                downloadingRelease = null
                downloadJob = null
                throw e
            } catch (e: Exception) {
                downloadingRelease = null
                downloadJob = null
                album.message(e.message ?: "Couldn't download update")
            }
        }
    }

    fun triggerUpdateCheck() {
        val ready = downloadedRelease
        if (ready != null && ready.file.isFile) {
            installPermissionGranted = canInstallUpdates(context)
            showInstallConfirm = true
            return
        }
        if (availableRelease != null) {
            showAvailableDialog = true
            return
        }
        if (checkingUpdate || downloadingRelease != null) return
        checkingUpdate = true
        scope.launch {
            try {
                when (val outcome = checkForStableUpdate(currentVersionName)) {
                    is UpdateCheckOutcome.Available -> {
                        availableRelease = outcome.release
                        updateNote = "Update available · ${outcome.release.tagName}"
                        showAvailableDialog = true
                    }
                    is UpdateCheckOutcome.UpToDate -> {
                        updateNote = "Up to date (v${outcome.currentVersion})"
                        album.message("PostSnap v${outcome.currentVersion} is up to date")
                    }
                    is UpdateCheckOutcome.NoStableRelease -> {
                        updateNote = "No stable release published yet"
                        album.message("No stable release published yet")
                    }
                    is UpdateCheckOutcome.Error -> {
                        updateNote = outcome.message
                        album.message(outcome.message)
                    }
                }
            } finally {
                checkingUpdate = false
            }
        }
    }

    val exportAllLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null || transferProgress != null) return@rememberLauncherForActivityResult
        scope.launch {
            transferProgress = "Exporting backup" to ExportProgress(0, photoCount + 2, "Creating archive…")
            try {
                val res = exportZipArchive(context, album.shelf, cards, uri, includeBacks = true) {
                    transferProgress = "Exporting backup" to it
                }
                transferProgress = null
                album.message("Exported ${res.cardCount} postcards (${res.photoCount} photos)")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                transferProgress = null
                album.message("Couldn't export backup archive")
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null || transferProgress != null) return@rememberLauncherForActivityResult
        scope.launch {
            transferProgress = "Importing backup" to ExportProgress(0, 1, "Reading backup archive…")
            try {
                val res = importZipArchive(context, album.shelf, uri) {
                    transferProgress = "Importing backup" to it
                }
                transferProgress = null
                val summary = when {
                    res.restored > 0 && res.skipped > 0 ->
                        "Restored ${res.restored} postcard${if (res.restored == 1) "" else "s"} (${res.skipped} already in library)"
                    res.restored > 0 ->
                        "Restored ${res.restored} postcard${if (res.restored == 1) "" else "s"}"
                    res.skipped > 0 ->
                        "All ${res.skipped} postcard${if (res.skipped == 1) "" else "s"} already in library"
                    else -> "No postcards found in archive"
                }
                album.message(summary)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                transferProgress = null
                album.message(e.message ?: "Not a valid PostSnap backup")
            } catch (_: Exception) {
                transferProgress = null
                album.message("Couldn't import backup archive")
            }
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
            }
            Spacer(Modifier.width(4.dp))
            Text(
                "Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Medium
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))

        Column(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 1. Appearance (Theme)
            SettingsGroup(title = "Appearance") {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                            ThemePaletteIcon(Modifier.size(20.dp))
                        }
                        Text("Theme", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                    }
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            Modifier.fillMaxWidth().padding(4.dp),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            ThemeMode.entries.forEach { mode ->
                                val selected = album.themeMode == mode
                                val contentColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                else MaterialTheme.colorScheme.onSurfaceVariant
                                Surface(
                                    onClick = {
                                        if (!selected) {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            album.updateTheme(mode)
                                        }
                                    },
                                    shape = RoundedCornerShape(10.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Row(
                                        Modifier.padding(vertical = 10.dp, horizontal = 6.dp),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        CompositionLocalProvider(LocalContentColor provides contentColor) {
                                            when (mode) {
                                                ThemeMode.SYSTEM -> SystemModeIcon(Modifier.size(16.dp))
                                                ThemeMode.LIGHT -> LightModeIcon(Modifier.size(16.dp))
                                                ThemeMode.DARK -> DarkModeIcon(Modifier.size(16.dp))
                                            }
                                        }
                                        Text(
                                            mode.label,
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            color = contentColor,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2. Scanning & offline recognition
            SettingsGroup(title = "Scanning") {
                SettingsActionRow(
                    title = "Default photo filter",
                    subtitle = "${album.scanFilter.label} · ${album.scanFilter.description}",
                    enabled = true,
                    icon = { FilterMagicIcon(Modifier.size(20.dp)) }
                ) {
                    showFilterPicker = true
                }
                HorizontalDivider(
                    Modifier.padding(start = 50.dp, end = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                        UpdateCheckIcon(Modifier.size(20.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Extraction engine", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        val modelNote = if (localModels.isEmpty()) {
                            "Offline · ready for local ONNX / GGUF models"
                        } else {
                            "${localModels.size} local model pack${if (localModels.size == 1) "" else "s"} in models/"
                        }
                        Text(
                            "${CardExtractionPipeline.summaryLabel()} · $modelNote",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                HorizontalDivider(
                    Modifier.padding(start = 50.dp, end = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
                SettingsActionRow(
                    title = "Re-extract card details",
                    subtitle = when {
                        refreshingExtraction -> "Updating card details offline…"
                        failedSideCount > 0 -> "Refresh all cards & retry $failedSideCount failed OCR side${if (failedSideCount == 1) "" else "s"}"
                        else -> "Re-parse saved OCR & QR data without re-scanning"
                    },
                    enabled = cards.isNotEmpty() && !refreshingExtraction,
                    icon = { FilterMagicIcon(Modifier.size(20.dp)) },
                    trailing = {
                        if (refreshingExtraction) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    }
                ) {
                    refreshingExtraction = true
                    scope.launch {
                        try {
                            val (updated, retried) = album.shelf.refreshLibraryExtraction()
                            val msg = if (retried > 0) {
                                "Updated $updated cards · retrying $retried failed sides"
                            } else {
                                "Updated details for $updated cards"
                            }
                            album.message(msg)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            album.message("Couldn't refresh card details")
                        } finally {
                            refreshingExtraction = false
                        }
                    }
                }
            }

            // 3. Library & Backup
            SettingsGroup(title = "Library & backup") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary) {
                        LibraryStackIcon(Modifier.size(20.dp))
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("Local library", style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                        val stats = buildString {
                            append("${cards.size} postcard${if (cards.size == 1) "" else "s"}")
                            append(" · $photoCount photo${if (photoCount == 1) "" else "s"}")
                            storageBytes?.let { append(" · ${formatStorageSize(it)}") }
                        }
                        Text(
                            stats,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                HorizontalDivider(
                    Modifier.padding(start = 50.dp, end = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
                SettingsActionRow(
                    title = "Export full backup (.zip)",
                    subtitle = if (cards.isEmpty()) "No postcards to export yet" else "Save photos & key details (JSON + CSV)",
                    enabled = cards.isNotEmpty(),
                    icon = { ArchiveZipIcon(Modifier.size(20.dp)) }
                ) {
                    exportAllLauncher.launch(defaultZipFileName(cards))
                }
                HorizontalDivider(
                    Modifier.padding(start = 50.dp, end = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
                SettingsActionRow(
                    title = "Import backup (.zip)",
                    subtitle = "Restore postcards and key details from an archive",
                    enabled = true,
                    icon = { ImportBackupIcon(Modifier.size(20.dp)) }
                ) {
                    importBackupLauncher.launch(
                        arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                    )
                }
            }

            // 3. About PostSnap
            SettingsGroup(title = "About") {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Image(
                        painterResource(R.drawable.ic_postcard),
                        null,
                        Modifier.size(44.dp).clip(RoundedCornerShape(10.dp))
                    )
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("PostSnap", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        Text(
                            appVersion,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "Offline postcard scanner & collector",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                HorizontalDivider(
                    Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
                val readyDownload = downloadedRelease?.takeIf { it.file.isFile }
                val updateSubtitle = when {
                    checkingUpdate -> "Checking GitHub releases…"
                    readyDownload != null -> "Ready to install · ${readyDownload.release.tagName}"
                    availableRelease != null -> "Update available · ${availableRelease!!.tagName}"
                    else -> updateNote ?: "Check GitHub for stable releases"
                }
                SettingsActionRow(
                    title = "Check for updates",
                    subtitle = updateSubtitle,
                    enabled = !checkingUpdate && downloadingRelease == null,
                    icon = { UpdateCheckIcon(Modifier.size(20.dp)) },
                    trailing = {
                        when {
                            checkingUpdate -> CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            readyDownload != null || availableRelease != null -> Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Text(
                                    if (readyDownload != null) "Install" else "New",
                                    Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer
                                )
                            }
                        }
                    }
                ) {
                    triggerUpdateCheck()
                }
                HorizontalDivider(
                    Modifier.padding(start = 50.dp, end = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                )
                SettingsActionRow(
                    title = "GitHub",
                    subtitle = GITHUB_REPO,
                    enabled = true,
                    icon = { Icon(painterResource(R.drawable.ic_social_github), null, Modifier.size(20.dp)) },
                    trailing = { OpenLinkIcon(Modifier.size(16.dp)) }
                ) {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_REPO_URL)))
                    }.onFailure {
                        copyToClipboard(context, GITHUB_REPO_URL, "GitHub")
                        album.message("Copied repository link")
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
    }

    if (showFilterPicker) {
        AlertDialog(
            onDismissRequest = { showFilterPicker = false },
            title = { Text("Default photo filter") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PhotoFilter.entries.forEach { option ->
                        val selected = album.scanFilter == option
                        Surface(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                album.updateScanFilter(option)
                                showFilterPicker = false
                            },
                            shape = RoundedCornerShape(12.dp),
                            color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.7f)
                            else MaterialTheme.colorScheme.surface
                        ) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        option.label + if (option == PhotoFilter.DEFAULT) " (Default)" else "",
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onSurface
                                    )
                                    Text(
                                        option.description,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = if (selected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f)
                                        else MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (selected) {
                                    Icon(
                                        Icons.Default.Check,
                                        null,
                                        Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showFilterPicker = false }) { Text("Close") }
            }
        )
    }

    transferProgress?.let { (dialogTitle, progress) ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text(dialogTitle) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(progress.label)
                    val fraction = if (progress.total > 0) {
                        (progress.done.toFloat() / progress.total.toFloat()).coerceIn(0f, 1f)
                    } else 0f
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                }
            },
            confirmButton = {}
        )
    }

    val pendingRelease = availableRelease
    if (showAvailableDialog && pendingRelease != null) {
        AlertDialog(
            onDismissRequest = { showAvailableDialog = false },
            title = { Text(pendingRelease.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val meta = buildList {
                        add("v${normalizeVersionString(currentVersionName)} → ${pendingRelease.tagName}")
                        if (pendingRelease.apkSizeBytes > 0L) add(formatStorageSize(pendingRelease.apkSizeBytes))
                        if (pendingRelease.publishedDate.isNotBlank()) add(pendingRelease.publishedDate)
                    }.joinToString(" · ")
                    Text(
                        meta,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary
                    )
                    if (pendingRelease.notes.isNotBlank()) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                pendingRelease.notes,
                                Modifier
                                    .heightIn(max = 220.dp)
                                    .verticalScroll(rememberScrollState())
                                    .padding(12.dp),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Text(
                            "A new stable version of PostSnap is available to download.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (pendingRelease.apkUrl == null) {
                        Text(
                            "No APK asset attached to this release. Open GitHub to view.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showAvailableDialog = false }) { Text("Later") }
            },
            confirmButton = {
                if (pendingRelease.apkUrl != null) {
                    TextButton(onClick = { startDownload(pendingRelease) }) { Text("Download") }
                } else {
                    TextButton(
                        onClick = {
                            showAvailableDialog = false
                            runCatching {
                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pendingRelease.htmlUrl)))
                            }.onFailure {
                                copyToClipboard(context, pendingRelease.htmlUrl, "Release link")
                                album.message("Copied release link")
                            }
                        }
                    ) { Text("Open GitHub") }
                }
            }
        )
    }

    downloadingRelease?.let { (release, progress) ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Downloading ${release.tagName}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (progress.verifying) {
                        Text("Verifying package integrity…", style = MaterialTheme.typography.bodyMedium)
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    } else if (progress.totalBytes > 0L) {
                        val fraction = (progress.downloadedBytes.toFloat() / progress.totalBytes.toFloat()).coerceIn(0f, 1f)
                        val pct = (fraction * 100f).toInt()
                        Text(
                            "${formatStorageSize(progress.downloadedBytes)} / ${formatStorageSize(progress.totalBytes)} ($pct%)",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth())
                    } else {
                        Text(
                            "${formatStorageSize(progress.downloadedBytes)} downloaded…",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(
                    onClick = {
                        downloadJob?.cancel()
                        downloadJob = null
                        downloadingRelease = null
                        album.message("Download cancelled")
                    }
                ) { Text("Cancel") }
            }
        )
    }

    val readyApk = downloadedRelease?.takeIf { it.file.isFile }
    if (showInstallConfirm && readyApk != null) {
        AlertDialog(
            onDismissRequest = { showInstallConfirm = false },
            title = { Text("Confirm update") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "PostSnap ${readyApk.release.tagName} has been downloaded and is ready to install.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    if (readyApk.sha256Verified) {
                        Text(
                            "SHA-256 checksum verified",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(
                        if (!installPermissionGranted) {
                            "Android requires permission to install updates from PostSnap. Tap Allow & install to enable it."
                        } else {
                            "Your saved postcards and settings will be preserved."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showInstallConfirm = false }) { Text("Later") }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        if (!canInstallUpdates(context)) {
                            installPermissionGranted = false
                            unknownSourcesLauncher.launch(unknownSourcesSettingsIntent(context))
                        } else {
                            showInstallConfirm = false
                            if (!launchApkInstaller(context, readyApk.file)) {
                                album.message("Couldn't open package installer")
                            }
                        }
                    }
                ) {
                    Text(if (installPermissionGranted) "Install update" else "Allow & install")
                }
            }
        )
    }
}

@Composable
private fun SettingsGroup(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            title,
            Modifier.padding(horizontal = 6.dp),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary
        )
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainer,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(Modifier.fillMaxWidth(), content = content)
        }
    }
}

@Composable
private fun SettingsActionRow(
    title: String,
    subtitle: String,
    enabled: Boolean,
    icon: @Composable () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
    onClick: () -> Unit
) {
    val contentAlpha = if (enabled) 1f else 0.45f
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.primary.copy(alpha = contentAlpha)) {
            icon()
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = contentAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (trailing != null) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = contentAlpha)) {
                trailing()
            }
        }
    }
}
