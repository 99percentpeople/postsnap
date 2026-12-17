package app.postsnap

import android.telephony.PhoneNumberUtils
import java.text.Normalizer
import java.util.Locale

enum class ContactType(val title: String) {
    PHONE("Phone"), EMAIL("Email"), WEBSITE("Website"), ADDRESS("Address"), WECHAT("WeChat"), OTHER("Other")
}

data class ContactMethod(val type: ContactType, val value: String, val label: String = "") {
    val platform: String get() = label.trim().ifBlank { type.title }
    val key get() = type.name + "|" + platform.lowercase(Locale.ROOT) + "|" + contactKey(value)
}

data class ContactDraft(val name: String = "", val fields: List<String> = emptyList()) {
    val text get() = fields.joinToString("\n")
    val available get() = name.isNotEmpty() || fields.isNotEmpty()
}

private val email = Regex("""(?i)[a-z0-9_%+.-]+@[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,24}\b""")
private val web = Regex("""(?i)(?:https?://|www\.)[a-z0-9-]+(?:\.[a-z0-9-]+)+(?:/[a-z0-9_./?&=%#~-]*)?""")
private val domain = Regex("""(?i)(?:[a-z0-9-]+\.)+([a-z]{2,24})(/[^\s]*)?""")
private val domainRejectPrefix = setOf("mr", "mrs", "ms", "dr", "prof", "st", "mt", "no", "fig", "vol", "vs")
private val commonTlds = setOf(
    "com", "org", "net", "edu", "gov", "info", "biz", "app", "dev", "io", "co", "me", "ai", "tv", "cc",
    "cn", "hk", "tw", "jp", "kr", "sg", "uk", "de", "fr", "it", "es", "nl", "ch", "se", "au", "ca", "us", "in",
    "art", "design", "studio", "shop", "store", "site", "page", "xyz", "pro", "club", "museum", "gallery",
    "press", "media", "work", "life", "world", "online", "tech", "cloud", "space", "live", "today", "travel",
    "photo", "blog", "news", "pub", "link", "ink", "top", "vip", "ltd", "inc"
)
private val labeledField = Regex("""(?i)^(wechat|weixin|微信号|微信號|微信|微訊|address|地址|住所|주소|web(?:site)?|url|网站|網址)\s*[:：]\s*(.+)$""")
private val labeledSocial = Regex("""(?i)^(instagram|ig|ins|twitter|x|youtube|yt|telegram|tg|whatsapp|line|linkedin|github|threads|xiaohongshu|red|小红书|小紅書|bilibili|b站|douyin|抖音|qq)\s*[:：]\s*(.+)$""")
private val phone = Regex("""(?<!\d)\+?\(?\d(?:[ \u00a0().-]*\d){6,14}(?![ ().-]*\d)""")
private val date = Regex("""(?:\d{4}[-. ]\d{1,2}[-. ]\d{1,2}|\d{1,2}[-. ]\d{1,2}[-. ]\d{4})""")
private val labeledName = Regex("""(?i)^(?:name|from|sender|姓名|寄件人|寄信人|差出人|이름|성명)\s*[:：]\s*(.{2,48})$""")
private val labeledRole = Regex("""(?i)^(?:role|position|job(?:\s*title)?|title|职位|職位|职务|職務|职称|職稱|头衔|頭銜|役職|직책|직함)\s*[:：]\s*(.{2,56})$""")
private val labeledDepartment = Regex("""(?i)^(?:dept\.?|department|division|team|部门|部門|事业部|事業部|科室|部署|부서)\s*[:：]\s*(.{2,56})$""")
private val labeledCompany = Regex("""(?i)^(?:company|org(?:anization)?|studio|shop|gallery|museum|公司|机构|機構|单位|單位|工作室)\s*[:：]\s*(.{2,64})$""")
private val roleTitleKeyword = Regex(
    """(?i)(?:\b(?:ceo|cto|cfo|coo|cmo|vp|president|founder|co-founder|director|manager|engineer|designer|architect|consultant|partner|professor|curator|illustrator|photographer|artist|editor|producer|lead|head\s+of)\b|经理|經理|总监|總監|主管|主任|总裁|總裁|创始人|創始人|合伙人|合夥人|工程师|工程師|设计师|設計師|顾问|顧問|教授|院长|院長|部长|部長|处长|處長|策展人|插画师|插畫師|摄影师|攝影師|代表董事|代表取締役)"""
)
private val bilingualName = Regex("""^([\u3400-\u9fff]{2,4})\s+([A-Z][A-Za-z'-]+(?:\s+[A-Z][A-Za-z'-]+){1,3})$""")
private val fixAt = Regex("""\s*@\s*""")
private val fixDot = Regex("""\s*\.\s*(?=[A-Za-z])""")
private val fixScheme = Regex("""(?i)(https?)\s*:\s*/\s*/\s*""")
private val ignoredNumberPrefix = Regex("""(?i)^\s*(?:fax|tax id|invoice|order|tracking|日期|编号|編號)\s*[:.]""")
private val segmentSplit = Regex("""(?:\s*[/|·•、;；,，]\s*|\s{2,})""")

