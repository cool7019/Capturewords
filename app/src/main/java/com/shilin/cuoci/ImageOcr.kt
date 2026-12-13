package com.shilin.cuoci

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.media.ExifInterface
import android.os.Handler
import android.os.Looper
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlin.math.roundToInt
import java.util.concurrent.CountDownLatch

/**
 * 图片识别（v3.9，v3.11 / v3.13 / v3.15 增强，v3.18 加云端 VLM 优先）：从截图 / 手写笔记 / 试卷照片里把文字读出来，
 * 交给导入流程解析。
 *
 * 识别顺序：
 *  - ① 云端 VLM（[VlmOcr]）：设置里开了且填了 Key / 地址 / 模型名就先走；断网、失败、返回空自动回落 ②；
 *  - ② 本地离线双引擎：ML Kit 拉丁模型认英文主体，[TessOcr] eng+chi_sim 中英混排补中文题干和漏词，两路按行合并去重。
 *
 * 离线增强：
 *  1. 四方向（0/90/180/270）各跑一遍，按英文词数择优——手机侧拍 / 横拍常没有 EXIF 方向；
 *  2. 预处理先把绿色作业纸格子线压成背景白，避免绿线被当成文字噪声；
 *  3. 解码上限 2560px，手写细笔画不至于被降采样吃掉；
 *  4. 最佳方向再跑一版高对比（近黑白）变体择优。
 */
object ImageOcr {

    interface Callback {
        /** [source] 这次到底是谁识别的：云端 VLM 还是离线引擎，回落到离线时带上云端失败原因。 */
        fun onSuccess(text: String, source: String)
        fun onFailure(msg: String)
    }

    private val wordRe = Regex("[A-Za-z][A-Za-z'\\-]{1,}")
    private const val MAX_SIDE = 2560
    private val ROTATIONS = listOf(0f, 90f, 180f, 270f)
    private val main = Handler(Looper.getMainLooper())

    /** 回调一律切回主线程：识别在后台线程跑，回调里写 View / 弹 Toast 必须在主线程，
     *  否则会抛 CalledFromWrongThreadException 直接闪退（v3.31 修复）。 */
    private fun postSuccess(cb: Callback, text: String, source: String) =
        main.post { cb.onSuccess(text, source) }

    private fun postFailure(cb: Callback, msg: String) =
        main.post { cb.onFailure(msg) }

    /** 统计一段文本里不同英文词的数量，用来挑各方向 / 各变体里更好的那份。 */
    private fun engWords(s: String): Set<String> =
        wordRe.findAll(s).map { it.value.lowercase() }.toSet()

