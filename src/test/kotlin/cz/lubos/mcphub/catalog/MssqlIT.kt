package cz.lubos.mcphub.catalog

import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.database.DatabaseEnvironment
import cz.lubos.mcphub.database.EnvironmentRegistry
import cz.lubos.mcphub.query.QueryRunner
import cz.lubos.mcphub.query.ReadOnlySession
import cz.lubos.mcphub.query.ResultMapper
import cz.lubos.mcphub.query.WriteStatementRunner
import cz.lubos.mcphub.support.MssqlTestDatabase
import cz.lubos.mcphub.support.MssqlTestDatabase.CZECH_LABEL
import cz.lubos.mcphub.support.MssqlTestDatabase.ENVIRONMENT_NAME
import cz.lubos.mcphub.support.MssqlTestDatabase.SAMPLE_FUNCTION
import cz.lubos.mcphub.support.MssqlTestDatabase.SAMPLE_PROCEDURE
import cz.lubos.mcphub.support.MssqlTestDatabase.SAMPLE_NUMBERED
import cz.lubos.mcphub.support.MssqlTestDatabase.SAMPLE_TABLE
import cz.lubos.mcphub.support.MssqlTestDatabase.SAMPLE_VIEW
import cz.lubos.mcphub.support.MssqlTestDatabase.SCHEMA
import cz.lubos.mcphub.target.ConnectionProbe
import cz.lubos.mcphub.target.ConnectionState
import cz.lubos.mcphub.target.EnvironmentAvailability
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

/** Every database tool against a real SQL Server, the read-only guarantee and its limit included. */
@Tag("integration")
class MssqlIT {

    private val catalogReader = CatalogReader(ReadOnlySession(), OracleCatalog(), PostgresCatalog(), MssqlCatalog())
    private val queryRunner = QueryRunner(ReadOnlySession(), ResultMapper())

    @Test
    fun `a table is described with types rendered the way SQL Server writes them`() {
        val description = withEnvironment { environment ->
            catalogReader.describeTables(environment, listOf(SAMPLE_TABLE)).single()
        }

        assertThat(description.owner).isEqualTo(SCHEMA)
        assertThat(description.columns.map { it.name to it.type }).contains(
            "id" to "int",
            "label" to "nvarchar(400)",
            "amount" to "decimal(38,10)",
            "recorded_at" to "datetime2(3)",
            "payload" to "varbinary(max)",
        )
        assertThat(description.columns.single { it.name == "id" }.nullable).isFalse()
        assertThat(description.constraints.single { it.type == "PRIMARY KEY" }.columns).containsExactly("id")
        assertThat(description.constraints.single { it.type == "CHECK" }.columns).containsExactly("amount")
        assertThat(description.indexes.map { it.name }).contains("sample_values_label_ix", "sample_values_pk")
    }

    @Test
    fun `a search finds the table, the view, a column and both kinds of program`() {
        val matches = withEnvironment { environment ->
            catalogReader.search(environment, "sample", SchemaObjectKind.entries.toSet(), 100)
        }

        assertThat(matches).anyMatch { it.kind == SchemaObjectKind.TABLE && it.name == SAMPLE_TABLE }
        assertThat(matches).anyMatch { it.kind == SchemaObjectKind.VIEW && it.name == SAMPLE_VIEW && it.detail == "VIEW" }
        assertThat(matches).anyMatch { it.kind == SchemaObjectKind.PROGRAM && it.name == SAMPLE_PROCEDURE && it.detail == "PROCEDURE" }
        assertThat(matches).anyMatch { it.kind == SchemaObjectKind.PROGRAM && it.name == SAMPLE_FUNCTION && it.detail == "FUNCTION" }
        assertThat(matches).noneMatch { it.kind == SchemaObjectKind.TABLE && it.name == SAMPLE_VIEW }
    }

    @Test
    fun `the source of a procedure is paged by line`() {
        val firstLine = withEnvironment { environment ->
            catalogReader.readSource(environment, SAMPLE_PROCEDURE, null, fromLine = 1, maxLines = 1).single()
        }
        val whole = withEnvironment { environment ->
            catalogReader.readSource(environment, SAMPLE_PROCEDURE, "procedure", fromLine = 1, maxLines = 1_000).single()
        }

        assertThat(firstLine.type).isEqualTo("PROCEDURE")
        assertThat(firstLine.hasMore).isTrue()
        assertThat(whole.hasMore).isFalse()
        assertThat(whole.source).contains("select count(*) as value_count")
    }

    /** SHOWPLAN must be off again, or the pooled connection would only plan every later query. */
    @Test
    fun `a plan is estimated without running the statement, and the connection reads normally afterwards`() {
        withEnvironment { environment ->
            val plan = catalogReader.readPlan(environment, "select label from $SAMPLE_TABLE where id = 1")
            val afterwards = queryRunner.run(environment, "select count(*) from $SAMPLE_TABLE")

            assertThat(plan?.plan).containsIgnoringCase("Clustered Index Seek")
            assertThat(afterwards.rows.single().single()).isEqualTo("3")
        }
    }

