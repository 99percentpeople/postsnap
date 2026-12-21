package app.postsnap

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.AdaptiveIconDrawable
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.opencv.android.Utils
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import java.io.File
import java.util.UUID

internal fun sample(vararg lines: String): Bitmap {
    val bitmap = Bitmap.createBitmap(1080, 710, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    canvas.drawColor(Color.WHITE)
    val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 64f }
    lines.forEachIndexed { i, line -> canvas.drawText(line, 56f, 106f + i * 118f, pen) }
    return bitmap
}

@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val app = ApplicationProvider.getApplicationContext<PostSnapApp>()

    @Test fun obliquePostcardRestoresItsPrintedProportions() {
        assertTrue(Vision.loaded)
        // 1080 x 710 paper, rotated 0.62 radians about its vertical axis,
        // projected with 1200 px focal length onto a 1600 x 900 camera frame.
        val original = MatOfPoint2f(Point(),Point(1079.0,0.0),Point(1079.0,709.0),Point(0.0,709.0))
        val projected = MatOfPoint2f(Point(524.42,227.40),Point(1210.03,118.80),
            Point(1210.03,781.20),Point(524.42,672.60))
        val transform = Imgproc.getPerspectiveTransform(original,projected)
        val input = Mat()
        val frame = Mat()
        try {
            Utils.bitmapToMat(sample("POSTCARD","Summer in the city"),input)
            Imgproc.warpPerspective(input,frame,transform,Size(1600.0,900.0))
            val card = Vision.detect(frame).single()
            val lens = CameraOptics(6.0,8.0,6.0)
            val preview = Vision.crop(frame,card.quad,480,lens)
            val saved = requireNotNull(Vision.selectedCrop(frame,0,Target(1,card,5),lens))
            for (image in listOf(preview,saved)) {
                assertEquals(1080.0/710,image.width.toDouble()/image.height,.025)
            }
            android.util.Log.i("PostSnapTest","Oblique 1080x710 preview="+preview.width+"x"+preview.height+
                " saved="+saved.width+"x"+saved.height)
        } finally {
            original.release(); projected.release(); transform.release(); input.release(); frame.release()
        }
    }

    @Test fun matchingSeparatesWhiteCardsAndKeepsRotatedRescans() = runBlocking {
        val dir = "match-test-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        withTimeout(5000) { shelf.ready.first { it } }
        val matcher = LibraryMatcher(shelf)
        val original = "Ocean Mail\nNina Park\nnina@example.org"
        val other = "MUSEUM\nAutumn Gala\n17 November"
        fun printed(text: String, right: Boolean = false, rotated: Boolean = false): Bitmap {
            val image = Bitmap.createBitmap(if (rotated) 640 else 1000,if (rotated) 1000 else 640,Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.drawColor(if (rotated) Color.rgb(223,222,218) else Color.WHITE)
            if (rotated) { canvas.translate(640f,0f); canvas.rotate(90f); canvas.translate(4f,-2f) }
            val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (rotated) Color.rgb(45,43,37) else Color.BLACK
            }
            for ((i,line) in text.lines().withIndex()) {
                pen.textSize = if (i == 0) 53f else 35f
                canvas.drawText(line,if (right) 580f else 70f,(if (right) 378f else 116f)+i*78f,pen)
            }
            return image
        }
        fun reference(id: Long, text: String, image: Bitmap): Card {
            val front = Side("test-$id.jpg",text,state = "ready")
            shelf.file(front,true).outputStream().use { stream ->
                Bitmap.createScaledBitmap(image,480,307,true).compress(Bitmap.CompressFormat.JPEG,94,stream)
            }
            return Card(id,0,front,null,Vision.savedSignature(image))
        }
        try {
            val a = reference(1,original,printed(original))
            val b = reference(2,other,printed(other,right=true))
            val again = Vision.savedSignature(printed(original,rotated=true))
            val blank = Vision.savedSignature(printed(""))
            val replacement = Vision.savedSignature(printed("Lake Tour\nPeter Lee\nlee@example.net"))
            val score = a.signature.distance(b.signature)
            android.util.Log.i("PostSnapTest","Different white cards old distance=$score, threshold=21")
            assertTrue("the old check should fail on this fixture",score <= 21)
            assertFalse(a.signature.sameTrack(b.signature))
            assertNull(matcher.find(b.signature,listOf(a)) { other })
            assertNull(matcher.find(b.signature,listOf(a)) { "" })
            assertNull(matcher.find(blank,listOf(a,b)) { "" })
            assertNull(matcher.find(replacement,listOf(a)) { "Lake Tour\nPeter Lee\nlee@example.net" })
            assertEquals(LibraryMatch(a, isBack = false),matcher.find(again,listOf(b,a)) { original })
            assertEquals(LibraryMatch(a, isBack = false),matcher.find(again,listOf(b,a)) { "" })
            assertEquals(LibraryMatch(b, isBack = false),matcher.find(b.signature,listOf(a,b)) { other })
            assertNull(matcher.find(again,listOf(a,a.copy(id=3))) { original })

            // Back-side duplicate matching (both rotated rescan and full-image sampled fallback without small- thumb)
            val backText = "Kyoto Studio\nKenji Sato\nkenji@example.jp"
            val backImg = printed(backText)
            val backSide = Side("test-back-4.jpg", backText, state = "ready")
            shelf.file(backSide, false).outputStream().use { stream ->
                backImg.compress(Bitmap.CompressFormat.JPEG, 94, stream)
            }
            val withBack = a.copy(id = 4L, back = backSide, backSignature = Vision.savedSignature(backImg))
            val rotatedBack = Vision.savedSignature(printed(backText, rotated = true))
            assertEquals(LibraryMatch(withBack, isBack = true), matcher.find(rotatedBack, listOf(b, withBack)) { backText })
            assertEquals(LibraryMatch(withBack, isBack = true), matcher.find(rotatedBack, listOf(b, withBack)) { "" })
            // Legacy card with back != null and backSignature == null still matches lazily
            val legacyWithBack = withBack.copy(backSignature = null)
            assertEquals(LibraryMatch(legacyWithBack, isBack = true), matcher.find(rotatedBack, listOf(b, legacyWithBack)) { backText })
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }

    @Test fun launcherUsesAdaptiveAndThemedLayers() {
        val info = app.packageManager.getApplicationInfo(app.packageName, 0)
        val icon = app.resources.getDrawable(info.icon, app.theme)
        assertTrue(icon is AdaptiveIconDrawable)
        icon as AdaptiveIconDrawable
        assertNotNull(icon.background)
        val layers = mutableListOf(requireNotNull(icon.foreground))
        if (Build.VERSION.SDK_INT >= 33) layers.add(requireNotNull(icon.monochrome))
        for (layer in layers) {
            val bitmap = Bitmap.createBitmap(432,432,Bitmap.Config.ARGB_8888)
            layer.setBounds(0,0,432,432)
            layer.draw(Canvas(bitmap))
            var count = 0
            for (y in 0 until 432) for (x in 0 until 432) {
                if (Color.alpha(bitmap.getPixel(x,y)) == 0) continue
                count++
                assertTrue((x-216)*(x-216)+(y-216)*(y-216) <= 132*132)
            }
            assertTrue(count > 10000)
        }
    }

    @Test fun palePaperOnLightDeskWithSoftFocus() {
        assertTrue(Vision.loaded)
        val scene = Bitmap.createBitmap(1080,1920,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(scene)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.shader = android.graphics.LinearGradient(0f,0f,500f,1900f,
            Color.rgb(182,175,169),Color.rgb(130,125,120),android.graphics.Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        paint.shader = null
        canvas.translate(540f,710f)
        canvas.rotate(3f)
        paint.color = Color.rgb(191,185,177)
        canvas.drawRoundRect(-362f,-220f,362f,220f,10f,10f,paint)
        paint.color = Color.rgb(66,62,56)
        paint.textSize = 46f
        canvas.drawText("POSTCARD", -310f,-102f,paint)
        paint.textSize = 30f
        for (row in 0..3) canvas.drawText("A letter from the coast", -310f,-20f + row*49,paint)
        val input = Mat()
        try {
            Utils.bitmapToMat(scene,input)
            Imgproc.GaussianBlur(input,input,Size(29.0,29.0),5.0)
            var light = 0
            val card = Vision.detect(input) { light = it }.single().quad
            assertEquals(.50f,card.cx,.03f)
            assertEquals(.37f,card.cy,.03f)
            assertEquals(.68f,card.right-card.left,.06f)
            assertTrue(light in 170..200)
        } finally { input.release() }
    }

    @Test fun portraitAndLandscapeKeepTheirOwnOrientation() = runBlocking {
        assertTrue(Vision.loaded)
        val scene = Bitmap.createBitmap(1080,1920,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(scene)
        canvas.drawColor(Color.rgb(198,197,192))
        val paper = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(214,213,208) }
        val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 55f }
        canvas.save()
        canvas.translate(540f,570f)
        canvas.rotate(-2f)
        canvas.drawRect(-300f,-450f,300f,450f,paper)
        canvas.drawText("VERTICAL", -235f,-340f,ink)
        ink.textSize = 42f
        canvas.drawText("sam@example.org", -235f,-255f,ink)
        canvas.restore()
        canvas.translate(540f,1360f)
        canvas.rotate(2f)
        canvas.drawRect(-420f,-280f,420f,280f,paper)
        canvas.drawText("LANDSCAPE", -330f,-165f,ink)
        val input = Mat()
        val motion = Motion()
        try {
            Utils.bitmapToMat(scene,input)
            repeat(2) { Vision.detect(input,motion) }
            val targets = motion.targets
            assertEquals(2,targets.size)
            val portrait = targets.single { it.quad.contains(PointF(.5f,.30f)) }
            val landscape = targets.single { it.quad.contains(PointF(.5f,.71f)) }
            assertNotEquals(portrait.id, landscape.id)
            val vertical = Vision.crop(input,portrait.quad)
            val horizontal = Vision.crop(input,landscape.quad)
            val sensor = Mat()
            try {
                org.opencv.core.Core.rotate(input,sensor,org.opencv.core.Core.ROTATE_90_COUNTERCLOCKWISE)
                val high = requireNotNull(Vision.selectedCrop(sensor,90,portrait))
                assertEquals(vertical.width,high.width)
                assertEquals(vertical.height,high.height)
                assertNull(Vision.selectedCrop(sensor,90,portrait.copy(detection=Detection(
                    portrait.quad,Signature(ByteArray(432))))))
                sensor.setTo(org.opencv.core.Scalar.all(128.0))
                assertNull(Vision.selectedCrop(sensor,90,portrait))
            } finally { sensor.release() }
            assertTrue(vertical.width in 565..635 && vertical.height in 865..935)
            assertTrue(horizontal.width in 805..875 && horizontal.height in 525..595)
            val text = app.reader.read(vertical).text
            assertTrue(text, "VERTICAL" in text && "LANDSCAPE" !in text)
            assertTrue(text, "sam@example.org" in contactsIn(text))
        } finally { motion.close(); input.release() }
    }

    @Test fun detectsTwoCardsAndWarpsOnlySelection() {
        assertTrue(Vision.loaded)
        val table = Bitmap.createBitmap(1100, 1500, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(table)
        canvas.drawColor(Color.rgb(58,48,46))
        for ((i, color) in listOf(Color.WHITE, Color.rgb(124,210,246)).withIndex()) {
            canvas.save()
            canvas.translate(550f, 390f + 710f*i)
            canvas.rotate(if (i == 0) -7f else 5f)
            canvas.drawRect(-407f,-267f,407f,267f,Paint().apply { this.color = color })
            canvas.drawText("HELLO", -240f, 35f, Paint().apply { textSize = 70f })
            canvas.restore()
        }
        val image = Mat()
        try {
            Utils.bitmapToMat(table, image)
            val detections = Vision.detect(image).sortedBy { it.quad.cy }
            assertEquals(2, detections.size)
            assertTrue(detections[0].quad.contains(PointF(.5f,.27f)))
            assertFalse(detections[0].quad.contains(PointF(.5f,.72f)))
            assertTrue(detections[0].signature.distance(detections[1].signature) > 21)
            val crop = Vision.crop(image, detections.last().quad)
            assertTrue("crop=" + crop.width + "x" + crop.height, crop.width in 790..844 && crop.height in 510..564)
            assertTrue(Color.red(crop.getPixel(120,120)) in 114..134)
        } finally { image.release() }
    }

    @Test fun detectsSquarePostcard() {
        assertTrue(Vision.loaded)
        val table = Bitmap.createBitmap(1000, 1200, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(table)
        canvas.drawColor(Color.rgb(48, 45, 42))
        canvas.drawRect(220f, 320f, 780f, 880f, Paint().apply { color = Color.WHITE })
        canvas.drawText("SQUARE", 330f, 610f, Paint().apply { color = Color.BLACK; textSize = 68f })
        val image = Mat()
        try {
            Utils.bitmapToMat(table, image)
            val quad = Vision.detect(image).single().quad
            assertTrue(quad.contains(PointF(.5f, .5f)))
            val crop = Vision.crop(image, quad)
            assertEquals(1.0, crop.width.toDouble() / crop.height, 0.08)
        } finally { image.release() }
    }

    @Test fun bundledScripts() = runBlocking {
        val text = app.reader.read(sample("POSTCARD", "你好世界", "こんにちは", "안녕하세요", "नमस्ते")).text
        for (word in listOf("POSTCARD", "你好世界", "こんにちは", "안녕", "नम")) {
            assertTrue("Expected $word in $text", word in text.replace(" ", ""))
        }
    }

    @Test fun oldPairsCanSwapAndRoundTrip() = runBlocking {
        val dir = "upgrade-test-" + UUID.randomUUID()
        val root = File(app.noBackupFilesDir,dir).apply { mkdirs() }
        try {
            for (face in listOf("front","back")) {
                File(root,"$face.jpg").outputStream().use {
                    sample(face).compress(Bitmap.CompressFormat.JPEG,94,it)
                }
            }
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(File(root,"index.db"),null).use { db ->
                db.execSQL("CREATE TABLE card(id INTEGER PRIMARY KEY,created INTEGER,signature BLOB,title TEXT,name TEXT,contact TEXT)")
                db.execSQL("CREATE TABLE side(card INTEGER,back INTEGER,file TEXT PRIMARY KEY,raw TEXT,correction TEXT,state TEXT,UNIQUE(card,back))")
                db.execSQL("CREATE TABLE tag(id INTEGER PRIMARY KEY,label TEXT)")
                db.execSQL("CREATE TABLE card_tag(card INTEGER,tag INTEGER)")
                db.execSQL("INSERT INTO card VALUES(1,100,zeroblob(432),'Title','Sam','sam@example.org')")
                db.execSQL("INSERT INTO tag VALUES(1,'Travel')")
                db.execSQL("INSERT INTO card_tag VALUES(1,1)")
                db.execSQL("INSERT INTO side VALUES(1,0,'front.jpg','A','Reviewed A','ready')")
                db.execSQL("INSERT INTO side VALUES(1,1,'back.jpg','B','Reviewed B','ready')")
                db.version = 1
            }
            val shelf = Shelf(app,app.reader,dir)
            withTimeout(5000) { shelf.ready.first { it } }
            val initial = shelf.cards.value.single()
            assertEquals(1080f/710f,initial.front.aspect,.0001f)
            assertEquals(listOf(ContactMethod(ContactType.EMAIL,"sam@example.org")),initial.methods)
            shelf.swap(initial)
            val swapped = shelf.cards.value.single()
            assertEquals(initial.back,swapped.front)
            assertEquals(initial.front,swapped.back)
            assertTrue(shelf.file(swapped.front,true).isFile)
            assertTrue(initial.signature.distance(swapped.signature) > 30)
            assertTrue(runCatching { shelf.swap(initial) }.isFailure)
            shelf.swap(swapped)
            val reopen = Shelf(app,app.reader,dir)
            withTimeout(5000) { reopen.ready.first { it } }
            val restored = reopen.cards.value.single()
            assertArrayEquals(initial.signature.bytes,restored.signature.bytes)
            assertNotNull(restored.backSignature)
            assertEquals(initial,restored.copy(signature=initial.signature,backSignature=initial.backSignature))
        } finally { root.deleteRecursively() }
    }

    @Test fun deleteOnlyTheConfirmedCardAndDiscardPendingText() = runBlocking {
        val dir = "remove-test-" + UUID.randomUUID()
        val root = File(app.noBackupFilesDir,dir)
        val shelf = Shelf(app,app.reader,dir)
        val sig = Signature(ByteArray(432))
        try {
            withTimeout(5000) { shelf.ready.first { it } }
            val keep = shelf.save(sample("KEEP"),sig).first
            shelf.setTags(keep,listOf("Shared"))
            val id = shelf.save(sample("REMOVE"),sig).first
            shelf.edit(id,name = "Lee",methods = listOf(ContactMethod(ContactType.EMAIL,"lee@example.org")))
            shelf.setTags(id,listOf("Shared","Private"))
            val stale = shelf.cards.value.first()
            shelf.save(sample("REVERSE"),sig,id)
            assertTrue(runCatching { shelf.deleteCard(stale) }.isFailure)
            val card = shelf.cards.value.first()
            assertTrue(shelf.file(card.front).exists())
            assertNotNull(card.back)
            shelf.deleteCard(card)
            assertFalse(shelf.file(card.front).exists())
            assertFalse(shelf.file(card.front,true).exists())
            assertFalse(shelf.file(requireNotNull(card.back)).exists())
            assertTrue(runCatching { shelf.deleteCard(card) }.isFailure)
            val last = shelf.save(sample("LAST"),sig).first
            withTimeout(60000) { shelf.cards.first { it.all { c -> c.front.state != "pending" } } }
            val reopened = Shelf(app,app.reader,dir)
            withTimeout(5000) { reopened.ready.first { it } }
            assertEquals(listOf(last,keep),reopened.cards.value.map { it.id })
            assertEquals(listOf("Shared"),reopened.cards.value.last().tags)
            assertTrue(reopened.cards.value.none { it.matches("lee@example",emptyList()) })
            android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(File(root,"index.db"),null).use { db ->
                for (table in listOf("tag","contact_method","side","card_tag")) {
                    db.rawQuery("SELECT count(*) FROM $table",null).use {
                        assertTrue(it.moveToFirst())
                        assertEquals(when (table) { "contact_method" -> 0; "side" -> 2; else -> 1 },it.getInt(0))
                    }
                }
            }
        } finally { root.deleteRecursively() }
    }

    @Test fun replaceEitherSideWithoutLosingMetadataOrOtherSide() = runBlocking {
        val dir = "retake-test-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        val first = Signature(ByteArray(432))
        val second = Signature(ByteArray(432) { 60 })
        val methods = listOf(ContactMethod(ContactType.PHONE,"+852 1234 5678"),
            ContactMethod(ContactType.PHONE,"+852 1234 5679"),ContactMethod(ContactType.EMAIL,"sam@example.org"),
            ContactMethod(ContactType.EMAIL,"lee@example.org"),ContactMethod(ContactType.OTHER,"notes"))
        suspend fun ready() = withTimeout(60000) {
            shelf.cards.first { it.single().let { c -> c.front.state != "pending" && c.back?.state != "pending" } }.single()
        }
        try {
            withTimeout(5000) { shelf.ready.first { it } }
            val (id,file) = shelf.save(sample("OLD"),first)
            val (_,back) = shelf.save(sample("BACK"),first,id)
            shelf.edit(id,title = "Coast",name = "Lee",methods = methods + methods.first())
            shelf.setTags(id,listOf("Travel"))
            shelf.correct(shelf.cards.value.single().front,"My correction")
            val original = ready()
            val request = Retake(id,false,file)
            shelf.retake(request,sample("SUMMER"),second)
            val changed = ready()
            assertEquals(original.back,changed.back)
            assertEquals("My correction",changed.front.text)
            assertEquals("SUMMER",changed.front.raw)
            assertArrayEquals(second.bytes,changed.signature.bytes)
            assertNotEquals(file,changed.front.file)
            assertTrue(shelf.file(changed.front,true).isFile)
            assertFalse(shelf.file(original.front).exists())
            assertFalse(shelf.file(original.front,true).exists())
            assertTrue(runCatching { shelf.retake(request,sample("STALE"),first) }.isFailure)
            shelf.retake(Retake(id,true,back),sample("WINTER"),first)
            ready()
            val reopened = Shelf(app,app.reader,dir)
            withTimeout(5000) { reopened.ready.first { it } }
            val result = reopened.cards.value.single()
            assertEquals(changed.front,result.front)
            assertEquals("WINTER",result.back?.text)
            assertFalse(shelf.file(requireNotNull(original.back)).exists())
            assertEquals(original.id,result.id)
            assertEquals(original.created,result.created)
            assertEquals("Coast",result.title)
            assertEquals("Lee",result.name)
            assertEquals(listOf("Travel"),result.tags)
            assertEquals(methods,result.methods)
            assertTrue(result.matches("12345679",emptyList()))
            reopened.edit(id,methods = emptyList())
            assertTrue(reopened.cards.value.single().methods.isEmpty())
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }

    @Test fun storesAndPairsWithoutReplacingAFront() = runBlocking {
        val dir = "test-" + UUID.randomUUID()
        val shelf = Shelf(app, app.reader, dir)
        withTimeout(5000) { shelf.ready.first { it } }
        val sig = Signature(ByteArray(432))
        val (id,_) = shelf.save(sample("POSTCARD"),sig)
        val second = shelf.save(sample("OTHER"),sig).first
        shelf.setTags(id, listOf("City", "city", "東京"))
        shelf.edit(id, name="Mia", methods=legacyMethods("mia@example.org"))
        val back = shelf.save(sample("HELLO"),sig,id).second
        assertTrue(runCatching { shelf.save(sample("BAD"),sig,id) }.isFailure)
        val all = withTimeout(60000) {
            shelf.cards.first { cards -> cards.all { it.front.state != "pending" && it.back?.state != "pending" } }
        }
        assertEquals(second,all.first().id)
        assertNull(all.first().back)
        val card = all.last()
        assertEquals(listOf("City","東京"), card.tags)
        assertTrue(card.matches("mia@example",listOf("City")))
        assertTrue(card.matches("HELLO",emptyList()))
        shelf.correct(card.front, "Corrected")
        shelf.undoBack(id,back)
        val reopened = Shelf(app,app.reader,dir)
        withTimeout(5000) { reopened.ready.first { it } }
        val result = reopened.cards.value.last()
        assertNull(result.back)
        assertEquals("Corrected",result.front.text)
        assertEquals("POSTCARD",result.front.raw)
        assertTrue(reopened.file(result.front, true).isFile)
        File(app.noBackupFilesDir,dir).deleteRecursively()
        Unit
    }

    @Test fun stageCommitMergeAndUncommitRoundTrip() = runBlocking {
        val dir = "stage-test-" + UUID.randomUUID()
        val root = File(app.noBackupFilesDir, dir)
        val shelf = Shelf(app, app.reader, dir)
        val sigA = Signature(ByteArray(432) { 10 })
        val sigB = Signature(ByteArray(432) { 90 })
        try {
            withTimeout(5000) { shelf.ready.first { it } }
            val stagedA = shelf.stage(sample("FRONT A"))
            val stagedB = shelf.stage(sample("BACK B"))
            assertTrue(stagedA.file.isFile)
            assertTrue(stagedB.file.isFile)
            val (id, backFile) = shelf.commitStaged(
                StagedSide(stagedA.file, stagedA.aspect, sigA),
                StagedSide(stagedB.file, stagedB.aspect, sigB)
            )
            assertNotNull(backFile)
            assertFalse(stagedA.file.exists())
            assertFalse(stagedB.file.exists())
            val committed = withTimeout(60000) {
                shelf.cards.first { cards ->
                    cards.singleOrNull()?.let { it.id == id && it.front.state == "ready" && it.back?.state == "ready" } == true
                }.single()
            }
            assertTrue("FRONT" in committed.front.text)
            assertTrue("BACK" in requireNotNull(committed.back).text)
            // Uncommit pulls both sides back into staging files and removes the card from library.
            val (restoredFront, restoredBack) = shelf.uncommitToStage(committed)
            assertTrue(shelf.cards.value.isEmpty())
            assertTrue(restoredFront.file.isFile)
            assertNotNull(restoredBack)
            assertTrue(restoredBack!!.file.isFile)
            // Re-commit only the front side as a single-sided card.
            shelf.discardStaged(restoredBack.file)
            val (singleId, singleBack) = shelf.commitStaged(StagedSide(restoredFront.file, restoredFront.aspect, sigA))
            assertNull(singleBack)
            assertEquals(1, shelf.cards.value.size)
            assertEquals(singleId, shelf.cards.value.single().id)
            assertNull(shelf.cards.value.single().back)
        } finally { root.deleteRecursively() }
    }

    @Test fun importPhotoDetectsCropsAndFallsBackToOriginal() = runBlocking {
        assertTrue(Vision.loaded)
        val dir = "import-test-" + UUID.randomUUID()
        val root = File(app.noBackupFilesDir, dir)
        val shelf = Shelf(app, app.reader, dir)
        try {
            withTimeout(5000) { shelf.ready.first { it } }

            // 1. Photo of two postcards on a dark table -> auto-detects and crops both!
            val desk = Bitmap.createBitmap(1100, 1500, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(desk)
            canvas.drawColor(Color.rgb(48, 42, 40))
            for ((i, word) in listOf("KYOTO", "OSAKA").withIndex()) {
                canvas.save()
                canvas.translate(550f, 390f + 710f * i)
                canvas.rotate(if (i == 0) -5f else 4f)
                canvas.drawRect(-390f, -255f, 390f, 255f, Paint().apply { color = Color.WHITE })
                canvas.drawText(word, -190f, 25f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 72f })
                canvas.restore()
            }
            val deskSource = prepareImportedBitmap(desk, shelf, allowMultiple = true, recycleInput = true)
            assertTrue(deskSource.hasCrop)
            assertTrue(deskSource.useCrop)
            assertEquals(2, deskSource.cropped.size)
            assertEquals(2, deskSource.activeCards.size)
            // Toggling crop off immediately falls back to the single original photo.
            assertEquals(1, deskSource.copy(useCrop = false).activeCards.size)

            // 2. Full-bleed already-cropped postcard -> keeps original cleanly.
            val fullBleed = sample("FULLBLEED")
            val fullSource = prepareImportedBitmap(fullBleed, shelf, allowMultiple = true, recycleInput = true)
            assertFalse(fullSource.hasCrop)
            assertEquals(1, fullSource.activeCards.size)

            // 3. Commit the two cropped cards as front + back and verify OCR reads both sides!
            val chosen = deskSource.activeCards
            val keep = chosen.map { it.staged.file }.toSet()
            cleanupUnusedImportFiles(listOf(deskSource, fullSource), shelf, keepFiles = keep)
            assertFalse(deskSource.original.staged.file.exists())
            assertFalse(fullSource.original.staged.file.exists())

            val (cardId, backName) = shelf.commitStaged(chosen[0].toSide(), chosen[1].toSide())
            assertNotNull(backName)
            val savedCard = withTimeout(60000) {
                shelf.cards.first { cards ->
                    cards.singleOrNull()?.let { it.id == cardId && it.front.state == "ready" && it.back?.state == "ready" } == true
                }.single()
            }
            val combinedText = savedCard.front.text + "\n" + requireNotNull(savedCard.back).text
            assertTrue("Expected KYOTO in $combinedText", "KYOTO" in combinedText)
            assertTrue("Expected OSAKA in $combinedText", "OSAKA" in combinedText)
        } finally { root.deleteRecursively() }
    }

    @Test fun manualPerspectiveCropAndRotateUpdatesStagedCard() = runBlocking {
        assertTrue(Vision.loaded)
        val dir = "crop-edit-test-" + UUID.randomUUID()
        val root = File(app.noBackupFilesDir, dir)
        val shelf = Shelf(app, app.reader, dir)
        try {
            withTimeout(5000) { shelf.ready.first { it } }
            val scene = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(scene)
            canvas.drawColor(Color.rgb(30, 30, 30))
            // Draw a postcard occupying x=[200..1000], y=[150..650] (aspect = 800/500 = 1.6)
            canvas.drawRect(200f, 150f, 1000f, 650f, Paint().apply { color = Color.WHITE })
            canvas.drawText("SAPPORO", 310f, 420f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textSize = 84f })
            val stagedSource = shelf.stage(scene)
            scene.recycle()

            val manualQuad = Quad(
                listOf(
                    PointF(200f / 1200f, 150f / 800f),
                    PointF(1000f / 1200f, 150f / 800f),
                    PointF(1000f / 1200f, 650f / 800f),
                    PointF(200f / 1200f, 650f / 800f)
                )
            )
            val cropped = applyPerspectiveCrop(stagedSource.file, manualQuad, rotationSteps = 0, shelf = shelf)
            assertEquals(1.6f, cropped.staged.aspect, 0.08f)
            assertTrue(cropped.staged.file.isFile)
            val text = app.reader.read(cropped.preview).text
            assertTrue("Expected SAPPORO in $text", "SAPPORO" in text)

            // Rotating 90 degrees clockwise swaps portrait/landscape aspect cleanly
            val rotatedQuad = rotateQuadCw(manualQuad)
            val rotated = applyPerspectiveCrop(stagedSource.file, rotatedQuad, rotationSteps = 1, shelf = shelf)
            assertEquals(1f / 1.6f, rotated.staged.aspect, 0.08f)
            assertEquals(1, rotated.rotationSteps)
        } finally { root.deleteRecursively() }
    }

    @Test fun detectsColoredCardOnSameLuminanceDesk() {
        assertTrue(Vision.loaded)
        // Isoluminant terracotta postcard on olive-teal desk (both ~130 gray luminance, invisible to gray-only detectors!)
        val scene = Bitmap.createBitmap(1080, 1440, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(scene)
        canvas.drawColor(Color.rgb(96, 145, 136))
        canvas.save()
        canvas.translate(540f, 720f)
        canvas.rotate(-6f)
        canvas.drawRect(-350f, -230f, 350f, 230f, Paint().apply { color = Color.rgb(186, 112, 102) })
        canvas.drawText("COLOR", -120f, 20f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(245, 240, 230); textSize = 72f })
        canvas.restore()
        val mat = Mat()
        try {
            Utils.bitmapToMat(scene, mat)
            val detections = Vision.detect(mat)
            assertTrue("Expected isoluminant colored postcard to be detected", detections.isNotEmpty())
            val best = detections.first().quad
            assertEquals(0.50f, best.cx, 0.05f)
            assertEquals(0.50f, best.cy, 0.05f)
            val cropped = Vision.crop(mat, best)
            assertEquals(700.0 / 460.0, cropped.width.toDouble() / cropped.height, 0.08)
            cropped.recycle()
        } finally {
            mat.release()
            scene.recycle()
        }
    }

    @Test fun detectsSteepObliqueCardWithBusyPrintAndOccludedCorner() {
        assertTrue(Vision.loaded)
        // Create a heavily printed postcard (1050x700, 3:2) with bold graphics touching the edges,
        // project obliquely onto a wooden-toned desk, and cover one corner with a dark finger circle!
        val cardBmp = Bitmap.createBitmap(1050, 700, Bitmap.Config.ARGB_8888)
        val cc = Canvas(cardBmp)
        cc.drawColor(Color.rgb(246, 242, 235))
        cc.drawRect(0f, 0f, 1050f, 220f, Paint().apply { color = Color.rgb(34, 88, 128) })
        cc.drawRect(80f, 270f, 440f, 610f, Paint().apply { color = Color.rgb(205, 130, 82) })
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(30, 30, 30); textSize = 54f }
        for (row in 0..4) cc.drawText("HELLO POSTCARD", 490f, 320f + row * 68f, pen)

        val original = MatOfPoint2f(Point(0.0, 0.0), Point(1049.0, 0.0), Point(1049.0, 699.0), Point(0.0, 699.0))
        val projected = MatOfPoint2f(
            Point(275.0, 360.0),
            Point(915.0, 330.0),
            Point(1010.0, 830.0),
            Point(180.0, 865.0)
        )
        val transform = Imgproc.getPerspectiveTransform(original, projected)
        val cardMat = Mat()
        val frame = Mat(1280, 1200, org.opencv.core.CvType.CV_8UC4, org.opencv.core.Scalar(56.0, 48.0, 44.0, 255.0))
        try {
            Utils.bitmapToMat(cardBmp, cardMat)
            Imgproc.warpPerspective(
                cardMat, frame, transform, Size(1200.0, 1280.0),
                Imgproc.INTER_LINEAR, org.opencv.core.Core.BORDER_TRANSPARENT, org.opencv.core.Scalar(0.0)
            )
            // Cover the bottom-right corner slightly with a thumb-like oval
            Imgproc.circle(frame, Point(1005.0, 825.0), 58, org.opencv.core.Scalar(168.0, 128.0, 104.0, 255.0), -1)

            val detections = Vision.detect(frame)
            assertTrue("Expected steep oblique printed card with occluded corner to be detected", detections.isNotEmpty())
            val best = detections.first().quad
            assertTrue(best.contains(PointF(0.50f, 0.47f)))
            assertEquals(0.49f, best.cx, 0.06f)
            assertEquals(0.47f, best.cy, 0.06f)
        } finally {
            original.release(); projected.release(); transform.release(); cardMat.release(); frame.release(); cardBmp.recycle()
        }
    }

    @Test fun batchDeleteRemovesSelectedCardsAndOrphanTagsAtomically() = runBlocking {
        val dir = "batch-delete-" + UUID.randomUUID()
        val root = File(app.noBackupFilesDir, dir)
        val shelf = Shelf(app, app.reader, dir)
        val sig = Signature(ByteArray(432))
        try {
            withTimeout(5000) { shelf.ready.first { it } }
            val aId = shelf.save(sample("ALPHA"), sig).first
            shelf.save(sample("ALPHA BACK"), sig, aId)
            shelf.edit(aId, title = "Alpha")
            shelf.setTags(aId, listOf("Shared", "OnlyA"))

            val bId = shelf.save(sample("BETA"), sig).first
            shelf.edit(bId, title = "Beta")
            shelf.setTags(bId, listOf("OnlyB"))

            val cId = shelf.save(sample("GAMMA"), sig).first
            shelf.edit(cId, title = "Gamma")
            shelf.setTags(cId, listOf("Shared"))

            val before = shelf.cards.value
            assertEquals(3, before.size)
            val cardA = before.first { it.id == aId }
            val cardB = before.first { it.id == bId }
            val aFrontFile = shelf.file(cardA.front)
            val aBackFile = shelf.file(requireNotNull(cardA.back))
            val bFrontFile = shelf.file(cardB.front)
            assertTrue(aFrontFile.isFile && aBackFile.isFile && bFrontFile.isFile)

            val deleted = shelf.deleteCards(listOf(cardA, cardB))
            assertEquals(2, deleted.size)
            val after = shelf.cards.value
            assertEquals(1, after.size)
            assertEquals(cId, after.single().id)
            assertEquals(listOf("Shared"), after.single().tags)
            assertFalse(aFrontFile.exists())
            assertFalse(aBackFile.exists())
            assertFalse(bFrontFile.exists())
        } finally { root.deleteRecursively() }
    }

    @Test fun zipBackupExportAndRestoreRoundTripPreservesMetadataAndSkipsDuplicates() = runBlocking {
        val srcDir = "zip-src-" + UUID.randomUUID()
        val dstDir = "zip-dst-" + UUID.randomUUID()
        val srcRoot = File(app.noBackupFilesDir, srcDir)
        val dstRoot = File(app.noBackupFilesDir, dstDir)
        val zipFile = File(app.cacheDir, "test-backup-${UUID.randomUUID()}.zip")
        val srcShelf = Shelf(app, app.reader, srcDir)
        val dstShelf = Shelf(app, app.reader, dstDir)
        val sig = Signature(ByteArray(432))
        try {
            withTimeout(5000) { srcShelf.ready.first { it } }
            withTimeout(5000) { dstShelf.ready.first { it } }

            val id1 = srcShelf.save(sample("KYOTO FRONT"), sig).first
            srcShelf.save(sample("KYOTO BACK"), sig, id1)
            srcShelf.edit(
                id1,
                title = "Kyoto Temple",
                name = "Haruto",
                company = "Kamo Press",
                notes = "Autumn visit",
                methods = listOf(
                    ContactMethod(ContactType.PHONE, "+81 75-111-2222"),
                    ContactMethod(ContactType.OTHER, "@kamo.press", label = "Instagram")
                )
            )
            srcShelf.setTags(id1, listOf("Japan", "Print"))
            val card1Before = withTimeout(30000) {
                srcShelf.cards.first { list -> list.firstOrNull { it.id == id1 }?.back?.state == "ready" }
            }.first { it.id == id1 }
            srcShelf.correct(card1Before.front, "Reviewed Kyoto text")

            val id2 = srcShelf.save(sample("OSAKA SOLO"), sig).first
            srcShelf.edit(id2, title = "Osaka")
            withTimeout(30000) {
                srcShelf.cards.first { list -> list.all { it.front.state == "ready" } }
            }

            val exportedCards = srcShelf.cards.value
            val exportRes = zipFile.outputStream().use { out ->
                exportZipToStream(srcShelf, exportedCards, out, includeBacks = true)
            }
            assertEquals(2, exportRes.cardCount)
            assertEquals(3, exportRes.photoCount)

            // Restore into a fresh empty library
            val import1 = zipFile.inputStream().use { input ->
                importZipFromStream(app.cacheDir, dstShelf, input)
            }
            assertEquals(2, import1.restored)
            assertEquals(0, import1.skipped)
            assertEquals(0, import1.failed)

            val restored = dstShelf.cards.value
            assertEquals(2, restored.size)
            // Original newest-first order is preserved (Osaka first, Kyoto second)
            assertEquals("Osaka", restored[0].title)
            val kyoto = restored[1]
            assertEquals("Kyoto Temple", kyoto.title)
            assertEquals("Haruto", kyoto.name)
            assertEquals("Kamo Press", kyoto.company)
            assertEquals("Autumn visit", kyoto.notes)
            assertEquals("Reviewed Kyoto text", kyoto.front.correction)
            assertNotNull(kyoto.back)
            assertEquals(listOf("Japan", "Print"), kyoto.tags)
            assertEquals(2, kyoto.methods.size)
            assertTrue(dstShelf.file(kyoto.front, true).isFile)
            assertTrue(dstShelf.file(requireNotNull(kyoto.back)).isFile)

            // Re-importing the exact same backup skips both duplicates cleanly!
            val import2 = zipFile.inputStream().use { input ->
                importZipFromStream(app.cacheDir, dstShelf, input)
            }
            assertEquals(0, import2.restored)
            assertEquals(2, import2.skipped)
            assertEquals(2, dstShelf.cards.value.size)

            // Deleting one card and re-importing restores ONLY the deleted card!
            dstShelf.deleteCard(restored[0])
            assertEquals(1, dstShelf.cards.value.size)
            val import3 = zipFile.inputStream().use { input ->
                importZipFromStream(app.cacheDir, dstShelf, input)
            }
            assertEquals(1, import3.restored)
            assertEquals(1, import3.skipped)
            assertEquals(2, dstShelf.cards.value.size)
        } finally {
            zipFile.delete()
            srcRoot.deleteRecursively()
            dstRoot.deleteRecursively()
        }
    }

    @Test fun renderPostcardShowcaseComposesFrontAndBackCardImage() = runBlocking {
        val dir = "showcase-" + UUID.randomUUID()
        val root = File(app.noBackupFilesDir, dir)
        val shelf = Shelf(app, app.reader, dir)
        val sig = Signature(ByteArray(432))
        try {
            withTimeout(5000) { shelf.ready.first { it } }
            val id = shelf.save(sample("FRONT ART"), sig).first
            shelf.save(sample("BACK NOTE"), sig, id)
            shelf.edit(id, title = "Autumn Kyoto", name = "Aiko")
            val card = shelf.cards.value.single()

            val both = requireNotNull(renderPostcardShowcase(shelf, card, includeBack = true))
            val frontOnly = requireNotNull(renderPostcardShowcase(shelf, card, includeBack = false))
            try {
                assertEquals(1440, both.width)
                assertEquals(1440, frontOnly.width)
                // Combined front+back showcase must be substantially taller than single-side showcase
                assertTrue("both=${both.height} frontOnly=${frontOnly.height}", both.height > frontOnly.height + 500)
                // Background mat pixel at top-left corner should match archival warm paper (#F4F1EA)
                val bg = both.getPixel(10, 10)
                assertEquals(244, Color.red(bg))
                assertEquals(241, Color.green(bg))
                assertEquals(234, Color.blue(bg))
            } finally {
                both.recycle()
                frontOnly.recycle()
            }
        } finally { root.deleteRecursively() }
    }
}
