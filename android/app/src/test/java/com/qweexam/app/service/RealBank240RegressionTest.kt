package com.qweexam.app.service

import com.qweexam.app.data.db.QuestionEntity
import com.qweexam.app.data.parser.Normalizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v2.9 回归：真实题库（0f708152...xlsx）中“已作答状态选项字母被对勾替代 → 选项文字被拼进题干”
 * 导致 1 题误答（276→167）与 4 题歧义（184/261/268/274）的 5 道题回放。
 * 规则：
 * - 识别到屏幕题型时，优先同题型候选；
 * - 未识别到题型/过滤为空时自动回退全量，最坏返回“有歧义”提示而不是错误答案。
 */
class RealBank240RegressionTest {

    private fun q(
        seq: String, qtype: String, stem: String, answer: String,
        opts: Map<String, String> = emptyMap()
    ): QuestionEntity = QuestionEntity(
        bankId = 1, seq = seq, qtype = qtype, stem = stem,
        stemNorm = Normalizer.normalize(stem),
        optionA = opts["A"], optionB = opts["B"], optionC = opts["C"], optionD = opts["D"],
        answer = answer
    )

    // 真实题库中与 5 个问题相关的题目（保留原题干/选项/答案）
    private val q155 = q("155", "单选", "车站和列车服务人员应掌握必要的（ ）。", "D",
        mapOf("A" to "消防知识", "B" to "设备维修技能", "C" to "心理学知识", "D" to "急救知识和技能"))
    private val q162 = q("162", "单选", "运营单位应在车站出入口、站厅、站台显著位置设置（ ）。", "B",
        mapOf("A" to "商业广告", "B" to "公告栏", "C" to "自助售票机", "D" to "乘客休息区"))
    private val q167 = q("167", "单选", "服务人员应按规定着装，正确佩戴（ ）。", "D",
        mapOf("A" to "工号牌", "B" to "安全帽", "C" to "对讲机", "D" to "服务标志"))
    private val q184 = q("184", "单选", "车站的生活福利、商业和便民服务设施不应对（ ）产生干扰。", "A",
        mapOf("A" to "车站客流", "B" to "员工工作", "C" to "设备运行", "D" to "列车正点"))
    private val q261 = q("261", "多选", "站台门发生故障无法关闭时，应（ ）。", "AB",
        mapOf("A" to "安排专人值守", "B" to "做好安全防护", "C" to "申请列车越站通过", "D" to "立即停运"))
    private val q268 = q("268", "多选", "安全服务设施设备，运营单位应在车站内配备急救箱，车站和列车服务人员\n应掌握必要的（ ）。", "AB",
        mapOf("A" to "急救知识", "B" to "急救技能", "C" to "救护器材维修技巧", "D" to "治安防范技巧"))
    private val q271 = q("271", "多选", "车站的生活福利、商业和便民服务设施（ ）。", "AB",
        mapOf("A" to "应设置相应标志引导\n乘客使用", "B" to "不应对车站客流产生\n干扰", "C" to "可在疏散通道布设", "D" to "可随意设置"))
    private val q274 = q("274", "多选", "运营单位应在车站出入口、站厅、站台显著位置设置公告栏，告知乘客的服务基本信息包括（ ）。", "ABCD",
        mapOf("A" to "城市轨道交通网络示意图", "B" to "线路站名标识", "C" to "票价票种信息", "D" to "首末班车时刻"))
    private val q276 = q("276", "多选", "服务人员应（ ）。", "ABCD",
        mapOf("A" to "按规定着装", "B" to "正确佩戴服务标志", "C" to "坚守岗位", "D" to "严格遵守规章制度"))
    private val q346 = q("346", "判断", "站台门发生故障无法关闭时，应安排专人值守，做好安全防护。（  ）", "正确")

    private val bank = listOf(q155, q162, q167, q184, q261, q268, q271, q274, q276, q346)

    private fun polluted(vararg parts: String): String = parts.joinToString("")

    @Test
    fun q276_multiWithType_hitsSelfInsteadOfSingle167() {
        val screen = polluted(
            "服务人员应（ ）。", "按规定着装", "正确佩戴服务标志", "坚守岗位", "严格遵守规章制度"
        )
        val r = AnswerMatcher.match(screen, bank, screenQtype = "多选")
        assertEquals("ok", r.status)
        assertEquals("contain", r.mode)
        assertEquals("276", r.question?.seq)
        assertEquals("ABCD", r.bankAnswer)
        assertEquals("1.按规定着装 2.正确佩戴服务标志 3.坚守岗位 4.严格遵守规章制度", r.display)
    }

