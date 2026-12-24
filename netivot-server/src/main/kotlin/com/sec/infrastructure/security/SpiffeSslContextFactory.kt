package com.sec.infrastructure.security

import java.io.ByteArrayInputStream
import java.io.File
import java.security.KeyFactory
import java.security.KeyStore
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Base64
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManagerFactory

/**
 * Loads SPIFFE/SPIRE X.509 SVID PEM certificates and trust bundles into a mTLS SSLContext.
 */
object SpiffeSslContextFactory {

    fun fromPemFiles(
        certPemPath: String,
        keyPemPath: String,
        trustBundlePemPath: String
    ): SSLContext {
        val certPem = File(certPemPath).readText(Charsets.UTF_8)
        val keyPem = File(keyPemPath).readText(Charsets.UTF_8)
        val trustPem = File(trustBundlePemPath).readText(Charsets.UTF_8)
        return fromPemStrings(certPem, keyPem, trustPem)
    }

    fun fromPemStrings(
        certPem: String,
        keyPem: String,
        trustBundlePem: String
    ): SSLContext {
        val certFactory = CertificateFactory.getInstance("X.509")
        val certChain = certFactory.generateCertificates(ByteArrayInputStream(certPem.toByteArray(Charsets.UTF_8)))
            .map { it as X509Certificate }
            .toTypedArray()
        require(certChain.isNotEmpty()) { "SPIFFE SVID certificate chain must not be empty" }

        val privateKeyBytes = decodePemBlock(keyPem, "PRIVATE KEY")
        val keySpec = PKCS8EncodedKeySpec(privateKeyBytes)
        val privateKey = runCatching { KeyFactory.getInstance("EC").generatePrivate(keySpec) }
            .getOrElse { KeyFactory.getInstance("RSA").generatePrivate(keySpec) }

        val keyStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            setKeyEntry("spiffe-svid", privateKey, CharArray(0), certChain)
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, CharArray(0))
        }

        val trustCerts = certFactory.generateCertificates(ByteArrayInputStream(trustBundlePem.toByteArray(Charsets.UTF_8)))
            .map { it as X509Certificate }
        require(trustCerts.isNotEmpty()) { "SPIFFE trust bundle must not be empty" }

        val trustStore = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
            load(null, null)
            trustCerts.forEachIndexed { idx, cert ->
                setCertificateEntry("trust-$idx", cert)
            }
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(trustStore)
        }

        return SSLContext.getInstance("TLSv1.3").apply {
            init(kmf.keyManagers, tmf.trustManagers, null)
        }
    }

    private fun decodePemBlock(pem: String, type: String): ByteArray {
        val base64 = pem
            .replace("-----BEGIN $type-----", "")
            .replace("-----END $type-----", "")
            .replace("\\s".toRegex(), "")
        return Base64.getDecoder().decode(base64)
    }
}
