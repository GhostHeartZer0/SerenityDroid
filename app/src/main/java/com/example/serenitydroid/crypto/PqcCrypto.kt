package com.example.serenitydroid.crypto

import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.engines.AESEngine
import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.generators.MLDSAKeyPairGenerator
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.macs.HMac
import org.bouncycastle.crypto.modes.GCMBlockCipher
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Argon2Parameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.params.MLDSAKeyGenerationParameters
import org.bouncycastle.crypto.params.MLDSAParameters
import org.bouncycastle.crypto.params.MLDSAPrivateKeyParameters
import org.bouncycastle.crypto.params.MLDSAPublicKeyParameters
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.params.ParametersWithContext
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import org.bouncycastle.crypto.signers.MLDSASigner
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.TreeMap
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * Normative Serenity Ecosystem PQC v2 cryptographic primitives using
 * BouncyCastle 1.87 Lightweight API (`org.bouncycastle.crypto.*` / `org.bouncycastle.pqc.crypto.*`)
 * directly — never the stripped Android `"BC"` JCA provider.
 */
object PqcCrypto {
    const val X25519_KEY_BYTES = 32
    const val MLKEM768_PK_BYTES = 1184
    const val MLKEM768_CT_BYTES = 1088
    const val MLKEM768_SEED_BYTES = 64
    const val ED25519_PK_BYTES = 32
    const val ED25519_SK_BYTES = 32
    const val ED25519_SIG_BYTES = 64
    const val MLDSA65_PK_BYTES = 1952
    const val MLDSA65_SEED_BYTES = 32
    const val MLDSA65_SIG_BYTES = 3309

    const val IDENTITY_PUBLIC_V2_BYTES =
        X25519_KEY_BYTES + MLKEM768_PK_BYTES + ED25519_PK_BYTES + MLDSA65_PK_BYTES // 3200
    const val IDENTITY_PRIVATE_V2_BYTES =
        X25519_KEY_BYTES + MLKEM768_SEED_BYTES + ED25519_SK_BYTES + MLDSA65_SEED_BYTES // 160
    const val HYBRID_KEM_CT_BYTES = X25519_KEY_BYTES + MLKEM768_CT_BYTES // 1120
    const val HYBRID_SIG_V2_BYTES = ED25519_SIG_BYTES + MLDSA65_SIG_BYTES // 3373

    const val CTX_SIG_ENVELOPE = "SERENITY-SIG-V2-ENVELOPE"
    const val CTX_SIG_HANDSHAKE = "SERENITY-SIG-V2-HANDSHAKE"
    const val CTX_SIG_AUTH = "SERENITY-SIG-V2-AUTH"
    const val CTX_SIG_MANIFEST = "SERENITY-SIG-V2-MANIFEST"
    const val CTX_SIG_ARTIFACT = "SERENITY-SIG-V2-ARTIFACT"

    val KEM_DOMAIN_ENVELOPE: ByteArray =
        "SERENITY-PQC-V2-KEM-ENVELOPE".toByteArray(StandardCharsets.US_ASCII)

    const val ARGON2_MOBILE_PROFILE = "argon2id-v2-mobile"
    const val ARGON2_MOBILE_M_KIB = 32768
    const val ARGON2_MOBILE_T = 3
    const val ARGON2_MOBILE_P = 2

    const val ARGON2_FLOOR_M_KIB = 19456
    const val ARGON2_FLOOR_T = 2
    const val ARGON2_FLOOR_P = 1
    const val ARGON2_MIN_SALT_BYTES = 16

    private val ENCZ_V2_MAGIC = "SERENITY_ENCZ_V2".toByteArray(StandardCharsets.US_ASCII) // 16B
    private val SMP_V2_MAGIC = "SERENITY_SMP_V2\u0000".toByteArray(StandardCharsets.US_ASCII) // 16B
    private val SECRET_V2_MAGIC = "SERENITY_SECRET_V2".toByteArray(StandardCharsets.US_ASCII)
    private val BRIDGE_AAD_PREFIX = "SERENITY-BRIDGE-V2\u0000".toByteArray(StandardCharsets.US_ASCII)
    private val BRIDGE_SESSION_INFO_PREFIX =
        "SERENITY-PQC-V2-BRIDGE-SESSION\u0000".toByteArray(StandardCharsets.US_ASCII)

    private val rng = SecureRandom()

    data class IdentityPublicV2(
        val kemX25519Pk: ByteArray,
        val kemMlKem768Pk: ByteArray,
        val sigEd25519Pk: ByteArray,
        val sigMlDsa65Pk: ByteArray
    ) {
        init {
            require(kemX25519Pk.size == X25519_KEY_BYTES) { "Invalid X25519 pk length: ${kemX25519Pk.size}" }
            require(kemMlKem768Pk.size == MLKEM768_PK_BYTES) { "Invalid ML-KEM-768 pk length: ${kemMlKem768Pk.size}" }
            require(sigEd25519Pk.size == ED25519_PK_BYTES) { "Invalid Ed25519 pk length: ${sigEd25519Pk.size}" }
            require(sigMlDsa65Pk.size == MLDSA65_PK_BYTES) { "Invalid ML-DSA-65 pk length: ${sigMlDsa65Pk.size}" }
        }

        fun toBytes(): ByteArray =
            concat(kemX25519Pk, kemMlKem768Pk, sigEd25519Pk, sigMlDsa65Pk)

        fun fpV2(): String {
            val digest = sha256(
                "SERENITY-FP-V2\u0000".toByteArray(StandardCharsets.US_ASCII),
                kemX25519Pk,
                kemMlKem768Pk,
                sigEd25519Pk,
                sigMlDsa65Pk
            )
            return toHex(digest).substring(0, 32)
        }

        fun pkBind(): ByteArray = sha256(
            "SERENITY-ID-V2\u0000".toByteArray(StandardCharsets.US_ASCII),
            sigEd25519Pk,
            sigMlDsa65Pk
        )

        companion object {
            fun fromBytes(raw: ByteArray): IdentityPublicV2 {
                require(raw.size == IDENTITY_PUBLIC_V2_BYTES) {
                    "IdentityPublicV2 must be $IDENTITY_PUBLIC_V2_BYTES bytes, got ${raw.size}"
                }
                var offset = 0
                val xPk = raw.copyOfRange(offset, offset + X25519_KEY_BYTES); offset += X25519_KEY_BYTES
                val mlKemPk = raw.copyOfRange(offset, offset + MLKEM768_PK_BYTES); offset += MLKEM768_PK_BYTES
                val edPk = raw.copyOfRange(offset, offset + ED25519_PK_BYTES); offset += ED25519_PK_BYTES
                val mlDsaPk = raw.copyOfRange(offset, offset + MLDSA65_PK_BYTES)
                return IdentityPublicV2(xPk, mlKemPk, edPk, mlDsaPk)
            }
        }
    }

