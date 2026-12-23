// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.share

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Decisions 36 and 37: what a share becomes, and what a photo is turned into before it leaves. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [37], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShareTest {
    @get:Rule val tmp = TemporaryFolder()

    private val resolver get() = RuntimeEnvironment.getApplication().contentResolver

    @Test fun `a browser's title and address are both kept`() {
        assertEquals("Night trains in Europe\nhttps://example.org/trains", ShareIntents.sharedText("Night trains in Europe", "https://example.org/trains"))
        assertEquals("https://example.org/trains", ShareIntents.sharedText(null, " https://example.org/trains "))
        assertEquals("Read this: Night trains", ShareIntents.sharedText("Night trains", "Read this: Night trains"))
        assertEquals("Just a subject", ShareIntents.sharedText("Just a subject", null))
    }

    @Test fun `shared text and photos are read, ten photos at most`() {
        val text = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "Summarize this")
        assertEquals(ShareIn("Summarize this", emptyList(), 0), ShareIntents.parse(text))

        val one = Uri.parse("content://photos/1")
        val photo = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, one)
        assertEquals(listOf(one), ShareIntents.parse(photo)!!.images)

        val many = ArrayList((1..12).map { Uri.parse("content://photos/$it") })
        val multiple = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, many)
        val share = ShareIntents.parse(multiple)!!
        assertEquals(10, share.images.size)
        assertEquals(2, share.dropped)

        // An address inside this app's own storage is never read for another app.
        val own = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, Uri.parse("file:///data/data/x/no_backup/agents.json"))
        assertNull(ShareIntents.parse(own))
        assertNull(ShareIntents.parse(Intent(Intent.ACTION_VIEW)))
        assertNull(ShareIntents.parse(Intent(Intent.ACTION_SEND).setType("text/plain")))
    }

    @Test fun `a big camera photo shrinks to 2048 px and loses its location`() {
        val original = jpeg(4000, 3000)
        ExifInterface(original.path).apply {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "52/1,22/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "4/1,53/1,0/1")
            setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "E")
            setAttribute(ExifInterface.TAG_MAKE, "Pixel")
            saveAttributes()
        }
        assertNotNull("the test photo carries a location", ExifInterface(original.path).getAttribute(ExifInterface.TAG_GPS_LATITUDE))

        val photo = PhotoPrep(resolver, tmp.newFolder("out")).prepare(Uri.fromFile(original))!!
        assertEquals("image/jpeg", photo.mime)
        assertEquals(2048 to 1536, photo.width to photo.height)
        val out = ExifInterface(photo.path)
        assertNull("no location survives", out.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertNull(out.getAttribute(ExifInterface.TAG_GPS_LONGITUDE))
        assertNull("no camera survives", out.getAttribute(ExifInterface.TAG_MAKE))
        assertTrue(photo.file.length() <= PhotoPrep.MAX_BYTES)
        val decoded = BitmapFactory.decodeFile(photo.path)
        assertEquals(2048, decoded.width)
    }

    @Test fun `a screenshot stays PNG, small images are not enlarged, other files are refused`() {
        val png = File(tmp.root, "screen.png").also { f ->
            f.outputStream().use { bitmap(800, 600).compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val photo = PhotoPrep(resolver, tmp.newFolder("out")).prepare(Uri.fromFile(png))!!
        assertEquals("image/png", photo.mime)
        assertEquals(800 to 600, photo.width to photo.height)

        val notAnImage = File(tmp.root, "notes.txt").also { it.writeText("hello") }
        assertNull(PhotoPrep(resolver, tmp.newFolder("out2")).prepare(Uri.fromFile(notAnImage)))

        assertEquals(2048 to 1024, PhotoPrep.fit(4096, 2048))
        assertEquals(1024 to 2048, PhotoPrep.fit(2048, 4096))
        assertEquals(100 to 50, PhotoPrep.fit(100, 50))
    }

    @Test fun `a draft prepares its photos, is taken once, and leftovers are pruned`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dir = tmp.newFolder("share")
        val store = DraftStore(dir, scope) { PhotoPrep(resolver, it) }
        val bad = File(tmp.root, "x.txt").also { it.writeText("no") }
        val id = store.create(ShareIn("Which plant?", listOf(Uri.fromFile(jpeg(3000, 2000)), Uri.fromFile(bad)), 0))

        val ready = withTimeout(20_000) { store.draft(id).first { it != null && it.preparing == 0 } }!!
        assertEquals("Which plant?", ready.text)
        assertEquals(1, ready.photos.size)
        assertEquals(1, ready.skipped)

        // A restarted app finds the draft on disk.
        val again = DraftStore(dir, scope) { PhotoPrep(resolver, it) }
        assertEquals(ready.photos, again.current(id)!!.photos)

        assertEquals("Which plant?", again.take(id)!!.text)
        assertNull(again.take(id))

        val photo = ready.photos.single().file
        photo.setLastModified(System.currentTimeMillis() - 3 * 86_400_000L)
        again.prune()
        assertTrue("a three-day-old photo is pruned", !photo.exists())
    }

    private fun jpeg(w: Int, h: Int): File = File(tmp.root, "photo-$w-${System.nanoTime()}.jpg").also { f ->
        f.outputStream().use { bitmap(w, h).compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    private fun bitmap(w: Int, h: Int): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also {
        Canvas(it).drawColor(Color.rgb(120, 160, 90))
    }
}
