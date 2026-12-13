package com.shilin.cuoci

import android.content.Context
import org.json.JSONObject

object Prefs {
    private const val FILE = "cuoci_prefs"
    private const val KEY_API = "api_key"

    private fun sp(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun apiKey(ctx: Context): String = sp(ctx).getString(KEY_API, "") ?: ""

    fun setApiKey(ctx: Context, key: String) {
        sp(ctx).edit().putString(KEY_API, key.trim()).apply()
    }

    // ---------- AI 服务商 ----------
    // 0 = DeepSeek，1 = 腾讯混元（Hy4 / TokenHub）。默认走混元 hy4-flash
    fun provider(ctx: Context): Int = sp(ctx).getInt("ai_provider", Ai.PROVIDER_HUNYUAN)

    fun setProvider(ctx: Context, p: Int) {
        sp(ctx).edit().putInt("ai_provider", p).apply()
    }

    private const val KEY_HUNYUAN = "hunyuan_key"

    fun hunyuanKey(ctx: Context): String = sp(ctx).getString(KEY_HUNYUAN, "") ?: ""

    fun setHunyuanKey(ctx: Context, key: String) {
        sp(ctx).edit().putString(KEY_HUNYUAN, key.trim()).apply()
    }

    fun hunyuanModel(ctx: Context): String {
        val m = sp(ctx).getString("hunyuan_model", "") ?: ""
        return if (m.isBlank()) Ai.HY_MODEL_DEFAULT else m
    }

    fun setHunyuanModel(ctx: Context, m: String) {
        sp(ctx).edit().putString("hunyuan_model", m.trim()).apply()
    }

    // ---------- 第三方自定义接口（任意 OpenAI 兼容站：中转站 / 开源网关 / 本地 llama.cpp 等）----------
    fun customKey(ctx: Context): String = sp(ctx).getString("custom_key", "") ?: ""

    fun setCustomKey(ctx: Context, k: String) {
        sp(ctx).edit().putString("custom_key", k.trim()).apply()
    }

    /** 只填到 /v1 这一级，App 自己补 /chat/completions */
    fun customBase(ctx: Context): String = sp(ctx).getString("custom_base", "") ?: ""

    fun setCustomBase(ctx: Context, u: String) {
        sp(ctx).edit().putString("custom_base", u.trim()).apply()
    }

    fun customModel(ctx: Context): String {
        val m = sp(ctx).getString("custom_model", "") ?: ""
        return if (m.isBlank()) Ai.CUSTOM_MODEL_DEFAULT else m
    }

    fun setCustomModel(ctx: Context, m: String) {
        sp(ctx).edit().putString("custom_model", m.trim()).apply()
    }

    /** 自定义接口失败/额度用完后，是否自动降级到混元、再用 DeepSeek。默认开 */
    fun autoFallback(ctx: Context): Boolean = sp(ctx).getBoolean("auto_fallback", true)

    fun setAutoFallback(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("auto_fallback", on).apply()
    }

    // ---------- 图片识别 · 云端 VLM（视觉大模型转写）----------
    // 配好 Key 后图片识别先走云端 VLM；没开 / 没 Key / 请求失败 / 返回空，自动回落本地离线引擎。
    //
    // v3.21 出厂内置：Key / 地址 / 模型从 local.properties 读进 BuildConfig（仓库里没有明文 Key）。
    // 用户自己没填过时就用出厂值；填过（哪怕是清空后保存空串）就以用户存的为准。
    fun vlmOn(ctx: Context): Boolean {
        val s = sp(ctx)
        // v3.30：只有用户亲手拨过开关才算数（vlm_on_explicit）。
        // 老版本只要点过一次就永久写死 vlm_on=false，升到带出厂 Key 的版本也不会自动开，
        // 表现出来就是「明明有云端 VLM，感觉跟没有一样」。遗留值没有 explicit 标记，
        // 一律按「没动过」处理：出厂带 Key 就开。
        if (s.contains("vlm_on_explicit")) return s.getBoolean("vlm_on", false)
        return BuildConfig.VLM_KEY.isNotBlank()
    }

    fun setVlmOn(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("vlm_on", on).putBoolean("vlm_on_explicit", true).apply()
    }

    /** 用户自己存过的 Key（不含出厂内置），备份导出用这个，避免把内置 Key 写进备份文件 */
    fun vlmKeyStored(ctx: Context): String = sp(ctx).getString("vlm_key", "") ?: ""

    fun vlmKey(ctx: Context): String {
        val k = vlmKeyStored(ctx).trim()
        return if (k.isNotBlank()) k else BuildConfig.VLM_KEY
    }

    fun setVlmKey(ctx: Context, k: String) {
        sp(ctx).edit().putString("vlm_key", k.trim()).apply()
    }

    /** 只填到 /v1 这一级，App 自己补 /chat/completions */
    fun vlmBase(ctx: Context): String {
        val b = (sp(ctx).getString("vlm_base", "") ?: "").trim()
        return if (b.isNotBlank()) b else BuildConfig.VLM_BASE
    }

    fun setVlmBase(ctx: Context, u: String) {
        sp(ctx).edit().putString("vlm_base", u.trim()).apply()
    }

    fun vlmModel(ctx: Context): String {
        val m = (sp(ctx).getString("vlm_model", "") ?: "").trim()
        return if (m.isNotBlank()) m else BuildConfig.VLM_MODEL
    }

    fun setVlmModel(ctx: Context, m: String) {
        sp(ctx).edit().putString("vlm_model", m.trim()).apply()
    }

    /** 清空自填的 Key / 地址 / 模型名，全部回落到出厂内置（v3.32）。 */
    fun resetVlmBuiltIn(ctx: Context) {
        sp(ctx).edit()
            .remove("vlm_key").remove("vlm_base").remove("vlm_model")
            .apply()
    }

    fun skin(ctx: Context): Int = sp(ctx).getInt("skin", 0)

    fun setSkin(ctx: Context, s: Int) {
        sp(ctx).edit().putInt("skin", s).apply()
    }

    // 例句难度档：普通 / 四级 / 六级（默认四级）
    fun sentenceLevel(ctx: Context): Int =
        sp(ctx).getInt("sentence_level", SentenceGenerator.LEVEL_CET4)

    fun setSentenceLevel(ctx: Context, lv: Int) {
        sp(ctx).edit().putInt("sentence_level", lv).apply()
    }

    // 短文难度档：普通 / 四级 / 六级（默认四级），记住上次选择
    fun essayLevel(ctx: Context): Int = sp(ctx).getInt("essay_level", EssayGenerator.LEVEL_CET4)

    fun setEssayLevel(ctx: Context, lv: Int) {
        sp(ctx).edit().putInt("essay_level", lv).apply()
    }

    fun tipDay(ctx: Context): String = sp(ctx).getString("tip_day", "") ?: ""

    fun setTipDay(ctx: Context, day: String) {
        sp(ctx).edit().putString("tip_day", day).apply()
    }

    // 易混淆词缓存（按天）
    fun confuseCache(ctx: Context, day: String): String =
        sp(ctx).getString("confuse_" + day, "") ?: ""

    fun setConfuseCache(ctx: Context, day: String, json: String) {
        sp(ctx).edit().putString("confuse_" + day, json).apply()
    }

    // 宠物每天聊天条数（防止一直聊烧 token）
    fun petChatCount(ctx: Context): Int {
        val s = sp(ctx)
        if (s.getString("chat_day", "") != WordStore.todayKey()) return 0
        return s.getInt("chat_count", 0)
    }

    fun incPetChat(ctx: Context) {
        sp(ctx).edit()
            .putString("chat_day", WordStore.todayKey())
            .putInt("chat_count", petChatCount(ctx) + 1)
            .apply()
    }

    // 上次同步成功的设备地址
    fun lanIp(ctx: Context): String = sp(ctx).getString("lan_ip", "") ?: ""

    fun setLanIp(ctx: Context, ip: String) {
        sp(ctx).edit().putString("lan_ip", ip.trim()).apply()
    }

    // 每个词的近义词缓存（同一个词只花一次 token）；v2：条目带中文释义，旧缓存用 syn2_ 键隔离
    fun synonym(ctx: Context, word: String): String =
        sp(ctx).getString("syn2_" + word.lowercase(), "") ?: ""

    fun setSynonym(ctx: Context, word: String, v: String) {
        sp(ctx).edit().putString("syn2_" + word.lowercase(), v).apply()
    }

    // 每个词的派生词缓存（同上，只查一次）
    fun derive(ctx: Context, word: String): String =
        sp(ctx).getString("der_" + word.lowercase(), "") ?: ""

    fun setDerive(ctx: Context, word: String, v: String) {
        sp(ctx).edit().putString("der_" + word.lowercase(), v).apply()
    }

    // 阅读套题：难度（四级/六级）与题型（长篇/仔细/都要），记住上次选择
    fun examLevel(ctx: Context): Int = sp(ctx).getInt("exam_level", ExamGen.LV4)

    fun setExamLevel(ctx: Context, lv: Int) {
        sp(ctx).edit().putInt("exam_level", lv).apply()
    }

    fun examType(ctx: Context): Int = sp(ctx).getInt("exam_type", ExamGen.TYPE_BOTH)

    fun setExamType(ctx: Context, t: Int) {
        sp(ctx).edit().putInt("exam_type", t).apply()
    }

    // 不背单词侧的学习进度（屏幕抓取或手动填），只作参考
    fun extLearned(ctx: Context): Int = sp(ctx).getInt("ext_learned", 0)

    fun extDay(ctx: Context): String = sp(ctx).getString("ext_day", "") ?: ""

    fun extSrc(ctx: Context): String = sp(ctx).getString("ext_src", "") ?: ""

    fun setExt(ctx: Context, n: Int, day: String, src: String) {
        sp(ctx).edit().putInt("ext_learned", n).putString("ext_day", day).putString("ext_src", src).apply()
    }

    // ---------- 云存储（自建文件服务）----------
    // 默认开启：用户要的就是「内容进服务器」，本地只作离线兜底
    fun cloudEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("cloud_on", true)

    fun setCloudEnabled(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("cloud_on", on).apply()
    }

    fun cloudBase(ctx: Context): String =
        sp(ctx).getString("cloud_base", "http://100.108.56.119:8080") ?: "http://100.108.56.119:8080"

    fun setCloudBase(ctx: Context, v: String) {
        sp(ctx).edit().putString("cloud_base", v.trim()).apply()
    }

    fun cloudKey(ctx: Context): String =
        sp(ctx).getString("cloud_key", "sk_E0cuTmoFYtJXKM5FPYh9jc5P4UQijc4d")
            ?: "sk_E0cuTmoFYtJXKM5FPYh9jc5P4UQijc4d"

    fun setCloudKey(ctx: Context, v: String) {
        sp(ctx).edit().putString("cloud_key", v.trim()).apply()
    }

    fun cloudPrefix(ctx: Context): String =
        sp(ctx).getString("cloud_prefix", CloudStore.DEFAULT_PREFIX) ?: CloudStore.DEFAULT_PREFIX

    fun setCloudPrefix(ctx: Context, v: String) {
        sp(ctx).edit().putString("cloud_prefix", v.trim()).apply()
    }

    fun cloudDirty(ctx: Context, name: String): Boolean =
        sp(ctx).getBoolean("cloud_dirty_" + name, false)

    fun setCloudDirty(ctx: Context, name: String, dirty: Boolean) {
        sp(ctx).edit().putBoolean("cloud_dirty_" + name, dirty).apply()
    }

    fun cloudLastSync(ctx: Context): Long = sp(ctx).getLong("cloud_last_sync", 0L)

    fun setCloudLastSync(ctx: Context, t: Long) {
        sp(ctx).edit().putLong("cloud_last_sync", t).apply()
    }

    fun cloudLastPull(ctx: Context): Long = sp(ctx).getLong("cloud_last_pull", 0L)

    fun setCloudLastPull(ctx: Context, t: Long) {
        sp(ctx).edit().putLong("cloud_last_pull", t).apply()
    }

    // ---------- 单词本独立页（v3.23）----------
    fun wordBookRange(ctx: Context): Int = sp(ctx).getInt("wb_range", 0)

    fun setWordBookRange(ctx: Context, v: Int) {
        sp(ctx).edit().putInt("wb_range", v).apply()
    }

    fun wordBookGrouped(ctx: Context): Boolean = sp(ctx).getBoolean("wb_grouped", true)

    fun setWordBookGrouped(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("wb_grouped", on).apply()
    }

    // ---------- 单词本导入（v3.4）----------
    // 记上次导入的日期与词表，供「撤销上次导入」用；最多留 5000 个词，避免 prefs 过大
    fun lastImportDay(ctx: Context): String = sp(ctx).getString("imp_day", "") ?: ""

    fun lastImportWords(ctx: Context): List<String> {
        val s = sp(ctx).getString("imp_words", "") ?: ""
        if (s.isBlank()) return emptyList()
        return s.split('\n').filter { it.isNotBlank() }
    }

    fun lastImportTime(ctx: Context): Long = sp(ctx).getLong("imp_time", 0L)

    fun setLastImport(ctx: Context, day: String, words: List<String>) {
        val keep = if (words.size > 5000) words.subList(0, 5000) else words
        sp(ctx).edit()
            .putString("imp_day", day)
            .putString("imp_words", keep.joinToString("\n"))
            .putLong("imp_time", System.currentTimeMillis())
            .apply()
    }

    fun clearLastImport(ctx: Context) {
        sp(ctx).edit().remove("imp_day").remove("imp_words").remove("imp_time").apply()
    }

    // ---------- 网页生词本同步（v3.26）----------
    // Cookie 只存本机私有目录，不进备份（换机后重新登录网页复制即可）。
    fun bbdcCookie(ctx: Context): String = sp(ctx).getString("bbdc_cookie", "") ?: ""

    fun setBbdcCookie(ctx: Context, v: String) {
        sp(ctx).edit().putString("bbdc_cookie", v.trim()).apply()
    }

    /** 上次网页生词本同步成功的时刻，进页面自动同步据此节流（10 分钟） */
    fun bbdcLastSync(ctx: Context): Long = sp(ctx).getLong("bbdc_last_sync", 0L)

    fun setBbdcLastSync(ctx: Context, t: Long) {
        sp(ctx).edit().putLong("bbdc_last_sync", t).apply()
    }

    // ---------- 收藏抓取（v3.5）----------
    // 在「不背单词」里点收藏，是否把这个词也记进错词本。默认开
    fun favCapture(ctx: Context): Boolean = sp(ctx).getBoolean("fav_capture", true)

    fun setFavCapture(ctx: Context, on: Boolean) {
        sp(ctx).edit().putBoolean("fav_capture", on).apply()
    }

    fun cloudLastError(ctx: Context): String = sp(ctx).getString("cloud_last_err", "") ?: ""

    // ---------- 上传失败退避（v3.7.1）----------
    // 之前只要发现脏文件就立刻重试，服务器连不上时每次开 App 都要白等 8 秒连接超时。
    // 现在记「上次失败时间 + 连续失败次数」，退避 5 分钟起、翻倍、封顶 30 分钟；
    // 手动点同步不受限制。
    fun cloudFailAt(ctx: Context): Long = sp(ctx).getLong("cloud_fail_at", 0L)

    fun cloudFailN(ctx: Context): Int = sp(ctx).getInt("cloud_fail_n", 0)

    fun noteCloudFail(ctx: Context) {
        sp(ctx).edit()
            .putLong("cloud_fail_at", System.currentTimeMillis())
            .putInt("cloud_fail_n", cloudFailN(ctx) + 1)
            .apply()
    }

    fun resetCloudFail(ctx: Context) {
        sp(ctx).edit().putLong("cloud_fail_at", 0L).putInt("cloud_fail_n", 0).apply()
    }

    fun setCloudLastError(ctx: Context, v: String) {
        sp(ctx).edit().putString("cloud_last_err", v).apply()
    }

    // ---------- 语境辨义（v3.6，v3.7 起不落盘）----------
    // v3.6 曾把当天题目缓存在 sense_<day> 里；v3.7 按用户要求改成「按次」：
    // 每次练都是一批新题，题目只活在一次练习里，退出即弃，除非用户主动清，不会越攒越多。
    /** 累计题量 X 与答对数 Y（返回 Pair(题量, 答对)） */
    fun senseTotal(ctx: Context): Int = sp(ctx).getInt("sense_total", 0)

    fun senseCorrect(ctx: Context): Int = sp(ctx).getInt("sense_correct", 0)

    fun addSenseStat(ctx: Context, total: Int, correct: Int) {
        sp(ctx).edit()
            .putInt("sense_total", senseTotal(ctx) + total)
            .putInt("sense_correct", senseCorrect(ctx) + correct)
            .apply()
    }

    // ---------- 临时数据（v3.7）----------
    // 生成类缓存的键前缀：近义词 syn2_、派生词 der_、易混词 confuse_、旧辨义 sense_
    private val TEMP_PREFIXES = arrayOf("syn2_", "der_", "confuse_", "sense_")

    fun isTempKey(k: String): Boolean = TEMP_PREFIXES.any { k.startsWith(it) }

    /**
     * 「本地已清理」标记（v3.7）：某项临时数据被用户清掉后置 true。
     * 作用是两件事：①启动时不再自动把它从云端拉回来（否则清了个寂寞）；
     * ②之后又生成新内容时，上传前先把云端那份并进本地，避免小文件把云端大全集覆盖掉。
     * 用户手动点「从云端拉回」后清掉这个标记。
     */
    fun cloudCleared(ctx: Context, name: String): Boolean = sp(ctx).getBoolean("cloud_cleared_" + name, false)

    fun setCloudCleared(ctx: Context, name: String, v: Boolean) {
        sp(ctx).edit().putBoolean("cloud_cleared_" + name, v).apply()
    }

    fun tempKeyCount(ctx: Context): Int = sp(ctx).all.keys.count { isTempKey(it) }

    /** 清掉所有生成类缓存键，返回清掉的条数 */
    fun clearTempKeys(ctx: Context): Int {
        val s = sp(ctx)
        val toRemove = s.all.keys.filter { isTempKey(it) }
        if (toRemove.isEmpty()) return 0
        val e = s.edit()
        for (k in toRemove) e.remove(k)
        e.apply()
        return toRemove.size
    }

    // ---------- 监听健康（v3.19）----------
    // 只做诊断用，不进备份：换机之后旧的断开/休眠时间没有参考价值。
    fun svcBoundAt(ctx: Context): Long = sp(ctx).getLong("svc_bound_at", 0L)

    fun setSvcBoundAt(ctx: Context, t: Long) {
        sp(ctx).edit().putLong("svc_bound_at", t).apply()
    }

    fun svcUnbindAt(ctx: Context): Long = sp(ctx).getLong("svc_unbind_at", 0L)

    fun svcUnbindReason(ctx: Context): String = sp(ctx).getString("svc_unbind_reason", "") ?: ""

    fun setSvcUnbind(ctx: Context, at: Long, reason: String) {
        sp(ctx).edit().putLong("svc_unbind_at", at).putString("svc_unbind_reason", reason).apply()
    }

    fun clearSvcUnbind(ctx: Context) {
        sp(ctx).edit().putLong("svc_unbind_at", 0L).putString("svc_unbind_reason", "").apply()
    }

    /** 最近一次主线程停顿（休眠 / 被冻结）的时刻，墙钟毫秒 */
    fun svcSleepAt(ctx: Context): Long = sp(ctx).getLong("svc_sleep_at", 0L)

    /** 那次停顿多久，毫秒；kind = "sleep"（设备真休眠）/ "freeze"（进程被冻结） */
    fun svcSleepMs(ctx: Context): Long = sp(ctx).getLong("svc_sleep_ms", 0L)

    fun svcSleepKind(ctx: Context): String = sp(ctx).getString("svc_sleep_kind", "") ?: ""

    fun setSvcSleep(ctx: Context, at: Long, ms: Long, kind: String) {
        sp(ctx).edit()
            .putLong("svc_sleep_at", at)
            .putLong("svc_sleep_ms", ms)
            .putString("svc_sleep_kind", kind)
            .apply()
    }

    // ---------- 备份导出/导入（v3.10）----------
    // 外观背景、AI 服务商与各 Key、云存储配置、偏好档位都进备份；
    // 临时缓存（syn2_/der_/confuse_/sense_）、云脏标记/退避状态、撤销导入记录不导。
    fun exportSettings(ctx: Context): JSONObject {
        val o = JSONObject()
        o.put("skin", skin(ctx))
        o.put("sentenceLevel", sentenceLevel(ctx))
        o.put("essayLevel", essayLevel(ctx))
        o.put("examLevel", examLevel(ctx))
        o.put("examType", examType(ctx))

        o.put("provider", provider(ctx))
        o.put("apiKey", apiKey(ctx))
        o.put("hunyuanKey", hunyuanKey(ctx))
        o.put("hunyuanModel", hunyuanModel(ctx))
        o.put("customKey", customKey(ctx))
        o.put("customBase", customBase(ctx))
        o.put("customModel", customModel(ctx))
        o.put("autoFallback", autoFallback(ctx))

        o.put("vlmOn", vlmOn(ctx))
        o.put("vlmKey", vlmKeyStored(ctx))
        o.put("vlmBase", vlmBase(ctx))
        o.put("vlmModel", vlmModel(ctx))

        o.put("cloudOn", cloudEnabled(ctx))
        o.put("cloudBase", cloudBase(ctx))
        o.put("cloudKey", cloudKey(ctx))
        o.put("cloudPrefix", cloudPrefix(ctx))

        o.put("favCapture", favCapture(ctx))
        o.put("senseTotal", senseTotal(ctx))
        o.put("senseCorrect", senseCorrect(ctx))
        o.put("extLearned", extLearned(ctx))
        o.put("extDay", extDay(ctx))
        o.put("extSrc", extSrc(ctx))
        return o
    }

    /** 只合并备份里出现过的键；缺的键保留本机现状，不清空。 */
    fun importSettings(ctx: Context, o: JSONObject?) {
        if (o == null) return
        val e = sp(ctx).edit()
        fun putInt(key: String, target: String) {
            if (o.has(key)) e.putInt(target, o.optInt(key))
        }
        fun putStr(key: String, target: String) {
            if (o.has(key)) e.putString(target, o.optString(key, ""))
        }
        fun putBool(key: String, target: String) {
            if (o.has(key)) e.putBoolean(target, o.optBoolean(key))
        }

        putInt("skin", "skin")
        putInt("sentenceLevel", "sentence_level")
        putInt("essayLevel", "essay_level")
        putInt("examLevel", "exam_level")
        putInt("examType", "exam_type")

        putInt("provider", "ai_provider")
        putStr("apiKey", KEY_API)
        putStr("hunyuanKey", KEY_HUNYUAN)
        putStr("hunyuanModel", "hunyuan_model")
        putStr("customKey", "custom_key")
        putStr("customBase", "custom_base")
        putStr("customModel", "custom_model")
        putBool("autoFallback", "auto_fallback")

        putBool("vlmOn", "vlm_on")
        putStr("vlmKey", "vlm_key")
        putStr("vlmBase", "vlm_base")
        putStr("vlmModel", "vlm_model")

        putBool("cloudOn", "cloud_on")
        putStr("cloudBase", "cloud_base")
        putStr("cloudKey", "cloud_key")
        putStr("cloudPrefix", "cloud_prefix")

        // 单词本独立页（v3.23）：记得上次选的档位和分组方式
        putInt("wordBookRange", "wb_range")
        putBool("wordBookGrouped", "wb_grouped")

        putBool("favCapture", "fav_capture")
        putInt("senseTotal", "sense_total")
        putInt("senseCorrect", "sense_correct")
        putInt("extLearned", "ext_learned")
        putStr("extDay", "ext_day")
        putStr("extSrc", "ext_src")

        e.apply()
    }
}