    data class IdentityPrivateV2(
        val kemX25519Sk: ByteArray,
        val kemMlKem768Seed: ByteArray,
        val sigEd25519Sk: ByteArray,
        val sigMlDsa65Seed: ByteArray
    ) {
        init {
            require(kemX25519Sk.size == X25519_KEY_BYTES) { "Invalid X25519 sk length: ${kemX25519Sk.size}" }
            require(kemMlKem768Seed.size == MLKEM768_SEED_BYTES) { "Invalid ML-KEM-768 seed length: ${kemMlKem768Seed.size}" }
            require(sigEd25519Sk.size == ED25519_SK_BYTES) { "Invalid Ed25519 sk length: ${sigEd25519Sk.size}" }
            require(sigMlDsa65Seed.size == MLDSA65_SEED_BYTES) { "Invalid ML-DSA-65 seed length: ${sigMlDsa65Seed.size}" }
        }

        fun toBytes(): ByteArray =
            concat(kemX25519Sk, kemMlKem768Seed, sigEd25519Sk, sigMlDsa65Seed)

        fun expandMlKemPrivateKey(): MLKEMPrivateKeyParameters =
            MLKEMPrivateKeyParameters(MLKEMParameters.ml_kem_768, kemMlKem768Seed)

        fun expandMlDsaPrivateKey(): MLDSAPrivateKeyParameters =
            MLDSAPrivateKeyParameters(MLDSAParameters.ml_dsa_65, sigMlDsa65Seed)

        fun derivePublic(): IdentityPublicV2 {
            val xPk = X25519PrivateKeyParameters(kemX25519Sk, 0).generatePublicKey().encoded
            val mlKemSk = expandMlKemPrivateKey()
            val mlKemPk = mlKemSk.publicKey
            val edPk = Ed25519PrivateKeyParameters(sigEd25519Sk, 0).generatePublicKey().encoded
            val mlDsaSk = expandMlDsaPrivateKey()
            val mlDsaPk = mlDsaSk.publicKey
            return IdentityPublicV2(xPk, mlKemPk, edPk, mlDsaPk)
        }

        companion object {
            fun fromBytes(raw: ByteArray): IdentityPrivateV2 {
                require(raw.size == IDENTITY_PRIVATE_V2_BYTES) {
                    "IdentityPrivateV2 must be $IDENTITY_PRIVATE_V2_BYTES bytes, got ${raw.size}"
                }
                var offset = 0
                val xSk = raw.copyOfRange(offset, offset + X25519_KEY_BYTES); offset += X25519_KEY_BYTES
                val mlKemSeed = raw.copyOfRange(offset, offset + MLKEM768_SEED_BYTES); offset += MLKEM768_SEED_BYTES
                val edSk = raw.copyOfRange(offset, offset + ED25519_SK_BYTES); offset += ED25519_SK_BYTES
                val mlDsaSeed = raw.copyOfRange(offset, offset + MLDSA65_SEED_BYTES)
                return IdentityPrivateV2(xSk, mlKemSeed, edSk, mlDsaSeed)
            }

            fun generate(): Pair<IdentityPublicV2, IdentityPrivateV2> {
                val xSkParams = X25519PrivateKeyParameters(rng)
                val xSk = xSkParams.encoded
                val xPk = xSkParams.generatePublicKey().encoded

                val mlKemGen = MLKEMKeyPairGenerator()
                mlKemGen.init(MLKEMKeyGenerationParameters(rng, MLKEMParameters.ml_kem_768))
                val mlKemKp = mlKemGen.generateKeyPair()
                val mlKemSk = mlKemKp.private as MLKEMPrivateKeyParameters
                val mlKemPk = mlKemKp.public as MLKEMPublicKeyParameters

                val edSkParams = Ed25519PrivateKeyParameters(rng)
                val edSk = edSkParams.encoded
                val edPk = edSkParams.generatePublicKey().encoded

                val mlDsaGen = MLDSAKeyPairGenerator()
                mlDsaGen.init(MLDSAKeyGenerationParameters(rng, MLDSAParameters.ml_dsa_65))
                val mlDsaKp = mlDsaGen.generateKeyPair()
                val mlDsaSk = mlDsaKp.private as MLDSAPrivateKeyParameters
                val mlDsaPk = mlDsaKp.public as MLDSAPublicKeyParameters

                val pub = IdentityPublicV2(xPk, mlKemPk.encoded, edPk, mlDsaPk.encoded)
                val priv = IdentityPrivateV2(xSk, mlKemSk.seed, edSk, mlDsaSk.seed)
                return pub to priv
            }
        }
    }

