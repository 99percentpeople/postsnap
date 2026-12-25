package app.postsnap

import java.util.Locale
import kotlin.math.max

/**
 * Per-card-type field templates, offline card classifier, and structured field extractors.
 * Designed so new card types and optional local LLM/VLM extractors can plug into the same schema.
 */
data class CardFieldSpec(
    val key: String,
    val label: String,
    val placeholder: String
)

private val knownFieldLabels = mapOf(
    "name" to "Name",
    "role" to "Job title",
    "department" to "Department",
    "company" to "Organization",
    "location" to "Location",
    "date" to "Date",
    "artist" to "Artist / Series",
    "event_date" to "Date & Time",
    "venue" to "Venue",
    "seat" to "Seat / Gate",
    "price" to "Price",
    "ticket_no" to "Ticket No.",
    "card_no" to "Card No.",
    "tier" to "Tier / Level",
    "expiry" to "Valid Thru",
    "issuer" to "Brand / Issuer",
    "series" to "Series / IP",
    "character" to "Character / Subject",
    "edition" to "No. / Edition",
    "rarity" to "Rarity / Year",
    "code" to "Reference / ID",
    "industry" to "Industry"
)

internal val identityFieldKeys = setOf("name", "role", "department", "company")

internal fun cardFieldLabel(key: String): String =
    knownFieldLabels[key.trim().lowercase(Locale.ROOT)]
        ?: key.trim().replace('_', ' ').replaceFirstChar { it.titlecase(Locale.ROOT) }.ifBlank { "Detail" }

/**
 * Selects additional distinct values (e.g. English name alongside Chinese name, secondary job title,
 * or second organization) while skipping exact, contained, Traditional/Simplified, or OCR-typo duplicates.
 */
internal fun collectExtraFieldValues(
    existingValues: Collection<String>,
    candidates: Collection<String>,
    limit: Int = 2
): List<String> {
    if (limit <= 0 || candidates.isEmpty()) return emptyList()
    val kept = existingValues.map(String::trim).filter(String::isNotEmpty).toMutableList()
    val extras = mutableListOf<String>()
    for (raw in candidates) {
        if (extras.size >= limit) break
        val clean = raw.trim()
        if (clean.isEmpty()) continue
        val overlapsExisting = kept.any { ex ->
            areNearDuplicateValues(ex, clean) || run {
                val a = normalize(ex)
                val b = normalize(clean)
                a == b || (minOf(a.length, b.length) >= 2 && (a in b || b in a))
            }
        }
        if (overlapsExisting) continue
        kept += clean
        extras += clean
    }
    return extras
}

internal fun fieldSpecsFor(type: CardType): List<CardFieldSpec> = when (type) {
    CardType.POSTCARD -> listOf(
        CardFieldSpec("location", "Location", "City, landmark, or country"),
        CardFieldSpec("date", "Date", "Postmark or travel date"),
        CardFieldSpec("artist", "Artist / Series", "Illustrator, studio, or series")
    )
    CardType.BUSINESS -> listOf(
        CardFieldSpec("industry", "Industry", "Field or specialty"),
        CardFieldSpec("code", "Reference / ID", "Member or employee ID")
    )
    CardType.TICKET -> listOf(
        CardFieldSpec("event_date", "Date & Time", "2026-05-18 19:30"),
        CardFieldSpec("venue", "Venue", "Museum, theater, hall, or station"),
        CardFieldSpec("seat", "Seat / Gate", "Section, row, seat, or gate"),
        CardFieldSpec("price", "Price", "Ticket fare or face value"),
        CardFieldSpec("ticket_no", "Ticket No.", "Order or ticket reference")
    )
    CardType.MEMBERSHIP -> listOf(
        CardFieldSpec("card_no", "Card No.", "Member number or ID"),
        CardFieldSpec("tier", "Tier / Level", "VIP, Gold, Platinum…"),
        CardFieldSpec("expiry", "Valid Thru", "Expiry date"),
        CardFieldSpec("issuer", "Brand / Issuer", "Store, club, or organization")
    )
    CardType.COLLECTIBLE -> listOf(
        CardFieldSpec("series", "Series / IP", "Set, exhibition, or franchise"),
        CardFieldSpec("character", "Character / Subject", "Featured subject"),
        CardFieldSpec("edition", "No. / Edition", "e.g. 024/300 or Vol. 2"),
        CardFieldSpec("rarity", "Rarity / Year", "SSR, Limited, 2026…")
    )
    CardType.OTHER -> listOf(
        CardFieldSpec("date", "Date", "Relevant date"),
        CardFieldSpec("location", "Location", "Place or source"),
        CardFieldSpec("code", "Reference / ID", "Number or code")
    )
}