private fun isBareDomain(value: String): Boolean {
    val match = domain.matchEntire(value) ?: return false
    val firstLabel = value.substringBefore('.').lowercase(Locale.ROOT)
    if (firstLabel in domainRejectPrefix) return false
    val tld = match.groupValues[1].lowercase(Locale.ROOT)
    val hasPath = match.groupValues[2].isNotEmpty()
    return hasPath || tld in commonTlds
}

private fun contactKey(value: String): String {
    val key = Normalizer.normalize(value.trim(),Normalizer.Form.NFKC)
    return if (key.count(Char::isDigit) >= 7 && key.none(Char::isLetter)) key.filter(Char::isDigit)
        else key.lowercase(Locale.ROOT).removeSuffix("/")
}

fun parseMethod(value: String): ContactMethod {
    val raw = value.trim()
    val normalized = Normalizer.normalize(raw,Normalizer.Form.NFKC)
    val labeled = labeledField.matchEntire(normalized)
    if (labeled != null) {
        val type = when (labeled.groupValues[1].lowercase(Locale.ROOT)) {
            "wechat","weixin","微信","微信号","微信號","微訊" -> ContactType.WECHAT
            "address","地址","住所","주소" -> ContactType.ADDRESS
            else -> ContactType.WEBSITE
        }
        return ContactMethod(type,labeled.groupValues[2].trim())
    }
    val social = labeledSocial.matchEntire(normalized)
    if (social != null) {
        val platform = when (social.groupValues[1].lowercase(Locale.ROOT)) {
            "instagram", "ig", "ins" -> "Instagram"
            "twitter", "x" -> "X"
            "youtube", "yt" -> "YouTube"
            "telegram", "tg" -> "Telegram"
            "whatsapp" -> "WhatsApp"
            "line" -> "LINE"
            "linkedin" -> "LinkedIn"
            "github" -> "GitHub"
            "threads" -> "Threads"
            "xiaohongshu", "red", "小红书", "小紅書" -> "Xiaohongshu"
            "bilibili", "b站" -> "Bilibili"
            "douyin", "抖音" -> "Douyin"
            "qq" -> "QQ"
            else -> social.groupValues[1]
        }
        return ContactMethod(ContactType.OTHER, social.groupValues[2].trim(), label = platform)
    }
    val type = when {
        email.matches(normalized) -> ContactType.EMAIL
        web.matches(normalized) || isBareDomain(normalized) -> ContactType.WEBSITE
        phone.matches(normalized) && !date.matches(normalized) -> ContactType.PHONE
        else -> ContactType.OTHER
    }
    return ContactMethod(type,raw)
}

fun legacyMethods(text: String): List<ContactMethod> = text.lineSequence().filter(String::isNotBlank)
    .map { parseMethod(it).copy(value = it) }.toList()

