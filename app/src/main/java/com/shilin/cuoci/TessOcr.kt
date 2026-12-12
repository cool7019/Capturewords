package com.shilin.cuoci

import android.content.Context
import android.graphics.Bitmap
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

/**
 * 离线 Tesseract 引擎（v3.15）：中英混排兜底，完全本地跑，不联网、不依赖 Google Play 服务。
 *
 * 背景：现有 ML Kit 拉丁模型只认英文，试卷 / 词书里的中文题干读不出来。Tesseract 5.5.1
 * 随 AAR 预编译 .so，本机不需要 NDK；字库 eng + chi_sim 打进 assets，首次使用解压到私有目录。
 *
 * 已知边界：Tesseract 对印刷体中文可读、手写偏弱；英文单词识别率不及 ML Kit，所以
 * [ImageOcr] 里英文走 ML Kit、Tesseract 只做中文 / 混排补全，两路结果合并去重。
 */
object TessOcr {

    private const val LANG = "eng+chi_sim"
    private val LANG_FILES = listOf("eng.traineddata", "chi_sim.traineddata")

    /** 解压 assets 字库到私有目录；返回 Tesseract dataPath（其下有 tessdata 子目录）。 */
    @Synchronized
    private fun ensureData(ctx: Context): File {
        val base = File(ctx.filesDir, "tesseract")
        val tessdata = File(base, "tessdata")
        tessdata.mkdirs()
        for (name in LANG_FILES) {
            val out = File(tessdata, name)
            ctx.assets.open("tessdata/$name").use { input ->
                val bytes = input.readBytes()
                if (!out.exists() || out.length() != bytes.size.toLong()) {
                    out.writeBytes(bytes)
                }
            }
        }
        return base
    }

    /**
     * 识别单张 Bitmap。调用方负责在后台线程跑；Tesseract 实例非线程安全，每次新建用完即收。
     * 失败返回空串，不抛异常打断主流程。
     */
    fun recognize(ctx: Context, bitmap: Bitmap): String {
        val dataPath = try {
            ensureData(ctx)
        } catch (e: Throwable) {
            return ""
        }
        val api = TessBaseAPI()
        return try {
            if (!api.init(dataPath.absolutePath, LANG)) return ""
            api.setImage(bitmap)
            api.getUTF8Text()?.trim().orEmpty()
        } catch (e: Throwable) {
            ""
        } finally {
            api.recycle()
        }
    }
}
