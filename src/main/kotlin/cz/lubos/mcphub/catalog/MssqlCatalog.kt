package cz.lubos.mcphub.catalog

import cz.lubos.mcphub.database.DatabaseEnvironment
import org.springframework.stereotype.Component
import java.sql.Connection

/**
 * Reads SQL Server's sys catalog views, which Azure SQL Database has too. A column's type is put
 * together the way it reads in DDL, because sys.types names the type without its length or precision.
 */
@Component
class MssqlCatalog : DialectCatalog {

    override fun describeTables(
        connection: Connection,
        environment: DatabaseEnvironment,
        tableNames: List<String>,
    ): List<TableDescription> {
        val names = tableNames.map(String::lowercase)
        val columnsByTable = readColumns(connection, environment, names)
        val constraintsByTable = readConstraints(connection, environment, names)
        val indexesByTable = readIndexes(connection, environment, names)

        return columnsByTable.map { (identity, columns) ->
            TableDescription(
                owner = identity.owner,
                table = identity.table,
                columns = columns,
                constraints = constraintsByTable[identity].orEmpty(),
                indexes = indexesByTable[identity].orEmpty(),
            )
        }
    }

    override fun search(
        connection: Connection,
        environment: DatabaseEnvironment,
        term: String,
        kinds: Set<SchemaObjectKind>,
        limitPerKind: Int,
    ): List<SchemaMatch> {
        val pattern = "%${term.lowercase()}%"
        val parameters = listOf(pattern) + schemaParameters(environment)
        return buildList {
            if (SchemaObjectKind.TABLE in kinds) {
                addAll(
                    collectRows(
                        connection,
                        environment,
                        """
                        select top ($limitPerKind) s.name as schema_name, o.name as object_name
                        from sys.tables o join sys.schemas s on s.schema_id = o.schema_id
                        where lower(o.name) like ?
                        """.trimIndent() + schemaClause(environment) + " order by o.name",
                        parameters,
                    ) { row -> SchemaMatch(SchemaObjectKind.TABLE, row.getString("schema_name"), row.getString("object_name"), "TABLE") },
                )
            }
            if (SchemaObjectKind.VIEW in kinds) {
                addAll(
                    collectRows(
                        connection,
                        environment,
                        """
                        select top ($limitPerKind) s.name as schema_name, o.name as object_name
                        from sys.views o join sys.schemas s on s.schema_id = o.schema_id
                        where lower(o.name) like ?
                        """.trimIndent() + schemaClause(environment) + " order by o.name",
                        parameters,
                    ) { row -> SchemaMatch(SchemaObjectKind.VIEW, row.getString("schema_name"), row.getString("object_name"), "VIEW") },
                )
            }
            if (SchemaObjectKind.COLUMN in kinds) {
                addAll(
                    collectRows(
                        connection,
                        environment,
                        """
                        select top ($limitPerKind) s.name as schema_name, o.name as object_name, c.name as column_name,
                               $COLUMN_TYPE as column_type
                        from sys.columns c
                        join sys.objects o on o.object_id = c.object_id
                        join sys.schemas s on s.schema_id = o.schema_id
                        join sys.types t on t.user_type_id = c.user_type_id
                        where o.type in ('U', 'V') and lower(c.name) like ?
                        """.trimIndent() + schemaClause(environment) + " order by o.name, c.name",
                        parameters,
                    ) { row ->
                        SchemaMatch(
                            kind = SchemaObjectKind.COLUMN,
                            owner = row.getString("schema_name"),
                            name = "${row.getString("object_name")}.${row.getString("column_name")}",
                            detail = row.getString("column_type"),
                        )
                    },
                )
            }
            if (SchemaObjectKind.PROGRAM in kinds) {
                addAll(
                    collectRows(
                        connection,
                        environment,
                        """
                        select top ($limitPerKind) s.name as schema_name, o.name as object_name, o.type as object_type
                        from sys.objects o join sys.schemas s on s.schema_id = o.schema_id
                        where o.type in ($PROGRAM_TYPES) and lower(o.name) like ?
                        """.trimIndent() + schemaClause(environment) + " order by o.name",
                        parameters,
                    ) { row ->
                        SchemaMatch(
                            kind = SchemaObjectKind.PROGRAM,
                            owner = row.getString("schema_name"),
                            name = row.getString("object_name"),
                            detail = objectKind(row.getString("object_type")),
                        )
                    },
                )
            }
        }
    }

