// SPDX-License-Identifier: AGPL-3.0-or-later
// Copyright (C) 2026 xblackbytesx

package com.xblackbytesx.slopbuddy.share

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.Immutable
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import kotlin.math.max
import kotlin.math.roundToInt

/** A photo ready to send (decision 37): a file this app wrote, metadata-free. */
@Immutable
data class Photo(val path: String, val mime: String, val width: Int, val height: Int) {
    val file: File get() = File(path)
}

/**
 * Turns a picked or shared image into something safe and small to send
 * (decision 37). Every photo is decoded and written again:
 *
 * - at most [MAX_EDGE] px on the long side;
 * - JPEG, or PNG when the original was PNG and stays small (screenshots
 *   keep sharp text); HEIC, AVIF and the rest become JPEG, so Hermes always
 *   gets a type it takes;
 * - nothing of the original file survives but its pixels: no EXIF, so no
 *   GPS location, camera or time. The decoder applies the orientation
 *   first, so the picture still stands the right way up.
 */
class PhotoPrep(private val resolver: ContentResolver, private val dir: File) {

    /** Reads [uri] while its permission lasts and writes the prepared copy. null: not an image we can read. */
    fun prepare(uri: Uri): Photo? = try {
        val source = ImageDecoder.createSource(resolver, uri)
        val png = resolver.getType(uri) == "image/png" || uri.path.orEmpty().endsWith(".png", ignoreCase = true)
        val bitmap = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val (w, h) = fit(info.size.width, info.size.height)
            if (w != info.size.width || h != info.size.height) decoder.setTargetSize(w, h)
        }
        write(bitmap, png).also { bitmap.recycle() }
    } catch (e: Exception) {
        null
    }

    private fun write(bitmap: Bitmap, preferPng: Boolean): Photo {
        dir.mkdirs()
        var mime = "image/jpeg"
        var bytes: ByteArray? = null
        if (preferPng) {
            val png = encode(bitmap, Bitmap.CompressFormat.PNG, 100)
            if (png.size <= MAX_BYTES) { bytes = png; mime = "image/png" }
        }
        if (bytes == null) {
            // Step the quality down until it fits; a photo at 2048 px almost always does at 85.
            var quality = 85
            var jpeg = encode(bitmap, Bitmap.CompressFormat.JPEG, quality)
            while (jpeg.size > MAX_BYTES && quality > 40) {
                quality -= 15
                jpeg = encode(bitmap, Bitmap.CompressFormat.JPEG, quality)
            }
            bytes = jpeg
        }
        val file = File(dir, UUID.randomUUID().toString() + if (mime == "image/png") ".png" else ".jpg")
        file.writeBytes(bytes)
        return Photo(file.path, mime, bitmap.width, bitmap.height)
    }

    private fun encode(bitmap: Bitmap, format: Bitmap.CompressFormat, quality: Int): ByteArray =
        ByteArrayOutputStream().also { bitmap.compress(format, quality, it) }.toByteArray()

    companion object {
        const val MAX_EDGE = 2048
        /** Per photo, after preparing; ten of them stay well under Hermes's limits. */
        const val MAX_BYTES = 1_800_000

        /** The size that fits [MAX_EDGE] on the long side, never enlarged. */
        fun fit(width: Int, height: Int): Pair<Int, Int> {
            val long = max(width, height)
            if (long <= MAX_EDGE) return width to height
            val scale = MAX_EDGE.toDouble() / long
            return max(1, (width * scale).roundToInt()) to max(1, (height * scale).roundToInt())
        }
    }
}
