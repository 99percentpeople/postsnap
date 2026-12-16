package app.postsnap

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale

internal data class SocialPreset(
    val label: String,
    val type: ContactType = ContactType.OTHER,
    val placeholder: String = "Username, ID, or link"
)

internal val socialPresets = listOf(
    SocialPreset("WhatsApp", ContactType.OTHER, "+852 1234 5678"),
    SocialPreset("WeChat", ContactType.WECHAT, "WeChat ID"),
    SocialPreset("Instagram", ContactType.OTHER, "@username"),
    SocialPreset("Telegram", ContactType.OTHER, "@username"),
    SocialPreset("X", ContactType.OTHER, "@handle"),
    SocialPreset("YouTube", ContactType.OTHER, "@channel or URL"),
    SocialPreset("Xiaohongshu", ContactType.OTHER, "ID or profile link"),
    SocialPreset("Website", ContactType.WEBSITE, "example.com"),
    SocialPreset("LINE", ContactType.OTHER, "LINE ID"),
    SocialPreset("LinkedIn", ContactType.OTHER, "username or URL"),
    SocialPreset("GitHub", ContactType.OTHER, "username"),
    SocialPreset("QQ", ContactType.OTHER, "QQ number"),
    SocialPreset("Bilibili", ContactType.OTHER, "UID or username")
)

internal fun socialMethodFor(platform: String, value: String): ContactMethod {
    val cleanPlatform = platform.trim()
    val cleanValue = value.trim()
    return when (cleanPlatform.lowercase(Locale.ROOT)) {
        "wechat", "weixin", "微信" -> ContactMethod(ContactType.WECHAT, cleanValue)
        "website", "web", "url" -> ContactMethod(ContactType.WEBSITE, cleanValue)
        "phone" -> ContactMethod(ContactType.PHONE, cleanValue)
        "email" -> ContactMethod(ContactType.EMAIL, cleanValue)
        "address" -> ContactMethod(ContactType.ADDRESS, cleanValue)
        else -> ContactMethod(ContactType.OTHER, cleanValue, label = cleanPlatform)
    }
}

internal fun socialProfileUrl(method: ContactMethod): String? {
    val raw = method.value.trim()
    if (raw.isEmpty()) return null
    if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) return raw
    if (method.type == ContactType.WEBSITE || raw.startsWith("www.", ignoreCase = true)) return "https://$raw"
    val handle = raw.trimStart('@').trim()
    return when (method.platform.lowercase(Locale.ROOT)) {
        "instagram", "ig", "ins" -> if (handle.isNotEmpty() && ' ' !in handle) "https://instagram.com/$handle" else null
        "x", "twitter" -> if (handle.isNotEmpty() && ' ' !in handle) "https://x.com/$handle" else null
        "youtube", "yt" -> if (handle.isNotEmpty() && ' ' !in handle) "https://youtube.com/@$handle" else null
        "telegram", "tg" -> if (handle.isNotEmpty() && ' ' !in handle) "https://t.me/$handle" else null
        "whatsapp" -> raw.filter(Char::isDigit).takeIf { it.length >= 7 }?.let { "https://wa.me/$it" }
        "line" -> if (handle.isNotEmpty() && ' ' !in handle) "https://line.me/ti/p/~$handle" else null
        "linkedin" -> if (handle.isNotEmpty() && ' ' !in handle) "https://linkedin.com/in/$handle" else null
        "github" -> if (handle.isNotEmpty() && ' ' !in handle) "https://github.com/$handle" else null
        "threads" -> if (handle.isNotEmpty() && ' ' !in handle) "https://threads.net/@$handle" else null
        "bluesky", "bsky" -> if (handle.isNotEmpty() && ' ' !in handle) "https://bsky.app/profile/$handle" else null
        else -> if (parseMethod(raw).type == ContactType.WEBSITE) "https://$raw" else null
    }
}