    data class KemEncapResult(
        val kemCt: ByteArray,
        val salt16: ByteArray,
        val ephX25519Pk: ByteArray,
        val ssX25519: ByteArray,
        val ssMlKem: ByteArray,
        val transcriptHash: ByteArray,
        val aeadKey: ByteArray
    )

    data class KemDecapResult(
        val ssX25519: ByteArray,
        val ssMlKem: ByteArray,
        val transcriptHash: ByteArray,
        val aeadKey: ByteArray
    )

    data class BridgeSessionKeys(
        val transcriptHash: ByteArray,
        val c2sKey: ByteArray,
        val s2cKey: ByteArray,
        val c2sIvPrefix: ByteArray,
        val s2cIvPrefix: ByteArray,
        val authKey: ByteArray
    )

    // --- Base64url & Hex & Canonical JSON ---

    fun b64uEncode(data: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(data)

    fun b64uDecode(str: String): ByteArray =
        Base64.getUrlDecoder().decode(str)

    fun toHex(bytes: ByteArray): String {
        val hexChars = CharArray(bytes.size * 2)
        val digits = "0123456789abcdef"
        for (i in bytes.indices) {
            val v = bytes[i].toInt() and 0xFF
            hexChars[i * 2] = digits[v ushr 4]
            hexChars[i * 2 + 1] = digits[v and 0x0F]
        }
        return String(hexChars)
    }

    fun fromHex(hex: String): ByteArray {
        require(hex.length % 2 == 0) { "Odd hex length" }
        return ByteArray(hex.length / 2) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun canonicalJsonBytes(obj: Any?): ByteArray =
        canonicalJsonString(obj).toByteArray(StandardCharsets.UTF_8)

    fun canonicalJsonString(obj: Any?): String {
        val sb = StringBuilder()
        writeCanonicalJson(obj, sb)
        return sb.toString()
    }

    private fun writeCanonicalJson(value: Any?, sb: StringBuilder) {
        when (value) {
            null, JSONObject.NULL -> sb.append("null")
            is Boolean -> sb.append(if (value) "true" else "false")
            is Number -> sb.append(value.toString())
            is String -> appendJsonString(value, sb)
            is JSONObject -> {
                val sorted = TreeMap<String, Any?>()
                val keys = value.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    sorted[k] = value.get(k)
                }
                sb.append('{')
                var first = true
                for ((k, v) in sorted) {
                    if (!first) sb.append(',')
                    first = false
                    appendJsonString(k, sb)
                    sb.append(':')
                    writeCanonicalJson(v, sb)
                }
                sb.append('}')
            }
            is Map<*, *> -> {
                val sorted = TreeMap<String, Any?>()
                for ((k, v) in value) {
                    sorted[k.toString()] = v
                }
                sb.append('{')
                var first = true
                for ((k, v) in sorted) {
                    if (!first) sb.append(',')
                    first = false
                    appendJsonString(k, sb)
                    sb.append(':')
                    writeCanonicalJson(v, sb)
                }
                sb.append('}')
            }
            is JSONArray -> {
                sb.append('[')
                for (i in 0 until value.length()) {
                    if (i > 0) sb.append(',')
                    writeCanonicalJson(value.get(i), sb)
                }
                sb.append(']')
            }
            is Iterable<*> -> {
                sb.append('[')
                var first = true
                for (item in value) {
                    if (!first) sb.append(',')
                    first = false
                    writeCanonicalJson(item, sb)
                }
                sb.append(']')
            }
            else -> appendJsonString(value.toString(), sb)
        }
    }

    private fun appendJsonString(s: String, sb: StringBuilder) {
        sb.append('"')
        for (ch in s) {
            when (ch) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                '\b' -> sb.append("\\b")
                '\u000C' -> sb.append("\\f")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> {
                    if (ch.code < 0x20) {
                        sb.append(String.format("\\u%04x", ch.code))
                    } else {
                        sb.append(ch)
                    }
                }
            }
        }
        sb.append('"')
    }

    // --- Hybrid KEM (X25519 + ML-KEM-768 -> HKDF-SHA256) ---

    fun hybridKemEncapsulate(
        recipientPk: IdentityPublicV2,
        salt16: ByteArray = randomBytes(16),
        domainLabel: ByteArray = KEM_DOMAIN_ENVELOPE,
        ephemeralX25519Sk: ByteArray? = null
    ): KemEncapResult {
        require(salt16.size == 16) { "salt16 must be 16 bytes" }
        val ephSkParams = if (ephemeralX25519Sk != null) {
            X25519PrivateKeyParameters(ephemeralX25519Sk, 0)
        } else {
            X25519PrivateKeyParameters(rng)
        }
        val ephPk = ephSkParams.generatePublicKey().encoded
        val ssX25519 = x25519Agree(ephSkParams, recipientPk.kemX25519Pk)

        val rcptMlKemPk = MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, recipientPk.kemMlKem768Pk)
        val kemGen = MLKEMGenerator(rng)
        val encap = kemGen.generateEncapsulated(rcptMlKemPk)
        val ssMlKem = encap.secret
        val mlKemCt = encap.encapsulation

