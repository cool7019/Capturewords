package com.shilin.cuoci

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

class SettingsActivity : AppCompatActivity() {

    private lateinit var tvDerive: TextView
    private lateinit var tvService: TextView

    private lateinit var etKey: EditText
    private lateinit var etModel: EditText
    private lateinit var etBaseUrl: EditText
    private lateinit var rbDeepSeek: RadioButton
    private lateinit var rbHunyuan: RadioButton
    private lateinit var rbCustom: RadioButton
    private lateinit var rowModel: LinearLayout
    private lateinit var rowBase: LinearLayout
    private lateinit var btnFetchModel: Button
    private lateinit var tvKeyLabel: TextView
    private lateinit var tvKeyTip: TextView
    private lateinit var tvAiState: TextView
    private lateinit var rgProvider: RadioGroup
    private lateinit var cbFallback: CheckBox
    private lateinit var btnScanModels: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this, true)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        title = "设置"

        tvService = findViewById(R.id.tvServiceState)
        tvDerive = findViewById(R.id.tvDeriveState)

        DeriveBank.init(this)
        updateDeriveState()

        findViewById<Button>(R.id.btnImportDerive).setOnClickListener {
            val i = Intent(Intent.ACTION_OPEN_DOCUMENT)
            i.addCategory(Intent.CATEGORY_OPENABLE)
            i.type = "*/*"
            try {
                startActivityForResult(i, REQ_DERIVE)
            } catch (e: Exception) {
                Toast.makeText(this, "打不开文件选择器：" + e.message, Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btnDeriveHelp).setOnClickListener { showDeriveHelp() }

        findViewById<Button>(R.id.btnImportWords).setOnClickListener {
            startActivity(Intent(this, ImportWordsActivity::class.java))
        }

        val swFav = findViewById<android.widget.Switch>(R.id.swFavCapture)
        swFav.isChecked = Prefs.favCapture(this)
        swFav.setOnCheckedChangeListener { _, on ->
            Prefs.setFavCapture(this, on)
            android.widget.Toast.makeText(
                this,
                if (on) "开着：点收藏就会记进错词本" else "已关：点收藏不再记词",
                android.widget.Toast.LENGTH_SHORT
            ).show()
        }

        findViewById<Button>(R.id.btnClearDerive).setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("清空本地派生词库？")
                .setMessage("只删你自己导入的词表，内置词表、错词记录、复习进度都不受影响。")
                .setPositiveButton("清空") { _, _ ->
                    DeriveBank.clear(this)
                    updateDeriveState()
                    Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("取消", null)
                .show()
        }

        PetStore.init(this)
        PetMemory.init(this)

        val etPetName = findViewById<EditText>(R.id.etPetName)
        etPetName.setText(PetStore.petName())

        findViewById<Button>(R.id.btnSavePetName).setOnClickListener {
            PetStore.setPetName(etPetName.text.toString())
            Toast.makeText(this, "名字已保存", Toast.LENGTH_SHORT).show()
        }

        findViewById<Button>(R.id.btnResetPet).setOnClickListener { confirmResetPet() }

        setupAi()
        renderServiceState()

        findViewById<Button>(R.id.btnOpenA11y).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                Toast.makeText(this, "找到「错词捕手」并打开开关", Toast.LENGTH_LONG).show()
            } catch (e: Exception) {
                Toast.makeText(this, "跳转失败：" + e.message, Toast.LENGTH_LONG).show()
            }
        }

        findViewById<Button>(R.id.btnDebug).setOnClickListener {
            startActivity(Intent(this, DebugActivity::class.java))
        }
    }

    // ---------- AI 服务商（DeepSeek / 腾讯混元） ----------

    private fun setupAi() {
        etKey = findViewById(R.id.etApiKey)
        etModel = findViewById(R.id.etModel)
        etBaseUrl = findViewById(R.id.etBaseUrl)
        rbDeepSeek = findViewById(R.id.rbDeepSeek)
        rbHunyuan = findViewById(R.id.rbHunyuan)
        rbCustom = findViewById(R.id.rbCustom)
        rowModel = findViewById(R.id.rowModel)
        rowBase = findViewById(R.id.rowBase)
        btnFetchModel = findViewById(R.id.btnFetchModel)
        tvKeyLabel = findViewById(R.id.tvKeyLabel)
        tvKeyTip = findViewById(R.id.tvKeyTip)
        tvAiState = findViewById(R.id.tvAiState)
        rgProvider = findViewById(R.id.rgProvider)
        cbFallback = findViewById(R.id.cbFallback)
        btnScanModels = findViewById(R.id.btnScanModels)
        btnScanModels.setOnClickListener {
            persistCurrent(true)
            startActivity(Intent(this, ModelTestActivity::class.java))
        }

        cbFallback.isChecked = Prefs.autoFallback(this)
        cbFallback.setOnCheckedChangeListener { _, on ->
            Prefs.setAutoFallback(this, on)
            renderState()
        }

        bindCloud()
        bindVlm()

        loadProvider(Prefs.provider(this))

        rgProvider.setOnCheckedChangeListener { _, checkedId ->
            if (checkedId == -1) return@setOnCheckedChangeListener
            val target = when (checkedId) {
                R.id.rbHunyuan -> Ai.PROVIDER_HUNYUAN
                R.id.rbCustom -> Ai.PROVIDER_CUSTOM
                else -> Ai.PROVIDER_DEEPSEEK
            }
            if (target == Prefs.provider(this)) return@setOnCheckedChangeListener
            // 切走之前，把当前这家的输入先存下来，免得丢 Key
            persistCurrent(false)
            Prefs.setProvider(this, target)
            loadProvider(target)
        }

        // 拉取模型名：GET {base}/v1/models，把结果列出来让用户点选，比自己手抄省事
        btnFetchModel.setOnClickListener {
            val k = etKey.text.toString().trim()
            if (k.isEmpty()) {
                Toast.makeText(this, "先填 Key 再拉取", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            persistCurrent(true)
            btnFetchModel.isEnabled = false
            btnFetchModel.text = "拉取中…"
            Thread {
                var list: List<String>? = null
                var err: String? = null
                try {
                    list = Ai.listModels(this)
                } catch (e: Exception) {
                    err = e.message ?: "未知错误"
                }
                val got = list
                runOnUiThread {
                    btnFetchModel.isEnabled = true
                    btnFetchModel.text = "拉取模型名"
                    if (err != null) {
                        AlertDialog.Builder(this).setTitle("拉取失败").setMessage(err)
                            .setPositiveButton("好", null).show()
                    } else if (got.isNullOrEmpty()) {
                        Toast.makeText(this, "这个接口没返回任何模型", Toast.LENGTH_LONG).show()
                    } else {
                        val shown = got.take(120).toTypedArray()
                        val title = if (Prefs.provider(this) == Ai.PROVIDER_HUNYUAN)
                            "选一个模型（聊天类共 " + got.size + " 个，推荐在前）"
                        else
                            "选一个模型（共 " + got.size + " 个）"
                        AlertDialog.Builder(this)
                            .setTitle(title)
                            .setItems(shown) { _, i ->
                                etModel.setText(shown[i])
                                persistCurrent(true)
                                Toast.makeText(this, "已选 " + shown[i], Toast.LENGTH_SHORT).show()
                            }
                            .setNegativeButton("取消", null)
                            .show()
                    }
                }
            }.start()
        }

        findViewById<Button>(R.id.btnSave).setOnClickListener {
            if (etKey.text.toString().trim().isEmpty()) {
                Toast.makeText(this, "Key 不能为空", Toast.LENGTH_SHORT).show()
            } else if (Prefs.provider(this) == Ai.PROVIDER_DEEPSEEK &&
                !etKey.text.toString().trim().startsWith("sk-")
            ) {
                persistCurrent(true)
                Toast.makeText(this, "已保存（注意：DeepSeek 的 Key 一般以 sk- 开头）", Toast.LENGTH_LONG).show()
            } else {
                persistCurrent(true)
                Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<Button>(R.id.btnTest).setOnClickListener { testConnection() }
    }

    /** 把输入框里的 Key / 模型名写进当前服务商 */
    private fun persistCurrent(allowEmpty: Boolean) {
        val k = etKey.text.toString().trim()
        if (!allowEmpty && k.isEmpty()) return
        when (Prefs.provider(this)) {
            Ai.PROVIDER_HUNYUAN -> {
                Prefs.setHunyuanKey(this, k)
                val m = etModel.text.toString().trim()
                Prefs.setHunyuanModel(this, if (m.isEmpty()) Ai.HY_MODEL_DEFAULT else m)
            }
            Ai.PROVIDER_CUSTOM -> {
                Prefs.setCustomKey(this, k)
                Prefs.setCustomBase(this, etBaseUrl.text.toString().trim())
                val m = etModel.text.toString().trim()
                Prefs.setCustomModel(this, if (m.isEmpty()) Ai.CUSTOM_MODEL_DEFAULT else m)
            }
            else -> Prefs.setApiKey(this, k)
        }
        renderState()
    }

    private fun loadProvider(p: Int) {
        val isHy = p == Ai.PROVIDER_HUNYUAN
        val isCustom = p == Ai.PROVIDER_CUSTOM
        rbDeepSeek.isChecked = !isHy && !isCustom
        rbHunyuan.isChecked = isHy
        rbCustom.isChecked = isCustom
        rowModel.visibility = if (isHy || isCustom) View.VISIBLE else View.GONE
        rowBase.visibility = if (isCustom) View.VISIBLE else View.GONE
        // 混元 / 自定义都能拉模型名（TokenHub 一个 Key 挂着上百个模型，手抄模型名不现实）
        btnFetchModel.visibility = if (isHy || isCustom) View.VISIBLE else View.GONE
        btnScanModels.visibility = if (isHy || isCustom) View.VISIBLE else View.GONE

        when {
            isHy -> {
                tvKeyLabel.text = "腾讯混元 / TokenHub API Key"
                tvKeyTip.text = "TokenHub（tokenhub.tencentmaas.com）一个 Key 下面挂着上百个模型：hy4、hy3、glm-5.x、DeepSeek、Kimi、MiniMax、Step 等，" +
                    "点「拉取模型名」可以直接把能对话的模型列出来点选，不同模型的价格和水平差很多，按需换。" +
                    "hy4 / hy3 会自动关掉「深度思考」（否则短任务会被思考吃光、返回空内容）；glm / minimax / step / kimi 这类模型不能带这个参数，App 会自动区分。" +
                    "选思考型模型（如 glm-5.x）时生成会先思考、慢几秒且更费 token，日常建议 hy4 或 deepseek 系。"
                etKey.hint = "混元 / TokenHub 的 API Key"
                etKey.setText(Prefs.hunyuanKey(this))
                etModel.hint = "hy4-flash"
                etModel.setText(Prefs.hunyuanModel(this))
                etBaseUrl.setText("")
            }
            isCustom -> {
                tvKeyLabel.text = "第三方 / 自建接口 API Key"
                tvKeyTip.text = "任何 OpenAI 兼容的接口都行：中转站、one-api / new-api 自建网关、llama.cpp、Ollama、各类开源聚合站。" +
                    "接口地址填到 /v1 这一级（如 https://你的域名/v1），App 自己补 /chat/completions；" +
                    "不确定模型名就点「拉取模型名」，直接从接口拿列表点选。Key 只存在本机。"
                etKey.hint = "sk-..."
                etKey.setText(Prefs.customKey(this))
                // 首次进来给一个能直接用的默认地址（ChatAnywhere 的 GitHub 免费 Key 站点），可改
                val b = Prefs.customBase(this)
                etBaseUrl.setText(if (b.isBlank()) "https://api.chatanywhere.tech/v1" else b)
                etModel.hint = "gpt-4o-mini"
                etModel.setText(Prefs.customModel(this))
            }
            else -> {
                tvKeyLabel.text = "DeepSeek API Key"
                tvKeyTip.text = "在 platform.deepseek.com 创建，形如 sk-xxxxxxxx。只保存在本机。"
                etKey.hint = "sk-..."
                etKey.setText(Prefs.apiKey(this))
                etModel.setText("")
                etBaseUrl.setText("")
            }
        }
        renderState()
    }

    // ==================== 图片识别 · 云端 VLM ====================

    private fun bindVlm() {
        val sw = findViewById<CheckBox>(R.id.swVlm)
        val etBase = findViewById<EditText>(R.id.etVlmBase)
        val etKey = findViewById<EditText>(R.id.etVlmKey)
        val etModel = findViewById<EditText>(R.id.etVlmModel)
        val tv = findViewById<TextView>(R.id.tvVlmState)

        sw.isChecked = Prefs.vlmOn(this)
        etBase.setText(Prefs.vlmBase(this))
        // Key 只显示用户自己存的那把；留空表示用出厂内置 Key（v3.21）
        etKey.setText(Prefs.vlmKeyStored(this))
        etModel.setText(Prefs.vlmModel(this))

        fun usingBuiltInKey() = Prefs.vlmKeyStored(this).isBlank() && BuildConfig.VLM_KEY.isNotBlank()

        fun render() {
            val complete = Prefs.vlmKey(this).isNotBlank() &&
                etModel.text.toString().isNotBlank() && etBase.text.toString().isNotBlank()
            val stored = Prefs.vlmKeyStored(this).trim()
            val tail = if (stored.length > 4) "…" + stored.takeLast(4) else stored
            tv.text = when {
                !Prefs.vlmOn(this) -> "未开启：图片识别走本地离线引擎（ML Kit + Tesseract）"
                complete && usingBuiltInKey() ->
                    "已开启（出厂内置 Key）：图片识别先走云端 VLM，失败 / 返回空自动回落离线引擎"
                complete -> "已开启（自填 Key $tail，无效可点下方「恢复出厂内置」）：先走云端，失败回落离线"
                else -> "已勾选但信息不全：补全接口地址 / Key / 模型名后才会走云端"
            }
        }

        sw.setOnCheckedChangeListener { _, on ->
            Prefs.setVlmOn(this, on)
            render()
        }

        findViewById<Button>(R.id.btnVlmSave).setOnClickListener {
            Prefs.setVlmBase(this, etBase.text.toString())
            Prefs.setVlmKey(this, etKey.text.toString())
            Prefs.setVlmModel(this, etModel.text.toString())
            val complete = etKey.text.toString().isNotBlank() &&
                etModel.text.toString().isNotBlank() && etBase.text.toString().isNotBlank()
            if (complete && !Prefs.vlmOn(this)) {
                Prefs.setVlmOn(this, true)
                sw.isChecked = true
            }
            Toast.makeText(this, "已保存 VLM 设置", Toast.LENGTH_SHORT).show()
            render()
        }

        // v3.30：一条真实的端到端自测。现场画一张带英文单词的位图，直接打云端，
        // 把「通 / 不通 / 耗时 / 返回内容」摊开——省得只靠开关猜是不是真在用云端。
        findViewById<Button>(R.id.btnVlmTest).setOnClickListener {
            val btn = findViewById<Button>(R.id.btnVlmTest)
            val key = Prefs.vlmKey(this)
            val model = Prefs.vlmModel(this)
            if (key.isBlank()) {
                tv.text = "测不了：没有 VLM Key（出厂 Key 也没编进这个包）"
                return@setOnClickListener
            }
            btn.isEnabled = false
            btn.text = "测试中…"
            tv.text = "正在用 $model 打一次真实请求…"
            val act = this
            Thread {
                val t0 = System.currentTimeMillis()
                var okText: String? = null
                var err: String? = null
                var probe: android.graphics.Bitmap? = null
                try {
                    probe = probeImage()
                    okText = VlmOcr.recognize(act, probe)
                } catch (e: Exception) {
                    err = e.message ?: e.toString()
                } finally {
                    probe?.recycle()
                }
                val ms = System.currentTimeMillis() - t0
                runOnUiThread {
                    btn.isEnabled = true
                    btn.text = "测一下云端识别"
                    if (okText != null) {
                        val head = okText.replace("\n", " / ").take(80)
                        tv.text = "✅ 云端可用：$model，${ms}ms\n识别结果：$head"
                        LogStore.add("VLM", "设置页自测成功 ${ms}ms")
                    } else {
                        tv.text = "❌ 云端不通：${err ?: "未知"}\n图片识别会回落到离线引擎（ML Kit + Tesseract）"
                        LogStore.add("VLM", "设置页自测失败：${err ?: "未知"}")
                    }
                }
            }.start()
        }
        findViewById<Button>(R.id.btnVlmResetBuiltIn).setOnClickListener {
            Prefs.resetVlmBuiltIn(this)
            etKey.setText("")
            etBase.setText(BuildConfig.VLM_BASE)
            etModel.setText(BuildConfig.VLM_MODEL)
            Toast.makeText(this, "已清空自填 Key，恢复出厂内置配置", Toast.LENGTH_SHORT).show()
            render()
        }
        render()
    }

    /**
     * 自测用的探针图：白底上画两行英文单词 + 音标。不用真实照片，
     * 是为了把变量控制在网络与 Key 上，识别不出来就是链路问题而不是图的问题。
     */
    private fun probeImage(): android.graphics.Bitmap {
        val w = 720
        val h = 260
        val bmp = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        canvas.drawColor(android.graphics.Color.WHITE)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            textSize = 44f
        }
        canvas.drawText("vocabulary test", 40f, 80f, paint)
        canvas.drawText("abandon  /əˈbændən/", 40f, 160f, paint)
        canvas.drawText("diligent  /ˈdɪlɪdʒənt/", 40f, 230f, paint)
        return bmp
    }

    // ==================== 云存储 ====================

    private fun bindCloud() {
        val cb = findViewById<CheckBox>(R.id.cbCloud)
        val etBase = findViewById<EditText>(R.id.etCloudBase)
        val etKey = findViewById<EditText>(R.id.etCloudKey)
        val etPrefix = findViewById<EditText>(R.id.etCloudPrefix)

        cb.isChecked = Prefs.cloudEnabled(this)
        etBase.setText(Prefs.cloudBase(this))
        etKey.setText(Prefs.cloudKey(this))
        etPrefix.setText(Prefs.cloudPrefix(this))

        cb.setOnCheckedChangeListener { _, on ->
            Prefs.setCloudEnabled(this, on)
            if (on) saveCloud(showToast = false)
            renderCloud()
        }

        findViewById<Button>(R.id.btnCloudSave).setOnClickListener {
            saveCloud(showToast = true)
            val btn = findViewById<Button>(R.id.btnCloudSave)
            btn.isEnabled = false
            btn.text = "自检中…"
            Thread {
                var report: String
                try {
                    report = CloudStore.diagnose(this)
                } catch (e: Exception) {
                    report = "❌ 自检本身出错：" + e.javaClass.simpleName + " " + (e.message ?: "")
                }
                runOnUiThread {
                    btn.isEnabled = true
                    btn.text = "保存并测试"
                    showSelfCheck(report)
                    // 通了就把开关顺手打开，省得用户再点一次
                    if (report.startsWith("✅")) {
                        if (!Prefs.cloudEnabled(this)) {
                            Prefs.setCloudEnabled(this, true)
                            cb.isChecked = true
                        }
                    }
                    renderCloud()
                }
            }.start()
        }

        findViewById<Button>(R.id.btnCloudDetail).setOnClickListener {
            saveCloud(showToast = false)
            startActivity(Intent(this, CloudSyncActivity::class.java))
        }

        findViewById<Button>(R.id.btnClearTemp).setOnClickListener {
            saveCloud(showToast = false)
            startActivity(Intent(this, ClearTempActivity::class.java))
        }

        renderCloud()
    }

    private fun saveCloud(showToast: Boolean) {
        Prefs.setCloudBase(this, findViewById<EditText>(R.id.etCloudBase).text.toString())
        Prefs.setCloudKey(this, findViewById<EditText>(R.id.etCloudKey).text.toString())
        Prefs.setCloudPrefix(this, findViewById<EditText>(R.id.etCloudPrefix).text.toString())
        CloudStore.init(this)
        if (showToast) Toast.makeText(this, "已保存", Toast.LENGTH_SHORT).show()
        renderCloud()
    }

    private fun renderCloud() {
        val tv = findViewById<TextView>(R.id.tvCloudState)
        if (!Prefs.cloudEnabled(this)) {
            tv.text = "未开启（内容只存本地）"
            tv.setTextColor(0xFF777777.toInt())
            return
        }
        val pending = CloudStore.pendingCount(this)
        val last = CloudStore.lastSync(this)
        val err = CloudStore.lastError(this)
        val sb = StringBuilder()
        sb.append(if (pending == 0) "✅ 云端已是最新" else "⏳ 待上传 " + pending + " 个文件")
        if (last > 0) sb.append(" · 上次成功 ").append(timeAgo(last))
        if (err.isNotEmpty()) sb.append("\n⚠ ").append(err)
        sb.append("\n目录：").append(Prefs.cloudPrefix(this))
        tv.text = sb.toString()
        tv.setTextColor(if (err.isEmpty()) 0xFF1B7F28.toInt() else 0xFFB3261E.toInt())
    }

    /** 自检报告：可滚动、可复制，用户直接发我就能定位 */
    private fun showSelfCheck(report: String) {
        val title = if (report.startsWith("✅")) "云存储自检：通过" else "云存储自检：没通"
        val box = ScrollView(this)
        val tv = TextView(this)
        val pad = (16 * resources.displayMetrics.density).toInt()
        tv.setPadding(pad, pad, pad, pad)
        tv.textSize = 13f
        tv.setTextIsSelectable(true)
        tv.text = report
        box.addView(tv)
        AlertDialog.Builder(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton("复制报告") { _, _ ->
                val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("云存储自检", report))
                Toast.makeText(this, "已复制", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .show()
    }

    private fun timeAgo(t: Long): String {
        val d = System.currentTimeMillis() - t
        return when {
            d < 60_000 -> "刚刚"
            d < 3600_000 -> (d / 60_000).toString() + " 分钟前"
            d < 86400_000 -> (d / 3600_000).toString() + " 小时前"
            else -> (d / 86400_000).toString() + " 天前"
        }
    }

    private fun renderState() {
        val ctx = this
        val name = Ai.providerName(ctx)
        val modelName = Ai.model(ctx)
        val hasKey = Ai.key(ctx).isNotBlank()
        val chain = Ai.fallbackChain(ctx)
        val order = if (chain.size > 1) {
            "\n备用顺序：" + chain.joinToString(" → ") { Ai.label(it) } + "（上一家失败才换下一家）"
        } else ""
        tvAiState.text = "当前在用：" + name + " · 模型 " + modelName + " · " + Ai.endpointName(ctx) +
            (if (hasKey) " · Key 已配置" else " · 还没填 Key") + order
        tvAiState.setTextColor(if (hasKey) 0xFF1B7F28.toInt() else 0xFFB3261E.toInt())
    }

    private fun testConnection() {
        val k = etKey.text.toString().trim()
        if (k.isEmpty()) {
            Toast.makeText(this, "先填 Key 再测试", Toast.LENGTH_SHORT).show()
            return
        }
        persistCurrent(true)
        val btn = findViewById<Button>(R.id.btnTest)
        btn.isEnabled = false
        btn.text = "测试中…"
        Thread {
            var ok: String? = null
            var err: String? = null
            try {
                ok = Ai.test(this)
            } catch (e: Exception) {
                err = e.message ?: "未知错误"
            }
            runOnUiThread {
                btn.isEnabled = true
                btn.text = "测试连接"
                if (err == null) {
                    Toast.makeText(
                        this,
                        "✅ " + Ai.providerName(this) + " 连接成功（" + Ai.model(this) + " 回了：" + ok + "）",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    AlertDialog.Builder(this)
                        .setTitle("连接失败")
                        .setMessage(err)
                        .setPositiveButton("好", null)
                        .setNeutralButton("网络自检") { _, _ -> showNetDiag() }
                        .show()
                }
                renderState()
            }
        }.start()
    }

    /** 只测 TCP 这一层：能把「网络不通」和「Key / 模型不对」彻底分开（v3.28） */
    private fun showNetDiag() {
        val waiting = AlertDialog.Builder(this)
            .setTitle("网络自检")
            .setMessage("正在握手…")
            .setCancelable(false)
            .show()
        Thread {
            val txt = try {
                Ai.diag(this)
            } catch (e: Exception) {
                "自检失败：" + (e.message ?: e.javaClass.simpleName)
            }
            runOnUiThread {
                waiting.dismiss()
                AlertDialog.Builder(this)
                    .setTitle("网络自检结果")
                    .setMessage(txt)
                    .setPositiveButton("好", null)
                    .show()
            }
        }.start()
    }

    private fun confirmResetPet() {
        AlertDialog.Builder(this)
            .setTitle("重置宠物")
            .setMessage("会清空它的等级、经验和聊天记忆，重新变回一颗蛋。")
            .setPositiveButton("继续") { _, _ -> confirmResetPetFinal() }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun confirmResetPetFinal() {
        AlertDialog.Builder(this)
            .setTitle("最后确认")
            .setMessage("重置之后无法恢复，真的要这样做吗？")
            .setPositiveButton("确认重置") { _, _ ->
                PetStore.reset()
                PetMemory.clear()
                findViewById<EditText>(R.id.etPetName).setText("")
                Toast.makeText(this, "宠物已重置", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("算了", null)
            .show()
    }

    /**
     * v3.19 三态显示：未开启 / 已连接 / 已断开。
     * 「开关开着」不等于「在跑」，断开时要写清时间、原因和怎么修，否则用户只能看着一个绿点发愣。
     */
    private fun renderServiceState() {
        if (!::tvService.isInitialized) return
        val sb = StringBuilder()
        when (ServiceHealth.state(this)) {
            ServiceHealth.OK -> {
                sb.append("✅ 无障碍服务：已连接，正在监听")
                if (lastEventFresh()) sb.append("（最近有事件）")
                tvService.setTextColor(0xFF1B7F28.toInt())
            }
            ServiceHealth.DEAD -> {
                sb.append("⚠ 无障碍服务：开关是开的，但服务没绑上")
                tvService.setTextColor(0xFFB3261E.toInt())
            }
            else -> {
                sb.append("❌ 无障碍服务：未开启")
                tvService.setTextColor(0xFFB3261E.toInt())
            }
        }
        val at = Prefs.svcUnbindAt(this)
        if (ServiceHealth.state(this) != ServiceHealth.OK && at > 0) {
            sb.append("\n上次断开：")
                .append(java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(at)))
                .append("（").append(ServiceHealth.deadHint(Prefs.svcUnbindReason(this))).append("）")
        }
        val sleepAt = Prefs.svcSleepAt(this)
        val sleepMs = Prefs.svcSleepMs(this)
        if (ServiceHealth.state(this) == ServiceHealth.OK && sleepAt > 0 &&
            sleepMs >= 3 * 60 * 1000L && System.currentTimeMillis() - sleepAt < 12 * 3600 * 1000L
        ) {
            sb.append("\n最近一次停顿：")
                .append(ServiceHealth.durationLabel(sleepMs))
                .append("（")
                .append(if (Prefs.svcSleepKind(this) == "sleep") "设备休眠" else "进程被冻结")
                .append("），已经记进调试日志")
        }
        tvService.text = sb.toString()
    }

    private fun lastEventFresh(): Boolean {
        val at = CuociAccessibilityService.lastEventAt
        return at > 0 && System.currentTimeMillis() - at < 10 * 60 * 1000L
    }

    override fun onResume() {
        super.onResume()
        // 从系统无障碍设置页返回时立刻刷新，不用退出去再进
        renderServiceState()
    }

    // ---------- 本地派生词库关于 ----------

    private fun updateDeriveState() {
        val b = DeriveBank.builtinCount(this)
        val u = DeriveBank.importCount(this)
        tvDerive.text = if (u == 0)
            "本地派生词库：内置 " + b + " 个词，离线可用（没导入过自己的词表）"
        else
            "本地派生词库：内置 " + b + " 个词 + 你导入的 " + u + " 个词"
        tvDerive.setTextColor(0xFF1B7F28.toInt())
    }

    private fun showDeriveHelp() {
        val msg = "一个 txt 或 csv 文件就行，下面三种写法随便挑一种，也可以混着写：\n\n" +
            "① 一行一个词，用 | 隔开\n" +
            "aggravate|aggravation n. 加重, aggravating adj. 令人恼火的\n" +
            "figure|figurative adj. 比喻的, figure out 弄明白\n\n" +
            "② 逗号当分隔（Excel 另存为 csv 就是这个样子）\n" +
            "aggravate, aggravation n. 加重, aggravating adj. 令人恼火的\n\n" +
            "③ 分段写法（原词单独一行，下面跟派生词）\n" +
            "aggravate\n" +
            "aggravation n. 加重\n" +
            "aggravating adj. 令人恼火的\n\n" +
            "规则：派生词之间用 , 、 ; 或 | 都行；行首的 1. 2) - • 会自动去掉；# 开头的行当注释跳过；同一个词再导入会合并、不会覆盖；每个词最多留 8 条。\n\n" +
            "文件编码 UTF-8 或 GBK 都认。"
        AlertDialog.Builder(this)
            .setTitle("导入格式")
            .setMessage(msg)
            .setPositiveButton("好", null)
            .show()
    }

    /** UTF-8 读不了就按 GB18030（兼容 GBK）再读一次 */
    private fun readTextAny(uri: Uri): String {
        val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw RuntimeException("打不开这个文件")
        return try {
            val dec = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            dec.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: Exception) {
            String(bytes, Charset.forName("GB18030"))
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_DERIVE) return
        val uri = data?.data ?: return
        try {
            val text = readTextAny(uri)
            val r = DeriveBank.importText(this, text)
            updateDeriveState()
            val sb = StringBuilder()
            sb.append("新增 ")
                .append(r.lines)
                .append(" 条派生词，你自己的词表现在有 ")
                .append(r.words)
                .append(" 个词（内置 ")
                .append(DeriveBank.builtinCount(this))
                .append(" 个词照旧可用）。")
            if (r.skipped > 0) sb.append("\n跳过 ").append(r.skipped).append(" 行（没识别出原词或没有派生词）")
            sb.append("\n\n同一个词如果内置词库里也有，会优先显示你导入的版本。")
            AlertDialog.Builder(this)
                .setTitle("导入完成")
                .setMessage(sb.toString())
                .setPositiveButton("好", null)
                .show()
        } catch (e: Exception) {
            AlertDialog.Builder(this)
                .setTitle("导入失败")
                .setMessage("" + e.message + "\n\n确认文件是 txt / csv，且不是加密或压缩格式。")
                .setPositiveButton("知道了", null)
                .show()
        }
    }

    companion object {
        private const val REQ_DERIVE = 2001
    }
}
