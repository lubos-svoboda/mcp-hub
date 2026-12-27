package cz.lubos.mcphub.support

import cz.lubos.mcphub.config.EnvironmentDefaults
import cz.lubos.mcphub.config.EnvironmentProperties
import cz.lubos.mcphub.config.EnvironmentType
import cz.lubos.mcphub.config.HubProperties
import cz.lubos.mcphub.config.PoolDefaults
import cz.lubos.mcphub.config.ProbeProperties
import org.testcontainers.mssqlserver.MSSQLServerContainer
import org.testcontainers.utility.DockerImageName
import java.sql.DriverManager

/** SQL Server counterpart of [PostgresTestDatabase]; Azure SQL Database speaks the same SQL. */
object MssqlTestDatabase {

    const val ENVIRONMENT_NAME = "MSSQL_TEST_DB"
    const val SCHEMA = "dbo"
    const val DATABASE = "hub"

    const val SAMPLE_TABLE = "sample_values"
    const val SAMPLE_VIEW = "sample_values_view"
    const val SAMPLE_PROCEDURE = "sample_count"
    const val SAMPLE_FUNCTION = "sample_double"
    const val SAMPLE_NUMBERED = "sample_numbered"
    const val CZECH_LABEL = "Přípojný bod Ostrava-Poruba, šířka 12 µm"

    private val container =
        MSSQLServerContainer(DockerImageName.parse("mcr.microsoft.com/mssql/server:2022-latest")).acceptLicense()

    val jdbcUrl: String by lazy { "${container.jdbcUrl};databaseName=$DATABASE" }
    val username: String get() = container.username
    val password: String get() = container.password

    init {
        container.start()
        createSampleSchema()
    }

    fun hubProperties(readOnly: Boolean = true) = HubProperties(
        probe = ProbeProperties(intervalSeconds = 3_600),
        defaults = EnvironmentDefaults(
            queryTimeoutSeconds = 30,
            connectTimeoutSeconds = 10,
            pool = PoolDefaults(maximumSize = 2, minimumIdle = 0, validationTimeoutSeconds = 3),
        ),
        environments = mapOf(
            ENVIRONMENT_NAME to EnvironmentProperties(
                description = "Integration test database",
                type = EnvironmentType.MSSQL,
                url = jdbcUrl,
                username = username,
                password = password,
                schema = SCHEMA,
                readOnly = readOnly,
            ),
        ),
    )

    private fun createSampleSchema() {
        DriverManager.getConnection(container.jdbcUrl, username, password).use { connection ->
            connection.createStatement().use { it.execute("create database $DATABASE") }
        }
        DriverManager.getConnection(jdbcUrl, username, password).use { connection ->
            connection.createStatement().use { statement ->
                statement.execute(
                    """
                    create table $SAMPLE_TABLE (
                      id int constraint sample_values_pk primary key,
                      label nvarchar(400),
                      amount decimal(38,10),
                      recorded_at datetime2(3),
                      moment datetimeoffset(7),
                      flag bit,
                      reference uniqueidentifier,
                      price money,
                      payload varbinary(max),
                      shape geometry,
                      constraint sample_values_amount_ck check (amount >= 0)
                    )
                    """.trimIndent(),
                )
                statement.execute("create index sample_values_label_ix on $SAMPLE_TABLE (label)")
                statement.execute("create view $SAMPLE_VIEW as select id, label from $SAMPLE_TABLE where label is not null")
                statement.execute(
                    """
                    create procedure $SAMPLE_PROCEDURE
                    as
                    begin
                      select count(*) as value_count from $SAMPLE_TABLE;
                    end
                    """.trimIndent(),
                )
                statement.execute("create function $SAMPLE_FUNCTION(@value decimal(38,10)) returns decimal(38,10) as begin return @value * 2 end")
                statement.execute("create table $SAMPLE_NUMBERED (id int identity(1, 1) primary key, label nvarchar(10))")
                statement.execute(
                    "insert into $SAMPLE_TABLE (id, label, amount, recorded_at, moment, flag, reference, price, payload, shape) values " +
                        "(1, N'$CZECH_LABEL', 12345678901234567890.123, '2026-03-15T08:00:45', '2026-03-15T08:00:45+01:00', 1, " +
                        "'6F9619FF-8B86-D011-B42D-00C04FC964FF', 12.5, 0x0102, geometry::Point(1, 2, 0))",
                )
                statement.execute("insert into $SAMPLE_TABLE (id) values (2)")
                statement.execute("insert into $SAMPLE_TABLE (id, label) values (3, N'Třetí záznam')")
            }
        }
    }
}
