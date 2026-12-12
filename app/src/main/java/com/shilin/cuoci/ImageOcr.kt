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
 * 图片识别（v3.9，v3.11 / v3.13 增强）：从截图 / 手写笔记照片里把文字读出来，交给导入流程解析。
 *
 * 用 ML Kit 内置拉丁文字模型，离线跑，不联网、不依赖 Google Play 服务。
 * v3.13 增强点（适配手写单词本照片）：
 *  1. 四方向（0/90/180/270）各跑一遍 OCR，按英文词数择优——手机侧拍 / 横拍的图常没有 EXIF 方向；
 *  2. 预处理先把绿色作业纸格子线压成背景白，避免绿线被当成文字噪声；
 *  3. 解码上限提到 2560px，手写细笔画不至于被降采样吃掉；
 *  4. 最佳方向再跑一版高对比（近黑白）变体，按词数择优。
 */
object ImageOcr {

    interface Callback {
        fun onSuccess(text: String)
        fun onFailure(msg: String)
    }

    private val wordRe = Regex("[A-Za-z][A-Za-z'\\-]{1,}")
    private const val MAX_SIDE = 2560
    private val ROTATIONS = listOf(0f, 90f, 180f, 270f)

    /** 统计一段文本里不同英文词的数量，用来挑各方向 / 各变体里更好的那份。 */
    private fun engWords(s: String): Set<String> =
        wordRe.findAll(s).map { it.value.lowercase() }.toSet()

    /** 在后台解码图片、纠正方向、增强后识别，回调主线程。 */
    fun recognize(ctx: Context, uri: Uri, cb: Callback) {
        val app = ctx.applicationContext
        Thread {
            val raw = try {
                loadBitmap(app, uri)
            } catch (e: Exception) {
                cb.onFailure("图片打不开：" + (e.message ?: "未知错误"))
                return@Thread
            } ?: run {
                cb.onFailure("图片解码失败，换一张清晰的截图试试")
                return@Thread
            }

            val client = TextRecognition.getClient(TextRecognizerOptions.Builder().build())
            val base = enhance(raw, false)
            raw.recycle()

            // 先按四个方向各识别一遍，选出英文词最多的方向
            recognizeOrientation(client, base, ROTATIONS, 0,
                bestText = "", bestWords = emptySet(), bestRot = 0f, cb = cb)
        }.start()
    }

    /** 逐方向 OCR 择优；全部跑完后再对最佳方向补一版高对比。 */
    private fun recognizeOrientation(
        client: com.google.mlkit.vision.text.TextRecognizer,
        base: Bitmap,
        rotations: List<Float>,
        idx: Int,
        bestText: String,
        bestWords: Set<String>,
        bestRot: Float,
        cb: Callback
    ) {
        if (idx >= rotations.size) {
            val hard = enhance(base, true)
            base.recycle()
            val hardBmp = if (bestRot == 0f) hard else rotate(hard, bestRot)
            if (hardBmp !== hard) hard.recycle()
            runPass(client, hardBmp) { hardText ->
                client.close()
                val hardWords = engWords(hardText)
                if (hardWords.size > bestWords.size) {
                    finish(cb, hardText, hardWords)
                } else {
                    finish(cb, bestText, bestWords)
                }
            }
            return
        }

        val rot = rotations[idx]
        val bmp = if (rot == 0f) base else rotate(base, rot)
        runPass(client, bmp) { text ->
            val words = engWords(text)
            var newText = bestText
            var newWords = bestWords
            var newRot = bestRot
            if (words.size > bestWords.size) {
                newText = text
                newWords = words
                newRot = rot
            }
            recognizeOrientation(client, base, rotations, idx + 1, newText, newWords, newRot, cb)
        }
    }

    private fun finish(cb: Callback, text: String, words: Set<String>) {
        if (text.isBlank() || words.isEmpty()) {
            cb.onFailure("图片里没读出英文单词，换一张清晰、文字清楚、尽量摆正的照片再试")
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
            // 绿色作业纸格子线：G 明显压过 R/B，直接按背景白处理，免得绿线变成噪声
            val isGreenRule = g > r + 15 && g > b + 15
            val l = if (isGreenRule) 255 else (0.299 * r + 0.587 * g + 0.114 * b).toInt()
            lum[i] = l
            if (l < min) min = l
            if (l > max) max = l
        }
        if (max - min < 10) { min = 0; max = 255 }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val opx = IntArray(w * h)
        for (i in px.indices) {
            var v = ((lum[i] - min) * 255) / (max - min)
            if (highContrast) v = if (v < 150) 0 else 255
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

    private fun rotate(src: Bitmap, deg: Float): Bitmap {
        val m = Matrix()
        m.postRotate(deg)
        return Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    }

    private fun loadBitmap(ctx: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / sample > MAX_SIDE || bounds.outHeight / sample > MAX_SIDE) sample *= 2

        val opt = BitmapFactory.Options().apply { inSampleSize = sample }
        val raw = ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opt)
        } ?: return null

        val rotated = rotateByExif(ctx, uri, raw)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    /** 按 EXIF 方向把手机直拍的图转正；截图 / 无 EXIF 的横拍图交给四方向择优处理。 */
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
