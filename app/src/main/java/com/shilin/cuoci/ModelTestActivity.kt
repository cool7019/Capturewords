package com.shilin.cuoci

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.Collections

/**
 * 模型连通性检测（v3.2）。
 *
 * 为什么要单独一页：TokenHub 一个 Key 挂 35 个聊天模型，官网上只写“已开通”，
 * 实际能不能用、快不快、返回不返回内容，只有真发一次请求才知道。
 * 这一页做的事就是：拉模型列表 → 每个都发一句话 → 把 ✅ 延迟 / ❌ 原因列出来 → 点一下换成当前模型。
 */
class ModelTestActivity : AppCompatActivity() {

    private lateinit var box: LinearLayout
    private lateinit var tvHead: TextView
    private lateinit var scroll: ScrollView
    private lateinit var btnRun: Button
    private lateinit var btnFastest: Button

    private val main = Handler(Looper.getMainLooper())
    private var running = false
    private val results = Collections.synchronizedList(ArrayList<Ai.Probe>())
    private var total = 0
    private var done = 0
    private var provider = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)

        provider = Prefs.provider(this)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(16), dp(12), dp(16), dp(10))

        tvHead = TextView(this)
        tvHead.setTextColor(SkinManager.textSub(this))
        tvHead.textSize = 13f
        tvHead.setLineSpacing(dp(4).toFloat(), 1f)
        root.addView(tvHead)

        scroll = ScrollView(this)
        val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f)
        lp.topMargin = dp(10)
        scroll.layoutParams = lp
        box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        scroll.addView(box)
        root.addView(scroll)

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        bar.setPadding(0, dp(10), 0, 0)

        btnRun = Button(this)
        btnRun.text = "开始检测"
        btnRun.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnRun.setOnClickListener { run() }

        btnFastest = Button(this)
        btnFastest.text = "用最快的"
        btnFastest.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        btnFastest.isEnabled = false
        btnFastest.setOnClickListener {
            val best = results.filter { it.ok }.minByOrNull { it.ms }
            if (best == null) {
                Toast.makeText(this, "还没有可用的模型", Toast.LENGTH_SHORT).show()
            } else {
                Ai.applyModel(this, provider, best.model)
                Toast.makeText(this, "已换成 " + best.model + "（" + best.ms + "ms）", Toast.LENGTH_LONG).show()
                finish()
            }
        }

        bar.addView(btnRun)
        bar.addView(btnFastest)
        root.addView(bar)

        setContentView(root)
        renderHead()
        main.post { run() }
    }

    private fun renderHead() {
        val name = Ai.label(provider)
        val keyTip = if (Ai.key(this).isBlank()) "（还没填 Key，先回上一页填）" else ""
        tvHead.text = name + " · 模型连通性检测" + keyTip + "\n" +
            "每个模型发一句「只回复两个字：可用」，能回话的算可用；思考型模型会多花几秒。" +
            "点任意一行可以把它设为当前模型，也可以用下面的「用最快的」。"
    }

    private fun run() {
        if (running) return
        if (Ai.key(this).isBlank()) {
            Toast.makeText(this, "先回上一页填 Key", Toast.LENGTH_LONG).show()
            return
        }
        running = true
        results.clear()
        done = 0
        total = 0
        box.removeAllViews()
        btnRun.isEnabled = false
        btnRun.text = "拉取模型列表…"
        btnFastest.isEnabled = false

        Thread {
            var list: List<String>
            var fallbackNote: String? = null
            try {
                list = Ai.listModels(this)
            } catch (e: Exception) {
                // 拉不到列表（站点没开 /models 接口、或网络问题）也照样能测：退到常用模型清单
                list = if (provider == Ai.PROVIDER_HUNYUAN) Ai.FALLBACK_MODELS else listOfNotNull(
                    Ai.model(this).takeIf { it.isNotBlank() }
                )
                fallbackNote = "拉取模型列表失败（" + (e.message ?: "请求失败") + "），先测这几个常用的"
            }
            if (list.isEmpty()) {
                main.post {
                    running = false
                    btnRun.isEnabled = true
                    btnRun.text = "开始检测"
                    addRow("这个 Key 下没有可用模型", false, 0, "")
                }
                return@Thread
            }
            total = list.size
            main.post {
                btnRun.text = "检测中 0 / $total"
                if (fallbackNote != null) addSection(fallbackNote)
                addSection("开始逐个试，共 " + total + " 个")
            }

            // 3 并发：并发太高容易被免费池限流，反而把能用的模型测成 429
            val threads = ArrayList<Thread>()
            val lock = Object()
            var idx = 0
            val workers = minOf(3, list.size)
            for (w in 0 until workers) {
                val t = Thread {
                    while (true) {
                        val m: String
                        synchronized(lock) {
                            if (idx >= list.size) return@Thread
                            m = list[idx++]
                        }
                        val p = Ai.probeOne(this, provider, m)
                        results.add(p)
                        main.post {
                            done++
                            btnRun.text = "检测中 " + done + " / " + total
                            addRow(p.model, p.ok, p.ms, p.note)
                        }
                    }
                }
                threads.add(t)
                t.start()
            }
            for (t in threads) t.join()

            main.post {
                running = false
                btnRun.isEnabled = true
                btnRun.text = "重新检测"
                val ok = results.count { it.ok }
                btnFastest.isEnabled = ok > 0
                // 结果重排：能用的按速度升序在前，不能用的在后
                box.removeAllViews()
                addSection("检测完成：可用 " + ok + " / " + results.size)
                val sorted = results.sortedWith(compareByDescending<Ai.Probe> { it.ok }.thenBy { it.ms })
                for (r in sorted) addRow(r.model, r.ok, r.ms, r.note)
                scroll.post { scroll.fullScroll(View.FOCUS_UP) }
            }
        }.start()
    }

    private fun addSection(t: String) {
        val tv = TextView(this)
        tv.text = t
        tv.textSize = 13f
        tv.setTextColor(SkinManager.textTertiary(this))
        tv.setPadding(0, dp(8), 0, dp(6))
        box.addView(tv)
    }

    private fun addRow(model: String, ok: Boolean, ms: Long, note: String) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(8), 0, dp(8))

        val tag = TextView(this)
        tag.text = if (ok) "✓" else "✕"
        tag.textSize = 16f
        tag.setTextColor(if (ok) 0xFF2E7D32.toInt() else 0xFFC62828.toInt())
        tag.width = dp(26)
        row.addView(tag)

        val mid = LinearLayout(this)
        mid.orientation = LinearLayout.VERTICAL
        mid.layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        val name = TextView(this)
        name.text = model
        name.textSize = 14f
        name.setTextColor(SkinManager.textMain(this))
        mid.addView(name)
        if (note.isNotEmpty()) {
            val sub = TextView(this)
            sub.text = if (ok) "回话：" + note else note
            sub.textSize = 11f
            sub.setTextColor(SkinManager.textTertiary(this))
            sub.maxLines = 2
            mid.addView(sub)
        }
        row.addView(mid)

        val lat = TextView(this)
        lat.text = if (ms > 0) ms.toString() + "ms" else ""
        lat.textSize = 12f
        lat.setTextColor(SkinManager.textSub(this))
        row.addView(lat)

        val line = View(this)
        line.setBackgroundColor(SkinManager.line(this))
        line.layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 1)

        val wrap = LinearLayout(this)
        wrap.orientation = LinearLayout.VERTICAL
        wrap.addView(row)
        wrap.addView(line)
        wrap.isClickable = true
        if (ok) {
            wrap.setOnClickListener {
                Ai.applyModel(this, provider, model)
                Toast.makeText(this, "已设为当前模型：" + model, Toast.LENGTH_LONG).show()
                finish()
            }
        }
        box.addView(wrap)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
