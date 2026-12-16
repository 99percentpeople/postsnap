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
        assertTrue(csv.startsWith("\uFEFFTitle,Name,Company"))
        assertTrue("\"Kyoto, Japan\"" in csv)
        assertTrue("\"Edited, \"\"text\"\"\"" in csv)
        assertTrue("Instagram: @aiko.art" in csv)
        assertTrue("images/kyoto_front.jpg" in csv)
        assertTrue("images/kyoto_back.jpg" in csv)

        val json = buildBackupJson(listOf(card), paths, exportedAt = 1700000005000L)
        assertTrue("\"version\": 1" in json)
        assertTrue("\"title\": \"Kyoto, Japan\"" in json)
        assertTrue("\"correction\": \"Edited, \\\"text\\\"\"" in json)
        assertTrue("\"correction\": null" in json)
        assertTrue("\"label\": \"Instagram\"" in json)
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

        assertEquals(listOf("@nori.art"), extractHandles("Contact @nori.art or lee@example.org"))

        val card = Card(
            id = 1L,
            created = 1700000000000L,
            front = Side("f.jpg", raw = "Hello Kyoto", state = "ready"),
            back = Side("b.jpg", raw = "Best wishes", state = "ready"),
            signature = Signature(ByteArray(432)),
            title = "Kyoto Card",
            name = "Aiko",
            company = "Nori Studio",
            methods = listOf(ContactMethod(ContactType.OTHER, "+81 90-1234-5678", label = "WhatsApp")),
            tags = listOf("Japan"),
            notes = "Met at Print Fair"
        )
        val shared = formatCardShareText(card)
        assertTrue("Kyoto Card" in shared)
        assertTrue("Aiko · Nori Studio" in shared)
        assertTrue("WhatsApp: +81 90-1234-5678" in shared)
        assertTrue("#Japan" in shared)
        assertTrue("Met at Print Fair" in shared)
        assertFalse("Hello Kyoto" in shared)
        assertFalse("Best wishes" in shared)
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
            blackStrength = 0.72, whiteStrength = 0.80, contrastPunch = 0.12, gamma = 0.96
        )
        val darkMid = darkArt[70].toInt() and 0xff
        assertTrue("Dark scene should stay dark, got $darkMid", darkMid < 105)
    }
}
