package app.postsnap

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.coroutineContext

internal const val GITHUB_REPO = "99percentpeople/postsnap"
internal const val GITHUB_REPO_URL = "https://github.com/$GITHUB_REPO"
private const val GITHUB_LATEST_RELEASE_API = "https://api.github.com/repos/$GITHUB_REPO/releases/latest"

data class ReleaseInfo(
    val tagName: String,
    val version: String,
    val title: String,
    val notes: String,
    val publishedDate: String,
    val htmlUrl: String,
    val apkName: String?,
    val apkUrl: String?,
    val apkSizeBytes: Long,
    val sha256Url: String?
)

sealed interface UpdateCheckOutcome {
    data class Available(val release: ReleaseInfo) : UpdateCheckOutcome
    data class UpToDate(val currentVersion: String, val latestTag: String?) : UpdateCheckOutcome
    data class NoStableRelease(val currentVersion: String) : UpdateCheckOutcome
    data class Error(val message: String) : UpdateCheckOutcome
}

data class DownloadProgress(
    val downloadedBytes: Long,
    val totalBytes: Long,
    val verifying: Boolean = false
)

data class DownloadedRelease(
    val release: ReleaseInfo,
    val file: File,
    val sha256Verified: Boolean
)

internal fun normalizeVersionString(raw: String): String =
    raw.trim().removePrefix("v").removePrefix("V").trim()

internal fun isStableVersion(raw: String): Boolean {
    val clean = normalizeVersionString(raw)
    if (clean.isEmpty() || '-' in clean || '+' in clean) return false
    val parts = clean.split('.')
    return parts.isNotEmpty() && parts.all { it.isNotEmpty() && it.all(Char::isDigit) }
}

internal fun compareReleaseVersions(remote: String, current: String): Int {
    val rClean = normalizeVersionString(remote)
    val cClean = normalizeVersionString(current)
    val rPre = '-' in rClean
    val cPre = '-' in cClean
    val rCore = rClean.substringBefore('-').substringBefore('+').split('.').map { it.toIntOrNull() ?: 0 }
    val cCore = cClean.substringBefore('-').substringBefore('+').split('.').map { it.toIntOrNull() ?: 0 }
    val len = maxOf(rCore.size, cCore.size)
    for (i in 0 until len) {
        val rv = rCore.getOrElse(i) { 0 }
        val cv = cCore.getOrElse(i) { 0 }
        if (rv != cv) return rv.compareTo(cv)
    }
    // SemVer: formal release (no pre-release suffix) is newer than a pre-release with the same core numbers.
    if (rPre != cPre) return if (!rPre) 1 else -1
    return 0
}

internal fun parseSha256Text(raw: String): String? {
    val token = raw.trim().lineSequence()
        .map(String::trim)
        .firstOrNull(String::isNotEmpty)
        ?.split(Regex("\\s+"))
        ?.firstOrNull()
        ?.lowercase(Locale.ROOT)
        ?: return null
    return token.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
}

internal data class ReleaseAsset(
    val name: String,
    val downloadUrl: String,
    val sizeBytes: Long
)

internal fun selectStableRelease(
    tagName: String,
    title: String,
    notes: String,
    draft: Boolean,
    prerelease: Boolean,
    publishedAt: String,
    htmlUrl: String,
    assets: List<ReleaseAsset>
): ReleaseInfo? {
    if (draft || prerelease) return null
    val cleanTag = tagName.trim()
    if (!isStableVersion(cleanTag)) return null

    val version = normalizeVersionString(cleanTag)
    val resolvedTitle = title.trim().ifEmpty { "PostSnap $cleanTag" }
    val resolvedNotes = notes.trim()
    val publishedDate = publishedAt.trim().take(10)
    val resolvedHtml = htmlUrl.trim()
        .takeIf { it.startsWith("https://") }
        ?: "$GITHUB_REPO_URL/releases/tag/$cleanTag"

    val httpsAssets = assets.filter { it.downloadUrl.trim().startsWith("https://") }
    val apk = httpsAssets.firstOrNull { it.name.trim().endsWith(".apk", ignoreCase = true) }
    val apkName = apk?.name?.trim()
    val sha = httpsAssets.firstOrNull { apkName != null && it.name.trim().equals("$apkName.sha256", ignoreCase = true) }
        ?: httpsAssets.firstOrNull { it.name.trim().endsWith(".sha256", ignoreCase = true) }

    return ReleaseInfo(
        tagName = cleanTag,
        version = version,
        title = resolvedTitle,
        notes = resolvedNotes,
        publishedDate = publishedDate,
        htmlUrl = resolvedHtml,
        apkName = apkName,
        apkUrl = apk?.downloadUrl?.trim(),
        apkSizeBytes = apk?.sizeBytes?.coerceAtLeast(0L) ?: 0L,
        sha256Url = sha?.downloadUrl?.trim()
    )
}

