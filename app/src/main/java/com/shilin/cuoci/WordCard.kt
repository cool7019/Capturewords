package com.shilin.cuoci

import android.app.Dialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AlertDialog

object WordCard {

    /**
     * 词卡：单词 + 音标 + 释义 + 词形变化 + 发音 / 近义词 / 删除。
     */
    fun show(
        ctx: Context,
        rec: WordStore.Rec,
        onSpeak: (String) -> Unit,
        onDelete: (() -> Unit)? = null
    ) {
        // 本地词库兜底
        val bank = WordBank.lookup(rec.word)
        val phonetic = if (rec.phonetic.isNotEmpty()) rec.phonetic else (bank?.phonetic ?: "")
        val meaning = if (rec.meaning.isNotEmpty()) rec.meaning else (bank?.meaning ?: "")

        val sb = StringBuilder()
        if (phonetic.isNotEmpty()) sb.append(phonetic).append("\n")

        sb.append(if (meaning.isNotEmpty()) meaning else "（本地词库没有这个词，可在「我的」里一键补全）")

        // 词形变化（本地计算，不花 token）
        val a = WordForm.analyze(rec.word)
        if (a.base.isNotEmpty()) {
            sb.append("\n\n原型：").append(a.base)
        }
        if (a.forms.isNotEmpty()) {
            sb.append("\n词形：")
            sb.append(a.forms.joinToString("   ") { it.first + " " + it.second })
        }

        sb.append("\n\n记录：").append(rec.reason)
            .append(" · ").append(WordStore.timeText(rec.time))

        ReviewStore.init(ctx)
        val base = sb.toString()

        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_word, null)
        val bodyView = view.findViewById<TextView>(R.id.tvWordBody)
        fun renderBody() {
            val st = ReviewStore.state(rec.word)
            val status = when {
                st.mastered -> "已掌握"
                st.last == 0L -> "还没复习"
                else -> "复习中 · 第 " + st.stage + " 盒"
            }
            bodyView.text = base + "\n\n状态：" + status
        }
        renderBody()
        view.findViewById<TextView>(R.id.tvWordTitle).text = rec.word

        val dialog = AlertDialog.Builder(ctx).setView(view).create()

        view.findViewById<Button>(R.id.btnSpeak).setOnClickListener { onSpeak(rec.word) }
        view.findViewById<Button>(R.id.btnClose).setOnClickListener { dialog.dismiss() }
        view.findViewById<Button>(R.id.btnSyn).setOnClickListener {
            dialog.dismiss()
            showSynonyms(ctx, rec.word)
        }
        view.findViewById<Button>(R.id.btnDerive).setOnClickListener {
            dialog.dismiss()
            showDerives(ctx, rec.word)
        }
        view.findViewById<Button>(R.id.btnDeep).setOnClickListener {
            dialog.dismiss()
            showDeepCard(ctx, rec.word, meaning)
        }

        val btnMaster = view.findViewById<Button>(R.id.btnMaster)
        btnMaster.text = if (ReviewStore.isMastered(rec.word)) "取消已掌握" else "标为已掌握"
        btnMaster.setOnClickListener {
            val to = !ReviewStore.isMastered(rec.word)
            ReviewStore.setMastered(rec.word, to)
            btnMaster.text = if (to) "取消已掌握" else "标为已掌握"
            renderBody()
        }

        val del = view.findViewById<Button>(R.id.btnDelete)
        if (onDelete != null) {
            del.visibility = View.VISIBLE
            del.setOnClickListener {
                dialog.dismiss()
                AlertDialog.Builder(ctx)
                    .setTitle("删除「" + rec.word + "」？")
                    .setMessage("只从本 App 的记录里移除，不影响你在不背单词里的进度。")
                    .setPositiveButton("删除") { _, _ -> onDelete() }
                    .setNegativeButton("取消", null)
                    .show()
            }
        } else {
            del.visibility = View.GONE
        }