    @Test
    fun `values come back as text in their own format`() {
        val result = withEnvironment { environment ->
            queryRunner.run(
                environment,
                "select label, amount, recorded_at, moment, flag, reference, price, payload, shape from $SAMPLE_TABLE where id = 1",
            )
        }

        assertThat(result.rows.single()).containsExactly(
            CZECH_LABEL,
            "12345678901234567890.1230000000",
            "2026-03-15T08:00:45",
            "2026-03-15T08:00:45+01:00",
            "true",
            "6F9619FF-8B86-D011-B42D-00C04FC964FF",
            "12.5000",
            "<binary, 2 bytes>",
            "<binary, 22 bytes>",
        )
    }

    /** SQL Server has no read-only transaction; the rollback at the end is what undoes a write. */
    @Test
    fun `a change made through a query is rolled back`() {
        withEnvironment { environment ->
            queryRunner.run(environment, "update $SAMPLE_TABLE set label = N'changed' output inserted.id where id = 3")

            assertThat(queryRunner.run(environment, "select label from $SAMPLE_TABLE where id = 3").rows.single().single())
                .isEqualTo("Třetí záznam")
        }
    }

    /** The limit the README states: the row is gone after the rollback, the IDENTITY value it took is not. */
    @Test
    fun `an IDENTITY value drawn by a rolled back insert stays drawn`() {
        withEnvironment { environment ->
            val insert = "insert into $SAMPLE_NUMBERED (label) output inserted.id values (N'x')"
            val first = queryRunner.run(environment, insert).rows.single().single()
            val second = queryRunner.run(environment, insert).rows.single().single()
            val rows = queryRunner.run(environment, "select count(*) from $SAMPLE_NUMBERED").rows.single().single()

            assertThat(second!!.toLong()).isGreaterThan(first!!.toLong())
            assertThat(rows).isEqualTo("0")
        }
    }

    /**
     * A rollback does not reset the session, so a connection a query switched to another database, another
     * date format or plan-only mode must not serve the next query.
     */
    @Test
    fun `what a query changes on its session does not reach the next query`() {
        withEnvironment { environment ->
            queryRunner.run(environment, "use master; select db_name()")
            queryRunner.run(environment, "set dateformat dmy; select 1")
            runCatching { queryRunner.run(environment, "set showplan_text on") }

            val database = queryRunner.run(environment, "select db_name()").rows.single().single()
            val dateFormat = queryRunner.run(environment, "select date_format from sys.dm_exec_sessions where session_id = @@spid").rows.single().single()

            assertThat(database).isEqualTo(MssqlTestDatabase.DATABASE)
            assertThat(dateFormat).isEqualTo("mdy")
        }
    }

    /** Turning autocommit off changes @@options too; that alone must not cost the pool its connection. */
    @Test
    fun `a connection whose session a query left alone serves the next query`() {
        withEnvironment { environment ->
            val first = queryRunner.run(environment, "select @@spid").rows.single().single()
            val second = queryRunner.run(environment, "select @@spid").rows.single().single()

            assertThat(second).isEqualTo(first)
        }
    }

    @Test
    fun `a batch of changes reports the rows of every statement`() {
        EnvironmentRegistry(MssqlTestDatabase.hubProperties(readOnly = false)).use { registry ->
            val environment = requireNotNull(registry.find(ENVIRONMENT_NAME))

            val result = WriteStatementRunner().execute(
                environment,
                "update $SAMPLE_TABLE set amount = amount where id in (1, 2); update $SAMPLE_TABLE set label = label where id = 3",
            )

            assertThat(result.affectedRows).isEqualTo(3)
        }
    }

    @Test
    fun `the writing tool commits on a writable environment`() {
        EnvironmentRegistry(MssqlTestDatabase.hubProperties(readOnly = false)).use { registry ->
            val environment = requireNotNull(registry.find(ENVIRONMENT_NAME))
            val writer = WriteStatementRunner()

            val inserted = writer.execute(environment, "insert into $SAMPLE_TABLE (id, label) values (50, N'zapsáno')")
            val readBack = queryRunner.run(environment, "select label from $SAMPLE_TABLE where id = 50").rows.single().single()
            writer.execute(environment, "delete from $SAMPLE_TABLE where id = 50")

            assertThat(inserted.affectedRows).isEqualTo(1)
            assertThat(readBack).isEqualTo("zapsáno")
        }
    }

    /** SQL Server's login failure is error 18456; a made-up exception in a unit test would pass with any code. */
    @Test
    fun `a wrong password stops the signing in and the probe reports why`() {
        val properties = MssqlTestDatabase.hubProperties()
        val wrongPassword = properties.copy(environments = properties.environments.mapValues { (_, it) -> it.copy(password = "wrong-password") })
        EnvironmentRegistry(wrongPassword).use { registry ->
            val probe = ConnectionProbe(listOf(registry), wrongPassword, EnvironmentAvailability(wrongPassword))
            val environment = requireNotNull(registry.find(ENVIRONMENT_NAME))

            repeat(3) { probe.probeAll() }

            assertThat(environment.credentialRefusal()?.reason).contains("Login failed")
            assertThat(probe.statusOf(ENVIRONMENT_NAME)?.connectionState).isEqualTo(ConnectionState.DOWN)
            assertThat(probe.statusOf(ENVIRONMENT_NAME)?.lastError).contains("stopped signing in")
        }
    }

    private fun <T> withEnvironment(hubProperties: HubProperties = MssqlTestDatabase.hubProperties(), work: (DatabaseEnvironment) -> T): T =
        EnvironmentRegistry(hubProperties).use { registry ->
            work(requireNotNull(registry.find(ENVIRONMENT_NAME)))
        }
}
