package app.postsnap

import android.telephony.PhoneNumberUtils
import java.text.Normalizer
import java.util.Locale

enum class ContactType(val title: String) {
    PHONE("Phone"), EMAIL("Email"), WEBSITE("Website"), ADDRESS("Address"), WECHAT("WeChat"), OTHER("Other")
}

data class ContactMethod(val type: ContactType, val value: String, val label: String = "") {
    val platform: String get() = label.trim().ifBlank { type.title }
    val isFax: Boolean get() = type == ContactType.OTHER && label.trim().equals("Fax", ignoreCase = true)
    val key get() = type.name + "|" + platform.lowercase(Locale.ROOT) + "|" + contactKey(value)
}

data class ContactDraft(val name: String = "", val fields: List<String> = emptyList()) {
    val text get() = fields.joinToString("\n")
    val available get() = name.isNotEmpty() || fields.isNotEmpty()
}

private val email = Regex("""(?i)[a-z0-9_%+.-]+@[a-z0-9-]+(?:\.[a-z0-9-]+)*\.[a-z]{2,24}\b""")
private val web = Regex("""(?i)(?:https?://|www\.)[a-z0-9-]+(?:\.[a-z0-9-]+)+(?:/[a-z0-9_./?&=%#~@+-]*)?""")
private val domain = Regex("""(?i)(?:[a-z0-9-]+\.)+([a-z]{2,24})(/[^\s]*)?""")
private val domainRejectPrefix = setOf("mr", "mrs", "ms", "dr", "prof", "st", "mt", "no", "fig", "vol", "vs", "ext", "tel", "mob", "fax", "add", "addr", "dept", "rm", "fl", "ste", "bldg")
private val commonTlds = setOf(
    "com", "org", "net", "edu", "gov", "info", "biz", "app", "dev", "io", "co", "me", "ai", "tv", "cc",
    "cn", "hk", "tw", "jp", "kr", "sg", "uk", "de", "fr", "it", "es", "nl", "ch", "se", "au", "ca", "us", "in",
    "art", "design", "studio", "shop", "store", "site", "page", "xyz", "pro", "club", "museum", "gallery",
    "press", "media", "work", "life", "world", "online", "tech", "cloud", "space", "live", "today", "travel",
    "photo", "blog", "news", "pub", "link", "ink", "top", "vip", "ltd", "inc"
)
private val leadingDecorations = Regex("""^[\s•·▪▫▸►▶◆◇★☆●○■□✦✧➤➔→📞☎📱📧✉📩🌐🔗📍📌🏠🏢💬👤|]+""")
private val trailingUrlPunct = Regex("""[.,;:!?)\]}>。，；：）】]+$""")

private val labeledFieldColon = Regex(
    """(?i)^(wechat(?:\s*id)?|weixin|wx|vx|v信|微信号|微信號|微信id|微信|微訊|address|addr\.?|add\.?|location|office|venue|地址|办公地址|辦公地址|公司地址|联系地址|聯繫地址|通讯地址|通訊地址|邮寄地址|郵寄地址|住所|所在地|주소|web(?:site)?|url|site|homepage|w|网站|網站|网址|網址|官方网址|官方網站|官网|官網|主页|主頁)\s*[:：]\s*(.+)$"""
)
private val labeledFieldDot = Regex(
    """(?i)^(a|w|wx|vx|addr|add|web)\.\s+(.+)$"""
)
private val labeledFieldSpace = Regex(
    """(?i)^(wechat(?:\s*id)?|weixin|wx|vx|v信|微信号|微信號|微信id|微信|微訊|address|addr\.?|add\.?|地址|办公地址|辦公地址|公司地址|联系地址|聯繫地址|通讯地址|通訊地址|邮寄地址|郵寄地址|住所|所在地|주소|website|网址|網址|官方网址|官方網站|网站|網站|官网|官網)\s+(.+)$"""
)
private val labeledSocialColon = Regex(
    """(?i)^(instagram|ig|ins|twitter|x|youtube|yt|telegram|tg|whatsapp|wa|line|linkedin|领英|領英|github|threads|xiaohongshu|xhs|red|rednote|小红书号|小紅書號|小红书|小紅書|bilibili|b站uid|b站|哔哩哔哩|嗶哩嗶哩|douyin|抖音号|抖音號|抖音|tiktok|weibo|新浪微博|微博|facebook\s*messenger|fb\s*messenger|messenger|facebook|fb|脸书|臉書|bluesky|bsky|discord|pinterest|reddit|snapchat|snap|kakaotalk|kakao|카카오톡|카카오|signal|behance|dribbble|pixiv|qq)\s*[:：]\s*(.+)$"""
)
private val labeledSocialSpace = Regex(
    """(?i)^(instagram|ig\.?|ins\.?|twitter|youtube|yt|telegram|tg|whatsapp|wa|linkedin|领英|領英|github|threads|xiaohongshu|xhs|rednote|小红书号|小紅書號|小红书|小紅書|bilibili|b站uid|b站|哔哩哔哩|嗶哩嗶哩|douyin|抖音号|抖音號|抖音|tiktok|weibo|新浪微博|微博|facebook|fb\.?|脸书|臉書|bluesky|bsky|discord|pinterest|reddit|snapchat|kakaotalk|카카오톡|behance|dribbble|pixiv|qq)\s+(.+)$"""
)
private val labeledPhonePrefix = Regex(
    """(?i)^(?:(?:direct|main|office|hot)\s*line|direct\s+tel\.?|telephone|tel\.?|direct|dir\.?|office|phone|mob(?:ile)?|cell|mp|电话|電話|手机|手機|手提|手提电话|手提電話|座机|座機|总机|總機|移动电话|移動電話|行动电话|行動電話|联系电话|聯繫電話|直线|直線|直线电话|直線電話|直拨|直撥|热线|熱線|联系|聯絡|携帯)(?:\s*[:：]\s*|\s*(?=[+(（])|\s+(?=\d))(.+)$|^(?:[tmpdo]\.?)(?:\s*[:：]\s*|\s*(?=[+(（]\d)|\s+(?=\d))(.+)$""",
    RegexOption.IGNORE_CASE
)
private val labeledFaxPrefix = Regex(
    """(?i)^(?:(?:传真|傳真|傅真|图文传真|圖文傳真|公司传真|公司傳真)(?:\s*(?:fax\.?|f\.?))?|(?:fax\.?|facsimile|telefax)(?:\s*(?:传真|傳真|傅真))?|f\.?|ファックス|ファクス|팩스)(?:\s*[:：]\s*|\s*(?=[+(（])|\s+(?=\d))(.+)$"""
)
private val trailingFaxTag = Regex(
    """(?i)^(.+?)\s*(?:[\(（]\s*(?:f\.?|fax|传真|傳真|傅真|ファックス|팩스)\s*[\)）]|\b(?:fax)\b|传真|傳真|傅真)\s*$"""
)
private val dualTelFaxPrefix = Regex(
    """(?i)^(?:t\.?|tel\.?|电话|電話)\s*[/／&]\s*(?:f\.?|fax\.?|传真|傳真|傅真)(?:\s*[:：]\s*|\s+)(.+)$"""
)
private val labeledEmailPrefix = Regex(
    """(?i)^(?:e\.?|email|e-mail|mail|邮箱|郵箱|企业邮箱|企業郵箱|工作邮箱|工作郵箱|电邮|電郵)(?:\s*[:：]\s*|\s+)(.+)$"""
)
private val unicodeDashes = Regex("""[‐‑–—−]""")

private val phone = Regex("""(?<!\d)(?:\+?\(?|\(\+)\d(?:[ \u00a0().-]*\d){6,14}(?![ ().-]*\d)""")
private val date = Regex("""(?:\d{4}[-./ ]\d{1,2}[-./ ]\d{1,2}(?:\s+\d{1,2}:\d{2}(?::\d{2})?)?|\d{1,2}[-./ ]\d{1,2}[-./ ]\d{4})""")
private val isbnDigits = Regex("""^97[89]\d{10}$""")
private val dimensionOrPrice = Regex("""(?i)(?:[¥$€£]\s*\d|\b(?:rmb|cny|usd|eur|gbp|hkd|jpy)\s*\d|\d+\s*[×xX]\s*\d+)""")
private val jpPostcode = Regex("""〒\s*\d{3}-?\d{4}""")

private val recipientLine = Regex("""(?i)^(?:to|recipient|attn\.?|收件人|收信人|宛名|받는\s*사람)\s*[:：\s]""")
private val labeledNameColon = Regex(
    """(?i)^(?:name|from|sender|contact|artist|author|by|姓名|寄件人|寄信人|联系人|聯絡人|差出人|作者|氏名|お名前|이름|성명|담당자)\s*[:：]\s*(.{2,56})$"""
)
private val labeledNameSpace = Regex(
    """(?i)^(?:name|sender|姓名|寄件人|寄信人|联系人|聯絡人|差出人|氏名|お名前|이름|성명)\s+(.{2,48})$"""
)
private val labeledRole = Regex(
    """(?i)^(?:(?:role|position|job(?:\s*title)?|title)\s*[:：]\s*|(?:职位|職位|职务|職務|职称|職稱|岗位|崗位|头衔|頭銜|役職|직책|직함)(?:\s*[:：]\s*|\s+))(.{2,56})$"""
)
private val labeledDepartment = Regex(
    """(?i)^(?:(?:dept\.?|department|division|team)\s*[:：]\s*|(?:部门|部門|所在部门|所在部門|事业部|事業部|科室|部署|부서)(?:\s*[:：]\s*|\s+))(.{2,56})$"""
)
private val labeledCompany = Regex(
    """(?i)^(?:company|org(?:anization)?|firm|studio|shop|gallery|museum|brand|agency|公司|公司名称|公司名稱|机构|機構|单位|單位|工作室|企业|企業|品牌|社名|会社名|회사)\s*[:：]\s*(.{2,64})$"""
)

private val roleTitleKeyword = Regex(
    """(?i)(?:\b(?:ceo|cto|cfo|coo|cmo|cpo|cio|cso|chro|evp|svp|avp|vp|gm|md|chair(?:man|person)?|vice\s+president|president|founder|co-founder|general\s+manager|managing\s+director|creative\s+director|art\s+director|director|manager|engineer|developer|programmer|designer|architect|scientist|researcher|analyst|specialist|coordinator|consultant|advisor|counsel|attorney|lawyer|partner|professor|lecturer|fellow|dean|curator|illustrator|photographer|printmaker|artist|painter|sculptor|ceramicist|calligrapher|writer|author|editor|journalist|producer|filmmaker|musician|strategist|planner|representative|associate|executive|principal|officer|supervisor|owner|proprietor|chef|barista|lead|head\s+of|council\s+member)\b|董事长|董事長|董事|执行官|執行官|总经理|總經理|副总经理|副總經理|副总裁|副總裁|总裁|總裁|联合创始人|聯合創始人|创始人|創始人|主理人|负责人|負責人|合伙人|合夥人|首席|总监|總監|经理|經理|副经理|副經理|主管|主任|架构师|架構師|工程师|工程師|设计师|設計師|产品经理|產品經理|顾问|顧問|专家|專家|研究员|研究員|教授|副教授|讲师|講師|院长|院長|副院长|副院長|部长|部長|科长|科長|处长|處長|理事|議會成員|议会成员|專員|专员|主席|副主席|秘书长|秘書長|律师|律師|会计师|會計師|医师|醫師|医生|醫生|策展人|插画师|插畫師|摄影师|攝影師|艺术家|藝術家|画家|畫家|作家|主编|主編|编辑|編輯|制片人|製片人|导演|導演|店长|店長|馆长|館長|社长|社長|代表董事|代表取締役|専務|常務|取締役|課長|係長|대표이사|팀장|실장|디자이너|엔지니어)"""
)

private val cjkDepartmentPattern = Regex(
    """^(?:[\u3400-\u9fffA-Za-z0-9&·]{1,14}(?:事业部|事業部|研发部|研發部|技术部|技術部|工程部|产品部|產品部|设计部|設計部|市场部|市場部|营销部|營銷部|品牌部|运营部|運營部|销售部|銷售部|商务部|商務部|公关部|公關部|编辑部|編輯部|策展部|人事部|人力资源部|人力資源部|行政部|财务部|財務部|法务部|法務部|采购部|採購部|客服部|数据部|數據部|战略部|戰略部|投资部|投資部|教研部|出版部|视觉部|視覺部|创意部|創意部|发展处|發展處|研发中心|研發中心|设计中心|設計中心|产品中心|產品中心|技术中心|技術中心|品牌中心|营销中心|營銷中心|运营中心|運營中心|数据中心|创新实验室|創新實驗室|研究室|辦公室|办公室|辦事處|办事处|事務處|事务处|事業本部|企画部|営業部|開発部|デザイン部)|[\u3400-\u9fff]{2,7}(?:部|處|处|組|组))$"""
)
private val cjkDepartmentReject = Regex("""(?:俱乐部|俱樂部|总部|總部|干部|幹部|全部|内部|外部|局部|顶部|底部|头部|北部|南部|东部|西部|中部|分部|小组|小組|重组|重組|好处|好處|住处|住處|去处|去處|到处|到處|某处|某處)$""")
private val enDepartmentPattern = Regex(
    """(?i)^(?:[A-Za-z&/\s-]{2,32}\s+(?:Department|Dept\.?|Division|Team|Office|Unit|Section|Branch|Services)|(?:R&D|Research\s*&\s*Development|Human\s+Resources|Public\s+Relations|Business\s+Development|Industry\s+Development|Customer\s+Success|Product\s+Design|Brand\s+Design|Visual\s+Design|User\s+Experience|Operations|Engineering|Marketing|Editorial|Communications|Strategy\s+and\s+Transactions|Management\s+Support|Mainland\s+Business|Mainland\s+Liaison\s+Services)(?:\s+(?:Department|Dept\.?|Division|Team|Group|Office))?)$"""
)

