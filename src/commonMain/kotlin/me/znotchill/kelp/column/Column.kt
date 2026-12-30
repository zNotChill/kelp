package me.znotchill.kelp.column

import me.znotchill.kelp.Database
import me.znotchill.kelp.Model

open class Column<T>(
    val model: Model<*>,
    val name: String,
    val type: ColumnType<T>,
    var nullable: Boolean = false,
    var primaryKey: Boolean = false,
    var foreignKey: ForeignKey? = null,
) {
    fun nullable(): Column<T?> {
        nullable = true

        @Suppress("UNCHECKED_CAST")
        return this as Column<T?>
    }

    fun primaryKey(): Column<T> {
        primaryKey = true
        return this
    }

    fun references(
        target: Column<*>,
        onDelete: ReferentialAction = ReferentialAction.NO_ACTION,
        onUpdate: ReferentialAction = ReferentialAction.NO_ACTION,
    ): Column<T> {
        foreignKey = ForeignKey(this, target, onDelete, onUpdate)
        return this
    }

    fun statement(db: Database): String = buildString {
        append(name)
        append(" ")
        append(type.sqlType(db.dialect))

        if (!nullable) {
            append(" NOT NULL")
        }

        if (primaryKey) {
            append(" PRIMARY KEY")
        }
    }
}