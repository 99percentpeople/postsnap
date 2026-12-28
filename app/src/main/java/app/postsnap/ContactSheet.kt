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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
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
import kotlin.math.abs
import kotlin.math.hypot

internal data class SocialPreset(
    val label: String,
    val type: ContactType = ContactType.OTHER,
    val placeholder: String = "Username, ID, or link"
)

internal val socialPresets = listOf(
    SocialPreset("WhatsApp", ContactType.OTHER, "+852 1234 5678"),
    SocialPreset("WeChat", ContactType.WECHAT, "WeChat ID"),
    SocialPreset("Instagram", ContactType.OTHER, "@username"),
    SocialPreset("Facebook", ContactType.OTHER, "username or page URL"),
    SocialPreset("X", ContactType.OTHER, "@handle"),
    SocialPreset("Telegram", ContactType.OTHER, "@username"),
    SocialPreset("YouTube", ContactType.OTHER, "@channel or URL"),
    SocialPreset("TikTok", ContactType.OTHER, "@username"),
    SocialPreset("Threads", ContactType.OTHER, "@username"),
    SocialPreset("LinkedIn", ContactType.OTHER, "username or URL"),
    SocialPreset("Xiaohongshu", ContactType.OTHER, "ID or profile link"),
    SocialPreset("LINE", ContactType.OTHER, "LINE ID"),
    SocialPreset("Douyin", ContactType.OTHER, "Douyin ID or link"),
    SocialPreset("Weibo", ContactType.OTHER, "username or profile URL"),
    SocialPreset("Bilibili", ContactType.OTHER, "UID or username"),
    SocialPreset("QQ", ContactType.OTHER, "QQ number"),
    SocialPreset("GitHub", ContactType.OTHER, "username"),
    SocialPreset("Messenger", ContactType.OTHER, "username or m.me link"),
    SocialPreset("Discord", ContactType.OTHER, "username or invite link"),
    SocialPreset("Bluesky", ContactType.OTHER, "handle.bsky.social"),
    SocialPreset("Pinterest", ContactType.OTHER, "username or URL"),
    SocialPreset("Reddit", ContactType.OTHER, "u/username"),
    SocialPreset("Snapchat", ContactType.OTHER, "username"),
    SocialPreset("KakaoTalk", ContactType.OTHER, "KakaoTalk ID or link"),
    SocialPreset("Signal", ContactType.OTHER, "username or phone"),
    SocialPreset("Behance", ContactType.OTHER, "username"),
    SocialPreset("Dribbble", ContactType.OTHER, "username"),
    SocialPreset("Pixiv", ContactType.OTHER, "user ID or URL")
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
        "fax" -> ContactMethod(ContactType.OTHER, cleanValue, label = "Fax")
        else -> ContactMethod(ContactType.OTHER, cleanValue, label = canonicalSocialPlatform(cleanPlatform))
    }
}