private val cjkCompanyPattern = Regex(
    """(?:有限责任公司|有限責任公司|股份有限公司|有限公司|集团有限公司|集團有限公司|集团|集團|工作室|事务所|事務所|研究院|设计院|設計院|出版社|博物馆|博物館|美术馆|美術館|展览馆|展覽館|画廊|畫廊|书店|書店|咖啡馆|咖啡館|学院|學院|大学|大學|银行|銀行|医院|醫院|协会|協會|议会|議會|委员会|委員會|管理局|基金会|基金會|学会|學會|营造厂|營造廠|实现室|實現室|实验室|實驗室|文化传媒|文化傳媒|传媒|傳媒|株式会社|有限会社|合同会社|社団法人|財団法人)$|^(?:株式会社|有限会社|合同会社)[\u3400-\u9fff\u3040-\u30ffA-Za-z0-9\s・]{2,32}$"""
)
private val enCompanyPattern = Regex(
    """(?i)\b(?:Inc\.?|Ltd\.?|Limited|LLC|LLP|Corp\.?|Corporation|Co\.?,?\s*Ltd\.?|Company|GmbH|Pte\.?\s*Ltd\.?|Pty\.?\s*Ltd\.?|Sdn\.?\s*Bhd\.?|Studios?|Gallery|Museum|Press|Publishing|Publishers|Editions|Agency|Labs?|Laboratory|Workshop|Works|Collective|Foundation|Institute|University|College|Academy|Association|Society|Council|Authority|Bureau|Group|Partners|Holdings|Ventures|Capital|Technologies|Technology|Systems|Solutions|Consulting|Consultants|Architects|Construction|Engineering|Recruitment|Bookshop|Bookstore|Roasters|Bakery|Hotel|Records|Films|Pictures|Media)\b"""
)
private val bareGenericCompanyPhrase = Regex(
    """(?i)^(?:inc\.?|ltd\.?|limited|llc|llp|corp\.?|corporation|co\.?,?\s*ltd\.?|group\s+co\.?,?\s*ltd\.?|company|pte\.?\s*ltd\.?|pty\.?\s*ltd\.?|sdn\.?\s*bhd\.?|group|holdings|partners|solutions|systems|technologies|technology|consulting|consultants|architects|construction|engineering|recruitment|hotel|media|studio|studios|company\s+limited|limited\s+company|有限公司|集團|集团|公司)$"""
)
private val orgContinuationStart = Regex(
    """(?i)^(?:\(|&|and\s+|of\s+|the\s+|group\s+co|co\.?,?\s*ltd|ltd\.?$|limited$|corporation|technology\s+development|industry\s+council|recruitment\b|consulting\b)"""
)

private val cjkAddressRegion = Regex(
    """(?:省|市|区|區|县|縣|镇|鎮|香港|澳门|澳門|台北|臺北|新北|台中|臺中|高雄|北京|上海|深圳|广州|廣州|杭州|南京|苏州|蘇州|成都|武汉|武漢|西安|重庆|重慶|天津|厦门|廈門|青岛|青島|大连|大連|宁波|寧波|中環|中环|九龍|九龙|銅鑼灣|尖沙咀|信義|大安)"""
)
private val cjkAddressStreetOrUnit = Regex(
    """(?:路|街|道|巷|弄|胡同|里弄|大道|大街|大厦|大廈|大楼|大樓|广场|廣場|号楼|號樓|园区|園區|科技园|科技園|软件园|軟件園|产业园|產業園|工业园|工業園|国际中心|國際中心|商业中心|商業中心|SOHO|[A-Za-z0-9]+座|\d+(?:号|號|楼|樓|层|層|室|栋|棟|座|单元|單元|F|f))"""
)
private val cjkAddressStrongStreet = Regex("""(?:大道|大街|南路|北路|东路|東路|西路|中路|支路|路|街|巷|弄|胡同).{0,16}(?:\d+|号|號|段|室|楼|樓|层|層|大厦|大廈)""")
private val jpAddressPrefecture = Regex("""(?:東京都|北海道|(?:大阪|京都)府|[\u4e00-\u9fff]{2,3}県).*(?:市|区|郡|町|村)""")
private val enStreetAddress = Regex(
    """(?i)(?:\b\d{1,5}[A-Za-z]?(?:-\d{1,4})?\s+[A-Za-z0-9.'\-\s]{2,34}\b(?:Street|St\.?|Road|Rd\.?|Avenue|Ave\.?|Boulevard|Blvd\.?|Drive|Dr\.?|Lane|Ln\.?|Way|Court|Ct\.?|Place|Pl\.?|Square|Sq\.?|Parkway|Pkwy\.?|Terrace|Circle|Cir\.?|Highway|Hwy\.?|Quay|Crescent|Walk|Central)\b|\b(?:Suite|Ste\.?|Room|Rm\.?|Floor|Fl\.?|Unit|Bldg\.?|Building|No\.)\s*[A-Za-z0-9-]+\b.{2,42}\b(?:Street|St\.?|Road|Rd\.?|Avenue|Ave\.?|Drive|Dr\.?|Plaza|Tower|Center|Centre|Building|Bldg\.?|Park|Square|Central|District|Tokyo|Kyoto|Osaka|London|Paris|York|Francisco|Kong|Singapore|Shanghai|Beijing|Shenzhen|Taipei)\b)"""
)
private val addressContinuationEn = Regex(
    """(?i)^(?:[A-Za-z][A-Za-z.\s-]{1,28},?\s+(?:[A-Z]{2}\s+\d{5}(?:-\d{4})?|\d{3,6}(?:-\d{3,4})?(?:,?\s+[A-Za-z\s]+)?|[A-Z]{1,2}\d[A-Z\d]?\s*\d[A-Z]{2})|(?:Suite|Ste\.?|Room|Rm\.?|Floor|Fl\.?|Unit|Bldg\.?|Building)\s*[A-Za-z0-9#-]+(?:\s*,.*)?|\d{1,2}/?[Ff](?:loor)?(?:\s*,.*)?|Hong\s+Kong|Singapore(?:\s+\d{6})?|Tokyo(?:\s*,?\s*Japan)?|Kyoto(?:\s*,?\s*Japan)?|Osaka(?:\s*,?\s*Japan)?|Taipei(?:\s*,?\s*Taiwan)?|Japan|China|Taiwan|USA|United\s+States|United\s+Kingdom|UK)$"""
)
private val addressContinuationCjk = Regex(
    """^(?:[\u3400-\u9fffA-Za-z0-9-]{0,18}(?:座|栋|棟|幢|号楼|號樓|单元|單元|楼|樓|层|層|室|\d+[Ff])[\u3400-\u9fffA-Za-z0-9-]{0,16}|(?:東京都|北海道|(?:大阪|京都)府|[\u4e00-\u9fff]{2,3}県|[\u3400-\u9fff]{2,6}(?:省|市|区|區)).{2,40})$"""
)

private val bilingualNameCjkFirst = Regex("""^([\u3400-\u9fff]{2,4})\s*([A-Z][A-Za-z'.,-]+(?:\s+[A-Za-z'.,-]+){0,4})$""")
private val bilingualNameLatinFirst = Regex("""^([A-Z][A-Za-z'.,-]+(?:\s+[A-Za-z'.,-]+){0,4})\s*([\u3400-\u9fff]{2,4})$""")
private val latinPersonalName = Regex("""^[A-Z][a-zA-Z'-]{1,20}(?:,\s*[A-Z][a-zA-Z'-]{1,20}|(?:\s+[A-Z]\.?){0,2}(?:\s+[A-Z][a-zA-Z'-]{1,20}){1,3})$""")
private val cjkPersonalName = Regex("""^[\u3400-\u9fff]{2,4}$""")
private val spacedCjkPersonalName = Regex("""^([\u3400-\u9fff])\s+([\u3400-\u9fff])(?:\s+([\u3400-\u9fff]))?$""")
private val koreanPersonalName = Regex("""^[\uac00-\ud7af]{2,4}$""")
private val jpSpacedPersonalName = Regex("""^[\u4e00-\u9fff]{1,3}\s+[\u4e00-\u9fff\u3040-\u309f]{1,3}$""")
private val cjkPersonWithAffixes = Regex(
    """^([\u3400-\u9fff]{2,4})\s*(?:博士|教授|工程師|工程师|建築師|建筑师|會計師|会计师|律師|律师|醫師|医师|醫生|医生|太平紳士|銀紫荊星章|金紫荊星章|銅紫荊星章|先生|女士|小姐)(?:[\s·,，]*(?:博士|教授|工程師|工程师|建築師|建筑师|會計師|会计师|律師|律师|醫師|医师|醫生|医生|太平紳士|銀紫荊星章|金紫荊星章|銅紫荊星章|JP|SBS|GBS|BBS|MH))*$"""
)
private val latinLeadingHonorific = Regex("""^(?:(?:Ir|Sr|Dr|Prof|Engr|Mr|Ms|Mrs)\.?\s+)+(.+)$""")
private val latinTrailingHonorific = Regex("""^(.+?)(?:,\s*|\s+)(?:JP|SBS|GBS|BBS|MH|PhD|MBA|DBA|MD|PE)(?:[,\s]+(?:JP|SBS|GBS|BBS|MH|PhD|MBA|DBA|MD|PE))*$""")
private val standaloneFaxLabel = Regex(
    """(?i)^(?:(?:传真|傳真|傅真|图文传真|圖文傳真|公司传真|公司傳真)(?:\s*(?:fax\.?|f\.?))?|(?:fax\.?|facsimile|telefax)(?:\s*(?:传真|傳真|傅真))?|f\.?|ファックス|ファクス|팩스)\s*[:：]?$"""
)
private val standalonePhoneLabel = Regex(
    """(?i)^(?:(?:电话|電話|手机|手機|手提|手提电话|手提電話|座机|座機|总机|總機|直线|直線|直线电话|直線電話|移动电话|移動電話|联系电话|聯繫電話|携帯)(?:\s*(?:tel\.?|phone|mob(?:ile)?|cell|direct(?:\s*(?:tel\.?|line))?|dir\.?|main|office|t\.?|m\.?|d\.?))?|(?:tel\.?|telephone|direct(?:\s*(?:tel\.?|line))?|dir\.?|main(?:\s*line)?|office(?:\s*line)?|phone|mob(?:ile)?|cell|t\.?|m\.?|d\.?)(?:\s*(?:电话|電話|手机|手機|手提|手提电话|手提電話|直线|直線))?)\s*[:：]?$"""
)
private val standaloneEmailLabel = Regex(
    """(?i)^(?:(?:email|e-mail|mail|e\.?)(?:\s*(?:邮箱|郵箱|电邮|電郵))?|(?:邮箱|郵箱|电邮|電郵|企业邮箱|企業郵箱)(?:\s*(?:email|e-mail|mail|e\.?))?)\s*[:：]?$"""
)
private val standaloneWebLabel = Regex(
    """(?i)^(?:(?:web(?:site)?|url|homepage|w\.?)(?:\s*(?:网站|網站|网址|網址|官网|官網))?|(?:网站|網站|网址|網址|官网|官網)(?:\s*(?:web(?:site)?|url|w\.?))?)\s*[:：]?$"""
)
private val standaloneAddressLabel = Regex(
    """(?i)^(?:(?:address|addr\.?|add\.?|correspondence\s+address|office\s+address|working\s+location|postal\s+address|headquarters)(?:\s*(?:地址|通訊地址|通讯地址|工作地址|辦公地址|办公地址))?|(?:地址|通訊地址|通讯地址|工作地址|辦公地址|办公地址|公司地址|聯繫地址|联系地址)(?:\s*(?:address|addr\.?|add\.?))?)\s*[:：]?$"""
)

private fun standaloneContactLabelKind(raw: String): String? {
    val clean = cleanLine(raw)
    if (clean.isEmpty() || clean.length > 36) return null
    return when {
        standaloneFaxLabel.matches(clean) -> "FAX"
        standalonePhoneLabel.matches(clean) -> "PHONE"
        standaloneEmailLabel.matches(clean) -> "EMAIL"
        standaloneWebLabel.matches(clean) -> "WEBSITE"
        standaloneAddressLabel.matches(clean) -> "ADDRESS"
        else -> null
    }
}

