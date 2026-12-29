package com.qweexam.app.data.parser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 列映射校验（v2.8：重复角色/互斥列报错） */
class ColumnMappingRulesTest {

    @Test
    fun validMapping_buildsIndexMap() {
        val m = ColumnMappingRules.buildMapping(
            listOf(ColumnRoles.SEQ, ColumnRoles.QTYPE, ColumnRoles.STEM, ColumnRoles.ANSWER)
        )
        assertEquals(mapOf("序号" to 0, "题型" to 1, "题目" to 2, "答案" to 3), m)
    }

    @Test
    fun ignoreColumnsSkipped() {
        val m = ColumnMappingRules.buildMapping(
            listOf(ColumnRoles.STEM, ColumnRoles.IGNORE, ColumnRoles.ANSWER)
        )
        assertEquals(mapOf("题目" to 0, "答案" to 2), m)
    }

    @Test
    fun duplicateRole_rejected() {
        val e = runCatching {
            ColumnMappingRules.buildMapping(
                listOf(ColumnRoles.STEM, ColumnRoles.STEM, ColumnRoles.ANSWER)
            )
        }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException)
        assertTrue(e!!.message!!.contains("重复"))
    }

    @Test
    fun missingStemOrAnswer_rejected() {
        assertTrue(runCatching {
            ColumnMappingRules.buildMapping(listOf(ColumnRoles.QTYPE, ColumnRoles.ANSWER))
        }.exceptionOrNull() is IllegalArgumentException)
        assertTrue(runCatching {
            ColumnMappingRules.buildMapping(listOf(ColumnRoles.QTYPE, ColumnRoles.STEM))
        }.exceptionOrNull() is IllegalArgumentException)
    }

    @Test
    fun singleOptionAndLetterOptions_conflict() {
        val e = runCatching {
            ColumnMappingRules.buildMapping(
                listOf(ColumnRoles.STEM, ColumnRoles.OPTIONS_SINGLE, ColumnRoles.OPTION_A, ColumnRoles.ANSWER)
            )
        }.exceptionOrNull()
        assertTrue(e is IllegalArgumentException)
        assertTrue(e!!.message!!.contains("二选一"))
    }

    @Test
    fun letterOptionsOnly_allowed() {
        val m = ColumnMappingRules.buildMapping(
            listOf(ColumnRoles.STEM, ColumnRoles.OPTION_A, ColumnRoles.OPTION_B, ColumnRoles.ANSWER)
        )
        assertEquals(1, m["选项A"])
        assertNull(m["选项"])
    }
}
