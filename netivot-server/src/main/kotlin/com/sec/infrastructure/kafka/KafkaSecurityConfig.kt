package com.sec.infrastructure.kafka

import java.util.Properties

/**
 * Configures Kafka client security (SASL_SSL, mTLS, SASL_PLAINTEXT) from environment or explicit values.
 */
data class KafkaSecurityConfig(
    val securityProtocol: String? = null,
    val saslMechanism: String? = null,
    val saslJaasConfig: String? = null,
    val sslTruststoreLocation: String? = null,
    val sslTruststorePassword: String? = null,
    val sslKeystoreLocation: String? = null,
    val sslKeystorePassword: String? = null,
    val sslKeyPassword: String? = null
) {
    fun applyTo(props: Properties) {
        securityProtocol?.takeIf { it.isNotBlank() }?.let { props["security.protocol"] = it }
        saslMechanism?.takeIf { it.isNotBlank() }?.let { props["sasl.mechanism"] = it }
        saslJaasConfig?.takeIf { it.isNotBlank() }?.let { props["sasl.jaas.config"] = it }
        sslTruststoreLocation?.takeIf { it.isNotBlank() }?.let { props["ssl.truststore.location"] = it }
        sslTruststorePassword?.takeIf { it.isNotBlank() }?.let { props["ssl.truststore.password"] = it }
        sslKeystoreLocation?.takeIf { it.isNotBlank() }?.let { props["ssl.keystore.location"] = it }
        sslKeystorePassword?.takeIf { it.isNotBlank() }?.let { props["ssl.keystore.password"] = it }
        sslKeyPassword?.takeIf { it.isNotBlank() }?.let { props["ssl.key.password"] = it }
    }

    companion object {
        fun fromEnv(env: (String) -> String? = { System.getenv(it) }): KafkaSecurityConfig = KafkaSecurityConfig(
            securityProtocol = env("KAFKA_SECURITY_PROTOCOL")?.takeIf { it.isNotBlank() },
            saslMechanism = env("KAFKA_SASL_MECHANISM")?.takeIf { it.isNotBlank() },
            saslJaasConfig = env("KAFKA_SASL_JAAS_CONFIG")?.takeIf { it.isNotBlank() },
            sslTruststoreLocation = env("KAFKA_SSL_TRUSTSTORE_LOCATION")?.takeIf { it.isNotBlank() },
            sslTruststorePassword = env("KAFKA_SSL_TRUSTSTORE_PASSWORD")?.takeIf { it.isNotBlank() },
            sslKeystoreLocation = env("KAFKA_SSL_KEYSTORE_LOCATION")?.takeIf { it.isNotBlank() },
            sslKeystorePassword = env("KAFKA_SSL_KEYSTORE_PASSWORD")?.takeIf { it.isNotBlank() },
            sslKeyPassword = env("KAFKA_SSL_KEY_PASSWORD")?.takeIf { it.isNotBlank() }
        )
    }
}
