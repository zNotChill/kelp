package me.znotchill.kelp.dialects

object SqliteDialect : Dialect {
    override fun quoteIdentifier(name: String) = "\"$name\""
    override fun jsonType() = "TEXT"
    override fun existingColumnsSql(table: String) =
        "SELECT name FROM pragma_table_info('$table');"

    override fun upsertClause(conflict: List<String>, update: List<String>): String {
        val target = conflict.joinToString(", ")
        return if (update.isEmpty()) "ON CONFLICT ($target) DO NOTHING"
        else "ON CONFLICT ($target) DO UPDATE SET " +
                update.joinToString(", ") { "$it = EXCLUDED.$it" }
    }
}