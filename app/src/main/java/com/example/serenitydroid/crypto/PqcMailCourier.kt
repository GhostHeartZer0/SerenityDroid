package com.example.serenitydroid.crypto

import org.json.JSONObject
import java.nio.charset.StandardCharsets

/**
 * SPC P2P Mail Courier parity (`serenity-peer://v2/`, `SERENITY_SMP_V2` `0x11`/`0x12`).
 * Rejects v1 HMAC-fallback invites and seals peer keys in `AndroidKeystoreVault`.
 */
class PqcMailCourier(
    private val vault: AndroidKeystoreVault
) {
    companion object {
        const val INVITE_V2_PREFIX = "serenity-peer://v2/"
        const val INVITE_V1_PREFIX = "serenity-peer://"
    }

    data class PeerInviteV2(
        val fpV2: String,
        val publicKey: PqcCrypto.IdentityPublicV2,
        val displayName: String?,
        val timestamp: Long
    )

    data class OpenedEnvelopeV2(
        val protocolVersion: Int,
        val senderFpV2: String,
        val recipientFpV2: String,
        val timestamp: Long,
        val body: String,
        val signatureVerified: Boolean
    )

    fun generateInviteUri(
        displayName: String? = null,
        timestampSec: Long = System.currentTimeMillis() / 1000L
    ): String {
        val (pub, priv) = vault.getOrCreateIdentity()
        val unsigned = JSONObject().apply {
            put("v", 2)
            put("fp_v2", pub.fpV2())
            put("pk_b64u", PqcCrypto.b64uEncode(pub.toBytes()))
            put("timestamp", timestampSec)
            if (!displayName.isNullOrBlank()) {
                put("display_name", displayName)
            }
        }
        val sig = PqcCrypto.hybridSign(
            signerSk = priv,
            signerPk = pub,
            ctx = PqcCrypto.CTX_SIG_ENVELOPE,
            payload = PqcCrypto.canonicalJsonBytes(unsigned)
        )
        val full = JSONObject(unsigned.toString()).apply {
            put("sig_v2", PqcCrypto.b64uEncode(sig))
        }
        val compressed = PqcCrypto.zlibCompress(PqcCrypto.canonicalJsonBytes(full))
        return INVITE_V2_PREFIX + PqcCrypto.b64uEncode(compressed)
    }

    fun parseAndVerifyInviteUri(uri: String): PeerInviteV2 {
        if (!uri.startsWith(INVITE_V2_PREFIX)) {
            if (uri.startsWith(INVITE_V1_PREFIX)) {
                throw SecurityException("Rejected v1 serenity-peer:// HMAC invite (downgrade prohibited)")
            }
            throw IllegalArgumentException("Invalid serenity-peer://v2/ invite URI")
        }
        val encoded = uri.removePrefix(INVITE_V2_PREFIX)
        val jsonBytes = PqcCrypto.zlibDecompress(PqcCrypto.b64uDecode(encoded))
        val obj = JSONObject(String(jsonBytes, StandardCharsets.UTF_8))
        require(obj.getInt("v") == 2) { "Unsupported invite version" }
        val fpV2 = obj.getString("fp_v2")
        val pkBytes = PqcCrypto.b64uDecode(obj.getString("pk_b64u"))
        val pk = PqcCrypto.IdentityPublicV2.fromBytes(pkBytes)
        require(pk.fpV2() == fpV2) { "Invite fp_v2 does not match IdentityPublicV2" }
        val sigBytes = PqcCrypto.b64uDecode(obj.getString("sig_v2"))

        val unsigned = JSONObject(obj.toString()).apply { remove("sig_v2") }
        val ok = PqcCrypto.hybridVerify(
            signerPk = pk,
            ctx = PqcCrypto.CTX_SIG_ENVELOPE,
            payload = PqcCrypto.canonicalJsonBytes(unsigned),
            sigV2 = sigBytes
        )
        if (!ok) {
            throw SecurityException("Invite v2 hybrid signature verification failed")
        }
        return PeerInviteV2(
            fpV2 = fpV2,
            publicKey = pk,
            displayName = if (obj.has("display_name")) obj.getString("display_name") else null,
            timestamp = obj.getLong("timestamp")
        )
    }

    fun cachePeer(invite: PeerInviteV2) {
        vault.sealPeerBytes("peer_pk_${invite.fpV2}", invite.publicKey.toBytes())
    }

    fun getCachedPeer(fpV2: String): PqcCrypto.IdentityPublicV2? {
        val raw = vault.unsealPeerBytes("peer_pk_$fpV2") ?: return null
        return PqcCrypto.IdentityPublicV2.fromBytes(raw)
    }

    fun sealP2PMessage(
        recipientFpV2: String,
        body: String,
        timestampSec: Long = System.currentTimeMillis() / 1000L
    ): String {
        val recipientPk = getCachedPeer(recipientFpV2)
            ?: throw IllegalStateException("Unknown peer fp_v2=$recipientFpV2")
        val innerBytes = buildSignedEnvelopeBytes(recipientFpV2, body, timestampSec)
        return PqcCrypto.smpV2EncryptKem(recipientPk, innerBytes)
    }

    fun sealPassphraseMessage(
        passphrase: String,
        recipientFpV2: String,
        body: String,
        timestampSec: Long = System.currentTimeMillis() / 1000L
    ): String {
        val innerBytes = buildSignedEnvelopeBytes(recipientFpV2, body, timestampSec)
        return PqcCrypto.smpV2EncryptPassphrase(
            passwordUtf8 = passphrase.toByteArray(StandardCharsets.UTF_8),
            innerJsonBytes = innerBytes
        )
    }

    fun openP2PMessage(blobB64u: String, passphrase: String? = null): OpenedEnvelopeV2 {
        val (pub, priv) = vault.getOrCreateIdentity()
        val innerBytes = PqcCrypto.smpV2Decrypt(
            blobB64u = blobB64u,
            passwordUtf8 = passphrase?.toByteArray(StandardCharsets.UTF_8),
            recipientSk = priv,
            recipientPk = pub
        )
        val obj = JSONObject(String(innerBytes, StandardCharsets.UTF_8))
        val protocolVersion = obj.getInt("protocol_version")
        require(protocolVersion == 2) { "Unsupported InterSerenityEnvelope version: $protocolVersion" }
        val senderFp = obj.getString("sender_fp_v2")
        val recipientFp = obj.getString("recipient_fp_v2")
        val ts = obj.getLong("timestamp")
        val body = obj.getString("body")
        val sigBytes = PqcCrypto.b64uDecode(obj.getString("sig_v2"))

        val unsigned = JSONObject(obj.toString()).apply { remove("sig_v2") }
        val senderPk = if (senderFp == pub.fpV2()) pub else getCachedPeer(senderFp)
        val verified = if (senderPk != null) {
            val ok = PqcCrypto.hybridVerify(
                signerPk = senderPk,
                ctx = PqcCrypto.CTX_SIG_ENVELOPE,
                payload = PqcCrypto.canonicalJsonBytes(unsigned),
                sigV2 = sigBytes
            )
            if (!ok) throw SecurityException("InterSerenityEnvelopeV2 signature verification failed")
            true
        } else {
            false
        }
        return OpenedEnvelopeV2(protocolVersion, senderFp, recipientFp, ts, body, verified)
    }

    private fun buildSignedEnvelopeBytes(
        recipientFpV2: String,
        body: String,
        timestampSec: Long
    ): ByteArray {
        val (pub, priv) = vault.getOrCreateIdentity()
        val unsigned = JSONObject().apply {
            put("protocol_version", 2)
            put("sender_fp_v2", pub.fpV2())
            put("recipient_fp_v2", recipientFpV2)
            put("timestamp", timestampSec)
            put("body", body)
        }
        val sig = PqcCrypto.hybridSign(
            signerSk = priv,
            signerPk = pub,
            ctx = PqcCrypto.CTX_SIG_ENVELOPE,
            payload = PqcCrypto.canonicalJsonBytes(unsigned)
        )
        val full = JSONObject(unsigned.toString()).apply {
            put("sig_v2", PqcCrypto.b64uEncode(sig))
        }
        return PqcCrypto.canonicalJsonBytes(full)
    }
}