private val genericEmailLocals = setOf(
    "info", "hello", "hi", "contact", "admin", "sales", "support", "mail", "office",
    "team", "studio", "press", "service", "services", "hr", "jobs", "careers", "billing",
    "help", "shop", "store", "order", "orders", "booking", "noreply", "webmaster", "enquiries", "inquiry"
)
private val nonNameWordsLatin = setOf(
    "postcard", "post", "card", "studio", "studios", "company", "group", "press", "gallery",
    "museum", "design", "creative", "art", "arts", "summer", "winter", "spring", "autumn",
    "festival", "exhibition", "market", "hotel", "cafe", "coffee", "street", "road", "avenue",
    "building", "floor", "suite", "office", "welcome", "hello", "thanks", "thank", "dear",
    "best", "wishes", "regards", "sincerely", "from", "to", "address", "phone", "email",
    "website", "wechat", "instagram", "twitter", "contact", "about", "info", "free",
    "admission", "open", "daily", "hours", "tokyo", "kyoto", "osaka", "beijing", "shanghai",
    "hong", "kong", "london", "paris", "new", "york", "japan", "china", "korea", "taiwan",
    "edition", "editions", "limited", "print", "prints", "shop", "store", "book", "books",
    "project", "projects", "center", "centre", "tower", "plaza", "park", "house", "club",
    "inc", "ltd", "llc", "corp", "co", "dept", "department", "division", "team"
)
private val nonNamePhrasesCjk = setOf(
    "名片", "明信片", "个人名片", "联系方式", "联系我们", "聯絡我們", "扫码关注", "掃碼關注",
    "官方网站", "官方網站", "欢迎光临", "歡迎光臨", "谢谢", "謝謝", "敬上", "此致",
    "地址", "电话", "電話", "手机", "手機", "邮箱", "郵箱", "微信", "传真", "傳真",
    "邮编", "郵編", "备注", "備註", "简介", "簡介", "介绍", "介紹", "关于我们", "關於我們",
    "首页", "首頁", "目录", "目錄", "会员", "會員", "客服", "热线", "熱線", "总部", "總部",
    "中国", "中國", "北京", "上海", "深圳", "广州", "廣州", "香港", "澳门", "澳門", "台湾", "臺灣",
    "日本", "东京", "東京", "京都", "大阪", "首尔", "首爾", "纽约", "紐約", "伦敦", "倫敦", "巴黎",
    "工作室", "有限公司", "有限责任公司", "股份有限公司", "研究院", "博物馆", "美术馆", "出版社"
)

private val fixAt = Regex("""\s*(?:@|©|\(a\)|\(at\))\s*""", RegexOption.IGNORE_CASE)
private val fixDot = Regex("""\s*\.\s*(?=[A-Za-z])""")
private val fixEmailComma = Regex("""(@[A-Za-z0-9-]+),([A-Za-z0-9]{2,12}\b)""")
private val fixTldZero = Regex("""(?i)(@[A-Za-z0-9.-]+)\.(c0m|0rg|c0)\b""")
private val fixScheme = Regex("""(?i)(https?)\s*[:;]\s*/\s*/\s*""")
private val fixWwwComma = Regex("""(?i)\bwww\s*,\s*""")
private val ignoredNumberPrefix = Regex(
    """(?i)^\s*(?:f|fax|传真|傳真|傅真|isbn|issn|icp|tax\s*id|税号|稅號|统一社会信用代码|invoice|order|tracking|zip|postal|postcode|邮编|郵編|邮政编码|郵政編碼|日期|编号|編號|no\.|id|sn|ref|code|尺寸|size|qq)\s*(?:[:：.]|\s+(?=\d))"""
)
private val segmentSplit = Regex("""(?:\s*[/|·•、;；,，]\s*|\s{2,})""")
private val compoundSplit = Regex("""(?:\s+/\s+|\s*[|·•;；—]\s*|\s{2,})""")
private val inlineNextContactLabel = Regex(
    """(?i)(?:\s+|(?<=[\d)）]))(?=(?:(?:传真|傳真|傅真)(?:\s*(?:fax\.?|f\.?))?|fax\.?(?:\s*(?:传真|傳真|傅真))?)(?:\s*[:：]|\s*[+(（\d])|(?:电话|電話|手机|手機|手提|座机|座機|总机|總機|直线|直線|直拨|直撥|行动电话|行動電話)(?:\s*[:：]|\s*[+(（\d]))|\s+(?=(?:[tmdfo]\.?\s*[:：]|[tmdfo]\.\s|[tmdf]\s*(?=[+(（]?\d[\d\s().-]{5,})|(?:(?:direct|main|office|hot)\s*line|direct\s+tel\.?|tel\.?|direct|dir\.?|phone|mob(?:ile)?|cell|facsimile|telefax|图文传真|圖文傳真|ファックス|ファクス|팩스)(?:\s*[:：]|\s*[+(（\d])|(?:e\.|w\.|a\.|e-?mail|web(?:site)?|url|wechat(?:\s*id)?|weixin|wx|vx|whatsapp|wa|instagram|ig|ins|facebook(?:\s*messenger)?|fb(?:\s*messenger)?|messenger|telegram|tg|youtube|yt|tiktok|(?<!direct\s)(?<!main\s)(?<!office\s)(?<!hot\s)line|linkedin|github|threads|xiaohongshu|xhs|rednote|bilibili|b站|douyin|weibo|bluesky|bsky|discord|pinterest|reddit|snapchat|kakaotalk|카카오톡|signal|behance|dribbble|pixiv|qq|邮箱|郵箱|电邮|電郵|网址|網址|微信|微信号|微信號|小红书号|小红书|小紅書|抖音号|抖音|脸书|臉書|微博|新浪微博|地址)\s*(?:[:：]|\s)))"""
)
private val proseSentenceHints = Regex(
    """(?i)(?:\b(?:visit|welcome|please|thank(?:s|\s+you)?|dear|enjoy|written\s+by|meet\s+our|open\s+daily|free\s+admission|every\s+(?:day|week|weekend|month)|today|tomorrow|we\s+are|you\s+can|follow\s+us|scan\s+to)\b|欢迎光临|歡迎光臨|欢迎参观|歡迎參觀|感谢|感謝|谢谢|謝謝|祝您|请扫码|請掃碼|扫码关注|掃碼關注|长按识别|長按識別|关注我们|關注我們|开放时间|開放時間|免费参观|免費參觀|活动时间|活動時間|敬上|此致)"""
)
private val legalSuffixEnd = Regex("""(?i)\b(?:inc|ltd|llc|llp|corp|co|st|rd|ave|dr|blvd|ste|rm|fl|no)\.$""")
private val phoneConfusableInDigits = Regex("""(?<=[\d\s().+-])[OoIl|](?=[\d\s().+-]*\d)|(?<=\d)[OoIl|](?=[\d\s().+-])""")

private fun cleanLine(raw: String): String =
    Normalizer.normalize(raw, Normalizer.Form.NFKC)
        .replace('\u00a0', ' ')
        .replace(leadingDecorations, "")
        .trim()

private fun normalizePhoneDashes(text: String): String = text.replace(unicodeDashes, "-")

// Repair common OCR digit confusables (O->0, l/I/|->1) strictly inside phone-like digit clusters.
internal fun repairPhoneOcr(raw: String): String {
    val dashed = normalizePhoneDashes(raw)
    val digits = dashed.count(Char::isDigit)
    val letters = dashed.count(Char::isLetter)
    if (digits < 5 || letters > 3) return dashed
    return phoneConfusableInDigits.replace(dashed) { m ->
        when (m.value[0]) {
            'O', 'o' -> "0"
            'I', 'l', '|' -> "1"
            else -> m.value
        }
    }
}

private fun isPlausiblePhoneNumber(raw: String): Boolean {
    val clean = normalizePhoneDashes(raw).trim()
    if (date.containsMatchIn(clean) || jpPostcode.containsMatchIn(clean)) return false
    if (dimensionOrPrice.containsMatchIn(clean)) return false
    val digits = clean.filter(Char::isDigit)
    if (digits.length !in 7..15) return false
    if (digits.toSet().size < 3) return false
    if (isbnDigits.matches(digits)) return false
    if (digits.length == 8 && (digits.startsWith("19") || digits.startsWith("20"))) {
        val month = digits.substring(4, 6).toIntOrNull() ?: 0
        val day = digits.substring(6, 8).toIntOrNull() ?: 0
        if (month in 1..12 && day in 1..31 && !clean.startsWith("+")) return false
    }
    return true
}

private fun looksLikeProseSentence(seg: String): Boolean {
    val t = seg.trim()
    if (t.isEmpty()) return false
    if (proseSentenceHints.containsMatchIn(t)) return true
    val last = t.last()
    if (last in "!！?？。；;") return true
    if (last == '.' && !legalSuffixEnd.containsMatchIn(t) && t.count { it == ' ' } >= 3) return true
    return false
}

private fun fixOcrTokens(line: String): String = line
    .replace(fixAt, "@")
    .replace(fixEmailComma, "$1.$2")
    .replace(fixTldZero) { m ->
        val tld = when (m.groupValues[2].lowercase(Locale.ROOT)) {
            "c0m" -> "com"
            "0rg" -> "org"
            "c0" -> "co"
            else -> m.groupValues[2]
        }
        "${m.groupValues[1]}.$tld"
    }
    .replace(fixDot, ".")
    .replace(fixScheme, "$1://")
    .replace(fixWwwComma, "www.")

internal fun isBareDomain(value: String): Boolean {
    val clean = value.trim().replace(trailingUrlPunct, "")
    val match = domain.matchEntire(clean) ?: return false
    val firstLabel = clean.substringBefore('.').lowercase(Locale.ROOT)
    if (firstLabel in domainRejectPrefix) return false
    val tld = match.groupValues[1].lowercase(Locale.ROOT)
    val hasPath = match.groupValues[2].isNotEmpty()
    return hasPath || tld in commonTlds
}

internal fun canonicalSocialPlatform(rawLabel: String): String = when (rawLabel.trim().lowercase(Locale.ROOT).trimEnd('.').replace(Regex("\\s+"), " ")) {
    "instagram", "ig", "ins" -> "Instagram"
    "facebook", "fb", "脸书", "臉書" -> "Facebook"
    "messenger", "fb messenger", "facebook messenger" -> "Messenger"
    "twitter", "x" -> "X"
    "youtube", "yt" -> "YouTube"
    "telegram", "tg" -> "Telegram"
    "whatsapp", "wa" -> "WhatsApp"
    "line" -> "LINE"
    "linkedin", "领英", "領英" -> "LinkedIn"
    "github" -> "GitHub"
    "threads" -> "Threads"
    "xiaohongshu", "xhs", "red", "rednote", "小红书", "小紅書", "小红书号", "小紅書號" -> "Xiaohongshu"
    "bilibili", "b站", "b站uid", "哔哩哔哩", "嗶哩嗶哩" -> "Bilibili"
    "douyin", "抖音", "抖音号", "抖音號" -> "Douyin"
    "tiktok" -> "TikTok"
    "weibo", "微博", "新浪微博" -> "Weibo"
    "discord" -> "Discord"
    "bluesky", "bsky" -> "Bluesky"
    "pinterest" -> "Pinterest"
    "reddit" -> "Reddit"
    "snapchat", "snap" -> "Snapchat"
    "kakaotalk", "kakao", "카카오톡", "카카오" -> "KakaoTalk"
    "signal" -> "Signal"
    "behance" -> "Behance"
    "dribbble" -> "Dribbble"
    "pixiv" -> "Pixiv"
    "qq" -> "QQ"
    else -> rawLabel.trim()
}