private fun socialAppPackage(platform: String): String? = when (platform.lowercase(Locale.ROOT)) {
    "whatsapp" -> "com.whatsapp"
    "wechat", "weixin", "微信" -> "com.tencent.mm"
    "telegram", "tg" -> "org.telegram.messenger"
    "instagram", "ig", "ins" -> "com.instagram.android"
    "x", "twitter" -> "com.twitter.android"
    "youtube", "yt" -> "com.google.android.youtube"
    "line" -> "jp.naver.line.android"
    "linkedin" -> "com.linkedin.android"
    "github" -> "com.github.android"
    "threads" -> "com.instagram.barcelona"
    "xiaohongshu", "red", "小红书", "小紅書" -> "com.xingin.xhs"
    "qq" -> "com.tencent.mobileqq"
    "bilibili", "b站" -> "tv.danmaku.bili"
    "douyin", "抖音" -> "com.ss.android.ugc.aweme"
    else -> null
}

internal fun copyToClipboard(context: Context, value: String, label: String = "PostSnap") {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
}

internal fun contactActionTitle(method: ContactMethod): String = when (method.type) {
    ContactType.PHONE -> "Call · ${method.value}"
    ContactType.EMAIL -> "Email · ${method.value}"
    else -> "${method.platform} · ${method.value}"
}

internal fun openContactMethod(context: Context, method: ContactMethod, onMessage: (String) -> Unit) {
    fun startOrCopy(intent: Intent, fallback: String) {
        runCatching { context.startActivity(intent) }.onFailure {
            copyToClipboard(context, method.value, method.platform)
            onMessage(fallback)
        }
    }
    when (method.type) {
        ContactType.PHONE -> startOrCopy(
            Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(method.value)}")),
            "Copied phone number"
        )
        ContactType.EMAIL -> startOrCopy(
            Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:${Uri.encode(method.value)}")),
            "Copied email"
        )
        else -> {
            val url = socialProfileUrl(method)
            if (url != null) {
                startOrCopy(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Copied ${method.platform}")
                return
            }
            copyToClipboard(context, method.value, method.platform)
            val pkg = socialAppPackage(method.platform)
            val launch = pkg?.let { runCatching { context.packageManager.getLaunchIntentForPackage(it) }.getOrNull() }
            if (launch != null) {
                runCatching { context.startActivity(launch) }
                onMessage("Copied ${method.platform} · Opening app")
            } else {
                onMessage("Copied ${method.platform}: ${method.value}")
            }
        }
    }
}

@Composable
internal fun platformAccentColor(platform: String, type: ContactType): Color {
    val dark = LocalDarkTheme.current
    val fallback = MaterialTheme.colorScheme.primary
    if (type == ContactType.PHONE || type == ContactType.EMAIL || type == ContactType.ADDRESS) return fallback
    return when (platform.trim().lowercase(Locale.ROOT)) {
        "whatsapp" -> if (dark) Color(0xff4ce081) else Color(0xff169c47)
        "wechat", "weixin", "微信" -> if (dark) Color(0xff42dc7e) else Color(0xff07a853)
        "instagram", "ig", "ins" -> if (dark) Color(0xfff574aa) else Color(0xffd62976)
        "telegram", "tg" -> if (dark) Color(0xff5cc3fa) else Color(0xff1a88c2)
        "line" -> if (dark) Color(0xff4ce084) else Color(0xff06a947)
        "xiaohongshu", "red", "小红书", "小紅書" -> if (dark) Color(0xffff6e82) else Color(0xffdf223b)
        "youtube", "yt" -> if (dark) Color(0xffff5c5c) else Color(0xffe52d27)
        "linkedin" -> if (dark) Color(0xff64b0f6) else Color(0xff0a66c2)
        "bilibili", "b站" -> if (dark) Color(0xffff8ab0) else Color(0xffe15480)
        "qq" -> if (dark) Color(0xff62c4f6) else Color(0xff1290d4)
        "x", "twitter", "github", "threads", "douyin", "抖音" -> MaterialTheme.colorScheme.onSurface
        else -> fallback
    }
}

