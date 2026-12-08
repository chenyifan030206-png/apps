package studio.qingying.raw

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class WorkspaceAcceptanceTest {
    @Test fun albumMembershipRatingsAndFiltersSurviveRoundTrip() {
        val a = LibraryPhoto("content://fixtures/photo/a", "Alpine.NEF", "RAW", added = 10)
        val b = LibraryPhoto("content://fixtures/photo/b", "Bridge.jpg", "JPEG", added = 20)
        val c = LibraryPhoto("content://fixtures/photo/c", "Cloud.png", "PNG", added = 30)
        val catalog = PhotoCatalog().register(a).register(b).register(c)
            .createAlbum("风光", "landscape").createAlbum("精选", "favorites")
            .setMembership("landscape", setOf(a.uri, b.uri, c.uri), true)
            .setMembership("favorites", setOf(a.uri, "content://missing"), true)
            .rate(a.uri, 5).rate(b.uri, 3)
        val reloaded = PhotoCatalog.decode(catalog.encode())
        assertEquals(catalog, reloaded)
        assertEquals(listOf(a.uri, b.uri), reloaded.visible("landscape", 3, false, LibrarySort.Rating, "").map { it.uri })
        assertEquals(listOf(b.uri), reloaded.visible(null, 3, true, LibrarySort.Recent, "").map { it.uri })
        assertEquals(listOf(c.uri), reloaded.visible(null, 0, false, LibrarySort.Name, " cloud ").map { it.uri })
        assertEquals(emptyList<LibraryPhoto>(), reloaded.visible("favorites", 3, true, LibrarySort.Name, ""))
        val organized = reloaded.setMembership("landscape", setOf(a.uri), false).renameAlbum("favorites", "精选相册")
        assertEquals(setOf(b.uri, c.uri), organized.albums.first().members)
        assertEquals(5, organized.register(a.copy(name = "New.NEF")).photos.first().rating)
        assertEquals(3, organized.deleteAlbum("landscape").photos.size)
    }

    @Test fun allAutoModesChangePreviewAndPreserveUnrelatedAdjustments() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (name in listOf("photo.jpg", "7317.DNG")) {
            val frame = PhotoFile.identify(File(context.filesDir, name), name).preview().reduced(260)
            val current = Edits(crop = 1, pro = Pros().set(Control.Grain, .2f))
            val stats = SmartAdjustEngine.analyze(frame)
            val before = current.professionalPreview(frame)
            val results = SmartMode.entries.map { mode ->
                val suggestion = SmartAdjustEngine.propose(stats, mode)
                val applied = SmartAdjustEngine.apply(current, suggestion, 1f, true, true, true)
                assertEquals(1, applied.crop)
                assertEquals(.2f, applied.pro[Control.Grain])
                val after = applied.professionalPreview(frame)
                try { assertFalse("$name ${mode.title}", before.sameAs(after)) }
                finally { after.recycle() }
                assertEquals(current, SmartAdjustEngine.apply(current, suggestion, 0f, true, true, true))
                assertEquals(applied, SmartAdjustEngine.apply(applied, suggestion, 1f, true, true, true))
                assertEquals(applied, Edits.read(applied.json().toString()))
                applied
            }
            before.recycle()
            assertEquals(SmartMode.entries.size, results.distinct().size)
        }
    }
}