    /** SQL Server keeps a module's whole text in sys.sql_modules, so the range is cut here. */
    override fun readSource(
        connection: Connection,
        environment: DatabaseEnvironment,
        objectName: String,
        objectType: String?,
        fromLine: Int,
        maxLines: Int,
    ): List<ObjectSource> {
        val firstLine = maxOf(fromLine, 1)
        val definitions = collectRows(
            connection,
            environment,
            """
            select s.name as schema_name, o.name as object_name, o.type as object_type, m.definition
            from sys.sql_modules m
            join sys.objects o on o.object_id = m.object_id
            join sys.schemas s on s.schema_id = o.schema_id
            where lower(o.name) = ?
            """.trimIndent() + schemaClause(environment) + " order by s.name, o.name",
            listOf(objectName.lowercase()) + schemaParameters(environment),
        ) { row ->
            Definition(
                schema = row.getString("schema_name"),
                name = row.getString("object_name"),
                kind = objectKind(row.getString("object_type")),
                // An encrypted module keeps its text from everyone, the hub included.
                body = row.getString("definition") ?: "-- The definition is encrypted (WITH ENCRYPTION).",
            )
        }

        return definitions
            .filter { objectType == null || it.kind.equals(objectType, ignoreCase = true) }
            .map { definition ->
                val (slice, totalLines, lastLine) = sliceLines(definition.body, firstLine, maxLines)
                ObjectSource(
                    owner = definition.schema,
                    name = definition.name,
                    type = definition.kind,
                    totalLines = totalLines,
                    fromLine = firstLine,
                    toLine = lastLine,
                    hasMore = lastLine < totalLines,
                    source = slice,
                )
            }
    }

    /**
     * SHOWPLAN_TEXT makes SQL Server return the estimated plan instead of running the statement. It is
     * switched off again before the connection goes back to the pool, or every later query would only
     * be planned.
     */
    override fun readPlan(
        connection: Connection,
        environment: DatabaseEnvironment,
        sql: String,
    ): QueryPlan {
        val plan = StringBuilder()
        connection.createStatement().use { statement ->
            statement.queryTimeout = environment.settings.queryTimeoutSeconds
            statement.execute("SET SHOWPLAN_TEXT ON")
            try {
                var hasResult = statement.execute(sql)
                while (hasResult || statement.updateCount != -1) {
                    if (hasResult) {
                        statement.resultSet.use { rows ->
                            while (rows.next()) {
                                plan.appendLine(rows.getString(1))
                            }
                        }
                    }
                    hasResult = statement.moreResults
                }
            } finally {
                statement.execute("SET SHOWPLAN_TEXT OFF")
            }
        }
        return QueryPlan(sqlId = null, childNumber = null, sqlText = sql, plan = plan.toString())
    }

    private fun readColumns(
        connection: Connection,
        environment: DatabaseEnvironment,
        tableNames: List<String>,
    ): Map<TableIdentity, List<ColumnDescription>> {
        val columns = linkedMapOf<TableIdentity, MutableList<ColumnDescription>>()
        forEachRow(
            connection,
            environment,
            """
            select s.name as schema_name, o.name as object_name, c.name as column_name,
                   $COLUMN_TYPE as column_type, c.is_nullable
            from sys.columns c
            join sys.objects o on o.object_id = c.object_id
            join sys.schemas s on s.schema_id = o.schema_id
            join sys.types t on t.user_type_id = c.user_type_id
            where o.type in ('U', 'V') and lower(o.name) in (${placeholders(tableNames)})
            """.trimIndent() + schemaClause(environment) + " order by s.name, o.name, c.column_id",
            tableNames + schemaParameters(environment),
        ) { row ->
            val identity = TableIdentity(row.getString("schema_name"), row.getString("object_name"))
            columns.getOrPut(identity) { mutableListOf() } += ColumnDescription(
                name = row.getString("column_name"),
                type = row.getString("column_type"),
                nullable = row.getBoolean("is_nullable"),
            )
        }
        return columns
    }

    /** Keys, foreign keys and checks live in three views; one union reads them under one filter. */
    private fun readConstraints(
        connection: Connection,
        environment: DatabaseEnvironment,
        tableNames: List<String>,
    ): Map<TableIdentity, List<ConstraintDescription>> {
        val grouped = linkedMapOf<Pair<TableIdentity, String>, ConstraintDescription>()
        forEachRow(
            connection,
            environment,
            """
            select * from (
              select s.name as schema_name, o.name as object_name, kc.name as constraint_name,
                     case kc.type when 'PK' then 'PRIMARY KEY' else 'UNIQUE' end as constraint_type,
                     col.name as column_name, cast(null as sysname) as referenced_table, ic.key_ordinal as ord
              from sys.key_constraints kc
              join sys.objects o on o.object_id = kc.parent_object_id
              join sys.schemas s on s.schema_id = o.schema_id
              join sys.index_columns ic on ic.object_id = kc.parent_object_id and ic.index_id = kc.unique_index_id
              join sys.columns col on col.object_id = ic.object_id and col.column_id = ic.column_id
              union all
              select s.name, o.name, fk.name, 'FOREIGN KEY', col.name, referenced.name, fkc.constraint_column_id
              from sys.foreign_keys fk
              join sys.objects o on o.object_id = fk.parent_object_id
              join sys.schemas s on s.schema_id = o.schema_id
              join sys.objects referenced on referenced.object_id = fk.referenced_object_id
              join sys.foreign_key_columns fkc on fkc.constraint_object_id = fk.object_id
              join sys.columns col on col.object_id = fkc.parent_object_id and col.column_id = fkc.parent_column_id
              union all
              select s.name, o.name, cc.name, 'CHECK', col.name, null, 1
              from sys.check_constraints cc
              join sys.objects o on o.object_id = cc.parent_object_id
              join sys.schemas s on s.schema_id = o.schema_id
              left join sys.columns col on col.object_id = cc.parent_object_id and col.column_id = cc.parent_column_id
            ) s
            where lower(s.object_name) in (${placeholders(tableNames)})
            """.trimIndent() + schemaClause(environment, "s.schema_name") + " order by s.constraint_name, s.ord",
            tableNames + schemaParameters(environment),
        ) { row ->
            val identity = TableIdentity(row.getString("schema_name"), row.getString("object_name"))
            val constraintName = row.getString("constraint_name")
            val existing = grouped[identity to constraintName]
            grouped[identity to constraintName] = ConstraintDescription(
                name = constraintName,
                type = row.getString("constraint_type"),
                columns = existing?.columns.orEmpty() + listOfNotNull(row.getString("column_name")),
                referencedTable = row.getString("referenced_table"),
            )
        }
        return grouped.entries.groupBy({ it.key.first }, { it.value })
    }