        dialog.show()
    }

    /** 精讲卡：有缓存秒开，没有才生成一张并存到 cards.json */
    private fun showDeepCard(ctx: Context, word: String, meaning: String) {
        val cached = DeepCard.cached(ctx, word)
        if (cached.isNotEmpty()) {
            showDeepDialog(ctx, word, cached, "本地缓存 · 这个词不再花 token", meaning)
            return
        }
        if (!Ai.available(ctx)) {
            AlertDialog.Builder(ctx)
                .setTitle("精讲卡")
                .setMessage("这个功能要用 AI 生成一次（生成后存本地，同一个词不再花 token）。\n先去设置里配置 AI（DeepSeek / 腾讯混元）吧。")
                .setPositiveButton("好", null)
                .show()
            return
        }
        val loading = AlertDialog.Builder(ctx)
            .setMessage("正在为「" + word + "」生成精讲卡…\n（拆解 + 记忆钩子 + 搭配 + 易错点 + 辨析，约 10 秒）")
            .setCancelable(false)
            .create()
        loading.show()
        Thread {
            var card = ""
            var err: String? = null
            try {
                card = DeepCard.generate(ctx, word, meaning)
            } catch (e: Exception) {
                err = e.message
            }
            Handler(Looper.getMainLooper()).post {
                try {
                    loading.dismiss()
                } catch (e: Exception) {
                }
                if (err != null) {
                    AlertDialog.Builder(ctx)
                        .setTitle("生成失败了")
                        .setMessage(err)
                        .setPositiveButton("知道了", null)
                        .show()
                } else {
                    showDeepDialog(ctx, word, card, "刚生成的，已存本地", meaning)
                }
            }
        }.start()
    }

    private fun showDeepDialog(ctx: Context, word: String, card: String, source: String, meaning: String) {
        val view = LayoutInflater.from(ctx).inflate(R.layout.dialog_deep, null)
        val dialog = AlertDialog.Builder(ctx).setView(view).create()
        view.findViewById<TextView>(R.id.tvDeepTitle).text = word
        view.findViewById<TextView>(R.id.tvDeepSource).text = source
        view.findViewById<TextView>(R.id.tvDeepBody).text = card

        val copy = view.findViewById<Button>(R.id.btnDeepCopy)
        copy.setOnClickListener {
            try {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                cm.setPrimaryClip(android.content.ClipData.newPlainText(word, card))
                android.widget.Toast.makeText(ctx, "已复制到剪贴板", android.widget.Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                android.widget.Toast.makeText(ctx, "复制失败：" + e.message, android.widget.Toast.LENGTH_LONG).show()
            }
        }

        val redo = view.findViewById<Button>(R.id.btnDeepRedo)
        redo.setOnClickListener {
            dialog.dismiss()
            AlertDialog.Builder(ctx)
                .setTitle("重新生成「" + word + "」的精讲卡？")
                .setMessage("会覆盖本地已存的那张，再花一次 token。")
                .setPositiveButton("重新生成") { _, _ -> regenDeep(ctx, word, meaning) }
                .setNegativeButton("算了", null)
                .show()
        }
        view.findViewById<Button>(R.id.btnDeepClose).setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private fun regenDeep(ctx: Context, word: String, meaning: String) {
        val loading = AlertDialog.Builder(ctx)
            .setMessage("正在重新生成「" + word + "」的精讲卡…")
            .setCancelable(false)
            .create()
        loading.show()
        Thread {
            var card = ""
            var err: String? = null
            try {
                card = DeepCard.generate(ctx, word, meaning, true)
            } catch (e: Exception) {
                err = e.message
            }
            Handler(Looper.getMainLooper()).post {
                try {
                    loading.dismiss()
                } catch (e: Exception) {
                }
                if (err != null) {
                    AlertDialog.Builder(ctx).setTitle("生成失败了").setMessage(err)
                        .setPositiveButton("知道了", null).show()
                } else {
                    showDeepDialog(ctx, word, card, "刚重新生成的，已存本地", meaning)
                }
            }
        }.start()
    }

    /** 查近义词：有缓存直接显示，没有才请求 AI（每个词只查一次） */
    private fun showSynonyms(ctx: Context, word: String) {
        val cached = Prefs.synonym(ctx, word)
        if (cached.isNotEmpty()) {
            showResult(ctx, word, cached.split("|").filter { it.isNotBlank() })
            return
        }

        if (!Ai.available(ctx)) {
            AlertDialog.Builder(ctx)
                .setTitle("近义词")
                .setMessage("这个功能需要用 AI 查一次（之后会记住，不再花钱）。\n先去设置里配置 AI（DeepSeek 或 腾讯混元）吧。")
                .setPositiveButton("好", null)
                .show()
            return
        }

        val loading = AlertDialog.Builder(ctx)
            .setMessage("正在查「" + word + "」的近义词…")
            .setCancelable(false)
            .create()
        loading.show()

        Thread {
            var list: List<String> = emptyList()
            var err: String? = null
            try {
                list = SynonymGen.get(ctx, word)
            } catch (e: Exception) {
                err = e.message
            }
            Handler(Looper.getMainLooper()).post {
                try {
                    loading.dismiss()
                } catch (e: Exception) {
                }
                if (err != null) {
                    AlertDialog.Builder(ctx)
                        .setTitle("查失败了")
                        .setMessage(err)
                        .setPositiveButton("知道了", null)
                        .show()
                } else if (list.isEmpty()) {
                    AlertDialog.Builder(ctx)
                        .setTitle(word)
                        .setMessage("没找到合适的同义词，换个词试试。")
                        .setPositiveButton("好", null)
                        .show()
                } else {
                    showResult(ctx, word, list)
                }
            }
        }.start()
    }

    private fun showResult(ctx: Context, word: String, list: List<String>) {
        val sb = StringBuilder()
        val itemRe = Regex("^([a-zA-Z][a-zA-Z'\\-]*(?:\\s+[a-zA-Z][a-zA-Z'\\-]*)?)\\s+(.*)$")
        for (w in list) {
            val m = itemRe.matchEntire(w)
            val head: String
            var gloss: String
            if (m != null) {
                head = m.groupValues[1].lowercase()
                gloss = m.groupValues[2].trim()
            } else {
                head = w.lowercase()
                gloss = ""
            }
            // AI 没给释义的条目，再查本地词库补；两边都没有就不硬凑
            if (gloss.isEmpty()) {
                val hit = WordBank.lookup(head)
                if (hit != null && hit.meaning.isNotEmpty()) gloss = hit.meaning
            }
            sb.append("· ").append(head)
            if (gloss.isNotEmpty()) sb.append("  ").append(gloss)
            sb.append("\n")
        }
        AlertDialog.Builder(ctx)
            .setTitle(word + " 的近义词")
            .setMessage(sb.toString().trim())
            .setPositiveButton("好", null)
            .show()
    }

    /** 派生词：本地导入的词库最先，其次是查过留下的缓存，都没有才花一次 token。 */
    private fun showDerives(ctx: Context, word: String) {
        val local = DeriveBank.lookup(ctx, word)
        if (local.isNotEmpty()) {
            showDeriveResult(ctx, word, local, "本地词库 · 没花 token")
            return
        }

        val cached = Prefs.derive(ctx, word)
        if (cached.isNotEmpty()) {
            showDeriveResult(ctx, word, cached.split("|").filter { it.isNotBlank() }, "以前查过的结果")
            return
        }

        if (!Ai.available(ctx)) {
            AlertDialog.Builder(ctx)
                .setTitle("派生词")
                .setMessage("本地词库里没有「" + word + "」。\n\n内置词表已覆盖四六级全部单词的派生词（7887 个），这个词不在里面，多半是它本身就没有常用派生。你可以在设置里导入自己的派生词表（免费、离线），或者配置 AI（DeepSeek / 腾讯混元）查一次（查过就记住，同一个词不再花钱）。")
                .setPositiveButton("好", null)
                .show()
            return
        }

        val loading = AlertDialog.Builder(ctx)
            .setMessage("正在查「" + word + "」的派生词…")
            .setCancelable(false)
            .create()
        loading.show()

        Thread {
            var list: List<String> = emptyList()
            var err: String? = null
            try {
                list = DeriveGen.get(ctx, word)
            } catch (e: Exception) {
                err = e.message
            }
            Handler(Looper.getMainLooper()).post {
                try {
                    loading.dismiss()
                } catch (e: Exception) {
                }
                if (err != null) {
                    AlertDialog.Builder(ctx)
                        .setTitle("查失败了")
                        .setMessage(err)
                        .setPositiveButton("知道了", null)
                        .show()
                } else if (list.isEmpty()) {
                    AlertDialog.Builder(ctx)
                        .setTitle(word)
                        .setMessage("这个模型没给出可用的派生词，检查一下 Key 或换个词。")
                        .setPositiveButton("好", null)
                        .show()
                } else {
                    showDeriveResult(ctx, word, list, "刚查的，已记住")
                }
            }
        }.start()
    }

    private fun showDeriveResult(ctx: Context, word: String, list: List<String>, source: String = "") {
        val sb = StringBuilder()
        for (line in list) sb.append("· ").append(line).append("\n")
        if (source.isNotEmpty()) sb.append("\n来源：").append(source)
        else sb.append("\n同词根不同词性，一起记比单独记牢。")
        AlertDialog.Builder(ctx)
            .setTitle(word + " 的派生词")
            .setMessage(sb.toString().trim())
            .setPositiveButton("好", null)
            .show()
    }
}