private val phoneExtSuffix = Regex("""^(.+?)\s*((?:ext\.?|x|转|分机|#)\s*\d+)$""", RegexOption.IGNORE_CASE)
private val phoneAllowedChars = Regex("""^[\d+\s\u00a0().\-/·]+$""")
private val cnMobileDigits = Regex("""^1[3-9]\d{9}$""")
private val cnServiceDigits = Regex("""^[48]00\d{7}$""")
private val cnLandline3Digits = Regex("""^0(?:10|2\d)\d{8}$""")
private val cnLandline4Digits = Regex("""^0[3-9]\d{2}\d{7,8}$""")

private fun formatPhoneFallback(hasPlus: Boolean, digits: String): String? {
    if (hasPlus) {
        return when {
            digits.startsWith("86") -> {
                val n = digits.substring(2)
                when {
                    cnMobileDigits.matches(n) -> "+86 ${n.substring(0, 3)} ${n.substring(3, 7)} ${n.substring(7)}"
                    (n.startsWith("10") || n.startsWith("2")) && n.length == 10 ->
                        "+86 ${n.substring(0, 2)} ${n.substring(2, 6)} ${n.substring(6)}"
                    n.length == 11 && n[0] in '3'..'9' ->
                        "+86 ${n.substring(0, 3)} ${n.substring(3, 7)} ${n.substring(7)}"
                    n.length == 10 && n[0] in '3'..'9' ->
                        "+86 ${n.substring(0, 3)} ${n.substring(3, 6)} ${n.substring(6)}"
                    else -> null
                }
            }
            (digits.startsWith("852") || digits.startsWith("853")) && digits.length == 11 -> {
                val cc = digits.substring(0, 3)
                val n = digits.substring(3)
                "+$cc ${n.substring(0, 4)} ${n.substring(4)}"
            }
            digits.startsWith("886") && digits.length == 12 && digits[3] == '9' -> {
                val n = digits.substring(3)
                "+886 ${n.substring(0, 3)} ${n.substring(3, 6)} ${n.substring(6)}"
            }
            digits.startsWith("81") && digits.length == 12 && digits.substring(2, 4) in setOf("70", "80", "90") -> {
                val n = digits.substring(2)
                "+81 ${n.substring(0, 2)}-${n.substring(2, 6)}-${n.substring(6)}"
            }
            digits.startsWith("81") && digits.length == 11 -> {
                val n = digits.substring(2)
                "+81 ${n.substring(0, 2)}-${n.substring(2, 5)}-${n.substring(5)}"
            }
            digits.startsWith("1") && digits.length == 11 -> {
                val n = digits.substring(1)
                "+1 ${n.substring(0, 3)}-${n.substring(3, 6)}-${n.substring(6)}"
            }
            else -> null
        }
    }
    return when {
        cnMobileDigits.matches(digits) -> "${digits.substring(0, 3)} ${digits.substring(3, 7)} ${digits.substring(7)}"
        cnServiceDigits.matches(digits) -> "${digits.substring(0, 3)} ${digits.substring(3, 6)} ${digits.substring(6)}"
        cnLandline3Digits.matches(digits) -> "${digits.substring(0, 3)} ${digits.substring(3, 7)} ${digits.substring(7)}"
        cnLandline4Digits.matches(digits) -> {
            val tail = digits.substring(4)
            if (tail.length == 8) "${digits.substring(0, 4)} ${tail.substring(0, 4)} ${tail.substring(4)}"
            else "${digits.substring(0, 4)} ${tail.substring(0, 3)} ${tail.substring(3)}"
        }
        digits.length == 8 && digits[0] != '0' -> "${digits.substring(0, 4)} ${digits.substring(4)}"
        digits.length == 10 && digits[0] != '0' -> "${digits.substring(0, 3)}-${digits.substring(3, 6)}-${digits.substring(6)}"
        else -> null
    }
}