        val kemCt = concat(ephPk, mlKemCt)
        val ikm = concat(ssMlKem, ssX25519)
        val th = sha256(ephPk, recipientPk.kemX25519Pk, mlKemCt, recipientPk.kemMlKem768Pk)
        val info = concat(domainLabel, byteArrayOf(0x00), th)
        val aeadKey = hkdfSha256(ikm, salt16, info, 32)
        return KemEncapResult(kemCt, salt16, ephPk, ssX25519, ssMlKem, th, aeadKey)
    }

    fun hybridKemDecapsulate(
        recipientSk: IdentityPrivateV2,
        recipientPk: IdentityPublicV2,
        kemCt: ByteArray,
        salt16: ByteArray,
        domainLabel: ByteArray = KEM_DOMAIN_ENVELOPE
    ): KemDecapResult {
        require(kemCt.size == HYBRID_KEM_CT_BYTES) {
            "kemCt must be $HYBRID_KEM_CT_BYTES bytes, got ${kemCt.size}"
        }
        require(salt16.size == 16) { "salt16 must be 16 bytes" }
        val ephPk = kemCt.copyOfRange(0, X25519_KEY_BYTES)
        val mlKemCt = kemCt.copyOfRange(X25519_KEY_BYTES, HYBRID_KEM_CT_BYTES)

        val skParams = X25519PrivateKeyParameters(recipientSk.kemX25519Sk, 0)
        val ssX25519 = x25519Agree(skParams, ephPk)

        val mlKemSk = recipientSk.expandMlKemPrivateKey()
        val extractor = MLKEMExtractor(mlKemSk)
        val ssMlKem = extractor.extractSecret(mlKemCt)

        val ikm = concat(ssMlKem, ssX25519)
        val th = sha256(ephPk, recipientPk.kemX25519Pk, mlKemCt, recipientPk.kemMlKem768Pk)
        val info = concat(domainLabel, byteArrayOf(0x00), th)
        val aeadKey = hkdfSha256(ikm, salt16, info, 32)
        return KemDecapResult(ssX25519, ssMlKem, th, aeadKey)
    }

    private fun x25519Agree(sk: X25519PrivateKeyParameters, peerPkBytes: ByteArray): ByteArray {
        val agreement = X25519Agreement()
        agreement.init(sk)
        val ss = ByteArray(agreement.agreementSize)
        try {
            agreement.calculateAgreement(X25519PublicKeyParameters(peerPkBytes, 0), ss, 0)
        } catch (e: IllegalStateException) {
            throw SecurityException("Rejected all-zero X25519 shared secret", e)
        }
        if (ss.all { it == 0.toByte() }) {
            throw SecurityException("Rejected all-zero X25519 shared secret")
        }
        return ss
    }

    // --- Hybrid Signatures (Ed25519 + Pure ML-DSA-65) ---

    fun hybridSign(
        signerSk: IdentityPrivateV2,
        signerPk: IdentityPublicV2,
        ctx: String,
        payload: ByteArray
    ): ByteArray {
        val ctxBytes = validateSigCtx(ctx)
        val mHybrid = buildHybridSigMessage(signerPk, ctxBytes, payload)

        val edSigner = Ed25519Signer()
        edSigner.init(true, Ed25519PrivateKeyParameters(signerSk.sigEd25519Sk, 0))
        edSigner.update(mHybrid, 0, mHybrid.size)
        val edSig = edSigner.generateSignature()

        val mlDsaSk = signerSk.expandMlDsaPrivateKey()
        val mlSigner = MLDSASigner()
        mlSigner.init(true, ParametersWithContext(mlDsaSk, ctxBytes))
        mlSigner.update(mHybrid, 0, mHybrid.size)
        val mlSig = mlSigner.generateSignature()

        val sig = concat(edSig, mlSig)
        require(sig.size == HYBRID_SIG_V2_BYTES) { "Unexpected sig size: ${sig.size}" }
        return sig
    }

    fun hybridVerify(
        signerPk: IdentityPublicV2,
        ctx: String,
        payload: ByteArray,
        sigV2: ByteArray
    ): Boolean {
        if (sigV2.size != HYBRID_SIG_V2_BYTES) return false
        val ctxBytes = try {
            validateSigCtx(ctx)
        } catch (_: IllegalArgumentException) {
            return false
        }
        val mHybrid = buildHybridSigMessage(signerPk, ctxBytes, payload)
        val edSig = sigV2.copyOfRange(0, ED25519_SIG_BYTES)
        val mlSig = sigV2.copyOfRange(ED25519_SIG_BYTES, HYBRID_SIG_V2_BYTES)

        val edVerifier = Ed25519Signer()
        edVerifier.init(false, Ed25519PublicKeyParameters(signerPk.sigEd25519Pk, 0))
        edVerifier.update(mHybrid, 0, mHybrid.size)
        if (!edVerifier.verifySignature(edSig)) return false

        val mlDsaPk = MLDSAPublicKeyParameters(MLDSAParameters.ml_dsa_65, signerPk.sigMlDsa65Pk)
        val mlVerifier = MLDSASigner()
        mlVerifier.init(false, ParametersWithContext(mlDsaPk, ctxBytes))
        mlVerifier.update(mHybrid, 0, mHybrid.size)
        return mlVerifier.verifySignature(mlSig)
    }

    private fun validateSigCtx(ctx: String): ByteArray {
        val bytes = ctx.toByteArray(StandardCharsets.US_ASCII)
        require(bytes.size in 1..255) { "Signature ctx must be 1..255 ASCII bytes" }
        return bytes
    }

    private fun buildHybridSigMessage(
        signerPk: IdentityPublicV2,
        ctxBytes: ByteArray,
        payload: ByteArray
    ): ByteArray = concat(
        "SERENITY-HYBRID-SIG-V2\u0000".toByteArray(StandardCharsets.US_ASCII),
        byteArrayOf(ctxBytes.size.toByte()),
        ctxBytes,
        signerPk.pkBind(),
        sha256(payload)
    )

    // --- Argon2id KDF & Vault Verifier ---

    fun deriveArgon2idKey(
        passwordUtf8: ByteArray,
        salt: ByteArray,
        mKib: Int = ARGON2_MOBILE_M_KIB,
        t: Int = ARGON2_MOBILE_T,
        p: Int = ARGON2_MOBILE_P,
        outLen: Int = 32,
        enforceFloor: Boolean = true
    ): ByteArray {
        if (enforceFloor) {
            require(mKib >= ARGON2_FLOOR_M_KIB) { "Argon2id m_kib below floor: $mKib < $ARGON2_FLOOR_M_KIB" }
            require(t >= ARGON2_FLOOR_T) { "Argon2id t below floor: $t < $ARGON2_FLOOR_T" }
            require(p >= ARGON2_FLOOR_P) { "Argon2id p below floor: $p < $ARGON2_FLOOR_P" }
            require(salt.size >= ARGON2_MIN_SALT_BYTES) { "Argon2id salt below floor: ${salt.size}" }
        }
        val params = Argon2Parameters.Builder(Argon2Parameters.ARGON2_id)
            .withVersion(Argon2Parameters.ARGON2_VERSION_13)
            .withMemoryAsKB(mKib)
            .withIterations(t)
            .withParallelism(p)
            .withSalt(salt)
            .build()
        val gen = Argon2BytesGenerator()
        gen.init(params)
        val out = ByteArray(outLen)
        gen.generateBytes(passwordUtf8, out, 0, outLen)
        return out
    }

    fun computeVaultVerifierV2(derivedKey: ByteArray): String {
        val tag = "SERENITY_VAULT_VERIFIER_V2".toByteArray(StandardCharsets.US_ASCII)
        return toHex(hmacSha256(derivedKey, tag))
    }

    fun verifyVaultVerifierV2(derivedKey: ByteArray, expectedHex: String): Boolean {
        val actual = computeVaultVerifierV2(derivedKey).toByteArray(StandardCharsets.US_ASCII)
        val expected = expectedHex.lowercase().toByteArray(StandardCharsets.US_ASCII)
        return MessageDigest.isEqual(actual, expected)
    }

    // --- SERENITY_ENCZ_V2 ---

    fun enczV2Encrypt(
        key: ByteArray,
        plaintext: ByteArray,
        contextId: String,
        compress: Boolean = true,
        nonce: ByteArray = randomBytes(12)
    ): ByteArray {
        require(key.size == 32) { "ENCZ_V2 key must be 32 bytes" }
        require(nonce.size == 12) { "ENCZ_V2 nonce must be 12 bytes" }
        val flags: Byte = if (compress) 0x01 else 0x00
        val body = if (compress) zlibCompress(plaintext) else plaintext
        val aad = concat(ENCZ_V2_MAGIC, byteArrayOf(flags), contextId.toByteArray(StandardCharsets.UTF_8))
        val ct = aesGcmEncrypt(key, nonce, body, aad)
        return concat(ENCZ_V2_MAGIC, byteArrayOf(flags), nonce, ct)
    }

    fun enczV2Decrypt(key: ByteArray, blob: ByteArray, contextId: String): ByteArray {
        require(key.size == 32) { "ENCZ_V2 key must be 32 bytes" }
        require(blob.size > 29) { "ENCZ_V2 blob too short" }
        val magic = blob.copyOfRange(0, 16)
        require(magic.contentEquals(ENCZ_V2_MAGIC)) { "Invalid SERENITY_ENCZ_V2 magic" }
        val flags = blob[16]
        require((flags.toInt() and 0xFE) == 0) { "Unknown SERENITY_ENCZ_V2 flag bits: $flags" }
        val nonce = blob.copyOfRange(17, 29)
        val ct = blob.copyOfRange(29, blob.size)
        val aad = concat(ENCZ_V2_MAGIC, byteArrayOf(flags), contextId.toByteArray(StandardCharsets.UTF_8))
        val body = aesGcmDecrypt(key, nonce, ct, aad)
        return if ((flags.toInt() and 0x01) != 0) zlibDecompress(body) else body
    }

    fun isEnczV2(blob: ByteArray): Boolean =
        blob.size > 29 && blob.copyOfRange(0, 16).contentEquals(ENCZ_V2_MAGIC)

    // --- SERENITY_SMP_V2 ---

    fun smpV2EncryptPassphrase(
        passwordUtf8: ByteArray,
        innerJsonBytes: ByteArray,
        mKib: Int = ARGON2_MOBILE_M_KIB,
        t: Int = ARGON2_MOBILE_T,
        p: Int = ARGON2_MOBILE_P
    ): String {
        val salt = randomBytes(16)
        val key = deriveArgon2idKey(passwordUtf8, salt, mKib, t, p, 32, enforceFloor = true)
        val nonce = randomBytes(12)
        val paramsHeader = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
            .put(0x11.toByte())
            .putInt(mKib)
            .putShort(t.toShort())
            .put(p.toByte())
            .array()
        val header = concat(SMP_V2_MAGIC, paramsHeader, salt) // 16 + 8 + 16 = 40B
        val compressed = zlibCompress(innerJsonBytes)
        val ct = aesGcmEncrypt(key, nonce, compressed, header)
        return b64uEncode(concat(header, nonce, ct))
    }

    fun smpV2EncryptKem(recipientPk: IdentityPublicV2, innerJsonBytes: ByteArray): String {
        val encap = hybridKemEncapsulate(recipientPk)
        val nonce = randomBytes(12)
        val header = concat(SMP_V2_MAGIC, byteArrayOf(0x12), encap.kemCt, encap.salt16) // 16+1+1120+16 = 1153B
        val compressed = zlibCompress(innerJsonBytes)
        val ct = aesGcmEncrypt(encap.aeadKey, nonce, compressed, header)
        return b64uEncode(concat(header, nonce, ct))
    }

    fun smpV2Decrypt(
        blobB64u: String,
        passwordUtf8: ByteArray? = null,
        recipientSk: IdentityPrivateV2? = null,
        recipientPk: IdentityPublicV2? = null
    ): ByteArray {
        val raw = b64uDecode(blobB64u)
        require(raw.size > 17) { "SMP_V2 packet too short" }
        val magic = raw.copyOfRange(0, 16)
        require(magic.contentEquals(SMP_V2_MAGIC)) { "Invalid SERENITY_SMP_V2 magic" }
        val mode = raw[16].toInt() and 0xFF
        return when (mode) {
            0x11 -> {
                require(passwordUtf8 != null) { "Passphrase required for SMP_V2 mode 0x11" }
                require(raw.size > 40 + 12) { "SMP_V2 mode 0x11 packet too short" }
                val bb = ByteBuffer.wrap(raw, 17, 7).order(ByteOrder.BIG_ENDIAN)
                val mKib = bb.int
                val t = bb.short.toInt() and 0xFFFF
                val p = bb.get().toInt() and 0xFF
                val salt = raw.copyOfRange(24, 40)
                val aad = raw.copyOfRange(0, 40)
                val nonce = raw.copyOfRange(40, 52)
                val ct = raw.copyOfRange(52, raw.size)
                val key = deriveArgon2idKey(passwordUtf8, salt, mKib, t, p, 32, enforceFloor = true)
                val compressed = aesGcmDecrypt(key, nonce, ct, aad)
                zlibDecompress(compressed)
            }
            0x12 -> {
                require(recipientSk != null && recipientPk != null) {
                    "Recipient keys required for SMP_V2 mode 0x12"
                }
                require(raw.size > 1153 + 12) { "SMP_V2 mode 0x12 packet too short" }
                val kemCt = raw.copyOfRange(17, 1137)
                val salt = raw.copyOfRange(1137, 1153)
                val aad = raw.copyOfRange(0, 1153)
                val nonce = raw.copyOfRange(1153, 1165)
                val ct = raw.copyOfRange(1165, raw.size)
                val decap = hybridKemDecapsulate(recipientSk, recipientPk, kemCt, salt)
                val compressed = aesGcmDecrypt(decap.aeadKey, nonce, ct, aad)
                zlibDecompress(compressed)
            }
            else -> throw IllegalArgumentException("Unsupported SMP_V2 mode: $mode")
        }
    }

    // --- SERENITY_JSON_V2 ---

    fun jsonV2Seal(
        recipientPk: IdentityPublicV2,
        senderSk: IdentityPrivateV2,
        senderPk: IdentityPublicV2,
        plaintext: ByteArray,
        aadCtx: String = "envelope"
    ): String {
        val rcptKid = recipientPk.fpV2()
        val senderKid = senderPk.fpV2()
        val encap = hybridKemEncapsulate(recipientPk)
        val nonce = randomBytes(12)
        val aad = buildJsonV2Aad(rcptKid, aadCtx, encap.salt16, encap.kemCt)
        val ct = aesGcmEncrypt(encap.aeadKey, nonce, plaintext, aad)
        val env = JSONObject().apply {
            put("v", 2)
            put("alg", "X25519-MLKEM768-HKDFSHA256-AES256GCM")
            put("kid", rcptKid)
            put("salt", b64uEncode(encap.salt16))
            put("kem_ct", b64uEncode(encap.kemCt))
            put("nonce", b64uEncode(nonce))
            put("aad_ctx", aadCtx)
            put("ct", b64uEncode(ct))
        }
        val sig = hybridSign(senderSk, senderPk, CTX_SIG_ENVELOPE, canonicalJsonBytes(env))
        val sigObj = JSONObject().apply {
            put("alg", "Ed25519-MLDSA65")
            put("kid", senderKid)
            put("ctx", CTX_SIG_ENVELOPE)
            put("val", b64uEncode(sig))
        }
        env.put("sig", sigObj)
        return env.toString()
    }

    fun jsonV2Open(
        envelopeJson: String,
        recipientSk: IdentityPrivateV2,
        recipientPk: IdentityPublicV2,
        senderPk: IdentityPublicV2
    ): ByteArray {
        val env = JSONObject(envelopeJson)
        require(env.getInt("v") == 2) { "Unsupported JSON_V2 version" }
        require(env.getString("alg") == "X25519-MLKEM768-HKDFSHA256-AES256GCM") { "Unsupported JSON_V2 alg" }
        val kid = env.getString("kid")
        require(kid == recipientPk.fpV2()) { "JSON_V2 recipient kid mismatch" }
        val salt = b64uDecode(env.getString("salt"))
        val kemCt = b64uDecode(env.getString("kem_ct"))
        val nonce = b64uDecode(env.getString("nonce"))
        val aadCtx = env.getString("aad_ctx")
        val ct = b64uDecode(env.getString("ct"))

        val sigObj = env.getJSONObject("sig")
        require(sigObj.getString("alg") == "Ed25519-MLDSA65") { "Unsupported sig alg" }
        require(sigObj.getString("kid") == senderPk.fpV2()) { "JSON_V2 sender kid mismatch" }
        val sigCtx = sigObj.getString("ctx")
        require(sigCtx == CTX_SIG_ENVELOPE) { "Unexpected JSON_V2 sig ctx: $sigCtx" }
        val sigBytes = b64uDecode(sigObj.getString("val"))
        val envWithoutSig = JSONObject(env.toString()).apply { remove("sig") }
        if (!hybridVerify(senderPk, sigCtx, canonicalJsonBytes(envWithoutSig), sigBytes)) {
            throw SecurityException("JSON_V2 hybrid signature verification failed")
        }

        val decap = hybridKemDecapsulate(recipientSk, recipientPk, kemCt, salt)
        val aad = buildJsonV2Aad(kid, aadCtx, salt, kemCt)
        return aesGcmDecrypt(decap.aeadKey, nonce, ct, aad)
    }

    private fun buildJsonV2Aad(
        kidAscii: String,
        aadCtxAscii: String,
        salt16: ByteArray,
        kemCt: ByteArray
    ): ByteArray = concat(
        "SERENITY-JSON-V2\u0000".toByteArray(StandardCharsets.US_ASCII),
        kidAscii.toByteArray(StandardCharsets.US_ASCII),
        byteArrayOf(0x00),
        aadCtxAscii.toByteArray(StandardCharsets.US_ASCII),
        byteArrayOf(0x00),
        salt16,
        kemCt
    )

    // --- pqc_v2: Secret String Format ---

    fun secretV2Encrypt(
        masterKey: ByteArray,
        fieldCtx: String,
        plaintext: ByteArray,
        kdfId: Byte = 0x02
    ): String {
        val salt = randomBytes(16)
        val nonce = randomBytes(12)
        val key = deriveSecretKey(kdfId, salt, fieldCtx, masterKey, null)
        val aad = buildSecretV2Aad(kdfId, salt, fieldCtx)
        val ct = aesGcmEncrypt(key, nonce, plaintext, aad)
        val payload = concat(byteArrayOf(0x02, kdfId), salt, nonce, ct)
        return "pqc_v2:" + b64uEncode(payload)
    }

    fun secretV2Decrypt(
        sealed: String,
        fieldCtx: String,
        masterKey: ByteArray? = null,
        passwordUtf8: ByteArray? = null
    ): ByteArray {
        require(sealed.startsWith("pqc_v2:")) { "Only pqc_v2: secrets are supported" }
        val raw = b64uDecode(sealed.removePrefix("pqc_v2:"))
        require(raw.size > 30) { "pqc_v2 secret too short" }
        require(raw[0] == 0x02.toByte()) { "Unsupported pqc_v2 version byte: ${raw[0]}" }
        val kdfId = raw[1]
        val salt = raw.copyOfRange(2, 18)
        val nonce = raw.copyOfRange(18, 30)
        val ct = raw.copyOfRange(30, raw.size)
        val key = deriveSecretKey(kdfId, salt, fieldCtx, masterKey, passwordUtf8)
        val aad = buildSecretV2Aad(kdfId, salt, fieldCtx)
        return aesGcmDecrypt(key, nonce, ct, aad)
    }

    private fun deriveSecretKey(
        kdfId: Byte,
        salt16: ByteArray,
        fieldCtx: String,
        masterKey: ByteArray?,
        passwordUtf8: ByteArray?
    ): ByteArray = when (kdfId) {
        0x01.toByte() -> {
            require(passwordUtf8 != null) { "Password required for kdf_id 0x01" }
            deriveArgon2idKey(passwordUtf8, salt16)
        }
        0x02.toByte() -> {
            require(masterKey != null && masterKey.size == 32) { "32B master key required for kdf_id 0x02" }
            val info = concat(
                "SERENITY_SECRET_V2\u0000".toByteArray(StandardCharsets.US_ASCII),
                fieldCtx.toByteArray(StandardCharsets.UTF_8)
            )
            hkdfSha256(masterKey, salt16, info, 32)
        }
        else -> throw IllegalArgumentException("Unsupported pqc_v2 kdf_id: $kdfId")
    }

    private fun buildSecretV2Aad(kdfId: Byte, salt16: ByteArray, fieldCtx: String): ByteArray =
        concat(
            SECRET_V2_MAGIC,
            byteArrayOf(0x02, kdfId),
            salt16,
            fieldCtx.toByteArray(StandardCharsets.UTF_8)
        )

    // --- Bridge Handshake & Framing ---

    fun bridgeTranscriptHash(
        clientHelloCanonicalBytes: ByteArray,
        serverNonce: ByteArray,
        kemCtToClient: ByteArray,
        sessionId: String
    ): ByteArray {
        require(serverNonce.size == 32) { "serverNonce must be 32 bytes" }
        require(kemCtToClient.size == HYBRID_KEM_CT_BYTES) { "kemCtToClient must be 1120 bytes" }
        return sha256(
            clientHelloCanonicalBytes,
            serverNonce,
            kemCtToClient,
            sessionId.toByteArray(StandardCharsets.UTF_8)
        )
    }

    fun bridgeDeriveSessionKeys(
        ssEphMlKem: ByteArray,
        ssEphX25519: ByteArray,
        ssStaticMlKem: ByteArray,
        ssStaticX25519: ByteArray,
        clientNonce: ByteArray,
        serverNonce: ByteArray,
        transcriptHash: ByteArray
    ): BridgeSessionKeys {
        require(ssEphMlKem.size == 32 && ssEphX25519.size == 32)
        require(ssStaticMlKem.size == 32 && ssStaticX25519.size == 32)
        require(clientNonce.size == 32 && serverNonce.size == 32 && transcriptHash.size == 32)

        val ikm = concat(ssEphMlKem, ssEphX25519, ssStaticMlKem, ssStaticX25519)
        val salt = concat(clientNonce, serverNonce)
        val info = concat(BRIDGE_SESSION_INFO_PREFIX, transcriptHash)
        val okm = hkdfSha256(ikm, salt, info, 104)

        return BridgeSessionKeys(
            transcriptHash = transcriptHash,
            c2sKey = okm.copyOfRange(0, 32),
            s2cKey = okm.copyOfRange(32, 64),
            c2sIvPrefix = okm.copyOfRange(64, 68),
            s2cIvPrefix = okm.copyOfRange(68, 72),
            authKey = okm.copyOfRange(72, 104)
        )
    }

    fun bridgeEncryptFrame(
        key: ByteArray,
        ivPrefix: ByteArray,
        direction: String,
        sessionId: String,
        seq: Long,
        plaintext: ByteArray
    ): JSONObject {
        val (nonce, aad) = bridgeFrameParams(ivPrefix, direction, sessionId, seq)
        val ct = aesGcmEncrypt(key, nonce, plaintext, aad)
        return JSONObject().apply {
            put("v", 2)
            put("sid", sessionId)
            put("seq", seq)
            put("ct", b64uEncode(ct))
        }
    }

    fun bridgeDecryptFrame(
        key: ByteArray,
        ivPrefix: ByteArray,
        direction: String,
        expectedSessionId: String,
        frame: JSONObject
    ): ByteArray {
        require(frame.getInt("v") == 2) { "Invalid bridge frame version" }
        val sid = frame.getString("sid")
        require(sid == expectedSessionId) { "Bridge frame session_id mismatch" }
        val seq = frame.getLong("seq")
        val ct = b64uDecode(frame.getString("ct"))
        val (nonce, aad) = bridgeFrameParams(ivPrefix, direction, sid, seq)
        return aesGcmDecrypt(key, nonce, ct, aad)
    }

    private fun bridgeFrameParams(
        ivPrefix: ByteArray,
        direction: String,
        sessionId: String,
        seq: Long
    ): Pair<ByteArray, ByteArray> {
        require(ivPrefix.size == 4) { "ivPrefix must be 4 bytes" }
        require(direction == "C2S" || direction == "S2C") { "Invalid bridge direction: $direction" }
        require(seq >= 0) { "seq must be non-negative" }
        val seqBytes = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(seq).array()
        val nonce = concat(ivPrefix, seqBytes)
        val aad = concat(
            BRIDGE_AAD_PREFIX,
            direction.toByteArray(StandardCharsets.US_ASCII),
            sessionId.toByteArray(StandardCharsets.UTF_8),
            byteArrayOf(0x00),
            seqBytes
        )
        return nonce to aad
    }

    // --- Primitive Helpers ---

    fun randomBytes(len: Int): ByteArray {
        val b = ByteArray(len)
        rng.nextBytes(b)
        return b
    }

    fun sha256(vararg parts: ByteArray): ByteArray {
        val digest = SHA256Digest()
        for (p in parts) {
            digest.update(p, 0, p.size)
        }
        val out = ByteArray(digest.digestSize)
        digest.doFinal(out, 0)
        return out
    }

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val hmac = HMac(SHA256Digest())
        hmac.init(KeyParameter(key))
        hmac.update(data, 0, data.size)
        val out = ByteArray(hmac.macSize)
        hmac.doFinal(out, 0)
        return out
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray {
        val hkdf = HKDFBytesGenerator(SHA256Digest())
        hkdf.init(HKDFParameters(ikm, salt, info))
        val out = ByteArray(length)
        hkdf.generateBytes(out, 0, length)
        return out
    }

    fun aesGcmEncrypt(key: ByteArray, nonce12: ByteArray, plaintext: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == 32) { "AES-256-GCM key must be 32 bytes" }
        require(nonce12.size == 12) { "AES-GCM nonce must be 12 bytes" }
        val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance())
        cipher.init(true, AEADParameters(KeyParameter(key), 128, nonce12, aad))
        val out = ByteArray(cipher.getOutputSize(plaintext.size))
        val len = cipher.processBytes(plaintext, 0, plaintext.size, out, 0)
        val finalLen = cipher.doFinal(out, len)
        return out.copyOfRange(0, len + finalLen)
    }

    fun aesGcmDecrypt(key: ByteArray, nonce12: ByteArray, ciphertext: ByteArray, aad: ByteArray): ByteArray {
        require(key.size == 32) { "AES-256-GCM key must be 32 bytes" }
        require(nonce12.size == 12) { "AES-GCM nonce must be 12 bytes" }
        val cipher = GCMBlockCipher.newInstance(AESEngine.newInstance())
        cipher.init(false, AEADParameters(KeyParameter(key), 128, nonce12, aad))
        val out = ByteArray(cipher.getOutputSize(ciphertext.size))
        val len = cipher.processBytes(ciphertext, 0, ciphertext.size, out, 0)
        val finalLen = cipher.doFinal(out, len)
        return out.copyOfRange(0, len + finalLen)
    }

    fun zlibCompress(input: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(input)
        deflater.finish()
        val out = ByteArrayOutputStream(input.size)
        val buf = ByteArray(4096)
        while (!deflater.finished()) {
            val count = deflater.deflate(buf)
            out.write(buf, 0, count)
        }
        deflater.end()
        return out.toByteArray()
    }

    fun zlibDecompress(input: ByteArray): ByteArray {
        val inflater = Inflater()
        inflater.setInput(input)
        val out = ByteArrayOutputStream(input.size * 2)
        val buf = ByteArray(4096)
        try {
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count == 0 && inflater.needsInput()) break
                out.write(buf, 0, count)
            }
        } finally {
            inflater.end()
        }
        return out.toByteArray()
    }

    fun concat(vararg parts: ByteArray): ByteArray {
        val total = parts.sumOf { it.size }
        val out = ByteArray(total)
        var pos = 0
        for (p in parts) {
            System.arraycopy(p, 0, out, pos, p.size)
            pos += p.size
        }
        return out
    }
}