internal fun cleanCardFields(fields: Collection<CardField>): List<CardField> {
    val seen = LinkedHashMap<String, CardField>()
    for (field in fields) {
        val k = field.key.trim().lowercase(Locale.ROOT)
        val v = field.value.trim()
        if (k.isEmpty() || v.isEmpty()) continue
        val clean = CardField(k, v, field.label.trim())
        seen.putIfAbsent(clean.dedupKey, clean)
    }
    return seen.values.toList()
}

internal fun cleanCardBarcodes(barcodes: Collection<CardBarcode>): List<CardBarcode> {
    val seen = LinkedHashMap<String, CardBarcode>()
    for (barcode in barcodes) {
        val v = barcode.value.trim()
        if (v.isEmpty()) continue
        val clean = CardBarcode(normalizeBarcodeFormat(barcode.format), v, barcode.back)
        seen.putIfAbsent(clean.dedupKey, clean)
    }
    return seen.values.toList()
}

private val postcardCue = Regex(
    "(?iu)\\b(?:post\\s*card|carte\\s+postale|postkarte|place\\s+stamp\\s+here|air\\s*mail|par\\s+avion)\\b|" +
        "(?:明信片|中国邮政|贴邮票处|邮政编码|郵便はがき|はがき|切手|우편엽서)"
)
private val strongTicketCue = Regex(
    "(?iu)\\b(?:admission|admit\\s+one|ticket|boarding\\s+pass|e-?ticket|entry\\s+pass|seat|row|gate|platform|flight|depart|departure|valid\\s+for\\s+one)\\b|" +
        "(?:门票|入场券|参观券|演出票|电影票|登机牌|火车票|车票|高铁|检票口|检票|座位|排\\s*\\d+\\s*号|车厢|票价|观众联|副券|入場券|乗車券|搭乗券)"
)
private val weakTicketCue = Regex(
    "(?iu)\\b(?:exhibition|concert|theatre|theater|cinema)\\b|(?:展期|展览会)"
)
private val membershipCue = Regex(
    "(?iu)\\b(?:member(?:ship)?|vip\\s*card|loyalty|rewards?|club\\s+card|gift\\s+card|privilege|points|member\\s*(?:id|no\\.?)|card\\s*no\\.?)\\b|" +
        "(?:会员卡|会员号|贵宾卡|储值卡|积分卡|礼品卡|联名卡|尊享|会员等级|有效期至|卡号|会員証|ポイントカード)"
)
private val collectibleCue = Regex(
    "(?iu)\\b(?:limited\\s+edition|collector|trading\\s+card|first\\s+edition|serial\\s*no\\.?|foil|holo|promo\\s+card|ssr|ur|sp)\\b|" +
        "(?:限量版|限量编号|纪念卡|收藏卡|藏书票|特典|集章|透卡|小卡|编号\\s*[:：]?\\s*\\d+\\s*/\\s*\\d+)"
)
private val oneDBarcodeFormats = setOf(
    "CODE_128", "CODE_39", "CODE_93", "CODABAR", "EAN_13", "EAN_8", "UPC_A", "UPC_E", "ITF", "DATA_BAR", "DATA_BAR_EXPANDED"
)
private val ticketBarcodeFormats = setOf("AZTEC", "PDF_417")

