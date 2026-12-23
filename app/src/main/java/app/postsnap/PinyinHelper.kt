package app.postsnap

import java.util.Locale

/**
 * Compact, zero-dependency Chinese surname & Hanzi-to-Pinyin helper for:
 * 1. Cross-verifying Chinese personal names against Pinyin email addresses
 *    (e.g. "林小明" <-> "linxiaoming@studio.com", "xmlin@...", "lin.xm@...").
 * 2. Distinguishing plausible unlabeled Chinese personal names from general CJK phrases/titles.
 */
internal object PinyinHelper {
    private val compoundSurnames = setOf(
        "欧阳", "歐陽", "司马", "司馬", "上官", "诸葛", "諸葛", "东方", "東方",
        "夏侯", "皇甫", "尉迟", "尉遲", "公孙", "公孫", "令狐", "慕容", "宇文",
        "长孙", "長孫", "司徒", "司空", "南宫", "南宮", "端木", "百里", "呼延",
        "轩辕", "軒轅", "独孤", "獨孤", "太史", "申屠", "公羊", "仲孙", "仲孫",
        "闻人", "聞人", "赫连", "赫連", "澹台", "澹臺", "宗政", "濮阳", "濮陽"
    )

    // Top ~350 Chinese single-character surnames (Simplified + Traditional) covering >99% of Chinese names.
    private val singleSurnames: Set<Char> = (
        "王李张張刘劉陈陳杨楊黄黃赵趙吴吳周徐孙孫马馬朱胡郭何高林罗羅郑鄭梁谢謝宋唐许許韩韓冯馮邓鄧曹彭曾肖萧蕭" +
            "田董袁潘于蒋蔣蔡余杜叶葉程苏蘇魏吕呂丁任沈姚卢盧姜崔钟鍾谭譚陆陸汪范金石廖贾賈夏韦韋付傅方白邹鄒孟熊" +
            "秦邱江尹薛闫閆段雷侯龙龍史陶黎贺賀顾顧毛郝龚龔邵万萬钱錢严嚴覃武戴莫孔向汤湯温溫康施文牛樊葛邢安齐齊" +
            "易乔喬伍庞龐颜顏倪庄莊聂聶章鲁魯岳翟殷詹申欧歐耿关關兰蘭焦俞左柳甘祝包宁寧尚符舒阮柯纪紀梅童凌毕畢单單" +
            "季裴霍涂成苗谷盛曲翁冉骆駱蓝藍路游辛靳管柴蒙鲍鮑华華祁蒲房滕屈饶饒解牟艾尤阳陽时時穆农農司卓古吉缪繆" +
            "简簡车車项項连連芦蘆麦麥褚娄婁窦竇戚岑景党黨宫宮费費卜冷晏席卫衛米柏宗瞿桂全佟应應臧闵閔苟邬鄔边邊扈" +
            "燕冀浦尚农溫别別庄莊晏柴瞿阎閻充慕连連茹习習宦艾鱼魚容向古易慎戈廖庾终終暨居衡步都耿满滿弘匡国國文寇" +
            "广廣禄祿阙闕东東欧歐殳沃利蔚越夔隆师師巩鞏厍厙聂聶晁勾敖融冷訾辛阚闞那简簡饶饒空曾毋沙乜养養鞠须須丰豐" +
            "巢关關蒯相查后後荆荊红紅游竺权權逯盖蓋益桓公晋晉楚闫閆法汝鄢涂钦欽归歸海岳帅帥缑緱亢况郈有琴商牟佘佴" +
            "伯赏賞墨哈谯譙笪年爱愛阳陽佟言福百家"
        ).toSet()