private fun classifyUrlOrWebsite(rawUrl: String): ContactMethod {
    val clean = rawUrl.trim().replace(trailingUrlPunct, "")
    val stripped = clean
        .removePrefix("https://").removePrefix("http://")
        .removePrefix("HTTPS://").removePrefix("HTTP://")
    var host = stripped.substringBefore('/').lowercase(Locale.ROOT)
    for (prefix in listOf("www.", "m.", "mobile.", "web.")) {
        if (host.startsWith(prefix) && host.removePrefix(prefix).contains('.')) {
            host = host.removePrefix(prefix)
        }
    }
    val rawPathWithQuery = stripped.substringAfter('/', "")
    if (host == "signal.me" && rawPathWithQuery.isNotEmpty()) {
        return ContactMethod(ContactType.OTHER, clean, label = "Signal")
    }
    val path = rawPathWithQuery.substringBefore('?').substringBefore('#').trim('/')
    if (path.isNotEmpty()) {
        val segs = path.split('/').filter(String::isNotEmpty)
        val first = segs.firstOrNull().orEmpty()
        val firstLower = first.lowercase(Locale.ROOT)
        when (host) {
            "instagram.com" -> if (firstLower !in setOf("p", "reel", "reels", "stories", "explore", "accounts")) {
                return ContactMethod(ContactType.OTHER, "@${first.trimStart('@')}", label = "Instagram")
            }
            "facebook.com", "fb.com", "fb.me" -> when {
                firstLower == "profile.php" && "id=" in rawPathWithQuery.lowercase(Locale.ROOT) ->
                    return ContactMethod(ContactType.OTHER, clean, label = "Facebook")
                segs.size >= 2 && firstLower in setOf("pages", "people", "pg", "p") ->
                    return ContactMethod(ContactType.OTHER, clean, label = "Facebook")
                segs.size == 1 && firstLower !in setOf(
                    "share", "sharer", "sharer.php", "watch", "reel", "reels", "events",
                    "groups", "marketplace", "login", "help", "policies", "privacy",
                    "photo", "photo.php", "story.php", "permalink.php", "profile.php",
                    "pg", "pages", "people", "p", "dialog", "plugins", "gaming", "hashtag"
                ) -> return ContactMethod(ContactType.OTHER, first.trimStart('@'), label = "Facebook")
            }
            "m.me" -> if (segs.size == 1) {
                return ContactMethod(ContactType.OTHER, first.trimStart('@'), label = "Messenger")
            }
            "x.com", "twitter.com" -> if (firstLower !in setOf("home", "search", "explore", "i", "intent", "hashtag", "share")) {
                return ContactMethod(ContactType.OTHER, "@${first.trimStart('@')}", label = "X")
            }
            "t.me", "telegram.me" -> if (firstLower !in setOf("s", "joinchat", "addstickers", "share")) {
                return ContactMethod(ContactType.OTHER, "@${first.trimStart('@')}", label = "Telegram")
            }
            "wa.me" -> {
                val digits = first.filter(Char::isDigit)
                if (digits.length >= 7) return ContactMethod(ContactType.OTHER, "+$digits", label = "WhatsApp")
            }
            "github.com" -> if (segs.size == 1 && firstLower !in setOf("features", "pricing", "enterprise", "about", "orgs", "topics", "explore")) {
                return ContactMethod(ContactType.OTHER, first, label = "GitHub")
            }
            "linkedin.com" -> when {
                segs.size >= 2 && firstLower == "in" ->
                    return ContactMethod(ContactType.OTHER, segs[1], label = "LinkedIn")
                segs.size >= 2 && firstLower == "company" ->
                    return ContactMethod(ContactType.OTHER, "company/${segs[1]}", label = "LinkedIn")
            }
            "youtube.com" -> when {
                first.startsWith("@") ->
                    return ContactMethod(ContactType.OTHER, first, label = "YouTube")
                segs.size >= 2 && firstLower in setOf("c", "channel", "user") ->
                    return ContactMethod(ContactType.OTHER, "${segs[0]}/${segs[1]}", label = "YouTube")
            }
            "tiktok.com" -> if (first.startsWith("@")) {
                return ContactMethod(ContactType.OTHER, first, label = "TikTok")
            } else if (firstLower !in setOf("explore", "discover", "tag", "music", "foryou", "following", "live", "login", "about")) {
                return ContactMethod(ContactType.OTHER, clean, label = "TikTok")
            }
            "vm.tiktok.com", "vt.tiktok.com" -> return ContactMethod(ContactType.OTHER, clean, label = "TikTok")
            "threads.net", "threads.com" -> if (first.startsWith("@")) {
                return ContactMethod(ContactType.OTHER, first, label = "Threads")
            }
            "bsky.app" -> if (segs.size >= 2 && firstLower == "profile") {
                return ContactMethod(ContactType.OTHER, segs[1], label = "Bluesky")
            }
            "line.me" -> if (segs.size >= 3 && firstLower == "ti" && segs[1].equals("p", ignoreCase = true) && segs[2].startsWith("~")) {
                return ContactMethod(ContactType.OTHER, segs[2].removePrefix("~"), label = "LINE")
            } else {
                return ContactMethod(ContactType.OTHER, clean, label = "LINE")
            }
            "lin.ee" -> return ContactMethod(ContactType.OTHER, clean, label = "LINE")
            "space.bilibili.com" -> if (first.all(Char::isDigit) && first.length >= 4) {
                return ContactMethod(ContactType.OTHER, first, label = "Bilibili")
            }
            "b23.tv" -> return ContactMethod(ContactType.OTHER, clean, label = "Bilibili")
            "xiaohongshu.com", "xhslink.com" -> return ContactMethod(ContactType.OTHER, clean, label = "Xiaohongshu")
            "douyin.com", "v.douyin.com" -> return ContactMethod(ContactType.OTHER, clean, label = "Douyin")
            "weibo.com", "weibo.cn" -> return ContactMethod(ContactType.OTHER, clean, label = "Weibo")
            "discord.gg" -> return ContactMethod(ContactType.OTHER, clean, label = "Discord")
            "discord.com", "discordapp.com" -> if (segs.size >= 2 && firstLower in setOf("invite", "users")) {
                return ContactMethod(ContactType.OTHER, clean, label = "Discord")
            }
            "pinterest.com" -> if (segs.size == 1 && firstLower !in setOf("pin", "search", "ideas", "today", "explore", "login", "settings", "about")) {
                return ContactMethod(ContactType.OTHER, first.trimStart('@'), label = "Pinterest")
            }
            "reddit.com" -> when {
                segs.size >= 2 && firstLower in setOf("u", "user") ->
                    return ContactMethod(ContactType.OTHER, "u/${segs[1]}", label = "Reddit")
                segs.size >= 2 && firstLower == "r" ->
                    return ContactMethod(ContactType.OTHER, "r/${segs[1]}", label = "Reddit")
            }
            "snapchat.com" -> if (segs.size >= 2 && firstLower == "add") {
                return ContactMethod(ContactType.OTHER, segs[1], label = "Snapchat")
            }
            "open.kakao.com", "pf.kakao.com" -> return ContactMethod(ContactType.OTHER, clean, label = "KakaoTalk")
            "signal.me" -> return ContactMethod(ContactType.OTHER, clean, label = "Signal")
            "behance.net" -> if (segs.size == 1 && firstLower !in setOf("gallery", "search", "for_you", "joblist", "hire", "about", "assets")) {
                return ContactMethod(ContactType.OTHER, first, label = "Behance")
            }
            "dribbble.com" -> if (segs.size == 1 && firstLower !in setOf("shots", "tags", "jobs", "designers", "hire", "about", "pro", "following")) {
                return ContactMethod(ContactType.OTHER, first, label = "Dribbble")
            }
            "pixiv.net" -> when {
                segs.size >= 2 && firstLower == "users" && segs[1].all(Char::isDigit) ->
                    return ContactMethod(ContactType.OTHER, segs[1], label = "Pixiv")
                segs.size >= 3 && firstLower == "en" && segs[1].equals("users", ignoreCase = true) && segs[2].all(Char::isDigit) ->
                    return ContactMethod(ContactType.OTHER, segs[2], label = "Pixiv")
            }
        }
    }
    return ContactMethod(ContactType.WEBSITE, clean)
}

private fun isValidSpaceSocialValue(platform: String, value: String): Boolean {
    val clean = value.trim()
    if (clean.isEmpty() || clean.length > 64) return false
    return when (platform) {
        "QQ" -> clean.all(Char::isDigit) && clean.length in 5..12
        "WhatsApp" -> {
            val digits = clean.filter(Char::isDigit)
            (digits.length in 7..15 && clean.count(Char::isLetter) == 0) ||
                clean.startsWith("http", ignoreCase = true) || clean.startsWith("wa.me", ignoreCase = true)
        }
        "WeChat" -> clean.length in 3..40 && clean.count { it == ' ' } <= 1 && !clean.contains('@')
        else -> clean.length in 2..48 && clean.count { it == ' ' } <= 1
    }
}

private fun looksLikeUnlabeledAddress(raw: String): Boolean {
    val line = cleanLine(raw)
    if (line.length < 5 || line.length > 100) return false
    if ('@' in line || web.containsMatchIn(line)) return false
    if (ignoredNumberPrefix.containsMatchIn(line)) return false
    if (labeledNameColon.matches(line) || labeledRole.matches(line) ||
        labeledDepartment.matches(line) || labeledCompany.matches(line) ||
        labeledSocialColon.matches(line) || labeledPhonePrefix.matches(line) ||
        labeledFaxPrefix.matches(line) || dualTelFaxPrefix.matches(line) ||
        labeledEmailPrefix.matches(line)
    ) return false
    if (phone.matches(line) || date.matches(line)) return false

    if (jpPostcode.containsMatchIn(line)) {
        val afterCode = jpPostcode.replace(line, "").trim()
        return afterCode.length >= 3
    }
    if (jpAddressPrefecture.containsMatchIn(line)) return true

    val hasCjk = line.any { it in '\u3400'..'\u9fff' }
    if (hasCjk) {
        if (cjkCompanyPattern.containsMatchIn(line)) return false
        if (cjkAddressStrongStreet.containsMatchIn(line)) return true
        if (cjkAddressRegion.containsMatchIn(line) && cjkAddressStreetOrUnit.containsMatchIn(line)) return true
        return false
    }
    return enStreetAddress.containsMatchIn(line)
}

private fun looksLikeAddressContinuation(raw: String): Boolean {
    val line = cleanLine(raw)
    if (line.length < 2 || line.length > 72) return false
    if ('@' in line || web.containsMatchIn(line)) return false
    if (phone.matches(line) || date.matches(line)) return false
    if (labeledFieldColon.matches(line) || labeledSocialColon.matches(line) ||
        labeledNameColon.matches(line) || labeledRole.matches(line) ||
        labeledDepartment.matches(line) || labeledCompany.matches(line) ||
        labeledPhonePrefix.matches(line) || labeledFaxPrefix.matches(line) ||
        dualTelFaxPrefix.matches(line) || labeledEmailPrefix.matches(line) ||
        ignoredNumberPrefix.containsMatchIn(line)
    ) return false
    if (cjkCompanyPattern.containsMatchIn(line)) return false
    return addressContinuationEn.matches(line) || addressContinuationCjk.matches(line)
}

private fun contactKey(value: String): String {
    val key = Normalizer.normalize(value.trim(), Normalizer.Form.NFKC)
    return if (key.count(Char::isDigit) >= 7 && key.none(Char::isLetter)) key.filter(Char::isDigit)
    else key.lowercase(Locale.ROOT).removeSuffix("/")
}

