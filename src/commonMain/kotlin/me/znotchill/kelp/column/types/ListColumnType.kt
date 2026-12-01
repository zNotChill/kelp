package me.znotchill.kelp.column.types

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import me.znotchill.kelp.column.ColumnType
import me.znotchill.kelp.dialects.Dialect
import me.znotchill.kelp.dialects.MySqlDialect

class ListColumnType<T>(
    private val elementType: ColumnType<T>
) : ColumnType<List<T>> {

    override val serializer = ListSerializer(elementType.serializer)

    override fun sqlType(dialect: Dialect): String =
        when (dialect) {
            MySqlDialect -> "JSON"
            else -> "TEXT"
        }

    override fun toDatabase(value: List<T>, dialect: Dialect): Any? =
        Json.encodeToString(serializer, value)

    override fun fromDatabase(value: Any?, dialect: Dialect): List<T> =
        Json.decodeFromString(serializer, value.toString())
}