internal fun parseLatestReleaseJson(json: String): ReleaseInfo? {
    val obj = runCatching { JSONObject(json) }.getOrNull() ?: return null
    val rawAssets = obj.optJSONArray("assets")
    val assets = buildList {
        if (rawAssets != null) {
            for (i in 0 until rawAssets.length()) {
                val asset = rawAssets.optJSONObject(i) ?: continue
                add(
                    ReleaseAsset(
                        name = asset.optString("name", ""),
                        downloadUrl = asset.optString("browser_download_url", ""),
                        sizeBytes = asset.optLong("size", 0L)
                    )
                )
            }
        }
    }
    return selectStableRelease(
        tagName = obj.optString("tag_name", ""),
        title = obj.optString("name", ""),
        notes = obj.optString("body", ""),
        draft = obj.optBoolean("draft", false),
        prerelease = obj.optBoolean("prerelease", false),
        publishedAt = obj.optString("published_at", ""),
        htmlUrl = obj.optString("html_url", ""),
        assets = assets
    )
}

private fun openHttpsFollowingRedirects(
    initialUrl: String,
    accept: String,
    userAgent: String,
    readTimeoutMs: Int
): HttpURLConnection {
    var currentUrl = initialUrl
    repeat(6) {
        require(currentUrl.startsWith("https://")) { "Only HTTPS URLs are allowed" }
        val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = false
            connectTimeout = 12_000
            readTimeout = readTimeoutMs
            setRequestProperty("Accept", accept)
            setRequestProperty("User-Agent", userAgent)
            if (currentUrl.startsWith("https://api.github.com/")) {
                setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            }
        }
        val code = conn.responseCode
        if (code in setOf(301, 302, 303, 307, 308)) {
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            if (location.isNullOrBlank()) throw IOException("Redirect without location")
            currentUrl = URL(URL(currentUrl), location).toString()
        } else {
            return conn
        }
    }
    throw IOException("Too many redirects")
}

