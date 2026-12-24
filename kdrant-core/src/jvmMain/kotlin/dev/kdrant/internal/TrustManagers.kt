package dev.kdrant.internal

import dev.kdrant.TrustAnchors
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager
import kotlin.io.encoding.Base64

/**
 * The trust manager for a decision, or `null` for [TrustAnchors.System], where leaving the engine alone gets
 * the platform's own store and whatever a deployment has already added to it.
 *
 * Both engines ask here, so that a config moved from one to the other keeps meaning the same thing.
 */
@InternalKdrantApi
public fun trustManagerFor(anchors: TrustAnchors): X509TrustManager? = when (anchors) {
    TrustAnchors.System -> null
    is TrustAnchors.Pem -> trusting(certificatesIn(anchors.certificates))
    is TrustAnchors.Pinned -> PinnedPublicKeyTrustManager(anchors.sha256)
}

private fun certificatesIn(pem: String): List<X509Certificate> {
    val factory = CertificateFactory.getInstance("X.509")
    val certificates = ByteArrayInputStream(pem.toByteArray()).use { factory.generateCertificates(it) }
    require(certificates.isNotEmpty()) { "the PEM bundle parsed to no certificates" }
    return certificates.filterIsInstance<X509Certificate>()
}

/**
 * Trusts what [anchors] vouch for and nothing else, not the platform's store as well.
 *
 * A caller who names a company CA is describing the whole set of certificates they expect. Adding the
 * public roots back would mean any publicly issued certificate for the same hostname passed too, which
 * is most of what naming a private CA was meant to prevent.
 */
private fun trusting(anchors: List<X509Certificate>): X509TrustManager {
    val store = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
        load(null, null)
        anchors.forEachIndexed { index, certificate -> setCertificateEntry("kdrant-$index", certificate) }
    }
    val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm())
        .apply { init(store) }
        .trustManagers
    return managers.filterIsInstance<X509TrustManager>().firstOrNull()
        ?: error("the platform's TrustManagerFactory produced no X509TrustManager")
}

/**
 * Trusts a chain when the server's own key is pinned, or when a pinned key vouches for it.
 *
 * The two are not the same check. The handshake proves that the server holds the key of the first
 * certificate, so a pin on that one settles it. It proves nothing about the certificates behind it, which
 * are public and can be sent by anybody: a pin found there only counts once the signatures lead from it to
 * the first one. That part is left to the platform's validation, with the pinned certificates as the only
 * anchors, so that a certificate which is not an authority cannot issue another and an expired one is refused.
 */
private class PinnedPublicKeyTrustManager(private val pins: Set<String>) : X509TrustManager {

    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?): Unit =
        throw CertificateException("this trust manager verifies servers, not clients")

    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val presented = chain.orEmpty()
        val pinned = presented.filter { pinOf(it) in pins }
        if (pinned.isEmpty()) {
            throw CertificateException(
                "no certificate in the chain matched a configured public-key pin " +
                    "(presented ${presented.size}, pinned ${pins.size})",
            )
        }
        if (pinned.first() !== presented.first()) trusting(pinned).checkServerTrusted(chain, authType)
    }

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()

    private fun pinOf(certificate: X509Certificate): String =
        Base64.encode(MessageDigest.getInstance("SHA-256").digest(certificate.publicKey.encoded))
}