internal fun socialProfileUrl(method: ContactMethod): String? {
    val raw = method.value.trim()
    if (raw.isEmpty()) return null
    if (raw.startsWith("http://", ignoreCase = true) || raw.startsWith("https://", ignoreCase = true)) return raw
    if (method.type == ContactType.WEBSITE || raw.startsWith("www.", ignoreCase = true)) return "https://$raw"
    if (' ' !in raw && '/' in raw && '.' in raw.substringBefore('/') && isBareDomain(raw)) return "https://$raw"
    val handle = raw.trimStart('@').trim()
    val validHandle = handle.isNotEmpty() && ' ' !in handle
    return when (method.platform.lowercase(Locale.ROOT)) {
        "instagram", "ig", "ins" -> if (validHandle) "https://instagram.com/$handle" else null
        "facebook", "fb", "脸书", "臉書" -> if (validHandle) "https://facebook.com/$handle" else null
        "messenger", "fb messenger", "facebook messenger" -> if (validHandle) "https://m.me/$handle" else null
        "x", "twitter" -> if (validHandle) "https://x.com/$handle" else null
        "youtube", "yt" -> if (validHandle) {
            if (handle.startsWith("channel/", ignoreCase = true) ||
                handle.startsWith("c/", ignoreCase = true) ||
                handle.startsWith("user/", ignoreCase = true)
            ) "https://youtube.com/$handle" else "https://youtube.com/@$handle"
        } else null
        "tiktok" -> if (validHandle) "https://tiktok.com/@$handle" else null
        "telegram", "tg" -> if (validHandle) "https://t.me/$handle" else null
        "whatsapp", "wa" -> raw.filter(Char::isDigit).takeIf { it.length >= 7 }?.let { "https://wa.me/$it" }
        "line" -> if (validHandle) "https://line.me/ti/p/~$handle" else null
        "linkedin", "领英", "領英" -> if (validHandle) {
            if (handle.startsWith("in/", ignoreCase = true) || handle.startsWith("company/", ignoreCase = true)) {
                "https://linkedin.com/$handle"
            } else "https://linkedin.com/in/$handle"
        } else null
        "github" -> if (validHandle) "https://github.com/$handle" else null
        "threads" -> if (validHandle) "https://threads.net/@$handle" else null
        "bluesky", "bsky" -> if (validHandle) "https://bsky.app/profile/$handle" else null
        "pinterest" -> if (validHandle) "https://pinterest.com/$handle" else null
        "reddit" -> if (validHandle) {
            val clean = handle.trimStart('/')
            when {
                clean.startsWith("u/", ignoreCase = true) ||
                    clean.startsWith("user/", ignoreCase = true) ||
                    clean.startsWith("r/", ignoreCase = true) -> "https://reddit.com/$clean"
                else -> "https://reddit.com/u/$clean"
            }
        } else null
        "snapchat", "snap" -> if (validHandle) "https://snapchat.com/add/$handle" else null
        "behance" -> if (validHandle) "https://behance.net/$handle" else null
        "dribbble" -> if (validHandle) "https://dribbble.com/$handle" else null
        "pixiv" -> if (validHandle && handle.all(Char::isDigit)) "https://pixiv.net/users/$handle" else null
        "bilibili", "b站", "哔哩哔哩", "嗶哩嗶哩" ->
            if (validHandle && handle.all(Char::isDigit) && handle.length >= 4) "https://space.bilibili.com/$handle" else null
        "weibo", "微博", "新浪微博" -> if (validHandle) {
            if (handle.all(Char::isDigit) && handle.length >= 6) "https://weibo.com/u/$handle"
            else "https://weibo.com/n/$handle"
        } else null
        else -> if (parseMethod(raw).type == ContactType.WEBSITE) "https://$raw" else null
    }
}

