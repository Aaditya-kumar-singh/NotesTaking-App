package com.notestaking.app.core.update

import java.nio.charset.StandardCharsets
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.X509EncodedKeySpec

/**
 * Cryptographic verifier for signed release manifest envelopes (ES256-DER / P-256 SPKI).
 * Mirrors Picker + Packer's ManifestSignature trust boundary: public keys must come from
 * independently provisioned, compiled trust pins.
 */
object ManifestSignature {
    const val MAX_PAYLOAD_BYTES: Int = 64 * 1024
    const val MAX_SIGNATURE_BYTES: Int = 72
    const val MAX_SPKI_BYTES: Int = 512

    private val HEX_64 = Regex("[a-f0-9]{64}")

    fun sha256Hex(bytes: ByteArray): String {
        val hash = MessageDigest.getInstance("SHA-256").digest(bytes)
        val hex = "0123456789abcdef"
        val out = CharArray(hash.size * 2)
        for (i in hash.indices) {
            val value = hash[i].toInt() and 0xff
            out[i * 2] = hex[value ushr 4]
            out[i * 2 + 1] = hex[value and 0x0f]
        }
        return String(out)
    }

    /**
     * Verifies an ECDSA P-256 (secp256r1) DER signature over [payload] using [trustedSpki],
     * checking that `sha256Hex(trustedSpki) == keyId`, and returns `sha256Hex(payload)`.
     */
    fun verify(
        payload: ByteArray,
        signature: ByteArray,
        keyId: String,
        trustedSpki: ByteArray,
    ): String {
        if (payload.isEmpty() || payload.size > MAX_PAYLOAD_BYTES ||
            signature.isEmpty() || signature.size > MAX_SIGNATURE_BYTES ||
            trustedSpki.isEmpty() || trustedSpki.size > MAX_SPKI_BYTES ||
            !HEX_64.matches(keyId)
        ) {
            throw SecurityException("invalid-manifest-input")
        }
        val actualKeyId = sha256Hex(trustedSpki).toByteArray(StandardCharsets.US_ASCII)
        val expectedKeyId = keyId.toByteArray(StandardCharsets.US_ASCII)
        if (!MessageDigest.isEqual(actualKeyId, expectedKeyId)) {
            throw SecurityException("manifest-key-identity-mismatch")
        }
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(trustedSpki))
        val ecKey = key as? ECPublicKey ?: throw SecurityException("expected-ec-key")
        val params = AlgorithmParameters.getInstance("EC").apply {
            init(ECGenParameterSpec("secp256r1"))
        }
        val expectedSpec = params.getParameterSpec(ECParameterSpec::class.java)
        val actualSpec = ecKey.params
        if (actualSpec.curve != expectedSpec.curve ||
            actualSpec.generator != expectedSpec.generator ||
            actualSpec.order != expectedSpec.order ||
            actualSpec.cofactor != expectedSpec.cofactor
        ) {
            throw SecurityException("manifest-key-must-be-p256")
        }
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(ecKey)
        verifier.update(payload)
        if (!verifier.verify(signature)) {
            throw SecurityException("invalid-manifest-signature")
        }
        return sha256Hex(payload)
    }
}