    /** 在后台解码图片、纠正方向、增强后识别，回调主线程。 */
    fun recognize(ctx: Context, uri: Uri, cb: Callback) {
        val app = ctx.applicationContext
        Thread {
        try {
            val raw = try {
                loadBitmap(app, uri)
            } catch (e: Exception) {
                postFailure(cb, "图片打不开：" + (e.message ?: "未知错误"))
                return@Thread
            } ?: run {
                postFailure(cb, "图片解码失败，换一张清晰的截图试试")
                return@Thread
            }

            // 优先云端 VLM：开了且有 Key 就先交视觉大模型转写；失败 / 空内容再回落下面的离线双引擎。
            var cloudFail = ""
            if (VlmOcr.available(app)) {
                val t0 = System.currentTimeMillis()
                try {
                    val cloud = VlmOcr.recognize(app, raw)
                    if (cloud.isNotBlank()) {
                        val ms = System.currentTimeMillis() - t0
                        raw.recycle()
                        LogStore.add("VLM", "云端识别成功 ${ms}ms，" + cloud.length + " 字")
                        postSuccess(
                            cb,
                            cloud.trim(),
                            "云端 VLM · " + Prefs.vlmModel(app) + " · " + ms + "ms"
                        )
                        return@Thread
                    }
                    cloudFail = "返回空内容"
                } catch (e: Exception) {
                    cloudFail = e.message ?: "未知错误"
                }
                if (cloudFail.isNotBlank()) {
                    // v3.30：不再静默吞掉。写调试日志，并把原因带回界面，
                    // 否则用户永远看不出「这一次其实回落到了离线引擎」。
                    LogStore.add("VLM", "云端识别失败：$cloudFail，回落离线引擎")
                }
            } else {
                cloudFail = if (!Prefs.vlmOn(app)) "云端 VLM 开关未开" else "没有可用的 VLM Key"
            }

            val base = enhance(raw, false)
            raw.recycle()

            val client = TextRecognition.getClient(TextRecognizerOptions.Builder().build())
            var bestText = ""
            var bestWords: Set<String> = emptySet()
            var bestRot = 0f
            var bestBmp: Bitmap? = null

            // 四个方向各跑一遍 ML Kit，按英文词数择优
            for (rot in ROTATIONS) {
                val bmp = if (rot == 0f) base else rotate(base, rot)
                val text = mlPass(client, bmp)
                val words = engWords(text)
                if (words.size > bestWords.size) {
                    bestBmp?.recycle()
                    bestText = text
                    bestWords = words
                    bestRot = rot
                    bestBmp = bmp
                } else {
                    bmp.recycle()
                }
            }

            // 最佳方向再跑一版高对比（近黑白）变体
            val hard = enhance(base, true)
            base.recycle()
            val hardBmp = if (bestRot == 0f) hard else rotate(hard, bestRot)
            if (hardBmp !== hard) hard.recycle()
            val hardText = mlPass(client, hardBmp)
            val hardWords = engWords(hardText)
            if (hardWords.size > bestWords.size) {
                bestBmp?.recycle()
                bestText = hardText
                bestWords = hardWords
                bestBmp = hardBmp
            } else {
                hardBmp.recycle()
            }
            client.close()

            // Tesseract 中英混排兜底：在最佳方向位图上补中文 / 漏词
            val tessText = bestBmp?.let { TessOcr.recognize(app, it) }.orEmpty()
            bestBmp?.recycle()

            val merged = mergeText(bestText, tessText)
            if (merged.isBlank()) {
                postFailure(cb, "图片里没读出可识别的文字，换一张清晰、文字清楚、尽量摆正的照片再试")
            } else {
                val src = if (cloudFail.isBlank()) "离线 ML Kit + Tesseract"
                else "离线 ML Kit + Tesseract（云端未用：$cloudFail）"
                postSuccess(cb, merged.trim(), src)
            }
        } catch (t: Throwable) {
            // v3.31：后台线程里任何未捕获异常（OOM、ML Kit / 解码异常等）都先转回主线程报失败，
            // 不再抛到 UncaughtExceptionHandler 直接闪退进程。
            LogStore.add("OCR", "识别异常：" + (t.message ?: t.javaClass.simpleName))
            postFailure(cb, "识别过程出错：" + (t.message ?: "未知错误"))
        }
        }.start()
    }

    /** ML Kit 单遍识别；后台线程里用 latch 等回调，返回空串表示这遍没读出东西。 */
    private fun mlPass(client: com.google.mlkit.vision.text.TextRecognizer, bitmap: Bitmap): String {
        val latch = CountDownLatch(1)
        var out = ""
        val image = InputImage.fromBitmap(bitmap, 0)
        client.process(image)
            .addOnSuccessListener { result ->
                out = result.text.trim()
                latch.countDown()
            }
            .addOnFailureListener { latch.countDown() }
        latch.await()
        return out
    }

    /** 两路结果按行合并：ML Kit 文本优先，Tesseract 里没出现过的非空行追加在后。 */
    private fun mergeText(ml: String, tess: String): String {
        if (tess.isBlank()) return ml
        if (ml.isBlank()) return tess
        val seen = ml.lines().map { it.trim().lowercase() }.toSet()
        val extra = tess.lines().filter { it.isNotBlank() && it.trim().lowercase() !in seen }
        return (ml.lines() + extra).joinToString("\n")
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
            val m = Matrix()
            m.postScale(scale, scale)
            val big = Bitmap.createBitmap(out, 0, 0, w, h, m, true)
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
