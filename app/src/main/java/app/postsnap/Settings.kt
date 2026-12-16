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

    val appVersion = remember(context) {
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
            "Version ${info.versionName ?: "0.1.9"} ($code)"
        }.getOrDefault("Version 0.1.9")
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
                                    shape = RoundedCornerShape(11.dp),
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

            // 2. Library & Backup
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
                    subtitle = if (cards.isEmpty()) "No postcards to export yet" else "Save all photos, JSON backup & CSV",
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
                    subtitle = "Restore postcards and metadata from an archive",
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
                SettingsActionRow(
                    title = "GitHub",
                    subtitle = "99percentpeople/postsnap",
                    enabled = true,
                    icon = { Icon(painterResource(R.drawable.ic_social_github), null, Modifier.size(20.dp)) },
                    trailing = { OpenLinkIcon(Modifier.size(16.dp)) }
                ) {
                    val repoUrl = "https://github.com/99percentpeople/postsnap"
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(repoUrl)))
                    }.onFailure {
                        copyToClipboard(context, repoUrl, "GitHub")
                        album.message("Copied repository link")
                    }
                }
            }

            Spacer(Modifier.height(16.dp))
        }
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