fun formatPhoneNumber(raw: String, defaultCountry: String = Locale.getDefault().country): String {
    val normalized = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC)
        .replace('\u00a0', ' ')
        .replace(Regex("""[‐‑–—−]"""), "-")
        .trim()
    if (normalized.isEmpty()) return ""

    val extMatch = phoneExtSuffix.matchEntire(normalized)
    val mainPart = (extMatch?.groupValues?.get(1) ?: normalized).trim()
    val extPart = extMatch?.groupValues?.get(2)?.trim()
    if (!phoneAllowedChars.matches(mainPart)) return raw.trim()

    val hasPlus = mainPart.startsWith("+")
    val digits = mainPart.filter(Char::isDigit)
    if (digits.length < 7 || digits.length > 15) {
        return normalized.replace(Regex("""\s+"""), " ")
    }
    val compact = if (hasPlus) "+$digits" else digits
    val looksChinese = !hasPlus && (
        cnMobileDigits.matches(digits) ||
            cnServiceDigits.matches(digits) ||
            cnLandline3Digits.matches(digits) ||
            cnLandline4Digits.matches(digits)
        )
    val region = when {
        looksChinese -> "CN"
        defaultCountry.length == 2 -> defaultCountry.uppercase(Locale.ROOT)
        else -> "CN"
    }
    val platformFormatted = runCatching { PhoneNumberUtils.formatNumber(compact, region) }
        .getOrNull()
        ?.trim()
        ?.takeIf { it.isNotEmpty() && it != compact }
    val formattedMain = platformFormatted
        ?: formatPhoneFallback(hasPlus, digits)
        ?: mainPart.replace(Regex("""\s+"""), " ")
    return if (extPart != null) "$formattedMain $extPart" else formattedMain
}

fun cleanMethods(methods: List<ContactMethod>) = methods
    .map { method ->
        val trimmedValue = method.value.trim()
        val trimmedLabel = method.label.trim()
        val isPhoneLike = method.type == ContactType.PHONE ||
            (method.platform.equals("WhatsApp", ignoreCase = true) && !trimmedValue.startsWith("http", ignoreCase = true))
        val formatted = if (isPhoneLike && trimmedValue.isNotEmpty()) formatPhoneNumber(trimmedValue) else trimmedValue
        method.copy(value = formatted, label = trimmedLabel)
    }
    .filter { it.value.isNotEmpty() }
    .distinctBy { it.key }

data class Suggestion(val method: ContactMethod, val source: String)

private fun parseLine(line: String): List<ContactMethod> {
    val method = parseMethod(line)
    return when {
        method.type == ContactType.WECHAT || method.type == ContactType.ADDRESS -> listOf(method)
        method.type == ContactType.OTHER && method.label.isNotBlank() -> listOf(method)
        method.type == ContactType.WEBSITE && isBareDomain(Normalizer.normalize(method.value.trim(), Normalizer.Form.NFKC)) -> listOf(method)
        else -> contactsIn(line).map(::parseMethod)
    }
}

private val shortLabelPrefix = Regex("""^(?:[A-Za-z]{2,12}|[\u3400-\u9fff]{2,5})\s*[:：]\s*(.+)$""")
private val inlineDelimiter = Regex("""(?:\s+/\s+|\s*[|·•、;；,，]\s*|\s{2,})""")
private val inlineLeadingLabel = Regex("""^((?:[A-Za-z]{2,12}|[\u3400-\u9fff]{2,5})\s*[:：])\s*(.+)$""")
private val pickKeywordPrefix = Regex(
    """^(?i)(tel|phone|mob(?:ile)?|cell|fax|email|e-mail|mail|web(?:site)?|url|wechat|weixin|whatsapp|telegram|tg|instagram|ig|ins|twitter|youtube|yt|line|linkedin|github|threads|xiaohongshu|red|bilibili|douyin|qq|name|from|sender|role|position|title|dept\.?|department|address|company|studio|微信号|微信號|微信|微訊|电话|電話|手机|手機|邮箱|郵箱|网址|網址|地址|姓名|职位|職位|职务|職務|部门|部門|公司|工作室|小红书|小紅書|抖音|b站)(?:(?:\s*[:：]\s*)|\s+)(.+)$"""
)
private val atHandle = Regex("""(?<![A-Za-z0-9._%+-])@[A-Za-z0-9._-]{2,32}\b""")
private val pickSplit = Regex("""(?:\s*[/|·•、;；,，]\s*|\s+)""")