    @Test
    fun q276_typeUnavailable_fallsBackToAmbiguousNotWrongAnswer() {
        val screen = polluted(
            "服务人员应（ ）。", "按规定着装", "正确佩戴服务标志", "坚守岗位", "严格遵守规章制度"
        )
        val r = AnswerMatcher.match(screen, bank)
        // 读不到题型时不能误给单选 167 的 D，而是提示人工判断
        assertEquals("ambiguous", r.status)
        assertNotEquals("D", r.bankAnswer)
        assertTrue(r.display.contains("歧义"))
    }

    @Test
    fun q276_cleanStem_exactMatchWithoutType() {
        val r = AnswerMatcher.match("服务人员应（ ）。", bank)
        assertEquals("exact", r.mode)
        assertEquals("276", r.question?.seq)
        assertEquals("ABCD", r.bankAnswer)
    }

    @Test
    fun q276_wrongScreenType_fallsBackWithoutBreaking() {
        // 题型识别错/题库与屏幕题型不一致时，软过滤回退全量，不出现“未命中”
        val r = AnswerMatcher.match("服务人员应（ ）。", bank, screenQtype = "判断")
        assertEquals("ok", r.status)
        assertEquals("276", r.question?.seq)
    }

    @Test
    fun q184_withType_hitsSelf() {
        val screen = polluted(
            "车站的生活福利、商业和便民服务设施不应对（ ）产生干扰。",
            "车站客流", "员工工作", "设备运行", "列车正点"
        )
        val r = AnswerMatcher.match(screen, bank, screenQtype = "单选")
        assertEquals("ok", r.status)
        assertEquals("184", r.question?.seq)
        assertEquals("A", r.bankAnswer)
        assertEquals("车站客流", r.display)
    }

    @Test
    fun q261_withType_hitsSelf() {
        val screen = polluted(
            "站台门发生故障无法关闭时，应（ ）。",
            "安排专人值守", "做好安全防护", "申请列车越站通过", "立即停运"
        )
        val r = AnswerMatcher.match(screen, bank, screenQtype = "多选")
        assertEquals("ok", r.status)
        assertEquals("261", r.question?.seq)
        assertEquals("AB", r.bankAnswer)
        assertEquals("1.安排专人值守 2.做好安全防护", r.display)
    }

    @Test
    fun q268_withType_hitsSelf() {
        val screen = polluted(
            "安全服务设施设备，运营单位应在车站内配备急救箱，车站和列车服务人员\n应掌握必要的（ ）。",
            "急救知识", "急救技能", "救护器材维修技巧", "治安防范技巧"
        )
        val r = AnswerMatcher.match(screen, bank, screenQtype = "多选")
        assertEquals("ok", r.status)
        assertEquals("268", r.question?.seq)
        assertEquals("AB", r.bankAnswer)
        assertEquals("1.急救知识 2.急救技能", r.display)
    }

    @Test
    fun q274_withType_hitsSelf() {
        val screen = polluted(
            "运营单位应在车站出入口、站厅、站台显著位置设置公告栏，告知乘客的服务基本信息包括（ ）。",
            "城市轨道交通网络示意图", "线路站名标识", "票价票种信息", "首末班车时刻"
        )
        val r = AnswerMatcher.match(screen, bank, screenQtype = "多选")
        assertEquals("ok", r.status)
        assertEquals("274", r.question?.seq)
        assertEquals("ABCD", r.bankAnswer)
        assertEquals("1.城市轨道交通网络示意图 2.线路站名标识 3.票价票种信息 4.首末班车时刻", r.display)
    }

    @Test
    fun allFive_withoutType_neverReturnWrongQuestion() {
        val cases = listOf(
            q184 to polluted(q184.stem, "车站客流", "员工工作", "设备运行", "列车正点"),
            q261 to polluted(q261.stem, "安排专人值守", "做好安全防护", "申请列车越站通过", "立即停运"),
            q268 to polluted(q268.stem, "急救知识", "急救技能", "救护器材维修技巧", "治安防范技巧"),
            q274 to polluted(q274.stem, "城市轨道交通网络示意图", "线路站名标识", "票价票种信息", "首末班车时刻"),
            q276 to polluted(q276.stem, "按规定着装", "正确佩戴服务标志", "坚守岗位", "严格遵守规章制度")
        )
        for ((target, screen) in cases) {
            val r = AnswerMatcher.match(screen, bank)
            // 题型缺失时：要么命中自己（268 靠前缀优先），要么明确提示歧义；绝不返回别的题的答案
            assertTrue(
                "q${target.seq} 缺题型时返回了错误答案：${r.question?.seq} / ${r.bankAnswer}",
                r.status != "ok" || r.question?.seq == target.seq
            )
        }
    }
}
