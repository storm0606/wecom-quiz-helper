package com.qweexam.app.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

/** 各题库题目数（列表页一次聚合查询，避免 N+1，v2.8） */
data class BankCount(val bankId: Long, val count: Int)

/** 各题型题目数（题库预览页聚合查询，v2.8） */
data class TypeCount(val qtype: String, val count: Int)

@Dao
interface QuestionDao {

    @Insert
    suspend fun insertAll(questions: List<QuestionEntity>)

    @Query("SELECT COUNT(*) FROM questions WHERE bankId = :bankId")
    suspend fun countByBank(bankId: Long): Int

    /** 全部题库题目总数（v2.0：首页显示用，避免全表加载） */
    @Query("SELECT COUNT(*) FROM questions")
    suspend fun countAll(): Int

    @Query("SELECT bankId, COUNT(*) AS count FROM questions GROUP BY bankId")
    suspend fun countsByBank(): List<BankCount>

    @Query("SELECT qtype, COUNT(*) AS count FROM questions WHERE bankId = :bankId GROUP BY qtype")
    suspend fun countsByType(bankId: Long): List<TypeCount>

    @Query("SELECT * FROM questions WHERE bankId = :bankId ORDER BY id")
    suspend fun getByBank(bankId: Long): List<QuestionEntity>

    /** 预览页抽样：按题型取前 N 题（v2.8：不再整库加载） */
    @Query("SELECT * FROM questions WHERE bankId = :bankId AND qtype = :qtype ORDER BY id LIMIT :limit")
    suspend fun getByBankTypeLimit(bankId: Long, qtype: String, limit: Int): List<QuestionEntity>

    /** 合并所有题库（v1.2：all 模式） */
    @Query("SELECT * FROM questions")
    suspend fun getAll(): List<QuestionEntity>

    @Query("DELETE FROM questions WHERE bankId = :bankId")
    suspend fun deleteByBank(bankId: Long)
}