    // Compact Pinyin table for high-frequency Chinese surname & given-name characters (Simplified + Traditional).
    private val charPinyin: Map<Char, String> = buildMap {
        fun add(py: String, chars: String) {
            for (c in chars) putIfAbsent(c, py)
        }
        add("ai", "艾爱愛霭靄")
        add("an", "安岸按")
        add("ao", "敖傲奥奧")
        add("ba", "巴八")
        add("bai", "白柏百")
        add("ban", "班")
        add("bang", "邦")
        add("bao", "包鲍鮑宝寶保")
        add("bei", "北贝貝倍")
        add("ben", "本")
        add("bi", "毕畢碧")
        add("bian", "边邊")
        add("biao", "标標彪")
        add("bin", "彬斌宾賓滨濱")
        add("bing", "冰兵秉炳")
        add("bo", "博波伯柏搏渤")
        add("bu", "卜步布")
        add("cai", "蔡才彩财財")
        add("can", "灿燦")
        add("cang", "苍蒼")
        add("cao", "曹草")
        add("cen", "岑")
        add("chai", "柴")
        add("chan", "禅禪蝉蟬")
        add("chang", "常昌长長畅暢")
        add("chao", "超朝晁潮")
        add("che", "车車")
        add("chen", "陈陳晨辰沉尘塵宸琛")
        add("cheng", "程成诚誠城承澄呈")
        add("chi", "池驰馳迟遲")
        add("chong", "崇冲沖")
        add("chu", "楚初褚储儲")
        add("chuan", "川传傳")
        add("chun", "春纯純醇")
        add("ci", "慈词詞")
        add("cong", "聪聰丛叢")
        add("cui", "崔翠")
        add("da", "达達大")
        add("dai", "戴代黛")
        add("dan", "丹单單旦")
        add("dang", "党黨")
        add("dao", "道")
        add("de", "德")
        add("deng", "邓鄧登")
        add("di", "迪笛狄")
        add("dian", "典")
        add("diao", "刁")
        add("die", "蝶")
        add("ding", "丁定鼎")
        add("dong", "董东東冬栋棟")
        add("dou", "窦竇")
        add("du", "杜都独獨")
        add("duan", "段端")
        add("dun", "敦")
        add("duo", "多铎鐸")
        add("en", "恩")
        add("er", "尔爾")
        add("fa", "发發法")
        add("fan", "范樊凡帆繁")
        add("fang", "方芳访訪")
        add("fei", "费費飞飛菲霏绯緋")
        add("fen", "芬")
        add("feng", "冯馮峰锋鋒风風丰豐凤鳳枫楓")
        add("fu", "付傅符福富复復芙")
        add("gai", "盖蓋")
        add("gan", "甘干")
        add("gang", "刚剛钢鋼")
        add("gao", "高")
        add("ge", "葛戈格歌")
        add("geng", "耿")
        add("gong", "龚龔宫宮公功恭")
        add("gou", "苟勾")
        add("gu", "顾顧古谷固")
        add("guan", "关關管冠观觀")
        add("guang", "光广廣")
        add("gui", "桂贵貴归歸")
        add("guo", "郭国國果")
        add("hai", "海")
        add("han", "韩韓涵寒汉漢翰")
        add("hang", "航")
        add("hao", "郝浩豪昊皓好")
        add("he", "何贺賀和河荷赫鹤鶴禾")
        add("heng", "恒衡")
        add("hong", "洪红紅宏鸿鴻弘虹")
        add("hou", "侯后後厚")
        add("hu", "胡虎湖")
        add("hua", "华華花桦樺骅驊")
        add("huai", "怀懷")
        add("huan", "欢歡焕煥桓")
        add("huang", "黄黃皇煌凰")
        add("hui", "惠慧辉輝晖暉卉")
        add("ji", "纪紀季吉冀继繼济濟霁霽")
        add("jia", "贾賈家佳嘉加")
        add("jian", "建健简簡坚堅剑劍鉴鑒")
        add("jiang", "姜蒋蔣江")
        add("jiao", "焦娇嬌")
        add("jie", "杰傑洁潔捷")
        add("jin", "金靳进進锦錦瑾津劲勁")
        add("jing", "静靜景京晶精敬靖")
        add("jiu", "久")
        add("ju", "鞠菊居")
        add("juan", "娟")
        add("jun", "军軍俊骏駿君钧鈞峻")
        add("kai", "凯凱开開楷锴鍇")
        add("kan", "阚闞")
        add("kang", "康")
        add("ke", "柯可科克")
        add("kong", "孔空")
        add("kou", "寇")
        add("kuai", "蒯")
        add("kuan", "宽寬")
        add("kuang", "匡")
        add("kui", "奎魁")
        add("kun", "昆坤")
        add("lai", "赖賴来來")
        add("lan", "兰蘭蓝藍岚嵐澜瀾")
        add("lang", "朗浪")
        add("lao", "劳勞")
        add("le", "乐樂")
        add("lei", "雷磊蕾")
        add("leng", "冷")
        add("li", "李黎丽麗力立理礼禮利莉励勵")
        add("lian", "连連莲蓮廉")
        add("liang", "梁亮良")
        add("liao", "廖")
        add("lin", "林琳霖麟")
        add("ling", "凌灵靈玲龄齡岭嶺")
        add("liu", "刘劉柳")
        add("long", "龙龍隆")
        add("lou", "娄婁")
        add("lu", "卢盧陆陸路鲁魯露璐禄祿鹿")
        add("lv", "吕呂绿綠")
        add("luan", "栾欒")
        add("lun", "伦倫")
        add("luo", "罗羅骆駱洛")
        add("ma", "马馬")
        add("mai", "麦麥")
        add("man", "满滿曼")
        add("mao", "毛茂")
        add("mei", "梅美眉玫")
        add("meng", "孟蒙梦夢萌")
        add("mi", "米")
        add("mian", "绵綿")
        add("miao", "苗妙")
        add("min", "敏民闵閔")
        add("ming", "明铭銘名茗")
        add("mo", "莫墨茉")
        add("mou", "牟")
        add("mu", "穆木慕牧")
        add("na", "娜那")
        add("nan", "南楠")
        add("ni", "倪霓")
        add("nian", "年念")
        add("nie", "聂聶")
        add("ning", "宁寧凝")
        add("niu", "牛")
        add("nong", "农農")
        add("ou", "欧歐")
        add("pan", "潘攀")
        add("pang", "庞龐")
        add("pei", "裴佩沛")
        add("peng", "彭鹏鵬朋")
        add("pi", "皮")
        add("ping", "平萍")
        add("pu", "蒲浦朴樸")
        add("qi", "齐齊祁戚奇琪启啟祺")
        add("qian", "钱錢谦謙倩芊")
        add("qiang", "强強")
        add("qiao", "乔喬巧")
        add("qin", "秦钦欽琴勤亲親")
        add("qing", "清青庆慶晴卿")
        add("qiu", "邱秋求")
        add("qu", "曲屈瞿")
        add("quan", "全权權泉")
        add("que", "阙闕")
        add("ran", "冉然")
        add("rao", "饶饒")
        add("ren", "任仁")
        add("rong", "容荣榮融蓉榕")
        add("rou", "柔")
        add("ru", "茹如儒")
        add("ruan", "阮")
        add("rui", "瑞锐銳蕊")
        add("run", "润潤")
        add("ruo", "若")
        add("sa", "萨薩")
        add("san", "三")
        add("sang", "桑")
        add("sha", "沙莎")
        add("shan", "单單山珊善")
        add("shang", "尚商")
        add("shao", "邵少")
        add("she", "佘")
        add("shen", "沈申慎深")
        add("sheng", "盛生胜勝圣聖升晟")
        add("shi", "石史施时時师師诗詩实實世")
        add("shou", "寿壽")
        add("shu", "舒书書淑树樹")
        add("shuai", "帅帥")
        add("shuang", "双雙霜")
        add("shui", "水")
        add("shun", "顺順")
        add("shuo", "硕碩烁爍")
        add("si", "司思斯")
        add("song", "宋松嵩")
        add("su", "苏蘇素")
        add("sun", "孙孫")
        add("suo", "索")
        add("tai", "太泰")
        add("tan", "谭譚谈談")
        add("tang", "唐汤湯堂")
        add("tao", "陶涛濤桃")
        add("teng", "滕腾騰")
        add("tian", "田天甜")
        add("ting", "婷廷霆")
        add("tong", "童佟彤通桐")
        add("tu", "涂")
        add("wan", "万萬婉")
        add("wang", "王汪旺望")
        add("wei", "魏韦韋卫衛伟偉维維微薇威巍炜煒")
        add("wen", "文温溫闻聞稳穩")
        add("weng", "翁")
        add("wu", "吴吳武伍乌烏邬鄔")
        add("xi", "席习習希溪曦熙西喜禧")
        add("xia", "夏霞")
        add("xian", "贤賢仙显顯娴嫻")
        add("xiang", "向项項祥翔香")
        add("xiao", "肖萧蕭小晓曉潇瀟筱")
        add("xie", "谢謝解")
        add("xin", "辛新欣心信鑫昕馨")
        add("xing", "邢星兴興行")
        add("xiong", "熊雄")
        add("xiu", "秀修")
        add("xu", "徐许許旭续續")
        add("xuan", "轩軒宣萱璇玄")
        add("xue", "薛雪学學")
        add("xun", "勋勳薰")
        add("ya", "雅亚亞")
        add("yan", "严嚴颜顏闫閆燕晏彦彥岩艳艷炎研言")
        add("yang", "杨楊阳陽洋养養扬揚")
        add("yao", "姚瑶瑤耀")
        add("ye", "叶葉业業")
        add("yi", "易伊一义義艺藝怡仪儀毅意翼熠")
        add("yin", "尹殷银銀音")
        add("ying", "英影颖穎盈莹瑩映")
        add("yong", "勇永泳")
        add("you", "尤游友优優悠")
        add("yu", "于余俞郁宇雨玉羽育语語瑜钰鈺昱")
        add("yuan", "袁远遠元圆圓源渊淵苑")
        add("yue", "岳月悦越")
        add("yun", "云雲芸韵韻")
        add("zang", "臧")
        add("zeng", "曾")
        add("zha", "查")
        add("zhai", "翟")
        add("zhan", "詹展")
        add("zhang", "张張章彰")
        add("zhao", "赵趙昭朝")
        add("zhe", "哲")
        add("zhen", "珍真振震桢楨")
        add("zheng", "郑鄭正政铮錚")
        add("zhi", "志智之芝治知")
        add("zhong", "钟鍾中忠仲")
        add("zhou", "周洲")
        add("zhu", "朱祝竹珠")
        add("zhuang", "庄莊壮壯")
        add("zhuo", "卓")
        add("zi", "子紫梓姿")
        add("zong", "宗")
        add("zou", "邹鄒")
        add("zu", "祖")
        add("zuo", "左")
    }

