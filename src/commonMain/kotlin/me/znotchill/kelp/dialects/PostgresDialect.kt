package me.znotchill.kelp.dialects

object PostgresDialect : Dialect {
    override fun quoteIdentifier(name: String) = "\"$name\""
    override fun jsonType() = "TEXT"
    override fun existingColumnsSql(table: String) =
        "SELECT column_name AS name FROM information_schema.columns " +
                "WHERE table_schema = current_schema() AND table_name = '${table.lowercase()}';"

    override fun upsertClause(conflict: List<String>, update: List<String>): String {
        val target = conflict.joinToString(", ")
        return if (update.isEmpty()) "ON CONFLICT ($target) DO NOTHING"
        else "ON CONFLICT ($target) DO UPDATE SET " +
                update.joinToString(", ") { "$it = EXCLUDED.$it" }
    }
}