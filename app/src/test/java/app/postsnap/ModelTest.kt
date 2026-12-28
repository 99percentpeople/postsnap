package app.postsnap

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class ModelTest {
    @Test fun fieldPickerKeepsOtherLinesAvailableForManualAssignment() {
        val options = ContactOptions("Tel: +852 2345 6789\nlee @ example.org\nriverclub",
            "Mobile: +852-2345-6789\nhello@example.org")
        assertEquals(listOf("+852-2345-6789"),options.suggested(ContactType.PHONE).map { it.method.value })
        assertEquals(listOf("hello@example.org","lee@example.org"),options.suggested(ContactType.EMAIL).map { it.method.value })
        assertFalse(options.otherLines(ContactType.PHONE).any { "2345" in it.method.value })
        assertTrue(Suggestion(ContactMethod(ContactType.WECHAT,"riverclub"),"Front") in options.otherLines(ContactType.WECHAT))
    }

    @Test fun suggestRepeatedTypesAcrossBothSidesWithoutRepeatingValues() {
        val suggestions = ContactOptions(
            "lee@EXAMPLE.org\n+852-2345-6789\n+852 2345 6700\nwww.lee.org\n微信号：lee_sam",
            "Tel: +852 2345 6789\nlee@example.org / hello@example.net\nhttps://example.org\n地址：上海").suggestions
        val methods = suggestions.map { it.method }
        assertEquals(2,methods.count { it.type == ContactType.EMAIL })
        assertEquals(2,methods.count { it.type == ContactType.PHONE })
        assertEquals(2,methods.count { it.type == ContactType.WEBSITE })
        assertEquals(8,methods.size)
        assertEquals("Back",suggestions.first().source)
        assertEquals("Front",suggestions.last().source)
        assertTrue(ContactMethod(ContactType.WECHAT,"lee_sam") in methods)
        assertTrue(ContactMethod(ContactType.ADDRESS,"上海") in methods)
        assertEquals(methods,cleanMethods(methods + methods))
        assertEquals(listOf("sam@www.example.com"),contactsIn("sam@www.example.com"))
    }

    @Test fun oldFreeformLinesKeepTheirOriginalTextAndCanBeRetyped() {
        val text = "Address: 3 River Road\nring after five\nsam@example.org"
        val old = legacyMethods(text)
        assertEquals(text,old.joinToString("\n") { it.value })
        assertEquals(listOf(ContactType.ADDRESS,ContactType.OTHER,ContactType.EMAIL),old.map { it.type })
        val changed = old.last().copy(type = ContactType.OTHER)
        assertEquals(old + changed, cleanMethods(old + changed + changed.copy(value = " ")))
    }

    @Test fun rectifiedSizeFollowsPhysicalEdgesAcrossTiltsAndStreamSizes() {
        val optics = CameraOptics(6.0,8.0,6.0)
        assertEquals(1200.0,optics.pixels(1600,900),.01)
        assertEquals(1200.0,optics.pixels(900,1600),.01)
        for ((w,h) in listOf(900.0 to 500.0,540.0 to 810.0,740.0 to 525.0)) {
            for ((yaw,pitch) in listOf(.0 to .0,.68 to .0,.0 to .54,.56 to -.39)) {
                fun project(x: Double,y: Double): PointF {
                    val xx = x*kotlin.math.cos(yaw)+y*kotlin.math.sin(pitch)*kotlin.math.sin(yaw)
                    val yy = y*kotlin.math.cos(pitch)
                    val z = 1550-x*kotlin.math.sin(yaw)+y*kotlin.math.sin(pitch)*kotlin.math.cos(yaw)
                    return PointF((.5+1200*(xx+70)/z/1600).toFloat(),(.5+1200*(yy-28)/z/900).toFloat())
                }
                val q = Quad(listOf(project(-w/2,-h/2),project(w/2,-h/2),
                    project(w/2,h/2),project(-w/2,h/2)))
                for (size in listOf(1280,3840)) {
                    val (width,height) = CardGeometry.size(q,size,size*9/16,if (size == 1280) 480 else size,optics)
                    assertEquals("size=$size, yaw=$yaw pitch=$pitch",w/h,width.toDouble()/height,.006)
                    if (size == 1280) assertTrue(maxOf(width,height) <= 480)
                }
                if (pitch != 0.0 && yaw != 0.0) {
                    val (width,height) = CardGeometry.size(q,1600,900,1000,null)
                    assertEquals(w/h,width.toDouble()/height,.006)
                }
            }
        }
    }

    @Test fun cameraFillsAvailableWidthWithoutCropping() {
        val display = IntSize(1440,3200)
        assertEquals(IntSize(1440,2560), fitCamera(display,IntSize(1080,1920)))
        assertEquals(IntSize(1440,2560), fitCamera(display,IntSize(2160,3840)))
        assertEquals(IntSize(1920,1080), fitCamera(IntSize(2640,1080),IntSize(3840,2160)))
    }

    private val shape = Quad(listOf(PointF(.2f,.1f),PointF(.9f,.2f),PointF(.82f,.7f),PointF(.1f,.6f)))
    private val sig = Signature(ByteArray(432) { (it % 255).toByte() })

    @Test fun tapsUsePolygonNotBoundingBox() {
        assertTrue(shape.contains(PointF(.55f,.45f)))
        assertFalse(shape.contains(PointF(.11f,.11f)))
    }

    @Test fun rotatedCopiesHaveTheSameSignature() {
        val rotated = Signature(ByteArray(432) { i ->
            val x = i/3%12
            val y = i/36
            sig.bytes[((11-x)*12+y)*3+i%3]
        })
        assertEquals(0, sig.distance(rotated))
    }

    @Test fun printingCanVetoAnOtherwisePerfectMatch() {
        val a = PrintedText("Lee Sam\nOcean Trading\nAccounts\nlee@example.org\n+852 2345 6701")
        val b = PrintedText("Jane Li\nOcean Trading\nAccounts\njane@example.org\n+852 2345 6798")
        assertNull(a.score(b,1f))
        assertNull(a.score(PrintedText("Summer festival, admission free"),.98f))
        assertNotNull(a.score(PrintedText("LEE SAM\nOcean Trading\nAccounts\nlee @ example.org\n+852-2345-6701"),.85f))
        assertNull(PrintedText("").score(PrintedText(""),.75f))
    }

    @Test fun swappingPaleCardsInPlaceInvalidatesPreviousTrack() {
        fun signature(top: Int): Signature {
            val gray = ByteArray(48*48) { 240.toByte() }
            for (y in top..top+8 step 4) for (x in 6..31) gray[y*48+x] = 70
            return Signature(ByteArray(432) { 230.toByte() },CardPattern(gray))
        }
        val upper = listOf(Detection(shape,signature(7)))
        val lower = listOf(Detection(shape,signature(27)))
        val tracker = Tracker()
        tracker.update(upper)
        val old = tracker.update(upper).single()
        assertTrue(tracker.update(lower).isEmpty())
        assertNotEquals(old.id,tracker.update(lower).single().id)
        assertFalse(CardPattern(ByteArray(48*48) { 240.toByte() }).usable)
    }

    @Test fun trackerDropsReplacedAndMissingCards() {
        val tracker = Tracker()
        val original = listOf(Detection(shape, sig))
        assertTrue(tracker.update(original).isEmpty())
        val id = tracker.update(original).single().id
        assertEquals(id, tracker.update(original).single().id)
        val second = listOf(Detection(shape, Signature(ByteArray(432))))
        assertTrue(tracker.update(second).isEmpty())
        val other = tracker.update(second).single().id
        assertNotEquals(id, other)
        tracker.update(emptyList())
        assertTrue(tracker.update(second).isEmpty())
        assertNotEquals(other, tracker.update(second).single().id)
    }

    @Test fun tagIntersectionAndSearchUseReviewedText() {
        val tags = cleanTags(listOf("  Sea  view ", "SEA view", "香港", "   "))
        assertEquals(listOf("Sea view","香港"), tags)
        val card = Card(1L,0,Side("front"),Side("back","Wrong","Café"),sig,
            methods=legacyMethods("+852 1234-5678"),tags=tags)
        assertTrue(card.matches("CAFÉ",listOf("香港", "Sea view")))
        assertTrue(card.matches("8521234",listOf("香港")))
        assertFalse(card.matches("wrong",emptyList()))
        assertFalse(card.matches("Sea",listOf("Missing")))
    }

    @Test fun contactSuggestionsDoNotIncludeShortNumbers() {
        assertEquals(listOf("sam@example.com", "+852 1234 5678"),
            contactsIn("2026\nsam@example.com\n+852 1234 5678"))
    }

    @Test fun contactsUseBothSidesAndNormalizeOcrPunctuation() {
        val draft = contactDraft("寄件人：林小明\nSam ＠ example ． org\n电话：＋８５２ 1234 5678",
            "SAM@example.org\n+852-1234-5678\nhttps : // example.org/me")
        assertEquals("林小明", draft.name)
        assertEquals(listOf("Sam@example.org","+852 1234 5678","https://example.org/me"),draft.fields)
    }

    @Test fun avoidDatesUnrelatedNumbersAndRecipients() {
        val draft = contactDraft("To: Mary Jones\n2026-12-15\n123\n45678\nOrder: 12345678\nFax: +852 1234 5678")
        assertFalse(draft.available)
        assertEquals("Sam Lee",contactDraft("Sender: Sam Lee").name)
        assertEquals("",contactDraft("Sam Lee\nAcme Company").name)
    }

    @Test fun recoveryRequiresMatchingContentAndExpires() {
        val tracker = Tracker()
        val card = Detection(shape,sig)
        tracker.update(listOf(card))
        val original = tracker.update(listOf(card)).single()
        repeat(4) {
            assertEquals(original.id,tracker.update(emptyList()) { card }.single().id)
        }
        assertTrue(tracker.update(emptyList()) { card }.isEmpty())
        tracker.update(listOf(card))
        tracker.update(listOf(card))
        assertTrue(tracker.update(emptyList()) { Detection(shape,Signature(ByteArray(432))) }.isEmpty())
    }

    @Test fun stationaryEdgesRejectSmallNoiseAndOneFrameOutliersButFollowMotion() {
        val tracker = Tracker()
        val base = Detection(shape,sig)
        fun frame(dx: Float) = Detection(Quad(shape.points.map { PointF(it.x + dx,it.y) }),sig)
        tracker.update(listOf(base))
        val id = tracker.update(listOf(base)).single().id
        repeat(10) {
            val target = tracker.update(listOf(frame(if (it%2 == 0) .001f else -.001f))).single()
            assertEquals(shape.left,target.quad.left,.0001f)
        }
        val jump = Detection(Quad(shape.points.mapIndexed { i,p ->
            if (i < 2) p.copy(y=p.y-.07f) else p
        }),sig)
        val stable = tracker.update(listOf(jump)) { base }.single()
        assertEquals(id,stable.id)
        assertEquals(shape,stable.quad)
        val moved = tracker.update(listOf(frame(.055f))).single()
        assertEquals(shape.left+.055f,moved.quad.left,.0001f)
        assertEquals(id,moved.id)
    }

    @Test fun signatureEqualityAndExtendedCardFieldsSearchCleanly() {
        val a = Signature(ByteArray(432) { (it % 251).toByte() })
        val b = Signature(ByteArray(432) { (it % 251).toByte() })
        val c = Signature(ByteArray(432) { 7 })
        assertEquals(a, b)
        assertEquals(a.hashCode(), b.hashCode())
        assertNotEquals(a, c)
        val card = Card(
            id = 5L, created = 0, front = Side("f.jpg"), back = null, signature = a,
            name = "Alice Chen", company = "Nori Studio", notes = "Met at Kyoto market"
        )
        assertTrue(card.matches("nori", emptyList()))
        assertTrue(card.matches("kyoto", emptyList()))
        assertEquals("Postcard #5", card.autoLabel)
    }

    @Test fun domainParserIgnoresTitlesAndSegmentsSplitCleanly() {
        assertEquals(ContactType.OTHER, parseMethod("Dr.Smith").type)
        assertEquals(ContactType.OTHER, parseMethod("Mt.Fuji").type)
        assertEquals(ContactType.WEBSITE, parseMethod("example.org").type)
        assertEquals(ContactMethod(ContactType.WECHAT, "sam_tw"), parseMethod("微信號：sam_tw"))
        val segments = textSegments("From: Alice Chen · Studio Nori / hello@nori.art")
        assertTrue("Alice Chen" in segments)
        assertTrue("Studio Nori" in segments)
        assertTrue("hello@nori.art" in segments)
    }

    @Test fun orderTextBoxesKeepsTwoColumnsAndTiltedRowsReadable() {
        val twoColumn = listOf(
            TextBox("Addr Line 1", left = 620, top = 110, right = 940, bottom = 150),
            TextBox("Msg Line 1", left = 60, top = 100, right = 420, bottom = 140),
            TextBox("Addr Line 2", left = 620, top = 180, right = 940, bottom = 220),
            TextBox("Msg Line 2", left = 60, top = 175, right = 420, bottom = 215)
        )
        assertEquals(
            listOf("Msg Line 1", "Msg Line 2", "Addr Line 1", "Addr Line 2"),
            orderTextBoxes(twoColumn, pageWidth = 1000).map { it.text }
        )
        val tiltedRow = listOf(
            TextBox("Right", left = 300, top = 96, right = 450, bottom = 136),
            TextBox("Left", left = 60, top = 100, right = 220, bottom = 140)
        )
        assertEquals(
            listOf("Left", "Right"),
            orderTextBoxes(tiltedRow, pageWidth = 600).map { it.text }
        )
    }

    @Test fun socialAccountsParseUrlsAndStayDistinctAcrossPlatforms() {
        val ig = parseMethod("Instagram: @nori.art")
        assertEquals("Instagram", ig.platform)
        assertEquals("@nori.art", ig.value)
        assertEquals("https://instagram.com/nori.art", socialProfileUrl(ig))

        val tg = socialMethodFor("Telegram", "@nori.art")
        assertEquals("https://t.me/nori.art", socialProfileUrl(tg))
        assertNotEquals(ig.key, tg.key)
        assertEquals(2, cleanMethods(listOf(ig, tg)).size)

        val xhs = parseMethod("小红书：nori_red")
        assertEquals("Xiaohongshu", xhs.platform)
        assertEquals("nori_red", xhs.value)
        assertNull(socialProfileUrl(xhs))

        val wx = socialMethodFor("WeChat", "sam_wx")
        assertEquals(ContactType.WECHAT, wx.type)
        assertNull(socialProfileUrl(wx))

        val card = Card(1L, 0, Side("f.jpg"), null, sig, methods = listOf(ig, wx))
        assertTrue(card.matches("instagram", emptyList()))
        assertTrue(card.matches("nori.art", emptyList()))

        // Fax and Website are split out of socialPresets; Facebook and other major platforms are present.
        val presetLabels = socialPresets.map { it.label }
        assertEquals(presetLabels.distinct().size, presetLabels.size)
        assertFalse("Fax" in presetLabels)
        assertFalse("Website" in presetLabels)
        assertTrue("Facebook" in presetLabels)
        assertTrue("TikTok" in presetLabels)
        assertTrue("Threads" in presetLabels)
        assertTrue("Douyin" in presetLabels)
        assertTrue("Weibo" in presetLabels)
        assertTrue("Discord" in presetLabels)
        assertTrue("Bluesky" in presetLabels)
        assertTrue("Pinterest" in presetLabels)
        assertTrue("Reddit" in presetLabels)
        assertTrue("Snapchat" in presetLabels)
        assertTrue("Messenger" in presetLabels)
        assertTrue("KakaoTalk" in presetLabels)
        assertTrue("Signal" in presetLabels)
        assertTrue("Behance" in presetLabels)
        assertTrue("Dribbble" in presetLabels)
        assertTrue("Pixiv" in presetLabels)

        // Facebook aliases, URLs, bare domains, and profile.php links
        val fbColon = parseMethod("FB: noristudio")
        assertEquals("Facebook", fbColon.platform)
        assertEquals("noristudio", fbColon.value)
        assertEquals("https://facebook.com/noristudio", socialProfileUrl(fbColon))

        val fbZh = parseMethod("脸书：@nori.art")
        assertEquals("Facebook", fbZh.platform)
        assertEquals("https://facebook.com/nori.art", socialProfileUrl(fbZh))

        val fbSpace = parseMethod("Facebook noripress")
        assertEquals("Facebook", fbSpace.platform)
        assertEquals("noripress", fbSpace.value)

        val fbUrl = parseMethod("https://www.facebook.com/nori.studio")
        assertEquals("Facebook", fbUrl.platform)
        assertEquals("nori.studio", fbUrl.value)
        assertEquals("https://facebook.com/nori.studio", socialProfileUrl(fbUrl))

        val fbShort = parseMethod("https://fb.me/noristudio")
        assertEquals("Facebook", fbShort.platform)
        assertEquals("noristudio", fbShort.value)

        val fbProfileId = parseMethod("https://m.facebook.com/profile.php?id=1000123456")
        assertEquals("Facebook", fbProfileId.platform)
        assertEquals("https://m.facebook.com/profile.php?id=1000123456", socialProfileUrl(fbProfileId))

        val fbBare = socialMethodFor("fb", "facebook.com/nori.studio")
        assertEquals("Facebook", fbBare.platform)
        assertEquals("https://facebook.com/nori.studio", socialProfileUrl(fbBare))

        // Messenger, TikTok, Threads, Weibo, Bilibili, Discord, Bluesky, Pinterest, Reddit, Snapchat, KakaoTalk, Signal, Behance, Dribbble, Pixiv
        val messenger = parseMethod("https://m.me/noristudio")
        assertEquals("Messenger", messenger.platform)
        assertEquals("noristudio", messenger.value)
        assertEquals("https://m.me/noristudio", socialProfileUrl(messenger))

        val tiktok = parseMethod("https://www.tiktok.com/@nori.art")
        assertEquals("TikTok", tiktok.platform)
        assertEquals("@nori.art", tiktok.value)
        assertEquals("https://tiktok.com/@nori.art", socialProfileUrl(tiktok))

        val threads = parseMethod("https://threads.com/@nori.art")
        assertEquals("Threads", threads.platform)
        assertEquals("@nori.art", threads.value)
        assertEquals("https://threads.net/@nori.art", socialProfileUrl(threads))

        val weiboUid = socialMethodFor("微博", "1234567890")
        assertEquals("Weibo", weiboUid.platform)
        assertEquals("https://weibo.com/u/1234567890", socialProfileUrl(weiboUid))

        val biliUid = socialMethodFor("Bilibili", "4321098")
        assertEquals("https://space.bilibili.com/4321098", socialProfileUrl(biliUid))

        val discord = parseMethod("https://discord.gg/postsnap")
        assertEquals("Discord", discord.platform)
        assertEquals("https://discord.gg/postsnap", socialProfileUrl(discord))
        val discordBare = socialMethodFor("Discord", "discord.gg/postsnap")
        assertEquals("https://discord.gg/postsnap", socialProfileUrl(discordBare))

        val pinterest = parseMethod("https://pinterest.com/noristudio")
        assertEquals("Pinterest", pinterest.platform)
        assertEquals("noristudio", pinterest.value)
        assertEquals("https://pinterest.com/noristudio", socialProfileUrl(pinterest))

        val reddit = parseMethod("https://reddit.com/u/nori_art")
        assertEquals("Reddit", reddit.platform)
        assertEquals("u/nori_art", reddit.value)
        assertEquals("https://reddit.com/u/nori_art", socialProfileUrl(reddit))

        val snap = parseMethod("https://snapchat.com/add/nori_snap")
        assertEquals("Snapchat", snap.platform)
        assertEquals("nori_snap", snap.value)
        assertEquals("https://snapchat.com/add/nori_snap", socialProfileUrl(snap))

        val kakao = parseMethod("https://open.kakao.com/o/sAbCdEf")
        assertEquals("KakaoTalk", kakao.platform)
        assertEquals("https://open.kakao.com/o/sAbCdEf", socialProfileUrl(kakao))

        val signal = parseMethod("https://signal.me/#eu/abc123XYZ")
        assertEquals("Signal", signal.platform)
        assertEquals("https://signal.me/#eu/abc123XYZ", socialProfileUrl(signal))

        val behance = parseMethod("https://www.behance.net/noristudio")
        assertEquals("Behance", behance.platform)
        assertEquals("https://behance.net/noristudio", socialProfileUrl(behance))

        val dribbble = parseMethod("https://dribbble.com/noristudio")
        assertEquals("Dribbble", dribbble.platform)
        assertEquals("https://dribbble.com/noristudio", socialProfileUrl(dribbble))

        val pixiv = parseMethod("https://www.pixiv.net/en/users/987654")
        assertEquals("Pixiv", pixiv.platform)
        assertEquals("987654", pixiv.value)
        assertEquals("https://pixiv.net/users/987654", socialProfileUrl(pixiv))

        val liCompany = parseMethod("https://www.linkedin.com/company/nori-studio")
        assertEquals("LinkedIn", liCompany.platform)
        assertEquals("company/nori-studio", liCompany.value)
        assertEquals("https://linkedin.com/company/nori-studio", socialProfileUrl(liCompany))

        // Compound OCR line with Instagram + Facebook splits cleanly into two social suggestions
        val multiSocial = ContactOptions("IG: @nori.art  FB: noristudio\nWeb: nori.art  TikTok: @nori", "")
        assertTrue(multiSocial.suggestions.any { it.method.platform == "Instagram" && it.method.value == "@nori.art" })
        assertTrue(multiSocial.suggestions.any { it.method.platform == "Facebook" && it.method.value == "noristudio" })
        assertTrue(multiSocial.suggestions.any { it.method.type == ContactType.WEBSITE && it.method.value == "nori.art" })
        assertTrue(multiSocial.suggestions.any { it.method.platform == "TikTok" && it.method.value == "@nori" })
    }

    @Test fun tokenizeLineKeepsUrlsIntactAndSeparatesInlineLabels() {
        assertEquals(
            listOf(InlineToken("Name:", false), InlineToken("Lee Sam", true)),
            tokenizeLine("Name: Lee Sam")
        )
        assertEquals(
            listOf(
                InlineToken("From:", false),
                InlineToken("Alice Chen", true),
                InlineToken("·", false),
                InlineToken("Studio Nori", true),
                InlineToken("/", false),
                InlineToken("https://nori.art/me", true)
            ),
            tokenizeLine("From: Alice Chen · Studio Nori / https://nori.art/me")
        )
        assertEquals(
            listOf(
                InlineToken("微信：", false),
                InlineToken("sam_chen", true),
                InlineToken("手机：", false),
                InlineToken("13800138000", true)
            ),
            tokenizeLine("微信：sam_chen  手机：13800138000")
        )
    }

    @Test fun cropQuadRotationAndConvexityValidation() {
        val original = Quad(listOf(PointF(0.1f, 0.2f), PointF(0.85f, 0.15f), PointF(0.9f, 0.8f), PointF(0.15f, 0.85f)))
        assertTrue(isValidConvexQuad(original.points))
        // Four 90-degree clockwise rotations return cleanly to the original quad
        var rotated = original
        repeat(4) {
            rotated = rotateQuadCw(rotated)
            assertTrue(isValidConvexQuad(rotated.points))
        }
        original.points.zip(rotated.points).forEach { (a, b) ->
            assertEquals(a.x, b.x, 1e-4f)
            assertEquals(a.y, b.y, 1e-4f)
        }
        // Bow-tie / self-intersecting quad must be rejected
        val bowtie = listOf(PointF(0.1f, 0.1f), PointF(0.9f, 0.9f), PointF(0.9f, 0.1f), PointF(0.1f, 0.9f))
        assertFalse(isValidConvexQuad(bowtie))
        // Collapsed sliver quad must be rejected
        val sliver = listOf(PointF(0.2f, 0.2f), PointF(0.22f, 0.2f), PointF(0.22f, 0.8f), PointF(0.2f, 0.8f))
        assertFalse(isValidConvexQuad(sliver))
    }

    @Test fun rectifiedSizeStaysStableUnderCornerNoiseAndSingleAxisTilt() {
        val optics = CameraOptics(6.8, 9.8, 7.35, calibratedFocalRatio = 0.76)
        // Flat 3:2 card with 12px noisy jitter on one corner must NOT stretch/squash wildly!
        val noisyFlat = Quad(
            listOf(
                PointF(0.20f, 0.25f),
                PointF(0.80f + 12f / 1600f, 0.25f - 10f / 900f),
                PointF(0.80f, 0.72f),
                PointF(0.20f, 0.72f)
            )
        )
        val expectedFlat = (0.60 * 1600) / (0.47 * 900)
        val (nw, nh) = CardGeometry.size(noisyFlat, 1600, 900, 1280, optics)
        assertEquals(expectedFlat, nw.toDouble() / nh, expectedFlat * 0.08)

        // Single-axis desk tilt (pitch = 0.48, yaw = 0.0) on an imported photo (optics = null)
        // should recover much closer to true 1.5 ratio than raw foreshortened geometry.
        val w = 750.0; val h = 500.0; val pitch = 0.48
        fun proj(x: Double, y: Double): PointF {
            val yy = y * kotlin.math.cos(pitch)
            val z = 1400.0 + y * kotlin.math.sin(pitch)
            return PointF((0.5 + 1280.0 * x / z / 1600.0).toFloat(), (0.5 + 1280.0 * yy / z / 900.0).toFloat())
        }
        val tilted = Quad(listOf(proj(-w / 2, -h / 2), proj(w / 2, -h / 2), proj(w / 2, h / 2), proj(-w / 2, h / 2)))
        val (tw, th) = CardGeometry.size(tilted, 1600, 900, 1280, null)
        assertEquals(1.5, tw.toDouble() / th, 0.06)

        // Forced ratio preset overrides cleanly while preserving portrait/landscape orientation
        val (fw, fh) = CardGeometry.size(noisyFlat, 1600, 900, 1200, null, forcedRatio = 1.4142)
        assertEquals(1.4142, fw.toDouble() / fh, 0.01)
    }

    @Test fun exportFilenamesCsvAndJsonBackupFormatting() {
        val used = mutableSetOf<String>()
        val stem = safeExportStem("Kyoto / 清水寺: \"Autumn\"?", 1700000000000L, 1)
        assertFalse('/' in stem || ':' in stem || '"' in stem || '?' in stem)
        assertTrue("清水寺" in stem)
        val first = allocateExportFileName(stem, "_front", "jpg", used)
        val second = allocateExportFileName(stem, "_front", "jpg", used)
        assertNotEquals(first.lowercase(), second.lowercase())
        assertTrue(second.endsWith("_front_2.jpg"))

        val card = Card(
            id = 7L,
            created = 1700000000000L,
            front = Side("f.jpg", raw = "Line 1, \"quoted\"\nLine 2", correction = "Edited, \"text\"", state = "ready", aspect = 1.5f),
            back = Side("b.jpg", raw = "Back note", correction = null, state = "ready", aspect = 1.5f),
            signature = Signature(ByteArray(432)),
            title = "Kyoto, Japan",
            name = "Aiko",
            role = "Creative Director",
            department = "Print Lab",
            company = "Nori Studio",
            notes = "Met at \"Art Fair\"",
            methods = listOf(
                ContactMethod(ContactType.PHONE, "+81 90-1234-5678"),
                ContactMethod(ContactType.EMAIL, "aiko@example.org"),
                ContactMethod(ContactType.OTHER, "@aiko.art", label = "Instagram"),
                ContactMethod(ContactType.ADDRESS, "12 River St, Kyoto")
            ),
            tags = listOf("Japan", "Favorites")
        )
        val paths = mapOf("f.jpg" to "images/kyoto_front.jpg", "b.jpg" to "images/kyoto_back.jpg")
        val csv = buildBackupCsv(listOf(card), paths)
        assertTrue(csv.startsWith("\uFEFFTitle,Name,Job Title,Department,Company,Phone,Email,Social,Address,Tags,Notes,Created,Front Image,Back Image\r\n"))
        assertTrue("Creative Director" in csv)
        assertTrue("Print Lab" in csv)
        assertTrue("\"Kyoto, Japan\"" in csv)
        assertTrue("Instagram: @aiko.art" in csv)
        assertTrue("images/kyoto_front.jpg" in csv)
        assertTrue("images/kyoto_back.jpg" in csv)
        // Auto-recognized OCR text must NOT be exported to CSV
        assertFalse("Front Text" in csv)
        assertFalse("Back Text" in csv)
        assertFalse("Line 1" in csv)
        assertFalse("Edited" in csv)
        assertFalse("Back note" in csv)

        val json = buildBackupJson(listOf(card), paths, exportedAt = 1700000005000L)
        assertTrue("\"version\": 1" in json)
        assertTrue("\"title\": \"Kyoto, Japan\"" in json)
        assertTrue("\"role\": \"Creative Director\"" in json)
        assertTrue("\"department\": \"Print Lab\"" in json)
        assertTrue("\"label\": \"Instagram\"" in json)
        assertTrue("\"file\": \"images/kyoto_front.jpg\"" in json)
        assertTrue("\"file\": \"images/kyoto_back.jpg\"" in json)
        // Auto-recognized OCR fields must NOT be exported to JSON
        assertFalse("\"raw\"" in json)
        assertFalse("\"correction\"" in json)
        assertFalse("\"state\"" in json)
        assertFalse("Back note" in json)

        // Duplicate detection matches key fields even when local card has OCR raw text
        assertTrue(
            isDuplicateOfExisting(
                existing = listOf(card),
                created = 1700000000000L,
                title = "Kyoto, Japan",
                name = "Aiko",
                role = "Creative Director",
                department = "Print Lab",
                company = "Nori Studio",
                notes = "Met at \"Art Fair\"",
                hasBack = true
            )
        )
        assertFalse(
            isDuplicateOfExisting(
                existing = listOf(card),
                created = 1700000000000L,
                title = "Kyoto, Japan",
                name = "Aiko",
                role = "Creative Director",
                department = "Print Lab",
                company = "Other Studio",
                notes = "Met at \"Art Fair\"",
                hasBack = true
            )
        )
    }

    @Test fun cardFieldFiltersSupportMultiFieldAndWithinFieldOrAndSerialization() {
        val c1 = Card(
            id = 1L, created = 1L, front = Side("1.jpg"), back = null, signature = sig,
            name = "Aiko", role = "Designer", department = "Brand", company = "Nori Studio",
            methods = listOf(
                ContactMethod(ContactType.OTHER, "+81 90-1", label = "WhatsApp"),
                ContactMethod(ContactType.OTHER, "@aiko", label = "X"),
                ContactMethod(ContactType.ADDRESS, "Shibuya, Tokyo")
            ),
            tags = listOf("Japan")
        )
        val c2 = Card(
            id = 2L, created = 2L, front = Side("2.jpg"), back = null, signature = sig,
            name = "Lin", role = "Engineer", department = "Core", company = "Acme Labs",
            methods = listOf(
                ContactMethod(ContactType.OTHER, "lin_red", label = "Xiaohongshu"),
                ContactMethod(ContactType.ADDRESS, "Haidian, Beijing")
            ),
            tags = listOf("China")
        )
        val c3 = Card(
            id = 3L, created = 3L, front = Side("3.jpg"), back = null, signature = sig,
            name = "Ken", role = "Designer", department = "Print", company = "Nori Studio",
            methods = listOf(ContactMethod(ContactType.EMAIL, "ken@nori.art")),
            tags = listOf("Japan")
        )
        val all = listOf(c1, c2, c3)

        // Filter by Company (Org) using partial substring ("Nori") & multi-keyword substring ("No Stu")
        val orgSub = CardFilter(FilterField.COMPANY, "nori")
        assertEquals(listOf(1L, 3L), all.filter { it.matches("", emptyList(), listOf(orgSub)) }.map { it.id })
        val orgMulti = CardFilter(FilterField.COMPANY, "Nori Stu")
        assertEquals(listOf(1L, 3L), all.filter { it.matches("", emptyList(), listOf(orgMulti)) }.map { it.id })

        // Multiple values in the SAME field use OR (Nori OR Acme -> all 3)
        val orgAcme = CardFilter(FilterField.COMPANY, "Acme")
        assertEquals(listOf(1L, 2L, 3L), all.filter { it.matches("", emptyList(), listOf(orgSub, orgAcme)) }.map { it.id })

        // Filters across DIFFERENT fields use AND (Company contains Nori AND Department contains Bra -> only c1)
        val deptBrand = CardFilter(FilterField.DEPARTMENT, "Bra")
        assertEquals(listOf(1L), all.filter { it.matches("", emptyList(), listOf(orgSub, deptBrand)) }.map { it.id })

        // Contact filter matches both platform and value by substring (including short substrings like "wh" / "81" / "nori")
        assertEquals(listOf(1L), all.filter { it.matches("", emptyList(), listOf(CardFilter(FilterField.PLATFORM, "wh"))) }.map { it.id })
        assertEquals(listOf(1L), all.filter { it.matches("", emptyList(), listOf(CardFilter(FilterField.PLATFORM, "81 90"))) }.map { it.id })
        assertEquals(listOf(3L), all.filter { it.matches("", emptyList(), listOf(CardFilter(FilterField.PLATFORM, "nori.art"))) }.map { it.id })

        // Address partial filter + tag combination
        val addrTokyo = CardFilter(FilterField.ADDRESS, "Tokyo")
        assertEquals(listOf(1L), all.filter { it.matches("", listOf("Japan"), listOf(addrTokyo)) }.map { it.id })

        // Optional Title: empty title falls back to Name, then Company, never raw OCR noise
        val nameOnly = Card(id = 9L, created = 9L, front = Side("9.jpg", raw = "OCR NOISE 123"), back = null, signature = sig, name = "Aiko")
        assertEquals("Aiko", nameOnly.displayTitle)
        assertEquals("Aiko", nameOnly.label)
        val blankAll = Card(id = 10L, created = 10L, front = Side("10.jpg", raw = "OCR NOISE 123"), back = null, signature = sig)
        assertEquals("", blankAll.displayTitle)
        assertEquals("Postcard #10", blankAll.label)

        // Options sorted by count desc then alphabetically
        val companyOptions = filterOptionsFor(all, FilterField.COMPANY)
        assertEquals(listOf(FilterOption("Nori Studio", 2), FilterOption("Acme Labs", 1)), companyOptions)

        // Encode/decode round-trip for rememberSaveable
        val decoded = CardFilter.decode(orgSub.encode())
        assertEquals(orgSub, decoded)
    }

    @Test fun tokenizeForPickPreservesAtomicContactsAndFormatsShareText() {
        // Keyword prefix stripped, atomic phone & email kept intact, multi-word prose split cleanly
        val waTokens = tokenizeForPick("WhatsApp +852 9999 7654")
        assertEquals(listOf(InlineToken("WhatsApp", false), InlineToken("+852 9999 7654", true)), waTokens)

        val wechatTokens = tokenizeForPick("微信 riverclub")
        assertEquals(listOf(InlineToken("微信", false), InlineToken("riverclub", true)), wechatTokens)

        val mixed = tokenizeForPick("Tel: +852 2345 6789 / lee@example.org @nori.art")
        val selectable = mixed.filter { it.selectable }.map { it.text }
        assertEquals(listOf("+852 2345 6789", "lee@example.org", "@nori.art"), selectable)

        val prose = tokenizeForPick("Lee Sam Art Studio").filter { it.selectable }.map { it.text }
        assertEquals(listOf("Lee", "Sam", "Art", "Studio"), prose)

        // Exact user tap order preserved; CJK/mixed joins without extra spaces; ASCII words join with single space
        assertEquals("Studio Art", joinPickedTokens(listOf("Studio", "Art")))
        assertEquals("北京市朝阳区建国路88号", joinPickedTokens(listOf("北京市", "朝阳区", "建国路88号")))
        assertEquals("望京SOHO T1", joinPickedTokens(listOf("望京", "SOHO", "T1")))
        assertEquals("12 River St, Kyoto", joinPickedTokens(listOf("12", "River", "St,", "Kyoto")))

        assertEquals(listOf("@nori.art"), extractHandles("Contact @nori.art or lee@example.org"))

        val card = Card(
            id = 1L,
            created = 1700000000000L,
            front = Side("f.jpg", raw = "Hello Kyoto", state = "ready"),
            back = Side("b.jpg", raw = "Best wishes", state = "ready"),
            signature = Signature(ByteArray(432)),
            title = "Kyoto Card",
            name = "Aiko",
            role = "Illustrator",
            department = "Editorial",
            company = "Nori Studio",
            methods = listOf(ContactMethod(ContactType.OTHER, "+81 90-1234-5678", label = "WhatsApp")),
            tags = listOf("Japan"),
            notes = "Met at Print Fair"
        )
        assertTrue(card.matches("Illustrator", emptyList()))
        assertTrue(card.matches("Editorial", emptyList()))
        val shared = formatCardShareText(card)
        assertTrue("Kyoto Card" in shared)
        assertTrue("Aiko · Illustrator · Editorial · Nori Studio" in shared)
        assertTrue("WhatsApp: +81 90-1234-5678" in shared)
        assertTrue("#Japan" in shared)
        assertTrue("Met at Print Fair" in shared)
        assertFalse("Hello Kyoto" in shared)
        assertFalse("Best wishes" in shared)

        val parsed = ContactOptions(
            front = "Creative Director\nDept: Brand Studio\nCompany: Nori Press",
            back = "职位：设计总监\n部门：视觉研发部"
        )
        assertTrue("设计总监" in parsed.roles)
        assertTrue("Creative Director" in parsed.roles)
        assertTrue("视觉研发部" in parsed.departments)
        assertTrue("Brand Studio" in parsed.departments)
    }

    @Test fun updateCheckerParsesStableReleasesAndComparesVersions() {
        assertTrue(isStableVersion("v0.2.0"))
        assertTrue(isStableVersion("1.0.3"))
        assertFalse(isStableVersion("v0.2.0-beta.1"))
        assertFalse(isStableVersion("v0.2.0-rc1"))
        assertFalse(isStableVersion("draft"))

        assertTrue(compareReleaseVersions("v0.2.0", "0.1.9") > 0)
        assertTrue(compareReleaseVersions("v0.1.10", "0.1.9") > 0)
        assertTrue(compareReleaseVersions("v0.2.0", "0.2.0-rc1") > 0)
        assertEquals(0, compareReleaseVersions("v0.1.9", "0.1.9"))
        assertTrue(compareReleaseVersions("v0.1.8", "0.1.9") < 0)

        val assets = listOf(
            ReleaseAsset(
                name = "PostSnap-v0.2.0.apk",
                downloadUrl = "https://github.com/99percentpeople/postsnap/releases/download/v0.2.0/PostSnap-v0.2.0.apk",
                sizeBytes = 52428800L
            ),
            ReleaseAsset(
                name = "PostSnap-v0.2.0.apk.sha256",
                downloadUrl = "https://github.com/99percentpeople/postsnap/releases/download/v0.2.0/PostSnap-v0.2.0.apk.sha256",
                sizeBytes = 90L
            )
        )
        val parsed = requireNotNull(
            selectStableRelease(
                tagName = "v0.2.0",
                title = "PostSnap v0.2.0",
                notes = "Bug fixes and improvements",
                draft = false,
                prerelease = false,
                publishedAt = "2026-12-16T04:00:00Z",
                htmlUrl = "https://github.com/99percentpeople/postsnap/releases/tag/v0.2.0",
                assets = assets
            )
        )
        assertEquals("v0.2.0", parsed.tagName)
        assertEquals("0.2.0", parsed.version)
        assertEquals("2026-12-16", parsed.publishedDate)
        assertEquals("PostSnap-v0.2.0.apk", parsed.apkName)
        assertEquals(52428800L, parsed.apkSizeBytes)
        assertTrue(parsed.sha256Url!!.endsWith(".sha256"))

        assertNull(selectStableRelease("v0.2.0", "", "", draft = false, prerelease = true, "", "", assets))
        assertNull(selectStableRelease("v0.2.0", "", "", draft = true, prerelease = false, "", "", assets))
        assertNull(selectStableRelease("v0.2.0-rc1", "", "", draft = false, prerelease = false, "", "", assets))

        val hash = "a".repeat(64)
        assertEquals(hash, parseSha256Text("$hash  PostSnap-v0.2.0.apk\n"))
        assertNull(parseSha256Text("not-a-valid-sha256"))
    }

    @Test fun phoneFormattingCleansCommonChineseAndInternationalNumbers() {
        assertEquals("138 0013 8000", formatPhoneNumber("13800138000", "CN"))
        assertEquals("+86 138 0013 8000", formatPhoneNumber("＋８６１３８００１３８０００", "CN"))
        assertEquals("010 8888 8888", formatPhoneNumber("01088888888", "CN"))
        assertEquals("0755 8888 9999", formatPhoneNumber("075588889999", "CN"))
        assertEquals("400 800 8888", formatPhoneNumber("4008008888", "CN"))
        assertEquals("+852 2345 6789", formatPhoneNumber("+85223456789", "HK"))
        assertEquals("+81 90-1234-5678", formatPhoneNumber("+819012345678", "JP"))
        assertEquals("+1 415-555-0199", formatPhoneNumber("+14155550199", "US"))
        assertEquals("010 8888 8888 ext. 102", formatPhoneNumber("01088888888 ext. 102", "CN"))
        assertEquals("10086", formatPhoneNumber("10086", "CN"))

        val cleaned = cleanMethods(listOf(
            ContactMethod(ContactType.PHONE, "13800138000"),
            ContactMethod(ContactType.OTHER, "+8613800138000", label = "WhatsApp"),
            ContactMethod(ContactType.EMAIL, "lee@example.org")
        ))
        assertEquals("138 0013 8000", cleaned[0].value)
        assertEquals("+86 138 0013 8000", cleaned[1].value)
        assertEquals("lee@example.org", cleaned[2].value)
    }

    @Test fun photoFilterToneCurveClearsGrayHazeAndProtectsDarkScenes() {
        assertEquals(PhotoFilter.ENHANCE, PhotoFilter.DEFAULT)
        assertEquals(PhotoFilter.ENHANCE, PhotoFilter.fromKey(null))
        assertEquals(PhotoFilter.VIVID, PhotoFilter.fromKey("vivid"))

        // Grayish indoor postcard: shadows lifted at 45, paper whites capped at 195
        val hazy = buildToneCurveLut(
            pLow = 45, pHigh = 195, meanL = 135.0,
            blackStrength = 0.72, whiteStrength = 0.80, contrastPunch = 0.12, gamma = 0.96
        )
        val liftedBlack = hazy[45].toInt() and 0xff
        val liftedWhite = hazy[195].toInt() and 0xff
        assertTrue("Expected gray shadows pulled darker, got $liftedBlack", liftedBlack < 28)
        assertTrue("Expected gray paper brightened, got $liftedWhite", liftedWhite > 230)
        // Monotonic non-decreasing curve across 0..255
        for (i in 1..255) {
            assertTrue((hazy[i].toInt() and 0xff) >= (hazy[i - 1].toInt() and 0xff))
        }

        // Dark moody night artwork should stay rich and not wash out midtones
        val darkArt = buildToneCurveLut(
            pLow = 8, pHigh = 140, meanL = 58.0,
            blackStrength = 0.84, whiteStrength = 0.90, contrastPunch = 0.14, gamma = 0.97
        )
        val darkMid = darkArt[70].toInt() and 0xff
        assertTrue("Dark scene should stay dark, got $darkMid", darkMid < 110)

        // Scene analyzer distinguishes warm-lit white paper backs vs vivid dark art fronts
        val n = 1000
        val paperL = ByteArray(n) { if (it < 850) 190.toByte() else 40.toByte() }
        val paperA = ByteArray(n) { 131.toByte() } // slight +3 warm red cast
        val paperB = ByteArray(n) { 138.toByte() } // +10 indoor tungsten yellow cast
        val paperScene = analyzeLabScene(paperL, paperA, paperB)
        assertTrue("Paper back should score high paperScore, got ${paperScene.paperScore}", paperScene.paperScore > 0.85)
        assertEquals(10.0, paperScene.castB, 0.5)

        val artL = ByteArray(n) { 80.toByte() }
        val artA = ByteArray(n) { 175.toByte() } // deeply saturated red art
        val artB = ByteArray(n) { 170.toByte() }
        val artScene = analyzeLabScene(artL, artA, artB)
        assertEquals("Full-bleed saturated dark art should not trigger paper flatten", 0.0, artScene.paperScore, 1e-4)
        assertEquals("Saturated art should not trigger false WB shift", 0.0, artScene.castB, 1e-4)

        // Vibrance LUT corrects cast first, boosts muted chroma more than saturated chroma
        val vib = buildVibranceLut(vibranceBoost = 0.25, wbShift = -8.0)
        val neutralized = (vib[136].toInt() and 0xff) - 128 // input +8 cast -> neutral 0
        assertEquals(0, neutralized)
        val mutedGain = ((vib[128 + 8 + 16].toInt() and 0xff) - 128) / 16.0
        val vividGain = ((vib[128 + 8 + 60].toInt() and 0xff) - 128) / 60.0
        assertTrue("Muted colors should get more vibrance lift than already vivid hues", mutedGain > vividGain)
    }

    @Test fun docAlignerHeatmapDecoderRecoversSubPixelCornersAndIgnoresDistractors() {
        val w = 128
        val h = 128
        val plane = w * h
        val hm = FloatArray(4 * plane)
        val expected = listOf(
            PointF(0.183f, 0.214f),
            PointF(0.827f, 0.241f),
            PointF(0.861f, 0.788f),
            PointF(0.142f, 0.762f)
        )
        fun splatGaussian(ch: Int, nx: Float, ny: Float, peak: Float, sigma: Float) {
            val cx = nx * w - 0.5f
            val cy = ny * h - 0.5f
            val off = ch * plane
            for (y in 0 until h) {
                val dy = y - cy
                for (x in 0 until w) {
                    val dx = x - cx
                    val v = peak * kotlin.math.exp(-(dx * dx + dy * dy) / (2f * sigma * sigma))
                    val idx = off + y * w + x
                    if (v > hm[idx]) hm[idx] = v
                }
            }
        }
        for (c in 0..3) {
            splatGaussian(c, expected[c].x, expected[c].y, peak = 0.92f, sigma = 2.4f)
            // Add a weaker secondary peak (e.g., second card or desk noise)
            splatGaussian(c, 0.50f, 0.50f, peak = 0.42f, sigma = 2.0f)
        }

        val decoded = DocAligner.decodeHeatmap(hm, w, h, imageAspect = 9f / 16f)
        assertNotNull(decoded)
        assertTrue(decoded!!.minConfidence > 0.88f)
        for (i in 0..3) {
            val dist = decoded.quad.points[i].distance(expected[i])
            assertTrue("Corner $i drifted by $dist", dist < 0.0025f)
        }

        // Empty / sub-threshold noise must return null
        val noise = FloatArray(4 * plane) { 0.08f }
        assertNull(DocAligner.decodeHeatmap(noise, w, h, imageAspect = 1f))
    }

    @Test fun cardGeometryGravityProjectionRecoversExactAspectAtTiltsAndRejectsSlantedCards() {
        // Build an exact 3D camera looking at a horizontal table (world Z = 0, normal = (0, 0, -1))
        // with pitch (camera tilted forward from straight-down), roll, and in-plane card yaw.
        fun projectCardOnTable(
            cardW: Double,
            cardH: Double,
            pitchDeg: Double,
            rollDeg: Double,
            yawDeg: Double,
            imgW: Int = 1080,
            imgH: Int = 1920,
            focalRatio: Double = 0.82,
            cardSlopeDeg: Double = 0.0,
            noisePx: Double = 0.0
        ): Pair<Quad, CameraOptics> {
            val f = focalRatio * maxOf(imgW, imgH)
            val pitch = Math.toRadians(pitchDeg)
            val roll = Math.toRadians(rollDeg)
            val yaw = Math.toRadians(yawDeg)
            val slope = Math.toRadians(cardSlopeDeg)

            // Camera rotation R_cw: world (+X right, +Y back-to-front, +Z down into table) -> camera frame
            // Pitch around X tilts optical axis forward from straight-down (+Z_w); roll around Y tilts sideways.
            val cp = kotlin.math.cos(pitch); val sp = kotlin.math.sin(pitch)
            val cr = kotlin.math.cos(roll); val sr = kotlin.math.sin(roll)
            fun toCam(wx: Double, wy: Double, wz: Double): Triple<Double, Double, Double> {
                // First rotate by pitch around X:
                val x1 = wx
                val y1 = cp * wy - sp * wz
                val z1 = sp * wy + cp * wz
                // Then rotate by roll around Y:
                val x2 = cr * x1 + sr * z1
                val y2 = y1
                val z2 = -sr * x1 + cr * z1
                return Triple(x2, y2, z2)
            }
            // Downward gravity in world is (0, 0, +1) -> rotate into camera coords!
            val (gx, gy, gz) = toCam(0.0, 0.0, 1.0)
            val gravity = Gravity3D(gx, gy, gz)

            // Card corners on Z_w = 1.0 (plus optional non-horizontal cardSlopeDeg around X)
            val hw = cardW * 0.5
            val hh = cardH * 0.5
            val rawWorld = listOf(
                -hw to -hh,
                hw to -hh,
                hw to hh,
                -hw to hh
            )
            val cy = kotlin.math.cos(yaw); val sy = kotlin.math.sin(yaw)
            val cs = kotlin.math.cos(slope); val ss = kotlin.math.sin(slope)
            val offsets = listOf(noisePx to -noisePx, -noisePx to noisePx, noisePx to noisePx, -noisePx to -noisePx)
            val pts = rawWorld.mapIndexed { idx, (lx, ly) ->
                val rx = cy * lx - sy * ly
                val ry = sy * lx + cy * ly
                val wz = 1.0 + ss * ry
                val wy = cs * ry
                val (cx, cyCam, cz) = toCam(rx, wy, wz)
                val u = (cx / cz) * f + imgW * 0.5 + offsets[idx].first
                val v = (cyCam / cz) * f + imgH * 0.5 + offsets[idx].second
                PointF((u / imgW).toFloat(), (v / imgH).toFloat())
            }
            val optics = CameraOptics(
                focalMm = 6.8,
                widthMm = 8.0,
                heightMm = 6.0,
                calibratedFocalRatio = focalRatio,
                gravity = gravity
            )
            return Quad(pts) to optics
        }

        // 1. Typical 22° desk tilt with realistic ±1.5px corner noise on 148x100 (1.48) postcard
        val (q22, o22) = projectCardOnTable(0.148, 0.100, pitchDeg = 22.0, rollDeg = 0.0, yawDeg = 0.0, noisePx = 1.5)
        val (w22, h22) = CardGeometry.size(q22, 1080, 1920, 2400, o22)
        val r22 = w22.toDouble() / h22.toDouble()
        assertEquals("22 deg tilted 1.48 postcard", 1.48, r22, 0.03)

        // 2. Steep 35° pitch + 14° roll + 12° card yaw on 148x100 postcard
        val (q35, o35) = projectCardOnTable(0.148, 0.100, pitchDeg = 35.0, rollDeg = 14.0, yawDeg = 12.0)
        val (w35, h35) = CardGeometry.size(q35, 1080, 1920, 2400, o35)
        val r35 = w35.toDouble() / h35.toDouble()
        assertEquals("35 deg pitch + 14 deg roll 1.48 postcard", 1.48, r35, 0.015)

        // 3. Steep 40° pitch on square 1:1 postcard
        val (qSq, oSq) = projectCardOnTable(0.120, 0.120, pitchDeg = 40.0, rollDeg = -8.0, yawDeg = 5.0)
        val (wSq, hSq) = CardGeometry.size(qSq, 1080, 1920, 2400, oSq)
        val rSq = wSq.toDouble() / hSq.toDouble()
        assertEquals("40 deg tilted 1:1 square card", 1.0, rSq, 0.015)

        // 4. Raw buffer rotation invariance (matches Vision.selectedCapture rotation=90)
        val rawPts90 = q35.points.map { p -> PointF(p.y, 1f - p.x) }
        val rawOptics90 = o35.copy(gravity = o35.gravity!!.rotatedForRawBuffer(90))
        val (wRaw, hRaw) = CardGeometry.size(Quad(rawPts90), 1920, 1080, 2400, rawOptics90)
        assertEquals("Raw rotated buffer aspect matches upright", r35, wRaw.toDouble() / hRaw.toDouble(), 0.015)

        // 5. Card held slanted 26° off the horizontal table must NOT be warped by horizontal-table assumption
        val (qSlant, oSlant) = projectCardOnTable(0.148, 0.100, pitchDeg = 10.0, rollDeg = 0.0, yawDeg = 0.0, cardSlopeDeg = 26.0)
        val (wSl, hSl) = CardGeometry.size(qSlant, 1080, 1920, 2400, oSlant)
        val rSl = wSl.toDouble() / hSl.toDouble()
        assertTrue("Slanted card should stay accurate via monocular fallback, got $rSl", rSl in 1.38..1.58)
    }

    @Test fun autoAspectRatioSnapsCommonSizesWhilePreservingOrientationAndCustomRatios() {
        // Slightly noisy standard landscape postcard (~1.465) locks cleanly to 148x100 (1.48)
        val std = CardGeometry.snapToCommonPreset(1.465)
        assertEquals(AspectPreset.POSTCARD_STD, std.matchedPreset)
        assertEquals(148.0 / 100.0, std.ratio, 1e-6)

        // Portrait A6 (~105/148 = 0.7095 with noise -> 0.702) snaps to A6 while staying portrait
        val portraitA6 = CardGeometry.snapToCommonPreset(0.702)
        assertEquals(AspectPreset.POSTCARD_A6, portraitA6.matchedPreset)
        assertEquals(105.0 / 148.0, portraitA6.ratio, 1e-6)

        // Mildly skewed square postcard (~1.05 or ~0.95) locks to exact 1:1
        val sqLand = CardGeometry.snapToCommonPreset(1.05)
        assertEquals(AspectPreset.SQUARE, sqLand.matchedPreset)
        assertEquals(1.0, sqLand.ratio, 1e-6)
        val sqPort = CardGeometry.snapToCommonPreset(0.955)
        assertEquals(AspectPreset.SQUARE, sqPort.matchedPreset)
        assertEquals(1.0, sqPort.ratio, 1e-6)

        // Business card (~1.63) and panoramic postcard (~1.96) snap to 90x54 and 2:1
        assertEquals(AspectPreset.NAME_CARD, CardGeometry.snapToCommonPreset(1.63).matchedPreset)
        assertEquals(AspectPreset.PANORAMA, CardGeometry.snapToCommonPreset(1.96).matchedPreset)

        // Genuinely non-standard sizes (e.g. 1.16 custom print, 2.35 long ticket) stay exact
        val odd1 = CardGeometry.snapToCommonPreset(1.16)
        assertNull(odd1.matchedPreset)
        assertEquals(1.16, odd1.ratio, 1e-6)
        val odd2 = CardGeometry.snapToCommonPreset(2.35)
        assertNull(odd2.matchedPreset)
        assertEquals(2.35, odd2.ratio, 1e-6)
    }

    @Test fun selectBestLibraryMatchMatchesBackSideAndDeduplicatesSameCard() {
        val backText = "Ocean Mail\nNina Park\nnina@example.org"
        val card1 = Card(
            id = 1L,
            created = 1L,
            front = Side("f1.jpg", raw = "Kyoto Temple Autumn", state = "ready"),
            back = Side("b1.jpg", raw = backText, state = "ready"),
            signature = sig,
            backSignature = sig
        )
        val card2 = Card(
            id = 2L,
            created = 2L,
            front = Side("f2.jpg", raw = "Different Card\nother@example.org", state = "ready"),
            back = Side("b2.jpg", raw = "Other back notes", state = "ready"),
            signature = sig,
            backSignature = sig
        )

        // Matches card1's back side cleanly and marks isBack = true
        val matchedBack = selectBestLibraryMatch(
            liveRaw = backText,
            candidates = listOf(
                MatchCandidate(card1, isBack = false, side = card1.front, visual = 0.72f),
                MatchCandidate(card1, isBack = true, side = requireNotNull(card1.back), visual = 0.91f),
                MatchCandidate(card2, isBack = true, side = requireNotNull(card2.back), visual = 0.85f)
            )
        )
        assertEquals(LibraryMatch(card1, isBack = true), matchedBack)

        // Same card matching on both front and back collapses to its stronger side instead of failing as ambiguous
        val symmetric = card1.copy(front = Side("f1.jpg", raw = backText, state = "ready"))
        val collapsed = selectBestLibraryMatch(
            liveRaw = backText,
            candidates = listOf(
                MatchCandidate(symmetric, isBack = false, side = symmetric.front, visual = 0.86f),
                MatchCandidate(symmetric, isBack = true, side = requireNotNull(symmetric.back), visual = 0.88f)
            )
        )
        assertEquals(LibraryMatch(symmetric, isBack = true), collapsed)

        // Two distinct cards with nearly identical back scores still return null (ambiguous)
        val twin = card1.copy(id = 3L)
        val ambiguous = selectBestLibraryMatch(
            liveRaw = backText,
            candidates = listOf(
                MatchCandidate(card1, isBack = true, side = requireNotNull(card1.back), visual = 0.90f),
                MatchCandidate(twin, isBack = true, side = requireNotNull(twin.back), visual = 0.89f)
            )
        )
        assertNull(ambiguous)
    }

    @Test fun autoRecognitionExtractsUnlabeledBusinessCardAndPostcardDetails() {
        // 1. Typical unlabeled Chinese business card with spaced name, inline role/dept, company, multi-line address, space socials & fax
        val cnCard = ContactOptions(
            front = """
                星辰科技有限公司
                林 小 明
                视觉设计部 · 高级设计师
                微信 lin_design  手机：(+86) 138 0013 8000
                Tel: 010-88888888 | Fax: 010-88889999
                QQ 123456789
                北京市朝阳区建国路88号
                SOHO现代城A座1201室
            """.trimIndent(),
            back = ""
        )
        assertEquals("林小明", cnCard.detectedName)
        assertEquals(listOf("高级设计师"), cnCard.roles)
        assertEquals(listOf("视觉设计部"), cnCard.departments)
        assertEquals(listOf("星辰科技有限公司"), cnCard.companies)
        assertTrue(cnCard.suggested(ContactType.WECHAT).any { it.method.value == "lin_design" })
        assertTrue(cnCard.suggestions.any { it.method.platform == "QQ" && it.method.value == "123456789" })
        val cnPhones = cleanMethods(cnCard.suggested(ContactType.PHONE).map { it.method }).map { it.value }
        assertTrue("Expected mobile in $cnPhones", "+86 138 0013 8000" in cnPhones)
        assertTrue("Expected landline in $cnPhones", "010 8888 8888" in cnPhones)
        // Fax and QQ must NEVER leak into Phone
        assertFalse("Fax leaked into phones: $cnPhones", cnPhones.any { "9999" in it })
        assertFalse("QQ leaked into phones: $cnPhones", cnPhones.any { "123456789" in it })
        assertEquals(
            listOf("北京市朝阳区建国路88号SOHO现代城A座1201室"),
            cnCard.suggested(ContactType.ADDRESS).map { it.method.value }
        )

        // 2. Typical English studio postcard with inline Name · Role, unlabeled company, social URLs, multi-line US address
        val enCard = ContactOptions(
            front = """
                Nori Print Studio
                Alice Chen · Creative Director
                alice.chen@nori.art
                https://instagram.com/nori.art
                https://github.com/alicechen
                WhatsApp +852 9999 7654
                123 Market St, Suite 400
                San Francisco, CA 94105
            """.trimIndent(),
            back = ""
        )
        assertEquals("Alice Chen", enCard.detectedName)
        assertEquals(listOf("Creative Director"), enCard.roles)
        assertEquals(listOf("Nori Print Studio"), enCard.companies)
        assertTrue(enCard.suggestions.any { it.method.platform == "Instagram" && it.method.value == "@nori.art" })
        assertTrue(enCard.suggestions.any { it.method.platform == "GitHub" && it.method.value == "alicechen" })
        assertTrue(enCard.suggestions.any { it.method.platform == "WhatsApp" && it.method.value == "+852 9999 7654" })
        assertEquals(
            listOf("123 Market St, Suite 400, San Francisco, CA 94105"),
            enCard.suggested(ContactType.ADDRESS).map { it.method.value }
        )

        // 3. Japanese card with 〒 postcode (must NOT become a phone number!) and 株式会社 company
        val jpCard = ContactOptions(
            front = """
                株式会社カモプレス
                〒150-0001 東京都渋谷区神宮前1-2-3
                hello@kamopress.jp
            """.trimIndent(),
            back = ""
        )
        assertEquals(listOf("株式会社カモプレス"), jpCard.companies)
        assertTrue(jpCard.suggested(ContactType.PHONE).isEmpty())
        assertEquals(
            listOf("〒150-0001 東京都渋谷区神宮前1-2-3"),
            jpCard.suggested(ContactType.ADDRESS).map { it.method.value }
        )
    }

    @Test fun scriptBonusPreventsKatakanaLookalikesFromBeatingChineseAndOrderHandlesBanner() {
        // Single katakana lookalike 'ロ' misread in Hanzi text must not grant Japanese bonus over Chinese
        assertEquals(0f, scriptNativeBonus(2, "北京市入ロ"), 1e-4f)
        assertTrue(scriptNativeBonus(1, "北京市入口") > scriptNativeBonus(2, "北京市入ロ"))
        // Genuine Japanese hiragana or clear katakana still wins
        assertTrue(scriptNativeBonus(2, "こんにちは") > scriptNativeBonus(1, "你好世界"))
        assertTrue(scriptNativeBonus(2, "デザインスタジオ") > scriptNativeBonus(1, "设计工作室"))

        // Two-column layout with a full-width header banner keeps header first, then left column, then right column
        val bannerTwoCol = listOf(
            TextBox("POSTCARD HEADER BANNER", left = 80, top = 20, right = 920, bottom = 70),
            TextBox("Right 1", left = 600, top = 140, right = 920, bottom = 180),
            TextBox("Left 1", left = 60, top = 140, right = 400, bottom = 180),
            TextBox("Right 2", left = 600, top = 220, right = 920, bottom = 260),
            TextBox("Left 2", left = 60, top = 220, right = 400, bottom = 260)
        )
        assertEquals(
            listOf("POSTCARD HEADER BANNER", "Left 1", "Left 2", "Right 1", "Right 2"),
            orderTextBoxes(bannerTwoCol, pageWidth = 1000).map { it.text }
        )
    }

    @Test fun forcedAspectRatioWithPreserveOrientationRescuesSquashedCards() {
        // Suppose a portrait postcard was squashed into a slightly wide saved image (1050x1000, ratio 1.05).
        val squashedWideQuad = fullFrameQuad
        val defaultSize = CardGeometry.size(
            squashedWideQuad, width = 1050, height = 1000, limit = 1480,
            optics = null, forcedRatio = 100.0 / 148.0, preserveForcedOrientation = false
        )
        // Without preserveForcedOrientation, legacy behavior follows the image's wide fallback (>= 1.0).
        assertTrue("Default preserves source orientation", defaultSize.first > defaultSize.second)

        val rescuedPortrait = CardGeometry.size(
            squashedWideQuad, width = 1050, height = 1000, limit = 1480,
            optics = null, forcedRatio = 100.0 / 148.0, preserveForcedOrientation = true
        )
        assertTrue("Portrait rescue must yield height > width: $rescuedPortrait", rescuedPortrait.second > rescuedPortrait.first)
        assertEquals(100.0 / 148.0, rescuedPortrait.first.toDouble() / rescuedPortrait.second.toDouble(), 0.01)

        // Conversely, a landscape postcard squashed tall (950x1000) can be rescued to 148x100 landscape.
        val rescuedLandscape = CardGeometry.size(
            squashedWideQuad, width = 950, height = 1000, limit = 1480,
            optics = null, forcedRatio = 148.0 / 100.0, preserveForcedOrientation = true
        )
        assertTrue("Landscape rescue must yield width > height: $rescuedLandscape", rescuedLandscape.first > rescuedLandscape.second)
        assertEquals(148.0 / 100.0, rescuedLandscape.first.toDouble() / rescuedLandscape.second.toDouble(), 0.01)

        // Full-frame quad helper recognizes exact and near-exact full-frame quads, rejects trimmed quads.
        assertTrue(isFullFrameQuad(fullFrameQuad))
        assertTrue(isFullFrameQuad(Quad(listOf(PointF(0.001f, 0.002f), PointF(0.999f, 0.001f), PointF(0.998f, 0.999f), PointF(0.002f, 0.998f)))))
        assertFalse(isFullFrameQuad(Quad(listOf(PointF(0.05f, 0f), PointF(1f, 0f), PointF(1f, 1f), PointF(0f, 1f)))))

        // Preview pan clamping returns Zero at 1x and bounds pan cleanly to zoomed overflow.
        val zeroPan = clampPreviewPan(
            pan = androidx.compose.ui.geometry.Offset(120f, -80f),
            zoom = 1f, fitWidth = 900f, fitHeight = 600f, viewportWidth = 1000f, viewportHeight = 1400f
        )
        assertEquals(0f, zeroPan.x, 1e-3f)
        assertEquals(0f, zeroPan.y, 1e-3f)
        val clampedPan = clampPreviewPan(
            pan = androidx.compose.ui.geometry.Offset(900f, -900f),
            zoom = 2f, fitWidth = 900f, fitHeight = 600f, viewportWidth = 1000f, viewportHeight = 1400f
        )
        // Horizontally: 900*2 = 1800 > 1000 => maxX = 400. Vertically: 600*2 = 1200 < 1400 => maxY = 0.
        assertEquals(400f, clampedPan.x, 1e-3f)
        assertEquals(0f, clampedPan.y, 1e-3f)
    }

    @Test fun convexPolygonOverlapSeparatesAdjacentTiltedCardsAndTrackerStabilityTracksSmoothly() {
        // Two 45°-rotated diamonds placed side-by-side diagonally whose AABBs overlap strongly,
        // but whose actual polygons do NOT intersect!
        val diamondA = Quad(
            listOf(
                PointF(0.30f, 0.10f),
                PointF(0.50f, 0.30f),
                PointF(0.30f, 0.50f),
                PointF(0.10f, 0.30f)
            )
        )
        val diamondB = Quad(
            listOf(
                PointF(0.55f, 0.35f),
                PointF(0.75f, 0.55f),
                PointF(0.55f, 0.75f),
                PointF(0.35f, 0.55f)
            )
        )
        assertEquals(0f, diamondA.overlaps(diamondB), 1e-4f)
        assertEquals(1f, diamondA.overlaps(diamondA), 1e-4f)

        // Tracker One-Euro filter builds stability while stationary and supports fast track-only frames.
        val tracker = Tracker()
        val det = Detection(shape, sig)
        tracker.update(listOf(det))
        val locked = tracker.update(listOf(det)).single()
        var current = locked
        repeat(4) {
            val (tracked, lost) = tracker.updateTracked { det }
            assertFalse(lost)
            current = tracked.single()
            assertEquals(locked.id, current.id)
        }
        assertTrue("Expected high stability when stationary, got ${current.stability}", current.stability >= 0.75f)
        // Swapped content during fast track-only frame immediately triggers discovery flag.
        val (afterSwap, needsDiscovery) = tracker.updateTracked { Detection(shape, Signature(ByteArray(432))) }
        assertTrue(needsDiscovery)
        assertTrue(afterSwap.isEmpty())
    }

    @Test fun aspectRatioToleratesCornerJitterAtTiltAndPreservesNonStandardCards() {
        // 28° tilted 148x100 postcard with realistic 4.5px corner jitter should stay close to 1.48
        // instead of cliff-dropping to unrectified 2D pixel ratio (~1.68).
        val imgW = 1080
        val imgH = 1920
        val f = 0.80 * imgH
        val pitch = Math.toRadians(28.0)
        val cp = kotlin.math.cos(pitch)
        val sp = kotlin.math.sin(pitch)
        val hw = 0.074
        val hh = 0.050
        val jitter = listOf(4.5 to -3.0, -4.0 to 3.5, 3.0 to 4.5, -3.5 to -4.0)
        val pts = listOf(-hw to -hh, hw to -hh, hw to hh, -hw to hh).mapIndexed { idx, (wx, wy) ->
            val cyCam = cp * wy - sp * 1.0
            val czCam = sp * wy + cp * 1.0
            val u = (wx / czCam) * f + imgW * 0.5 + jitter[idx].first
            val v = (cyCam / czCam) * f + imgH * 0.5 + jitter[idx].second
            PointF((u / imgW).toFloat(), (v / imgH).toFloat())
        }
        val optics = CameraOptics(6.8, 8.0, 6.0, calibratedFocalRatio = 0.80, gravity = Gravity3D(0.0, -sp, cp))
        val (w, h) = CardGeometry.size(Quad(pts), imgW, imgH, 2400, optics)
        val ratio = w.toDouble() / h.toDouble()
        assertEquals("Expected jittered 28° tilted 1.48 card to stay accurate, got $ratio", 1.48, ratio, 0.05)

        // Custom 16:9 card (1.778) must NOT be distorted onto NAME_CARD (1.667) or PANORAMA (2.0).
        val wide16x9 = Quad(
            listOf(
                PointF(0.10f, 0.25f),
                PointF(0.90f, 0.25f),
                PointF(0.90f, 0.70f),
                PointF(0.10f, 0.70f)
            )
        )
        val (w16, h16) = CardGeometry.size(wide16x9, 1000, 1000, 1600, null)
        assertEquals(16.0 / 9.0, w16.toDouble() / h16.toDouble(), 0.02)
    }

    @Test fun multiScriptElementFusionMergesMixedLinesAndSuppressesHallucinations() {
        // Same physical line read by Chinese (good CJK, corrupted email) and Latin (garbled CJK, crisp email).
        val cnLine = OcrLineCandidate(
            text = "林小明 alice@nori,c0m",
            left = 40, top = 100, right = 680, bottom = 150,
            confidence = 0.84f, scriptIndex = 1,
            elements = listOf(
                OcrToken("林小明", 40, 100, 210, 150, 0.94f, 1),
                OcrToken("alice@nori,c0m", 240, 102, 680, 150, 0.72f, 1)
            )
        )
        val latinLine = OcrLineCandidate(
            text = "### alice@nori.com",
            left = 42, top = 101, right = 682, bottom = 149,
            confidence = 0.74f, scriptIndex = 0,
            elements = listOf(
                OcrToken("###", 42, 101, 208, 149, 0.32f, 0),
                OcrToken("alice@nori.com", 238, 101, 682, 149, 0.96f, 0)
            )
        )
        // Stray single-char Devanagari hallucination overlapping a clean English title on a CJK+Latin card.
        val enTitle = OcrLineCandidate(
            text = "NORI STUDIO",
            left = 40, top = 20, right = 420, bottom = 70,
            confidence = 0.90f, scriptIndex = 0
        )
        val devaNoise = OcrLineCandidate(
            text = "NORI न STUDIO",
            left = 40, top = 20, right = 420, bottom = 70,
            confidence = 0.72f, scriptIndex = 4
        )
        val fused = fuseMultiScriptLines(listOf(cnLine, latinLine, enTitle, devaNoise), pageWidth = 800)
        assertEquals(2, fused.size)
        assertEquals("NORI STUDIO", fused[0].text)
        assertEquals("林小明 alice@nori.com", fused[1].text)

        // Two-column ordering ignores thin vertical divider "|" and handles 30/70 asymmetric card splits.
        val asymmetricWithDivider = listOf(
            TextBox("NORI", 40, 100, 210, 140),
            TextBox("STUDIO", 40, 160, 210, 200),
            TextBox("|", 270, 95, 282, 220),
            TextBox("Alice Chen", 330, 100, 760, 140),
            TextBox("alice@nori.art", 330, 160, 760, 200)
        )
        assertEquals(
            listOf("NORI", "STUDIO", "Alice Chen", "alice@nori.art"),
            orderTextBoxes(asymmetricWithDivider, pageWidth = 800).map { it.text }
        )

        // Orientation probe scoring strongly favors upright horizontal high-confidence lines.
        val uprightScore = scoreOrientationProbe(listOf("Alice Chen" to 0.94f, "Studio" to 0.91f), listOf(1.2f, -0.5f))
        val rotatedScore = scoreOrientationProbe(listOf("Al" to 0.45f), listOf(88f))
        assertTrue(uprightScore > rotatedScore * 3f)
    }

    @Test fun autoFillHandlesPinyinEmailsLayoutFontSizesOcrTyposProseRejectionAndQrCodes() {
        // 1. Chinese name corroborated by Pinyin email + OCR confusables + minimalist dot labels + bare domain
        val typoCard = ContactOptions(
            front = """
                木木视觉设计
                陈思远
                T. +86 138 O123 4567
                M. 139–l234–5678
                E. sychen©mumu,c0m
                W. mumu.design
                小红书号：mumu_xhs
                ISBN 978-7-115-12345-6
                ¥1,280,000 · 148×100
                2026-05-18 14:30
                Visit our gallery and workshop every weekend!
                Written by the artist in Kyoto.
            """.trimIndent(),
            back = ""
        )
        assertEquals("陈思远", typoCard.detectedName)
        assertTrue(typoCard.suggested(ContactType.EMAIL).any { it.method.value == "sychen@mumu.com" })
        assertTrue(typoCard.suggested(ContactType.WEBSITE).any { it.method.value == "mumu.design" })
        assertTrue(typoCard.suggestions.any { it.method.platform == "Xiaohongshu" && it.method.value == "mumu_xhs" })
        val cleanPhones = cleanMethods(typoCard.suggested(ContactType.PHONE).map { it.method }).map { it.value }
        assertTrue("Expected repaired mobile 138 0123 4567 in $cleanPhones", "+86 138 0123 4567" in cleanPhones)
        assertTrue("Expected repaired mobile 139 1234 5678 in $cleanPhones", "139 1234 5678" in cleanPhones)
        // ISBN, prices, dimensions, timestamps must NOT leak into phones; prose must NOT become company/role!
        assertEquals(2, cleanPhones.size)
        assertTrue("Prose leaked into companies: ${typoCard.companies}", typoCard.companies.isEmpty())
        assertTrue("Prose leaked into roles: ${typoCard.roles}", typoCard.roles.isEmpty())

        // 2. Priority ranking: explicit label beats earlier unlabeled guess; layout font size detects unlabeled Chinese name
        val boxes = listOf(
            TextBox("王安然", 60, 80, 320, 160), // height=80 (large headline)
            TextBox("Studio Guide", 60, 200, 320, 236), // height=36
            TextBox("公司：木木印社", 60, 250, 360, 286), // height=36 (explicit company)
            TextBox("职位：主理人", 60, 300, 360, 336), // height=36 (explicit role)
            TextBox("123 Market St", 60, 360, 360, 396),
            TextBox("Suite 400", 60, 405, 240, 441),
            TextBox("San Francisco, CA 94105", 60, 450, 420, 486)
        )
        val layoutText = boxes.joinToString("\n") { it.text }
        val layoutOpts = ContactOptions(layoutText, "", frontBoxes = boxes)
        assertEquals("王安然", layoutOpts.detectedName)
        assertEquals("木木印社", layoutOpts.companies.first())
        assertEquals("主理人", layoutOpts.roles.first())
        // 3-line address merged cleanly!
        assertEquals(
            listOf("123 Market St, Suite 400, San Francisco, CA 94105"),
            layoutOpts.suggested(ContactType.ADDRESS).map { it.method.value }
        )

        // 3. Offline QR vCard & MECARD parsing
        val vcard = """
            BEGIN:VCARD
            VERSION:3.0
            FN:林小明
            ORG:星辰科技;产品设计部
            TITLE:设计总监
            TEL;TYPE=CELL:+86 138 0013 8000
            TEL;TYPE=FAX:010-88889999
            EMAIL:lin@star.cn
            URL:https://github.com/linxm
            X-WECHAT:lin_wx
            ADR:;;建国路88号;北京;;100022;中国
            END:VCARD
        """.trimIndent()
        val parsedVcard = requireNotNull(parseQrPayload(vcard))
        assertEquals("林小明", parsedVcard.name)
        assertEquals("星辰科技", parsedVcard.company)
        assertEquals("产品设计部", parsedVcard.department)
        assertEquals("设计总监", parsedVcard.role)
        assertTrue(parsedVcard.methods.any { it.type == ContactType.PHONE && it.value == "+86 138 0013 8000" })
        assertFalse(parsedVcard.methods.any { it.type == ContactType.PHONE && "9999" in it.value })
        assertTrue(parsedVcard.methods.any { it.isFax && it.value == "010 8888 9999" })
        assertTrue(parsedVcard.methods.any { it.type == ContactType.EMAIL && it.value == "lin@star.cn" })
        assertTrue(parsedVcard.methods.any { it.platform == "GitHub" && it.value == "linxm" })
        assertTrue(parsedVcard.methods.any { it.type == ContactType.WECHAT && it.value == "lin_wx" })

        val mecard = requireNotNull(parseQrPayload("MECARD:N:Chen,Alice;ORG:Nori Press;TEL:+85223456789;EMAIL:alice@nori.art;URL:https://instagram.com/nori.art;;"))
        assertEquals("Alice Chen", mecard.name)
        assertEquals("Nori Press", mecard.company)
        assertTrue(mecard.methods.any { it.platform == "Instagram" && it.value == "@nori.art" })

        // QR fields feed cleanly into ContactOptions with highest priority
        val withQr = ContactOptions("Some blurry text", "", qrPayloads = listOf(vcard))
        assertEquals("林小明", withQr.detectedName)
        assertEquals("星辰科技", withQr.companies.first())
        assertEquals("产品设计部", withQr.departments.first())
        assertEquals("设计总监", withQr.roles.first())
    }

    @Test fun backSideDuplicateMatchingHandlesSparseTextCjkBoilerplateAndWideShift() {
        // 1. Sparse/pale Chinese postcard back matches by distinctive text even when visual pattern is weak/unusable
        val storedBack = PrintedText("POST CARD\n杭州西湖秋日留念，寄给阿哲，祝一路顺风！\n上海市静安区南京西路1266号\n王明 2026.11")
        // Live preview with 1-char OCR typo and missing boilerplate header
        val livePartialBack = PrintedText("杭州西湖秋日留念，寄给阿哲，祝一路顺风\n上海市静安区南京西路1268号")
        val textPrimaryScore = livePartialBack.score(storedBack, visual = 0f, colorDistance = 12, strictVisual = false, aspectCompatible = true)
        assertNotNull("Distinctive CJK back should match via text-primary path when visual is weak", textPrimaryScore)

        // 2. Boilerplate-only blank postcard backs MUST NOT false-match even with identical boilerplate text
        val blankTemplateA = PrintedText("POST CARD\nPLACE STAMP HERE\nPRINTED IN JAPAN\n明信片\n邮政编码\n贴邮票处")
        val blankTemplateB = PrintedText("POST CARD\nPLACE STAMP HERE\nPRINTED IN JAPAN\n明信片\n邮政编码\n贴邮票处")
        assertNull(
            "Blank boilerplate backs must not match via text-primary path",
            blankTemplateA.score(blankTemplateB, visual = 0.25f, colorDistance = 2, strictVisual = false)
        )
        assertNull(
            "Blank boilerplate backs must not match on moderate visual similarity",
            blankTemplateA.score(blankTemplateB, visual = 0.78f, colorDistance = 2, strictVisual = true)
        )

        // 3. Partial live read missing top name line does not self-veto when shared email/text confirms same back
        val fullBizBack = PrintedText("张伟\n产品总监\n星河科技有限公司\nzhangwei@star.example.cn\n+86 138 0013 8000")
        val liveClippedBack = PrintedText("产品总监\n星河科技有限公司\nzhangwei@star.example.cn\n+86 138 0013 8000")
        assertNotNull(
            "Clipped live preview with same email should not be falsely vetoed by guessed name",
            liveClippedBack.score(fullBizBack, visual = 0.20f, colorDistance = 18, strictVisual = false)
        )
        // Different colleague at same company is still strictly vetoed
        val colleagueBack = PrintedText("李敏\n产品总监\n星河科技有限公司\nlimin@star.example.cn\n+86 138 0013 9999")
        assertNull(colleagueBack.score(fullBizBack, visual = 0.92f, colorDistance = 4, strictVisual = true))

        // 4. CardPattern wide ±2 cell shift tolerance recovers shifted backs during library lookup
        fun shiftedPattern(dx: Int, dy: Int): CardPattern {
            val gray = ByteArray(48 * 48) { 242.toByte() }
            for (row in listOf(10, 16, 22, 28, 34)) {
                val y = row + dy
                for (x in (8 + dx)..(36 + dx)) {
                    if (x in 0..47 && y in 0..47) gray[y * 48 + x] = 65
                }
            }
            return CardPattern(gray)
        }
        val basePat = shiftedPattern(0, 0)
        val shifted2 = shiftedPattern(2, -2)
        assertTrue(basePat.usable && shifted2.usable)
        val wideAgree = basePat.agreement(shifted2, tracking = false, allowWideShift = true)
        val narrowAgree = basePat.agreement(shifted2, tracking = false, allowWideShift = false)
        assertTrue("Wide shift ($wideAgree) should recover shifted back much better than narrow ($narrowAgree)", wideAgree >= 0.85f && wideAgree > narrowAgree + 0.15f)

        // Plain paper still has neither usable nor hasDetail
        val blankPat = CardPattern(ByteArray(48 * 48) { 240.toByte() })
        assertFalse(blankPat.usable)
        assertFalse(blankPat.hasDetail)

        // 5. Tray duplicate detection catches re-scanning an armed front or staged card (visual & text)
        val traySig1 = Signature(ByteArray(432) { 235.toByte() }, basePat)
        val traySig2 = Signature(ByteArray(432) { 235.toByte() }, shifted2)
        val otherGray = ByteArray(48 * 48) { 240.toByte() }
        for (y in 8..38) for (x in 30..40) otherGray[y * 48 + x] = 50
        val unrelatedSig = Signature(ByteArray(432) { 120.toByte() }, CardPattern(otherGray))

        val trayProbes = listOf(
            TrayProbe(id = 10L, signature = traySig1, text = "京都岚山明信片 寄给小王 2026秋", aspect = 1.5f),
            TrayProbe(id = 20L, signature = unrelatedSig, text = "Berlin Museum Night Exhibition", aspect = 1.5f)
        )
        assertEquals(
            10L,
            findBestTrayMatch(traySig2, "京都岚山明信片 寄给小王 2026秋", trayProbes, queryAspect = 1.48f)
        )
        // Even with weak/blank pattern, distinctive text still finds tray duplicate
        val weakWhiteSig = Signature(ByteArray(432) { 235.toByte() }, blankPat)
        assertEquals(
            10L,
            findBestTrayMatch(weakWhiteSig, "京都岚山明信片 寄给小王 2026秋", trayProbes, queryAspect = 1.5f)
        )
        assertNull(
            findBestTrayMatch(weakWhiteSig, "完全不相关的另一张明信片内容", trayProbes, queryAspect = 1.5f)
        )

        // 6. Rotation-invariant aspect ratio compatibility
        assertTrue(aspectsCompatible(1.5f, 1f / 1.5f))
        assertTrue(aspectsCompatible(1.5f, 1.42f))
        assertFalse(aspectsCompatible(1.0f, 2.2f))
    }

    @Test fun flashModeCyclesOffOnTorch() {
        assertEquals(FlashMode.ON, FlashMode.OFF.next())
        assertEquals(FlashMode.TORCH, FlashMode.ON.next())
        assertEquals(FlashMode.OFF, FlashMode.TORCH.next())
    }

    @Test fun ppOcrHelpersAlignDimensionsUnclipAndDecodeCtc() {
        assertEquals(32, alignDetDimension(10))
        assertEquals(96, alignDetDimension(100))
        assertEquals(960, alignDetDimension(1400))
        assertEquals(13.333f, unclipDistance(100f, 20f, 1.6f), 0.02f)

        val dict = listOf("你", "好", "A", "B") // indices: 0=blank, 1=你, 2=好, 3=A, 4=B, 5=space
        // CTC collapse: [0, 1, 1, 2, 0, 5, 3, 0, 3, 4] -> "你好 AA" -> "你好 AAB"
        val (tokText, tokConf) = decodeCtcTokens(
            argmaxIds = intArrayOf(0, 1, 1, 2, 0, 5, 3, 0, 3, 4),
            confidences = floatArrayOf(0.99f, 0.90f, 0.80f, 0.95f, 0.99f, 0.85f, 0.92f, 0.99f, 0.88f, 0.90f),
            dict = dict
        )
        assertEquals("你好 AAB", tokText)
        assertEquals((0.90f + 0.95f + 0.85f + 0.92f + 0.88f + 0.90f) / 6f, tokConf, 1e-4f)

        // Post-softmax probability tensor (6 classes, 4 timesteps: [1, 1, 5, 3] -> "你 A")
        val numClasses = dict.size + 2
        val probs = FloatArray(4 * numClasses) { 0.01f }
        fun setProb(t: Int, cls: Int, p: Float) {
            for (c in 0 until numClasses) probs[t * numClasses + c] = (1f - p) / (numClasses - 1)
            probs[t * numClasses + cls] = p
        }
        setProb(0, 1, 0.94f)
        setProb(1, 1, 0.91f) // duplicate collapses
        setProb(2, 5, 0.86f) // space
        setProb(3, 3, 0.96f)
        val (probText, probConf) = decodeCtcLogits(probs, offset = 0, timeSteps = 4, numClasses = numClasses, dict = dict)
        assertEquals("你 A", probText)
        assertEquals((0.94f + 0.86f + 0.96f) / 3f, probConf, 1e-3f)

        // Raw unnormalized logits (should automatically apply softmax for confidence)
        val logits = FloatArray(3 * numClasses) { -2.0f }
        logits[0 * numClasses + 1] = 6.0f // 你
        logits[1 * numClasses + 0] = 6.0f // blank
        logits[2 * numClasses + 2] = 6.0f // 好
        val (logitText, logitConf) = decodeCtcLogits(logits, offset = 0, timeSteps = 3, numClasses = numClasses, dict = dict)
        assertEquals("你好", logitText)
        assertTrue("Expected softmax confidence > 0.95, got $logitConf", logitConf > 0.95f)
    }

    @Test fun barcodeFormatHelpersNormalizeAndClassify2D() {
        assertEquals("QR_CODE", normalizeBarcodeFormat("qr"))
        assertEquals("CODE_128", normalizeBarcodeFormat("Code128"))
        assertEquals("EAN_13", normalizeBarcodeFormat("EAN13"))
        assertEquals("DATA_MATRIX", normalizeBarcodeFormat("DataMatrix"))
        assertEquals("PDF_417", normalizeBarcodeFormat("PDF417"))
        assertEquals("AZTEC", normalizeBarcodeFormat("aztec"))

        assertTrue(is2DBarcodeFormat("QR_CODE"))
        assertTrue(is2DBarcodeFormat("AZTEC"))
        assertTrue(is2DBarcodeFormat("DataMatrix"))
        assertFalse(is2DBarcodeFormat("CODE_128"))
        assertFalse(is2DBarcodeFormat("EAN_13"))
        assertFalse(is2DBarcodeFormat("PDF_417"))

        assertEquals("QR Code", formatBarcodeDisplayName("QR"))
        assertEquals("Code 128", formatBarcodeDisplayName("CODE128"))
        assertEquals("EAN-13", formatBarcodeDisplayName("EAN13"))

        val cleaned = cleanCardBarcodes(
            listOf(
                CardBarcode("qr", "https://example.org"),
                CardBarcode("QR_CODE", "  https://example.org  ", back = true),
                CardBarcode("Code128", "VIP889900"),
                CardBarcode("EAN_13", "   ")
            )
        )
        assertEquals(2, cleaned.size)
        assertEquals("QR_CODE", cleaned[0].format)
        assertEquals("CODE_128", cleaned[1].format)
    }

    @Test fun generalCardClassifierAndFieldExtractorsHandleMultipleCardTypes() {
        // 1. Postcard with publisher phone on back remains POSTCARD
        val postcardType = classifyCardType(
            frontText = "Kyoto Autumn",
            backText = "POST CARD\nPLACE STAMP HERE\nNational Art Museum\n2026-10-12\nTel: +81 75-1234-5678",
            frontAspect = 1.48f
        )
        assertEquals(CardType.POSTCARD, postcardType)
        val postcardFields = extractCardFields(
            CardType.POSTCARD,
            "National Art Museum\n2026-10-12"
        )
        assertTrue(postcardFields.any { it.key == "location" && "National Art Museum" in it.value })
        assertTrue(postcardFields.any { it.key == "date" && it.value == "2026-10-12" })

        // 2. Business card with name, role, org, email, phone -> BUSINESS
        val bizType = classifyCardType(
            frontText = "Alice Chen\nCreative Director\nNori Design Studio\nalice@nori.art\n+852 2345 6789",
            frontAspect = 1.75f
        )
        assertEquals(CardType.BUSINESS, bizType)

        // 3. Exhibition / concert ticket with Aztec barcode, seat, venue, date, price -> TICKET
        val ticketText = "上海博物馆 特展门票\n2026-08-20 14:30\nA区 3排12号\n票价 ¥120\n票号: TK20260820"
        val ticketBarcodes = listOf(CardBarcode("AZTEC", "TK20260820"))
        assertEquals(CardType.TICKET, classifyCardType(ticketText, barcodes = ticketBarcodes, frontAspect = 2.2f))
        val ticketFields = extractCardFields(CardType.TICKET, ticketText, barcodes = ticketBarcodes)
        assertEquals("2026-08-20 14:30", ticketFields.first { it.key == "event_date" }.value)
        assertTrue("上海博物馆" in ticketFields.first { it.key == "venue" }.value)
        assertTrue("3排12号" in ticketFields.first { it.key == "seat" }.value)
        assertTrue("120" in ticketFields.first { it.key == "price" }.value)
        assertEquals("TK20260820", ticketFields.first { it.key == "ticket_no" }.value)

        // 4. Membership card with Code 128 barcode & expiry -> MEMBERSHIP with card_no fallback from barcode
        val memberText = "尊享会员卡\n黑金卡\n有效期至: 2028-12-31"
        val memberBarcodes = listOf(CardBarcode("CODE_128", "622888001234"))
        assertEquals(CardType.MEMBERSHIP, classifyCardType(memberText, barcodes = memberBarcodes, frontAspect = 1.58f))
        val memberFields = extractCardFields(CardType.MEMBERSHIP, memberText, barcodes = memberBarcodes)
        assertEquals("622888001234", memberFields.first { it.key == "card_no" }.value)
        assertEquals("黑金卡", memberFields.first { it.key == "tier" }.value)
        assertEquals("2028-12-31", memberFields.first { it.key == "expiry" }.value)

        // 5. Collectible card -> COLLECTIBLE
        val collectibleText = "Limited Edition Promo Card\nSSR\nNo. 024/300"
        assertEquals(CardType.COLLECTIBLE, classifyCardType(collectibleText, frontAspect = 1.40f))
        val collectibleFields = extractCardFields(CardType.COLLECTIBLE, collectibleText)
        assertTrue(collectibleFields.any { it.key == "edition" && "024/300" in it.value })
        assertTrue(collectibleFields.any { it.key == "rarity" && ("SSR" in it.value || "Limited Edition" in it.value) })
    }

    @Test fun generalCardFilteringSearchAndBackupJsonPreserveTypesFieldsAndBarcodes() {
        val ticket = Card(
            id = 11L,
            created = 1700000100000L,
            front = Side("t.jpg", raw = "RAW OCR SECRET", state = "ready", aspect = 2.1f),
            back = null,
            signature = sig,
            title = "Ghibli Exhibition",
            cardType = CardType.TICKET,
            fields = listOf(
                CardField("venue", "Tokyo Art Museum"),
                CardField("seat", "Row 4 Seat 18")
            ),
            barcodes = listOf(CardBarcode("CODE_128", "TKT-998877"))
        )
        val postcard = Card(
            id = 12L,
            created = 1700000200000L,
            front = Side("p.jpg", state = "ready", aspect = 1.5f),
            back = null,
            signature = sig,
            title = "Kyoto Bridge",
            cardType = CardType.POSTCARD
        )
        val all = listOf(ticket, postcard)

        // Type filter chip
        assertEquals(listOf(11L), all.filter { it.matches("", emptyList(), typeFilter = CardType.TICKET) }.map { it.id })
        assertEquals(listOf(12L), all.filter { it.matches("", emptyList(), typeFilter = CardType.POSTCARD) }.map { it.id })
        // Field filters: TYPE & DETAIL (matches both fields and barcodes)
        assertEquals(listOf(11L), all.filter { it.matches("", emptyList(), listOf(CardFilter(FilterField.TYPE, "ticket"))) }.map { it.id })
        assertEquals(listOf(11L), all.filter { it.matches("", emptyList(), listOf(CardFilter(FilterField.DETAIL, "Tokyo Art"))) }.map { it.id })
        assertEquals(listOf(11L), all.filter { it.matches("", emptyList(), listOf(CardFilter(FilterField.DETAIL, "TKT-998877"))) }.map { it.id })
        // Free-text query searches fields & barcodes
        assertTrue(ticket.matches("TKT-998877", emptyList()))
        assertTrue(ticket.matches("Row 4", emptyList()))
        // Filter options include Type & Detail
        assertEquals(2, filterOptionsFor(all, FilterField.TYPE).size)
        assertTrue(filterOptionsFor(all, FilterField.DETAIL).any { it.value == "Tokyo Art Museum" })

        // Backup JSON persists cardType, fields, barcodes while omitting raw OCR
        val json = buildBackupJson(listOf(ticket), mapOf("t.jpg" to "images/ticket_front.jpg"), exportedAt = 1700000500000L)
        assertTrue("\"cardType\": \"ticket\"" in json)
        assertTrue("\"key\": \"venue\"" in json)
        assertTrue("\"value\": \"Tokyo Art Museum\"" in json)
        assertTrue("\"format\": \"CODE_128\"" in json)
        assertTrue("\"value\": \"TKT-998877\"" in json)
        assertFalse("RAW OCR SECRET" in json)
    }

    @Test fun constrained3DRectangleSolverRecoversTrueRatioUnderNoisyTiltsAndSlopedCards() {
        val wRaw = 4096
        val hRaw = 2304
        val f = 2790.3
        fun makeRawQuad(
            cardW: Double,
            cardH: Double,
            pitchDeg: Double,
            slopeDeg: Double,
            yawDeg: Double = 8.0,
            noisePx: Double = 0.0
        ): Pair<Quad, CameraOptics> {
            val p = Math.toRadians(pitchDeg)
            val s = Math.toRadians(slopeDeg)
            val y = Math.toRadians(yawDeg)
            val hCam = 0.40
            val cyW = hCam * kotlin.math.tan(p)
            val offs = listOf(noisePx to -noisePx, -noisePx to noisePx, noisePx to noisePx, -noisePx to -noisePx)
            val rawPts = listOf(
                -cardW / 2000.0 to cardH / 2000.0,
                cardW / 2000.0 to cardH / 2000.0,
                cardW / 2000.0 to -cardH / 2000.0,
                -cardW / 2000.0 to -cardH / 2000.0
            ).mapIndexed { idx, (lx, ly) ->
                val rx = lx * kotlin.math.cos(y) - ly * kotlin.math.sin(y)
                val ry = lx * kotlin.math.sin(y) + ly * kotlin.math.cos(y)
                val wx = rx
                val wy = cyW + ry * kotlin.math.cos(s)
                val wz = ry * kotlin.math.sin(s)
                val vx = wx; val vy = wy; val vz = wz - hCam
                val cx = vx
                val cy = -kotlin.math.cos(p) * vy - kotlin.math.sin(p) * vz
                val cz = kotlin.math.sin(p) * vy - kotlin.math.cos(p) * vz
                val u = (cx / cz) * f / hRaw + 0.5
                val v = (cy / cz) * f / wRaw + 0.5
                PointF((v + offs[idx].first / wRaw).toFloat(), (1.0 - u + offs[idx].second / hRaw).toFloat())
            }
            val gRaw = Gravity3D(kotlin.math.sin(p), 0.0, kotlin.math.cos(p))
            val optics = CameraOptics(6.68, 9.8058, 7.3544, calibratedFocalRatio = f / wRaw, gravity = gRaw)
            return Quad(rawPts) to optics
        }

        // 1. Tilted 35° desk postcard with 22px corner noise (raw 2D fallback is squashed ~1.73, solver recovers ~1.48)
        val (noisyDeskQ, noisyDeskO) = makeRawQuad(148.0, 100.0, pitchDeg = 35.0, slopeDeg = 0.0, noisePx = 22.0)
        val (dw, dh) = CardGeometry.size(noisyDeskQ, wRaw, hRaw, 2400, noisyDeskO)
        assertEquals(1.48, dw.toDouble() / dh, 0.08)

        // 2. Handheld / propped card sloped +20° and -20° relative to horizontal table
        val (posSlopeQ, posSlopeO) = makeRawQuad(148.0, 100.0, pitchDeg = 35.0, slopeDeg = 20.0, noisePx = 10.0)
        val (pw, ph) = CardGeometry.size(posSlopeQ, wRaw, hRaw, 2400, posSlopeO)
        assertEquals(1.48, pw.toDouble() / ph, 0.09)

        val (negSlopeQ, negSlopeO) = makeRawQuad(148.0, 100.0, pitchDeg = 35.0, slopeDeg = -20.0, noisePx = 10.0)
        val (nw, nh) = CardGeometry.size(negSlopeQ, wRaw, hRaw, 2400, negSlopeO)
        assertEquals(1.48, nw.toDouble() / nh, 0.09)

        // 3. Long ticket (220x100 = 2.2) at 35° tilt with noise must NOT squash to 2.55
        val (ticketQ, ticketO) = makeRawQuad(220.0, 100.0, pitchDeg = 35.0, slopeDeg = 0.0, noisePx = 18.0)
        val (tw, th) = CardGeometry.size(ticketQ, wRaw, hRaw, 2400, ticketO)
        assertEquals(2.20, tw.toDouble() / th, 0.12)
    }

    @Test fun fuseMultiScriptLinesHandlesPpOcrV5AndMlKitWithoutCrashing() {
        // Reproduces the exact live-device crash when PP-OCRv5 (scriptIndex = 5) runs alongside ML Kit (0..4)
        // on a card with >= 8 dominant Latin/Hanzi characters (dominantNonRare = true).
        val candidates = listOf(
            OcrLineCandidate(
                text = "林小明 · 资深产品设计师",
                left = 40, top = 40, right = 540, bottom = 100,
                confidence = 0.96f, scriptIndex = 5
            ),
            OcrLineCandidate(
                text = "林小朋 产品设计",
                left = 42, top = 42, right = 538, bottom = 98,
                confidence = 0.80f, scriptIndex = 1,
                elements = listOf(
                    OcrToken("林小朋", 42, 42, 220, 98, 0.80f, 1),
                    OcrToken("产品设计", 260, 42, 538, 98, 0.78f, 1)
                )
            ),
            OcrLineCandidate(
                text = "Lin",
                left = 42, top = 42, right = 200, bottom = 98,
                confidence = 0.65f, scriptIndex = 0,
                elements = listOf(OcrToken("Lin", 42, 42, 200, 98, 0.65f, 0))
            ),
            OcrLineCandidate(
                text = "Nori Design Studio",
                left = 40, top = 120, right = 480, bottom = 170,
                confidence = 0.94f, scriptIndex = 5
            ),
            OcrLineCandidate(
                text = "Nori Design Studio",
                left = 40, top = 120, right = 480, bottom = 170,
                confidence = 0.92f, scriptIndex = 0,
                elements = listOf(
                    OcrToken("Nori", 40, 120, 160, 170, 0.92f, 0),
                    OcrToken("Design", 170, 120, 320, 170, 0.92f, 0),
                    OcrToken("Studio", 330, 120, 480, 170, 0.92f, 0)
                )
            ),
            OcrLineCandidate(
                text = "alice@nori.studio",
                left = 40, top = 190, right = 460, bottom = 235,
                confidence = 0.95f, scriptIndex = 0,
                elements = listOf(OcrToken("alice@nori.studio", 40, 190, 460, 235, 0.95f, 0))
            ),
            // Lone hallucinated Korean line on a Chinese/English card should still be penalized by page prior.
            OcrLineCandidate(
                text = "한",
                left = 40, top = 120, right = 480, bottom = 170,
                confidence = 0.70f, scriptIndex = 3
            )
        )
        val fused = fuseMultiScriptLines(candidates, pageWidth = 1000)
        assertEquals(3, fused.size)
        assertEquals("林小明 · 资深产品设计师", fused[0].text)
        assertEquals("Nori Design Studio", fused[1].text)
        assertEquals("alice@nori.studio", fused[2].text)
    }

    @Test fun flexibleMultiValueNamesRolesAndOrganizationsExtractFilterAndShareCleanly() {
        // Bilingual business card with stacked Chinese + English names, multiple titles, and multiple organizations.
        val opts = ContactOptions(
            front = "林小明\nAlice Lin\n产品总监\n星辰科技有限公司\nalice.lin@star.studio",
            back = "Visiting Professor\nNori Design Studio"
        )
        assertTrue("Expected Chinese name in ${opts.detectedNames}", "林小明" in opts.detectedNames)
        assertTrue("Expected English name in ${opts.detectedNames}", "Alice Lin" in opts.detectedNames)
        assertTrue("Expected Chinese role in ${opts.roles}", "产品总监" in opts.roles)
        assertTrue("Expected English role in ${opts.roles}", "Visiting Professor" in opts.roles)
        assertTrue("Expected Chinese company in ${opts.companies}", "星辰科技有限公司" in opts.companies)
        assertTrue("Expected English company in ${opts.companies}", "Nori Design Studio" in opts.companies)

        // Extra value collector keeps distinct values and avoids contained duplicates.
        assertEquals(
            listOf("Alice Lin"),
            collectExtraFieldValues(listOf("林小明"), listOf("林小明", "Alice Lin", "alice lin"), limit = 2)
        )
        assertEquals(
            emptyList<String>(),
            collectExtraFieldValues(listOf("林小明 Alice Lin"), listOf("林小明", "Alice Lin"), limit = 2)
        )

        // Multi-value Card fields integrate with allNames/allRoles/allCompanies, filters, options, and share text.
        val card = Card(
            id = 42L,
            created = 1700000000000L,
            front = Side("f.jpg", state = "ready"),
            back = null,
            signature = sig,
            name = "林小明",
            role = "产品总监",
            company = "星辰科技有限公司",
            fields = listOf(
                CardField("name", "Alice Lin", label = "English name"),
                CardField("role", "Visiting Professor"),
                CardField("company", "Nori Design Studio")
            )
        )
        assertEquals(listOf("林小明", "Alice Lin"), card.allNames)
        assertEquals(listOf("产品总监", "Visiting Professor"), card.allRoles)
        assertEquals(listOf("星辰科技有限公司", "Nori Design Studio"), card.allCompanies)
        assertTrue(card.matches("", emptyList(), listOf(CardFilter(FilterField.NAME, "Alice"))))
        assertTrue(card.matches("", emptyList(), listOf(CardFilter(FilterField.ROLE, "Professor"))))
        assertTrue(card.matches("", emptyList(), listOf(CardFilter(FilterField.COMPANY, "Nori"))))
        assertEquals(
            setOf("林小明", "Alice Lin"),
            filterOptionsFor(listOf(card), FilterField.NAME).map { it.value }.toSet()
        )
        val shared = formatCardShareText(card)
        assertTrue("English name: Alice Lin" in shared)
        assertTrue("Job title: Visiting Professor" in shared)
        assertTrue("Organization: Nori Design Studio" in shared)
    }

    @Test fun sameCompanyColleaguesAndLogoOnlyBusinessFrontsDoNotFalseMatch() {
        // 1. Two colleagues at the same company with identical company name, address, website,
        // and switchboard landline — differing only in name & job title (no personal emails/mobiles).
        val colleagueA = PrintedText(
            "星辰科技集团有限公司\n北京市朝阳区建国路88号SOHO现代城A座1808室\nwww.star-tech.com\nTel: +86 10 8888 6666\n张伟\n产品总监"
        )
        val colleagueB = PrintedText(
            "星辰科技集团有限公司\n北京市朝阳区建国路88号SOHO现代城A座1808室\nwww.star-tech.com\nTel: +86 10 8888 6666\n李明\n市场经理"
        )
        assertNull(
            "Same-company colleagues sharing company/address/landline must NOT false-match",
            colleagueB.score(colleagueA, visual = 0.88f, colorDistance = 6, strictVisual = true)
        )
        assertNull(colleagueB.quickTextSimilarity(colleagueA))

        // 2. Timed-out / blank live preview OCR must NOT blindly match a text-heavy business card on visual template alone.
        val blankLive = PrintedText("")
        assertNull(
            "Blank live OCR must not match text-rich corporate card on visual template similarity",
            blankLive.score(colleagueA, visual = 0.88f, colorDistance = 5, strictVisual = true)
        )
        // Pure artwork postcards (no text on either side) still match visually.
        assertNotNull(
            "Textless artwork postcards should still match visually",
            blankLive.score(PrintedText(""), visual = 0.90f, colorDistance = 4, strictVisual = true)
        )

        // 3. Shared logo-only corporate front of a double-sided BUSINESS card must NOT false-match other employees' cards.
        val corpCard = Card(
            id = 99L,
            created = 1700000000000L,
            front = Side("corp_f.jpg", raw = "STAR TECH\n星辰科技", state = "ready"),
            back = Side("corp_b.jpg", raw = "张伟\n产品总监\nzhangwei@star-tech.com\n+86 138 0013 8000", state = "ready"),
            signature = sig,
            name = "张伟",
            role = "产品总监",
            company = "星辰科技",
            cardType = CardType.BUSINESS
        )
        assertNull(
            "Logo-only front of double-sided business card should not trigger Matching design for colleagues",
            selectBestLibraryMatch(
                liveRaw = "STAR TECH\n星辰科技",
                candidates = listOf(MatchCandidate(corpCard, isBack = false, side = corpCard.front, visual = 0.95f))
            )
        )
        // Re-scanning the exact same person's back STILL catches the real duplicate!
        val matchedSameBack = selectBestLibraryMatch(
            liveRaw = "张伟\n产品总监\nzhangwei@star-tech.com\n+86 138 0013 8000",
            candidates = listOf(MatchCandidate(corpCard, isBack = true, side = corpCard.back!!, visual = 0.88f))
        )
        assertEquals(99L, matchedSameBack?.card?.id)
        assertEquals(true, matchedSameBack?.isBack)
    }

    @Test fun phoneAndFaxAreCleanlySeparatedAcrossFormats() {
        val hkCard = ContactOptions(
            front = """
                Star Harbour Holdings Ltd.
                T +852 2345 6789 F +852 2345 6790
                D: +852 2345 6701 M: +852 9123 4567
                电话：010-88888888 传真：010-88889999
                傳真 +852 2345 6791
                +852 2345 6792 (Fax)
                Block F 12/F, 100 Queen's Road, Hong Kong
            """.trimIndent(),
            back = ""
        )
        val cleaned = cleanMethods(hkCard.suggestions.map { it.method })
        val phones = cleaned.filter { it.type == ContactType.PHONE }.map { it.value }
        val faxes = cleaned.filter { it.isFax }.map { it.value }
        val addresses = cleaned.filter { it.type == ContactType.ADDRESS }.map { it.value }

        assertTrue("Expected T phone in $phones", "+852 2345 6789" in phones)
        assertTrue("Expected D phone in $phones", "+852 2345 6701" in phones)
        assertTrue("Expected M phone in $phones", "+852 9123 4567" in phones)
        assertTrue("Expected CN phone in $phones", "010 8888 8888" in phones)
        assertFalse("Fax leaked into phones: $phones", phones.any { "6790" in it || "6791" in it || "6792" in it || "9999" in it })

        assertTrue("Expected inline F fax in $faxes", "+852 2345 6790" in faxes)
        assertTrue("Expected CN fax in $faxes", "010 8888 9999" in faxes)
        assertTrue("Expected Traditional fax in $faxes", "+852 2345 6791" in faxes)
        assertTrue("Expected trailing (Fax) in $faxes", "+852 2345 6792" in faxes)

        assertTrue(
            "Address containing 'Block F 12/F' must stay intact: $addresses",
            addresses.any { "Block F 12/F" in it && "Queen's Road" in it }
        )
    }

    @Test fun trackerAndSignatureAvoidWhiteCardFlickerWithoutBreakingSwaps() {
        // 1. Pale card hovering across the CardPattern.usable threshold stays on the same track
        // while a genuine swap from blank paper to a printed card still invalidates the track.
        fun palePattern(contrastDelta: Int): CardPattern {
            val gray = ByteArray(48 * 48) { 235.toByte() }
            for (y in 8..38 step 6) {
                for (x in 8..36) {
                    if (y % 12 == 2) gray[y * 48 + x] = (235 - contrastDelta).toByte()
                }
            }
            return CardPattern(gray)
        }
        val soft = palePattern(14)   // hasDetail=true, usable=false
        val crisp = palePattern(45)  // hasDetail=true, usable=true
        val blank = CardPattern(ByteArray(48 * 48) { 235.toByte() })
        assertTrue(soft.hasDetail)
        assertFalse(soft.usable)
        assertTrue(crisp.usable)
        assertFalse(blank.hasDetail)
        val softSig = Signature(ByteArray(432) { 230.toByte() }, soft)
        val crispSig = Signature(ByteArray(432) { 230.toByte() }, crisp)
        val blankSig = Signature(ByteArray(432) { 230.toByte() }, blank)
        assertTrue("Borderline pale card must not drop track when contrast fluctuates", softSig.sameTrack(crispSig))
        assertTrue("Symmetric hysteresis check", crispSig.sameTrack(softSig))
        assertFalse("Blank card swapped for printed card must still break track", blankSig.sameTrack(crispSig))

        // 2. updateTracked holds a locked card across a single optical-flow miss without blinking off.
        val tracker = Tracker()
        val det = Detection(shape, crispSig)
        tracker.update(listOf(det))
        val locked = tracker.update(listOf(det)).single()
        val (held, needsDiscovery) = tracker.updateTracked { null }
        assertTrue("Optical flow miss should request a discovery frame", needsDiscovery)
        assertEquals("Locked card must stay visible across a 1-frame track glitch", 1, held.size)
        assertEquals(locked.id, held.single().id)
        val reconfirmed = tracker.update(listOf(det)).single()
        assertEquals("Re-confirming on discovery must preserve target ID", locked.id, reconfirmed.id)
        assertEquals(0, reconfirmed.recovered)

        // 3. Coherent scale/approach (all 4 corners expanding outward, dx=dy=0) snaps cleanly in 2 frames without sluggish creep.
        val expanded = Quad(
            listOf(
                PointF(shape.points[0].x - 0.015f, shape.points[0].y - 0.015f),
                PointF(shape.points[1].x + 0.015f, shape.points[1].y - 0.015f),
                PointF(shape.points[2].x + 0.015f, shape.points[2].y + 0.015f),
                PointF(shape.points[3].x - 0.015f, shape.points[3].y + 0.015f)
            )
        )
        val expDet = Detection(expanded, crispSig)
        tracker.update(listOf(expDet))
        val after2 = tracker.update(listOf(expDet)).single()
        val remaining = after2.quad.points.indices.maxOf { i -> after2.quad.points[i].distance(expanded.points[i]) }
        assertTrue("Expected coherent zoom/scale to converge quickly within 2 frames, remaining=$remaining", remaining < 0.004f)
    }

    @Test fun universalSpatialExtractionScriptBoundariesDedupAndPluggableModels() = kotlinx.coroutines.runBlocking {
        // 1. Statistical minority-script noise pruning drops isolated logo hallucinations while keeping real Korean cards.
        val cjkLatCard = listOf(
            OcrLineCandidate("ACME ENGINEERING LTD.", 40, 20, 620, 70, 0.94f, scriptIndex = 5),
            OcrLineCandidate("張明理", 40, 90, 240, 140, 0.95f, scriptIndex = 5),
            OcrLineCandidate("Project Director", 40, 150, 360, 190, 0.93f, scriptIndex = 0),
            OcrLineCandidate("শা", 720, 20, 760, 60, 0.78f, scriptIndex = 4),
            OcrLineCandidate("마", 710, 400, 750, 440, 0.75f, scriptIndex = 3)
        )
        val pruned = fuseMultiScriptLines(cjkLatCard, pageWidth = 800).map { it.text }
        assertFalse("Isolated Indic logo noise must be pruned: $pruned", pruned.any { "শা" in it })
        assertFalse("Isolated Hangul logo noise must be pruned: $pruned", pruned.any { "마" in it })
        assertTrue("Clean primary lines must remain: $pruned", "張明理" in pruned && "ACME ENGINEERING LTD." in pruned)

        val realKoreanCard = listOf(
            OcrLineCandidate("김민수", 40, 40, 220, 90, 0.92f, scriptIndex = 3),
            OcrLineCandidate("디자인 팀장", 40, 100, 300, 140, 0.91f, scriptIndex = 3),
            OcrLineCandidate("서울 디자인 스튜디오", 40, 160, 420, 200, 0.90f, scriptIndex = 3),
            OcrLineCandidate("minsu@seoul.design", 40, 220, 420, 260, 0.95f, scriptIndex = 0)
        )
        val krFused = fuseMultiScriptLines(realKoreanCard, pageWidth = 800).map { it.text }
        assertTrue("Real Korean card text must be preserved: $krFused", "김민수" in krFused && "디자인 팀장" in krFused)

        // 2. Spatial key-value binding, Direct-line vs LINE disambiguation, compact Fax, affixed & glued bilingual names, multi-line orgs.
        val hkFront = """
            CONSTRUCTION
            INDUSTRY COUNCIL
            建造業議會
            黃春權博士工程師
            Ir Dr. George WONG
            高級經理-行業發展
            Senior Manager - Industry Development
            直線Direct line:(852)28802413
            Fax傳真
            (852) 2100 9090
            Mobile 手提電話
            (852) 6071 1044
            傳真F+85227212393
            E georgewong@cic.hk
        """.trimIndent()
        val hkOpts = ContactOptions(hkFront, "")
        assertTrue("Expected Chinese name 黃春權 in ${hkOpts.detectedNames}", "黃春權" in hkOpts.detectedNames)
        assertTrue("Expected English name George WONG in ${hkOpts.detectedNames}", "George WONG" in hkOpts.detectedNames)
        assertFalse("Label must not leak into names: ${hkOpts.detectedNames}", hkOpts.detectedNames.any { "Mobile" in it || "手提" in it })
        assertFalse("Affixed name must not leak into roles: ${hkOpts.roles}", hkOpts.roles.any { "黃春權" in it })
        assertTrue("Multi-line org reconstructed: ${hkOpts.companies}", hkOpts.companies.any { it.equals("CONSTRUCTION INDUSTRY COUNCIL", ignoreCase = true) })
        assertTrue("CJK institution recognized: ${hkOpts.companies}", "建造業議會" in hkOpts.companies)
        assertTrue("Department split from role: ${hkOpts.departments}", hkOpts.departments.any { "Industry Development" in it })
        val cleanedHk = cleanMethods(hkOpts.suggestions.map { it.method })
        assertFalse("Direct line must NOT be misclassified as LINE messenger: $cleanedHk", cleanedHk.any { it.platform == "LINE" })
        assertTrue("Direct line must be PHONE: $cleanedHk", cleanedHk.any { it.type == ContactType.PHONE && "2880" in it.value })
        assertTrue("Stacked Fax label binds next-line number as Fax: $cleanedHk", cleanedHk.any { it.isFax && "2100" in it.value })
        assertTrue("Compact 傳真F+ prefix recognized as Fax: $cleanedHk", cleanedHk.any { it.isFax && "2721" in it.value })
        assertFalse("Confirmed Fax must not also appear in PHONE: $cleanedHk", cleanedHk.any { it.type == ContactType.PHONE && ("2100" in it.value || "2721" in it.value) })

        // 3. Glued mixed-script bilingual names + multi-line org + exhibition organizer card stays BUSINESS (not TICKET).
        val expoDoc = CardDocument(
            frontText = """
                COMASIA
                LIMITED
                Ed Li李鴻鈞
                董事
                Project Manager
                T (852) 2700 6726 F(852) 2700 6727
                E edli@comasia.com.hk
            """.trimIndent(),
            backText = "WE ORGANIZE A SERIES OF\nWORLD-CLASS TRADE EXHIBITIONS\nHONG KONG CONVENTION & EXHIBITION CENTRE\nEXHIBITION EXPO"
        )
        val expoExtracted = CardExtractionPipeline.extract(expoDoc)
        assertEquals("Exhibition company business card must remain BUSINESS", CardType.BUSINESS, expoExtracted.cardType)
        assertTrue("Expected 李鴻鈞 in ${expoExtracted.names}", "李鴻鈞" in expoExtracted.names)
        assertTrue("Expected Ed Li in ${expoExtracted.names}", "Ed Li" in expoExtracted.names)
        assertFalse("Standalone role 董事 must not leak into names: ${expoExtracted.names}", "董事" in expoExtracted.names)
        assertFalse("All-caps slogan must not leak into names: ${expoExtracted.names}", expoExtracted.names.any { "WORLD-CLASS" in it })
        assertTrue("Multi-line COMASIA LIMITED reconstructed: ${expoExtracted.companies}", expoExtracted.companies.any { it.equals("COMASIA LIMITED", ignoreCase = true) })
        assertTrue("Compact F(852) recognized as Fax: ${expoExtracted.methods}", expoExtracted.methods.any { it.isFax && "6727" in it.value })

        // 4. Near-duplicate clustering collapses OCR typo variants while keeping distinct bilingual names.
        val clustered = clusterCanonicalStrings(
            listOf(
                50 to "Empire Group Holdings Limte",
                50 to "Empire Group Holdings Limited",
                50 to "Empire Group Holdings Limited",
                50 to "希国集團控股有限公司",
                50 to "帝國集團控股有限公司",
                50 to "帝國集團控股有限公司"
            )
        )
        assertEquals(2, clustered.size)
        assertTrue("Empire Group Holdings Limited" in clustered)
        assertTrue("帝國集團控股有限公司" in clustered)

        // 5. Pluggable local LLM & ONNX TokenSpan extractors integrate via CardExtractionPipeline with grounding guard.
        val mockLlm = PromptCardExtractor(
            backend = object : LocalLlmBackend {
                override val id = "mock-local-slm"
                override val displayName = "Mock Local SLM"
                override val available = true
                override suspend fun generate(systemPrompt: String, userPrompt: String): String =
                    """
                    ```json
                    {
                      "type": "business",
                      "names": ["陳大文", "David Chan", "Hallucinated Person"],
                      "roles": ["Technical Director"],
                      "departments": ["BIM Division"],
                      "companies": ["Contech Lab"],
                      "phones": ["+852 9123 4567", "+852 9999 0000"],
                      "faxes": ["+852 2123 4568"],
                      "emails": ["dchan@contech.hk"]
                    }
                    ```
                    """.trimIndent()
            }
        )
        val modelDoc = CardDocument(
            frontText = "Contech Lab\n陳大文 David Chan\nTechnical Director\nBIM Division\nT +852 9123 4567\nF +852 2123 4568\ndchan@contech.hk"
        )
        val modelOut = requireNotNull(mockLlm.extract(modelDoc))
        assertTrue("Grounded names kept: ${modelOut.names}", "陳大文" in modelOut.names && "David Chan" in modelOut.names)
        assertFalse("Hallucinated name rejected by grounding guard: ${modelOut.names}", "Hallucinated Person" in modelOut.names)
        assertFalse("Hallucinated phone rejected by grounding guard: ${modelOut.methods}", modelOut.methods.any { "9999" in it.value })
        try {
            CardExtractionPipeline.register(mockLlm)
            val fusedModel = CardExtractionPipeline.extract(modelDoc)
            assertTrue("Pipeline includes custom local model extractor", "mock-local-slm" in fusedModel.extractorId)
            assertEquals("Contech Lab", fusedModel.companies.first())
            assertEquals("BIM Division", fusedModel.departments.first())
        } finally {
            CardExtractionPipeline.unregister(mockLlm.id)
        }
    }
}
