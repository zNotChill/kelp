package me.znotchill.kelp

import io.github.smyrgeorge.sqlx4k.ResultSet
import io.github.smyrgeorge.sqlx4k.Statement
import kotlinx.serialization.KSerializer
import me.znotchill.kelp.column.Column
import me.znotchill.kelp.column.ColumnType
import me.znotchill.kelp.column.ColumnTypes
import me.znotchill.kelp.column.ForeignKey
import me.znotchill.kelp.column.ReferentialAction
import me.znotchill.kelp.column.nullable
import me.znotchill.kelp.column.types.BigSerialColumnType
import me.znotchill.kelp.column.types.EnumColumnType
import me.znotchill.kelp.column.types.JsonColumnType
import me.znotchill.kelp.column.types.ListColumnType
import me.znotchill.kelp.conditions.Condition
import me.znotchill.kelp.conditions.render
import me.znotchill.kelp.exceptions.InvalidTableNameException
import me.znotchill.kelp.migration.MigrationResult

open class Model<T>(
    val tableName: String,
) {
    val columns: MutableList<Column<*>> = mutableListOf()

    private val extractors: MutableMap<String, (T) -> Any?> = mutableMapOf()
    val foreignKeys: List<ForeignKey>
        get() = columns.mapNotNull { it.foreignKey }

    val dependencies: List<Model<*>>
        get() = foreignKeys.map { it.target.model }.filter { it !== this }.distinct()

    init {
        if (tableName.any { !it.isLetterOrDigit() && it != '_' })
            throw InvalidTableNameException("Invalid table name '$tableName'")
    }

    open fun decode(row: Row): T {
        throw NotImplementedError("Decode method not implemented for this model")
    }

    fun <V> registerColumn(
        name: String,
        type: ColumnType<V>,
        nullable: Boolean,
        extractor: (T) -> V
    ): Column<V> {
        require(columns.none { it.name == name }) {
            "Column '$name' already registered on table '$tableName'"
        }
        val column = Column(this, name, type, nullable = nullable)
        columns.add(column)
        extractors[name] = { extractor(it) }
        return column
    }

    private fun bindColumns(statement: Statement, db: Database, data: T): Statement {
        var s = statement
        for (column in columns) {
            @Suppress("UNCHECKED_CAST")
            val typed = column as Column<Any?>
            val raw = extractors.getValue(column.name)(data)
            s = s.bind("col_${column.name}", typed.type.toDatabase(raw, db.dialect))
        }
        return s
    }

    private fun insertSql(): String {
        val cols = columns.joinToString(", ") { it.name }
        val vals = columns.joinToString(", ") { ":col_${it.name}" }
        return "INSERT INTO $tableName ($cols) VALUES ($vals)"
    }

    fun insertStatement(db: Database, data: T): Statement =
        bindColumns(Statement.create("${insertSql()};"), db, data)

    fun upsertStatement(
        db: Database,
        data: T,
        conflict: List<Column<*>> = columns.filter { it.primaryKey },
        update: List<Column<*>>? = null,
    ): Statement {
        require(conflict.isNotEmpty()) {
            "upsert on '$tableName' needs conflict columns (no primary key defined)"
        }
        require(conflict.all { it in columns }) {
            "conflict columns must belong to '$tableName'"
        }
        val updateCols = (update ?: columns).filter { it !in conflict }
        val sql = "${insertSql()} " +
                db.dialect.upsertClause(conflict.map { it.name }, updateCols.map { it.name }) + ";"
        return bindColumns(Statement.create(sql), db, data)
    }

    suspend fun upsert(
        db: Database,
        data: T,
        conflict: List<Column<*>> = columns.filter { it.primaryKey },
        update: List<Column<*>>? = null,
    ): UpsertResult {
        require(conflict.isNotEmpty()) { "upsert on '$tableName' needs conflict columns" }
        val updateCols = (update ?: columns).filter { it !in conflict }

        fun valueFor(column: Column<*>, item: T) =
            extractors.getValue(column.name)(item)

        val where = conflict.joinToString(" AND ") { "${it.name} = :key_${it.name}" }
        var select = Statement.create("SELECT * FROM $tableName WHERE $where LIMIT 1;")
        for (c in conflict) {
            @Suppress("UNCHECKED_CAST")
            val typed = c as Column<Any?>
            select = select.bind("key_${c.name}", typed.type.toDatabase(valueFor(c, data), db.dialect))
        }
        val existing = db.driver.fetchAll(select).getOrThrow().rows
            .firstOrNull()
            ?.let { decodeRow(it, db) }

        val result = when {
            existing == null -> UpsertResult.INSERTED
            updateCols.any {
                valueFor(it, existing) != valueFor(it, data)
            } -> UpsertResult.UPDATED
            else -> return UpsertResult.UNCHANGED
        }

        db.driver.execute(upsertStatement(db, data, conflict, update)).getOrThrow()
        return result
    }


    suspend fun <M : Model<T>, T> M.where(
        db: Database,
        orderBy: Column<*>? = null,
        descending: Boolean = false,
        offset: Long = 0,
        builder: M.() -> Condition
    ): T? {
        return where(
            db = db,
            orderBy = orderBy,
            descending = descending,
            offset = offset,
            limit = 1L,
            builder = builder
        )?.firstOrNull()
    }

    suspend fun <M : Model<T>, T> M.where(
        db: Database,
        orderBy: Column<*>? = null,
        descending: Boolean = false,
        offset: Long = 0,
        limit: Long? = null,
        builder: M.() -> Condition
    ): List<T>? {
        val condition = this.builder()
        val (whereSql, params) = condition.render()

        var sql = "SELECT * FROM $tableName WHERE $whereSql"

        orderBy?.let {
            sql += " ORDER BY ${it.name} ${if (descending) "DESC" else "ASC"}"
        }

        if (offset > 0) {
            sql += " OFFSET $offset"
        }

        limit?.let {
            sql += " LIMIT $it"
        }

        sql += ";"

        var statement = Statement.create(sql)

        params.forEachIndexed { i, value ->
            statement = statement.bind("p$i", value)
        }

        val rows = db.driver.fetchAll(statement).getOrThrow()

        return if (rows.rows.isEmpty())
            emptyList()
        else rows.rows.map { row ->
            decodeRow(row, db)
        }
    }

    suspend fun insert(db: Database, data: T) {
        db.driver.execute(insertStatement(db, data)).getOrThrow()
    }

    suspend fun <M : Model<T>, T> M.update(
        db: Database,
        data: T,
        builder: M.() -> Condition
    ) {
        val condition = builder()
        val (whereSql, params) = condition.render()

        val assignments = columns.joinToString(", ") {
            "${it.name} = :col_${it.name}"
        }

        var statement = Statement.create(
            "UPDATE $tableName SET $assignments WHERE $whereSql;"
        )

        for (column in columns) {
            @Suppress("UNCHECKED_CAST")
            val typedColumn = column as Column<Any?>
            val rawValue = extractors.getValue(column.name)(data)
            val dbValue = typedColumn.type.toDatabase(rawValue, db.dialect)
            statement = statement.bind("col_${column.name}", dbValue)
        }

        params.forEachIndexed { i, value ->
            statement = statement.bind("p$i", value)
        }

        db.driver.execute(statement).getOrThrow()
    }

    inline fun <reified V : Any> Model<T>.column(
        name: String,
        noinline extractor: (T) -> V
    ): Column<V> {
        val type = ColumnTypes.baseColumnTypeFor<V>()
        return registerColumn(name, type, nullable = false, extractor)
    }

    inline fun <reified V : Any> Model<T>.nullable(
        name: String,
        noinline extractor: (T) -> V?
    ): Column<V?> {
        val type = ColumnTypes.baseColumnTypeFor<V>().nullable()
        return registerColumn(name, type, nullable = true, extractor)
    }

    inline fun <reified V : Any> Model<T>.list(
        name: String,
        noinline extractor: (T) -> List<V>
    ): Column<List<V>> {
        val type = ListColumnType(ColumnTypes.baseColumnTypeFor<V>())
        return registerColumn(name, type, nullable = false, extractor)
    }

    inline fun <reified E> enum(
        name: String,
        serializer: KSerializer<E>,
        noinline extractor: (T) -> E
    ): Column<E> where E : Enum<E> {
        return registerColumn(
            name,
            EnumColumnType(serializer, enumValues<E>()),
            nullable = false,
            extractor
        )
    }

    inline fun <V> json(
        name: String,
        serializer: KSerializer<V>,
        noinline extractor: (T) -> V
    ): Column<V> {
        return registerColumn(
            name,
            JsonColumnType(serializer),
            nullable = false,
            extractor
        )
    }

    fun Model<T>.bigSerial(name: String, extractor: (T) -> Long): Column<Long> =
        registerColumn(name, BigSerialColumnType, nullable = false, extractor)

    suspend fun recent(
        db: Database,
        column: Column<*>,
        limit: Number
    ): List<T> {
        require(limit.toInt() > 0) { "limit must be greater than 0" }

        val statement = Statement.create(
            "SELECT * FROM $tableName ORDER BY ${column.name} DESC LIMIT $limit;"
        )

        val rows = db.driver.fetchAll(statement).getOrThrow()

        return rows.rows.map { row ->
            decodeRow(row, db)
        }
    }

    suspend fun <M : Model<T>, T> M.delete(
        db: Database,
        builder: M.() -> Condition
    ) {
        val condition = builder()
        val (whereSql, params) = condition.render()

        var statement = Statement.create(
            "DELETE FROM $tableName WHERE $whereSql;"
        )

        params.forEachIndexed { i, value ->
            statement = statement.bind("p$i", value)
        }

        db.driver.execute(statement).getOrThrow()
    }

    suspend fun drop(db: Database) {
        db.driver.execute(Statement.create(dropStatement())).getOrThrow()
    }

    suspend fun getAll(db: Database): List<T> {
        val statement = Statement.create("SELECT * FROM $tableName;")
        val rows = db.driver.fetchAll(statement).getOrThrow()

        return rows.rows.map { row ->
            decodeRow(row, db)
        }
    }

    fun decodeRow(
        row: ResultSet.Row,
        db: Database
    ): T {
        val entries = mutableMapOf<String, Any?>()

        columns.forEach { column ->
            entries[column.name] = row.get(column.name).asStringOrNull()
        }

        return decode(Row(entries, db))
    }

    fun createStatement(db: Database): String = buildString {
        val parts = mutableListOf<String>()
        columns.mapTo(parts) { it.statement(db) }

        val pks = columns.filter { it.primaryKey }
        if (pks.isNotEmpty()) {
            parts += "PRIMARY KEY (${pks.joinToString(", ") { it.name }})"
        }

        for (fk in foreignKeys) {
            require(fk.target.model.columns.contains(fk.target)) {
                "Foreign key ${fk.column.name} points at a column not registered on ${fk.target.model.tableName}"
            }
            if (fk.onDelete == ReferentialAction.SET_NULL || fk.onUpdate == ReferentialAction.SET_NULL) {
                require(fk.column.nullable) {
                    "Column '${fk.column.name}' uses SET NULL but is not nullable"
                }
            }
            parts += fk.statement()
        }

        append("CREATE TABLE $tableName (")
        append(parts.joinToString(", "))
        append(")")
    }

    fun dropStatement() = buildString {
        append("DROP TABLE ")
        append(tableName)
        append(";")
    }

    suspend fun existingColumnNames(db: Database): Set<String> {
        val rows = db.driver
            .fetchAll(
                Statement.create(db.dialect.existingColumnsSql(tableName))
            )
            .getOrThrow()
        return rows.rows.map { it.get("name").asString().lowercase() }.toSet()
    }

    fun addColumnStatement(db: Database, column: Column<*>): String = buildString {
        append("ALTER TABLE $tableName ADD COLUMN ${column.statement(db)}")
        column.foreignKey?.let { append(" ${it.referencesClause()}") }
        append(";")
    }

    fun sortByDependencies(models: List<Model<*>>): List<Model<*>> {
        val sorted = LinkedHashSet<Model<*>>()
        val visiting = mutableSetOf<Model<*>>()

        fun visit(m: Model<*>) {
            if (m in sorted) return
            check(visiting.add(m)) { "Circular foreign key dependency involving '${m.tableName}'" }
            m.dependencies.forEach(::visit)
            visiting.remove(m)
            sorted.add(m)
        }

        models.forEach(::visit)
        return sorted.toList()
    }

    suspend fun migrate(db: Database): MigrationResult {
        val existing = existingColumnNames(db)

        if (existing.isEmpty()) {
            db.driver.execute(Statement.create(createStatement(db) + ";")).getOrThrow()
            return MigrationResult(created = true, addedColumns = columns.map { it.name }, extraColumns = emptyList())
        }

        val missing = columns.filter { it.name.lowercase() !in existing }

        missing.forEach { column ->
            require(column.nullable) {
                "Cannot add non-nullable column '${column.name}' to table '$tableName'."
            }
            db.driver.execute(Statement.create(addColumnStatement(db, column))).getOrThrow()
        }

        val modelNames = columns.map { it.name.lowercase() }.toSet()
        return MigrationResult(
            created = false,
            addedColumns = missing.map { it.name },
            extraColumns = existing.filter { it !in modelNames },
        )
    }

    suspend fun Database.migrate(vararg models: Model<*>): List<MigrationResult> =
        sortByDependencies(models.toList()).map { it.migrate(this) }

}