suspend fun checkForStableUpdate(currentVersion: String): UpdateCheckOutcome = withContext(Dispatchers.IO) {
    val cleanCurrent = normalizeVersionString(currentVersion).ifEmpty { "0.0.0" }
    var conn: HttpURLConnection? = null
    try {
        conn = openHttpsFollowingRedirects(
            initialUrl = GITHUB_LATEST_RELEASE_API,
            accept = "application/vnd.github+json",
            userAgent = "PostSnap/$cleanCurrent",
            readTimeoutMs = 15_000
        )
        when (val code = conn.responseCode) {
            200 -> {
                val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
                val release = parseLatestReleaseJson(body)
                    ?: return@withContext UpdateCheckOutcome.NoStableRelease(cleanCurrent)
                if (compareReleaseVersions(release.version, cleanCurrent) > 0) {
                    UpdateCheckOutcome.Available(release)
                } else {
                    UpdateCheckOutcome.UpToDate(cleanCurrent, release.tagName)
                }
            }
            404 -> UpdateCheckOutcome.NoStableRelease(cleanCurrent)
            403 -> UpdateCheckOutcome.Error("GitHub rate limit reached. Please try again later.")
            else -> UpdateCheckOutcome.Error("Couldn't check for updates (HTTP $code)")
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: IOException) {
        UpdateCheckOutcome.Error("Couldn't reach GitHub. Check your network connection.")
    } catch (_: Exception) {
        UpdateCheckOutcome.Error("Couldn't check for updates.")
    } finally {
        conn?.disconnect()
    }
}

private fun fetchExpectedSha256(url: String, userAgent: String): String? {
    var conn: HttpURLConnection? = null
    return try {
        conn = openHttpsFollowingRedirects(
            initialUrl = url,
            accept = "text/plain, application/octet-stream",
            userAgent = userAgent,
            readTimeoutMs = 12_000
        )
        if (conn.responseCode != 200) return null
        val text = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        parseSha256Text(text)
    } catch (_: Exception) {
        null
    } finally {
        conn?.disconnect()
    }
}

suspend fun downloadReleaseApk(
    context: Context,
    release: ReleaseInfo,
    currentVersion: String,
    onProgress: (DownloadProgress) -> Unit
): DownloadedRelease = withContext(Dispatchers.IO) {
    val downloadUrl = requireNotNull(release.apkUrl) { "No APK asset in this release" }
    val userAgent = "PostSnap/${normalizeVersionString(currentVersion).ifEmpty { "0.0.0" }}"
    val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
    val safeName = (release.apkName ?: "PostSnap-${release.tagName}.apk")
        .replace(Regex("""[^A-Za-z0-9._-]"""), "_")
        .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
    val finalFile = File(updatesDir, safeName)
    val partFile = File(updatesDir, "$safeName.part")

    // Remove previous update files before writing the new package.
    updatesDir.listFiles()?.filter { it != partFile }?.forEach { it.delete() }
    partFile.delete()

    var conn: HttpURLConnection? = null
    try {
        conn = openHttpsFollowingRedirects(
            initialUrl = downloadUrl,
            accept = "application/octet-stream",
            userAgent = userAgent,
            readTimeoutMs = 30_000
        )
        val code = conn.responseCode
        if (code != 200) throw IOException("Download failed (HTTP $code)")
        val contentLength = conn.contentLengthLong.takeIf { it > 0L } ?: release.apkSizeBytes
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(16 * 1024)
        var downloaded = 0L
        var lastReportTime = 0L

        onProgress(DownloadProgress(0L, contentLength))
        conn.inputStream.use { input ->
            partFile.outputStream().use { output ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read <= 0) break
                    output.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    downloaded += read
                    val now = System.currentTimeMillis()
                    if (now - lastReportTime >= 100L || (contentLength > 0L && downloaded >= contentLength)) {
                        lastReportTime = now
                        onProgress(DownloadProgress(downloaded, contentLength))
                    }
                }
                output.fd.sync()
            }
        }
        coroutineContext.ensureActive()
        if (downloaded <= 0L) throw IOException("Downloaded file is empty")

        var verified = false
        val shaUrl = release.sha256Url
        if (!shaUrl.isNullOrBlank()) {
            onProgress(DownloadProgress(downloaded, contentLength.coerceAtLeast(downloaded), verifying = true))
            val expected = fetchExpectedSha256(shaUrl, userAgent)
            if (expected != null) {
                val actual = digest.digest().joinToString("") { "%02x".format(it) }
                if (!actual.equals(expected, ignoreCase = true)) {
                    throw IllegalStateException("Package integrity check failed. Please try again.")
                }
                verified = true
            }
        }

        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            partFile.copyTo(finalFile, overwrite = true)
            partFile.delete()
        }
        DownloadedRelease(release, finalFile, verified)
    } catch (e: Throwable) {
        partFile.delete()
        finalFile.delete()
        throw e
    } finally {
        conn?.disconnect()
    }
}

fun canInstallUpdates(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

fun unknownSourcesSettingsIntent(context: Context): Intent =
    Intent(AndroidSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))

fun launchApkInstaller(context: Context, apkFile: File): Boolean {
    if (!apkFile.isFile) return false
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
    val intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(uri, "application/vnd.android.package-archive")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching { context.startActivity(intent); true }.getOrDefault(false)
}
