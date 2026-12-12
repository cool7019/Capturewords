package com.shilin.cuoci

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.media.ExifInterface
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.roundToInt

/**
 * 图片识别（v3.9，v3.11 增强）：从截图 / 词书图片里把文字读出来，交给导入流程解析。
 *
 * 用 ML Kit 内置拉丁文字模型，离线跑，不联网、不依赖 Google Play 服务。
 * v3.11 增强点：
 *  1. 解码上限放到 2000px，小字不至于被降采样吃掉；
 *  2. 识别前做灰度 + 亮度/对比度拉伸，低对比截图先增强；
 *  3. 第一遍词太少时，再跑一版高对比（近黑白）变体，取英文词更多的那份；
 *  4. 按 EXIF 方向纠正手机直拍的旋转图。
 */
object ImageOcr {

    interface Callback {
        fun onSuccess(text: String)
        fun onFailure(msg: String)
    }

    private val wordRe = Regex("[A-Za-z][A-Za-z'\\-]{1,}")

    /** 统计一段文本里不同英文词的数量，用来挑两版 OCR 里更好的那份。 */
    private fun engWords(s: String): Set<String> =
        wordRe.findAll(s).map { it.value.lowercase() }.toSet()

    /** 在后台解码图片、纠正方向、增强后识别，回调主线程。 */
    fun recognize(ctx: Context, uri: Uri, cb: Callback) {
        val app = ctx.applicationContext
        Thread {
            val bitmap = try {
                loadBitmap(app, uri)
            } catch (e: Exception) {
                cb.onFailure("图片打不开：" + (e.message ?: "未知错误"))
                return@Thread
            } ?: run {
                cb.onFailure("图片解码失败，换一张清晰的截图试试")
                return@Thread
            }

            val client = TextRecognition.getClient(TextRecognizerOptions.Builder().build())
            val enhanced = enhance(bitmap, false)
            bitmap.recycle()

            // 第一遍：对比度拉伸后的灰度图
            runPass(client, enhanced) { firstText ->
                val firstWords = engWords(firstText)
                if (firstWords.size >= 3 || firstText.isBlank()) {
                    client.close()
                    finish(cb, firstText, firstWords)
                    return@runPass
                }
                // 第二遍：高对比（近黑白）变体，专治灰底/拍照反光
                val hard = enhance(enhanced, true)
                enhanced.recycle()
                runPass(client, hard) { secondText ->
                    client.close()
                    val secondWords = engWords(secondText)
                    if (secondWords.size > firstWords.size) {
                        finish(cb, secondText, secondWords)
                    } else {
                        finish(cb, firstText, firstWords)
                    }
                }
            }
        }.start()
    }

    private fun finish(cb: Callback, text: String, words: Set<String>) {
        if (text.isBlank() || words.isEmpty()) {
            cb.onFailure("图片里没读出英文单词，换一张清晰、文字清楚的截图再试")
        } else {
            cb.onSuccess(text.trim())
        }
    }

    private fun runPass(
        client: com.google.mlkit.vision.text.TextRecognizer,
        bitmap: Bitmap,
        onText: (String) -> Unit
    ) {
        val image = InputImage.fromBitmap(bitmap, 0)
        client.process(image)
            .addOnSuccessListener { result ->
                val text = result.text.trim()
                bitmap.recycle()
                onText(text)
            }
            .addOnFailureListener { e ->
                bitmap.recycle()
                onText("")
            }
    }

    /** 灰度 + 亮度/对比度拉伸；highContrast 时压成近黑白，小字边缘更清楚。 */
    private fun enhance(src: Bitmap, highContrast: Boolean): Bitmap {
        val w = src.width
        val h = src.height
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)

        val lum = IntArray(w * h)
        var min = 255
        var max = 0
        for (i in px.indices) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            val l = (0.299 * r + 0.587 * g + 0.114 * b).toInt()
            lum[i] = l
            if (l < min) min = l
            if (l > max) max = l
        }
        if (max - min < 10) { min = 0; max = 255 }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val opx = IntArray(w * h)
        for (i in px.indices) {
            var v = ((lum[i] - min) * 255) / (max - min)
            if (highContrast) v = if (v < 140) 0 else 255
            opx[i] = android.graphics.Color.argb(255, v, v, v)
        }
        out.setPixels(opx, 0, w, 0, 0, w, h)

        // 短边太小就放大，给模型更多像素看字
        val minSide = minOf(w, h)
        if (minSide < 1000) {
            val scale = 1000f / minSide
            val nw = (w * scale).roundToInt().coerceAtLeast(w)
            val nh = (h * scale).roundToInt().coerceAtLeast(h)
            val big = Bitmap.createScaledBitmap(out, nw, nh, true)
            if (big !== out) out.recycle()
            return big
        }
        return out
    }

    private fun loadBitmap(ctx: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        val maxSide = 2000
        while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) sample *= 2

        val opt = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opt)
        } ?: return null

        val rotated = rotateByExif(ctx, uri, raw)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    /** 按 EXIF 方向把手机直拍的图转正；截图方向一般是 0，直接返回原图。 */
    private fun rotateByExif(ctx: Context, uri: Uri, src: Bitmap): Bitmap {
        val orientation = try {
            ctx.contentResolver.openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            }
        } catch (e: Exception) {
            ExifInterface.ORIENTATION_NORMAL
        } ?: ExifInterface.ORIENTATION_NORMAL

        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) return src

        val m = Matrix()
        m.postRotate(degrees)
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }
}