internal fun classifyCardType(
    frontText: String,
    backText: String = "",
    barcodes: List<CardBarcode> = emptyList(),
    frontAspect: Float = 1.5f,
    contactOptions: ContactOptions? = null
): CardType {
    val combined = listOf(frontText, backText).filter(String::isNotBlank).joinToString("\n")
    val normAspect = if (frontAspect > 0.1f) max(frontAspect, 1f / frontAspect) else 1.5f
    val opts = contactOptions ?: ContactOptions(frontText, backText)

    var postcardScore = 0
    var businessScore = 0
    var ticketScore = 0
    var membershipScore = 0
    var collectibleScore = 0

    // Distinct-cue saturated scoring prevents a single repeated topical word (e.g. "EXHIBITION"
    // printed on an event organizer's business card) from linearly drowning out balanced evidence.
    fun distinctMatches(regex: Regex, cap: Int = 4): Int =
        regex.findAll(combined).map { it.value.lowercase(Locale.ROOT).trim() }.distinct().take(cap).count()

    val strongTicketHits = distinctMatches(strongTicketCue)
    val weakTicketHits = distinctMatches(weakTicketCue, cap = 2)
    postcardScore += distinctMatches(postcardCue) * 4
    ticketScore += strongTicketHits * 4 + weakTicketHits * 2
    membershipScore += distinctMatches(membershipCue) * 3
    collectibleScore += distinctMatches(collectibleCue) * 3

    // Barcode format signals
    val formats = barcodes.mapTo(HashSet()) { it.normalizedFormat }
    val hasTicketBarcode = formats.any { it in ticketBarcodeFormats }
    if (hasTicketBarcode) ticketScore += 4
    if (formats.any { it in oneDBarcodeFormats }) {
        membershipScore += 2
        if (strongTicketHits > 0) ticketScore += 2
    }

    // Contact / business card density signals
    val hasEmail = opts.suggestions.any { it.method.type == ContactType.EMAIL }
    val hasPhone = opts.suggestions.any { it.method.type == ContactType.PHONE }
    val hasRoleOrDept = opts.roles.isNotEmpty() || opts.departments.isNotEmpty()
    val hasCompany = opts.companies.isNotEmpty()
    val hasName = opts.detectedName.isNotBlank()
    if (hasEmail) businessScore += 2
    if (hasPhone) businessScore += 2
    if (hasRoleOrDept) businessScore += 3
    if (hasCompany && (hasEmail || hasPhone || hasName)) businessScore += 2
    if (hasName && (hasEmail || hasPhone)) businessScore += 2
    if (opts.suggestions.size >= 3) businessScore += 2

    // Physical aspect ratio nudges
    if (normAspect >= 2.05f) ticketScore += 2
    if (normAspect in 1.66f..1.86f && businessScore >= 4) businessScore += 2
    if (normAspect in 1.53f..1.64f && membershipScore >= 2) membershipScore += 1
    if (normAspect in 1.32f..1.58f && frontText.count(Char::isLetterOrDigit) <= 24) postcardScore += 1

    // Serial / edition pattern e.g. "024/300" or "NO. 0088"
    val hasSeat = seatPattern.containsMatchIn(combined)
    if (editionPattern.containsMatchIn(combined)) collectibleScore += 3
    if (hasSeat) ticketScore += 3
    if (pricePattern.containsMatchIn(combined) && strongTicketHits > 0) ticketScore += 2
    if (expiryPattern.containsMatchIn(combined)) membershipScore += 2

    // A full personal business card (name + role + email + phone) cannot be overridden solely by
    // weak topical words like "exhibition" without explicit admission/seat/ticket-barcode proof.
    if (businessScore >= 8 && strongTicketHits == 0 && !hasSeat && !hasTicketBarcode) {
        ticketScore = minOf(ticketScore, 3)
    }

    val scores = listOf(
        CardType.TICKET to ticketScore,
        CardType.MEMBERSHIP to membershipScore,
        CardType.BUSINESS to businessScore,
        CardType.COLLECTIBLE to collectibleScore,
        CardType.POSTCARD to postcardScore
    ).sortedByDescending { it.second }

    val (bestType, bestScore) = scores.first()
    if (bestScore < 3) return CardType.POSTCARD
    // Avoid misclassifying a postcard that happens to carry a museum/publisher phone & email on the back.
    if (bestType == CardType.BUSINESS && postcardScore >= 4) return CardType.POSTCARD
    if (bestType == CardType.BUSINESS && bestScore < 5) return CardType.POSTCARD
    return bestType
}