fun parseMethod(value: String): ContactMethod {
    val raw = value.trim()
    val normalized = cleanLine(raw)
    val fixed = fixOcrTokens(normalized)

    val labeledColon = labeledFieldColon.matchEntire(normalized) ?: labeledFieldDot.matchEntire(normalized)
    if (labeledColon != null) {
        val key = labeledColon.groupValues[1].lowercase(Locale.ROOT).trimEnd('.').replace(Regex("\\s+"), "")
        val body = labeledColon.groupValues[2].trim()
        return when (key) {
            "wechat", "wechatid", "weixin", "wx", "vx", "v信", "微信", "微信号", "微信號", "微信id", "微訊" -> ContactMethod(ContactType.WECHAT, body)
            "address", "addr", "add", "a", "location", "office", "venue",
            "地址", "办公地址", "辦公地址", "公司地址", "联系地址", "聯繫地址", "通讯地址", "通訊地址", "邮寄地址", "郵寄地址", "住所", "所在地", "주소" ->
                ContactMethod(ContactType.ADDRESS, body)
            else -> classifyUrlOrWebsite(fixOcrTokens(body))
        }
    }

    val phonePrefFirst = labeledPhonePrefix.matchEntire(normalized)
    if (phonePrefFirst != null) {
        val rawBody = (phonePrefFirst.groupValues[1].ifEmpty { phonePrefFirst.groupValues[2] }).trim()
        val body = repairPhoneOcr(rawBody)
        if (phone.matches(body) && isPlausiblePhoneNumber(body)) return ContactMethod(ContactType.PHONE, body)
    }

    val socialColon = labeledSocialColon.matchEntire(normalized)
    if (socialColon != null) {
        val platform = canonicalSocialPlatform(socialColon.groupValues[1])
        val body = socialColon.groupValues[2].trim()
        // Universal type constraint: a purely numeric phone string labeled "Line:" is a telephone line, not LINE messenger.
        if (platform == "LINE" && body.none(Char::isLetter)) {
            val repaired = repairPhoneOcr(body)
            if (phone.matches(repaired) && isPlausiblePhoneNumber(repaired)) {
                return ContactMethod(ContactType.PHONE, repaired)
            }
        }
        return ContactMethod(ContactType.OTHER, body, label = platform)
    }

    val labeledSpace = labeledFieldSpace.matchEntire(normalized)
    if (labeledSpace != null) {
        val key = labeledSpace.groupValues[1].lowercase(Locale.ROOT).trimEnd('.').replace(Regex("\\s+"), "")
        val body = labeledSpace.groupValues[2].trim()
        when (key) {
            "wechat", "wechatid", "weixin", "wx", "vx", "v信", "微信", "微信号", "微信號", "微信id", "微訊" ->
                if (isValidSpaceSocialValue("WeChat", body)) return ContactMethod(ContactType.WECHAT, body)
            "address", "addr", "add",
            "地址", "办公地址", "辦公地址", "公司地址", "联系地址", "聯繫地址", "通讯地址", "通訊地址", "邮寄地址", "郵寄地址", "住所", "所在地", "주소" ->
                if (body.length >= 2) return ContactMethod(ContactType.ADDRESS, body)
            else -> {
                val fixedBody = fixOcrTokens(body)
                if (web.matches(fixedBody) || isBareDomain(fixedBody)) return classifyUrlOrWebsite(fixedBody)
            }
        }
    }

    val socialSpace = labeledSocialSpace.matchEntire(normalized)
    if (socialSpace != null) {
        val platform = canonicalSocialPlatform(socialSpace.groupValues[1])
        val body = socialSpace.groupValues[2].trim()
        if (platform == "LINE" && body.none(Char::isLetter)) {
            val repaired = repairPhoneOcr(body)
            if (phone.matches(repaired) && isPlausiblePhoneNumber(repaired)) {
                return ContactMethod(ContactType.PHONE, repaired)
            }
        }
        if (isValidSpaceSocialValue(platform, body)) {
            return ContactMethod(ContactType.OTHER, body, label = platform)
        }
    }

    val faxPref = labeledFaxPrefix.matchEntire(normalized)
    if (faxPref != null) {
        val body = repairPhoneOcr(faxPref.groupValues[1].trim())
        if (phone.matches(body) && isPlausiblePhoneNumber(body)) {
            return ContactMethod(ContactType.OTHER, body, label = "Fax")
        }
    }
    val faxTrail = trailingFaxTag.matchEntire(normalized)
    if (faxTrail != null) {
        val body = repairPhoneOcr(faxTrail.groupValues[1].trim())
        if (phone.matches(body) && isPlausiblePhoneNumber(body)) {
            return ContactMethod(ContactType.OTHER, body, label = "Fax")
        }
    }
    val dualPref = dualTelFaxPrefix.matchEntire(normalized)
    if (dualPref != null) {
        val body = repairPhoneOcr(dualPref.groupValues[1].trim())
        if (phone.matches(body) && isPlausiblePhoneNumber(body)) return ContactMethod(ContactType.PHONE, body)
    }
    val emailPref = labeledEmailPrefix.matchEntire(normalized)
    if (emailPref != null) {
        val body = fixOcrTokens(emailPref.groupValues[1].trim())
        if (email.matches(body)) return ContactMethod(ContactType.EMAIL, body)
    }

    val repairedPhone = repairPhoneOcr(normalized)
    return when {
        email.matches(fixed) -> ContactMethod(ContactType.EMAIL, fixed)
        web.matches(fixed) || isBareDomain(fixed) -> classifyUrlOrWebsite(fixed)
        phone.matches(repairedPhone) && isPlausiblePhoneNumber(repairedPhone) ->
            ContactMethod(ContactType.PHONE, if (repairedPhone != normalized) repairedPhone else raw)
        looksLikeUnlabeledAddress(normalized) -> ContactMethod(ContactType.ADDRESS, normalized)
        else -> ContactMethod(ContactType.OTHER, raw)
    }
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

    val hasPlus = mainPart.startsWith("+") || mainPart.startsWith("(+")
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
            method.isFax ||
            (method.platform.equals("WhatsApp", ignoreCase = true) && !trimmedValue.startsWith("http", ignoreCase = true))
        val formatted = if (isPhoneLike && trimmedValue.isNotEmpty()) formatPhoneNumber(trimmedValue) else trimmedValue
        method.copy(value = formatted, label = trimmedLabel)
    }
    .filter { it.value.isNotEmpty() }
    .distinctBy { it.key }

data class Suggestion(val method: ContactMethod, val source: String)

private fun splitCompoundSegments(line: String): List<String> {
    val normalized = cleanLine(line)
    if (normalized.isEmpty()) return emptyList()
    // Keep full labeled or unlabeled addresses intact unless separated by another contact label.
    val initial = inlineNextContactLabel.split(normalized).flatMap { part ->
        val trimmed = part.trim()
        if (trimmed.isEmpty()) emptyList()
        else if (labeledFieldColon.matches(trimmed) &&
            labeledFieldColon.matchEntire(trimmed)!!.groupValues[1].lowercase(Locale.ROOT).trimEnd('.') in setOf(
                "address", "addr", "add", "location", "office", "venue",
                "地址", "办公地址", "辦公地址", "公司地址", "联系地址", "聯繫地址", "通讯地址", "通訊地址", "邮寄地址", "郵寄地址", "住所", "所在地", "주소"
            )
        ) {
            listOf(trimmed)
        } else if (looksLikeUnlabeledAddress(trimmed)) {
            listOf(trimmed)
        } else {
            compoundSplit.split(trimmed).map(String::trim).filter(String::isNotEmpty)
        }
    }
    return initial.ifEmpty { listOf(normalized) }
}

private fun parseSingleSegment(segment: String): List<ContactMethod> {
    val clean = cleanLine(segment)
    if (clean.isEmpty()) return emptyList()
    // Explicitly recognize Fax before ignoredNumberPrefix filters non-phone numbers.
    val faxMatch = labeledFaxPrefix.matchEntire(clean) ?: trailingFaxTag.matchEntire(clean)
    if (faxMatch != null) {
        val body = repairPhoneOcr(faxMatch.groupValues[1].trim())
        if (phone.matches(body) && isPlausiblePhoneNumber(body)) {
            return listOf(ContactMethod(ContactType.OTHER, body, label = "Fax"))
        }
        val nums = phone.findAll(body).map { it.value }.filter(::isPlausiblePhoneNumber).toList()
        if (nums.isNotEmpty()) return nums.map { ContactMethod(ContactType.OTHER, it, label = "Fax") }
        return emptyList()
    }
    if (ignoredNumberPrefix.containsMatchIn(clean) && !email.containsMatchIn(fixOcrTokens(clean))) {
        val socialCheck = labeledSocialColon.matchEntire(clean) ?: labeledSocialSpace.matchEntire(clean)
        if (socialCheck == null) return emptyList()
    }
    val method = parseMethod(clean)
    return when {
        method.type == ContactType.WECHAT || method.type == ContactType.ADDRESS -> listOf(method)
        method.type == ContactType.EMAIL || method.type == ContactType.PHONE -> listOf(method)
        method.type == ContactType.OTHER && method.label.isNotBlank() -> listOf(method)
        method.type == ContactType.WEBSITE -> listOf(method)
        else -> contactsIn(clean).map(::parseMethod)
    }
}

private fun parseLine(line: String): List<ContactMethod> {
    val segments = splitCompoundSegments(line)
    if (segments.size == 1) return parseSingleSegment(segments.single())
    return segments.flatMap(::parseSingleSegment)
}

