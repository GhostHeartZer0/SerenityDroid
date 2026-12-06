package com.example.serenitydroid.crypto

import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

/**
 * Paired PC Master <-> SerenityDroid 1-RTT PQC Bridge Client (`POST /api/v2/bridge/handshake`).
 * Replaces unauthenticated v1 pairing and hardcoded tokens.
 */
class BrainukePqcBridgeClient(
    private val vault: AndroidKeystoreVault
) {
    companion object {
        const val HANDSHAKE_PATH = "/api/v2/bridge/handshake"
        const val MAX_MESSAGES_PER_SESSION = 1L shl 20 // 2^20
        const val MAX_SESSION_AGE_SEC = 3600L
        private const val PINNED_MASTER_KEY = "bridge_pinned_master_pk_v2"
        private const val PAIRING_OTP_KEY = "bridge_pairing_otp_v2"
    }

    data class ClientHelloState(
        val clientHello: JSONObject,
        val clientHelloCanonicalBytes: ByteArray,
        val clientNonce: ByteArray,
        val ephPrivate: PqcCrypto.IdentityPrivateV2,
        val ephPublic: PqcCrypto.IdentityPublicV2,
        val ssStaticMlKem: ByteArray,
        val ssStaticX25519: ByteArray
    )

    class BridgeSession(
        val sessionId: String,
        val keys: PqcCrypto.BridgeSessionKeys,
        val createdAtSec: Long
    ) {
        private var txSeq: Long = 0L
        private var lastRxSeq: Long = 0L
        private var msgCount: Long = 0L

        fun needsRekey(nowSec: Long = System.currentTimeMillis() / 1000L): Boolean =
            msgCount >= MAX_MESSAGES_PER_SESSION || (nowSec - createdAtSec) >= MAX_SESSION_AGE_SEC

        @Synchronized
        fun encryptUplink(
            plaintext: ByteArray,
            nowSec: Long = System.currentTimeMillis() / 1000L
        ): JSONObject {
            if (needsRekey(nowSec)) {
                throw SecurityException("Bridge session requires rekey")
            }
            txSeq += 1
            msgCount += 1
            return PqcCrypto.bridgeEncryptFrame(
                key = keys.c2sKey,
                ivPrefix = keys.c2sIvPrefix,
                direction = "C2S",
                sessionId = sessionId,
                seq = txSeq,
                plaintext = plaintext
            )
        }

        @Synchronized
        fun decryptDownlink(
            frame: JSONObject,
            nowSec: Long = System.currentTimeMillis() / 1000L
        ): ByteArray {
            if (needsRekey(nowSec)) {
                throw SecurityException("Bridge session requires rekey")
            }
            val seq = frame.getLong("seq")
            if (seq <= lastRxSeq) {
                throw SecurityException("Replay or out-of-order bridge frame: seq=$seq <= lastRxSeq=$lastRxSeq")
            }
            val pt = PqcCrypto.bridgeDecryptFrame(
                key = keys.s2cKey,
                ivPrefix = keys.s2cIvPrefix,
                direction = "S2C",
                expectedSessionId = sessionId,
                frame = frame
            )
            lastRxSeq = seq
            msgCount += 1
            return pt
        }
    }

    fun storePinnedMaster(masterPk: PqcCrypto.IdentityPublicV2, pairingOtp: String? = null) {
        vault.sealPeerBytes(PINNED_MASTER_KEY, masterPk.toBytes())
        if (!pairingOtp.isNullOrBlank()) {
            vault.sealPeerBytes(PAIRING_OTP_KEY, pairingOtp.toByteArray(StandardCharsets.UTF_8))
        }
    }

    fun getPinnedMaster(): PqcCrypto.IdentityPublicV2? {
        val raw = vault.unsealPeerBytes(PINNED_MASTER_KEY) ?: return null
        return PqcCrypto.IdentityPublicV2.fromBytes(raw)
    }

    fun consumePairingOtp(): String? {
        val raw = vault.unsealPeerBytes(PAIRING_OTP_KEY) ?: return null
        return String(raw, StandardCharsets.UTF_8)
    }

    fun buildClientHello(
        masterPk: PqcCrypto.IdentityPublicV2,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): ClientHelloState {
        val (clientPub, clientPriv) = vault.getOrCreateIdentity()
        val clientNonce = PqcCrypto.randomBytes(32)

        val rng = SecureRandom()
        val ephXSk = X25519PrivateKeyParameters(rng)
        val ephXPk = ephXSk.generatePublicKey().encoded
        val mlKemGen = MLKEMKeyPairGenerator()
        mlKemGen.init(MLKEMKeyGenerationParameters(rng, MLKEMParameters.ml_kem_768))
        val mlKemKp = mlKemGen.generateKeyPair()
        val ephMlKemSk = mlKemKp.private as MLKEMPrivateKeyParameters
        val ephMlKemPk = mlKemKp.public as MLKEMPublicKeyParameters

        val ephPriv = PqcCrypto.IdentityPrivateV2(
            kemX25519Sk = ephXSk.encoded,
            kemMlKem768Seed = ephMlKemSk.seed,
            sigEd25519Sk = clientPriv.sigEd25519Sk,
            sigMlDsa65Seed = clientPriv.sigMlDsa65Seed
        )
        val ephPub = PqcCrypto.IdentityPublicV2(
            kemX25519Pk = ephXPk,
            kemMlKem768Pk = ephMlKemPk.encoded,
            sigEd25519Pk = clientPub.sigEd25519Pk,
            sigMlDsa65Pk = clientPub.sigMlDsa65Pk
        )

        val staticEncap = PqcCrypto.hybridKemEncapsulate(masterPk)
        val unsignedHello = JSONObject().apply {
            put("v", 2)
            put("client_fp_v2", clientPub.fpV2())
            put("client_nonce", PqcCrypto.b64uEncode(clientNonce))
            put("timestamp", nowEpochSec)
            put("client_eph_x25519_pk", PqcCrypto.b64uEncode(ephXPk))
            put("client_eph_mlkem768_pk", PqcCrypto.b64uEncode(ephMlKemPk.encoded))
            put("kem_ct_to_master", PqcCrypto.b64uEncode(staticEncap.kemCt))
        }
        val sig = PqcCrypto.hybridSign(
            signerSk = clientPriv,
            signerPk = clientPub,
            ctx = PqcCrypto.CTX_SIG_HANDSHAKE,
            payload = PqcCrypto.canonicalJsonBytes(unsignedHello)
        )
        val signedHello = JSONObject(unsignedHello.toString()).apply {
            put("client_sig", PqcCrypto.b64uEncode(sig))
        }
        return ClientHelloState(
            clientHello = signedHello,
            clientHelloCanonicalBytes = PqcCrypto.canonicalJsonBytes(signedHello),
            clientNonce = clientNonce,
            ephPrivate = ephPriv,
            ephPublic = ephPub,
            ssStaticMlKem = staticEncap.ssMlKem,
            ssStaticX25519 = staticEncap.ssX25519
        )
    }

    fun processServerHello(
        state: ClientHelloState,
        masterPk: PqcCrypto.IdentityPublicV2,
        serverHello: JSONObject,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): BridgeSession {
        require(serverHello.getInt("v") == 2) { "Unsupported ServerHello version" }
        val sessionId = serverHello.getString("session_id")
        val serverNonce = PqcCrypto.b64uDecode(serverHello.getString("server_nonce"))
        val kemCtToClient = PqcCrypto.b64uDecode(serverHello.getString("kem_ct_to_client"))
        val serverSig = PqcCrypto.b64uDecode(serverHello.getString("server_sig"))

        val th = PqcCrypto.bridgeTranscriptHash(
            clientHelloCanonicalBytes = state.clientHelloCanonicalBytes,
            serverNonce = serverNonce,
            kemCtToClient = kemCtToClient,
            sessionId = sessionId
        )
        if (!PqcCrypto.hybridVerify(masterPk, PqcCrypto.CTX_SIG_HANDSHAKE, th, serverSig)) {
            throw SecurityException("ServerHello signature verification failed")
        }

        val decapEph = PqcCrypto.hybridKemDecapsulate(
            recipientSk = state.ephPrivate,
            recipientPk = state.ephPublic,
            kemCt = kemCtToClient,
            salt16 = ByteArray(16) // raw ssEphMlKem / ssEphX25519 extracted below
        )

        val keys = PqcCrypto.bridgeDeriveSessionKeys(
            ssEphMlKem = decapEph.ssMlKem,
            ssEphX25519 = decapEph.ssX25519,
            ssStaticMlKem = state.ssStaticMlKem,
            ssStaticX25519 = state.ssStaticX25519,
            clientNonce = state.clientNonce,
            serverNonce = serverNonce,
            transcriptHash = th
        )
        return BridgeSession(sessionId, keys, nowEpochSec)
    }

    fun performHandshake(
        baseUrl: String,
        pairingOtp: String? = null,
        transport: ((String, JSONObject) -> JSONObject)? = null
    ): BridgeSession {
        val masterPk = getPinnedMaster()
            ?: throw IllegalStateException("No pinned PC master IdentityPublicV2 configured")
        val state = buildClientHello(masterPk)
        val reqBody = JSONObject(state.clientHello.toString())
        val otp = pairingOtp ?: consumePairingOtp()
        if (!otp.isNullOrBlank()) {
            reqBody.put("pairing_otp", otp)
        }
        val endpoint = baseUrl.trimEnd('/') + HANDSHAKE_PATH
        val serverHello = transport?.invoke(endpoint, reqBody) ?: postJson(endpoint, reqBody)
        return processServerHello(state, masterPk, serverHello)
    }

    private fun postJson(endpoint: String, body: JSONObject): JSONObject {
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 10_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use {
            it.write(body.toString())
        }
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val text = stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() } ?: ""
        if (code !in 200..299) {
            throw SecurityException("Bridge handshake failed HTTP $code: $text")
        }
        return JSONObject(text)
    }
}