private fun socialAppPackages(platform: String): List<String> = when (platform.trim().lowercase(Locale.ROOT)) {
    "whatsapp", "wa" -> listOf("com.whatsapp", "com.whatsapp.w4b")
    "wechat", "weixin", "微信" -> listOf("com.tencent.mm")
    "telegram", "tg" -> listOf("org.telegram.messenger", "org.telegram.messenger.web")
    "instagram", "ig", "ins" -> listOf("com.instagram.android")
    "facebook", "fb", "脸书", "臉書" -> listOf("com.facebook.katana", "com.facebook.lite")
    "messenger", "fb messenger", "facebook messenger" -> listOf("com.facebook.orca", "com.facebook.mlite")
    "x", "twitter" -> listOf("com.twitter.android")
    "youtube", "yt" -> listOf("com.google.android.youtube")
    "tiktok" -> listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill")
    "line" -> listOf("jp.naver.line.android")
    "linkedin", "领英", "領英" -> listOf("com.linkedin.android")
    "github" -> listOf("com.github.android")
    "threads" -> listOf("com.instagram.barcelona")
    "xiaohongshu", "xhs", "red", "rednote", "小红书", "小紅書" -> listOf("com.xingin.xhs")
    "qq" -> listOf("com.tencent.mobileqq")
    "bilibili", "b站", "哔哩哔哩", "嗶哩嗶哩" -> listOf("tv.danmaku.bili")
    "douyin", "抖音" -> listOf("com.ss.android.ugc.aweme")
    "weibo", "微博", "新浪微博" -> listOf("com.sina.weibo")
    "discord" -> listOf("com.discord")
    "bluesky", "bsky" -> listOf("xyz.blueskyweb.app")
    "pinterest" -> listOf("com.pinterest")
    "reddit" -> listOf("com.reddit.frontpage")
    "snapchat", "snap" -> listOf("com.snapchat.android")
    "kakaotalk", "kakao", "카카오톡", "카카오" -> listOf("com.kakao.talk")
    "signal" -> listOf("org.thoughtcrime.securesms")
    "behance" -> listOf("com.behance.behance")
    "pixiv" -> listOf("jp.pxv.android")
    else -> emptyList()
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
            if (method.isFax) {
                copyToClipboard(context, method.value, "Fax")
                onMessage("Copied Fax: ${method.value}")
                return
            }
            val url = socialProfileUrl(method)
            if (url != null) {
                startOrCopy(Intent(Intent.ACTION_VIEW, Uri.parse(url)), "Copied ${method.platform}")
                return
            }
            copyToClipboard(context, method.value, method.platform)
            val launch = socialAppPackages(method.platform).firstNotNullOfOrNull { pkg ->
                runCatching { context.packageManager.getLaunchIntentForPackage(pkg) }.getOrNull()
            }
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
        "fax" -> MaterialTheme.colorScheme.onSurfaceVariant
        "whatsapp", "wa" -> if (dark) Color(0xff4ce081) else Color(0xff169c47)
        "wechat", "weixin", "微信" -> if (dark) Color(0xff42dc7e) else Color(0xff07a853)
        "instagram", "ig", "ins" -> if (dark) Color(0xfff574aa) else Color(0xffd62976)
        "facebook", "fb", "脸书", "臉書" -> if (dark) Color(0xff5ea2ff) else Color(0xff1877f2)
        "messenger", "fb messenger", "facebook messenger" -> if (dark) Color(0xff52aeff) else Color(0xff0084ff)
        "telegram", "tg" -> if (dark) Color(0xff5cc3fa) else Color(0xff1a88c2)
        "line" -> if (dark) Color(0xff4ce084) else Color(0xff06a947)
        "xiaohongshu", "xhs", "red", "rednote", "小红书", "小紅書" -> if (dark) Color(0xffff6e82) else Color(0xffdf223b)
        "youtube", "yt" -> if (dark) Color(0xffff5c5c) else Color(0xffe52d27)
        "linkedin", "领英", "領英" -> if (dark) Color(0xff64b0f6) else Color(0xff0a66c2)
        "bilibili", "b站", "哔哩哔哩", "嗶哩嗶哩" -> if (dark) Color(0xffff8ab0) else Color(0xffe15480)
        "qq" -> if (dark) Color(0xff62c4f6) else Color(0xff1290d4)
        "weibo", "微博", "新浪微博" -> if (dark) Color(0xffff6b73) else Color(0xffd9232e)
        "discord" -> if (dark) Color(0xff8a94ff) else Color(0xff5865f2)
        "bluesky", "bsky" -> if (dark) Color(0xff52b2ff) else Color(0xff0085ff)
        "pinterest" -> if (dark) Color(0xffff6372) else Color(0xffbd081c)
        "reddit" -> if (dark) Color(0xffff7847) else Color(0xffff4500)
        "snapchat", "snap" -> if (dark) Color(0xffffe64d) else Color(0xffc99700)
        "kakaotalk", "kakao", "카카오톡", "카카오" -> if (dark) Color(0xfffee500) else Color(0xffb88600)
        "signal" -> if (dark) Color(0xff72a1ff) else Color(0xff3a76f0)
        "behance" -> if (dark) Color(0xff6aa0ff) else Color(0xff1769ff)
        "dribbble" -> if (dark) Color(0xffff7eb0) else Color(0xffea4c89)
        "pixiv" -> if (dark) Color(0xff52b8ff) else Color(0xff0096fa)
        "x", "twitter", "github", "threads", "douyin", "抖音", "tiktok" -> MaterialTheme.colorScheme.onSurface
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
                    "fax" -> R.drawable.ic_contact_fax
                    "whatsapp", "wa" -> R.drawable.ic_social_whatsapp
                    "wechat", "weixin", "微信" -> R.drawable.ic_social_wechat
                    "instagram", "ig", "ins" -> R.drawable.ic_social_instagram
                    "facebook", "fb", "脸书", "臉書" -> R.drawable.ic_social_facebook
                    "messenger", "fb messenger", "facebook messenger" -> R.drawable.ic_social_messenger
                    "telegram", "tg" -> R.drawable.ic_social_telegram
                    "x", "twitter" -> R.drawable.ic_social_x
                    "youtube", "yt" -> R.drawable.ic_social_youtube
                    "line" -> R.drawable.ic_social_line
                    "xiaohongshu", "xhs", "red", "rednote", "小红书", "小紅書" -> R.drawable.ic_social_xiaohongshu
                    "linkedin", "领英", "領英" -> R.drawable.ic_social_linkedin
                    "github" -> R.drawable.ic_social_github
                    "website", "web", "url" -> R.drawable.ic_social_website
                    "bilibili", "b站", "哔哩哔哩", "嗶哩嗶哩" -> R.drawable.ic_social_bilibili
                    "qq" -> R.drawable.ic_social_qq
                    "douyin", "抖音", "tiktok" -> R.drawable.ic_social_douyin
                    "threads" -> R.drawable.ic_social_threads
                    "weibo", "微博", "新浪微博" -> R.drawable.ic_social_weibo
                    "discord" -> R.drawable.ic_social_discord
                    "bluesky", "bsky" -> R.drawable.ic_social_bluesky
                    "pinterest" -> R.drawable.ic_social_pinterest
                    "reddit" -> R.drawable.ic_social_reddit
                    "snapchat", "snap" -> R.drawable.ic_social_snapchat
                    "kakaotalk", "kakao", "카카오톡", "카카오" -> R.drawable.ic_social_kakaotalk
                    "signal" -> R.drawable.ic_social_signal
                    "behance" -> R.drawable.ic_social_behance
                    "dribbble" -> R.drawable.ic_social_dribbble
                    "pixiv" -> R.drawable.ic_social_pixiv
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
    val activePreset = socialPresets.firstOrNull {
        it.label.equals(platform.trim(), ignoreCase = true) ||
            it.label.equals(canonicalSocialPlatform(platform), ignoreCase = true)
    }
    val presetListState = rememberLazyListState()
    LaunchedEffect(initialPlatform) {
        val idx = socialPresets.indexOfFirst {
            it.label.equals(initialPlatform.trim(), ignoreCase = true) ||
                it.label.equals(canonicalSocialPlatform(initialPlatform), ignoreCase = true)
        }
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
                    val selected = activePreset?.label == preset.label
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
                placeholder = { Text("e.g. WhatsApp, Instagram, Facebook") },
                leadingIcon = {
                    val clean = platform.trim()
                    if (clean.isNotEmpty()) {
                        val method = socialMethodFor(clean, "")
                        PlatformIcon(method.platform, method.type, Modifier.size(18.dp))
                    }
                },
                singleLine = true
            )
            val phoneLikePreview = remember(platform, value) {
                val p = canonicalSocialPlatform(platform)
                val isPhoneLike = p.equals("WhatsApp", ignoreCase = true) || p.equals("Fax", ignoreCase = true)
                if (!isPhoneLike || value.isBlank()) null
                else formatPhoneNumber(value).takeIf { it.isNotBlank() && it != value.trim() }
            }
            OutlinedTextField(
                value = value,
                onValueChange = { value = it },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).semantics { contentDescription = "Social account value" },
                label = { Text(platform.trim().ifBlank { "Account" }) },
                placeholder = { Text(activePreset?.placeholder ?: "Username, ID, or link") },
                supportingText = phoneLikePreview?.let { preview ->
                    { Text(preview, color = MaterialTheme.colorScheme.primary) }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = when {
                        activePreset?.type == ContactType.WEBSITE ||
                            platform.trim().equals("Website", ignoreCase = true) -> KeyboardType.Uri
                        canonicalSocialPlatform(platform).equals("WhatsApp", ignoreCase = true) ||
                            platform.trim().equals("Fax", ignoreCase = true) -> KeyboardType.Phone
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
    ROLE("Job title"),
    DEPARTMENT("Department"),
    COMPANY("Organization"),
    ADDRESS("Address", ContactType.ADDRESS),
    PHONE("Phone", ContactType.PHONE),
    EMAIL("Email", ContactType.EMAIL),
    WECHAT("WeChat", ContactType.WECHAT),
    WEBSITE("Website", ContactType.WEBSITE),
    OTHER("Other", ContactType.OTHER),
    FAX("Fax", ContactType.OTHER),
    NOTES("Notes");

    val multiLine get() = this == ADDRESS || this == NOTES
    val keyboardType get() = when (this) {
        PHONE, FAX -> KeyboardType.Phone
        EMAIL -> KeyboardType.Email
        WEBSITE -> KeyboardType.Uri
        else -> KeyboardType.Text
    }
}

private data class PickWordChip(
    val id: String,
    val text: String
)

private data class PickSideCard(
    val side: String,
    val chips: List<PickWordChip>
)

private fun buildPickSideCards(frontText: String, backText: String): List<PickSideCard> {
    fun chipsFor(side: String, raw: String): PickSideCard? {
        if (raw.isBlank()) return null
        val chips = mutableListOf<PickWordChip>()
        raw.lineSequence()
            .map(String::trim)
            .filter(String::isNotEmpty)
            .forEachIndexed { lineIdx, line ->
                tokenizeForPick(line).forEachIndexed { tokIdx, token ->
                    if (token.selectable && token.text.isNotBlank()) {
                        chips += PickWordChip(id = "$side:$lineIdx:$tokIdx", text = token.text)
                    }
                }
            }
        return if (chips.isEmpty()) null else PickSideCard(side, chips)
    }
    return listOfNotNull(chipsFor("Front", frontText), chipsFor("Back", backText))
}

/**
 * Supports single-tap toggle, vertical scrolling when swiping normally, and continuous
 * press-and-drag (180ms hold or horizontal sweep) selection across multiple word chips in exact order.
 */
internal fun <K> Modifier.wordDragSelect(
    key: Any?,
    hitTest: (Offset) -> K?,
    isPicked: (K) -> Boolean,
    onToggle: (K) -> Unit,
    onSetPicked: (K, Boolean, Boolean) -> Unit,
    onHaptic: (HapticFeedbackType) -> Unit
): Modifier = composed {
    val latestHitTest by rememberUpdatedState(hitTest)
    val latestIsPicked by rememberUpdatedState(isPicked)
    val latestOnToggle by rememberUpdatedState(onToggle)
    val latestOnSetPicked by rememberUpdatedState(onSetPicked)
    val latestOnHaptic by rememberUpdatedState(onHaptic)
    pointerInput(key) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val startId = latestHitTest(down.position) ?: return@awaitEachGesture
            val slop = viewConfiguration.touchSlop
            var pointerPos = down.position

            val phase1 = withTimeoutOrNull(180L) {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.firstOrNull { it.id == down.id }
                        ?: return@withTimeoutOrNull "cancel"
                    if (!change.pressed) {
                        return@withTimeoutOrNull if (change.isConsumed) "cancel" else "tap"
                    }
                    pointerPos = change.position
                    val dx = pointerPos.x - down.position.x
                    val dy = pointerPos.y - down.position.y
                    if (hypot(dx, dy) > slop) {
                        if (abs(dx) > abs(dy) * 1.35f) {
                            change.consume()
                            return@withTimeoutOrNull "drag"
                        } else {
                            return@withTimeoutOrNull "scroll"
                        }
                    }
                }
            }

            when (phase1) {
                "tap" -> {
                    latestOnToggle(startId)
                    return@awaitEachGesture
                }
                "scroll", "cancel" -> return@awaitEachGesture
                else -> Unit
            }

            val adding = !latestIsPicked(startId)
            val visited = HashSet<K>()
            fun visit(id: K, isStart: Boolean) {
                if (visited.add(id)) {
                    latestOnSetPicked(id, adding, !isStart)
                }
            }
            latestOnHaptic(if (phase1 == null) HapticFeedbackType.LongPress else HapticFeedbackType.TextHandleMove)
            visit(startId, isStart = true)
            latestHitTest(pointerPos)?.let { visit(it, isStart = false) }

            while (true) {
                val event = awaitPointerEvent()
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) {
                    change.consume()
                    break
                }
                change.consume()
                latestHitTest(change.position)?.let { visit(it, isStart = false) }
            }
        }
    }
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
    val extractedHandles = remember(frontText, backText) { extractHandles(backText, frontText) }

    val initialSingleLine = remember(initialValue) {
        initialValue.replace(Regex("[\r\n]+"), " ")
    }
    var draft by remember(target, initialSingleLine) {
        mutableStateOf(TextFieldValue(initialSingleLine, TextRange(initialSingleLine.length)))
    }
    // Ordered list preserving exact user tap/drag sequence so preview and saved text always match 1:1.
    var pickedIds by remember(target, initialSingleLine) { mutableStateOf(emptyList<String>()) }

    fun submitDraft() {
        val clean = draft.text.trim()
        if (clean.isNotEmpty() || initialValue.isNotEmpty()) {
            onApply(clean)
            onDismiss()
        }
    }

    // Platform-aware suggestions (e.g., WhatsApp surfaces phone numbers; IG/X/Telegram surface @handles)
    val suggestedItems: List<Suggestion> = remember(target, titleOverride, options, extractedHandles) {
        val platformLower = titleOverride?.trim()?.lowercase(Locale.ROOT).orEmpty()
        when (target) {
            PickTarget.NAME -> options.detectedNames.map { Suggestion(ContactMethod(ContactType.OTHER, it), "Detected") }
            PickTarget.ROLE -> options.roles.map { Suggestion(ContactMethod(ContactType.OTHER, it), "Detected") }
            PickTarget.DEPARTMENT -> options.departments.map { Suggestion(ContactMethod(ContactType.OTHER, it), "Detected") }
            PickTarget.COMPANY -> options.companies.map { Suggestion(ContactMethod(ContactType.OTHER, it), "Detected") }
            PickTarget.FAX -> buildList {
                addAll(options.suggestions.filter { it.method.isFax })
                addAll(options.suggested(ContactType.PHONE).map {
                    it.copy(method = ContactMethod(ContactType.OTHER, it.method.value, label = "Fax"))
                })
            }.distinctBy { it.method.value.lowercase(Locale.ROOT) }
            PickTarget.OTHER -> buildList {
                val canonical = canonicalSocialPlatform(titleOverride.orEmpty())
                val exactPlatform = options.suggestions.filter {
                    it.method.type == ContactType.OTHER &&
                        (platformLower.isEmpty() || it.method.platform.equals(canonical, ignoreCase = true) ||
                            it.method.platform.equals(titleOverride?.trim(), ignoreCase = true))
                }
                addAll(exactPlatform)
                if (canonical.equals("WhatsApp", ignoreCase = true) || canonical.equals("Signal", ignoreCase = true)) {
                    addAll(options.suggested(ContactType.PHONE).map {
                        it.copy(method = ContactMethod(ContactType.OTHER, it.method.value, label = canonical))
                    })
                } else if (platformLower == "fax") {
                    addAll(options.suggested(ContactType.PHONE).map {
                        it.copy(method = ContactMethod(ContactType.OTHER, it.method.value, label = "Fax"))
                    })
                } else if (canonical.lowercase(Locale.ROOT) in setOf(
                        "instagram", "facebook", "messenger", "x", "youtube", "tiktok",
                        "telegram", "threads", "github", "bluesky", "discord", "pinterest",
                        "reddit", "snapchat", "behance", "dribbble", "weibo"
                    )
                ) {
                    extractedHandles.forEach { handle ->
                        add(Suggestion(ContactMethod(ContactType.OTHER, handle, label = canonical.ifBlank { titleOverride.orEmpty() }), "Handle"))
                    }
                }
            }.distinctBy { it.method.value.lowercase(Locale.ROOT) }
            else -> target.contactType?.let { options.suggested(it) }.orEmpty()
        }
    }

    val sideCards = remember(frontText, backText) { buildPickSideCards(frontText, backText) }
    val chipTextById = remember(sideCards) {
        sideCards.flatMap { it.chips }.associate { it.id to it.text }
    }
    var cardsRootCoords by remember(sideCards) { mutableStateOf<LayoutCoordinates?>(null) }
    val chipCoords = remember(sideCards) { HashMap<String, LayoutCoordinates>() }

    fun updatePicked(next: List<String>) {
        pickedIds = next
        val joined = joinPickedTokens(next.mapNotNull { chipTextById[it] })
        draft = TextFieldValue(joined, TextRange(joined.length))
    }

    fun toggleChip(chipId: String) {
        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val next = if (chipId in pickedIds) pickedIds.filterNot { it == chipId } else pickedIds + chipId
        updatePicked(next)
    }

    fun setChipPicked(chipId: String, adding: Boolean, withTick: Boolean) {
        val currentlyIn = chipId in pickedIds
        if (adding == currentlyIn) return
        if (withTick) haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
        val next = if (adding) pickedIds + chipId else pickedIds.filterNot { it == chipId }
        updatePicked(next)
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

            // Live editable result bar — strictly single-line so cards below never jump while selecting.
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { next ->
                        val sanitized = if ('\n' in next.text || '\r' in next.text) {
                            val clean = next.text.replace(Regex("[\r\n]+"), " ")
                            next.copy(
                                text = clean,
                                selection = TextRange(
                                    next.selection.start.coerceAtMost(clean.length),
                                    next.selection.end.coerceAtMost(clean.length)
                                )
                            )
                        } else next
                        if (sanitized.text != draft.text) pickedIds = emptyList()
                        draft = sanitized
                    },
                    modifier = Modifier.weight(1f).semantics { contentDescription = displayTitle },
                    placeholder = {
                        Text(
                            "Tap or slide words below",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    singleLine = true,
                    maxLines = 1,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = target.keyboardType,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(onDone = { submitDraft() }),
                    trailingIcon = {
                        if (draft.text.isNotEmpty()) {
                            IconButton({ draft = TextFieldValue(""); pickedIds = emptyList() }) {
                                Icon(Icons.Default.Close, "Clear ${target.title}")
                            }
                        }
                    }
                )
                Button(
                    onClick = ::submitDraft,
                    enabled = draft.text.isNotBlank() || initialValue.isNotEmpty(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
                ) {
                    Text(if (multiToggle != null && initialValue.isEmpty()) "Add" else "Save")
                }
            }

            Column(
                Modifier
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 22.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // 1. Auto-detected smart suggestions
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
                                val isInDraft = draft.text.trim() == item.method.value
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
                                            pickedIds = emptyList()
                                            draft = TextFieldValue(
                                                item.method.value,
                                                TextRange(item.method.value.length)
                                            )
                                        }
                                    },
                                    shape = shape,
                                    color = if (highlighted) MaterialTheme.colorScheme.primaryContainer
                                    else MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = if (highlighted) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary) else null
                                ) {
                                    Row(
                                        Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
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

                // 2. Unified Front & Back cards with tap + hold-and-slide continuous word selection
                if (sideCards.isNotEmpty()) {
                    val pickedSet = remember(pickedIds) { pickedIds.toSet() }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { cardsRootCoords = it }
                            .wordDragSelect(
                                key = sideCards,
                                hitTest = { pos ->
                                    val root = cardsRootCoords?.takeIf { it.isAttached } ?: return@wordDragSelect null
                                    chipCoords.entries.firstOrNull { (_, c) ->
                                        c.isAttached && root.localBoundingBoxOf(c, clipBounds = false).contains(pos)
                                    }?.key
                                },
                                isPicked = { it in pickedSet },
                                onToggle = ::toggleChip,
                                onSetPicked = ::setChipPicked,
                                onHaptic = { haptic.performHapticFeedback(it) }
                            ),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        for (card in sideCards) {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    Modifier.fillMaxWidth().padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Row(
                                        Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            card.side,
                                            Modifier.weight(1f),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            "Tap or hold & slide",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        for (chip in card.chips) {
                                            val isPicked = chip.id in pickedSet
                                            val shape = RoundedCornerShape(8.dp)
                                            Row(
                                                Modifier
                                                    .onGloballyPositioned { coords -> chipCoords[chip.id] = coords }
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
                                                    .heightIn(min = 32.dp)
                                                    .padding(horizontal = 9.dp, vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    chip.text,
                                                    style = MaterialTheme.typography.bodyMedium,
                                                    color = if (isPicked) MaterialTheme.colorScheme.onPrimaryContainer
                                                    else MaterialTheme.colorScheme.onSurface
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
}
