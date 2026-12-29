package com.qweexam.app.data.parser

/**
 * 列映射校验（v2.8 抽为纯函数，可 JVM 单测）。
 * 规则：
 * - 忽略列不参与映射；
 * - 每个角色只能映射到一列（重复指定直接报错，不再静默覆盖）；
 * - 必须包含「题目」与「答案」；
 * - 不能同时选「选项」单列与「选项A–F」独立列（两者互斥，否则单列选项会被静默忽略）。
 */
object ColumnMappingRules {

    private val LETTER_OPTIONS = ('A'..'F').map { "选项$it" }.toSet()

    fun buildMapping(roles: List<String>): Map<String, Int> {
        val mapping = HashMap<String, Int>()
        for ((colIdx, role) in roles.withIndex()) {
            if (role == ColumnRoles.IGNORE) continue
            if (!ColumnRoles.ALL.contains(role)) {
                throw IllegalArgumentException("未知的列角色：$role")
            }
            if (mapping.containsKey(role)) {
                throw IllegalArgumentException("列角色「$role」重复指定，请每列只选一种角色")
            }
            mapping[role] = colIdx
        }
        if (!mapping.containsKey(ColumnRoles.STEM)) {
            throw IllegalArgumentException("必须指定至少一列为「题目」")
        }
        if (!mapping.containsKey(ColumnRoles.ANSWER)) {
            throw IllegalArgumentException("必须指定至少一列为「答案」")
        }
        val hasSingle = mapping.containsKey(ColumnRoles.OPTIONS_SINGLE)
        val hasLetter = mapping.keys.any { it in LETTER_OPTIONS }
        if (hasSingle && hasLetter) {
            throw IllegalArgumentException("不能同时选择「选项」单列与「选项A-F」列，请二选一")
        }
        return mapping
    }
}
