package com.shilin.cuoci

import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * 极简 .docx 生成器。
 *
 * 为什么不用第三方库：docx 本质就是一个 zip，里面塞几份 OOXML。这套题只需要
 * 「标题 / 正文段落 / 题目 / 分页」四种东西，手写 document.xml 一百来行，
 * 比引入 Apache POI（十几 MB、还会和 compileSdk 31 打架）便宜太多。
 */
object ExamDocx {

    private const val SZ_BODY = 21      // 10.5pt
    private const val SZ_SMALL = 18     // 9pt
    private const val SZ_HEAD = 26      // 13pt
    private const val SZ_TITLE = 36     // 18pt

    fun fileName(item: ExamStore.Item): String {
        val lv = ExamGen.levelName(item.level)
        val t = ExamGen.typeName(item.type).replace(" ", "")
        return lv + "阅读套题-" + item.day + "-" + t + ".docx"
    }

    fun writeToFile(item: ExamStore.Item, f: File) {
        FileOutputStream(f).use { write(item, it) }
    }

    fun write(item: ExamStore.Item, out: OutputStream) {
        val zip = ZipOutputStream(out)
        entry(zip, "[Content_Types].xml", contentTypes())
        entry(zip, "_rels/.rels", rels())
        entry(zip, "docProps/core.xml", core(item))
        entry(zip, "word/document.xml", document(item))
        zip.close()
    }

