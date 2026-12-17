package no.nav.syfo.platform.database

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import no.nav.syfo.platform.observability.METRICS_REGISTRY
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.configuration.FluentConfiguration
import org.flywaydb.database.postgresql.PostgreSQLConfigurationExtension
import java.sql.Connection

data class DatabaseConfig(
    val jdbcUrl: String,
    val password: String,
    val username: String,
    val poolSize: Int = 4,
)

class Database(
    private val config: DatabaseConfig
) : DatabaseInterface {
    override val connection: Connection
        get() = dataSource.connection

    val dataSource: HikariDataSource = HikariDataSource(
        HikariConfig().apply {
            jdbcUrl = config.jdbcUrl
            username = config.username
            password = config.password
            maximumPoolSize = config.poolSize
            minimumIdle = 1
            isAutoCommit = false
            transactionIsolation = "TRANSACTION_REPEATABLE_READ"
            metricRegistry = METRICS_REGISTRY
            addDataSourceProperty(LOG_SERVER_ERROR_DETAIL, "false")
            validate()
        }
    )

    init {
        runFlywayMigrations(config)
    }
}

// Keeps server error details such as "Key (fnr)=(…)" out of exception messages and logs.
private const val LOG_SERVER_ERROR_DETAIL = "logServerErrorDetail"

internal fun runFlywayMigrations(config: DatabaseConfig) = flywayConfiguration(config).load().migrate().migrationsExecuted

internal fun flywayConfiguration(config: DatabaseConfig): FluentConfiguration = Flyway.configure().apply {
    getConfigurationExtension(PostgreSQLConfigurationExtension::class.java).isTransactionalLock = false
    // Before dataSource(): it copies the JDBC properties into the data source it builds.
    jdbcProperties(mapOf(LOG_SERVER_ERROR_DETAIL to "false"))
    dataSource(
        config.jdbcUrl,
        config.username,
        config.password,
    )
}

interface DatabaseInterface {
    val connection: Connection
}
