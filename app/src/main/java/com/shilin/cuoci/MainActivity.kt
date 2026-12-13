package com.shilin.cuoci

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.ActionBarDrawerToggle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.Toolbar
import androidx.drawerlayout.widget.DrawerLayout
import androidx.fragment.app.Fragment
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.navigation.NavigationView

class MainActivity : AppCompatActivity() {

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var bottomNav: BottomNavigationView
    private lateinit var navView: NavigationView

    private var currentTag = "home"

    override fun onCreate(savedInstanceState: Bundle?) {
        SkinManager.apply(this)
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        WordStore.init(this)
        EssayStore.init(this)
        SentenceStore.init(this)
        ReviewStore.init(this)
        PetStore.init(this)
        WordBank.init(this)
        Breakdown.init(this)
        CloudStore.init(this)
        // 上次没传成功的文件在这里补传；顺带拉一次云端（10 分钟内拉过就跳过）
        CloudStore.onAppStart(this)
        KeeperService.start(this)

        val toolbar = findViewById<Toolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)

        drawerLayout = findViewById(R.id.drawerLayout)
        navView = findViewById(R.id.navView)
        bottomNav = findViewById(R.id.bottomNav)

        val toggle = ActionBarDrawerToggle(
            this, drawerLayout, toolbar,
            R.string.app_name, R.string.app_name
        )
        drawerLayout.addDrawerListener(toggle)
        toggle.syncState()

        navView.setNavigationItemSelectedListener { item ->
            when (item.itemId) {
                R.id.menu_skin -> showSkinPicker()
                R.id.menu_stats -> startActivity(Intent(this, StatisticsActivity::class.java))
                R.id.menu_wordbook -> startActivity(Intent(this, WordBookActivity::class.java))
                R.id.menu_import_words -> startActivity(Intent(this, ImportWordsActivity::class.java))
                R.id.menu_sentences -> startActivity(Intent(this, SentenceActivity::class.java))
                R.id.menu_sense -> startActivity(Intent(this, SenseDrillActivity::class.java))
                R.id.menu_sentence_history -> startActivity(Intent(this, SentenceHistoryActivity::class.java))
                R.id.menu_settings -> startActivity(Intent(this, SettingsActivity::class.java))
                R.id.menu_debug -> startActivity(Intent(this, DebugActivity::class.java))
                R.id.menu_about -> showAbout()
            }
            drawerLayout.closeDrawers()
            true
        }

