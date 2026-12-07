package com.example.serenitydroid.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Hardware-backed AndroidKeyStore AES-256-GCM wrapping key (`serenity_droid_pqc_master_v2`)
 * protecting a 32B master key and 160B `IdentityPrivateV2` in private storage.
 * Supports an injectable master key for JVM unit tests.
 */
class AndroidKeystoreVault private constructor(
    private val storageDir: File,
    private val masterKeyOverride: ByteArray?
) {
    constructor(context: Context) : this(
        File(context.filesDir, "pqc_vault_v2"),
        null
    )

    companion object {
        const val KEYSTORE_ALIAS = "serenity_droid_pqc_master_v2"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_FILE = "master_key_v2.bin"
        private const val IDENTITY_PRIV_FILE = "identity_v2.enc"
        private const val IDENTITY_PUB_FILE = "identity_v2.pub"
        private const val PEER_CACHE_DIR = "peers"

        fun forTesting(storageDir: File, masterKey: ByteArray = PqcCrypto.randomBytes(32)): AndroidKeystoreVault {
            require(masterKey.size == 32) { "Test masterKey must be 32 bytes" }
            return AndroidKeystoreVault(storageDir, masterKey.copyOf())
        }
    }

    private val cachedMasterKey: ByteArray by lazy {
        masterKeyOverride?.copyOf() ?: loadOrCreateHardwareWrappedMasterKey()
    }

    private fun loadOrCreateHardwareWrappedMasterKey(): ByteArray {
        storageDir.mkdirs()
        val masterFile = File(storageDir, MASTER_KEY_FILE)
        val wrappingKey = getOrCreateKeystoreWrappingKey()
        if (masterFile.exists()) {
            val raw = masterFile.readBytes()
            require(raw.size > 12) { "Corrupted wrapped master key file" }
            val iv = raw.copyOfRange(0, 12)
            val ct = raw.copyOfRange(12, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, wrappingKey, GCMParameterSpec(128, iv))
            return cipher.doFinal(ct)
        }
        val newMaster = PqcCrypto.randomBytes(32)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, wrappingKey)
        val iv = cipher.iv
        require(iv.size == 12) { "Unexpected AndroidKeyStore GCM IV size: ${iv.size}" }
        val ct = cipher.doFinal(newMaster)
        atomicWriteBytes(masterFile, PqcCrypto.concat(iv, ct))
        return newMaster
    }

    private fun getOrCreateKeystoreWrappingKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (ks.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }

        val keyGen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEYSTORE_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        keyGen.init(spec)
        return keyGen.generateKey()
    }

    @Synchronized
    fun getOrCreateIdentity(): Pair<PqcCrypto.IdentityPublicV2, PqcCrypto.IdentityPrivateV2> {
        storageDir.mkdirs()
        val privFile = File(storageDir, IDENTITY_PRIV_FILE)
        val pubFile = File(storageDir, IDENTITY_PUB_FILE)
        if (privFile.exists() && pubFile.exists()) {
            val sealed = privFile.readText(StandardCharsets.UTF_8)
            val privBytes = PqcCrypto.secretV2Decrypt(sealed, "identity_private_v2", cachedMasterKey)
            val priv = PqcCrypto.IdentityPrivateV2.fromBytes(privBytes)
            val pub = PqcCrypto.IdentityPublicV2.fromBytes(pubFile.readBytes())
            return pub to priv
        }
        val (pub, priv) = PqcCrypto.IdentityPrivateV2.generate()
        val sealed = PqcCrypto.secretV2Encrypt(cachedMasterKey, "identity_private_v2", priv.toBytes(), 0x02)
        atomicWriteBytes(privFile, sealed.toByteArray(StandardCharsets.UTF_8))
        atomicWriteBytes(pubFile, pub.toBytes())
        return pub to priv
    }

    fun sealColumn(fieldCtx: String, plaintext: String): String =
        PqcCrypto.secretV2Encrypt(
            cachedMasterKey,
            fieldCtx,
            plaintext.toByteArray(StandardCharsets.UTF_8),
            kdfId = 0x02
        )

    fun unsealColumn(fieldCtx: String, sealed: String): String {
        val bytes = PqcCrypto.secretV2Decrypt(sealed, fieldCtx, masterKey = cachedMasterKey)
        return String(bytes, StandardCharsets.UTF_8)
    }

    fun sealPeerBytes(peerKey: String, data: ByteArray) {
        val dir = File(storageDir, PEER_CACHE_DIR).apply { mkdirs() }
        val safeName = peerKey.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val sealed = PqcCrypto.secretV2Encrypt(cachedMasterKey, "peer:$peerKey", data, 0x02)
        atomicWriteBytes(File(dir, "$safeName.pqc"), sealed.toByteArray(StandardCharsets.UTF_8))
    }

    fun unsealPeerBytes(peerKey: String): ByteArray? {
        val dir = File(storageDir, PEER_CACHE_DIR)
        val safeName = peerKey.replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val file = File(dir, "$safeName.pqc")
        if (!file.exists()) return null
        val sealed = file.readText(StandardCharsets.UTF_8)
        return PqcCrypto.secretV2Decrypt(sealed, "peer:$peerKey", masterKey = cachedMasterKey)
    }

    fun writeSessionEnczV2(sessionFile: File, sessionId: String, jsonBytes: ByteArray) {
        val encrypted = PqcCrypto.enczV2Encrypt(
            key = cachedMasterKey,
            plaintext = jsonBytes,
            contextId = "session:$sessionId",
            compress = true
        )
        atomicWriteBytes(sessionFile, encrypted)
    }

    /**
     * Reads an encrypted SERENITY_ENCZ_V2 session file, or transparently reads a legacy
     * plaintext `.json` session file (and optionally upgrades it to SERENITY_ENCZ_V2 in place).
     */
    fun readSessionText(
        sessionFile: File,
        sessionId: String,
        upgradeLegacyInPlace: Boolean = false
    ): String? {
        if (!sessionFile.exists()) return null
        val raw = sessionFile.readBytes()
        if (raw.isEmpty()) return null
        return if (PqcCrypto.isEnczV2(raw)) {
            val pt = PqcCrypto.enczV2Decrypt(cachedMasterKey, raw, "session:$sessionId")
            String(pt, StandardCharsets.UTF_8)
        } else {
            val legacyText = String(raw, StandardCharsets.UTF_8)
            if (upgradeLegacyInPlace) {
                writeSessionEnczV2(sessionFile, sessionId, raw)
            }
            legacyText
        }
    }

    private fun atomicWriteBytes(target: File, data: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(target)) {
            target.writeBytes(data)
            tmp.delete()
        }
    }
}
