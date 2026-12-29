package com.qweexam.app.data.parser

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v2.8 解析器修复回归：MULRK 列号 / 多 sheet 映射兼容 / 稀疏 xlsx / 表头误判 / 选项覆盖 / GBK CSV */
class ParserV28RegressionTest {

    // ---------- 选项分隔 / 题型推断 / 表头识别 ----------

    @Test
    fun splitOptions_mixedPrefix_doesNotOverwrite() {
        val opts = BankParser.splitOptions("A、正线 |B、停车场 |车辆段")
        assertEquals(mapOf("A" to "正线", "B" to "停车场", "C" to "车辆段"), opts)
    }

    @Test
    fun inferQtype_unknownExplicitType_fallsBackToInference() {
        val four = mapOf("A" to "a", "B" to "b", "C" to "c", "D" to "d")
        assertEquals(QuestionType.MULTI, BankParser.inferQtype("不定项选择", "AB", four))
        assertEquals(QuestionType.SINGLE, BankParser.inferQtype("其他", "B", four))
        assertEquals(QuestionType.SHORT, BankParser.inferQtype("其他", "大运量、准点", emptyMap()))
    }

    @Test
    fun findHeaderRow_dataRowWithKeyword_isNotHeader() {
        // 无表头数据行题干里含“题目/答案/题型”字样，不应被当成表头
        val rows = listOf(
            listOf("1", "关于题目分类说法正确的是（）", "A", "A"),
            listOf("2", "答案统一由调度台发布（）", "A", "A")
        )
        assertNull(BankParser.findHeaderRow(rows))
        // 真正的表头（整格等于别名，≥2 列）仍能识别
        assertEquals(
            0,
            BankParser.findHeaderRow(listOf(listOf("题目类型", "题目标题", "题目答案", "选项A")))
        )
        assertEquals(0, BankParser.findHeaderRow(listOf(listOf("题目", "答案"), listOf("q", "A"))))
    }

    @Test
    fun csv_gbkEncoded_decodedCorrectly() {
        val text = "题目,答案\n隧道内发生火灾时应如何处置？,A\n"
        val gbk = text.toByteArray(java.nio.charset.Charset.forName("GBK"))
        val rows = BankParser.parseRows("题库.csv", gbk)
        assertEquals(2, rows.size)
        assertEquals("隧道内发生火灾时应如何处置？", rows[1][0])
        assertEquals("A", rows[1][1])
    }

    @Test
    fun csv_utf8Bom_stillSupported() {
        val body = "题目,答案\n问题一,A\n".toByteArray(Charsets.UTF_8)
        val rows = BankParser.parseRows("题库.csv", byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body)
        assertEquals("题目", rows[0][0])
        assertEquals("问题一", rows[1][0])
    }

    // ---------- xls MULRK 修复（真实题库2.xls 第 2 个 sheet） ----------

    @Test
    fun xls_realBank2_sheet2_mulrkColumnsCorrect() {
        val file = File("../../题库2.xls")
        assertTrue("题库2.xls 不存在", file.exists())
        val tables = BankParser.parseXls(file.readBytes())
        assertEquals(2, tables.size)

        val sheet0 = tables[0]
        val sheet1 = tables[1]
        // MULRK 修复前：数值被写到 ixfe=68 列，整表变成 69 列
        assertEquals("sheet1 应为 7 列（修复前为 69 列）", 7, sheet1.maxOf { it.size })
        assertEquals(13, sheet0.maxOf { it.size })

        // 第 15 行（下标 14）：原选项为空，数值 10,11,12,13 来自 MULRK → 应落在 col 3..6
        val row = sheet1[14]
        assertEquals("道岔失去表示超过（）秒时、会报警。", row[1])
        assertEquals(listOf("10", "11", "12", "13"), row.subList(3, 7))
    }