    fun isLikelyChineseSurname(cjkName: String): Boolean {
        val clean = cjkName.trim()
        if (clean.length !in 2..4) return false
        if (clean.length >= 3 && clean.substring(0, 2) in compoundSurnames) return true
        return clean[0] in singleSurnames
    }

    fun pinyinSyllables(cjkName: String): List<String>? {
        val clean = cjkName.filter { it in '\u3400'..'\u9fff' }
        if (clean.length !in 2..4) return null
        val syllables = ArrayList<String>(clean.length)
        var matched = 0
        for (c in clean) {
            val py = charPinyin[c]
            if (py != null) {
                syllables += py
                matched++
            } else {
                syllables += ""
            }
        }
        return if (matched >= 2) syllables else null
    }

    /**
     * Checks whether a Chinese name like "林小明" corroborates a personal email local-part
     * like "linxiaoming", "xiaoming.lin", "xmlin", "lin.xm", or "lxm".
     */
    fun matchesChineseEmail(cjkName: String, emailLocals: List<String>): Boolean {
        if (emailLocals.isEmpty()) return false
        val syllables = pinyinSyllables(cjkName) ?: return false
        val cleanLocals = emailLocals.map { it.lowercase(Locale.ROOT).filter(Char::isLetter) }
            .filter { it.length >= 3 }
        if (cleanLocals.isEmpty()) return false

        val known = syllables.filter(String::isNotEmpty)
        val full = syllables.joinToString("")
        val surname = syllables.firstOrNull().orEmpty()
        val givenSyllables = syllables.drop(1).filter(String::isNotEmpty)
        val given = givenSyllables.joinToString("")
        val givenInitials = givenSyllables.map { it.first() }.joinToString("")
        val allInitials = known.map { it.first() }.joinToString("")

        val patterns = buildList {
            if (full.length >= 4 && known.size == syllables.size) add(full)
            if (surname.isNotEmpty() && given.isNotEmpty()) {
                add(given + surname)
                if (surname.length >= 2 && givenInitials.isNotEmpty()) {
                    add(surname + givenInitials)
                    add(givenInitials + surname)
                }
            }
            if (allInitials.length >= 3 && known.size == syllables.size) add(allInitials)
            if (given.length >= 4) add(given)
        }.distinct()

        return cleanLocals.any { local ->
            patterns.any { pat ->
                if (pat.length <= 3) local == pat
                else pat in local
            }
        }
    }
}
