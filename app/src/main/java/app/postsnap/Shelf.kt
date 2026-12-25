package app.postsnap

import android.app.Application
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.os.Process
import androidx.core.database.sqlite.transaction
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

class PostSnapApp : Application() {
    val reader by lazy { OfflineReader() }
    val shelf by lazy { Shelf(this, reader) }
    override fun onCreate() {
        super.onCreate()
        DocAligner.init(this)
        PpOcrEngine.init(this)
    }
}

private class Database(context: Context, name: String) : SQLiteOpenHelper(context, name, null, 9) {
    private fun createMethods(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE contact_method(card INTEGER NOT NULL REFERENCES card(id) ON DELETE CASCADE,
            position INTEGER NOT NULL,kind TEXT NOT NULL,value TEXT NOT NULL,label TEXT DEFAULT '',PRIMARY KEY(card,position))""")
    }
    private fun createCardExtensions(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS card_field(card INTEGER NOT NULL REFERENCES card(id) ON DELETE CASCADE,
            position INTEGER NOT NULL,fieldKey TEXT NOT NULL,value TEXT NOT NULL,label TEXT DEFAULT '',PRIMARY KEY(card,position))""")
        db.execSQL("""CREATE TABLE IF NOT EXISTS card_barcode(card INTEGER NOT NULL REFERENCES card(id) ON DELETE CASCADE,
            position INTEGER NOT NULL,format TEXT NOT NULL,value TEXT NOT NULL,back INTEGER NOT NULL DEFAULT 0,PRIMARY KEY(card,position))""")
    }
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE card(id INTEGER PRIMARY KEY AUTOINCREMENT, created INTEGER NOT NULL,
            signature BLOB NOT NULL, backSignature BLOB, title TEXT DEFAULT '', name TEXT DEFAULT '',
            contact TEXT DEFAULT '', company TEXT DEFAULT '', notes TEXT DEFAULT '', isNew INTEGER DEFAULT 0,
            role TEXT DEFAULT '', department TEXT DEFAULT '', cardType TEXT DEFAULT 'postcard',
            cardTypeLocked INTEGER DEFAULT 0)""")
        db.execSQL("""CREATE TABLE side(file TEXT PRIMARY KEY, card INTEGER NOT NULL REFERENCES card(id) ON DELETE CASCADE,
            back INTEGER NOT NULL, raw TEXT DEFAULT '', correction TEXT, state TEXT DEFAULT 'pending',
            lines TEXT DEFAULT '[]', aspect REAL, UNIQUE(card,back))""")
        db.execSQL("CREATE TABLE tag(id INTEGER PRIMARY KEY, key TEXT UNIQUE, label TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE card_tag(card INTEGER REFERENCES card(id) ON DELETE CASCADE,
            tag INTEGER REFERENCES tag(id), PRIMARY KEY(card, tag))""")
        db.execSQL("CREATE INDEX by_tag ON card_tag(tag)")
        createMethods(db)
        createCardExtensions(db)
    }
    override fun onUpgrade(db: SQLiteDatabase, old: Int, new: Int) {
        if (old == 1) db.execSQL("ALTER TABLE card ADD COLUMN backSignature BLOB")
        if (old < 3) createMethods(db)
        if (old < 4) db.execSQL("ALTER TABLE side ADD COLUMN aspect REAL")
        if (old < 5) {
            db.execSQL("ALTER TABLE card ADD COLUMN company TEXT DEFAULT ''")
            db.execSQL("ALTER TABLE card ADD COLUMN notes TEXT DEFAULT ''")
        }
        if (old < 6) {
            // Version 3+ already created contact_method without the label column.
            if (old >= 3) db.execSQL("ALTER TABLE contact_method ADD COLUMN label TEXT DEFAULT ''")
        }
        if (old < 7) {
            db.execSQL("ALTER TABLE card ADD COLUMN isNew INTEGER DEFAULT 0")
        }
        if (old < 8) {
            db.execSQL("ALTER TABLE card ADD COLUMN role TEXT DEFAULT ''")
            db.execSQL("ALTER TABLE card ADD COLUMN department TEXT DEFAULT ''")
        }
        if (old < 9) {
            db.execSQL("ALTER TABLE card ADD COLUMN cardType TEXT DEFAULT 'postcard'")
            db.execSQL("ALTER TABLE card ADD COLUMN cardTypeLocked INTEGER DEFAULT 0")
            createCardExtensions(db)
        }
    }
}

data class StagedFile(val file: File, val aspect: Float)
data class StagedSide(val file: File, val aspect: Float, val signature: Signature, val preview: Bitmap? = null)
data class RestoredSide(
    val file: File,
    val aspect: Float,
    val raw: String = "",
    val correction: String? = null,
    val state: String = "ready",
    val signature: Signature
)
data class RestoredCard(
    val created: Long,
    val title: String,
    val name: String,
    val company: String,
    val notes: String,
    val methods: List<ContactMethod>,
    val tags: List<String>,
    val front: RestoredSide,
    val back: RestoredSide? = null,
    val role: String = "",
    val department: String = "",
    val cardType: CardType = CardType.POSTCARD,
    val fields: List<CardField> = emptyList(),
    val barcodes: List<CardBarcode> = emptyList()
)