    @Test
    fun xls_multiSheet_mappingFromSheet0_autoCorrectsSheet1Options() {
        val file = File("../../题库2.xls")
        val data = file.readBytes()
        // 预览取最大 sheet，自动角色得到列映射
        val roles = BankParser.autoColumnRoles(BankParser.parseRows("题库2.xls", data))
        val mapping = roles.withIndex()
            .filter { it.value.role != ColumnRoles.IGNORE }
            .associate { it.value.role to it.index }
        val questions = BankParser.loadBank("题库2.xls", data, mapping)
        assertEquals(1129, questions.size)

        // sheet1（表头布局不同）应回退为按自己表头识别，选项列不再错位
        // （同名题在 sheet0 也存在，sheet1 的排在其后；取最后一个即 sheet1 的题目）
        val q = questions.lastOrNull { it.stem.startsWith("道岔失去表示超过") }
        assertNotNull(q)
        assertEquals("10", q!!.options["A"])
        assertEquals("11", q.options["B"])
        assertEquals("12", q.options["C"])
        assertEquals("13", q.options["D"])
        assertEquals("D", q.answer)
        assertEquals(QuestionType.SINGLE, q.type)
    }

    // ---------- xlsx 稀疏 / 多 sheet ----------

    private fun colName(idx: Int): String {
        var n = idx + 1
        val sb = StringBuilder()
        while (n > 0) {
            val r = (n - 1) % 26
            sb.insert(0, ('A' + r))
            n = (n - 1) / 26
        }
        return sb.toString()
    }

    private fun buildXlsx(sheets: List<List<List<String>>>): ByteArray {
        val buf = ByteArrayOutputStream()
        ZipOutputStream(buf).use { z ->
            sheets.forEachIndexed { idx, rows ->
                z.putNextEntry(ZipEntry("xl/worksheets/sheet${idx + 1}.xml"))
                val sb = StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                    "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>")
                rows.forEachIndexed { r, cells ->
                    sb.append("<row r=\"${r + 1}\">")
                    cells.forEachIndexed { c, v ->
                        val ref = colName(c) + (r + 1)
                        if (v.isEmpty()) {
                            sb.append("<c r=\"$ref\" s=\"1\"/>")
                        } else {
                            val esc = v.replace("&", "&amp;").replace("<", "&lt;")
                            sb.append("<c r=\"$ref\" t=\"inlineStr\"><is><t>$esc</t></is></c>")
                        }
                    }
                    sb.append("</row>")
                }
                sb.append("</sheetData></worksheet>")
                z.write(sb.toString().toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        return buf.toByteArray()
    }

    @Test
    fun xlsx_sparseStyledCells_doNotBlowUpMatrix() {
        // 含远端空格式化单元格（XFD1 / 第 1048576 行）的 xlsx：只保留有值行列
        val xml = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
            "<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\"><sheetData>" +
            "<row r=\"1\"><c r=\"A1\" t=\"inlineStr\"><is><t>题目</t></is></c>" +
            "<c r=\"B1\" t=\"inlineStr\"><is><t>答案</t></is></c><c r=\"XFD1\" s=\"99\"/></row>" +
            "<row r=\"2\"><c r=\"A2\" t=\"inlineStr\"><is><t>问题一</t></is></c>" +
            "<c r=\"B2\" t=\"inlineStr\"><is><t>A</t></is></c></row>" +
            "<row r=\"1048576\"><c r=\"A1048576\" s=\"2\"/></row>" +
            "</sheetData></worksheet>"
        val buf = ByteArrayOutputStream()
        ZipOutputStream(buf).use { z ->
            z.putNextEntry(ZipEntry("xl/worksheets/sheet1.xml"))
            z.write(xml.toByteArray(Charsets.UTF_8))
            z.closeEntry()
        }
        val rows = XlsxParser.parse(buf.toByteArray())
        assertEquals(2, rows.size)
        assertEquals(listOf("题目", "答案"), rows[0])
        assertEquals(listOf("问题一", "A"), rows[1])
    }

    @Test
    fun xlsx_multiSheet_differentLayout_mappingFallback() {
        val bytes = buildXlsx(
            listOf(
                listOf(listOf("题目", "答案"), listOf("单表题目", "A")),
                listOf(
                    listOf("题型", "题目", "选项", "答案"),
                    listOf("单选", "多表题目", "A 甲 B 乙", "B")
                )
            )
        )
        val mapping = mapOf(ColumnRoles.STEM to 0, ColumnRoles.ANSWER to 1)
        val qs = BankParser.loadBank("multi.xlsx", bytes, mapping)
        assertEquals(2, qs.size)
        val q2 = qs.first { it.stem == "多表题目" }
        assertEquals(mapOf("A" to "甲", "B" to "乙"), q2.options)
        assertEquals(QuestionType.SINGLE, q2.type)
        assertEquals("B", q2.answer)
    }
}