private val shortLabelPrefix = Regex("""^(?:[A-Za-z]{2,12}|[\u3400-\u9fff]{2,5})\s*[:：]\s*(.+)$""")
private val inlineDelimiter = Regex("""(?:\s+/\s+|\s*[|·•、;；,，]\s*|\s{2,})""")
private val inlineLeadingLabel = Regex("""^((?:[A-Za-z]{2,12}|[\u3400-\u9fff]{2,5})\s*[:：])\s*(.+)$""")
private val pickKeywordPrefix = Regex(
    """^(?i)(tel|phone|mob(?:ile)?|cell|fax|email|e-mail|mail|web(?:site)?|url|wechat|weixin|wx|vx|whatsapp|wa|telegram|tg|instagram|ig|ins|facebook(?:\s*messenger)?|fb(?:\s*messenger)?|messenger|twitter|youtube|yt|line|linkedin|github|threads|xiaohongshu|xhs|red|rednote|bilibili|douyin|tiktok|weibo|bluesky|bsky|discord|pinterest|reddit|snapchat|snap|kakaotalk|kakao|signal|behance|dribbble|pixiv|qq|name|from|sender|contact|role|position|title|dept\.?|department|address|addr\.?|add\.?|company|studio|微信号|微信號|微信|微訊|电话|電話|手机|手機|邮箱|郵箱|网址|網址|官网|官網|地址|姓名|联系人|聯絡人|职位|職位|职务|職務|部门|部門|公司|工作室|小红书|小紅書|抖音|微博|新浪微博|脸书|臉書|카카오톡|b站)(?:(?:\s*[:：]\s*)|\s+)(.+)$"""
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
    val normalized = cleanLine(trimmed)
    val labeled = labeledFieldColon.matchEntire(normalized)?.groupValues?.get(2)?.trim()
        ?: labeledSocialColon.matchEntire(normalized)?.groupValues?.get(2)?.trim()
        ?: labeledNameColon.matchEntire(normalized)?.groupValues?.get(1)?.trim()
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

private fun extractLabeledName(line: String): String? {
    if (recipientLine.containsMatchIn(line)) return null
    val colonMatch = labeledNameColon.matchEntire(line)
    val spaceMatch = if (colonMatch == null) labeledNameSpace.matchEntire(line) else null
    val candidate = (colonMatch ?: spaceMatch)?.groupValues?.get(1)?.trim() ?: return null
    if (!candidate.any(Char::isLetter)) return null
    if (!candidate.all { it.isLetter() || it in " .-'·()（）/" }) return null
    if (spaceMatch != null) {
        val lower = candidate.lowercase(Locale.ROOT)
        if (lower in nonNameWordsLatin || lower in nonNamePhrasesCjk) return null
    }
    return candidate
}

private fun hasOtherExplicitLabel(seg: String): Boolean =
    labeledNameColon.matches(seg) || labeledRole.matches(seg) || labeledDepartment.matches(seg) ||
        labeledCompany.matches(seg) || labeledFieldColon.matches(seg) || labeledSocialColon.matches(seg) ||
        labeledPhonePrefix.matches(seg) || labeledEmailPrefix.matches(seg) || recipientLine.containsMatchIn(seg)

private fun isUnlabeledCompany(seg: String): Boolean {
    if (seg.length !in 3..64) return false
    if (standaloneContactLabelKind(seg) != null) return false
    if (bareGenericCompanyPhrase.matches(seg.trim())) return false
    if ('@' in seg || web.containsMatchIn(seg) || phone.matches(normalizePhoneDashes(seg))) return false
    if (hasOtherExplicitLabel(seg)) return false
    if (looksLikeProseSentence(seg)) return false
    if (looksLikeUnlabeledAddress(seg)) return false
    if (isUnlabeledDepartment(seg)) return false
    if (seg.split(Regex("\\s+")).size > 8) return false
    if (seg.count { it in '\u3400'..'\u9fff' } > 28) return false
    if (roleTitleKeyword.containsMatchIn(seg) && !cjkCompanyPattern.containsMatchIn(seg)) {
        if (!Regex("""(?i)\b(?:Inc\.?|Ltd\.?|Limited|LLC|LLP|Corp\.?|Corporation|Co\.?,?\s*Ltd\.?|GmbH)\b""").containsMatchIn(seg)) {
            return false
        }
    }
    return cjkCompanyPattern.containsMatchIn(seg) || enCompanyPattern.containsMatchIn(seg)
}

private fun isStrongLegalCompany(seg: String): Boolean =
    !bareGenericCompanyPhrase.matches(seg.trim()) && (
        cjkCompanyPattern.containsMatchIn(seg) ||
            Regex("""(?i)\b(?:Inc\.?|Ltd\.?|Limited|LLC|LLP|Corp\.?|Corporation|Co\.?,?\s*Ltd\.?|Company|GmbH|Pte\.?\s*Ltd\.?|Pty\.?\s*Ltd\.?|Sdn\.?\s*Bhd\.?|Council|Authority|University|Institute)\b""")
                .containsMatchIn(seg)
        )

private fun isUnlabeledDepartment(seg: String): Boolean {
    val trimmed = seg.trim().trim('(', ')', '（', '）')
    if (trimmed.length !in 2..44) return false
    if (standaloneContactLabelKind(trimmed) != null) return false
    if ('@' in trimmed || web.containsMatchIn(trimmed) || phone.matches(normalizePhoneDashes(trimmed))) return false
    if (hasOtherExplicitLabel(trimmed)) return false
    if (looksLikeProseSentence(trimmed)) return false
    if (looksLikeUnlabeledAddress(trimmed)) return false
    if (roleTitleKeyword.containsMatchIn(trimmed)) return false
    if (cjkCompanyPattern.containsMatchIn(trimmed)) return false
    if (cjkDepartmentPattern.matches(trimmed) && !cjkDepartmentReject.containsMatchIn(trimmed)) return true
    return enDepartmentPattern.matches(trimmed)
}

/**
 * Extracts a clean person name when universal academic/professional honorifics or post-nominals
 * (e.g., "博士", "工程師", "太平紳士", "Ir Dr.", ", JP") are attached directly to the name.
 */
private fun extractAffixedPersonName(raw: String): String? {
    val seg = cleanLine(raw)
    if (seg.length !in 3..48) return null
    if (seg.any { it.isDigit() || it in "@:/：;；!?！？。¥$€£" }) return null
    if (standaloneContactLabelKind(seg) != null) return null
    cjkPersonWithAffixes.matchEntire(seg)?.let { m ->
        val namePart = m.groupValues[1]
        if (namePart !in nonNamePhrasesCjk && PinyinHelper.isLikelyChineseSurname(namePart)) {
            return namePart
        }
    }
    var latin = seg
    var hadAffix = false
    latinLeadingHonorific.matchEntire(latin)?.let { m ->
        latin = m.groupValues[1].trim()
        hadAffix = true
    }
    latinTrailingHonorific.matchEntire(latin)?.let { m ->
        latin = m.groupValues[1].trim()
        hadAffix = true
    }
    if (hadAffix && latin != seg) {
        return canonicalPlausiblePersonName(latin)
    }
    return null
}

private fun isUnlabeledRole(seg: String): Boolean {
    if (seg.length !in 2..56) return false
    if (standaloneContactLabelKind(seg) != null) return false
    if (extractAffixedPersonName(seg) != null) return false
    if ('@' in seg || web.containsMatchIn(seg) || phone.matches(normalizePhoneDashes(seg))) return false
    if (hasOtherExplicitLabel(seg)) return false
    if (looksLikeProseSentence(seg)) return false
    if (seg.any(Char::isDigit)) return false
    if (seg.split(Regex("\\s+")).size > 7) return false
    if (seg.count { it in '\u3400'..'\u9fff' } > 22) return false
    if (looksLikeUnlabeledAddress(seg)) return false
    if (cjkCompanyPattern.containsMatchIn(seg)) return false
    return roleTitleKeyword.containsMatchIn(seg)
}

/**
 * Splits a single mixed-script bilingual line (e.g. "朱伟东Victor Zhu", "Ed Li李鴻鈞",
 * "Nicki Lau Yick Chung 劉亦璁") along the Unicode Hanzi <-> Latin script boundary.
 */
private fun extractBilingualNameParts(raw: String): List<String> {
    val seg = cleanLine(raw)
    if (seg.length !in 4..44) return emptyList()
    if (seg.any { it.isDigit() || it in "@:/：;；!?！？。¥$€£()" }) return emptyList()
    if (standaloneContactLabelKind(seg) != null || looksLikeProseSentence(seg)) return emptyList()
    if (isUnlabeledRole(seg) || isUnlabeledDepartment(seg) || isUnlabeledCompany(seg) || looksLikeUnlabeledAddress(seg)) return emptyList()

    fun validLatinPart(latin: String): Boolean {
        val words = latin.split(Regex("""[\s,]+""")).filter(String::isNotEmpty)
        if (words.size !in 1..4) return false
        if (words.all { it.length >= 2 && it.all(Char::isUpperCase) } && words.size >= 3) return false
        if (words.any { it.trimEnd('.').lowercase(Locale.ROOT) in nonNameWordsLatin }) return false
        if (roleTitleKeyword.containsMatchIn(latin)) return false
        return words.all { w -> w[0].isUpperCase() }
    }

    bilingualNameCjkFirst.matchEntire(seg)?.let { m ->
        val cjk = m.groupValues[1]
        val latin = m.groupValues[2].trim().trimEnd(',', '.')
        if (cjk !in nonNamePhrasesCjk && validLatinPart(latin)) {
            return listOf(cjk, latin)
        }
    }
    bilingualNameLatinFirst.matchEntire(seg)?.let { m ->
        val latin = m.groupValues[1].trim().trimEnd(',', '.')
        val cjk = m.groupValues[2]
        if (cjk !in nonNamePhrasesCjk && validLatinPart(latin)) {
            return listOf(cjk, latin)
        }
    }
    return emptyList()
}

private fun canonicalPlausiblePersonName(raw: String, requireKnownCnSurname: Boolean = false): String? {
    val seg = cleanLine(raw)
    if (seg.length !in 2..40) return null
    if (standaloneContactLabelKind(seg) != null) return null
    if (seg.any { it.isDigit() || it in "@:/：;；!?！？。¥$€£" }) return null
    if (recipientLine.containsMatchIn(seg) || looksLikeProseSentence(seg)) return null
    extractAffixedPersonName(seg)?.let { return it }
    if (isUnlabeledRole(seg) || isUnlabeledDepartment(seg) || isUnlabeledCompany(seg) || looksLikeUnlabeledAddress(seg)) return null

    if (extractBilingualNameParts(seg).isNotEmpty()) return seg
    if (cjkPersonalName.matches(seg)) {
        if (seg in nonNamePhrasesCjk) return null
        if (requireKnownCnSurname && !PinyinHelper.isLikelyChineseSurname(seg)) return null
        return seg
    }
    spacedCjkPersonalName.matchEntire(seg)?.let { m ->
        val collapsed = m.groupValues[1] + m.groupValues[2] + m.groupValues[3]
        if (collapsed in nonNamePhrasesCjk) return null
        if (requireKnownCnSurname && !PinyinHelper.isLikelyChineseSurname(collapsed)) return null
        return collapsed
    }
    if (koreanPersonalName.matches(seg)) return seg
    if (jpSpacedPersonalName.matches(seg)) return seg
    if (latinPersonalName.matches(seg)) {
        val words = seg.split(Regex("""[\s,]+""")).filter(String::isNotEmpty)
        if (words.any { it.trimEnd('.').lowercase(Locale.ROOT) in nonNameWordsLatin }) return null
        // Reject all-caps 3+ word slogans/headings (e.g. "WORLD-CLASS TRADE EXHIBITIONS") as unlabeled names.
        if (words.size >= 3 && words.all { it.length >= 2 && it.filter(Char::isLetter).all(Char::isUpperCase) }) return null
        return seg
    }
    return null
}

private fun matchesPersonalEmail(name: String, emailLocals: List<String>): Boolean {
    if (emailLocals.isEmpty()) return false
    val tokens = name.split(Regex("""[\s'-]+"""))
        .map { normalize(it.trimEnd('.')) }
        .filter { it.length >= 3 && it.all { ch -> ch in 'a'..'z' } }
    if (tokens.any { token -> emailLocals.any { local -> token in local } }) return true
    val cjkPart = name.filter { it in '\u3400'..'\u9fff' }
    if (cjkPart.length in 2..4 && PinyinHelper.matchesChineseEmail(cjkPart, emailLocals)) return true
    return false
}

internal data class QrContactInfo(
    val name: String = "",
    val role: String = "",
    val department: String = "",
    val company: String = "",
    val methods: List<ContactMethod> = emptyList(),
    val notes: String = "",
    val secondaryName: String = ""
)

private fun decodeQuotedPrintable(input: String): String {
    val bytes = java.io.ByteArrayOutputStream()
    var i = 0
    while (i < input.length) {
        val c = input[i]
        if (c == '=' && i + 2 < input.length) {
            val hex = input.substring(i + 1, i + 3)
            val v = hex.toIntOrNull(16)
            if (v != null) {
                bytes.write(v)
                i += 3
                continue
            }
        }
        bytes.write(c.toString().toByteArray(Charsets.UTF_8))
        i++
    }
    return bytes.toString(Charsets.UTF_8.name())
}

// Offline parser for vCard (2.1/3.0/4.0), MECARD, mailto:, tel:, and URL/social QR payloads.
internal fun parseQrPayload(raw: String): QrContactInfo? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty()) return null

    if (trimmed.startsWith("BEGIN:VCARD", ignoreCase = true)) {
        val unfolded = trimmed
            .replace("=\r\n", "")
            .replace("=\n", "")
            .replace(Regex("""\r?\n[ \t]"""), "")
        var fn = ""
        var nField = ""
        var orgCompany = ""
        var orgDept = ""
        var title = ""
        var note = ""
        val methods = mutableListOf<ContactMethod>()
        for (rawLine in unfolded.lineSequence()) {
            val idx = rawLine.indexOf(':')
            if (idx <= 0) continue
            val head = rawLine.substring(0, idx).uppercase(Locale.ROOT)
            val rawVal = rawLine.substring(idx + 1).trim()
            if (rawVal.isEmpty()) continue
            val isQp = "QUOTED-PRINTABLE" in head
            val value = (if (isQp) runCatching { decodeQuotedPrintable(rawVal) }.getOrDefault(rawVal) else rawVal)
                .replace("\\,", ",").replace("\\;", ";").replace("\\n", " ").trim()
            val key = head.substringBefore(';').substringAfterLast('.')
            when (key) {
                "FN" -> if (fn.isBlank()) fn = value
                "N" -> if (nField.isBlank()) {
                    val parts = value.split(';').map(String::trim)
                    val family = parts.getOrNull(0).orEmpty()
                    val given = parts.getOrNull(1).orEmpty()
                    nField = if (family.any { it in '\u3400'..'\u9fff' } || given.any { it in '\u3400'..'\u9fff' }) {
                        "$family$given"
                    } else listOf(given, family).filter(String::isNotBlank).joinToString(" ")
                }
                "ORG" -> {
                    val parts = value.split(';').map(String::trim).filter(String::isNotEmpty)
                    if (orgCompany.isBlank() && parts.isNotEmpty()) orgCompany = parts[0]
                    if (orgDept.isBlank() && parts.size >= 2) orgDept = parts[1]
                }
                "TITLE" -> if (title.isBlank()) title = value
                "TEL" -> if ("FAX" in head) methods += ContactMethod(ContactType.OTHER, value, label = "Fax")
                    else methods += ContactMethod(ContactType.PHONE, value)
                "EMAIL" -> methods += ContactMethod(ContactType.EMAIL, value)
                "URL" -> methods += classifyUrlOrWebsite(value)
                "ADR" -> {
                    val addr = value.split(';').map(String::trim).filter(String::isNotEmpty).joinToString(", ")
                    if (addr.isNotBlank()) methods += ContactMethod(ContactType.ADDRESS, addr)
                }
                "X-WECHAT" -> methods += ContactMethod(ContactType.WECHAT, value)
                "NOTE" -> if (note.isBlank()) note = value
            }
        }
        val name = fn.ifBlank { nField }
        val secondary = note.trim().takeIf { cand ->
            cand.isNotEmpty() && '\n' !in cand && cand.length in 2..28 &&
                canonicalPlausiblePersonName(cand) != null &&
                (name.isBlank() || (cand.any { it in '\u3400'..'\u9fff' } != name.any { it in '\u3400'..'\u9fff' }))
        }.orEmpty()
        return QrContactInfo(name, title, orgDept, orgCompany, cleanMethods(methods), note, secondary)
            .takeIf { it.name.isNotBlank() || it.company.isNotBlank() || it.methods.isNotEmpty() }
    }

    if (trimmed.startsWith("MECARD:", ignoreCase = true)) {
        val body = trimmed.substring(7).trimEnd(';')
        val fields = mutableListOf<Pair<String, String>>()
        val cur = StringBuilder()
        var escaped = false
        for (ch in body) {
            if (escaped) { cur.append(ch); escaped = false }
            else if (ch == '\\') { escaped = true }
            else if (ch == ';') {
                val part = cur.toString()
                val sep = part.indexOf(':')
                if (sep > 0) fields += part.substring(0, sep).uppercase(Locale.ROOT) to part.substring(sep + 1).trim()
                cur.clear()
            } else cur.append(ch)
        }
        if (cur.isNotEmpty()) {
            val part = cur.toString()
            val sep = part.indexOf(':')
            if (sep > 0) fields += part.substring(0, sep).uppercase(Locale.ROOT) to part.substring(sep + 1).trim()
        }
        var name = ""
        var org = ""
        var title = ""
        var note = ""
        val methods = mutableListOf<ContactMethod>()
        for ((k, v) in fields) {
            if (v.isEmpty()) continue
            when (k) {
                "N" -> {
                    val parts = v.split(',').map(String::trim)
                    name = if (parts.size >= 2) {
                        if (parts[0].any { it in '\u3400'..'\u9fff' }) "${parts[0]}${parts[1]}"
                        else "${parts[1]} ${parts[0]}"
                    } else v
                }
                "ORG" -> if (org.isBlank()) org = v
                "TITLE" -> if (title.isBlank()) title = v
                "TEL" -> methods += ContactMethod(ContactType.PHONE, v)
                "EMAIL" -> methods += ContactMethod(ContactType.EMAIL, v)
                "URL" -> methods += classifyUrlOrWebsite(v)
                "ADR" -> methods += ContactMethod(ContactType.ADDRESS, v.split(',').map(String::trim).filter(String::isNotEmpty).joinToString(", "))
                "NOTE" -> if (note.isBlank()) note = v
            }
        }
        return QrContactInfo(name, title, "", org, cleanMethods(methods), note)
            .takeIf { it.name.isNotBlank() || it.company.isNotBlank() || it.methods.isNotEmpty() }
    }

    if (trimmed.startsWith("mailto:", ignoreCase = true)) {
        val addr = trimmed.substring(7).substringBefore('?').trim()
        if (email.matches(addr)) return QrContactInfo(methods = listOf(ContactMethod(ContactType.EMAIL, addr)))
    }
    if (trimmed.startsWith("tel:", ignoreCase = true)) {
        val num = trimmed.substring(4).trim()
        if (isPlausiblePhoneNumber(num)) return QrContactInfo(methods = cleanMethods(listOf(ContactMethod(ContactType.PHONE, num))))
    }
    if (trimmed.startsWith("http://", ignoreCase = true) || trimmed.startsWith("https://", ignoreCase = true)) {
        return QrContactInfo(methods = listOf(classifyUrlOrWebsite(trimmed)))
    }
    return null
}

