package com.sec.infrastructure.persistence

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import io.micrometer.core.instrument.MeterRegistry
import org.flywaydb.core.Flyway
import javax.sql.DataSource

data class DatabaseConfig(
    val jdbcUrl: String,
    val username: String,
    val password: String,
    val maxPoolSize: Int = System.getenv("DB_POOL_SIZE")?.toIntOrNull() ?: 16,
    val minIdle: Int = System.getenv("DB_POOL_MIN_IDLE")?.toIntOrNull() ?: 4
)

object FlywayConfig {
    fun createDataSource(config: DatabaseConfig, meterRegistry: MeterRegistry? = null): HikariDataSource {
        val hikariConfig = HikariConfig().apply {
            jdbcUrl = config.jdbcUrl
            username = config.username
            password = config.password
            maximumPoolSize = config.maxPoolSize
            minimumIdle = config.minIdle.coerceAtMost(config.maxPoolSize)
            connectionTimeout = 5_000
            idleTimeout = 300_000
            maxLifetime = 1_800_000
            leakDetectionThreshold = 15_000
            isAutoCommit = true
            connectionInitSql = "SET lock_timeout = '3s'; SET statement_timeout = '10s';"
            if (meterRegistry != null) {
                metricRegistry = meterRegistry
            }
        }
        return HikariDataSource(hikariConfig)
    }

    fun migrate(dataSource: DataSource) {
        Flyway.configure()
            .dataSource(dataSource)
            .locations("classpath:db/migration")
            .load()
            .migrate()
    }
}
