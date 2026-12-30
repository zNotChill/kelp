package me.znotchill.kelp.dialects

interface Dialect {
    fun quoteIdentifier(name: String): String
    fun jsonType(): String
    fun existingColumnsSql(table: String): String
    fun upsertClause(conflict: List<String>, update: List<String>): String
}