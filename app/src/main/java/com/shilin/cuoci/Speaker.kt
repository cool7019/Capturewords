package com.shilin.cuoci

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * 发音统一入口（v2.9.1）。
 *
 * 以前直接用系统 TextToSpeech，国产 ROM 上经常没有英文语音包，
 * 初始化“成功”但 speak 出去一点声音都没有，也没任何提示。
 *
 * 现在的顺序：
 *   1) 本地缓存 files/voice/<词>.mp3 有就直接放（离线、秒出）；
 *   2) 没缓存 → 联网取有道词典真人发音（dictvoice 接口，免 Key），存下来再放；
 *   3) 网络失败 → 退回系统 TTS，有英文语音包就能出声；
 *   4) 都不行 → Toast 说明原因，不再静默失败。
 */
object Speaker {

    private const val VOICE_DIR = "voice"
    private const val TAG = "cuoci"

    private var appCtx: Context? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var player: MediaPlayer? = null
    private val main = Handler(Looper.getMainLooper())

    fun speak(ctx: Context, text: String) {
        val w = text.trim()
        if (w.isEmpty()) return
        appCtx = ctx.applicationContext
        stop()
        val cached = fileFor(w)
        if (cached.exists() && cached.length() > 0) {
            play(cached)
            return
        }
        Toast.makeText(ctx, "正在取发音…", Toast.LENGTH_SHORT).show()
        Thread {
            var ok = false
            try {
                ok = download(w, cached)
            } catch (e: Exception) {
                ok = false
            }
            val got = ok && cached.exists() && cached.length() > 0
            main.post {
                if (got) play(cached) else speakByTts(ctx, w)
            }
        }.start()
    }

    fun stop() {
        try { player?.stop() } catch (e: Exception) {}
        try { player?.release() } catch (e: Exception) {}
        player = null
        try { tts?.stop() } catch (e: Exception) {}
    }

    // ---------- 在线真人发音 ----------

    private fun fileFor(w: String): File {
        val safe = w.lowercase(Locale.US).replace(Regex("[^a-z0-9' -]"), "_").replace(' ', '_')
        val dir = File(appCtx!!.filesDir, VOICE_DIR)
        if (!dir.exists()) dir.mkdirs()
        return File(dir, safe + ".mp3")
    }

    /** 有道词典发音接口：type=2 美音，1 英音。免 Key，国内直连。 */
    private fun download(w: String, to: File): Boolean {
        val url = URL("https://dict.youdao.com/dictvoice?audio=" + java.net.URLEncoder.encode(w, "UTF-8") + "&type=2")
        val conn = url.openConnection() as HttpURLConnection
        conn.connectTimeout = 6000
        conn.readTimeout = 8000
        conn.instanceFollowRedirects = true
        conn.setRequestProperty("User-Agent", "Mozilla/5.0")
        try {
            if (conn.responseCode != 200) return false
            val len = conn.contentLengthLong
            if (len in 1..200) return false   // 太小多半是错误页
            conn.inputStream.use { input ->
                val tmp = File(to.parentFile, to.name + ".part")
                tmp.outputStream().use { out -> input.copyTo(out) }
                if (tmp.length() < 300) { tmp.delete(); return false }
                if (to.exists()) to.delete()
                if (!tmp.renameTo(to)) { tmp.delete(); return false }
            }
            return true
        } finally {
            conn.disconnect()
        }
    }

    private fun play(f: File) {
        try {
            val mp = MediaPlayer()
            mp.setDataSource(f.absolutePath)
            mp.setOnCompletionListener { it.release(); if (player === it) player = null }
            mp.setOnErrorListener { p, _, _ -> p.release(); if (player === p) player = null; true }
            mp.prepare()
            mp.start()
            player = mp
        } catch (e: Exception) {
            Toast.makeText(appCtx, "播放失败：" + e.message, Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- 系统 TTS 兜底 ----------

    private fun ensureTts(ctx: Context, onReady: (Boolean) -> Unit) {
        if (tts != null) {
            onReady(ttsReady)
            return
        }
        tts = TextToSpeech(ctx.applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                val r = tts!!.setLanguage(Locale.US)
                // MISSING_DATA / NOT_SUPPORTED：引擎在，但没有英文语音包
                ttsReady = r != TextToSpeech.LANG_MISSING_DATA && r != TextToSpeech.LANG_NOT_SUPPORTED
            }
            main.post { onReady(ttsReady) }
        }
    }

    private fun speakByTts(ctx: Context, w: String) {
        ensureTts(ctx) { ready ->
            if (ready && tts != null) {
                val r = tts!!.speak(w, TextToSpeech.QUEUE_FLUSH, null, TAG)
                if (r == TextToSpeech.ERROR) {
                    Toast.makeText(ctx, "系统发音引擎报错，请检查手机的「文字转语音」设置", Toast.LENGTH_LONG).show()
                }
            } else {
                Toast.makeText(
                    ctx,
                    "没取到发音：联网失败，且手机没有英文语音包。\n" +
                        "连上网再点一次即可（同一个词只会下载一次）。",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }
}
