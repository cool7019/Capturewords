package com.shilin.cuoci

import android.content.Context
import java.io.File

/**
 * 临时数据清单（v3.7）
 *
 * 「临时数据」= 由 AI 生成、随时能重新生成、丢了不影响学习记录的东西：
 * 例句、短文、拆句、套题、精讲卡、学习周报、近义词/派生词/易混词等生成缓存、发音 mp3。
 *
 * 明确**不**属于临时数据、任何情况下都不清：
 *   records.json  错词本 + 单词本（用户自己攒的词）
 *   review.json   Leitner 复习进度
 *   usage.json    学习时长
 *   sense_total / sense_correct  辨义累计战绩
 *
 * 这里只做「清点 + 清」，不在 UI 线程碰磁盘之外的东西，调用方自己放后台线程。
 */
object TempData {

    class Item(
        val key: String,
        val title: String,
        val desc: String,
        val count: Int,
        val bytes: Long,
        val clear: () -> Unit
    )

    fun items(ctx: Context): List<Item> {
        val app = ctx.applicationContext
        return listOf(
            Item(
                "sentences", "例句库", "单词例句，删了下次用到会重新生成",
                SentenceStore.size(), fileBytes(app, "sentences.json")
            ) { SentenceStore.clearAll() },

            Item(
                "essays", "短文 / 范文", "AI 写的短文和作文范文，可按需重写",
                EssayStore.size(), fileBytes(app, "essays.json")
            ) { EssayStore.clearAll() },

            Item(
                "breakdown", "拆句记录", "长难句拆解结果，删了可重新拆",
                Breakdown.size(), fileBytes(app, "breakdown.json")
            ) { Breakdown.clearAll() },

            Item(
                "exams", "练习套题", "AI 出的套题，重做会重新出题",
                ExamStore.size(), fileBytes(app, "exams.json")
            ) { ExamStore.clearAll() },

            Item(
                "cards", "AI 精讲卡", "单词精讲，删了可重新生成",
                DeepCard.size(), fileBytes(app, "cards.json")
            ) { DeepCard.clearAll() },

            Item(
                "reports", "学习周报", "AI 写的周报，可重新生成",
                ReportGen.size(), fileBytes(app, "reports.json")
            ) { ReportGen.clearAll() },

            Item(
                "prefs", "生成缓存", "近义词 / 派生词 / 易混词 / 旧辨义题目的键值缓存",
                Prefs.tempKeyCount(app), 0L
            ) { Prefs.clearTempKeys(app) },

            Item(
                "voice", "发音缓存", "真人发音 mp3，删了会重新下载或用系统 TTS",
                voiceCount(app), voiceBytes(app)
            ) { clearVoice(app) }
        )
    }

    fun totalBytes(ctx: Context): Long = items(ctx).sumOf { it.bytes }

    private fun fileBytes(c: Context, name: String): Long {
        return try {
            val f = File(c.filesDir, name)
            if (f.exists()) f.length() else 0L
        } catch (e: Exception) {
            0L
        }
    }

    private fun voiceDir(c: Context): File = File(c.filesDir, Speaker.VOICE_DIR)

    private fun voiceCount(c: Context): Int {
        return try {
            voiceDir(c).listFiles()?.count { it.isFile && it.name.endsWith(".mp3") } ?: 0
        } catch (e: Exception) {
            0
        }
    }

    private fun voiceBytes(c: Context): Long {
        return try {
            voiceDir(c).listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
        } catch (e: Exception) {
            0L
        }
    }

    private fun clearVoice(c: Context) {
        try {
            val d = voiceDir(c)
            val files = d.listFiles() ?: return
            var n = 0
            for (f in files) if (f.isFile && f.delete()) n++
            LogStore.add("STORE", "清理临时数据：发音缓存 " + n + " 个")
        } catch (e: Exception) {
        }
    }

    fun human(b: Long): String = when {
        b >= 1024L * 1024 -> String.format("%.1f MB", b / 1024.0 / 1024.0)
        b >= 1024L -> String.format("%.0f KB", b / 1024.0)
        else -> b.toString() + " B"
    }
}