data class InlineToken(val text: String, val selectable: Boolean = true)

// Join user-picked word chips strictly in the exact order tapped:
// - Never inserts extra spaces/newlines for CJK text, punctuation, or URL fragments.
// - Inserts a single space only between adjacent ASCII words/punctuation boundaries (e.g. "Creative" + "Director").
internal fun joinPickedTokens(tokens: List<String>): String {
    val clean = tokens.map(String::trim).filter(String::isNotEmpty)
    if (clean.isEmpty()) return ""
    val sb = StringBuilder(clean[0])
    for (i in 1 until clean.size) {
        val prev = clean[i - 1]
        val next = clean[i]
        val a = prev.last()
        val b = next.first()
        val needsSpace = a.code < 128 && b.code < 128 &&
            (a.isLetterOrDigit() || a in ",.;:!?") &&
            b.isLetterOrDigit()
        if (needsSpace) sb.append(' ')
        sb.append(next)
    }
    return sb.toString()
}

internal fun extractHandles(vararg sides: String): List<String> = buildList {
    for (side in sides) {
        for (line in side.lineSequence()) {
            val withoutEmails = email.replace(line, " ")
            atHandle.findAll(withoutEmails).forEach { add(it.value) }
        }
    }
}.distinctBy { it.lowercase(Locale.ROOT) }

// Smart fine-grained tokenizer for Pick-from-text: strips leading field labels, keeps atomic
// emails/URLs/phones/@handles whole, and splits remaining prose into easy-to-tap word chips.
fun tokenizeForPick(line: String): List<InlineToken> {
    val trimmed = line.trim()
    if (trimmed.isEmpty()) return emptyList()
    val tokens = mutableListOf<InlineToken>()

    val body = run {
        val kw = pickKeywordPrefix.matchEntire(trimmed)
        if (kw != null && !kw.groupValues[2].trim().startsWith("//")) {
            tokens += InlineToken(kw.groupValues[1].trim(), selectable = false)
            kw.groupValues[2].trim()
        } else {
            val generic = inlineLeadingLabel.matchEntire(trimmed)
            if (generic != null && !generic.groupValues[2].trim().startsWith("//")) {
                tokens += InlineToken(generic.groupValues[1].trim(), selectable = false)
                generic.groupValues[2].trim()
            } else trimmed
        }
    }
    if (body.isEmpty()) return tokens

    // Protect emails, URLs, bare domains, @handles, and phone numbers from being split on spaces.
    val protected = mutableListOf<IntRange>()
    fun addRanges(regex: Regex, filter: (MatchResult) -> Boolean = { true }) {
        for (m in regex.findAll(body)) {
            if (!filter(m)) continue
            val r = m.range
            if (protected.none { it.first <= r.last && r.first <= it.last }) {
                protected += r
            }
        }
    }
    addRanges(email)
    addRanges(web)
    addRanges(atHandle)
    addRanges(phone) { !date.matches(it.value) && it.value.filter(Char::isDigit).toSet().size >= 3 }
    protected.sortBy { it.first }

    fun emitFreeText(chunk: String) {
        if (chunk.isBlank()) return
        var pos = 0
        for (sep in pickSplit.findAll(chunk)) {
            if (sep.range.first > pos) {
                val word = chunk.substring(pos, sep.range.first).trim()
                if (word.isNotEmpty()) tokens += InlineToken(word, selectable = true)
            }
            val visibleSep = sep.value.trim()
            if (visibleSep.isNotEmpty()) tokens += InlineToken(visibleSep, selectable = false)
            pos = sep.range.last + 1
        }
        if (pos < chunk.length) {
            val tail = chunk.substring(pos).trim()
            if (tail.isNotEmpty()) tokens += InlineToken(tail, selectable = true)
        }
    }

    var cursor = 0
    for (range in protected) {
        if (range.first > cursor) emitFreeText(body.substring(cursor, range.first))
        val atomic = body.substring(range.first, range.last + 1).trim()
        if (atomic.isNotEmpty()) tokens += InlineToken(atomic, selectable = true)
        cursor = range.last + 1
    }
    if (cursor < body.length) emitFreeText(body.substring(cursor))
    return tokens
}