@Composable
internal fun PlatformIcon(
    platform: String,
    type: ContactType,
    modifier: Modifier = Modifier.size(18.dp),
    tint: Color = platformAccentColor(platform, type)
) {
    when {
        type == ContactType.PHONE -> Icon(Icons.Default.Call, null, modifier, tint = tint)
        type == ContactType.EMAIL -> Icon(Icons.Default.Email, null, modifier, tint = tint)
        type == ContactType.ADDRESS -> Icon(Icons.Default.LocationOn, null, modifier, tint = tint)
        else -> {
            val resId = when {
                type == ContactType.WEBSITE -> R.drawable.ic_social_website
                type == ContactType.WECHAT -> R.drawable.ic_social_wechat
                else -> when (platform.trim().lowercase(Locale.ROOT)) {
                    "whatsapp" -> R.drawable.ic_social_whatsapp
                    "wechat", "weixin", "微信" -> R.drawable.ic_social_wechat
                    "instagram", "ig", "ins" -> R.drawable.ic_social_instagram
                    "telegram", "tg" -> R.drawable.ic_social_telegram
                    "x", "twitter" -> R.drawable.ic_social_x
                    "youtube", "yt" -> R.drawable.ic_social_youtube
                    "line" -> R.drawable.ic_social_line
                    "xiaohongshu", "red", "小红书", "小紅書" -> R.drawable.ic_social_xiaohongshu
                    "linkedin" -> R.drawable.ic_social_linkedin
                    "github" -> R.drawable.ic_social_github
                    "website", "web", "url" -> R.drawable.ic_social_website
                    "bilibili", "b站" -> R.drawable.ic_social_bilibili
                    "qq" -> R.drawable.ic_social_qq
                    "douyin", "抖音", "tiktok" -> R.drawable.ic_social_douyin
                    "threads" -> R.drawable.ic_social_threads
                    else -> null
                }
            }
            if (resId != null) {
                Icon(painterResource(resId), null, modifier, tint = tint)
            } else {
                CompositionLocalProvider(LocalContentColor provides tint) {
                    OpenLinkIcon(modifier)
                }
            }
        }
    }
}

@Composable
internal fun ContactPlatformBadge(
    method: ContactMethod,
    size: Dp = 34.dp,
    iconSize: Dp = 18.dp
) {
    val accent = platformAccentColor(method.platform, method.type)
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(accent.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center
    ) {
        PlatformIcon(method.platform, method.type, Modifier.size(iconSize), tint = accent)
    }
}

@Composable
internal fun ContactMethodIcon(method: ContactMethod, modifier: Modifier = Modifier.size(18.dp)) {
    val accent = platformAccentColor(method.platform, method.type)
    PlatformIcon(method.platform, method.type, modifier, tint = accent)
}

