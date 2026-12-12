package com.shilin.cuoci

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions

/**
 * 图片识别（v3.9）：从截图 / 词书图片里把文字读出来，交给导入流程解析。
 *
 * 用 ML Kit 内置拉丁文字模型，离线跑，不联网、不依赖 Google Play 服务；
 * 识别结果是整段文本，一行一个词或「单词 释义」都能被 WordBookImport 接着解析。
 */
object ImageOcr {

    interface Callback {
        fun onSuccess(text: String)
        fun onFailure(msg: String)
    }

    /** 在后台解码图片（大图先降采样，避免 OOM），识别完回调主线程。 */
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

            val image = InputImage.fromBitmap(bitmap, 0)
            val client = TextRecognition.getClient(TextRecognizerOptions.Builder().build())
            client.process(image)
                .addOnSuccessListener { result ->
                    val text = result.text.trim()
                    bitmap.recycle()
                    client.close()
                    if (text.isEmpty()) {
                        cb.onFailure("图片里没读出文字，确认是清晰的词书 / 单词表截图")
                    } else {
                        cb.onSuccess(text)
                    }
                }
                .addOnFailureListener { e ->
                    bitmap.recycle()
                    client.close()
                    cb.onFailure("识别失败：" + (e.message ?: "未知错误"))
                }
        }.start()
    }

    private fun loadBitmap(ctx: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        val maxSide = 1600
        while (bounds.outWidth / sample > maxSide || bounds.outHeight / sample > maxSide) sample *= 2

        val opt = BitmapFactory.Options().apply { inSampleSize = sample }
        return ctx.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opt)
        }
    }
}