fun tokenizeLine(line: String): List<InlineToken> {
    val trimmed = line.trim()
    if (trimmed.isEmpty()) return emptyList()
    val tokens = mutableListOf<InlineToken>()
    fun emitPart(rawPart: String) {
        val part = rawPart.trim()
        if (part.isEmpty()) return
        val labeled = inlineLeadingLabel.matchEntire(part)
        if (labeled != null) {
            val prefix = labeled.groupValues[1].trim()
            val rest = labeled.groupValues[2].trim()
            if (!rest.startsWith("//") && rest.isNotEmpty()) {
                tokens += InlineToken(prefix, selectable = false)
                tokens += InlineToken(rest, selectable = true)
                return
            }
        }
        tokens += InlineToken(part, selectable = true)
    }
    val wholeLabel = inlineLeadingLabel.matchEntire(trimmed)
    val body = if (wholeLabel != null && !wholeLabel.groupValues[2].trim().startsWith("//")) {
        tokens += InlineToken(wholeLabel.groupValues[1].trim(), selectable = false)
        wholeLabel.groupValues[2].trim()
    } else trimmed
    var cursor = 0
    for (match in inlineDelimiter.findAll(body)) {
        if (match.range.first > cursor) emitPart(body.substring(cursor, match.range.first))
        val sep = match.value.trim()
        if (sep.isNotEmpty()) tokens += InlineToken(sep, selectable = false)
        cursor = match.range.last + 1
    }
    if (cursor < body.length) emitPart(body.substring(cursor))
    return tokens
}

fun textSegments(line: String): List<String> {
    val trimmed = line.trim()
    if (trimmed.isEmpty()) return emptyList()
    val result = mutableListOf<String>()
    val normalized = Normalizer.normalize(trimmed, Normalizer.Form.NFKC)
    val labeled = labeledField.matchEntire(normalized)?.groupValues?.get(2)?.trim()
        ?: labeledSocial.matchEntire(normalized)?.groupValues?.get(2)?.trim()
        ?: labeledName.matchEntire(normalized)?.groupValues?.get(1)?.trim()
        ?: labeledRole.matchEntire(normalized)?.groupValues?.get(1)?.trim()
        ?: labeledDepartment.matchEntire(normalized)?.groupValues?.get(1)?.trim()
        ?: labeledCompany.matchEntire(normalized)?.groupValues?.get(1)?.trim()
    if (!labeled.isNullOrBlank() && labeled != trimmed) result += labeled
    val source = labeled ?: trimmed
    for (part in segmentSplit.split(source)) {
        val clean = part.trim().trim(':', '：', '-', '—', '(', ')', '（', '）')
        if (clean.length >= 2 && clean != trimmed) result += clean
        val stripped = shortLabelPrefix.matchEntire(clean)?.groupValues?.get(1)?.trim()
        if (!stripped.isNullOrBlank() && stripped.length >= 2 && stripped != clean) result += stripped
    }
    return result.distinct()
}