        bottomNav.setOnNavigationItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_home -> showTab("home", "错词捕手")
                R.id.nav_study -> showTab("study", "写作干货")
                R.id.nav_review -> showTab("quiz", "复习")
                R.id.nav_history -> showTab("history", "历史记录")
                R.id.nav_profile -> showTab("profile", "我的")
            }
            true
        }

        if (savedInstanceState == null) {
            bottomNav.selectedItemId = R.id.nav_home
            showTab("home", "错词捕手")
        } else {
            val visible = supportFragmentManager.fragments.firstOrNull { !it.isHidden }
            if (visible == null) {
                bottomNav.selectedItemId = R.id.nav_home
                showTab("home", "错词捕手")
            } else {
                currentTag = visible.tag ?: "home"
                supportActionBar?.title = when (currentTag) {
                    "study" -> "写作干货"
                    "history" -> "历史记录"
                    "profile" -> "我的"
                    "quiz" -> "复习"
                    else -> "错词捕手"
                }
            }
        }
    }

    private fun showTab(tag: String, title: String) {
        if (tag == currentTag && supportFragmentManager.findFragmentByTag(tag) != null) {
            supportActionBar?.title = title
            return
        }
        val fm = supportFragmentManager
        val ft = fm.beginTransaction()
        ft.setCustomAnimations(android.R.anim.fade_in, android.R.anim.fade_out)

        for (f in fm.fragments) {
            val t = f.tag
            if (t != null && t != tag) ft.hide(f)
        }

        val existing = fm.findFragmentByTag(tag)
        if (existing == null) {
            val f: Fragment = when (tag) {
                "study" -> StudyFragment()
                "history" -> HistoryFragment()
                "profile" -> ProfileFragment()
                "quiz" -> QuizFragment()
                else -> HomeFragment()
            }
            ft.add(R.id.fragmentContainer, f, tag)
        } else {
            ft.show(existing)
        }

        ft.commit()
        currentTag = tag
        supportActionBar?.title = title
    }

    override fun onCreateOptionsMenu(menu: android.view.Menu): Boolean {
        menuInflater.inflate(R.menu.top_menu, menu)
        return true
    }

    override fun onOptionsItemSelected(item: android.view.MenuItem): Boolean {
        if (item.itemId == R.id.action_guide) {
            startActivity(Intent(this, GuideActivity::class.java))
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun showSkinPicker() {
        val names = SkinManager.names()
        val current = Prefs.skin(this)
        AlertDialog.Builder(this)
            .setTitle("外观风格")
            .setSingleChoiceItems(names, current) { d, which ->
                Prefs.setSkin(this, which)
                d.dismiss()
                recreate()
            }
            .setNegativeButton("取消", null)
            .show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle("关于错词捕手")
            .setMessage(
                "v3.8\n\n" + "语境辨义加了答题记录（v3.8）：每答一题记一条（词、对错、你选了什么、正确答案、当时的语境），" +
                "做过的词不再重复出题，两个词池的按钮上直接显示「剩 12/80」。顶部和结果页都有「记录」入口：" +
                "按天分组，每天一行标题（日期 + 题数 + 对几道），点标题折叠；默认只展开最近 7 天，更早的点「加载更早」；" +
                "可以切「只看错题」。记录上限 2000 条自动丢最旧的，也提供「只留最近 30 天」和「清空记录」。" +
                "清空只清练习记录，词会重新进池，累计战绩不受影响。\n" +
                "v3.7.1\n\n" + "收藏改按真实流程判定 + 上传失败退避（v3.7.1）。当前版不背单词点星标不是直接收藏，" +
                "而是弹「将单词收藏至」选词书、成功后再出「已收藏至 X | 修改」，这几秒活动窗口被弹窗接管，" +
                "原来「盯详情页星标从灭变亮」的判定拿不到控件，所以收藏一直没记进错词本。现在改成按事件文字判三步：" +
                "弹窗出现先记下待确认的词（从任意窗口读 tv_word，读不到用 3 分钟内读到的词兜底），" +
                "确认条出现才落库，来源「收藏」，日志里能看到词书名字；同一个词的确认条反复刷新只记一次。" +
                "另外云上传失败之前是每次开 App 都硬撞一次 8 秒超时，现在按 5→10→20→30 分钟退避，" +
                "到点自动重试，手动点「立即同步」不受限，同步详情页会写明还要等多久。\n" +
                "v3.7\n\n" + "清理临时数据 + 单词本独立（v3.7）：生成句子、短文、拆句、套题、精讲卡、周报、发音 mp3 这些" +
                "「AI 生成、随时能重来」的内容，现在统一算临时数据。设置页多了一个「清理临时数据」入口：" +
                "能看到每一项占了多少条、多少 MB，勾选后清理。清理顺序是先确认云端有备份再删本地，" +
                "哪一类还没传上去就跳过不删，等下次启动继续重传——不会因为断网清一下就真丢。" +
                "清完想看回来，点「从云端拉回」把例句 / 短文 / 拆句合并回来（本地已有的不覆盖）。" +
                "错词本、单词本、复习进度、学习时长、辨义战绩都不在清理范围内。\n" +
                "另外两处按你的要求改了：①语境辨义的题目不再落盘缓存，每次练都是现场出的新题（按次，不是按天存）；" +
                "②辨义的词源改成「单词本 / 错词本」两个切换，默认取单词本——单词本是导入或抓词书进来的词，" +
                "错词本是答错、收藏、手动加的词，两者在数据里按来源分开，首页第三格也改成显示单词本数量。\n" +
                "v3.6\n\n" + "语境辨义（v3.6）：一个词好几个意思，词表只背到第一个，真读文章时考的却是「这句里它到底是哪个意思」。" +
                "现在拿你的错词，让 AI 各写一段 2~3 句的英文语境（目标词只出现一次、用它的一个非最基础义项），" +
                "再给出这个词的 4 个义项让你选：选完立刻标出对错、正确义项、同一词的其他义项、整段中文译文，" +
                "以及一句「凭什么这么判断」（是哪个搭配或上下文定的）。一次最多 8 题，词源先取今天的错词、不够再拿最近 7 天补；" +
                "当天同一批题不重复烧 token，答完给正确率，错题能一键记回今天的错词本。\n" +
                "v3.5\n\n" + "收藏也能自动记（v3.5）：在「不背单词」单词详情页点收藏（星标），这个词会以「收藏」为来源记进错词本，" +
                "跟你答错的词一样参与短文生成、复习和统计。判定看的是收藏按钮本身的状态（点亮 / 已收藏），" +
                "不是看你点了哪个按钮，所以翻到以前收藏过的旧词不会重复记，取消收藏再点回去才会再记一次。" +
                "设置里可以关掉。\n" +
                "v3.4\n\n" + "导入单词本（v3.4）：两种来源。① 直接在「不背单词」的单词列表页自动一屏一屏往下抄（用无障碍服务读屏幕文字，不碰它的数据库、不需要 root）：进页面点开始，停在那页别动，抓完切回来就是一份带音标释义的预览。" +
                "② 导入 txt / csv / json，UTF-8 或 GBK 都认，一行一个词、单词|释义、CSV 带表头、JSON 数组都行。" +
                "两种都先预览（能导入多少、错词本里已有多少跳过、多少行认不出），确认后才写；写进去的词照常参与例句、短文、拆句和统计，写错了能一键撤销。\n" +
                "v3.3\n\n" + "自建云存储（v3.3）：例句、短文/范文、拆句这三类「生成一次、反复看」的内容，本地写完后自动传到自己的文件服务" +
                "（错词捕手/词库/ 下按文件分开）。本地文件仍保留，断网、服务器挂了照常用；传不上去只标脏，不清数据，下次启动自动补传。" +
                "启动时顺带拉一次云端做并集，多设备共用同一份，本地已有条目绝不覆盖。设置页可配地址/Key/目录并测试连接，同步详情页能看到每个文件状态和服务器剩余空间。\n" +
                "模型连通性检测（v3.2）：设置里新增「检测所有模型能否使用」，会把这个 Key 下能对话的模型逐个发一句话试，" +
                "列出 ✓ 延迟 / ✕ 失败原因（401 没权限、402 没额度、429 限流、超时各算各的）。" +
                "能用的排在前面、按速度升序；点任意一行直接设为当前模型，也可以点「用最快的」一键换。" +
                "检测用 3 并发，避免本身把免费额度打满反而测出假 429。\n" +
                "混元全模型接入（v3.1）：TokenHub 一个 Key 下面有上百个模型，现在设置里能「拉取模型名」，" +
                "App 只列出能对话的那批（画图/视频/3D/语音/向量自动滤掉），推荐的在最前面：" +
                "hy4、hy3、glm-5.x、DeepSeek、Kimi、MiniMax、Step 等，换模型就是点一下的事。" +
                "同时修正一个隐藏坑：以前不管选哪个模型都会带「关深度思考」参数，glm / minimax / step / kimi 收到会直接 400，现在只对 hy4 / hy3 发。\n" +
                "套题截断修复（v3.0.3）：以前仔细阅读两篇短文塞在一次请求里，输出太长被模型写到一半截断，弹「Unterminated array」。" +
                "现在拆成两篇分别生成，单篇失败只重跑那一篇；同时识别「写到一半停住」的返回，换成可读的提示（分开生成或重试），不再把半截 JSON 直接报错。\n" +
                "近义词释义补齐（v3.0.2）：以前近义词只靠本地词库补中文，词库里没有的词就只剩一个光秃秃的英文；" +
                "现在让 AI 给每一条都带上「词性. 中文释义」，本地查不到的条目也不再空着，旧缓存自动失效重查一次。\n" +
                "免费优先 + 自动降级（v3.0.1）：选「自定义接口」时，所有生成先烧免费额度；这一家限流、额度用完、" +
                "Key 失效或连不上，就自动换下一家（混元 → DeepSeek），生成不会中断在半路。三家都没有 Key 才报错，" +
                "报错里会逐家列出失败原因。不想降级可在设置里关掉那个勾。\n" +
                "第三方接口（v3.0）：设置里新增「自定义接口」，任何 OpenAI 兼容的服务都能接——中转站、one-api / new-api 自建网关、" +
                "llama.cpp、Ollama、各类开源聚合站。填接口地址（到 /v1 这一级）、Key、模型名三样即可；" +
                "不知道模型叫什么就点「拉取模型名」，App 直接问接口要一份列表，点一下就填进去。" +
                "地址容错：填 https://x.com、https://x.com/v1、https://x.com/v1/chat/completions 三种都能自动补全。\n" +
                "发音修复（v2.9.1）：以前直接用系统文字转语音，国产 ROM 常常没有英文语音包，初始化“成功”但一点声音都没有。" +
                "现在改成三级：先放本地缓存 → 没缓存就联网取有道真人发音（免 Key，同一个词只下一次）→ 网络不通才退回系统 TTS，" +
                "再不行会 Toast 说明原因，不再静默失败。\n" +
                "译文对照（v2.9.1）：短文页顶部新增「英中对照 / 只看英文」切换，默认英中对照——每句英文下面紧跟它对应的中文，" +
                "左侧一道主色竖条标明归属，一一对齐不再靠点开；「只看英文」用于先自测再点句看译文，选择会记住。\n" +
                "派生词全量内置（v2.9）：内置派生词库从 372 词扩到 7887 词，覆盖四六级大纲三份词表并集的全部 8307 词" +
                "（四级 4528 + 六级 2219 + 合表 8008 去重）。有派生词的全部收录，查词时直接出、不花 token、不用联网；" +
                "其余 421 个词（冠词、介词、专有名词、无构词能力的词）本来就没有派生，没列。" +
                "派生词只收四六级常用词，复数/过去式这种屈折变化不算派生，已词汇化的形容词（confused / confusing）保留。\n" +
                "错词入题（v2.8）：出套题时会把你记过的全部错词（按错误次数排序，最多 120 个）一起交给模型，" + "让它尽量写进文章、题干和正确选项的改写里；用不上的不强塞，生成后按词形匹配统计实际用上几个，显示在卷面顶部。" + "\n" + "掌握度说明（v2.7）：统计页的「已掌握 X/Y」只算你在本 App 记过的错词，Y 是错词总数，" + "所以它永远不可能等于你整本词书的进度——口径不一样。页面新增「不背单词侧进度」一行，" + "抓不到就点它手填一个数，只作参考，不参与掌握率。\n" + "宠物页输入卡顿（v2.7）：根因是无障碍服务每 350ms 跨进程枚举一次前台窗口取界面树，" + "现在不在「不背单词」里就直接跳过；输入框改成固定 48dp 单行 + 回车即发，只渲染最近 24 条对话。\n" +
                    "四六级阅读套题（v2.6）：首页新增入口，可选四级 / 六级，题型分「长篇阅读（15 段 A–O + 10 条段落信息匹配）」" +
                    "和「仔细阅读（2 篇 × 5 题）」或整套 20 题。出题分两次调用模型，长篇和仔细各一次，哪里超时只重跑那一半。" +
                    "生成后一键导出 .docx：卷面在前、答案与解析单独一页起，可以直接打印做题；同一套题存在本机「生成记录」里，可重导。" +
                    "Word 是 App 自己拼的（docx 本质是 zip + OOXML），没引任何第三方库，包体没变大。\n" +
                    "复习页改成「认不认识」（v2.5.1）：撤掉「看释义」这一步，词一出现就直接给「不认识 / 模糊 / 认识」三档，" +
                    "自评必须在看到中文之前做，否则等于抄答案；点完才亮释义对答案，再点「下一个」，最后一个词变成「看这轮结果」。\n" +
                    "句子拆骨（v2.5）：例句、范文里每句都能「拆这一句」，输出四段——主干（谁做了什么）、断句（按意群切开）、" +
                    "修饰（每个从句修饰哪个词）、逐段直译（一段段对回英文）。拆完按句子内容存进 breakdown.json，同一句再看不再花 token。\n" +
                    "逐句对照译文（v2.5）：短文页不再是「一大块英文 + 一大块中文」，改成一句英文一行，点哪句就浮出哪句的中文，再点收起；" +
                    "中文句数和英文对不上时会自动按比例就近配对，不会整段丢。\n" +
                    "例句整词加粗（v2.4）：以前只加粗词干那半截（aggravate 只粗「aggravat」），" +
                    "现在按整词匹配、整词加粗，例句、短文、生成记录三处都统一了。\n" +
                    "短文新增「长难句」档（v2.4）：普通 / 四级 / 六级 / 长难句四档，长难句 180–260 词、" +
                    "单句 35–55 词，每句至少两种高级结构（定语从句 / 名词性从句 / 非谓语 / 插入语 / 倒装 / 平行），" +
                    "专治看不进长句的毛病。\n" +
                    "范文融入你的错词（v2.4）：学习页生成范文时，会自动挑出你反复错的词（再加今天的），" +
                    "最多 10 个，让 AI 把它们自然写进范文正文，背完一个词能在成篇的语境里再见一次。\n" +
                    "精讲卡（v2.3）：词卡里点「AI 精讲卡」，一次生成五段——词根拆解、记忆钩子、3 条高频搭配、易错点、同义辨析，" +
                    "全部存进本地 cards.json，同一个词再点直接秒开、不再花 token；支持复制和「重新生成」覆盖旧卡。\n" +
                    "学习周报（v2.3）：我的页新增入口，7 天 / 30 天两档。数字全部由本机统计（错词条数、日均、最忙的一天、" +
                    "反复错的词、复习到期数、投入时长），AI 只基于这堆数字写「总评 / 最该盯的词 / 下周怎么做」三段，避免模型编数字；" +
                    "结果按天存进 reports.json，可复制、可存成 txt、可翻历史报告。\n" +
                    "它只读取「不背单词」的界面内容，用来记录你答错或标记为不认识的单词，" +
                    "再按分组生成包含这些词的小短文，帮助你在语境里记住它们。\n\n" +
                    "AI 双通道（v2.0）：设置里可在「DeepSeek / 腾讯混元」之间切换，两家各存一份 Key；" +
                    "混元走 OpenAI 兼容接口（默认 hunyuan-lite，模型名可自己改），并有「测试连接」当场验证 Key 和模型；" +
                    "例句、短文、近义词、派生词、补释义、写作干货、宠物聊天全部走同一套通道，切过去立刻生效。\n" +
                    "Hy4 flash（v2.1）：默认模型换成腾讯混元的 hy4-flash（TokenHub 广州站 tokenhub.tencentmaas.com/v1），" +
                    "1M 上下文、64k 输出，日常批量生成更快更省；模型名以 hunyuan- 开头时自动切回老混元入口，" +
                    "所以 hy4-flash / hy4 / hy3 / hunyuan-turbos-latest 四类模型名都能直接填。\n" +
                    "关思考（v2.2）：hy4 系模型默认开启「深度思考」，实战里它会把 max_tokens 全烧在 reasoning_content 上、" +
                    "content 返回空——现在请求体自动带上 \"thinking\":{\"type\":\"disabled\"}，同一请求从 5.4 秒/800 token 空返回，变成 2.0 秒/115 token 正常出结果。\n" +
                    "错词统计：今日 / 近 7 天 / 累计 / 去重，附近 14 天柱状图和高频错词榜。\n" +
                    "界面（v1.9）：卡片加了细描边和统一圆角，首页把「监听状态」缩成一条可点的小胶囊（红色=没开，点了直接去设置），" +
                    "统计改成三个并排的大数字，列表字号加大、顶部「今天」标题加粗；次要按钮改成看得见的细边框，底部导航图标加大。\n" +
                    "复习（Leitner 盒子）：到期的词才进复习队列，三档自评「不认识 / 模糊 / 认识」，" +
                    "认识一次间隔拉长一档（1→3→7→15→30 天），连续 5 次认识自动算「已掌握」，答错则退回重来。\n" +
                    "掌握度：统计页显示已掌握 / 掌握率 / 今天该复习多少，并画出近 14 天掌握度曲线。\n" +
                    "派生词：词卡里点「派生词」，会列出同词根不同词性（aggravate → aggravation / aggravating），" +
                    "每个词只查一次、之后走缓存。\n" +
                    "派生词本地词库：v1.7 起设置里可以导入自己的 txt / csv 派生词表；v1.8 起 App 内置了高频词派生词（v2.9 已扩到四六级全量 7887 词），" +
                    "查词顺序是「你导入的 → 内置的 → 之前的缓存 → 才问 AI」，本地命中的词完全离线、不花 token，" +
                    "支持一行一个词、CSV、分段三种写法，导入是合并、每个词最多留 8 条。\n" +
                    "例句：分「普通 / 四级 / 六级」三档，三档分别缓存、互不覆盖；" +
                    "生成的句子可以复制，也可以「导出 txt」存到手机文件里（还能一次性导出三档）。\n" +
                    "生成记录：每次生成的句子都带时间戳留在 App 里，可按天翻回去看、长按删除、一键全量复制。\n" +
                    "短文：也分「普通 / 四级 / 六级」三档（60–90 / 90–130 / 130–180 词），同一天三份各存各的。\n" +
                    "入口：首页统计行、侧滑菜单「错词统计」「高频词例句」「生成记录」、底部「复习」。\n\n" +
                    "所有数据只保存在本机，不会上传到任何服务器（生成短文、例句、近义词、派生词时只会把你记错的单词发给你选定的那家 AI：DeepSeek 或腾讯混元）。\n\n" +
                    "来源声明：本 App 基于开源项目 Capturewords（作者：吴诗林，GitHub：540Wu/Capturewords，MIT 许可）二次开发，" +
                    "原项目的抓词、短文、复习、统计、宠物等基础功能均为原作者作品；v1.1 起的 AI 双通道、例句分档、精讲卡、句子拆骨、" +
                    "四六级套题、派生词全量词库等扩展由 cool7019 添加，原作者不对修改后的版本负责。"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    override fun onBackPressed() {
        if (drawerLayout.isDrawerOpen(navView)) {
            drawerLayout.closeDrawers()
            return
        }
        if (currentTag != "home") {
            bottomNav.selectedItemId = R.id.nav_home
            showTab("home", "错词捕手")
            return
        }
        super.onBackPressed()
    }
}