@Composable
internal fun ContactQuickActionRow(
    method: ContactMethod,
    onCopy: (() -> Unit)? = null,
    onClick: () -> Unit
) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(start = 12.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        ContactPlatformBadge(method, size = 32.dp, iconSize = 17.dp)
        Column(Modifier.weight(1f)) {
            Text(
                when (method.type) {
                    ContactType.PHONE -> "Call"
                    ContactType.EMAIL -> "Email"
                    else -> method.platform
                },
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Medium,
                color = platformAccentColor(method.platform, method.type)
            )
            Text(
                method.value,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (onCopy != null) {
            IconButton(
                onClick = onCopy,
                modifier = Modifier.size(34.dp).semantics { contentDescription = "Copy ${method.platform}" }
            ) {
                CopyIcon(Modifier.size(16.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun AddSocialAccountSheet(
    initialPlatform: String = "WhatsApp",
    initialValue: String = "",
    isEditing: Boolean = false,
    hasCardText: Boolean = false,
    onPickFromText: (platform: String, currentValue: String) -> Unit,
    onSave: (ContactMethod) -> Unit,
    onDismiss: () -> Unit
) {
    var platform by remember(initialPlatform) { mutableStateOf(initialPlatform) }
    var value by remember(initialValue) { mutableStateOf(initialValue) }
    val activePreset = socialPresets.firstOrNull { it.label.equals(platform.trim(), ignoreCase = true) }
    val presetListState = rememberLazyListState()
    LaunchedEffect(initialPlatform) {
        val idx = socialPresets.indexOfFirst { it.label.equals(initialPlatform.trim(), ignoreCase = true) }
        if (idx > 0) presetListState.scrollToItem(idx)
    }

    fun submit() {
        val cleanValue = value.trim()
        val cleanPlatform = platform.trim().ifBlank { "Social" }
        if (cleanValue.isNotEmpty()) {
            onSave(socialMethodFor(cleanPlatform, cleanValue))
            onDismiss()
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    if (isEditing) "Edit social account" else "Add social account",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge
                )
                IconButton(onDismiss) { Icon(Icons.Default.Close, "Close") }
            }
            Text(
                "Choose a platform or type your own",
                Modifier.padding(horizontal = 20.dp),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary
            )
            LazyRow(
                state = presetListState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(socialPresets, key = { _, p -> p.label }) { _, preset ->
                    val selected = platform.trim().equals(preset.label, ignoreCase = true)
                    FilterChip(
                        selected = selected,
                        onClick = { platform = preset.label },
                        label = { Text(preset.label) },
                        leadingIcon = {
                            PlatformIcon(
                                platform = preset.label,
                                type = preset.type,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    )
                }
            }
            OutlinedTextField(
                value = platform,
                onValueChange = { platform = it.take(32) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).semantics { contentDescription = "Social platform" },
                label = { Text("Platform") },
                placeholder = { Text("e.g. WhatsApp, WeChat, Instagram") },
                leadingIcon = {
                    val clean = platform.trim()
                    if (clean.isNotEmpty()) {
                        val method = socialMethodFor(clean, "")
                        PlatformIcon(method.platform, method.type, Modifier.size(18.dp))
                    }
                },
                singleLine = true
            )
            val whatsappPreview = remember(platform, value) {
                if (!platform.trim().equals("WhatsApp", ignoreCase = true) || value.isBlank()) null
                else formatPhoneNumber(value).takeIf { it.isNotBlank() && it != value.trim() }
            }
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).semantics { contentDescription = "Social account value" },
                label = { Text(platform.trim().ifBlank { "Account" }) },
                placeholder = { Text(activePreset?.placeholder ?: "Username, ID, or link") },
                supportingText = whatsappPreview?.let { preview ->
                    { Text(preview, color = MaterialTheme.colorScheme.primary) }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = when {
                        activePreset?.type == ContactType.WEBSITE -> KeyboardType.Uri
                        platform.trim().equals("WhatsApp", ignoreCase = true) -> KeyboardType.Phone
                        else -> KeyboardType.Text
                    },
                    imeAction = ImeAction.Done
                ),
                keyboardActions = KeyboardActions(onDone = { submit() }),
                trailingIcon = {
                    if (value.isNotEmpty()) {
                        IconButton({ value = "" }) { Icon(Icons.Default.Close, "Clear") }
                    }
                }
            )
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (hasCardText) {
                    TextButton(
                        onClick = { onPickFromText(platform.trim().ifBlank { "Social" }, value) },
                        contentPadding = PaddingValues(horizontal = 8.dp)
                    ) {
                        PickTextIcon(Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Pick from card text")
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = ::submit,
                    enabled = value.isNotBlank() && platform.isNotBlank()
                ) {
                    Text(if (isEditing) "Save" else "Add")
                }
            }
            Spacer(Modifier.height(12.dp))
        }
    }
}

internal enum class PickTarget(val title: String, val contactType: ContactType? = null) {
    TITLE("Title"),
    NAME("Name"),
    COMPANY("Organization"),
    ADDRESS("Address", ContactType.ADDRESS),
    PHONE("Phone", ContactType.PHONE),
    EMAIL("Email", ContactType.EMAIL),
    WECHAT("WeChat", ContactType.WECHAT),
    WEBSITE("Website", ContactType.WEBSITE),
    OTHER("Other", ContactType.OTHER),
    NOTES("Notes");

    val multiLine get() = this == ADDRESS || this == NOTES
    val keyboardType get() = when (this) {
        PHONE -> KeyboardType.Phone
        EMAIL -> KeyboardType.Email
        WEBSITE -> KeyboardType.Uri
        else -> KeyboardType.Text
    }
}

private enum class PickSideFilter { ALL, BACK, FRONT }

private data class PickLineEntry(
    val side: String,
    val raw: String,
    val tokens: List<InlineToken>
) {
    val cleanLine: String
        get() {
            val selectable = tokens.filter { it.selectable }
            if (selectable.isEmpty()) return raw
            if (selectable.size == 1) return selectable.first().text
            val first = raw.indexOf(selectable.first().text)
            val last = raw.lastIndexOf(selectable.last().text)
            return if (first >= 0 && last >= first) {
                raw.substring(first, last + selectable.last().text.length).trim()
            } else selectable.joinToString(" ") { it.text }
        }
}

private fun assemblePickedTokens(
    lines: List<PickLineEntry>,
    selected: Set<Pair<Int, Int>>,
    multiLine: Boolean
): String {
    if (selected.isEmpty()) return ""
    val lineJoiner = if (multiLine) "\n" else " "
    return selected
        .groupBy { it.first }
        .toSortedMap()
        .entries
        .mapNotNull { (lineIdx, pairs) ->
            val entry = lines.getOrNull(lineIdx) ?: return@mapNotNull null
            val chosen = pairs.map { it.second }.sorted().mapNotNull { entry.tokens.getOrNull(it)?.text }
            if (chosen.isEmpty()) return@mapNotNull null
            if (chosen.size == 1) return@mapNotNull chosen.first()
            // If selected tokens are contiguous selectable tokens on the same line, preserve exact source separators.
            val indices = pairs.map { it.second }.sorted()
            val selectableBetween = (indices.first()..indices.last()).filter { idx ->
                entry.tokens.getOrNull(idx)?.selectable == true
            }
            if (selectableBetween == indices) {
                val startPos = entry.raw.indexOf(chosen.first())
                val endPos = entry.raw.lastIndexOf(chosen.last())
                if (startPos >= 0 && endPos >= startPos) {
                    return@mapNotNull entry.raw.substring(startPos, endPos + chosen.last().length).trim()
                }
            }
            chosen.joinToString(" ")
        }
        .joinToString(lineJoiner)
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun QuickTextPickerSheet(
    target: PickTarget,
    frontText: String,
    backText: String,
    initialValue: String = "",
    titleOverride: String? = null,
    selectedKeys: Set<String> = emptySet(),
    multiToggle: ((ContactMethod) -> Unit)? = null,
    onApply: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val displayTitle = titleOverride?.takeIf { it.isNotBlank() } ?: target.title
    val options = remember(frontText, backText) { ContactOptions(frontText, backText) }
    val suggestedName = remember(frontText, backText) { contactDraft(backText, frontText).name }
    val extractedHandles = remember(frontText, backText) { extractHandles(backText, frontText) }

    var draft by remember(target, initialValue) { mutableStateOf(initialValue) }
    var pickedTokens by remember(target, initialValue) { mutableStateOf(emptySet<Pair<Int, Int>>()) }
    var freeSelectMode by remember(target) { mutableStateOf(false) }

    val hasFront = frontText.isNotBlank()
    val hasBack = backText.isNotBlank()
    var sideFilter by remember(target, hasFront, hasBack) {
        mutableStateOf(
            when {
                hasFront && hasBack -> PickSideFilter.ALL
                hasBack -> PickSideFilter.BACK
                else -> PickSideFilter.FRONT
            }
        )
    }
    var freeSelectBack by remember(target, hasFront, hasBack) {
        mutableStateOf(if (target == PickTarget.TITLE) !hasFront && hasBack else hasBack)
    }
    val freeSelectText = if (freeSelectBack) backText else frontText
    var selectableField by remember(freeSelectText) { mutableStateOf(TextFieldValue(freeSelectText)) }
    val freeSelection = remember(selectableField) {
        val min = selectableField.selection.min.coerceIn(0, selectableField.text.length)
        val max = selectableField.selection.max.coerceIn(0, selectableField.text.length)
        if (max > min) selectableField.text.substring(min, max).trim() else ""
    }
    var lastSyncedFreeSelection by remember(freeSelectText) { mutableStateOf("") }
    LaunchedEffect(freeSelectMode, freeSelection) {
        if (freeSelectMode && freeSelection.isNotEmpty() && freeSelection != lastSyncedFreeSelection) {
            lastSyncedFreeSelection = freeSelection
            pickedTokens = emptySet()
            draft = freeSelection
        }
    }

    fun appendToDraft(snippet: String) {
        val clean = snippet.trim()
        if (clean.isEmpty()) return
        val sep = if (target.multiLine) "\n" else " "
        pickedTokens = emptySet()
        draft = if (draft.isBlank()) clean else draft.trimEnd() + sep + clean
    }

    fun submitDraft() {
        val clean = draft.trim()
        if (clean.isNotEmpty() || initialValue.isNotEmpty()) {
            onApply(clean)
            if (multiToggle != null && initialValue.isEmpty()) {
                draft = ""
                pickedTokens = emptySet()
            } else {
                onDismiss()
            }
        }
    }

    // Platform-aware suggestions (e.g., WhatsApp surfaces phone numbers; IG/X/Telegram surface @handles)
    val suggestedItems: List<Suggestion> = remember(target, titleOverride, options, suggestedName, extractedHandles) {
        val platformLower = titleOverride?.trim()?.lowercase(Locale.ROOT).orEmpty()
        when (target) {
            PickTarget.NAME -> buildList {
                if (suggestedName.isNotBlank()) add(Suggestion(ContactMethod(ContactType.OTHER, suggestedName), "Detected"))
            }
            PickTarget.COMPANY -> options.companies.map { Suggestion(ContactMethod(ContactType.OTHER, it), "Detected") }
            PickTarget.OTHER -> buildList {
                val exactPlatform = options.suggestions.filter {
                    it.method.type == ContactType.OTHER &&
                        (platformLower.isEmpty() || it.method.platform.equals(titleOverride?.trim(), ignoreCase = true))
                }
                addAll(exactPlatform)
                if (platformLower == "whatsapp") {
                    addAll(options.suggested(ContactType.PHONE).map {
                        it.copy(method = ContactMethod(ContactType.OTHER, it.method.value, label = "WhatsApp"))
                    })
                } else if (platformLower in setOf("instagram", "ig", "x", "twitter", "youtube", "yt", "telegram", "tg", "threads", "github")) {
                    extractedHandles.forEach { handle ->
                        add(Suggestion(ContactMethod(ContactType.OTHER, handle, label = titleOverride.orEmpty()), "Handle"))
                    }
                }
            }.distinctBy { it.method.value.lowercase(Locale.ROOT) }
            else -> target.contactType?.let { options.suggested(it) }.orEmpty()
        }
    }

    val suggestedLower = remember(suggestedItems) {
        suggestedItems.map { it.method.value.trim().lowercase(Locale.ROOT) }.toSet()
    }

    val allLineEntries: List<PickLineEntry> = remember(target, frontText, backText, suggestedLower) {
        val ordered = if (target == PickTarget.TITLE) listOf("Front" to frontText, "Back" to backText)
        else listOf("Back" to backText, "Front" to frontText)
        ordered.flatMap { (side, raw) ->
            raw.lineSequence().map(String::trim).filter(String::isNotEmpty).map { line ->
                PickLineEntry(side, line, tokenizeForPick(line))
            }
        }.distinctBy { it.raw }.filter { entry ->
            entry.cleanLine.lowercase(Locale.ROOT) !in suggestedLower &&
                entry.raw.lowercase(Locale.ROOT) !in suggestedLower
        }
    }

    val visibleLineIndices = remember(allLineEntries, sideFilter) {
        allLineEntries.indices.filter { idx ->
            when (sideFilter) {
                PickSideFilter.ALL -> true
                PickSideFilter.BACK -> allLineEntries[idx].side == "Back"
                PickSideFilter.FRONT -> allLineEntries[idx].side == "Front"
            }
        }
    }

    fun toggleToken(lineIdx: Int, tokIdx: Int) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val id = lineIdx to tokIdx
        val next = if (id in pickedTokens) pickedTokens - id else pickedTokens + id
        pickedTokens = next
        draft = assemblePickedTokens(allLineEntries, next, target.multiLine)
    }

    fun toggleWholeLine(lineIdx: Int) {
        val entry = allLineEntries.getOrNull(lineIdx) ?: return
        val selectableIds = entry.tokens.indices.filter { entry.tokens[it].selectable }.map { lineIdx to it }.toSet()
        if (selectableIds.isEmpty()) return
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val allPicked = selectableIds.all { it in pickedTokens }
        val next = if (allPicked) pickedTokens - selectableIds else pickedTokens + selectableIds
        pickedTokens = next
        draft = assemblePickedTokens(allLineEntries, next, target.multiLine)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 18.dp)
        ) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (target.contactType != null) {
                    PlatformIcon(displayTitle, target.contactType, Modifier.size(20.dp))
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    "Pick $displayTitle",
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleLarge
                )
                IconButton(onDismiss) {
                    Icon(Icons.Default.Close, "Close $displayTitle choices")
                }
            }

            // Live editable result bar — tapping words below toggles & combines right here!
            Row(
                Modifier.fillMaxWidth().padding(bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = {
                        draft = it
                        pickedTokens = emptySet()
                    },
                    modifier = Modifier.weight(1f),
                    label = { Text(displayTitle) },
                    placeholder = { Text("Tap words below or type") },
                    singleLine = !target.multiLine,
                    maxLines = if (target.multiLine) 4 else 1,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = target.keyboardType,
                        imeAction = if (target.multiLine) ImeAction.Default else ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { submitDraft() }),
                    trailingIcon = {
                        if (draft.isNotEmpty()) {
                            IconButton({ draft = ""; pickedTokens = emptySet() }) {
                                Icon(Icons.Default.Close, "Clear ${target.title}")
                            }
                        }
                    }
                )
                Button(
                    onClick = ::submitDraft,
                    enabled = draft.isNotBlank() || initialValue.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Text(if (multiToggle != null && initialValue.isEmpty()) "Add" else "Save")
                }
            }

            // Compact filter row: All / Back / Front + Free select (character handles)
            if (hasFront || hasBack) {
                Row(
                    Modifier.fillMaxWidth().padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (hasFront && hasBack) {
                        FilterChip(
                            selected = !freeSelectMode && sideFilter == PickSideFilter.ALL,
                            onClick = { freeSelectMode = false; sideFilter = PickSideFilter.ALL },
                            label = { Text("All") }
                        )
                        FilterChip(
                            selected = !freeSelectMode && sideFilter == PickSideFilter.BACK,
                            onClick = { freeSelectMode = false; sideFilter = PickSideFilter.BACK },
                            label = { Text("Back") }
                        )
                        FilterChip(
                            selected = !freeSelectMode && sideFilter == PickSideFilter.FRONT,
                            onClick = { freeSelectMode = false; sideFilter = PickSideFilter.FRONT },
                            label = { Text("Front") }
                        )
                    } else {
                        FilterChip(
                            selected = !freeSelectMode,
                            onClick = { freeSelectMode = false },
                            label = { Text("Tap words") }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    FilterChip(
                        selected = freeSelectMode,
                        onClick = { freeSelectMode = !freeSelectMode },
                        label = { Text("Chars") }
                    )
                }
            }

            Column(
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (freeSelectMode && (hasFront || hasBack)) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (hasFront && hasBack) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = freeSelectBack,
                                    onClick = { freeSelectBack = true },
                                    label = { Text("Back text") }
                                )
                                FilterChip(
                                    selected = !freeSelectBack,
                                    onClick = { freeSelectBack = false },
                                    label = { Text("Front text") }
                                )
                            }
                        }
                        Text(
                            "Long-press & drag to select exact characters — synced live to the box above.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = selectableField,
                            onValueChange = { updated ->
                                selectableField = updated.copy(text = freeSelectText)
                            },
                            readOnly = true,
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 4,
                            maxLines = 10
                        )
                        if (freeSelection.isNotEmpty() && freeSelection != draft) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilledTonalButton(
                                    onClick = {
                                        appendToDraft(freeSelection)
                                        selectableField = selectableField.copy(selection = TextRange(0))
                                    },
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Text("+ Append \"$freeSelection\"", maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                } else {
                    // 1. Auto-detected smart suggestions (1-tap toggle in multiToggle, 1-tap fill/use in single mode)
                    if (suggestedItems.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                "Suggested",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                for (item in suggestedItems) {
                                    val type = target.contactType
                                    val isSelected = type != null && item.method.key in selectedKeys
                                    val isInDraft = draft.trim() == item.method.value
                                    val highlighted = isSelected || isInDraft
                                    val shape = RoundedCornerShape(12.dp)
                                    Surface(
                                        onClick = {
                                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                            if (multiToggle != null && type != null) {
                                                multiToggle(item.method.copy(type = type))
                                            } else if (isInDraft) {
                                                submitDraft()
                                            } else {
                                                pickedTokens = emptySet()
                                                draft = item.method.value
                                            }
                                        },
                                        shape = shape,
                                        color = if (highlighted) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.surfaceContainerHigh,
                                        border = if (highlighted) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null
                                    ) {
                                        Row(
                                            Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    Icons.Default.Check,
                                                    null,
                                                    Modifier.size(16.dp),
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            Text(
                                                item.method.value,
                                                style = MaterialTheme.typography.bodyMedium,
                                                fontWeight = FontWeight.Medium,
                                                color = if (highlighted) MaterialTheme.colorScheme.onPrimaryContainer
                                                else MaterialTheme.colorScheme.onSurface
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // 2. Tap-to-combine word pills (atomic phones/emails/URLs/handles stay whole)
                    if (visibleLineIndices.isNotEmpty()) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    "Tap words to build",
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (pickedTokens.isNotEmpty()) {
                                    Text(
                                        "${pickedTokens.size} picked",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }
                            for (lineIdx in visibleLineIndices) {
                                val entry = allLineEntries[lineIdx]
                                val selectableCount = entry.tokens.count { it.selectable }
                                val allLinePicked = selectableCount > 0 && entry.tokens.indices
                                    .filter { entry.tokens[it].selectable }
                                    .all { (lineIdx to it) in pickedTokens }
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                        .padding(start = 10.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        FlowRow(
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            verticalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            entry.tokens.forEachIndexed { tokIdx, token ->
                                                if (!token.selectable) {
                                                    Box(
                                                        Modifier.heightIn(min = 30.dp),
                                                        contentAlignment = Alignment.CenterStart
                                                    ) {
                                                        Text(
                                                            token.text,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                                        )
                                                    }
                                                } else {
                                                    val isPicked = (lineIdx to tokIdx) in pickedTokens
                                                    val shape = RoundedCornerShape(8.dp)
                                                    Row(
                                                        Modifier
                                                            .clip(shape)
                                                            .background(
                                                                if (isPicked) MaterialTheme.colorScheme.primaryContainer
                                                                else MaterialTheme.colorScheme.surface
                                                            )
                                                            .then(
                                                                if (isPicked) Modifier.border(
                                                                    1.5.dp,
                                                                    MaterialTheme.colorScheme.primary,
                                                                    shape
                                                                ) else Modifier
                                                            )
                                                            .clickable { toggleToken(lineIdx, tokIdx) }
                                                            .heightIn(min = 32.dp)
                                                            .padding(horizontal = 9.dp, vertical = 4.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                    ) {
                                                        if (isPicked) {
                                                            Icon(
                                                                Icons.Default.Check,
                                                                null,
                                                                Modifier.size(13.dp),
                                                                tint = MaterialTheme.colorScheme.primary
                                                            )
                                                        }
                                                        Text(
                                                            token.text,
                                                            style = MaterialTheme.typography.bodyMedium,
                                                            fontWeight = if (isPicked) FontWeight.Medium else FontWeight.Normal,
                                                            color = if (isPicked) MaterialTheme.colorScheme.onPrimaryContainer
                                                            else MaterialTheme.colorScheme.onSurface
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        if (hasFront && hasBack && sideFilter == PickSideFilter.ALL) {
                                            Text(
                                                entry.side,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                    if (selectableCount > 1) {
                                        TextButton(
                                            onClick = { toggleWholeLine(lineIdx) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                                            modifier = Modifier.heightIn(min = 32.dp)
                                        ) {
                                            Text(
                                                if (allLinePicked) "Undo" else "All",
                                                style = MaterialTheme.typography.labelMedium
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