// Parse once per OCR change. Each section can also pick unrecognised text by hand.
internal class ContactOptions(front: String, back: String) {
    private data class Line(val text: String,val side: String,val methods: List<ContactMethod>)
    private val lines = listOf("Back" to back,"Front" to front).flatMap { (source,text) ->
        text.lineSequence().map(String::trim).filter(String::isNotEmpty).map {
            Line(it,source,parseLine(it))
        }
    }.distinctBy { it.text }
    val names = lines.map { contactDraft(it.text).name.ifEmpty { it.text } }.distinct()
    val roles = lines.mapNotNull { line ->
        val normalized = Normalizer.normalize(line.text, Normalizer.Form.NFKC).trim()
        labeledRole.matchEntire(normalized)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty)
            ?: normalized.takeIf {
                line.methods.isEmpty() &&
                    it.length in 2..48 &&
                    labeledName.matchEntire(it) == null &&
                    labeledDepartment.matchEntire(it) == null &&
                    labeledCompany.matchEntire(it) == null &&
                    roleTitleKeyword.containsMatchIn(it)
            }
    }.distinct()
    val departments = lines.mapNotNull { line ->
        val normalized = Normalizer.normalize(line.text, Normalizer.Form.NFKC).trim()
        labeledDepartment.matchEntire(normalized)?.groupValues?.get(1)?.trim()?.takeIf(String::isNotEmpty)
    }.distinct()
    val companies = lines.mapNotNull { line ->
        val normalized = Normalizer.normalize(line.text, Normalizer.Form.NFKC)
        labeledCompany.matchEntire(normalized)?.groupValues?.get(1)?.trim()
    }.distinct()
    val allLines: List<Pair<String, String>> = lines.map { it.side to it.text }
    val suggestions = lines.flatMap { line -> line.methods.map { Suggestion(it,line.side) } }
        .distinctBy { it.method.key }

    fun suggested(type: ContactType) = suggestions.filter { it.method.type == type }
    fun otherLines(type: ContactType): List<Suggestion> {
        val keys = suggested(type).map { it.method.key }.toSet()
        return lines.filter { line -> line.methods.none { it.type == type } }
            .map { Suggestion(ContactMethod(type,it.text),it.side) }
            .filter { it.method.key !in keys }.distinctBy { it.method.key }
    }
}

// Process each OCR line separately so a street number and a postcode never form a phone.
fun contactDraft(vararg sides: String): ContactDraft {
    val fields = mutableListOf<String>()
    val possibleNames = mutableListOf<String>()
    var name = ""
    for (side in sides) for (raw in side.lineSequence()) {
        val line = Normalizer.normalize(raw,Normalizer.Form.NFKC).trim().trim('•','·','|').trim()
        if (name.isEmpty()) {
            val candidate = labeledName.matchEntire(line)?.groupValues?.get(1)?.trim()
            if (candidate != null && candidate.any(Char::isLetter) &&
                candidate.all { it.isLetter() || it in " .-'·" }) name = candidate
        }
        bilingualName.matchEntire(line)?.let { possibleNames += line }
        val fixed = line.replace(fixAt, "@")
            .replace(fixDot, ".")
            .replace(fixScheme, "$1://")
        fields += email.findAll(fixed).map { it.value.trimStart('.') }
        val withoutEmails = email.replace(fixed,"|")
        fields += web.findAll(withoutEmails).map { it.value.trimEnd('.') }
        val remaining = web.replace(withoutEmails, "|")
        if (remaining.contains(ignoredNumberPrefix)) continue
        phone.findAll(remaining).forEach {
            val value = it.value
            if (!date.matches(value) && value.filter(Char::isDigit).toSet().size >= 3) fields.add(value)
        }
    }
    // An unlabeled bilingual heading needs corroboration from a personal email.
    if (name.isEmpty()) {
        val locals = fields.filter { '@' in it }.map { normalize(it.substringBefore('@')) }
        name = possibleNames.firstOrNull { line ->
            line.split(' ').drop(1).filter { it.length >= 3 }.any { token ->
                locals.any { normalize(token) in it }
            }
        }.orEmpty()
    }
    return ContactDraft(name, fields.distinctBy(::contactKey).take(8))
}

fun contactsIn(text: String): List<String> = contactDraft(text).fields
