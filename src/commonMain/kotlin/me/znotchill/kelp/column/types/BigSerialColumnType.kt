package me.znotchill.kelp.column.types

import me.znotchill.kelp.column.ColumnType
import me.znotchill.kelp.dialects.Dialect
import me.znotchill.kelp.dialects.MySqlDialect
import me.znotchill.kelp.dialects.PostgresDialect
import me.znotchill.kelp.dialects.SqliteDialect

object BigSerialColumnType : ColumnType<Long> by LongColumnType {
    override fun sqlType(dialect: Dialect): String = when (dialect) {
        is PostgresDialect -> "BIGSERIAL"
        is MySqlDialect -> "BIGINT AUTO_INCREMENT"
        is SqliteDialect -> "INTEGER"
        else -> "BIGINT"
    }
}