    private fun entry(zip: ZipOutputStream, name: String, xml: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(xml.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun contentTypes(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
<Default Extension="xml" ContentType="application/xml"/>
<Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>
</Types>"""

    private fun rels(): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
<Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
<Relationship Id="rId2" Type="http://schemas.openxmlformats.org/package/2006/relationships/metadata/core-properties" Target="docProps/core.xml"/>
</Relationships>"""

    private fun core(item: ExamStore.Item): String = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<cp:coreProperties xmlns:cp="http://schemas.openxmlformats.org/package/2006/metadata/core-properties"
 xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:title>""" + esc(ExamGen.levelName(item.level) + "阅读套题") + """</dc:title>
<dc:creator>错词捕手 Cuoci</dc:creator>
</cp:coreProperties>"""

    // ==================== 正文 ====================

    private fun document(item: ExamStore.Item): String {
        val b = StringBuilder()
        b.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>""")

        b.append(p("大学英语" + ExamGen.levelName(item.level) + " · 阅读专项练习", SZ_TITLE, bold = true, align = "center", after = 60))
        b.append(p("错词捕手 Cuoci 生成 · " + item.day + " · " + ExamGen.typeName(item.type), SZ_SMALL, align = "center", after = 240))

        val hasLong = item.longParas.isNotEmpty()
        val hasCare = item.care.isNotEmpty()

        if (hasLong) {
            b.append(p("Part I　长篇阅读（段落信息匹配）", SZ_HEAD, bold = true, before = 120, after = 100))
            b.append(p("Directions: In this section, you are going to read a passage with ten statements attached to it. " +
                "Each statement contains information given in one of the paragraphs. Identify the paragraph from which the information is derived. " +
                "You may choose a paragraph more than once. Each paragraph is marked with a letter. Answer the questions by choosing the corresponding letter.",
                SZ_SMALL, italic = true, align = "both", after = 160))
            if (item.longTitle.isNotBlank()) b.append(p(item.longTitle, SZ_BODY, bold = true, align = "center", after = 120))
            for (para in item.longParas) b.append(p(para, SZ_BODY, after = 100, line = 300))
            b.append(p("Questions 36–45", SZ_BODY, bold = true, before = 160, after = 100))
            for ((i, s) in item.longStmts.withIndex()) {
                b.append(p((36 + i).toString() + ".　" + ExamGen.cleanStem(s.stem) + "　（　　）", SZ_BODY, after = 80, line = 300))
            }
        }

        if (hasCare) {
            val part = if (hasLong) "Part II" else "Part I"
            b.append(p(part + "　仔细阅读（Section C）", SZ_HEAD, bold = true, before = 320, after = 160))
            var no = 46
            for ((i, c) in item.care.withIndex()) {
                val label = if (c.title.isNotBlank()) c.title else if (i == 0) "Passage One" else "Passage Two"
                b.append(p(label, SZ_BODY, bold = true, before = 160, after = 100))
                for (para in c.body.split(Regex("\n+"))) {
                    if (para.trim().isNotEmpty()) b.append(p(para.trim(), SZ_BODY, after = 100, line = 300))
                }
                for (q in c.qs) {
                    b.append(p(no.toString() + ".　" + ExamGen.cleanStem(q.stem), SZ_BODY, before = 100, after = 40, line = 300))
                    for (o in q.opts) b.append(p(o, SZ_BODY, after = 20, line = 300))
                    no++
                }
            }
        }

        b.append(pageBreak())
        b.append(p("答案与解析", SZ_TITLE, bold = true, align = "center", after = 200))

        if (hasLong) {
            b.append(p("Part I　长篇阅读（36–45）", SZ_HEAD, bold = true, after = 100))
            val keys = ArrayList<String>()
            for (s in item.longStmts) keys.add(s.answer)
            b.append(p("答案：" + keys.joinToString("  "), SZ_BODY, bold = true, after = 140))
            for ((i, s) in item.longStmts.withIndex()) {
                b.append(p((36 + i).toString() + ". " + s.answer, SZ_BODY, bold = true, before = 80, after = 20, line = 300))
                b.append(p(s.stem, SZ_SMALL, after = 20, line = 300))
                if (s.why.isNotBlank()) b.append(p("解析：" + why(s.why), SZ_SMALL, after = 60, line = 300))
            }
        }

        if (hasCare) {
            b.append(p("Part " + (if (hasLong) "II" else "I") + "　仔细阅读（46–55）", SZ_HEAD, bold = true, before = 240, after = 100))
            var no = 46
            for (c in item.care) {
                for (q in c.qs) {
                    b.append(p(no.toString() + ". " + q.answer, SZ_BODY, bold = true, before = 60, after = 20, line = 300))
                    if (q.why.isNotBlank()) b.append(p("解析：" + why(q.why), SZ_SMALL, after = 40, line = 300))
                    no++
                }
            }
        }

        b.append("""<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1418" w:right="1418" w:bottom="1418" w:left="1418"/></w:sectPr>""")
        b.append("</w:body></w:document>")
        return b.toString()
    }

    /** 一个段落：size 用半磅（21 = 10.5pt）。 */
    private fun p(
        text: String,
        size: Int,
        bold: Boolean = false,
        italic: Boolean = false,
        align: String? = null,
        after: Int = 80,
        before: Int = 0,
        line: Int = 360
    ): String {
        val ppr = StringBuilder("<w:pPr>")
        ppr.append("<w:spacing w:before=\"").append(before).append("\" w:after=\"").append(after)
            .append("\" w:line=\"").append(line).append("\" w:lineRule=\"auto\"/>")
        if (align != null) ppr.append("<w:jc w:val=\"").append(align).append("\"/>")
        ppr.append("</w:pPr>")

        val rpr = StringBuilder("<w:rPr>")
        rpr.append("<w:rFonts w:ascii=\"Times New Roman\" w:hAnsi=\"Times New Roman\" w:eastAsia=\"宋体\"/>")
        if (bold) rpr.append("<w:b/>")
        if (italic) rpr.append("<w:i/>")
        rpr.append("<w:sz w:val=\"").append(size).append("\"/><w:szCs w:val=\"").append(size).append("\"/>")
        rpr.append("</w:rPr>")

        return "<w:p>" + ppr + "<w:r>" + rpr + "<w:t xml:space=\"preserve\">" + esc(text) + "</w:t></w:r></w:p>"
    }

    /** 模型常在解析开头自带「解析：」「中文解析：」，再拼一次就成了「解析：中文解析：…」。 */
    private fun why(s: String): String {
        var t = s.trim()
        while (true) {
            t = t.removePrefix("中文解析：").removePrefix("中文解析:").removePrefix("解析：").removePrefix("解析:").trim()
            if (!t.startsWith("中文解析") && !t.startsWith("解析")) break
        }
        return t
    }

    private fun pageBreak(): String = """<w:p><w:r><w:br w:type="page"/></w:r></w:p>"""

    private fun esc(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

    // ==================== 纯文本：复制用 ====================

    fun plainQuestions(item: ExamStore.Item): String {
        val b = StringBuilder()
        b.append("大学英语").append(ExamGen.levelName(item.level)).append(" 阅读专项练习\n")
        b.append(item.day).append(" · ").append(ExamGen.typeName(item.type)).append("\n\n")
        if (item.longParas.isNotEmpty()) {
            b.append("【长篇阅读 段落信息匹配】\n")
            b.append("Questions 36-45：从 A-O 中选出每条信息对应的段落，可重复。\n\n")
            for (para in item.longParas) b.append(para).append("\n\n")
            for ((i, s) in item.longStmts.withIndex()) b.append(36 + i).append(". ").append(ExamGen.cleanStem(s.stem)).append("  (    )\n")
            b.append("\n")
        }
        if (item.care.isNotEmpty()) {
            b.append("【仔细阅读】\n\n")
            var no = 46
            for ((i, c) in item.care.withIndex()) {
                b.append(if (c.title.isNotBlank()) c.title else if (i == 0) "Passage One" else "Passage Two").append("\n\n")
                b.append(c.body).append("\n\n")
                for (q in c.qs) {
                    b.append(no).append(". ").append(ExamGen.cleanStem(q.stem)).append("\n")
                    for (o in q.opts) b.append("   ").append(o).append("\n")
                    no++
                }
                b.append("\n")
            }
        }
        return b.toString()
    }

    fun plainAnswers(item: ExamStore.Item): String {
        val b = StringBuilder()
        b.append("大学英语").append(ExamGen.levelName(item.level)).append(" 阅读专项 · 答案与解析\n\n")
        if (item.longStmts.isNotEmpty()) {
            b.append("长篇阅读 36-45：")
            b.append(item.longStmts.joinToString("  ") { it.answer })
            b.append("\n\n")
            for ((i, s) in item.longStmts.withIndex()) {
                b.append(36 + i).append(". ").append(s.answer).append("　").append(ExamGen.cleanStem(s.stem)).append("\n")
                if (s.why.isNotBlank()) b.append("   解析：").append(why(s.why)).append("\n")
            }
            b.append("\n")
        }
        if (item.care.isNotEmpty()) {
            b.append("仔细阅读 46-55：")
            val keys = ArrayList<String>()
            for (c in item.care) for (q in c.qs) keys.add(q.answer)
            b.append(keys.joinToString("  ")).append("\n\n")
            var no = 46
            for (c in item.care) for (q in c.qs) {
                b.append(no).append(". ").append(q.answer).append("\n")
                if (q.why.isNotBlank()) b.append("   解析：").append(why(q.why)).append("\n")
                no++
            }
        }
        return b.toString()
    }
}
