package com.shilin.cuoci

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast

/**
 * 句子的两件事：
 * 1) 把英文/中文按句切开、逐句配对（点英文句弹出它的中文）——纯本地，不花钱；
 * 2) 点「拆这一句」调 AI 出拆骨卡（主谓宾 / 断句 / 修饰 / 逐段直译），结果本地缓存。
 */
object SentenceText {

    /**
     * 断句规则：
     *   英文：句末标点 + 空格 + 后面是大写字母/引号/小写（避免把 Mr.、e.g. 切碎）；
     *   中文：句号/感叹号/问号后面直接切（中文句号后面不会跟空格，也没有大小写可看）。
     * v2.9.1 修复：以前只按英文规则切，中文整段被当成“一句”，导致每句英文都对上整段译文。
     */
    private val CUT = Regex("(?<=[.!?])\\s+(?=[A-Z\"“（(a-z])|(?<=[。！？])\\s*")

    fun split(text: String): List<String> {
        val t = text.trim().replace("\r\n", "\n")
        if (t.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        for (line in t.split("\n")) {
            val s = line.trim()
            if (s.isEmpty()) continue
            for (piece in s.split(CUT)) {
                val p = piece.trim()
                if (p.isNotEmpty()) out.add(p)
            }
        }
        return out
    }

    /**
     * 逐句配对：中文句数 ≥ 英文句数时按顺序一一对应；
     * 中文没断句（整段一坨）时退化成“每句都显示整段译文”，不合逻辑但至少不丢内容。
     */
    fun pair(english: String, chinese: String): List<Pair<String, String>> {
        val en = split(english)
        val zh = split(chinese)
        if (en.isEmpty()) return emptyList()
        if (zh.isEmpty()) return en.map { Pair(it, "") }
        if (zh.size == en.size) return en.indices.map { Pair(en[it], zh[it]) }
        if (en.size == 1) return listOf(Pair(en[0], chinese.trim()))
        // 数量对不上：短的一方按比例就近取，宁可错位也不整段丢
        return en.indices.map { i ->
            val idx = (i.toFloat() / en.size * zh.size).toInt().coerceIn(0, zh.size - 1)
            Pair(en[i], zh[idx])
        }
    }

    /**
     * 渲染逐句对照列表（v2.9.1 改版）：
     *   - 顶部一个「英中对照 / 只看英文」切换，默认英中对照：每句英文下面紧跟它对应的中文，一一对齐；
     *   - 「只看英文」模式隐藏全部译文，点某句才浮出这句的中文（自测用）；
     *   - 选择记在本机，下次打开沿用。
     * @param words 需要整词加粗的错词，可为空
     * @param onBreak 长按某句时回调，用于弹拆骨卡；为 null 则不响应长按
     */
    fun renderRows(
        ctx: Context,
        box: LinearLayout,
        english: String,
        chinese: String,
        words: List<String>,
        onBreak: ((String) -> Unit)? = null
    ) {
        val rows = pair(english, chinese)
        if (rows.isEmpty()) return
        val hasZh = chinese.trim().isNotEmpty() && rows.any { it.second.isNotEmpty() }
        val showZh = !hasZh || bilingual(ctx)

        if (hasZh) box.addView(modeSwitch(ctx, box, english, chinese, words, onBreak, showZh))

        for ((i, row) in rows.withIndex()) {
            val en = TextView(ctx)
            en.text = if (words.isEmpty()) row.first else WordHighlight.build(row.first, words)
            en.textSize = 18f
            en.setTextColor(SkinManager.textMain(ctx))
            en.setLineSpacing(dp(ctx, 8).toFloat(), 1f)
            en.setPadding(0, dp(ctx, 7), 0, dp(ctx, if (showZh) 2 else 7))
            // 注意：这里不能设 textIsSelectable=true，可选文本会吃掉点击事件，
            // 导致“点句子看译文”失效；整篇复制走底部的「复制全文」。
            en.isClickable = true
            box.addView(en)

            // 中文行：左侧一道主色竖条，标明“这句译文属于上面那句英文”
            val zhWrap: LinearLayout? = if (hasZh) {
                val wrap = LinearLayout(ctx)
                wrap.orientation = LinearLayout.HORIZONTAL
                wrap.setPadding(0, 0, 0, dp(ctx, if (showZh) 10 else 2))
                val bar = View(ctx)
                bar.setBackgroundColor(SkinManager.brand(ctx))
                bar.layoutParams = LinearLayout.LayoutParams(dp(ctx, 3), LinearLayout.LayoutParams.MATCH_PARENT)
                wrap.addView(bar)
                val z = TextView(ctx)
                z.text = if (row.second.isEmpty()) "（这句模型没给对应译文）" else row.second
                z.textSize = 16f
                z.setTextColor(SkinManager.textSub(ctx))
                z.setLineSpacing(dp(ctx, 6).toFloat(), 1f)
                z.setPadding(dp(ctx, 10), dp(ctx, 2), 0, dp(ctx, 2))
                z.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                wrap.addView(z)
                wrap.visibility = if (showZh) View.VISIBLE else View.GONE
                box.addView(wrap)
                wrap
            } else {
                null
            }

            // 有译文：点句子开合译文；没译文：点句子直接拆骨
            en.setOnClickListener {
                if (zhWrap != null) {
                    val showing = zhWrap.visibility == View.VISIBLE
                    zhWrap.visibility = if (showing) View.GONE else View.VISIBLE
                    // 只看英文模式下点开译文时给英文一点浅色底，避免看了中文找不到对应句
                    en.setBackgroundColor(if (showing || showZh) 0x00000000 else tint(SkinManager.brand(ctx)))
                } else {
                    onBreak?.invoke(row.first)
                }
            }
            if (onBreak != null) {
                en.setOnLongClickListener {
                    onBreak(row.first)
                    true
                }
            }
            if (i < rows.size - 1) {
                val line = View(ctx)
                line.setBackgroundColor(SkinManager.line(ctx))
                val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(ctx, 1))
                line.layoutParams = lp
                box.addView(line)
            }
        }
    }