// Layout-aware & QR-assisted contact/card extractor.
// Uses optional 2D OCR bounding boxes (relative font size + spatial grouping) when available,
// while staying 100% compatible with plain-text callers and card-type agnostic.
internal class ContactOptions(
    front: String,
    back: String,
    frontBoxes: List<TextBox> = emptyList(),
    backBoxes: List<TextBox> = emptyList(),
    qrPayloads: List<String> = emptyList()
) {
    private data class Line(
        val text: String,
        val side: String,
        val methods: List<ContactMethod>,
        val box: TextBox? = null,
        val fontScale: Float = 1f,
        val isLabelOnly: Boolean = false
    )
    private val sideLines: List<Pair<String, List<Line>>>
    private val lines: List<Line>
    private val qrInfos: List<QrContactInfo> = qrPayloads.mapNotNull(::parseQrPayload)

    private fun areSpatiallyAdjacent(a: Line, b: Line): Boolean {
        val ba = a.box ?: return true
        val bb = b.box ?: return true
        val avgH = (ba.height + bb.height) * 0.5f
        val vGap = bb.top - ba.bottom
        if (vGap < -avgH * 0.4f || vGap > avgH * 2.4f) return false
        val hOverlap = (minOf(ba.right, bb.right) - maxOf(ba.left, bb.left)).toFloat()
        val alignedLeft = kotlin.math.abs(ba.left - bb.left) <= maxOf(ba.width, bb.width) * 0.45f
        return hOverlap > -avgH * 1.2f || alignedLeft
    }

    private fun isSpatialKeyValuePair(label: Line, value: Line): Boolean {
        val ba = label.box ?: return true
        val bb = value.box ?: return true
        val avgH = (ba.height + bb.height) * 0.5f
        // Stacked vertically directly below
        if (areSpatiallyAdjacent(label, value)) return true
        // Same horizontal row: value sits immediately to the right of the standalone label
        val sameRow = kotlin.math.abs(ba.centerY - bb.centerY) <= avgH * 0.85f
        val rightGap = bb.left - ba.right
        return sameRow && rightGap >= -avgH * 0.5f && rightGap <= avgH * 5.0f
    }

    init {
        val sideInputs = listOf(
            Triple("Back", back, backBoxes),
            Triple("Front", front, frontBoxes)
        )
        val parsedSides = sideInputs.map { (source, text, boxes) ->
            val rawLines = text.lineSequence().map(String::trim).filter(String::isNotEmpty).toList()
            val medianH = boxes.map { it.height }.sorted().let { if (it.isEmpty()) 0f else it[it.size / 2].toFloat() }
            var boxCursor = 0
            val matchedBoxes = rawLines.map { lineText ->
                var found: TextBox? = null
                for (k in boxCursor until minOf(boxes.size, boxCursor + 4)) {
                    if (boxes[k].text.trim() == lineText) {
                        found = boxes[k]
                        boxCursor = k + 1
                        break
                    }
                }
                found
            }
            val built = mutableListOf<Line>()
            var i = 0
            while (i < rawLines.size) {
                val cur = rawLines[i]
                val curBox = matchedBoxes[i]
                val curScale = if (curBox != null && medianH > 1f) curBox.height / medianH else 1f
                val labelKind = standaloneContactLabelKind(cur)
                // General 2D spatial key-value binding: pair standalone labels ("Fax傳真", "Mobile 手提電話",
                // "Address 地址", etc.) with their immediately following adjacent value line.
                if (labelKind != null) {
                    val labelLine = Line(cur, source, emptyList(), curBox, curScale, isLabelOnly = true)
                    built += labelLine
                    if (i + 1 < rawLines.size) {
                        val nextRaw = rawLines[i + 1]
                        val nextBox = matchedBoxes[i + 1]
                        val nextScale = if (nextBox != null && medianH > 1f) nextBox.height / medianH else 1f
                        val nextProbe = Line(nextRaw, source, emptyList(), nextBox, nextScale)
                        if (standaloneContactLabelKind(nextRaw) == null && isSpatialKeyValuePair(labelLine, nextProbe)) {
                            val nextClean = cleanLine(nextRaw).trimStart(':', '：', '|', 'I', ' ')
                            when (labelKind) {
                                "FAX" -> {
                                    val repaired = repairPhoneOcr(nextClean)
                                    val faxNums = phone.findAll(repaired).map { it.value }.filter(::isPlausiblePhoneNumber).toList()
                                    if (faxNums.isNotEmpty() && !labeledPhonePrefix.matches(nextClean)) {
                                        built += Line(
                                            nextRaw,
                                            source,
                                            faxNums.map { ContactMethod(ContactType.OTHER, it, label = "Fax") },
                                            nextBox,
                                            nextScale
                                        )
                                        i += 2
                                        continue
                                    }
                                }
                                "ADDRESS" -> {
                                    if (nextClean.length >= 4 && '@' !in nextClean && !web.containsMatchIn(nextClean) &&
                                        !phone.matches(repairPhoneOcr(nextClean))
                                    ) {
                                        var mergedAddr = nextClean
                                        val consumed = mutableListOf<Line>()
                                        var prevLine = nextProbe
                                        var step = 2
                                        while (step <= 4 && i + step < rawLines.size && looksLikeAddressContinuation(rawLines[i + step])) {
                                            val contText = rawLines[i + step]
                                            val contBox = matchedBoxes[i + step]
                                            val contScale = if (contBox != null && medianH > 1f) contBox.height / medianH else 1f
                                            val contLine = Line(contText, source, emptyList(), contBox, contScale)
                                            if (!areSpatiallyAdjacent(prevLine, contLine)) break
                                            val contClean = cleanLine(contText)
                                            val joiner = if (mergedAddr.any { it in '\u3400'..'\u9fff' || it in '\u3040'..'\u30ff' } &&
                                                contClean.any { it in '\u3400'..'\u9fff' || it in '\u3040'..'\u30ff' }
                                            ) "" else ", "
                                            mergedAddr = "$mergedAddr$joiner$contClean"
                                            consumed += contLine
                                            prevLine = contLine
                                            step++
                                        }
                                        built += Line(nextRaw, source, listOf(ContactMethod(ContactType.ADDRESS, mergedAddr)), nextBox, nextScale)
                                        built += consumed
                                        i += 2 + consumed.size
                                        continue
                                    }
                                }
                            }
                        }
                    }
                    i++
                    continue
                }
                val curMethods = parseLine(cur).toMutableList()
                val addrIdx = curMethods.indexOfFirst { it.type == ContactType.ADDRESS }
                if (addrIdx >= 0) {
                    var mergedAddr = curMethods[addrIdx].value.trim()
                    val consumed = mutableListOf<Line>()
                    var prevLine = Line(cur, source, emptyList(), curBox, curScale)
                    var step = 1
                    // Merge up to 3 continuation lines (4-line addresses total) when spatially grouped.
                    while (step <= 3 && i + step < rawLines.size && looksLikeAddressContinuation(rawLines[i + step])) {
                        val nextText = rawLines[i + step]
                        val nextBox = matchedBoxes[i + step]
                        val nextScale = if (nextBox != null && medianH > 1f) nextBox.height / medianH else 1f
                        val nextLine = Line(nextText, source, emptyList(), nextBox, nextScale)
                        if (!areSpatiallyAdjacent(prevLine, nextLine)) break
                        val nextClean = cleanLine(nextText)
                        val joiner = if (mergedAddr.any { it in '\u3400'..'\u9fff' || it in '\u3040'..'\u30ff' } &&
                            nextClean.any { it in '\u3400'..'\u9fff' || it in '\u3040'..'\u30ff' }
                        ) "" else ", "
                        mergedAddr = "$mergedAddr$joiner$nextClean"
                        consumed += nextLine
                        prevLine = nextLine
                        step++
                    }
                    curMethods[addrIdx] = curMethods[addrIdx].copy(value = mergedAddr)
                    built += Line(cur, source, curMethods, curBox, curScale)
                    built += consumed
                    i += 1 + consumed.size
                    continue
                }
                built += Line(cur, source, curMethods, curBox, curScale)
                i++
            }
            source to built
        }
        sideLines = parsedSides
        lines = parsedSides.flatMap { it.second }.distinctBy { it.text }
    }

    val allLines: List<Pair<String, String>> = lines.map { it.side to it.text }
    val suggestions: List<Suggestion> = run {
        val rawSuggestions = buildList {
            for (qr in qrInfos) {
                for (method in qr.methods) add(Suggestion(method, "QR"))
            }
            for (line in lines) {
                for (method in line.methods) add(Suggestion(method, line.side))
            }
        }.distinctBy { it.method.key }
        val faxDigitKeys = rawSuggestions
            .asSequence()
            .filter { it.method.isFax }
            .map { it.method.value.filter(Char::isDigit).takeLast(8) }
            .filter { it.length >= 7 }
            .toSet()
        rawSuggestions.filterNot { s ->
            s.method.type == ContactType.PHONE &&
                s.method.value.filter(Char::isDigit).takeLast(8) in faxDigitKeys
        }
    }

    private fun rankCandidates(scored: List<Pair<Int, String>>, limit: Int = 8): List<String> =
        clusterCanonicalStrings(scored, limit = limit)

    // Splits universal "Role - Department" or "Role / Department" lines into (role, department) pairs.
    private fun splitRoleAndDepartment(seg: String): Pair<String, String>? {
        val sepMatch = Regex("""^(.{2,34}?)\s*(?:[-–—/／]|[(（])\s*([^()（）]{2,36}?)[)）]?$""").matchEntire(seg) ?: return null
        val left = sepMatch.groupValues[1].trim()
        val right = sepMatch.groupValues[2].trim()
        if (left.isEmpty() || right.isEmpty()) return null
        if (isUnlabeledRole(left) && isUnlabeledDepartment(right)) return left to right
        return null
    }

    val roles: List<String> = rankCandidates(buildList {
        for (qr in qrInfos) if (qr.role.isNotBlank()) add(120 to qr.role)
        for (line in lines) {
            if (line.isLabelOnly) continue
            val normalized = cleanLine(line.text)
            val labeled = labeledRole.matchEntire(normalized)?.groupValues?.get(1)?.trim()
            if (!labeled.isNullOrEmpty()) {
                add(100 to labeled)
                continue
            }
            if (line.methods.isNotEmpty()) continue
            val segs = splitCompoundSegments(normalized)
            if (segs.size > 1) {
                for (seg in segs) {
                    val segLabeled = labeledRole.matchEntire(seg)?.groupValues?.get(1)?.trim()
                    when {
                        !segLabeled.isNullOrEmpty() -> add(95 to segLabeled)
                        isUnlabeledRole(seg) -> add(70 to (splitRoleAndDepartment(seg)?.first ?: seg))
                    }
                }
            } else if (isUnlabeledRole(normalized)) {
                val cleanRole = splitRoleAndDepartment(normalized)?.first ?: normalized
                val baseScore = if (cleanRole.split(Regex("\\s+")).size <= 3) 65 else 50
                add(baseScore to cleanRole)
            }
        }
    })

    val departments: List<String> = rankCandidates(buildList {
        for (qr in qrInfos) {
            if (qr.department.isNotBlank()) add(120 to qr.department)
            if (qr.role.isNotBlank()) {
                splitRoleAndDepartment(cleanLine(qr.role))?.second?.let { add(110 to it) }
            }
        }
        for (line in lines) {
            if (line.isLabelOnly) continue
            val normalized = cleanLine(line.text)
            val labeled = labeledDepartment.matchEntire(normalized)?.groupValues?.get(1)?.trim()
            if (!labeled.isNullOrEmpty()) {
                add(100 to labeled)
                continue
            }
            if (line.methods.isNotEmpty()) continue
            splitRoleAndDepartment(normalized)?.second?.let { add(78 to it) }
            val segs = splitCompoundSegments(normalized)
            if (segs.size > 1) {
                for (seg in segs) {
                    val segLabeled = labeledDepartment.matchEntire(seg)?.groupValues?.get(1)?.trim()
                    when {
                        !segLabeled.isNullOrEmpty() -> add(95 to segLabeled)
                        isUnlabeledDepartment(seg) -> add(70 to seg.trim('(', ')', '（', '）'))
                    }
                }
            } else if (isUnlabeledDepartment(normalized)) {
                add(65 to normalized.trim('(', ')', '（', '）'))
            }
        }
    })

    val companies: List<String> = rankCandidates(buildList {
        for (qr in qrInfos) if (qr.company.isNotBlank()) add(120 to qr.company)
        for ((_, sLines) in sideLines) {
            for (idx in sLines.indices) {
                val line = sLines[idx]
                if (line.isLabelOnly) continue
                val normalized = cleanLine(line.text)
                val labeled = labeledCompany.matchEntire(normalized)?.groupValues?.get(1)?.trim()
                if (!labeled.isNullOrEmpty()) {
                    add(100 to labeled)
                    continue
                }
                if (line.methods.isNotEmpty()) continue
                val isBareGeneric = bareGenericCompanyPhrase.matches(normalized)
                val isOrgCandidate = isUnlabeledCompany(normalized)
                if (!isOrgCandidate && !isBareGeneric) continue

                // General spatial multi-line organization header reconstruction (e.g., "CONSTRUCTION" +
                // "INDUSTRY COUNCIL", "COMASIA" + "LIMITED", "CHEVALIER" + "(NETWORK SOLUTIONS) LTD.").
                val needsPrefix = isBareGeneric || orgContinuationStart.containsMatchIn(normalized)
                var mergedOrg: String? = null
                if (needsPrefix && idx > 0) {
                    val prev = sLines[idx - 1]
                    val prevClean = cleanLine(prev.text)
                    val sameScript = (prevClean.any { it in '\u3400'..'\u9fff' } == normalized.any { it in '\u3400'..'\u9fff' })
                    val validHeader = prev.methods.isEmpty() && !prev.isLabelOnly &&
                        prevClean.length in 2..36 &&
                        prevClean.split(Regex("\\s+")).size <= 5 &&
                        sameScript &&
                        areSpatiallyAdjacent(prev, line) &&
                        !looksLikeUnlabeledAddress(prevClean) &&
                        !looksLikeProseSentence(prevClean) &&
                        !isUnlabeledRole(prevClean) &&
                        !isUnlabeledDepartment(prevClean) &&
                        extractAffixedPersonName(prevClean) == null &&
                        canonicalPlausiblePersonName(prevClean, requireKnownCnSurname = true) == null
                    if (validHeader) {
                        val joiner = if (prevClean.any { it in '\u3400'..'\u9fff' }) "" else " "
                        val candidate = "$prevClean$joiner$normalized"
                        if (isUnlabeledCompany(candidate)) mergedOrg = candidate
                    }
                }
                val finalOrg = mergedOrg ?: if (isOrgCandidate && !orgContinuationStart.containsMatchIn(normalized)) normalized else null
                if (finalOrg != null) {
                    var score = if (isStrongLegalCompany(finalOrg)) 82 else 60
                    if (mergedOrg != null) score += 6
                    if (line.fontScale >= 1.25f) score += 10
                    add(score to finalOrg)
                }
            }
        }
    })

    val detectedNames: List<String> = rankCandidates(buildList {
        for (qr in qrInfos) {
            if (qr.name.isNotBlank()) add(120 to qr.name)
            if (qr.secondaryName.isNotBlank()) add(116 to qr.secondaryName)
        }

        val personalEmailLocals = suggestions
            .asSequence()
            .filter { it.method.type == ContactType.EMAIL }
            .map { normalize(it.method.value.substringBefore('@')) }
            .filter { it.length >= 3 && it !in genericEmailLocals }
            .toList()
        val hasCardSignals = suggestions.isNotEmpty() || roles.isNotEmpty() || companies.isNotEmpty() || departments.isNotEmpty()
        val companyKeys = companies.mapTo(HashSet(), ::canonicalComparisonKey)

        // 1. Explicitly labeled sender/contact name
        for (line in lines) {
            if (line.isLabelOnly) continue
            extractLabeledName(cleanLine(line.text))?.let { add(100 to it) }
        }
        // 2. Bilingual name (CJK + Latin in either order, with or without separating whitespace)
        for (line in lines) {
            if (line.methods.isNotEmpty() || line.isLabelOnly) continue
            val clean = cleanLine(line.text)
            val parts = extractBilingualNameParts(clean)
            if (parts.isNotEmpty() && (matchesPersonalEmail(clean, personalEmailLocals) || hasCardSignals)) {
                val bonus = if (line.fontScale >= 1.22f) 6 else 0
                for (part in parts) {
                    if (canonicalComparisonKey(part) !in companyKeys) {
                        add((88 + bonus) to part)
                    }
                }
            }
        }
        // 2b. Person name with universal academic/professional affixes ("彭一邦博士工程師", "Ir Dr. Derrick PANG, JP")
        if (hasCardSignals) {
            for (line in lines) {
                if (line.methods.isNotEmpty() || line.isLabelOnly) continue
                val stripped = extractAffixedPersonName(line.text) ?: continue
                if (canonicalComparisonKey(stripped) in companyKeys) continue
                val bonus = if (line.fontScale >= 1.22f) 6 else 0
                add((85 + bonus) to stripped)
            }
        }
        // 3. Inline "Name | Role" or "Name · Role" pairs on the same line
        for (line in lines) {
            if (line.methods.isNotEmpty() || line.isLabelOnly) continue
            val segs = splitCompoundSegments(cleanLine(line.text))
            if (segs.size in 2..3 && segs.any { isUnlabeledRole(it) || labeledRole.matches(it) }) {
                for (seg in segs) {
                    if (isUnlabeledRole(seg) || labeledRole.matches(seg) || isUnlabeledDepartment(seg)) continue
                    canonicalPlausiblePersonName(seg)?.let { add(84 to it) }
                }
            }
        }
        // 4. Unlabeled personal name corroborated by personal email local-part (Latin OR Chinese Pinyin)
        if (personalEmailLocals.isNotEmpty()) {
            for (line in lines) {
                if (line.methods.isNotEmpty() || line.isLabelOnly) continue
                val candidate = canonicalPlausiblePersonName(line.text) ?: continue
                if (canonicalComparisonKey(candidate) in companyKeys) continue
                if (matchesPersonalEmail(candidate, personalEmailLocals)) {
                    val bonus = if (line.fontScale >= 1.22f) 6 else 0
                    add((86 + bonus) to candidate)
                }
            }
        }
        // 5. Unlabeled personal name spatially adjacent to a Role/Department line on a card with signals
        if (hasCardSignals) {
            for ((_, sLines) in sideLines) {
                for (idx in sLines.indices) {
                    val item = sLines[idx]
                    if (item.methods.isNotEmpty() || item.isLabelOnly) continue
                    val hasCjk = item.text.any { it in '\u3400'..'\u9fff' }
                    val candidate = canonicalPlausiblePersonName(item.text, requireKnownCnSurname = hasCjk) ?: continue
                    if (canonicalComparisonKey(candidate) in companyKeys) continue
                    val prev = sLines.getOrNull(idx - 1)
                    val next = sLines.getOrNull(idx + 1)
                    val nearRoleOrDept = listOfNotNull(
                        prev?.takeIf { areSpatiallyAdjacent(it, item) },
                        next?.takeIf { areSpatiallyAdjacent(item, it) }
                    ).any { neighbor ->
                        val nc = cleanLine(neighbor.text)
                        neighbor.methods.isEmpty() && !neighbor.isLabelOnly && (
                            isUnlabeledRole(nc) || labeledRole.matches(nc) ||
                                isUnlabeledDepartment(nc) || labeledDepartment.matches(nc) ||
                                splitCompoundSegments(nc).any(::isUnlabeledRole)
                            )
                    }
                    if (nearRoleOrDept) {
                        val bonus = if (item.fontScale >= 1.22f) 8 else 0
                        add((74 + bonus) to candidate)
                    }
                }
            }
        }
        // 6. Prominent large-font personal name (layout-aware) with verified Chinese surname or clean Latin name
        if (hasCardSignals) {
            for (line in lines) {
                if (line.methods.isNotEmpty() || line.isLabelOnly || line.fontScale < 1.28f) continue
                val candidate = canonicalPlausiblePersonName(line.text, requireKnownCnSurname = true) ?: continue
                if (canonicalComparisonKey(candidate) in companyKeys) continue
                add(68 to candidate)
            }
        }
        // 7. Stacked bilingual companion name (e.g. Chinese name directly above/below English name on the same card).
        if (hasCardSignals && isNotEmpty()) {
            val anchorNorms = mapTo(HashSet()) { canonicalComparisonKey(it.second) }
            val extraCompanion = mutableListOf<Pair<Int, String>>()
            for ((_, sLines) in sideLines) {
                for (idx in sLines.indices) {
                    val item = sLines[idx]
                    if (item.isLabelOnly) continue
                    val anchorCand = canonicalPlausiblePersonName(item.text) ?: continue
                    if (canonicalComparisonKey(anchorCand) !in anchorNorms) continue
                    val anchorHasCjk = anchorCand.any { it in '\u3400'..'\u9fff' }
                    val anchorPureLatin = anchorCand.none { it in '\u3400'..'\u9fff' }
                    val neighbors = listOfNotNull(
                        sLines.getOrNull(idx - 1)?.takeIf { areSpatiallyAdjacent(it, item) },
                        sLines.getOrNull(idx + 1)?.takeIf { areSpatiallyAdjacent(item, it) }
                    )
                    for (neighbor in neighbors) {
                        if (neighbor.methods.isNotEmpty() || neighbor.isLabelOnly) continue
                        val neighborHasCjk = neighbor.text.any { it in '\u3400'..'\u9fff' }
                        val oppositeScript = (anchorHasCjk && !neighborHasCjk) || (anchorPureLatin && neighborHasCjk)
                        if (!oppositeScript) continue
                        val cand = canonicalPlausiblePersonName(
                            neighbor.text,
                            requireKnownCnSurname = neighborHasCjk
                        ) ?: continue
                        val candNorm = canonicalComparisonKey(cand)
                        if (candNorm in companyKeys || candNorm in anchorNorms) continue
                        extraCompanion += 72 to cand
                    }
                }
            }
            addAll(extraCompanion)
        }
    })

    val detectedName: String get() = detectedNames.firstOrNull().orEmpty()
    val names: List<String> = lines.map { contactDraft(it.text).name.ifEmpty { it.text } }.distinct()

    fun suggested(type: ContactType) = suggestions.filter { it.method.type == type }
    fun otherLines(type: ContactType): List<Suggestion> {
        val keys = suggested(type).map { it.method.key }.toSet()
        return lines.filter { line -> line.methods.none { it.type == type } }
            .map { Suggestion(ContactMethod(type, it.text), it.side) }
            .filter { it.method.key !in keys }.distinctBy { it.method.key }
    }
}