private val dateTimePattern = Regex(
    """(?i)(?:20\d{2}[./\-年]\s*\d{1,2}[./\-月]\s*\d{1,2}日?(?:\s+\d{1,2}:\d{2}(?:\s*[-–~]\s*\d{1,2}:\d{2})?)?|\d{1,2}\s+(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\.?\s+20\d{2}(?:\s+\d{1,2}:\d{2})?|(?:Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)[a-z]*\.?\s+\d{1,2},?\s+20\d{2})"""
)
private val pricePattern = Regex(
    """(?i)(?:(?:¥|￥|RMB|CNY|USD|HK\$|NT\$|US\$|€|£|\$)\s*\d+(?:[.,]\d{1,2})?|\d+(?:[.,]\d{1,2})?\s*(?:元|円|JPY|HKD|TWD|USD|EUR))"""
)
private val seatPattern = Regex(
    """(?iu)(?:(?:[A-Z0-9一二三四五六七八九十]+区\s*)?\d{1,2}\s*排\s*\d{1,3}\s*[座号]|\d{1,2}\s*车\s*\d{1,2}[A-F]\s*号?|(?:Sec(?:tion)?|Row|Seat|Gate|Platform)\s*[:#]?\s*[A-Z0-9-]{1,10}(?:\s+(?:Row|Seat|Gate)\s*[:#]?\s*[A-Z0-9-]{1,10})*|检票口?\s*[:：]?\s*[A-Z0-9]{1,8})"""
)
private val venuePattern = Regex(
    """(?iu)([\p{L}\p{N}·・\s\-]{2,28}?(?:美术馆|博物馆|展览馆|展览中心|音乐厅|大剧院|剧院|影城|影院|体育馆|体育场|艺术中心|文化中心|纪念馆|图书馆|国际机场|火车站|Museum|Gallery|Theater|Theatre|Hall|Arena|Center|Centre|Pavilion|Cinema|Station))"""
)
private val cardNoPattern = Regex(
    """(?iu)(?:(?:Card|Member(?:ship)?|VIP|Ticket|Order|Ref|Booking)\s*(?:No\.?|Number|ID|#)\s*[:：]?\s*|(?<!\p{L})(?:卡号|会员号|票号|订单号|编号)\s*[:：]?\s*)([A-Z0-9][A-Z0-9\- ]{3,24})"""
)
private val expiryPattern = Regex(
    """(?iu)(?:(?:Valid\s*Thru|Expires?|Exp\.?|有效期至?)\s*[:：]?\s*)(20\d{2}[./\-年]\d{1,2}(?:[./\-月]\d{1,2}日?)?|\d{2}/\d{2,4})"""
)
private val specificTierPattern = Regex(
    """(?iu)\b(SVIP|VIP|Platinum|Diamond|Gold|Silver|Black\s*Card|Premier|Executive)\b|(黑金卡?|钻石卡?|白金卡?|黄金卡?|金卡|银卡)"""
)
private val fallbackTierPattern = Regex(
    """(?iu)(尊享会员(?!卡)|超级会员(?!卡))"""
)
private val editionPattern = Regex(
    """(?iu)(?:(?:No\.?|#|Edition|编号)\s*[:：]?\s*\d{1,5}\s*/\s*\d{1,5})"""
)
private val rarityPattern = Regex(
    """(?iu)\b(SSR|UR|SR|SP|PR|SEC|LR|Limited\s+Edition|First\s+Edition)\b|(限量版|特典)"""
)

internal fun extractCardFields(
    cardType: CardType,
    frontText: String,
    backText: String = "",
    barcodes: List<CardBarcode> = emptyList()
): List<CardField> {
    val combined = listOf(frontText, backText).filter(String::isNotBlank).joinToString("\n")
    if (combined.isBlank() && barcodes.isEmpty()) return emptyList()
    val found = mutableListOf<CardField>()

    fun addFirst(key: String, regex: Regex, group: Int = 0) {
        val m = regex.find(combined) ?: return
        val v = (if (group > 0 && group <= m.groupValues.lastIndex) m.groupValues[group] else m.value)
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (v.isNotEmpty()) found += CardField(key, v)
    }

    when (cardType) {
        CardType.TICKET -> {
            addFirst("event_date", dateTimePattern)
            addFirst("venue", venuePattern, group = 1)
            addFirst("seat", seatPattern)
            addFirst("price", pricePattern)
            addFirst("ticket_no", cardNoPattern, group = 1)
            if (found.none { it.key == "ticket_no" }) {
                barcodes.firstOrNull { it.normalizedFormat in oneDBarcodeFormats }?.let {
                    found += CardField("ticket_no", it.value)
                }
            }
        }
        CardType.MEMBERSHIP -> {
            addFirst("card_no", cardNoPattern, group = 1)
            if (found.none { it.key == "card_no" }) {
                barcodes.firstOrNull { it.normalizedFormat in oneDBarcodeFormats }?.let {
                    found += CardField("card_no", it.value)
                }
            }
            addFirst("tier", specificTierPattern)
            if (found.none { it.key == "tier" }) addFirst("tier", fallbackTierPattern)
            addFirst("expiry", expiryPattern, group = 1)
        }
        CardType.POSTCARD -> {
            addFirst("location", venuePattern, group = 1)
            addFirst("date", dateTimePattern)
        }
        CardType.COLLECTIBLE -> {
            addFirst("edition", editionPattern)
            addFirst("rarity", rarityPattern)
            addFirst("date", dateTimePattern)
        }
        CardType.BUSINESS -> {
            addFirst("code", cardNoPattern, group = 1)
        }
        CardType.OTHER -> {
            addFirst("date", dateTimePattern)
            addFirst("location", venuePattern, group = 1)
            addFirst("code", cardNoPattern, group = 1)
        }
    }

    return cleanCardFields(found)
}