    private const val PREF_VIEW = "sentence_view"

    /** true = 英中对照（默认），false = 只看英文 */
    private fun bilingual(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREF_VIEW, Context.MODE_PRIVATE).getBoolean("bilingual", true)

    /** 顶部切换条：两个胶囊按钮，点哪个就按哪个模式重绘整块 */
    private fun modeSwitch(
        ctx: Context,
        box: LinearLayout,
        english: String,
        chinese: String,
        words: List<String>,
        onBreak: ((String) -> Unit)?,
        showZh: Boolean
    ): View {
        val row = LinearLayout(ctx)
        row.orientation = LinearLayout.HORIZONTAL
        row.setPadding(0, dp(ctx, 2), 0, dp(ctx, 8))
        row.gravity = Gravity.CENTER_VERTICAL

        fun chip(label: String, on: Boolean, pick: () -> Unit): TextView {
            val tv = TextView(ctx)
            tv.text = label
            tv.textSize = 13f
            tv.setTextColor(if (on) 0xFFFFFFFF.toInt() else SkinManager.textSub(ctx))
            tv.setBackgroundColor(if (on) SkinManager.brand(ctx) else SkinManager.line(ctx))
            tv.setPadding(dp(ctx, 12), dp(ctx, 5), dp(ctx, 12), dp(ctx, 5))
            tv.setOnClickListener { pick() }
            return tv
        }

        row.addView(chip("英中对照", showZh) {
            ctx.getSharedPreferences(PREF_VIEW, Context.MODE_PRIVATE).edit().putBoolean("bilingual", true).apply()
            box.removeAllViews(); renderRows(ctx, box, english, chinese, words, onBreak)
        })
        val gap = View(ctx)
        gap.layoutParams = LinearLayout.LayoutParams(dp(ctx, 8), 1)
        row.addView(gap)
        row.addView(chip("只看英文", !showZh) {
            ctx.getSharedPreferences(PREF_VIEW, Context.MODE_PRIVATE).edit().putBoolean("bilingual", false).apply()
            box.removeAllViews(); renderRows(ctx, box, english, chinese, words, onBreak)
        })
        return row
    }

