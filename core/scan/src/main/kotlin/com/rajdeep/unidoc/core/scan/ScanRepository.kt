package com.rajdeep.unidoc.core.scan

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.rajdeep.unidoc.core.common.di.ApplicationScope
import com.rajdeep.unidoc.core.common.di.Dispatcher
import com.rajdeep.unidoc.core.common.di.UnidocDispatchers
import com.rajdeep.unidoc.core.datastore.SettingsRepository
import com.rajdeep.unidoc.core.imaging.Quad
import com.rajdeep.unidoc.core.model.ScanFilter
import com.rajdeep.unidoc.core.model.ScanMode
import com.rajdeep.unidoc.core.scan.annotation.PageAnnotation
import com.rajdeep.unidoc.core.scan.annotation.WatermarkAnnotation
import com.rajdeep.unidoc.core.scan.ocr.OcrEngine
import com.rajdeep.unidoc.core.scan.ocr.OcrResult
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/** Facade for capture, import, page editing and OCR over durable scan sessions. */
@Singleton
class ScanRepository @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val store: ScanSessionStore,
    private val processor: PageProcessor,
    private val ocr: OcrEngine,
    private val settings: SettingsRepository,
    @param:Dispatcher(UnidocDispatchers.Default) private val cpu: CoroutineDispatcher,
    @param:Dispatcher(UnidocDispatchers.IO) private val io: CoroutineDispatcher,
    @param:ApplicationScope private val appScope: CoroutineScope
) {
    private val locks = ConcurrentHashMap<String, Mutex>()
    private val json = Json { ignoreUnknownKeys = true }

    /** Heavy image work is limited to two pages at a time to bound memory. */
    private val imageWork = cpu.limitedParallelism(2)

    private fun lock(id: String) = locks.getOrPut(id) { Mutex() }

    fun observe(sessionId: String): StateFlow<ScanSession?> = store.observe(sessionId)

    fun file(sessionId: String, name: String): File = store.file(sessionId, name)

    fun createSession(mode: ScanMode): ScanSession {
        val stamp = SimpleDateFormat("d MMM yyyy, HH.mm", Locale.getDefault()).format(Date())
        val title = when (mode) {
            ScanMode.ID_CARD -> "ID card $stamp"
            ScanMode.RECEIPT -> "Receipt $stamp"
            ScanMode.WHITEBOARD -> "Whiteboard $stamp"
            ScanMode.BOOK -> "Book $stamp"
            else -> "Scan $stamp"
        }
        return store.create(ScanSession(store.newId(), System.currentTimeMillis(), mode, title))
    }

    private fun defaultFilter(mode: ScanMode): ScanFilter = when (mode) {
        ScanMode.RECEIPT -> ScanFilter.BLACK_WHITE
        ScanMode.WHITEBOARD -> ScanFilter.WHITEBOARD
        ScanMode.ID_CARD -> ScanFilter.ENHANCED
        else -> ScanFilter.AUTO
    }

    /**
     * Adds a captured photo (moved into the session). For ID cards, a capture while the last page
     * has no back side becomes that back side. Book captures yield two pages (left, right).
     * [mode] is the camera mode the photo was taken in (default: the session's); it picks the
     * page's starting filter and whether it is a book spread.
     *
     * Returns as soon as the page is stored: rendering runs in the background (the editor shows
     * the page as "processing"), so the camera is ready for the next page — or the editor opens —
     * at once instead of after a second or two of processing.
     */
    suspend fun addCapture(sessionId: String, photo: File, mode: ScanMode? = null): List<String> = withContext(io) {
        lock(sessionId).withLock {
            val session = store.get(sessionId) ?: error("Session missing")
            val name = "o_${store.newId()}.jpg"
            check(photo.renameTo(store.file(sessionId, name)) || photo.copyTo(store.file(sessionId, name)).exists())
            photo.delete()
            val last = session.pages.lastOrNull()
            val shotMode = if (session.mode == ScanMode.ID_CARD) ScanMode.ID_CARD else mode ?: session.mode
            val changed: List<SessionPage> = when {
                session.mode == ScanMode.ID_CARD && last != null && last.backOriginal == null ->
                    listOf(last.copy(backOriginal = name, editStamp = last.editStamp + 1))
                shotMode == ScanMode.BOOK -> listOf(
                    SessionPage(store.newId(), name, filter = defaultFilter(shotMode), region = PageRegion.LEFT),
                    SessionPage(store.newId(), name, filter = defaultFilter(shotMode), region = PageRegion.RIGHT)
                )
                else -> listOf(SessionPage(store.newId(), name, filter = defaultFilter(shotMode)))
            }
            store.update(sessionId) { s ->
                val ids = changed.map { it.id }.toSet()
                val replaced = s.pages.map { p -> changed.firstOrNull { it.id == p.id } ?: p }
                s.copy(pages = replaced + changed.filter { c -> s.pages.none { it.id == c.id } }.filter { it.id in ids })
            }
            changed.map { it.id }
        }.also { ids -> renderInBackground(sessionId, ids) }
    }

    /**
     * Renders pages on the app scope: survives the screen that asked, never blocks it. One job per
     * page, so two pages progress at once ([imageWork] bounds it) on a multi-page import.
     */
    private fun renderInBackground(sessionId: String, pageIds: List<String>) {
        pageIds.forEach { id -> appScope.launch { runCatching { render(sessionId, id) } } }
    }

    /** Imports gallery images; each is auto-cropped (in the background). Returns the new session id. */
    suspend fun importImages(uris: List<Uri>): String = withContext(io) {
        val session = createSession(ScanMode.DOCUMENT)
        val pages = uris.map { uri ->
            val name = "o_${store.newId()}.jpg"
            context.contentResolver.openInputStream(uri)?.use { MatIO.copyStream(it, store.file(session.id, name)) }
                ?: error("Can't open ${uri.lastPathSegment}")
            SessionPage(store.newId(), name, filter = ScanFilter.AUTO)
        }
        store.update(session.id) { it.copy(title = displayName(uris.first()) ?: it.title, pages = pages) }
        renderInBackground(session.id, pages.map { it.id })
        session.id
    }

    /** Imports a PDF: every page rendered at ~200 dpi, kept uncropped with the Original filter. */
    suspend fun importPdf(uri: Uri): String = withContext(io) {
        val session = createSession(ScanMode.DOCUMENT)
        val pfd: ParcelFileDescriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: error("Can't open PDF")
        val pages = pfd.use { fd ->
            PdfRenderer(fd).use { renderer ->
                (0 until renderer.pageCount).map { index ->
                    renderer.openPage(index).use { page ->
                        val scale = 200f / 72f
                        val w = (page.width * scale).roundToInt().coerceAtMost(MatIO.MAX_ORIGINAL_SIDE)
                        val h = (page.height * w / page.width.toFloat()).roundToInt()
                        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        val name = "o_${store.newId()}.jpg"
                        store.file(session.id, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                        bmp.recycle()
                        SessionPage(store.newId(), name, corners = emptyList(), filter = ScanFilter.ORIGINAL, warp = false)
                    }
                }
            }
        }
        require(pages.isNotEmpty()) { "The PDF has no pages" }
        store.update(session.id) { it.copy(title = displayName(uri)?.removeSuffix(".pdf") ?: it.title, pages = pages) }
        renderInBackground(session.id, pages.map { it.id })
        session.id
    }

    suspend fun setFilter(sessionId: String, pageId: String, filter: ScanFilter) = edit(sessionId, pageId) { it.copy(filter = filter) }

    suspend fun applyFilterToAll(sessionId: String, filter: ScanFilter) {
        val ids = store.get(sessionId)?.pages?.filter { it.filter != filter }?.map { it.id }.orEmpty()
        ids.forEach { edit(sessionId, it) { p -> p.copy(filter = filter) } }
    }

    /**
     * Turns the page as seen on screen ([delta] > 0 = clockwise). The mirror is applied after the
     * turn, so on a mirrored page the stored turn goes the other way.
     */
    suspend fun rotate(sessionId: String, pageId: String, delta: Int) = edit(sessionId, pageId) {
        val d = if (it.flipHorizontal) -delta else delta
        it.copy(rotation = ((it.rotation + d) % 360 + 360) % 360)
    }

    /**
     * [quad] normalized; null re-runs detection; [Quad.full] = no crop. [back] = the back side of
     * an ID card. Returns once the new crop is on screen (a quick preview); the full-resolution
     * render finishes in the background (the page shows as processing until then).
     */
    suspend fun setCorners(sessionId: String, pageId: String, quad: Quad?, back: Boolean = false) {
        val shown = CompletableDeferred<Unit>()
        appScope.launch {
            withContext(NonCancellable) {
                lock(sessionId).withLock {
                    store.update(sessionId) { s ->
                        s.copy(
                            pages = s.pages.map { page ->
                                if (page.id != pageId) {
                                    page
                                } else if (back) {
                                    page.copy(backCorners = quad?.toList(), editStamp = page.editStamp + 1)
                                } else {
                                    page.copy(corners = quad?.toList(), bends = null, warp = true, editStamp = page.editStamp + 1)
                                }
                            }
                        )
                    }
                }
                render(sessionId, pageId, shown)
                if (back) return@withContext
                // Book spreads: both halves come from one photo, so they share the page outline.
                val session = store.get(sessionId) ?: return@withContext
                val page = session.pages.firstOrNull { it.id == pageId } ?: return@withContext
                if (page.region != PageRegion.FULL) {
                    session.pages.filter { it.id != pageId && it.original == page.original }.forEach { twin ->
                        edit(sessionId, twin.id) { it.copy(corners = quad?.toList(), bends = null, warp = true) }
                    }
                }
            }
        }
        kotlinx.coroutines.withTimeoutOrNull(6_000) { shown.await() }
    }

    /** Real previews of each filter for one page (small JPEGs), or empty if the page is gone. */
    suspend fun filterPreviews(sessionId: String, pageId: String): Map<ScanFilter, File> = withContext(imageWork) {
        val session = store.get(sessionId) ?: return@withContext emptyMap()
        val page = session.pages.firstOrNull { it.id == pageId } ?: return@withContext emptyMap()
        runCatching { processor.filterPreviews(session, page) }.getOrDefault(emptyMap())
    }

    suspend fun detectCorners(sessionId: String, pageId: String, back: Boolean = false): Quad? = withContext(imageWork) {
        val page = store.get(sessionId)?.pages?.firstOrNull { it.id == pageId } ?: return@withContext null
        val file = if (back) page.backOriginal ?: return@withContext null else page.original
        processor.detectCorners(sessionId, file)
    }

    suspend fun setAdjustments(sessionId: String, pageId: String, brightness: Float, contrast: Float, saturation: Float, sharpness: Float) =
        edit(sessionId, pageId) { it.copy(brightness = brightness, contrast = contrast, saturation = saturation, sharpness = sharpness) }

    suspend fun setTilt(sessionId: String, pageId: String, degrees: Float) = edit(sessionId, pageId) {
        it.copy(tilt = degrees.coerceIn(-45f, 45f))
    }

    /**
     * Levels the page by its text lines. Returns the change applied in degrees (0 when it was
     * already level), or null when the page has no text lines to go by.
     */
    suspend fun autoStraighten(sessionId: String, pageId: String): Float? {
        val page = store.get(sessionId)?.pages?.firstOrNull { it.id == pageId } ?: return null
        val processed = page.processed ?: return null
        val correction = withContext(imageWork) {
            OpenCv.ensureLoaded()
            val img = MatIO.readBgr(store.file(sessionId, processed), maxSide = 1400)
            try {
                com.rajdeep.unidoc.core.imaging.SkewEstimator.estimate(img)
            } finally {
                img.release()
            }
        } ?: return null
        if (kotlin.math.abs(correction) < 0.15) return 0f
        setTilt(sessionId, pageId, (page.tilt - correction).toFloat())
        return -correction.toFloat()
    }

    /** Mirrors left↔right; a straighten angle is mirrored with the content so it still levels it. */
    suspend fun toggleFlip(sessionId: String, pageId: String) = edit(sessionId, pageId) {
        it.copy(flipHorizontal = !it.flipHorizontal, tilt = -it.tilt)
    }

    /** Markup is an overlay: saved without re-rendering the page. */
    suspend fun setAnnotations(sessionId: String, pageId: String, annotations: List<PageAnnotation>) =
        edit(sessionId, pageId, render = false) { it.copy(annotations = annotations) }

    /** Adds (or with null text removes) the same watermark on every page. */
    suspend fun setWatermark(sessionId: String, watermark: WatermarkAnnotation?) = lock(sessionId).withLock {
        store.update(sessionId) { s ->
            s.copy(
                pages = s.pages.map { p ->
                    p.copy(
                        annotations =
                        p.annotations.filterNot { it is WatermarkAnnotation } + listOfNotNull(watermark)
                    )
                }
            )
        }
    }

    suspend fun reorder(sessionId: String, orderedIds: List<String>) = lock(sessionId).withLock {
        store.update(sessionId) { s ->
            val byId = s.pages.associateBy { it.id }
            s.copy(pages = orderedIds.mapNotNull { byId[it] } + s.pages.filter { it.id !in orderedIds })
        }
    }

    /** Duplicates a page right after itself; files are shared until either copy is re-rendered. */
    suspend fun duplicate(sessionId: String, pageId: String): String? = lock(sessionId).withLock {
        var newId: String? = null
        store.update(sessionId) { s ->
            val i = s.pages.indexOfFirst { it.id == pageId }
            if (i < 0) return@update s
            val copy = s.pages[i].copy(id = store.newId(), ocr = null)
            newId = copy.id
            s.copy(pages = s.pages.toMutableList().apply { add(i + 1, copy) })
        }
        newId
    }

    /** Retake: swaps a page's photo, keeping its filter and adjustments; corners re-detected. */
    suspend fun replaceOriginal(sessionId: String, pageId: String, photo: File) {
        val name = "o_${store.newId()}.jpg"
        withContext(io) {
            if (!photo.renameTo(store.file(sessionId, name))) photo.copyTo(store.file(sessionId, name), overwrite = true)
            photo.delete()
        }
        edit(sessionId, pageId) {
            it.copy(
                original = name,
                corners = null,
                bends = null,
                backOriginal = null,
                backCorners = null,
                ocr = null,
                annotations = emptyList()
            )
        }
    }

    /** Appends gallery images to an existing session. */
    suspend fun addImages(sessionId: String, uris: List<Uri>): List<String> = withContext(io) {
        val pages = uris.map { uri ->
            val name = "o_${store.newId()}.jpg"
            context.contentResolver.openInputStream(uri)?.use { MatIO.copyStream(it, store.file(sessionId, name)) }
                ?: error("Can't open ${uri.lastPathSegment}")
            SessionPage(store.newId(), name, filter = ScanFilter.AUTO)
        }
        lock(sessionId).withLock { store.update(sessionId) { it.copy(pages = it.pages + pages) } }
        renderInBackground(sessionId, pages.map { it.id })
        pages.map { it.id }
    }

    /**
     * Restores page edit state (undo/redo). Pages whose pixels inputs match the current render keep
     * their images; others are re-rendered.
     */
    suspend fun restorePages(sessionId: String, pages: List<SessionPage>) {
        val toRender = ArrayList<String>()
        lock(sessionId).withLock {
            store.update(sessionId) { s ->
                val current = s.pages.associateBy { it.id }
                s.copy(
                    pages = pages.map { target ->
                        val now = current[target.id]
                        when {
                            now == null -> target.also { toRender += it.id }
                            now.renderInputs == target.renderInputs -> now.copy(annotations = target.annotations)
                            else -> target.copy(
                                processed = now.processed,
                                thumbnail = now.thumbnail,
                                version = now.version,
                                editStamp = now.editStamp + 1,
                                renderedStamp = now.renderedStamp
                            ).also { toRender += it.id }
                        }
                    }
                )
            }
        }
        toRender.forEach { render(sessionId, it) }
    }

    /** New session containing all pages of [sessionIds] in order (files copied, no re-render). */
    suspend fun merge(sessionIds: List<String>, title: String): String = withContext(io) {
        val target = createSession(ScanMode.DOCUMENT)
        val pages = sessionIds.flatMap { id ->
            val src = store.get(id) ?: return@flatMap emptyList()
            src.pages.map { p ->
                listOfNotNull(p.original, p.backOriginal, p.processed, p.thumbnail).forEach { name ->
                    val from = store.file(id, name)
                    val to = store.file(target.id, name)
                    if (from.exists() && !to.exists()) from.copyTo(to)
                }
                p.copy(id = store.newId(), ocr = null)
            }
        }
        store.update(target.id) { it.copy(title = title, pages = pages) }
        target.id
    }

    suspend fun deletePage(sessionId: String, pageId: String) = lock(sessionId).withLock {
        store.update(sessionId) { s -> s.copy(pages = s.pages.filterNot { it.id == pageId }) }
        store.prune(sessionId)
    }

    suspend fun rename(sessionId: String, title: String) = lock(sessionId).withLock {
        store.update(sessionId) { it.copy(title = title.trim().ifEmpty { it.title }) }
    }

    fun discard(sessionId: String) {
        store.delete(sessionId)
        processor.evict(sessionId)
    }

    /** OCR for a page, cached per processed version. */
    suspend fun recognizeText(sessionId: String, pageId: String): OcrResult = withContext(io) {
        val page = store.get(sessionId)?.pages?.firstOrNull { it.id == pageId } ?: error("Page missing")
        val cacheName = "ocr_${page.processed?.substringBeforeLast('.') ?: "${page.id}_v${page.version}"}.json"
        val cache = store.file(sessionId, cacheName)
        if (page.ocr == cacheName && cache.exists()) {
            return@withContext json.decodeFromString(OcrResult.serializer(), cache.readText())
        }
        val processed = page.processed ?: error("Page not ready")
        val languages = settings.settings.first().ocrLanguages
        val result = ocr.recognize(store.file(sessionId, processed), languages)
        cache.writeText(json.encodeToString(OcrResult.serializer(), result))
        lock(sessionId).withLock {
            store.update(sessionId) { s -> s.copy(pages = s.pages.map { if (it.id == pageId) it.copy(ocr = cacheName) else it }) }
        }
        result
    }

    /**
     * Re-renders pages whose edit state is newer than their image (e.g. the app was killed mid-render).
     * Cheap no-op when everything is current.
     */
    suspend fun ensureRendered(sessionId: String) {
        val stale = store.get(sessionId)?.pages?.filter { it.isRendering }?.map { it.id }.orEmpty()
        stale.forEach { render(sessionId, it) }
    }

    /**
     * An edit always completes — state change and re-render — even if the screen that asked for it
     * closes meanwhile (e.g. crop "Apply" pops the screen at once). Otherwise the new corners are
     * stored but the old image stays on screen.
     */
    private suspend fun edit(sessionId: String, pageId: String, render: Boolean = true, change: (SessionPage) -> SessionPage) =
        withContext(NonCancellable) { editNow(sessionId, pageId, render, change) }

    private suspend fun editNow(sessionId: String, pageId: String, render: Boolean, change: (SessionPage) -> SessionPage) {
        lock(sessionId).withLock {
            store.update(sessionId) { s ->
                s.copy(
                    pages = s.pages.map { page ->
                        when {
                            page.id != pageId -> page
                            render -> change(page).copy(editStamp = page.editStamp + 1)
                            else -> change(page)
                        }
                    }
                )
            }
        }
        if (render) render(sessionId, pageId)
    }

    private suspend fun render(sessionId: String, pageId: String, firstImage: CompletableDeferred<Unit>? = null) =
        withContext(NonCancellable) {
            try {
                renderLock("$sessionId/$pageId").withLock { renderNow(sessionId, pageId, firstImage) }
            } finally {
                firstImage?.complete(Unit)
            }
        }

    private val renderLocks = ConcurrentHashMap<String, Mutex>()

    private fun renderLock(key: String) = renderLocks.getOrPut(key) { Mutex() }

    private suspend fun renderNow(sessionId: String, pageId: String, firstImage: CompletableDeferred<Unit>?) = withContext(imageWork) {
        val session = store.get(sessionId) ?: return@withContext
        val page = session.pages.firstOrNull { it.id == pageId } ?: return@withContext
        if (!page.isRendering) return@withContext // already current (a queued duplicate request)
        // The slow path (decode the photo, find edges, warp at full size) shows a quick preview
        // first, so a new capture or a new crop is on screen in a fraction of the time.
        if (processor.needsRectify(session, page)) {
            runCatching { processor.render(session, page, quick = true) }.getOrNull()?.let { quick ->
                // Only the image: auto-detected corners come from the full render (detected on the
                // full photo); storing the preview's would make the full render look like an edit.
                storeRender(sessionId, page, quick.copy(corners = page.corners, backCorners = page.backCorners))
                firstImage?.complete(Unit)
            }
        }
        val full = try {
            processor.render(session, page)
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Out of memory on a huge photo (or a one-off decode error): keep the page usable at
            // preview resolution instead of leaving it "processing" for ever.
            processor.render(session, page, quick = true).copy(renderedStamp = page.editStamp, version = page.version + 1)
        }
        storeRender(sessionId, page, full)
    }

    /** Stores a render of [from] unless a newer edit arrived meanwhile. */
    private suspend fun storeRender(sessionId: String, from: SessionPage, rendered: SessionPage) = lock(sessionId).withLock {
        store.update(sessionId) { s ->
            s.copy(
                pages = s.pages.map { current ->
                    if (current.id == from.id && current.editStamp == from.editStamp && current.backOriginal == from.backOriginal) {
                        rendered
                    } else {
                        current
                    }
                }
            )
        }
        store.prune(sessionId)
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0)?.substringBeforeLast('.') else null
        }
    }.getOrNull()
}
