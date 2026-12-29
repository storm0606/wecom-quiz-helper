package com.qweexam.app.data.repository

import androidx.room.withTransaction
import com.qweexam.app.data.db.AppDatabase
import com.qweexam.app.data.db.AppSettingsKeys
import com.qweexam.app.data.db.BankEntity
import com.qweexam.app.data.db.QuestionEntity
import com.qweexam.app.data.parser.BankParser
import com.qweexam.app.data.parser.Normalizer
import com.qweexam.app.data.parser.Question

/** 题库导入/查询仓库：解析 → 归一化 → 入库 */
class BankRepository(val db: AppDatabase) {

    /** 导入题库：解析文件并写入数据库，返回入库题数（v2.8：整库事务，失败不留半截数据） */
    suspend fun importBank(
        fileName: String,
        data: ByteArray,
        mapping: Map<String, Int>? = null,
        onProgress: ((Int) -> Unit)? = null
    ): Pair<Long, Int> {
        val questions = BankParser.loadBank(fileName, data, mapping)
        // 0 题直接抛错，不建空题库记录（v2.3 修复：避免残留"XX 0 题"垃圾行）
        if (questions.isEmpty()) {
            throw IllegalArgumentException("未解析到任何题目，请检查列映射或文件格式")
        }
        val (bankId, count) = db.withTransaction {
            val id = db.bankDao().insert(
                BankEntity(name = fileName.substringBeforeLast('.'), filePath = fileName, questionCount = questions.size)
            )
            val entities = questions.map { it.toEntity(id) }
            // 分批插入，避免大题库一次性事务过大
            entities.chunked(500).forEach { chunk ->
                db.questionDao().insertAll(chunk)
                onProgress?.invoke(chunk.size)
            }
            id to entities.size
        }
        // 通知匹配缓存失效（v1.7：服务运行期间导入新题库也能立即匹配到）
        AnswerRepository.invalidateCache()
        return bankId to count
    }

    /** 解析预览（不入库）：返回题目列表（用于手动列映射后的重新解析） */
    fun parse(fileName: String, data: ByteArray, mapping: Map<String, Int>? = null): List<Question> =
        BankParser.loadBank(fileName, data, mapping)

    /** 删除题库及其题目（v2.8：事务删除 + 失效匹配缓存 + 清理指向已删题库的当前题库设置） */
    suspend fun deleteBank(id: Long) {
        db.withTransaction {
            db.questionDao().deleteByBank(id)
            db.bankDao().delete(id)
            if (db.appSettingsDao().get(AppSettingsKeys.CURRENT_BANK_ID) == id.toString()) {
                db.appSettingsDao().put(AppSettingsKeys.CURRENT_BANK_ID, "")
            }
        }
        // 运行中的无障碍服务可能仍缓存着旧题目列表，必须失效
        AnswerRepository.invalidateCache()
    }

    /** 重命名题库 */
    suspend fun renameBank(id: Long, name: String) = db.bankDao().rename(id, name)

    private fun Question.toEntity(bankId: Long): QuestionEntity = QuestionEntity(
        bankId = bankId,
        seq = seq,
        qtype = type.label,
        stem = stem,
        stemNorm = Normalizer.normalize(stem),
        optionA = options["A"],
        optionB = options["B"],
        optionC = options["C"],
        optionD = options["D"],
        optionE = options["E"],
        optionF = options["F"],
        answer = answer
    )
}