class Shelf(context: Context, private val reader: OfflineReader, directory: String = "library") {
    private val cacheRoot = context.cacheDir
    private val root = File(context.noBackupFilesDir, directory).apply { mkdirs() }
    private val stagingDir = File(root, "staging").apply { mkdirs() }
    private val helper = Database(context, File(root, "index.db").absolutePath)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ocrDispatcher = Executors.newSingleThreadExecutor { runnable ->
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            runnable.run()
        }, "PostSnap-OCR").apply { isDaemon = true }
    }.asCoroutineDispatcher()
    private val mutex = Mutex()
    private val ocrLock = Mutex()
    private val _cards = MutableStateFlow<List<Card>>(emptyList())
    val cards = _cards.asStateFlow()
    val ready = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    fun clearError() { error.value = null }

    init {
        scope.launch {
            runCatching {
                write {
                    // Read only JPEG headers for pre-0.1.9 sides, before publishing the first grid.
                    val missing = rawQuery("SELECT file FROM side WHERE aspect IS NULL",null).use {
                        buildList { while (it.moveToNext()) add(it.getString(0)) }
                    }
                    for (name in missing) {
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFile(File(root,name).path,bounds)
                        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                            execSQL("UPDATE side SET aspect=? WHERE file=?",
                                arrayOf(bounds.outWidth.toDouble()/bounds.outHeight,name))
                        }
                    }
                    val live = mutableSetOf<String>()
                    rawQuery("SELECT file,back FROM side", null).use {
                        while (it.moveToNext()) {
                            live += it.getString(0)
                            if (it.getInt(1) == 0) live += thumbnail(it.getString(0))
                        }
                    }
                    root.listFiles()?.filter { it.extension == "jpg" && it.name !in live }?.forEach { it.delete() }
                    stagingDir.listFiles()?.forEach { it.delete() }
                    File(cacheRoot, "exports").deleteRecursively()
                    File(cacheRoot, "updates").deleteRecursively()
                    cacheRoot.listFiles()?.filter { it.isDirectory && it.name.startsWith("import-zip-") }
                        ?.forEach { it.deleteRecursively() }
                }
                ready.value = true
                resumeOcr()
            }.onFailure { error.value = "Couldn't open the library" }
        }
    }

    private suspend fun <T> write(block: SQLiteDatabase.() -> T): T = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = helper.writableDatabase
            val result = db.transaction { block() }
            _cards.value = readCards(db)
            result
        }
    }

    private fun readCards(db: SQLiteDatabase): List<Card> {
        val methods = mutableMapOf<Long, MutableList<ContactMethod>>()
        db.rawQuery("SELECT card,kind,value,label FROM contact_method ORDER BY card,position",null).use {
            while (it.moveToNext()) {
                val type = ContactType.entries.firstOrNull { kind -> kind.name == it.getString(1) } ?: ContactType.OTHER
                methods.getOrPut(it.getLong(0)) { mutableListOf() } += ContactMethod(type, it.getString(2), it.getString(3).orEmpty())
            }
        }
        val tags = mutableMapOf<Long, MutableList<String>>()
        db.rawQuery("SELECT card,label FROM card_tag JOIN tag ON tag.id=card_tag.tag ORDER BY card_tag.rowid", null).use {
            while (it.moveToNext()) tags.getOrPut(it.getLong(0)) { mutableListOf() } += it.getString(1)
        }
        val sides = mutableMapOf<Pair<Long,Boolean>, Side>()
        db.rawQuery("SELECT card,back,file,raw,correction,state,aspect FROM side", null).use {
            while (it.moveToNext()) sides[it.getLong(0) to (it.getInt(1)==1)] =
                Side(it.getString(2), it.getString(3), it.getString(4), it.getString(5),
                    it.getFloat(6).takeIf { ratio -> ratio > 0f } ?: 1.5f)
        }
        val fields = mutableMapOf<Long, MutableList<CardField>>()
        db.rawQuery("SELECT card,fieldKey,value,label FROM card_field ORDER BY card,position", null).use {
            while (it.moveToNext()) {
                fields.getOrPut(it.getLong(0)) { mutableListOf() } +=
                    CardField(it.getString(1).orEmpty(), it.getString(2).orEmpty(), it.getString(3).orEmpty())
            }
        }
        val barcodes = mutableMapOf<Long, MutableList<CardBarcode>>()
        db.rawQuery("SELECT card,format,value,back FROM card_barcode ORDER BY card,position", null).use {
            while (it.moveToNext()) {
                barcodes.getOrPut(it.getLong(0)) { mutableListOf() } +=
                    CardBarcode(it.getString(1).orEmpty(), it.getString(2).orEmpty(), it.getInt(3) != 0)
            }
        }
        val previous = _cards.value.associateBy { it.id }
        return buildList {
            db.rawQuery(
                "SELECT id,created,signature,backSignature,title,name,contact,company,notes,isNew,role,department,cardType FROM card ORDER BY id DESC",
                null
            ).use {
                while (it.moveToNext()) {
                    val id = it.getLong(0)
                    val front = sides[id to false] ?: continue
                    val next = Card(
                        id = id,
                        created = it.getLong(1),
                        front = front,
                        back = sides[id to true],
                        signature = Signature(it.getBlob(2)),
                        title = it.getString(4).orEmpty(),
                        name = it.getString(5).orEmpty(),
                        methods = methods[id] ?: legacyMethods(it.getString(6).orEmpty()),
                        tags = tags[id].orEmpty(),
                        company = it.getString(7).orEmpty(),
                        notes = it.getString(8).orEmpty(),
                        isNew = it.getInt(9) != 0,
                        role = it.getString(10).orEmpty(),
                        department = it.getString(11).orEmpty(),
                        backSignature = if (it.isNull(3)) null else Signature(it.getBlob(3)),
                        cardType = CardType.fromKey(it.getString(12)),
                        fields = fields[id].orEmpty(),
                        barcodes = barcodes[id].orEmpty()
                    )
                    val prior = previous[id]
                    add(if (prior == next) prior else next)
                }
            }
        }
    }

    private fun thumbnail(file: String) = "small-$file"
    fun file(side: Side, small: Boolean = false) = File(root, if (small) thumbnail(side.file) else side.file)

    private fun jpeg(image: Bitmap, file: File, sync: Boolean = true) {
        file.outputStream().use { stream ->
            check(image.compress(Bitmap.CompressFormat.JPEG, 95, stream))
            if (sync) stream.fd.sync()
        }
    }

    private fun makeThumbnail(image: Bitmap, name: String) {
        val ratio = minOf(1f, 480f / maxOf(image.width, image.height))
        val small = Bitmap.createScaledBitmap(image,(image.width*ratio).toInt().coerceAtLeast(1),
            (image.height*ratio).toInt().coerceAtLeast(1),true)
        try { jpeg(small,File(root,thumbnail(name))) }
        finally { if (small !== image) small.recycle() }
    }

    suspend fun swap(card: Card) {
        val back = requireNotNull(card.back)
        val backThumb = File(root, thumbnail(back.file))
        val hadBackThumb = backThumb.exists()
        val fallbackSignature = withContext(Dispatchers.IO) {
            val image = requireNotNull(BitmapFactory.decodeFile(file(back).path))
            try {
                makeThumbnail(image, back.file)
                Vision.savedSignature(image).bytes
            } finally { image.recycle() }
        }
        try {
            write {
                val id = card.id.toString()
                // The file checks also prevent a stale menu action from swapping a newer pair.
                fun move(side: Side, from: Int, to: Int) {
                    check(update("side", ContentValues().apply { put("back", to) },
                        "card=? AND file=? AND back=?", arrayOf(id, side.file, from.toString())) == 1)
                }
                move(card.front, 0, 2)
                move(back, 1, 0)
                move(card.front, 2, 1)
                val signature = rawQuery("SELECT backSignature FROM card WHERE id=?", arrayOf(id)).use {
                    check(it.moveToFirst())
                    if (it.isNull(0)) fallbackSignature else it.getBlob(0)
                }
                check(update("card", ContentValues().apply {
                    put("signature", signature)
                    put("backSignature", card.signature.bytes)
                }, "id=?", arrayOf(id)) == 1)
            }
        } catch (e: Throwable) {
            if (!hadBackThumb) withContext(Dispatchers.IO) { backThumb.delete() }
            throw e
        }
        withContext(Dispatchers.IO) { File(root, thumbnail(card.front.file)).delete() }
    }

    private fun moveFile(source: File, target: File) {
        if (!source.renameTo(target)) {
            source.copyTo(target, overwrite = true)
            source.delete()
        }
    }

    fun allocateStagedFile(): File {
        stagingDir.mkdirs()
        return File(stagingDir, UUID.randomUUID().toString() + ".jpg")
    }

    suspend fun writeStagedFile(image: Bitmap, target: File, quality: Int = 93): StagedFile = withContext(Dispatchers.IO) {
        stagingDir.mkdirs()
        val aspect = image.width.toDouble() / image.height
        val tmp = File(stagingDir, target.name + ".tmp")
        try {
            tmp.outputStream().use { stream ->
                check(image.compress(Bitmap.CompressFormat.JPEG, quality, stream))
            }
            moveFile(tmp, target)
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
        StagedFile(target, aspect.toFloat())
    }

    suspend fun stage(image: Bitmap): StagedFile = withContext(Dispatchers.IO) {
        stagingDir.mkdirs()
        val file = File(stagingDir, UUID.randomUUID().toString() + ".jpg")
        val aspect = image.width.toDouble() / image.height
        jpeg(image, file, sync = false)
        StagedFile(file, aspect.toFloat())
    }

    suspend fun discardStaged(file: File) = withContext(Dispatchers.IO) {
        file.delete()
        Unit
    }

    // Move already-encoded staged JPEGs into the library in a single atomic transaction.
    suspend fun commitStaged(front: StagedSide, back: StagedSide? = null): Pair<Long, String?> {
        val frontName = UUID.randomUUID().toString() + ".jpg"
        val backName = if (back != null) UUID.randomUUID().toString() + ".jpg" else null
        val frontDest = File(root, frontName)
        val backDest = backName?.let { File(root, it) }
        withContext(Dispatchers.IO) {
            if (front.preview != null && !front.preview.isRecycled) {
                makeThumbnail(front.preview, frontName)
            } else {
                val bmp = requireNotNull(BitmapFactory.decodeFile(front.file.path))
                try { makeThumbnail(bmp, frontName) } finally { bmp.recycle() }
            }
            moveFile(front.file, frontDest)
            if (back != null && backDest != null) moveFile(back.file, backDest)
        }
        val id = try {
            write {
                val id = insertOrThrow("card", null, ContentValues().apply {
                    put("created", System.currentTimeMillis())
                    put("signature", front.signature.bytes)
                    if (back != null) put("backSignature", back.signature.bytes)
                    put("isNew", 1)
                })
                insertOrThrow("side", null, ContentValues().apply {
                    put("file", frontName)
                    put("card", id)
                    put("back", 0)
                    put("aspect", front.aspect.toDouble())
                })
                if (back != null && backName != null) {
                    insertOrThrow("side", null, ContentValues().apply {
                        put("file", backName)
                        put("card", id)
                        put("back", 1)
                        put("aspect", back.aspect.toDouble())
                    })
                }
                id
            }
        } catch (e: Throwable) {
            withContext(Dispatchers.IO) {
                if (frontDest.exists()) moveFile(frontDest, front.file)
                if (back != null && backDest != null && backDest.exists()) moveFile(backDest, back.file)
                File(root, thumbnail(frontName)).delete()
            }
            throw e
        }
        resumeOcr()
        return id to backName
    }

    // Pull a recently committed card back out of the album into staging files for instant undo.
    suspend fun uncommitToStage(card: Card): Pair<StagedFile, StagedFile?> {
        val copied = withContext(Dispatchers.IO) {
            stagingDir.mkdirs()
            val frontStage = File(stagingDir, UUID.randomUUID().toString() + ".jpg")
            file(card.front).copyTo(frontStage, overwrite = true)
            val backStage = card.back?.let { backSide ->
                val target = File(stagingDir, UUID.randomUUID().toString() + ".jpg")
                file(backSide).copyTo(target, overwrite = true)
                StagedFile(target, backSide.aspect)
            }
            StagedFile(frontStage, card.front.aspect) to backStage
        }
        try {
            deleteCard(card)
        } catch (e: Throwable) {
            withContext(Dispatchers.IO) {
                copied.first.file.delete()
                copied.second?.file?.delete()
            }
            throw e
        }
        return copied
    }

    // Move an already-encoded staged JPEG into an existing card's back slot atomically.
    suspend fun saveBackStaged(backOf: Long, side: StagedSide): Pair<Long, String> {
        val fileName = UUID.randomUUID().toString() + ".jpg"
        val dest = File(root, fileName)
        withContext(Dispatchers.IO) { moveFile(side.file, dest) }
        try {
            write {
                execSQL("UPDATE card SET backSignature=? WHERE id=?", arrayOf(side.signature.bytes, backOf))
                insertOrThrow("side", null, ContentValues().apply {
                    put("file", fileName)
                    put("card", backOf)
                    put("back", 1)
                    put("aspect", side.aspect.toDouble())
                })
            }
        } catch (e: Throwable) {
            withContext(Dispatchers.IO) {
                if (dest.exists()) moveFile(dest, side.file)
            }
            throw e
        }
        resumeOcr()
        return backOf to fileName
    }

    // Complete the private files before publishing the row. Failed transactions clean up immediately.
    suspend fun save(image: Bitmap, signature: Signature, backOf: Long? = null): Pair<Long,String> {
        val file = UUID.randomUUID().toString() + ".jpg"
        val aspect = image.width.toDouble() / image.height
        withContext(Dispatchers.IO) {
            jpeg(image, File(root, file))
            if (backOf == null) makeThumbnail(image, file)
        }
        val id = try {
            write {
                if (backOf != null) {
                    execSQL("UPDATE card SET backSignature=? WHERE id=?", arrayOf(signature.bytes, backOf))
                }
                val id = backOf ?: insertOrThrow("card", null, ContentValues().apply {
                    put("created", System.currentTimeMillis())
                    put("signature", signature.bytes)
                    put("isNew", 1)
                })
                insertOrThrow("side", null, ContentValues().apply {
                    put("file", file)
                    put("card", id)
                    put("back", if (backOf == null) 0 else 1)
                    put("aspect", aspect)
                })
                id
            }
        } catch (e: Throwable) {
            withContext(Dispatchers.IO) {
                File(root, file).delete()
                if (backOf == null) File(root, thumbnail(file)).delete()
            }
            throw e
        }
        resumeOcr()
        return id to file
    }

    suspend fun undoBack(id: Long, file: String) {
        write {
            check(delete("side", "card=? AND back=1 AND file=? AND correction IS NULL",
                arrayOf(id.toString(), file)) == 1)
            execSQL("UPDATE card SET backSignature=NULL WHERE id=?",arrayOf(id))
        }
        withContext(Dispatchers.IO) { File(root, file).delete() }
    }

    suspend fun deleteCard(card: Card) {
        val sides = listOfNotNull(card.front,card.back)
        val args = arrayOf(card.id.toString())
        write {
            // Refuse a confirmation made before a retake, swap or new pairing.
            val files = rawQuery("SELECT file FROM side WHERE card=? ORDER BY back",args).use {
                buildList { while (it.moveToNext()) add(it.getString(0)) }
            }
            check(files == sides.map { it.file })
            // Older libraries may not have cascading foreign keys on every table.
            delete("card_tag","card=?",args)
            delete("contact_method","card=?",args)
            delete("card_field","card=?",args)
            delete("card_barcode","card=?",args)
            delete("side","card=?",args)
            check(delete("card","id=?",args) == 1)
            execSQL("DELETE FROM tag WHERE id NOT IN (SELECT tag FROM card_tag)")
        }
        // A failed transaction leaves the images intact. Startup also sweeps orphaned JPEGs.
        withContext(Dispatchers.IO) {
            for (side in sides) {
                file(side).delete()
                file(side,true).delete()
            }
        }
    }

    // Delete multiple cards in a single atomic SQLite transaction, cleaning orphan tags and image files.
    suspend fun deleteCards(targets: List<Card>): List<Card> {
        val unique = targets.distinctBy { it.id }
        if (unique.isEmpty()) return emptyList()
        val removedCards = mutableListOf<Card>()
        val filesToDelete = mutableListOf<String>()
        write {
            for (card in unique) {
                val args = arrayOf(card.id.toString())
                val dbFiles = rawQuery("SELECT file FROM side WHERE card=?", args).use {
                    buildList { while (it.moveToNext()) add(it.getString(0)) }
                }
                if (dbFiles.isEmpty()) continue
                delete("card_tag", "card=?", args)
                delete("contact_method", "card=?", args)
                delete("card_field", "card=?", args)
                delete("card_barcode", "card=?", args)
                delete("side", "card=?", args)
                if (delete("card", "id=?", args) == 1) {
                    removedCards += card
                    filesToDelete += dbFiles
                }
            }
            if (removedCards.isNotEmpty()) {
                execSQL("DELETE FROM tag WHERE id NOT IN (SELECT tag FROM card_tag)")
            }
        }
        withContext(Dispatchers.IO) {
            for (name in filesToDelete) {
                File(root, name).delete()
                File(root, thumbnail(name)).delete()
            }
        }
        return removedCards
    }

    // Restore a full postcard (images, OCR/corrections, metadata, contacts, tags) from a backup archive.
    suspend fun restoreCard(item: RestoredCard): Long {
        val frontName = UUID.randomUUID().toString() + ".jpg"
        val backName = if (item.back != null) UUID.randomUUID().toString() + ".jpg" else null
        val frontDest = File(root, frontName)
        val backDest = backName?.let { File(root, it) }
        val resolvedFrontAspect: Float
        val resolvedBackAspect: Float?
        withContext(Dispatchers.IO) {
            item.front.file.copyTo(frontDest, overwrite = true)
            val frontBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(frontDest.path, frontBounds)
            resolvedFrontAspect = if (frontBounds.outWidth > 0 && frontBounds.outHeight > 0) {
                frontBounds.outWidth.toFloat() / frontBounds.outHeight.toFloat()
            } else {
                item.front.aspect.takeIf { it > 0.05f } ?: 1.5f
            }
            val longest = maxOf(frontBounds.outWidth, frontBounds.outHeight)
            var sample = 1
            while (longest / (sample * 2) >= 480) sample *= 2
            val thumbBmp = requireNotNull(
                BitmapFactory.decodeFile(frontDest.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ) { "Corrupt front image in backup" }
            try {
                makeThumbnail(thumbBmp, frontName)
            } finally {
                thumbBmp.recycle()
            }
            resolvedBackAspect = if (item.back != null && backDest != null) {
                item.back.file.copyTo(backDest, overwrite = true)
                val backBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(backDest.path, backBounds)
                if (backBounds.outWidth > 0 && backBounds.outHeight > 0) {
                    backBounds.outWidth.toFloat() / backBounds.outHeight.toFloat()
                } else {
                    item.back.aspect.takeIf { it > 0.05f } ?: 1.5f
                }
            } else null
        }
        val validState = { s: String -> if (s in setOf("ready", "pending", "failed")) s else "ready" }
        val frontState = validState(item.front.state)
        val backState = item.back?.let { validState(it.state) }
        val id = try {
            write {
                val createdAt = if (item.created > 0L) item.created else System.currentTimeMillis()
                val id = insertOrThrow("card", null, ContentValues().apply {
                    put("created", createdAt)
                    put("signature", item.front.signature.bytes)
                    if (item.back != null) put("backSignature", item.back.signature.bytes)
                    put("title", item.title.trim())
                    put("name", item.name.trim())
                    put("role", item.role.trim())
                    put("department", item.department.trim())
                    put("contact", "")
                    put("company", item.company.trim())
                    put("notes", item.notes.trim())
                    put("cardType", item.cardType.key)
                    put("cardTypeLocked", if (item.cardType != CardType.POSTCARD) 1 else 0)
                })
                insertOrThrow("side", null, ContentValues().apply {
                    put("file", frontName)
                    put("card", id)
                    put("back", 0)
                    put("raw", item.front.raw)
                    if (item.front.correction != null) put("correction", item.front.correction)
                    put("state", frontState)
                    put("lines", "[]")
                    put("aspect", resolvedFrontAspect.toDouble())
                })
                if (item.back != null && backName != null && resolvedBackAspect != null && backState != null) {
                    insertOrThrow("side", null, ContentValues().apply {
                        put("file", backName)
                        put("card", id)
                        put("back", 1)
                        put("raw", item.back.raw)
                        if (item.back.correction != null) put("correction", item.back.correction)
                        put("state", backState)
                        put("lines", "[]")
                        put("aspect", resolvedBackAspect.toDouble())
                    })
                }
                cleanMethods(item.methods).forEachIndexed { position, method ->
                    insertOrThrow("contact_method", null, ContentValues().apply {
                        put("card", id)
                        put("position", position)
                        put("kind", method.type.name)
                        put("value", method.value)
                        put("label", method.label)
                    })
                }
                cleanCardFields(item.fields).forEachIndexed { position, field ->
                    insertOrThrow("card_field", null, ContentValues().apply {
                        put("card", id)
                        put("position", position)
                        put("fieldKey", field.key)
                        put("value", field.value)
                        put("label", field.label)
                    })
                }
                cleanCardBarcodes(item.barcodes).forEachIndexed { position, barcode ->
                    insertOrThrow("card_barcode", null, ContentValues().apply {
                        put("card", id)
                        put("position", position)
                        put("format", barcode.normalizedFormat)
                        put("value", barcode.value)
                        put("back", if (barcode.back) 1 else 0)
                    })
                }
                for (tag in cleanTags(item.tags)) {
                    execSQL("INSERT OR IGNORE INTO tag(key,label) VALUES(?,?)", arrayOf(tagKey(tag), tag))
                    execSQL("INSERT INTO card_tag(card,tag) SELECT ?,id FROM tag WHERE key=?", arrayOf<Any>(id, tagKey(tag)))
                }
                id
            }
        } catch (e: Throwable) {
            withContext(Dispatchers.IO) {
                frontDest.delete()
                File(root, thumbnail(frontName)).delete()
                backDest?.delete()
            }
            throw e
        }
        if (frontState == "pending" || backState == "pending") resumeOcr()
        return id
    }

    suspend fun rotateSide(card: Card, back: Boolean, quarterTurnsCw: Int = 1): String? {
        val norm = ((quarterTurnsCw % 4) + 4) % 4
        if (norm == 0) return null
        val side = if (back) card.back ?: return null else card.front
        val oldFile = side.file
        val next = UUID.randomUUID().toString() + ".jpg"
        val aspect: Double = withContext(Dispatchers.IO) {
            val src = requireNotNull(BitmapFactory.decodeFile(File(root, oldFile).path)) {
                "Couldn't open postcard photo"
            }
            val matrix = Matrix().apply { postRotate(90f * norm) }
            val rotated = Bitmap.createBitmap(src, 0, 0, src.width, src.height, matrix, true)
            try {
                jpeg(rotated, File(root, next))
                if (!back) makeThumbnail(rotated, next)
                rotated.width.toDouble() / rotated.height.toDouble()
            } finally {
                if (rotated !== src && !rotated.isRecycled) rotated.recycle()
                if (!src.isRecycled) src.recycle()
            }
        }
        try {
            write {
                val values = ContentValues().apply {
                    put("file", next)
                    put("aspect", aspect)
                }
                check(
                    update(
                        "side",
                        values,
                        "card=? AND back=? AND file=?",
                        arrayOf(card.id.toString(), if (back) "1" else "0", oldFile)
                    ) == 1
                )
            }
        } catch (e: Throwable) {
            withContext(Dispatchers.IO) {
                File(root, next).delete()
                if (!back) File(root, thumbnail(next)).delete()
            }
            throw e
        }
        withContext(Dispatchers.IO) {
            File(root, oldFile).delete()
            if (!back) File(root, thumbnail(oldFile)).delete()
        }
        return next
    }

    suspend fun retakeStaged(request: Retake, side: StagedSide, rerunOcr: Boolean = true) {
        val next = UUID.randomUUID().toString() + ".jpg"
        val dest = File(root, next)
        withContext(Dispatchers.IO) {
            if (!request.back) {
                if (side.preview != null && !side.preview.isRecycled) {
                    makeThumbnail(side.preview, next)
                } else {
                    val bmp = requireNotNull(BitmapFactory.decodeFile(side.file.path))
                    try { makeThumbnail(bmp, next) } finally { bmp.recycle() }
                }
            }
            moveFile(side.file, dest)
        }
        try {
            write {
                val values = ContentValues().apply {
                    put("file", next)
                    put("aspect", side.aspect.toDouble())
                    if (rerunOcr) {
                        put("raw", "")
                        put("lines", "[]")
                        put("state", "pending")
                    }
                }
                check(update("side", values, "card=? AND back=? AND file=?", arrayOf(
                    request.cardId.toString(), if (request.back) "1" else "0", request.file)) == 1)
                check(update("card", ContentValues().apply {
                    put(if (request.back) "backSignature" else "signature", side.signature.bytes)
                }, "id=?", arrayOf(request.cardId.toString())) == 1)
            }
        } catch (e: Throwable) {
            withContext(Dispatchers.IO) {
                if (dest.exists()) moveFile(dest, side.file)
                if (!request.back) File(root, thumbnail(next)).delete()
            }
            throw e
        }
        if (rerunOcr) resumeOcr()
        withContext(Dispatchers.IO) {
            File(root, request.file).delete()
            File(root, thumbnail(request.file)).delete()
        }
    }

    suspend fun retake(request: Retake, image: Bitmap, signature: Signature) {
        val next = UUID.randomUUID().toString() + ".jpg"
        val aspect = image.width.toDouble() / image.height
        withContext(Dispatchers.IO) {
            jpeg(image, File(root, next))
            if (!request.back) makeThumbnail(image, next)
        }
        try {
            write {
                // A new filename prevents an old OCR job from writing into the replacement.
                // Update only the side that the user saw when they opened the scanner.
                val values = ContentValues().apply {
                    put("file", next)
                    put("aspect", aspect)
                    put("raw", "")
                    put("lines", "[]")
                    put("state", "pending")
                }
                check(update("side", values, "card=? AND back=? AND file=?", arrayOf(
                    request.cardId.toString(), if (request.back) "1" else "0", request.file)) == 1)
                check(update("card", ContentValues().apply {
                    put(if (request.back) "backSignature" else "signature", signature.bytes)
                }, "id=?", arrayOf(request.cardId.toString())) == 1)
            }
        } catch (e: Throwable) {
            withContext(Dispatchers.IO) {
                File(root, next).delete()
                if (!request.back) File(root, thumbnail(next)).delete()
            }
            throw e
        }
        resumeOcr()
        withContext(Dispatchers.IO) {
            File(root, request.file).delete()
            File(root, thumbnail(request.file)).delete()
        }
    }

    private fun readCardMethods(db: SQLiteDatabase, id: Long): List<ContactMethod> {
        val list = mutableListOf<ContactMethod>()
        db.rawQuery("SELECT kind,value,label FROM contact_method WHERE card=? ORDER BY position", arrayOf(id.toString())).use {
            while (it.moveToNext()) {
                val type = ContactType.entries.firstOrNull { kind -> kind.name == it.getString(0) } ?: ContactType.OTHER
                list += ContactMethod(type, it.getString(1), it.getString(2).orEmpty())
            }
        }
        if (list.isEmpty()) {
            db.rawQuery("SELECT contact FROM card WHERE id=?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) return legacyMethods(it.getString(0).orEmpty())
            }
        }
        return list
    }

    private fun writeCardMethods(db: SQLiteDatabase, id: Long, methods: List<ContactMethod>) {
        check(db.update("card", ContentValues().apply { put("contact", "") }, "id=?", arrayOf(id.toString())) == 1)
        db.delete("contact_method", "card=?", arrayOf(id.toString()))
        cleanMethods(methods).sortedBy { it.type.ordinal }.forEachIndexed { position, method ->
            db.insertOrThrow("contact_method", null, ContentValues().apply {
                put("card", id)
                put("position", position)
                put("kind", method.type.name)
                put("value", method.value)
                put("label", method.label)
            })
        }
    }

    suspend fun toggleMethod(id: Long, method: ContactMethod) = write {
        val current = readCardMethods(this, id)
        val exists = current.any { it.key == method.key }
        val next = if (exists) current.filterNot { it.key == method.key } else current + method
        writeCardMethods(this, id, next)
    }

    suspend fun addMethod(id: Long, method: ContactMethod) = write {
        val clean = method.copy(value = method.value.trim())
        if (clean.value.isEmpty()) return@write
        val current = readCardMethods(this, id)
        writeCardMethods(this, id, current + clean)
    }

    suspend fun replaceMethod(id: Long, old: ContactMethod, next: ContactMethod?) = write {
        val current = readCardMethods(this, id).toMutableList()
        val idx = current.indexOfFirst { it.key == old.key }
        if (idx >= 0) {
            if (next == null || next.value.trim().isEmpty()) current.removeAt(idx)
            else current[idx] = next.copy(value = next.value.trim())
            writeCardMethods(this, id, current)
        }
    }

    suspend fun edit(id: Long, title: String? = null, name: String? = null,
                     methods: List<ContactMethod>? = null, company: String? = null,
                     notes: String? = null, role: String? = null,
                     department: String? = null) = write {
        val values = ContentValues().apply {
            title?.let { put("title", it.trim()) }
            name?.let { put("name", it.trim()) }
            role?.let { put("role", it.trim()) }
            department?.let { put("department", it.trim()) }
            company?.let { put("company", it.trim()) }
            notes?.let { put("notes", it.trim()) }
            // Older cards retain their free-form contact until the user saves this editor.
            if (methods != null) put("contact", "")
        }
        if (values.size() > 0) {
            check(update("card", values, "id=?", arrayOf(id.toString())) == 1)
        }
        if (methods != null) {
            delete("contact_method","card=?",arrayOf(id.toString()))
            cleanMethods(methods).forEachIndexed { position,method ->
                insertOrThrow("contact_method",null,ContentValues().apply {
                    put("card",id)
                    put("position",position)
                    put("kind",method.type.name)
                    put("value",method.value)
                    put("label",method.label)
                })
            }
        }
    }

    suspend fun setTags(id: Long, labels: Collection<String>) = write {
        delete("card_tag", "card=?", arrayOf(id.toString()))
        for (tag in cleanTags(labels)) {
            execSQL("INSERT OR IGNORE INTO tag(key,label) VALUES(?,?)", arrayOf(tagKey(tag), tag))
            execSQL("INSERT INTO card_tag(card,tag) SELECT ?,id FROM tag WHERE key=?", arrayOf<Any>(id,tagKey(tag)))
        }
        execSQL("DELETE FROM tag WHERE id NOT IN (SELECT tag FROM card_tag)")
    }

    suspend fun correct(side: Side, text: String?) = write {
        check(update("side", ContentValues().apply { put("correction", text) },
            "file=?", arrayOf(side.file)) == 1)
    }

    suspend fun clearNewMark(id: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = helper.writableDatabase
            db.transaction {
                execSQL("UPDATE card SET isNew=0 WHERE id=? AND isNew!=0", arrayOf(id))
            }
            val current = _cards.value
            if (current.any { it.id == id && it.isNew }) {
                _cards.value = current.map { if (it.id == id && it.isNew) it.copy(isNew = false) else it }
            }
        }
    }

    suspend fun clearNewMarks() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val db = helper.writableDatabase
            db.transaction {
                execSQL("UPDATE card SET isNew=0 WHERE isNew!=0")
            }
            val current = _cards.value
            if (current.any { it.isNew }) {
                _cards.value = current.map { if (it.isNew) it.copy(isNew = false) else it }
            }
        }
    }

    suspend fun retry(side: Side) {
        write { execSQL("UPDATE side SET state='pending' WHERE file=?", arrayOf(side.file)) }
        resumeOcr()
    }

    private fun readCardFields(db: SQLiteDatabase, id: Long): List<CardField> {
        val list = mutableListOf<CardField>()
        db.rawQuery("SELECT fieldKey,value,label FROM card_field WHERE card=? ORDER BY position", arrayOf(id.toString())).use {
            while (it.moveToNext()) {
                list += CardField(it.getString(0).orEmpty(), it.getString(1).orEmpty(), it.getString(2).orEmpty())
            }
        }
        return list
    }

    private fun writeCardFields(db: SQLiteDatabase, id: Long, fields: List<CardField>) {
        db.delete("card_field", "card=?", arrayOf(id.toString()))
        cleanCardFields(fields).forEachIndexed { position, field ->
            db.insertOrThrow("card_field", null, ContentValues().apply {
                put("card", id)
                put("position", position)
                put("fieldKey", field.key)
                put("value", field.value)
                put("label", field.label)
            })
        }
    }

    private fun readCardBarcodes(db: SQLiteDatabase, id: Long): List<CardBarcode> {
        val list = mutableListOf<CardBarcode>()
        db.rawQuery("SELECT format,value,back FROM card_barcode WHERE card=? ORDER BY position", arrayOf(id.toString())).use {
            while (it.moveToNext()) {
                list += CardBarcode(it.getString(0).orEmpty(), it.getString(1).orEmpty(), it.getInt(2) != 0)
            }
        }
        return list
    }

    private fun writeCardBarcodes(db: SQLiteDatabase, id: Long, barcodes: List<CardBarcode>) {
        db.delete("card_barcode", "card=?", arrayOf(id.toString()))
        cleanCardBarcodes(barcodes).forEachIndexed { position, barcode ->
            db.insertOrThrow("card_barcode", null, ContentValues().apply {
                put("card", id)
                put("position", position)
                put("format", barcode.normalizedFormat)
                put("value", barcode.value)
                put("back", if (barcode.back) 1 else 0)
            })
        }
    }

    suspend fun setCardType(id: Long, type: CardType) = write {
        check(
            update(
                "card",
                ContentValues().apply {
                    put("cardType", type.key)
                    put("cardTypeLocked", 1)
                },
                "id=?",
                arrayOf(id.toString())
            ) == 1
        )
        // Auto-extract any newly applicable structured fields for the selected card type.
        var frontText = ""
        var backText = ""
        rawQuery("SELECT back,COALESCE(correction,raw) FROM side WHERE card=?", arrayOf(id.toString())).use {
            while (it.moveToNext()) {
                val text = it.getString(1).orEmpty()
                if (it.getInt(0) == 1) backText = text else frontText = text
            }
        }
        val barcodes = readCardBarcodes(this, id)
        val extracted = extractCardFields(type, frontText, backText, barcodes)
        if (extracted.isNotEmpty()) {
            val existing = readCardFields(this, id)
            val existingKeys = existing.mapTo(HashSet()) { it.key.lowercase() }
            val fresh = extracted.filter { it.key.lowercase() !in existingKeys }
            if (fresh.isNotEmpty()) writeCardFields(this, id, existing + fresh)
        }
    }

    suspend fun upsertCardField(id: Long, oldField: CardField?, nextField: CardField?) = write {
        val current = readCardFields(this, id).toMutableList()
        if (oldField != null) {
            val idx = current.indexOfFirst { it.dedupKey == oldField.dedupKey }
            if (idx >= 0) {
                if (nextField == null || nextField.value.trim().isEmpty()) current.removeAt(idx)
                else current[idx] = nextField.copy(
                    key = nextField.key.trim().lowercase(),
                    value = nextField.value.trim(),
                    label = nextField.label.trim()
                )
            } else if (nextField != null && nextField.value.trim().isNotEmpty()) {
                current += nextField
            }
        } else if (nextField != null && nextField.value.trim().isNotEmpty()) {
            val clean = nextField.copy(
                key = nextField.key.trim().lowercase(),
                value = nextField.value.trim(),
                label = nextField.label.trim()
            )
            // Deduplicate by (key + value) only so cards can hold multiple names, roles, departments, organizations, etc.
            val idx = current.indexOfFirst { it.dedupKey == clean.dedupKey }
            if (idx >= 0) current[idx] = clean else current += clean
        }
        writeCardFields(this, id, current)
    }

    /**
     * Flexibly adds a value for an identity field ("name", "role", "department", "company") or any custom key:
     * uses the primary column when it is empty and no custom label was requested; otherwise appends a multi-value entry
     * to `card_field` so a card can freely store Chinese + English names, multiple titles, or multiple organizations.
     */
    suspend fun addFlexibleValue(id: Long, key: String, value: String, label: String = "") = write {
        val cleanKey = key.trim().lowercase()
        val cleanVal = value.trim()
        val cleanLabel = label.trim()
        if (cleanKey.isEmpty() || cleanVal.isEmpty()) return@write
        val isDefaultLabel = cleanLabel.isEmpty() || cleanLabel.equals(cardFieldLabel(cleanKey), ignoreCase = true)
        if (cleanKey in identityFieldKeys) {
            val primary = rawQuery("SELECT $cleanKey FROM card WHERE id=?", arrayOf(id.toString())).use {
                if (it.moveToFirst()) it.getString(0).orEmpty().trim() else ""
            }
            if (primary.isEmpty() && isDefaultLabel) {
                check(update("card", ContentValues().apply { put(cleanKey, cleanVal) }, "id=?", arrayOf(id.toString())) == 1)
                return@write
            }
            if (normalize(primary) == normalize(cleanVal) && isDefaultLabel) return@write
        }
        val current = readCardFields(this, id).toMutableList()
        val field = CardField(cleanKey, cleanVal, if (isDefaultLabel) "" else cleanLabel)
        val idx = current.indexOfFirst { it.dedupKey == field.dedupKey }
        if (idx >= 0) current[idx] = field else current += field
        writeCardFields(this, id, current)
    }

    /**
     * Clears a primary identity column ("name", "role", "department", "company") and automatically promotes
     * the first default-labeled secondary entry of the same key (if any) into the primary slot.
     */
    suspend fun removePrimaryIdentity(id: Long, key: String) = write {
        val cleanKey = key.trim().lowercase()
        if (cleanKey !in identityFieldKeys) return@write
        val current = readCardFields(this, id).toMutableList()
        val promoteIdx = current.indexOfFirst {
            it.key.equals(cleanKey, ignoreCase = true) &&
                (it.label.isBlank() || it.label.equals(cardFieldLabel(cleanKey), ignoreCase = true))
        }
        val nextPrimary = if (promoteIdx >= 0) {
            val promoted = current.removeAt(promoteIdx)
            writeCardFields(this, id, current)
            promoted.value
        } else ""
        check(update("card", ContentValues().apply { put(cleanKey, nextPrimary) }, "id=?", arrayOf(id.toString())) == 1)
    }

    /**
     * Updates a primary identity column, or converts it to a custom-labeled `card_field` entry
     * when the user assigns a custom label (e.g. renaming "Name" to "中文名" or "English name").
     */
    suspend fun updatePrimaryIdentity(id: Long, key: String, label: String, value: String) = write {
        val cleanKey = key.trim().lowercase()
        val cleanVal = value.trim()
        val cleanLabel = label.trim()
        if (cleanKey !in identityFieldKeys) return@write
        if (cleanVal.isEmpty()) {
            val current = readCardFields(this, id).toMutableList()
            val promoteIdx = current.indexOfFirst {
                it.key.equals(cleanKey, ignoreCase = true) &&
                    (it.label.isBlank() || it.label.equals(cardFieldLabel(cleanKey), ignoreCase = true))
            }
            val nextPrimary = if (promoteIdx >= 0) {
                val promoted = current.removeAt(promoteIdx)
                writeCardFields(this, id, current)
                promoted.value
            } else ""
            check(update("card", ContentValues().apply { put(cleanKey, nextPrimary) }, "id=?", arrayOf(id.toString())) == 1)
            return@write
        }
        val isDefaultLabel = cleanLabel.isEmpty() || cleanLabel.equals(cardFieldLabel(cleanKey), ignoreCase = true)
        if (isDefaultLabel) {
            check(update("card", ContentValues().apply { put(cleanKey, cleanVal) }, "id=?", arrayOf(id.toString())) == 1)
        } else {
            val current = readCardFields(this, id).toMutableList()
            // Move into card_field at the top of that key's group with the user's custom label,
            // and promote any remaining default-labeled sibling (if present) or leave primary blank.
            val promoteIdx = current.indexOfFirst {
                it.key.equals(cleanKey, ignoreCase = true) &&
                    (it.label.isBlank() || it.label.equals(cardFieldLabel(cleanKey), ignoreCase = true))
            }
            val nextPrimary = if (promoteIdx >= 0) current.removeAt(promoteIdx).value else ""
            val customField = CardField(cleanKey, cleanVal, cleanLabel)
            current.removeAll { it.dedupKey == customField.dedupKey }
            current.add(0, customField)
            check(update("card", ContentValues().apply { put(cleanKey, nextPrimary) }, "id=?", arrayOf(id.toString())) == 1)
            writeCardFields(this, id, current)
        }
    }

    private fun buildCardDocument(db: SQLiteDatabase, cardId: Long): CardDocument? {
        var frontText = ""
        var backText = ""
        var frontAspect = 1.5f
        var frontFile: String? = null
        var backFile: String? = null
        var frontBoxes = emptyList<TextBox>()
        var backBoxes = emptyList<TextBox>()
        runCatching {
            db.rawQuery("SELECT back,file,COALESCE(correction,raw),lines,aspect FROM side WHERE card=?", arrayOf(cardId.toString())).use {
                while (it.moveToNext()) {
                    val f = it.getString(1).orEmpty()
                    val text = it.getString(2).orEmpty()
                    val boxes = parseTextBoxesJson(it.getString(3))
                    if (it.getInt(0) == 1) {
                        backFile = f
                        backText = text
                        backBoxes = boxes
                    } else {
                        frontFile = f
                        frontText = text
                        frontBoxes = boxes
                        frontAspect = it.getFloat(4).takeIf { r -> r > 0.1f } ?: 1.5f
                    }
                }
            }
        }.onFailure {
            db.rawQuery("SELECT back,file,COALESCE(correction,raw) FROM side WHERE card=?", arrayOf(cardId.toString())).use {
                while (it.moveToNext()) {
                    val f = it.getString(1).orEmpty()
                    val text = it.getString(2).orEmpty()
                    if (it.getInt(0) == 1) {
                        backFile = f
                        backText = text
                    } else {
                        frontFile = f
                        frontText = text
                    }
                }
            }
        }
        val barcodes = readCardBarcodes(db, cardId)
        if (frontText.isBlank() && backText.isBlank() && barcodes.isEmpty()) return null
        return CardDocument(
            frontText = frontText,
            backText = backText,
            frontBoxes = frontBoxes,
            backBoxes = backBoxes,
            barcodes = barcodes,
            frontAspect = frontAspect,
            frontImagePath = frontFile?.let { File(root, it).absolutePath },
            backImagePath = backFile?.let { File(root, it).absolutePath }
        )
    }

    private fun applyExtractedData(
        db: SQLiteDatabase,
        cardId: Long,
        extracted: ExtractedCardData,
        replaceAutoFields: Boolean = false
    ) {
        var currentName = ""
        var currentRole = ""
        var currentDepartment = ""
        var currentCompany = ""
        var currentTypeKey = CardType.POSTCARD.key
        var typeLocked = false
        db.rawQuery("SELECT name,role,department,company,cardType,cardTypeLocked FROM card WHERE id=?", arrayOf(cardId.toString())).use {
            if (!it.moveToFirst()) return
            currentName = it.getString(0).orEmpty()
            currentRole = it.getString(1).orEmpty()
            currentDepartment = it.getString(2).orEmpty()
            currentCompany = it.getString(3).orEmpty()
            currentTypeKey = it.getString(4).orEmpty()
            typeLocked = it.getInt(5) != 0
        }

        val resolvedType = if (!typeLocked) {
            extracted.cardType ?: CardType.fromKey(currentTypeKey)
        } else {
            CardType.fromKey(currentTypeKey)
        }
        val detectedName = extracted.names.firstOrNull().orEmpty()
        val detectedRole = extracted.roles.firstOrNull().orEmpty()
        val detectedDepartment = extracted.departments.firstOrNull().orEmpty()
        val detectedCompany = extracted.companies.firstOrNull().orEmpty()

        val finalName = if (replaceAutoFields) detectedName else currentName.ifBlank { detectedName }
        val finalRole = if (replaceAutoFields) detectedRole else currentRole.ifBlank { detectedRole }
        val finalDepartment = if (replaceAutoFields) detectedDepartment else currentDepartment.ifBlank { detectedDepartment }
        val finalCompany = if (replaceAutoFields) detectedCompany else currentCompany.ifBlank { detectedCompany }

        val cardUpdates = ContentValues()
        if (!typeLocked && resolvedType.key != currentTypeKey) cardUpdates.put("cardType", resolvedType.key)
        if (finalName != currentName) cardUpdates.put("name", finalName)
        if (finalRole != currentRole) cardUpdates.put("role", finalRole)
        if (finalDepartment != currentDepartment) cardUpdates.put("department", finalDepartment)
        if (finalCompany != currentCompany) cardUpdates.put("company", finalCompany)
        if (cardUpdates.size() > 0) {
            db.update("card", cardUpdates, "id=?", arrayOf(cardId.toString()))
        }

        val existingFields = if (replaceAutoFields) {
            // Preserve custom user-labeled entries while refreshing auto-extracted default-labeled entries.
            readCardFields(db, cardId).filter { it.label.isNotBlank() }
        } else {
            readCardFields(db, cardId)
        }
        val freshFields = mutableListOf<CardField>()
        fun addExtraIdentity(key: String, primary: String, candidates: List<String>) {
            if (candidates.size <= 1 && primary.isBlank()) return
            val present = buildList {
                if (primary.isNotBlank()) add(primary)
                existingFields.filter { it.key.equals(key, ignoreCase = true) }.forEach { add(it.value) }
            }
            for (extra in collectExtraFieldValues(present, candidates, limit = 2)) {
                freshFields += CardField(key = key, value = extra)
            }
        }
        addExtraIdentity("name", finalName, extracted.names)
        addExtraIdentity("role", finalRole, extracted.roles)
        addExtraIdentity("department", finalDepartment, extracted.departments)
        addExtraIdentity("company", finalCompany, extracted.companies)

        if (extracted.fields.isNotEmpty()) {
            val existingKeys = (existingFields + freshFields).mapTo(HashSet()) { it.key.lowercase() }
            freshFields += extracted.fields.filter { it.key.lowercase() !in existingKeys }
        }
        val mergedFields = cleanCardFields(existingFields + freshFields)
        if (replaceAutoFields || mergedFields.size != existingFields.size) {
            writeCardFields(db, cardId, mergedFields)
        }

        if (replaceAutoFields) {
            writeCardMethods(db, cardId, extracted.methods)
        } else if (extracted.methods.isNotEmpty()) {
            val existing = readCardMethods(db, cardId)
            val faxDigitKeys = (existing + extracted.methods)
                .filter { it.isFax }
                .map { it.value.filter(Char::isDigit).takeLast(8) }
                .filter { it.length >= 7 }
                .toSet()
            val cleanedExisting = existing.filterNot { m ->
                m.type == ContactType.PHONE && m.value.filter(Char::isDigit).takeLast(8) in faxDigitKeys
            }
            val existingKeys = cleanedExisting.mapTo(HashSet()) { it.key }
            val fresh = extracted.methods.filter { it.key !in existingKeys }
            if (fresh.isNotEmpty() || cleanedExisting.size != existing.size) {
                writeCardMethods(db, cardId, cleanedExisting + fresh)
            }
        }
    }

    /**
     * Re-runs the active [CardExtractionPipeline] across all existing cards using their stored OCR
     * text, bounding boxes, and barcodes (without re-scanning), removes legacy false-positive DataBar
     * entries, and re-queues any failed OCR sides. Preserves user titles, notes, tags, and manual text edits.
     */
    suspend fun refreshLibraryExtraction(): Pair<Int, Int> {
        val docsToRun = withContext(Dispatchers.IO) {
            mutex.withLock {
                val db = helper.writableDatabase
                var retried = 0
                val docs = mutableListOf<Pair<Long, CardDocument>>()
                db.transaction {
                    // Clean up legacy GS1 DataBar false positives from earlier scans.
                    execSQL("DELETE FROM card_barcode WHERE format IN ('DATA_BAR','DATA_BAR_EXPANDED')")
                    retried = update(
                        "side",
                        ContentValues().apply { put("state", "pending") },
                        "state='failed'",
                        null
                    )
                    rawQuery("SELECT id FROM card ORDER BY id ASC", null).use { cursor ->
                        while (cursor.moveToNext()) {
                            val id = cursor.getLong(0)
                            buildCardDocument(this, id)?.let { doc -> docs += id to doc }
                        }
                    }
                }
                docs to retried
            }
        }
        val (docs, retriedFailed) = docsToRun
        val results = withContext(Dispatchers.Default) {
            docs.map { (id, doc) -> id to CardExtractionPipeline.extract(doc) }
        }
        write {
            for ((id, extracted) in results) {
                applyExtractedData(this, id, extracted, replaceAutoFields = true)
            }
        }
        if (retriedFailed > 0) resumeOcr()
        return results.size to retriedFailed
    }

    // Pending jobs survive process death. A removed side cannot receive a late OCR result.
    // Runs on a dedicated background-priority worker with gentle pacing so batch OCR never stalls UI scrolling.
    private fun resumeOcr() {
        scope.launch(ocrDispatcher) {
            ocrLock.withLock {
                var processed = 0
                while (true) {
                    val nextPair = cards.value.asReversed().asSequence()
                        .flatMap { card ->
                            sequenceOf(card.front to false, card.back?.let { it to true })
                        }
                        .filterNotNull()
                        .firstOrNull { (side, _) -> side.state == "pending" } ?: break
                    if (processed > 0) delay(60)
                    processed++
                    val (next, isBack) = nextPair
                    val result = runCatching {
                        val bitmap = requireNotNull(BitmapFactory.decodeFile(file(next).path))
                        try { reader.read(bitmap, isBack = isBack) } finally { bitmap.recycle() }
                    }.onFailure { err ->
                        android.util.Log.e("PostSnapOcr", "OCR failed for ${next.file}", err)
                    }.getOrNull()
                    try {
                        // 1. Save OCR transcript + barcodes first and snapshot the full CardDocument.
                        val docPair: Pair<Long, CardDocument>? = write {
                            val values = ContentValues().apply {
                                put("state", if (result == null) "failed" else "ready")
                                if (result != null) {
                                    put("raw", result.text)
                                    put("lines", result.json)
                                }
                            }
                            val updated = update("side", values, "file=? AND state='pending'", arrayOf(next.file))
                            if (updated == 1 && result != null) {
                                val cardId = rawQuery("SELECT card FROM side WHERE file=?", arrayOf(next.file)).use {
                                    if (it.moveToFirst()) it.getLong(0) else null
                                } ?: return@write null
                                if (result.barcodes.isNotEmpty()) {
                                    val existingBarcodes = readCardBarcodes(this, cardId)
                                    val merged = cleanCardBarcodes(existingBarcodes + result.barcodes)
                                    if (merged.size != existingBarcodes.size) writeCardBarcodes(this, cardId, merged)
                                }
                                buildCardDocument(this, cardId)?.let { cardId to it }
                            } else null
                        }
                        // 2. Run pluggable CardExtractionPipeline OUTSIDE the SQLite lock so future on-device
                        //    LLMs / ONNX NER models never block interactive DB writes.
                        if (docPair != null) {
                            val (cardId, doc) = docPair
                            val extracted = CardExtractionPipeline.extract(doc)
                            write {
                                applyExtractedData(this, cardId, extracted, replaceAutoFields = false)
                            }
                        }
                    } catch (err: Exception) {
                        android.util.Log.e("PostSnapOcr", "Failed to save OCR result for ${next.file}", err)
                        error.value = "Couldn't save recognized text"
                        break
                    }
                }
            }
        }
    }
}