    /** 提示条：告诉用户这一块能点、能长按。 */
    fun hint(ctx: Context, text: String): TextView {
        val tv = TextView(ctx)
        tv.text = text
        tv.textSize = 13f
        tv.setTextColor(SkinManager.textTertiary(ctx))
        tv.setPadding(0, dp(ctx, 2), 0, dp(ctx, 6))
        return tv
    }

    // ===== 拆骨卡 =====

    /** 有缓存直接弹卡，没有就先转圈再调 AI。 */
    fun showBreakdown(ctx: Context, sentence: String) {
        val cached = Breakdown.cached(ctx, sentence)
        if (cached.isNotEmpty()) {
            dialog(ctx, sentence, cached, "本地缓存 · 这句不再花 token")
            return
        }
        if (!Ai.available(ctx)) {
            AlertDialog.Builder(ctx)
                .setTitle("句子拆骨")
                .setMessage("拆骨要用 AI 拆一次（拆完存本地，同一句再看不再花 token）。\n先去设置里配置 AI（DeepSeek / 腾讯混元）吧。")
                .setPositiveButton("好", null)
                .show()
            return
        }
        val loading = AlertDialog.Builder(ctx)
            .setMessage("正在拆这句…\n（主干 / 断句 / 修饰 / 逐段直译，约 8 秒）")
            .setCancelable(false)
            .create()
        loading.show()
        Thread {
            var card = ""
            var err: String? = null
            try {
                card = Breakdown.generate(ctx, sentence)
            } catch (e: Exception) {
                err = e.message
            }
            Handler(Looper.getMainLooper()).post {
                try {
                    loading.dismiss()
                } catch (e: Exception) {
                }
                if (err != null) {
                    AlertDialog.Builder(ctx).setTitle("没拆出来").setMessage(err)
                        .setPositiveButton("知道了", null).show()
                } else {
                    dialog(ctx, sentence, card, "刚拆好的，已存本地")
                }
            }
        }.start()
    }

    private fun dialog(ctx: Context, sentence: String, card: String, source: String) {
        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_breakdown, null)
        val dialog = AlertDialog.Builder(ctx).setView(view).create()
        view.findViewById<TextView>(R.id.tvBreakTitle).text = "句子拆骨"
        view.findViewById<TextView>(R.id.tvBreakSource).text = source
        view.findViewById<TextView>(R.id.tvBreakBody).text = card

        view.findViewById<Button>(R.id.btnBreakCopy).setOnClickListener {
            try {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("breakdown", card))
                Toast.makeText(ctx, "已复制", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                Toast.makeText(ctx, "复制失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }
        view.findViewById<Button>(R.id.btnBreakRedo).setOnClickListener {
            dialog.dismiss()
            regen(ctx, sentence)
        }
        view.findViewById<Button>(R.id.btnBreakClose).setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun regen(ctx: Context, sentence: String) {
        val loading = AlertDialog.Builder(ctx)
            .setMessage("正在重新拆这句…")
            .setCancelable(false)
            .create()
        loading.show()
        Thread {
            var card = ""
            var err: String? = null
            try {
                card = Breakdown.generate(ctx, sentence, true)
            } catch (e: Exception) {
                err = e.message
            }
            Handler(Looper.getMainLooper()).post {
                try {
                    loading.dismiss()
                } catch (e: Exception) {
                }
                if (err != null) {
                    AlertDialog.Builder(ctx).setTitle("没拆出来").setMessage(err)
                        .setPositiveButton("知道了", null).show()
                } else {
                    dialog(ctx, sentence, card, "刚重新拆的，已覆盖本地旧卡")
                }
            }
        }.start()
    }

    private fun dp(ctx: Context, v: Int): Int =
        (v * ctx.resources.displayMetrics.density).toInt()

    /** 主色的 12% 透明度版本，用作“当前句”的浅底。 */
    private fun tint(c: Int): Int =
        android.graphics.Color.argb(
            30,
            android.graphics.Color.red(c),
            android.graphics.Color.green(c),
            android.graphics.Color.blue(c)
        )
}
