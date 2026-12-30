package me.znotchill.kelp.column

enum class ReferentialAction(val sql: String) {
    NO_ACTION("NO ACTION"),
    RESTRICT("RESTRICT"),
    CASCADE("CASCADE"),
    SET_NULL("SET NULL"),
    SET_DEFAULT("SET DEFAULT"),
}

data class ForeignKey(
    val column: Column<*>,
    val target: Column<*>,
    val onDelete: ReferentialAction = ReferentialAction.NO_ACTION,
    val onUpdate: ReferentialAction = ReferentialAction.NO_ACTION,
) {
    fun referencesClause(): String = buildString {
        append("REFERENCES ${target.model.tableName}(${target.name})")
        if (onDelete != ReferentialAction.NO_ACTION) append(" ON DELETE ${onDelete.sql}")
        if (onUpdate != ReferentialAction.NO_ACTION) append(" ON UPDATE ${onUpdate.sql}")
    }

    fun statement(): String = "FOREIGN KEY (${column.name}) ${referencesClause()}"
}