// Process each OCR line separately so a street number and a postcode never form a phone.
fun contactDraft(vararg sides: String): ContactDraft {
    val fields = mutableListOf<String>()
    val possibleNames = mutableListOf<String>()
    var name = ""
    for (side in sides) for (raw in side.lineSequence()) {
        val line = cleanLine(raw)
        if (line.isEmpty()) continue
        if (name.isEmpty()) {
            extractLabeledName(line)?.let { name = it }
        }
        if (bilingualNameCjkFirst.matches(line) || bilingualNameLatinFirst.matches(line) ||
            latinPersonalName.matches(line) || cjkPersonalName.matches(line) || spacedCjkPersonalName.matches(line)
        ) {
            canonicalPlausiblePersonName(line)?.let { possibleNames += it }
        }
        for (segment in splitCompoundSegments(line)) {
            val fixed = fixOcrTokens(segment)
            fields += email.findAll(fixed).map { it.value.trimStart('.').replace(trailingUrlPunct, "") }
            val withoutEmails = email.replace(fixed, "|")
            fields += web.findAll(withoutEmails).map { it.value.replace(trailingUrlPunct, "") }
            val withoutWeb = web.replace(withoutEmails, "|")
            val remaining = domain.replace(withoutWeb) { m ->
                val cand = m.value.replace(trailingUrlPunct, "")
                if (isBareDomain(cand)) {
                    fields += cand
                    "|"
                } else m.value
            }
            if (ignoredNumberPrefix.containsMatchIn(remaining)) continue
            val withoutPostcodes = jpPostcode.replace(remaining, " ")
            val withoutDates = date.replace(withoutPostcodes, " ")
            val withoutPrices = dimensionOrPrice.replace(withoutDates, " ")
            val phoneReady = repairPhoneOcr(withoutPrices)
            phone.findAll(phoneReady).forEach {
                val value = it.value
                if (isPlausiblePhoneNumber(value)) fields.add(value)
            }
        }
    }
    // An unlabeled heading needs corroboration from a personal email (Latin or Chinese Pinyin).
    if (name.isEmpty()) {
        val locals = fields.filter { '@' in it }
            .map { normalize(it.substringBefore('@')) }
            .filter { it.length >= 3 && it !in genericEmailLocals }
        name = possibleNames.firstOrNull { candidate ->
            matchesPersonalEmail(candidate, locals)
        }.orEmpty()
    }
    return ContactDraft(name, fields.distinctBy(::contactKey).take(8))
}

fun contactsIn(text: String): List<String> = contactDraft(text).fields
