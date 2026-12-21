package app.postsnap

import android.Manifest
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.util.Log
import androidx.activity.compose.setContent
import androidx.camera.view.PreviewView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.descendants
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class FlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun mixedGridKeepsItsGeometryWhileLoadingAndScrolling() {
        val activity = rule.activity
        val app = activity.application as PostSnapApp
        val dir = "scroll-test-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        runBlocking { shelf.ready.first { it } }
        val album = Album(app,shelf)
        album.updateColumns(2)
        val samples = listOf(120 to 420,440 to 180,320 to 220,210 to 300).map { (w,h) ->
            android.graphics.Bitmap.createScaledBitmap(sample("POSTCARD"),w,h,true)
        }
        try {
            val cards = List(36) { i ->
                val picture = samples[i % samples.size]
                val side = Side("sample-$i.jpg",state = "ready",aspect = picture.width.toFloat()/picture.height)
                shelf.file(side,true).outputStream().use {
                    picture.compress(android.graphics.Bitmap.CompressFormat.JPEG,94,it)
                }
                Card(i.toLong(),0,side,null,Signature(ByteArray(432)),title = "Sample $i")
            }
            // First render placeholders, then provide the same cards with real thumbnail files.
            val shown = mutableStateOf(cards.map { it.copy(front = it.front.copy(file = "waiting-${it.id}.jpg")) })
            rule.runOnUiThread { activity.setContent { MaterialTheme { Library(album,shown.value) } } }
            fun bounds() = (0..2).map { rule.onNodeWithText("Sample $it").getUnclippedBoundsInRoot() }
            val initial = bounds()
            rule.runOnIdle { shown.value = cards }
            rule.waitUntil(5000) {
                rule.onAllNodesWithContentDescription("Sample 2",useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(initial,bounds())
            repeat(3) {
                rule.onRoot().performTouchInput { swipe(percentOffset(.25f,.78f),percentOffset(.25f,.32f),300) }
            }
            rule.onNodeWithText("Sample 0").assertDoesNotExist()
            repeat(5) {
                rule.onRoot().performTouchInput { swipe(percentOffset(.25f,.32f),percentOffset(.25f,.82f),250) }
            }
            assertEquals(initial,bounds())
            Log.i("PostSnapTest","Still aligned after loading and scrolling: $initial")
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }

    @Test fun confirmDeletionFromLibraryAndDetailOrCancelWithoutChanges() {
        val activity = rule.activity
        val app = activity.application as PostSnapApp
        val dir = "delete-ui-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        val album = Album(app,shelf)
        try {
            runBlocking {
                shelf.ready.first { it }
                val sig = Signature(ByteArray(432))
                val id = shelf.save(sample("OCEAN"),sig).first
                shelf.edit(id,title = "Ocean")
                val second = shelf.save(sample("HILL"),sig).first
                shelf.edit(second,title = "Hill")
                kotlinx.coroutines.withTimeout(30000) { shelf.cards.first { it.all { c -> c.front.state == "ready" } } }
            }
            rule.runOnUiThread { activity.setContent { MaterialTheme { PostSnap(album) } } }
            // Gallery-style long-press enters multi-select mode and allows canceling or confirming batch delete.
            rule.onNodeWithText("Hill").performTouchInput { longClick() }
            rule.onNodeWithText("1 selected").assertIsDisplayed()
            rule.onNodeWithText("Delete (1)").performClick()
            rule.onNodeWithText("Delete postcard?").assertIsDisplayed()
            rule.onNodeWithText("Cancel").performClick()
            assertEquals(2,shelf.cards.value.size)
            rule.onNodeWithText("Delete (1)").performClick()
            rule.onNodeWithText("Delete").performClick()
            rule.waitUntil(5000) { shelf.cards.value.size == 1 }
            rule.onNodeWithText("Ocean").performClick()
            rule.waitUntil(5000) {
                rule.onAllNodesWithContentDescription("Front of postcard").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithContentDescription("Front of postcard").performTouchInput { longClick() }
            rule.onNodeWithText("Delete postcard").performScrollTo().performClick()
            rule.onNodeWithText("Delete postcard?").assertIsDisplayed()
            rule.onNodeWithText("Delete").performClick()
            rule.waitUntil(5000) { shelf.cards.value.isEmpty() && album.selected == null }
            rule.onNodeWithText("Your first postcard").assertExists()
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }

    @Test fun mixedCardsPackIntoTheShorterColumnAndRespectTheHeightCap() {
        val app = rule.activity.application as PostSnapApp
        val dir = "grid-test-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        runBlocking { shelf.ready.first { it } }
        val album = Album(app,shelf)
        album.updateColumns(2)
        fun printed(id: Long, title: String, width: Int, height: Int): Card {
            val side = Side("grid-$id.jpg",state = "ready",aspect = width.toFloat()/height)
            val image = android.graphics.Bitmap.createScaledBitmap(sample(title),width,height,true)
            shelf.file(side,true).outputStream().use {
                image.compress(android.graphics.Bitmap.CompressFormat.JPEG,94,it)
            }
            return Card(id,0,side,null,Signature(ByteArray(432)),title = title,
                tags = if (id == 2L) listOf("Travel") else emptyList())
        }
        val cards = listOf(printed(1,"Tower",120,480),printed(2,"Coast",480,230),
            printed(3,"Bridge",450,300),printed(4,"Square",400,400))
        val activity = rule.activity
        try {
            rule.runOnUiThread {
                activity.setContent { MaterialTheme { Library(album,cards) } }
            }
            rule.waitUntil(5000) { cards.all {
                rule.onAllNodesWithContentDescription(it.title,useUnmergedTree = true)
                    .fetchSemanticsNodes().isNotEmpty()
            } }
            fun tile(name: String) = rule.onNodeWithText(name).getUnclippedBoundsInRoot()
            val tall = tile("Tower")
            val short = tile("Coast")
            val next = tile("Bridge")
            Log.i("PostSnapTest","Grid Tower=$tall Coast=$short Bridge=$next")
            assertTrue(tall.bottom-tall.top in 318.dp..321.dp)
            assertTrue(short.bottom < tall.bottom)
            assertTrue(short.left > tall.left)
            assertEquals(short.left,next.left)
            assertTrue(next.top-short.bottom in 13.dp..15.dp)
            assertTrue(next.top < tall.bottom)
            rule.onAllNodesWithText("Travel")[0].performClick()
            rule.onNodeWithText("Tower").assertDoesNotExist()
            rule.onNodeWithText("Coast").assertExists()
            rule.onNodeWithText("All").performClick()
            rule.onNodeWithContentDescription("Card options for Tower").performClick()
            rule.onNodeWithText("Card options").assertIsDisplayed()
            rule.onNodeWithText("Retake back").assertDoesNotExist()
            rule.onNodeWithText("Retake front").performClick()
            rule.runOnIdle {
                assertEquals(Retake(1,false,"grid-1.jpg"),album.retake)
                album.finishRetake(false)
            }
            rule.onNodeWithText("Tower").performClick()
            rule.runOnIdle { assertEquals(1L,album.selected) }
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }

    @Test fun realScanButtonFitsPreviewAndLibraryRestoresBars() {
        val activity = rule.activity
        val root = activity.window.decorView as android.view.ViewGroup
        rule.onNodeWithText("Scan", useUnmergedTree = true).performTouchInput { click() }
        rule.waitUntil(10000) {
            rule.onAllNodesWithContentDescription("Turn flash on").fetchSemanticsNodes().isNotEmpty()
        }
        rule.runOnIdle {
            val preview = root.descendants.filterIsInstance<PreviewView>().single()
            assertTrue(preview.height in 1..root.height && preview.width in 1..root.width)
            assertEquals(PreviewView.ScaleType.FIT_CENTER, preview.scaleType)
        }
        rule.onNodeWithContentDescription("Library").performClick()
        rule.onNodeWithText("Postcards").assertExists()
        rule.waitUntil(3000) {
            rule.runOnUiThread {
                ViewCompat.getRootWindowInsets(root)?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
            }
        }
    }

    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    @Test fun cameraStreamsWithoutSaving() {
        val activity = rule.activity
        assertEquals(PackageManager.PERMISSION_GRANTED, activity.checkSelfPermission(Manifest.permission.CAMERA))
        assertTrue(Vision.loaded)
        val frames = CountDownLatch(5)
        val analyzer = FrameAnalyzer({ frames.countDown() }, {})
        val cameraAlbum = Album(activity.application)
        val controls = mutableStateOf<CameraControls?>(null)
        val af = AtomicInteger(-1)
        val ae = AtomicInteger(-1)
        val awb = AtomicInteger(-1)
        val held = java.util.concurrent.atomic.AtomicBoolean()
        val observer = object : CameraCaptureSession.CaptureCallback() {
            override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
                af.set(result.get(CaptureResult.CONTROL_AF_MODE) ?: -1)
                ae.set(result.get(CaptureResult.CONTROL_AE_MODE) ?: -1)
                awb.set(result.get(CaptureResult.CONTROL_AWB_MODE) ?: -1)
                held.set(result.get(CaptureResult.CONTROL_AWB_LOCK) == true)
            }
        }
        try {
            rule.runOnUiThread {
                activity.setContent {
                    FullScreenPreview()
                    Box(Modifier.fillMaxSize()) {
                        CameraStream(analyzer, { controls.value = it }, {}, {}, observer)
                        ScanSurface(cameraAlbum, emptyList(), emptyList(), { _, _ -> null },
                            {}, controls = controls.value)
                    }
                }
            }
            rule.waitUntil(15000) { frames.count == 0L }
            rule.runOnIdle {
                val root = activity.window.decorView as android.view.ViewGroup
                val preview = root.descendants.filterIsInstance<PreviewView>().single()
                val bars = ViewCompat.getRootWindowInsets(root)!!
                Log.i("PostSnapTest", "window="+root.width+"x"+root.height+
                    " preview="+preview.width+"x"+preview.height+" AF="+af+" AE="+ae+" AWB="+awb)
                val buffer = requireNotNull(controls.value).buffer
                val fit = fitCamera(IntSize(root.width, root.height),buffer)
                assertEquals(fit.width,preview.width)
                assertEquals(fit.height,preview.height)
                assertTrue(preview.width == root.width || preview.height == root.height)
                val loc = IntArray(2)
                preview.getLocationInWindow(loc)
                assertEquals((root.height - fit.height)/2f,loc[1].toFloat(),1f)
                assertEquals((root.width - fit.width)/2f,loc[0].toFloat(),1f)
                assertFalse(bars.isVisible(WindowInsetsCompat.Type.statusBars()))
                assertFalse(bars.isVisible(WindowInsetsCompat.Type.navigationBars()))
            }
            val continuous = setOf(CaptureResult.CONTROL_AF_MODE_CONTINUOUS_PICTURE,
                CaptureResult.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            assertTrue(af.get() in continuous)
            assertTrue(ae.get() > CaptureResult.CONTROL_AE_MODE_OFF)
            assertEquals(CaptureResult.CONTROL_AWB_MODE_AUTO, awb.get())
            rule.onRoot().performTouchInput { click(center) }
            rule.waitUntil(3000) { af.get() == CaptureResult.CONTROL_AF_MODE_AUTO }
            rule.waitUntil(5500) { af.get() in continuous }
            rule.onRoot().performTouchInput {
                pinch(percentOffset(.35f,.50f),percentOffset(.65f,.50f),
                    percentOffset(.20f,.50f),percentOffset(.80f,.50f))
            }
            val camera = requireNotNull(controls.value)
            assertTrue(requireNotNull(analyzer.optics).pixels(1280,720) in 320.0..3840.0)
            if (camera.canZoom) {
                assertTrue(camera.zoomRatio > 1.05f)
                rule.runOnIdle { camera.resetZoom() }
            } else {
                assertEquals(1f, camera.camera.cameraInfo.zoomState.value!!.zoomRatio, .001f)
            }
            val capture = requireNotNull(camera.capture)
            val start = android.os.SystemClock.elapsedRealtime()
            val size = runBlocking {
                kotlinx.coroutines.withTimeout(8000) {
                    capture.readOnce { image ->
                        val bitmap = image.toBitmap()
                        try {
                            assertEquals(image.width,bitmap.width)
                            assertEquals(image.height,bitmap.height)
                            IntSize(image.cropRect.width(),image.cropRect.height())
                        } finally { bitmap.recycle() }
                    }
                }
            }
            Log.i("PostSnapTest","On tap "+size+" including decode in "+
                (android.os.SystemClock.elapsedRealtime()-start)+" ms")
            assertTrue(requireNotNull(size).width >= 1920)
            val initial = camera.camera.cameraInfo.exposureState.exposureCompensationIndex
            rule.onRoot().performTouchInput { swipe(percentOffset(.5f,.55f),percentOffset(.5f,.37f)) }
            rule.runOnIdle {
                assertEquals(initial,camera.camera.cameraInfo.exposureState.exposureCompensationIndex)
            }
            val camera2 = androidx.camera.camera2.interop.Camera2CameraInfo.from(camera.camera.cameraInfo)
            if (camera2.getCameraCharacteristic(android.hardware.camera2.CameraCharacteristics.CONTROL_AWB_LOCK_AVAILABLE) == true) {
                val shape = Quad(listOf(PointF(.2f,.2f),PointF(.8f,.2f),PointF(.8f,.5f),PointF(.2f,.5f)))
                val stable = Target(1,Detection(shape,Signature(ByteArray(432))),6)
                val time = android.os.SystemClock.elapsedRealtime()
                rule.runOnIdle {
                    camera.updateWhiteBalance(CaptureResult.CONTROL_AWB_STATE_CONVERGED)
                    camera.meter(Frame(listOf(stable),time,190))
                }
                rule.waitUntil(3500) { held.get() }
                rule.runOnIdle {
                    camera.meter(Frame(time = time+500,paperLevel = 198))
                    assertTrue(held.get())
                    camera.meter(Frame(time = time+2200,paperLevel = 190))
                }
                rule.waitUntil(3500) { !held.get() }
                Log.i("PostSnapTest","AWB locked and released")
            }
        } finally { analyzer.close() }
    }

    @Test fun reviewContactBeforeSavingAndPreserveEdits() {
        val app = rule.activity.application as PostSnapApp
        val dir = "contact-test-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        val album = Album(app,shelf)
        runBlocking {
            shelf.ready.first { it }
            shelf.save(sample("POSTCARD"),Signature(ByteArray(432)))
            val card = kotlinx.coroutines.withTimeout(30000) { shelf.cards.first { it.singleOrNull()?.front?.state == "ready" }.single() }
            shelf.correct(card.front,"Name: Lee Sam\nCompany: Nori Studio\nAddress: 3 River Road\nlee@example.org")
        }
        val activity = rule.activity
        try {
            rule.runOnUiThread {
                activity.setContent {
                    MaterialTheme {
                        val cards by shelf.cards.collectAsState()
                        Detail(album,cards.single(),cards)
                    }
                }
            }
            // Separate Person, Address, and Contact sections are all visible on Detail.
            rule.onNodeWithText("Person").performScrollTo().assertExists()
            rule.onNodeWithText("Address").performScrollTo().assertExists()
            rule.onNodeWithText("Contact").performScrollTo().assertExists()
            rule.onNodeWithText("Use Lee Sam").performScrollTo().performClick()
            rule.waitUntil(5000) { shelf.cards.value.single().name == "Lee Sam" }
            rule.onNodeWithText("Use Nori Studio").performScrollTo().performClick()
            rule.waitUntil(5000) { shelf.cards.value.single().company == "Nori Studio" }
            rule.onNodeWithContentDescription("Pick Email from text").performScrollTo().performClick()
            rule.onNodeWithText("lee@example.org").performClick()
            rule.onNodeWithContentDescription("Close Email choices").performClick()
            rule.waitUntil(5000) { shelf.cards.value.single().contact == "lee@example.org" }
            // Inline edit email right on Detail, and verify late OCR changes do not clobber the active draft.
            rule.onNodeWithText("lee@example.org").performScrollTo().performClick()
            rule.onNodeWithContentDescription("Email 1").performTextReplacement("new@example.org")
            runBlocking { shelf.correct(shelf.cards.value.single().front,"Name: Other\nother@example.org") }
            rule.onNode(hasText("new@example.org") and hasSetTextAction()).assertExists()
            rule.onNodeWithText("Save").performClick()
            rule.waitUntil(5000) { shelf.cards.value.single().contact == "new@example.org" }
            assertEquals("Lee Sam",shelf.cards.value.single().name)
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }

    @Test fun contactSectionsPickMultipleValuesFromTextAndSupportTyping() {
        val activity = rule.activity
        val app = activity.application as PostSnapApp
        val dir = "fields-test-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        val album = Album(app,shelf)
        try {
            runBlocking {
                shelf.ready.first { it }
                shelf.save(sample("CARD"),Signature(ByteArray(432)))
                val card = kotlinx.coroutines.withTimeout(30000) { shelf.cards.first { it.single().front.state == "ready" }.single() }
                shelf.correct(card.front,"Name: Lee Sam\nAddress: 18 Coast Ave\n+852 2345 6789\n+852 2345 6700\nlee@example.org\nriverclub")
                shelf.edit(card.id,name = "Lee Sam")
            }
            rule.runOnUiThread {
                activity.setContent {
                    val cards by shelf.cards.collectAsState()
                    MaterialTheme {
                        if (album.selected != null) Detail(album, cards.single(), cards)
                        else Library(album, cards)
                    }
                }
            }
            rule.runOnIdle { album.open(shelf.cards.value.single().id) }
            // Contact starts cleanly with Phone and Email; unused platforms are not forced on screen.
            rule.onNodeWithText("Phone").performScrollTo().assertExists()
            rule.onNodeWithText("Email").performScrollTo().assertExists()
            rule.onNodeWithText("WeChat").assertDoesNotExist()
            // Pick multiple Phone values directly from the Phone slot on Detail.
            rule.onNodeWithContentDescription("Pick Phone from text").performScrollTo().performClick()
            rule.onNodeWithText("+852 2345 6789").performClick()
            rule.onNodeWithText("+852 2345 6700").performClick()
            rule.onNodeWithContentDescription("Close Phone choices").performClick()
            rule.waitUntil(5000) { shelf.cards.value.single().methods.size == 2 }
            // Add a WeChat social account by picking an unrecognised line from card text.
            rule.onNodeWithText("Add social account").performScrollTo().performClick()
            rule.onNodeWithText("WeChat").performClick()
            rule.onNodeWithText("Pick from card text").performScrollTo().performClick()
            rule.onNodeWithText("riverclub").performScrollTo().performClick()
            rule.onNodeWithText("Save").performClick()
            rule.waitUntil(5000) { shelf.cards.value.single().methods.size == 3 }
            // Add an Instagram social account using the social sheet.
            rule.onNodeWithText("Add social account").performScrollTo().performClick()
            rule.onNodeWithText("Instagram").performScrollTo().performClick()
            rule.onNodeWithContentDescription("Social account value").performScrollTo().performTextReplacement("@nori.art")
            rule.onNodeWithText("Add").performScrollTo().performClick()
            rule.waitUntil(5000) { shelf.cards.value.single().methods.size == 4 }
            // Type a 3rd Phone value inline directly on Detail.
            rule.onNodeWithContentDescription("Add Phone").performScrollTo().performClick()
            rule.onNodeWithContentDescription("Phone 3").performScrollTo().performTextReplacement("+852 9999 7654")
            rule.onNodeWithText("Save").performScrollTo().performClick()
            rule.waitUntil(5000) { shelf.cards.value.single().methods.size == 5 }
            val card = shelf.cards.value.single()
            assertEquals("Lee Sam", card.name)
            assertEquals(listOf(
                ContactMethod(ContactType.PHONE, "+852 2345 6789"),
                ContactMethod(ContactType.PHONE, "+852 2345 6700"),
                ContactMethod(ContactType.PHONE, "+852 9999 7654"),
                ContactMethod(ContactType.WECHAT, "riverclub"),
                ContactMethod(ContactType.OTHER, "@nori.art", label = "Instagram")
            ), card.methods)
            // Direct contact buttons are available in Detail for Phone, WeChat, and Instagram.
            rule.onNodeWithContentDescription("Contact via Phone +852 2345 6789").performScrollTo().assertExists()
            rule.onNodeWithContentDescription("Contact via WeChat riverclub").performScrollTo().assertExists()
            rule.onNodeWithContentDescription("Contact via Instagram @nori.art").performScrollTo().assertExists()
            // Remove Phone 2 directly from the Detail row menu.
            rule.onNodeWithContentDescription("Options for Phone 2").performScrollTo().performClick()
            rule.onNodeWithText("Remove").performClick()
            rule.waitUntil(5000) { shelf.cards.value.single().methods.size == 4 }
            assertFalse(shelf.cards.value.single().contact.contains("6700"))
            // Assign Address via direct "Select to fill" inside Recognized text.
            rule.onNodeWithText("Select to fill").performScrollTo().performClick()
            rule.onNodeWithText("18 Coast Ave").performScrollTo().performClick()
            rule.onAllNodesWithText("Address").onLast().performScrollTo().performClick()
            rule.waitUntil(5000) {
                shelf.cards.value.single().methods.any { it.type == ContactType.ADDRESS && it.value == "18 Coast Ave" }
            }
            // Return to Library and verify card options exposes Phone, WeChat, and Instagram quick actions.
            rule.runOnIdle { album.selected = null }
            rule.onNodeWithContentDescription("Card options for Lee Sam").performClick()
            rule.onNodeWithText("Contact Lee Sam").assertIsDisplayed()
            rule.onNodeWithText("+852 2345 6789").assertIsDisplayed()
            rule.onNodeWithText("riverclub").assertIsDisplayed()
            rule.onNodeWithText("@nori.art").assertIsDisplayed()
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }

    @Test fun retakeBackCanRetryCancelAndReplaceOnlyOnConfirmation() {
        val activity = rule.activity
        val app = activity.application as PostSnapApp
        val dir = "retake-ui-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        val album = Album(app,shelf)
        val replacement = sample("WINTER")
        val sig = Signature(ByteArray(432))
        val quad = Quad(listOf(PointF(.1f,.2f),PointF(.9f,.2f),PointF(.9f,.6f),PointF(.1f,.6f)))
        val target = Target(1,Detection(quad,sig),3)
        try {
            val original = runBlocking {
                shelf.ready.first { it }
                val id = shelf.save(sample("FRONT"),sig).first
                shelf.save(sample("BACK"),sig,id)
                kotlinx.coroutines.withTimeout(30000) {
                    shelf.cards.first { it.single().back?.state == "ready" }.single()
                }
            }
            rule.runOnUiThread {
                album.open(original.id)
                activity.setContent {
                    val cards by shelf.cards.collectAsState()
                    MaterialTheme {
                        if (album.retake == null) Detail(album,cards.single(),cards)
                        else ScanSurface(album,cards,listOf(target),{ _,_ -> replacement },{ album.finishRetake(false) })
                    }
                }
            }
            fun retake() {
                rule.waitUntil(5000) {
                    rule.onAllNodesWithContentDescription("Front of postcard").fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithContentDescription("Front of postcard").performTouchInput { longClick() }
                rule.onNodeWithText("Retake back").performClick()
                rule.onNodeWithText("Tap the new back").assertExists()
                rule.onRoot().performTouchInput { click(percentOffset(.5f,.4f)) }
                rule.waitUntil(5000) {
                    rule.onAllNodesWithText("Replace back").fetchSemanticsNodes().isNotEmpty()
                }
                rule.onNodeWithText("Corners").assertExists()
                rule.onNodeWithText("Preview").assertExists()
            }
            retake()
            rule.onNodeWithContentDescription("Cancel crop").performClick()
            rule.onNodeWithText("Cancel").performClick()
            assertEquals(original.back,shelf.cards.value.single().back)
            retake()
            rule.onNodeWithText("Replace back").performClick()
            rule.waitUntil(30000) { shelf.cards.value.single().back?.text == "WINTER" }
            assertEquals(original.front,shelf.cards.value.single().front)
            rule.runOnIdle { assertTrue(album.showBack); assertNull(album.retake) }
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }

    @Test fun flipEmptyBackThenSwapFromMenu() {
        val app = rule.activity.application as PostSnapApp
        val dir = "flip-test-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        val album = Album(app,shelf)
        val id = runBlocking {
            shelf.ready.first { it }
            shelf.save(sample("FRONT"),Signature(ByteArray(432))).first
        }
        val activity = rule.activity
        try {
            rule.runOnUiThread {
                activity.setContent {
                    val cards by shelf.cards.collectAsState()
                    MaterialTheme { Detail(album,cards.single(),cards) }
                }
            }
            fun face(name: String) = rule.onNodeWithContentDescription("$name of postcard")
            rule.waitUntil(5000) {
                rule.onAllNodesWithContentDescription("Front of postcard").fetchSemanticsNodes().isNotEmpty()
            }
            face("Front").performTouchInput { click() }
            rule.onNodeWithText("Tap to scan back").assertExists()
            face("Back").performTouchInput { swipeDown() }
            face("Front").performTouchInput { swipeUp() }
            rule.runOnIdle { assertNull(album.pairing) }
            face("Back").performTouchInput { click() }
            rule.runOnIdle { assertEquals(id,album.pairing) }
            runBlocking {
                shelf.save(sample("BACK"),Signature(ByteArray(432) { 127 }),id)
            }
            rule.runOnIdle { album.finishPair(true) }
            rule.waitUntil(5000) {
                rule.onAllNodesWithContentDescription("Back of postcard").fetchSemanticsNodes().isNotEmpty()
            }
            face("Back").performTouchInput { swipeRight() }
            face("Front").performTouchInput { swipeLeft() }
            face("Back").performTouchInput {
                swipe(percentOffset(.18f,.2f),percentOffset(.82f,.8f))
            }
            face("Front").performTouchInput {
                swipe(percentOffset(.45f,.5f),percentOffset(.57f,.5f))
            }
            face("Front").performTouchInput { longClick() }
            rule.onNodeWithText("Swap front and back").performClick()
            rule.waitUntil(5000) { shelf.cards.value.single().signature.bytes[0].toInt() == 127 }
            rule.waitUntil(30000) {
                val card = shelf.cards.value.single()
                card.front.state != "pending" && card.back?.state != "pending"
            }
            assertEquals("BACK",shelf.cards.value.single().front.text)
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }

    @Test fun scannerOffersOnlyTheSavedDesignAndAddsAnUnrelatedWhiteCard() {
        val app = rule.activity.application as PostSnapApp
        val dir = "compare-test-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        val album = Album(app,shelf)
        album.scanning = true
        val original = sample("SUMMER","OCEAN")
        val unrelated = sample("","","","WINTER","FOREST")
        val first = Vision.savedSignature(original)
        val second = Vision.savedSignature(unrelated)
        assertTrue(first.distance(second) <= 21)
        val quad = Quad(listOf(PointF(.1f,.2f),PointF(.9f,.2f),PointF(.9f,.6f),PointF(.1f,.6f)))
        val target = mutableStateOf(Target(1,Detection(quad,first),5))
        val activity = rule.activity
        try {
            runBlocking {
                kotlinx.coroutines.withTimeout(30000) {
                    shelf.ready.first { it }
                    shelf.save(original,first)
                    shelf.cards.first { it.singleOrNull()?.front?.state == "ready" }
                }
            }
            rule.runOnUiThread {
                activity.setContent {
                    val cards by shelf.cards.collectAsState()
                    MaterialTheme {
                        ScanSurface(album,cards,listOf(target.value),
                            { item,_ -> if (item.id == 1L) original else unrelated },{})
                    }
                }
            }
            rule.waitUntil(10000) {
                rule.onAllNodesWithContentDescription("Compare postcard",substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            // Tapping the matched card offers "Matching design" with an option to replace the saved photo directly.
            val beforeFile = shelf.cards.value.single().front.file
            rule.onRoot().performTouchInput { click(percentOffset(.5f,.4f)) }
            rule.waitUntil(5000) { rule.onAllNodesWithText("Matching design").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Replace saved photo").performClick()
            rule.waitUntil(10000) {
                shelf.cards.value.size == 1 && shelf.cards.value.single().front.file != beforeFile
            }
            rule.onNodeWithText("Matching design").assertDoesNotExist()

            rule.runOnIdle { target.value = Target(2,Detection(quad,second),5) }
            rule.waitUntil(10000) {
                rule.onAllNodesWithContentDescription("Add postcard. WINTER",substring = true)
                    .fetchSemanticsNodes().isNotEmpty()
            }
            rule.onRoot().performTouchInput { click(percentOffset(.5f,.4f)) }
            rule.waitUntil(10000) {
                rule.onAllNodesWithContentDescription("Staged card 1").fetchSemanticsNodes().isNotEmpty()
            }
            rule.onNodeWithText("Matching design").assertDoesNotExist()
            // Committing via Library saves the staged card and runs OCR.
            rule.onNodeWithContentDescription("Library").performClick()
            rule.waitUntil(10000) { shelf.cards.value.size == 2 }
            rule.waitUntil(30000) { shelf.cards.value.all { it.front.state != "pending" } }
            assertTrue("WINTER" in shelf.cards.value.first().front.text)
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }

    @Test fun scannerTrayFlipAutoBackDragMergeAndAlbumDrop() {
        val app = rule.activity.application as PostSnapApp
        val dir = "tray-test-" + UUID.randomUUID()
        val shelf = Shelf(app,app.reader,dir)
        runBlocking { shelf.ready.first { it } }
        val album = Album(app,shelf)
        album.scanning = true
        val image = sample("POSTCARD")
        fun target(id: Long, top: Float): Target {
            val q = Quad(listOf(PointF(.16f,top), PointF(.84f,top),PointF(.84f,top+.21f),PointF(.16f,top+.21f)))
            return Target(id,Detection(q, Signature(kotlin.random.Random(id).nextBytes(432))),3)
        }
        val items = mutableStateOf(listOf(target(1,.12f),target(2,.54f)))
        val activity = rule.activity
        try {
            rule.runOnUiThread {
                activity.setContent {
                    MaterialTheme {
                        val cards by shelf.cards.collectAsState()
                        Box(Modifier.fillMaxSize()) {
                            if (album.scanning) ScanSurface(album,cards,items.value,{ _,_ -> image }, { album.closeScanner() })
                            else Library(album,cards)
                        }
                    }
                }
            }
            // No mode toggle clutter; tapping 2 fronts builds the bottom staging tray.
            rule.onNodeWithText("Front + Back").assertDoesNotExist()
            rule.onRoot().performTouchInput { click(percentOffset(.5f,.20f)) }
            rule.waitUntil(5000) { rule.onAllNodesWithContentDescription("Staged card 1").fetchSemanticsNodes().isNotEmpty() }
            rule.onRoot().performTouchInput { click(percentOffset(.5f,.60f)) }
            rule.waitUntil(5000) { rule.onAllNodesWithContentDescription("Staged card 2").fetchSemanticsNodes().isNotEmpty() }
            assertTrue(shelf.cards.value.isEmpty())

            // Tap Staged card 1 -> opens 4-corner Crop Editor; tap Apply to return cleanly.
            rule.onNodeWithContentDescription("Staged card 1").performClick()
            rule.waitUntil(5000) { rule.onAllNodesWithText("Adjust corners").fetchSemanticsNodes().isNotEmpty() }
            rule.onNodeWithText("Apply").performClick()
            rule.waitUntil(5000) { rule.onAllNodesWithText("Adjust corners").fetchSemanticsNodes().isEmpty() }

            // Swipe Staged card 2 -> flips 3D to its empty back; next shot automatically pastes to back & saves to album!
            rule.onNodeWithContentDescription("Staged card 2").performTouchInput { swipeUp() }
            rule.waitUntil(5000) { rule.onAllNodesWithContentDescription("Staged card 2 back ready").fetchSemanticsNodes().isNotEmpty() }
            rule.runOnIdle { items.value = listOf(target(3,.12f)) }
            rule.onRoot().performTouchInput { click(percentOffset(.5f,.20f)) }
            rule.waitUntil(5000) { shelf.cards.value.size == 1 && shelf.cards.value.single().back != null }
            assertEquals(1, album.added.size)

            // Tap Undo -> removes the bad back and restores Staged card 2 flipped back into the tray!
            rule.onNodeWithContentDescription("Undo").performClick()
            rule.waitUntil(5000) {
                shelf.cards.value.isEmpty() &&
                    rule.onAllNodesWithContentDescription("Staged card 2 back ready").fetchSemanticsNodes().isNotEmpty()
            }
            // Swipe Staged card 2 again to flip back to front, then long-press & drag onto Staged card 1 to merge!
            rule.onNodeWithContentDescription("Staged card 2 back ready").performTouchInput { swipeUp() }
            rule.waitUntil(5000) { rule.onAllNodesWithContentDescription("Staged card 2").fetchSemanticsNodes().isNotEmpty() }
            val card1Bounds = rule.onNodeWithContentDescription("Staged card 1").getUnclippedBoundsInRoot()
            val card2Bounds = rule.onNodeWithContentDescription("Staged card 2").getUnclippedBoundsInRoot()
            val dx = with(rule.density) { ((card1Bounds.left + card1Bounds.right) / 2 - (card2Bounds.left + card2Bounds.right) / 2).toPx() }
            rule.onNodeWithContentDescription("Staged card 2").performTouchInput {
                down(center)
                advanceEventTime(550)
                moveBy(androidx.compose.ui.geometry.Offset(dx, 0f))
                advanceEventTime(100)
                up()
            }
            rule.waitUntil(5000) { shelf.cards.value.size == 1 && shelf.cards.value.single().back != null }

            // Stage a 3rd card and drag it directly onto the Album thumbnail to save as front-only!
            rule.runOnIdle { items.value = listOf(target(4,.12f)) }
            rule.onRoot().performTouchInput { click(percentOffset(.5f,.20f)) }
            rule.waitUntil(5000) { rule.onAllNodesWithContentDescription("Staged card 1").fetchSemanticsNodes().isNotEmpty() }
            val stagedBounds = rule.onNodeWithContentDescription("Staged card 1").getUnclippedBoundsInRoot()
            val libBounds = rule.onNodeWithContentDescription("Library").getUnclippedBoundsInRoot()
            val toLib = with(rule.density) {
                androidx.compose.ui.geometry.Offset(
                    ((libBounds.left + libBounds.right) / 2 - (stagedBounds.left + stagedBounds.right) / 2).toPx(),
                    ((libBounds.top + libBounds.bottom) / 2 - (stagedBounds.top + stagedBounds.bottom) / 2).toPx()
                )
            }
            rule.onNodeWithContentDescription("Staged card 1").performTouchInput {
                down(center)
                advanceEventTime(550)
                moveBy(toLib)
                advanceEventTime(100)
                up()
            }
            rule.waitUntil(5000) { shelf.cards.value.size == 2 && shelf.cards.value.first().back == null }

            // Exit to Library and verify gallery column density and Library options work cleanly.
            rule.onNodeWithContentDescription("Library").performClick()
            rule.onNodeWithText("Postcards").assertExists()
            rule.runOnIdle { album.updateColumns(3) }
            rule.runOnIdle { assertEquals(3, album.columns) }
            rule.runOnIdle { album.updateColumns(2) }
            rule.onNodeWithContentDescription("Library options").performClick()
            rule.onNodeWithText("Select postcards").assertIsDisplayed()
            rule.onNodeWithText("Settings").assertIsDisplayed()
            rule.onNodeWithText("Select postcards").performClick()
            rule.onNodeWithText("0 selected").assertIsDisplayed()
            rule.onNodeWithContentDescription("Cancel selection").performClick()
            rule.waitUntil(45000) { shelf.cards.value.all { it.front.state != "pending" } }
        } finally { File(app.noBackupFilesDir,dir).deleteRecursively() }
    }
}