    private fun readIndexes(
        connection: Connection,
        environment: DatabaseEnvironment,
        tableNames: List<String>,
    ): Map<TableIdentity, List<IndexDescription>> {
        val grouped = linkedMapOf<Pair<TableIdentity, String>, IndexDescription>()
        forEachRow(
            connection,
            environment,
            """
            select s.name as schema_name, o.name as object_name, i.name as index_name, i.is_unique,
                   col.name as column_name
            from sys.indexes i
            join sys.objects o on o.object_id = i.object_id
            join sys.schemas s on s.schema_id = o.schema_id
            left join sys.index_columns ic on ic.object_id = i.object_id and ic.index_id = i.index_id and ic.is_included_column = 0
            left join sys.columns col on col.object_id = ic.object_id and col.column_id = ic.column_id
            where i.type > 0 and lower(o.name) in (${placeholders(tableNames)})
            """.trimIndent() + schemaClause(environment) + " order by i.name, ic.key_ordinal",
            tableNames + schemaParameters(environment),
        ) { row ->
            val identity = TableIdentity(row.getString("schema_name"), row.getString("object_name"))
            val indexName = row.getString("index_name")
            val existing = grouped[identity to indexName]
            grouped[identity to indexName] = IndexDescription(
                name = indexName,
                unique = row.getBoolean("is_unique"),
                columns = existing?.columns.orEmpty() + listOfNotNull(row.getString("column_name")),
            )
        }
        return grouped.entries.groupBy({ it.key.first }, { it.value })
    }

    private fun objectKind(code: String?) = when (code?.trim()) {
        "P", "PC" -> "PROCEDURE"
        "FN", "IF", "TF", "FS", "FT" -> "FUNCTION"
        "TR", "TA" -> "TRIGGER"
        "V" -> "VIEW"
        else -> code?.trim() ?: "UNKNOWN"
    }

    /**
     * Without a configured schema the system schemas would answer every search, so they are excluded.
     * That is a filter, not a default: a schema named in the configuration still wins.
     */
    private fun schemaClause(environment: DatabaseEnvironment, column: String = "s.name") =
        if (environment.settings.schema == null) {
            " and $column not in ('sys', 'INFORMATION_SCHEMA')"
        } else {
            " and lower($column) = lower(?)"
        }

    private fun schemaParameters(environment: DatabaseEnvironment) = listOfNotNull(environment.settings.schema)

    private data class Definition(
        val schema: String,
        val name: String,
        val kind: String,
        val body: String,
    )

    private companion object {
        /** Procedures, functions of every kind and triggers, the objects that carry code. */
        const val PROGRAM_TYPES = "'P', 'PC', 'FN', 'IF', 'TF', 'FS', 'FT', 'TR', 'TA'"

        /** A column's type as DDL writes it; n-types count bytes in max_length, so it is halved for them. */
        const val COLUMN_TYPE = """
            case
              when t.name in ('varchar', 'char', 'varbinary', 'binary')
                then t.name + '(' + case when c.max_length = -1 then 'max' else cast(c.max_length as varchar(10)) end + ')'
              when t.name in ('nvarchar', 'nchar')
                then t.name + '(' + case when c.max_length = -1 then 'max' else cast(c.max_length / 2 as varchar(10)) end + ')'
              when t.name in ('decimal', 'numeric')
                then t.name + '(' + cast(c.precision as varchar(10)) + ',' + cast(c.scale as varchar(10)) + ')'
              when t.name in ('datetime2', 'time', 'datetimeoffset')
                then t.name + '(' + cast(c.scale as varchar(10)) + ')'
              else t.name
            end"""
    }
}
