package com.shilin.cuoci

import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 不背单词「网页生词本」同步（v3.26）。
 *
 * 流程：带 Cookie 分页拉 `user-new-word` → 解析 wordList → 去重 → 批量写进单词本
 * （reason 以「导入」开头，进 WordBookActivity 的单词本池，不混进错词本）。
 *
 * 不内嵌任何凭据：Cookie 只存在本机私有 SharedPreferences，不进备份、不进源码。
 */
object BubeiSyncer {

    private const val BASE = "https://www.bbdc.cn/api/user-new-word?page="
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) " +
        "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/115.0.0.0 Safari/537.36"

    const val REASON_WEB = "导入·网页生词本"

    data class Report(
        val added: Int,
        val skippedExisting: Int,
        val totalFetched: Int,
        val error: String,
        val addedWords: List<String> = emptyList(),
        val skippedWords: List<String> = emptyList()
    ) {
        val ok: Boolean get() = error.isBlank()
    }

    /**
     * 同步一次。在调用线程（后台线程）跑；分页之间小睡，避免撞风控。
     * @param cookie 浏览器里复制的整段 Cookie
     * @param onPage 进度回调（已拉到第几页 / 共几页），在后台线程触发
     */
    fun sync(cookie: String, onPage: ((Int, Int) -> Unit)? = null): Report {
        if (cookie.isBlank()) return Report(0, 0, 0, "还没填 Cookie")

        val all = ArrayList<BubeiParse.Entry>()
        var page = 0
        var totalPage = 1
        var failMsg = ""
        var last = false

        while (!last) {
            val raw = try {
                fetch(cookie, page)
            } catch (e: Exception) {
                failMsg = e.message ?: "请求失败"
                break
            }
            when (val out = BubeiParse.parseJson(raw)) {
                is BubeiParse.Outcome.NeedLogin -> {
                    failMsg = out.message
                    break
                }
                is BubeiParse.Outcome.Fail -> {
                    failMsg = out.message
                    break
                }
                is BubeiParse.Outcome.Ok -> {
                    totalPage = out.totalPage
                    all.addAll(out.entries)
                    onPage?.invoke(page + 1, totalPage)
                    // 总页数可能不准，按「本页条数 < 24」兜底判到底
                    last = BubeiParse.isLastPage(page, out.entries.size, totalPage)
                }
            }
            page++
            if (!last) Thread.sleep(300)
        }

        if (failMsg.isNotBlank()) {
            return Report(0, 0, all.size, failMsg)
        }

        val existing = WordStore.existingWords()
        val (fresh, skippedWords) = BubeiParse.splitExisting(all, existing)

        // 全是已存在的词：不算失败，也别把「跳过」说成「解析出 0 条」（v3.29）
        if (fresh.isEmpty()) {
            return Report(0, all.size, all.size, "", emptyList(), skippedWords)
        }

        val recs = fresh.map {
            WordStore.Rec(it.word, REASON_WEB, 0L, it.phonetic, it.meaning)
        }
        val res = WordStore.addBatchWithResult(recs, WordStore.todayKey(), REASON_WEB, true)
        return Report(res.added, res.skippedExisting, all.size, res.failure, res.addedWords, skippedWords)
    }

    private fun fetch(cookie: String, page: Int): String {
        val conn = (URL(BASE + page).openConnection() as HttpURLConnection)
        conn.requestMethod = "GET"
        conn.connectTimeout = 8000
        conn.readTimeout = 25000
        conn.setRequestProperty("Cookie", cookie)
        conn.setRequestProperty("User-Agent", UA)
        conn.setRequestProperty("Accept", "application/json, text/plain, */*")
        conn.setRequestProperty("Accept-Language", "zh-CN,zh;q=0.9,en-US;q=0.8,en;q=0.7")
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                throw IOException("HTTP $code " + text.take(120))
            }
            return text
        } finally {
            conn.disconnect()
        }
    }
}
