package com.example.serenitydroid.crypto

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.charset.StandardCharsets

class PqcCryptoV2Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun loadVectors(): JSONObject {
        val stream = requireNotNull(
            javaClass.classLoader?.getResourceAsStream("pqc_test_vectors.json")
        ) { "pqc_test_vectors.json not found in test resources" }
        val text = stream.bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        return JSONObject(text)
    }

    private fun parseIdentity(obj: JSONObject): Pair<PqcCrypto.IdentityPublicV2, PqcCrypto.IdentityPrivateV2> {
        val pubObj = obj.getJSONObject("public_b64u")
        val privObj = obj.getJSONObject("private_seeds_hex")
        val pub = PqcCrypto.IdentityPublicV2(
            kemX25519Pk = PqcCrypto.b64uDecode(pubObj.getString("kem_x25519_pk")),
            kemMlKem768Pk = PqcCrypto.b64uDecode(pubObj.getString("kem_mlkem768_pk")),
            sigEd25519Pk = PqcCrypto.b64uDecode(pubObj.getString("sig_ed25519_pk")),
            sigMlDsa65Pk = PqcCrypto.b64uDecode(pubObj.getString("sig_mldsa65_pk"))
        )
        val priv = PqcCrypto.IdentityPrivateV2(
            kemX25519Sk = PqcCrypto.fromHex(privObj.getString("kem_x25519_sk")),
            kemMlKem768Seed = PqcCrypto.fromHex(privObj.getString("kem_mlkem768_seed")),
            sigEd25519Sk = PqcCrypto.fromHex(privObj.getString("sig_ed25519_sk")),
            sigMlDsa65Seed = PqcCrypto.fromHex(privObj.getString("sig_mldsa65_seed"))
        )
        return pub to priv
    }

    @Test
    fun testGroup1_identityV2() {
        val vectors = loadVectors()
        val ids = vectors.getJSONObject("identity_v2")
        for (name in listOf("alice", "bob")) {
            val entry = ids.getJSONObject(name)
            val (pub, priv) = parseIdentity(entry)
            assertEquals(PqcCrypto.IDENTITY_PUBLIC_V2_BYTES, pub.toBytes().size)
            assertEquals(PqcCrypto.IDENTITY_PRIVATE_V2_BYTES, priv.toBytes().size)
            assertEquals(entry.getString("fp_v2"), pub.fpV2())
            assertEquals(entry.getString("pk_bind_hex"), PqcCrypto.toHex(pub.pkBind()))

            val derivedPub = priv.derivePublic()
            assertArrayEquals(pub.toBytes(), derivedPub.toBytes())
            assertArrayEquals(pub.toBytes(), PqcCrypto.IdentityPublicV2.fromBytes(pub.toBytes()).toBytes())
            assertArrayEquals(priv.toBytes(), PqcCrypto.IdentityPrivateV2.fromBytes(priv.toBytes()).toBytes())
        }
    }

    @Test
    fun testGroup2_argon2idV2AndFloor() {
        val vectors = loadVectors()
        val a2 = vectors.getJSONObject("argon2id_v2")
        val password = a2.getString("password_utf8").toByteArray(StandardCharsets.UTF_8)
        for (profile in listOf("desktop", "mobile")) {
            val p = a2.getJSONObject(profile)
            val salt = PqcCrypto.b64uDecode(p.getString("salt_b64u"))
            val derived = PqcCrypto.deriveArgon2idKey(
                passwordUtf8 = password,
                salt = salt,
                mKib = p.getInt("m_kib"),
                t = p.getInt("t"),
                p = p.getInt("p"),
                outLen = p.getInt("len")
            )
            assertEquals(p.getString("derived_key_hex"), PqcCrypto.toHex(derived))
            val expectedVerifier = p.getString("vault_verifier_v2")
            assertEquals(expectedVerifier, PqcCrypto.computeVaultVerifierV2(derived))
            assertTrue(PqcCrypto.verifyVaultVerifierV2(derived, expectedVerifier))
        }

        // Floor enforcement
        val validSalt = ByteArray(16) { 1 }
        assertThrows(IllegalArgumentException::class.java) {
            PqcCrypto.deriveArgon2idKey(password, validSalt, mKib = 19455, t = 2, p = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PqcCrypto.deriveArgon2idKey(password, validSalt, mKib = 19456, t = 1, p = 1)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PqcCrypto.deriveArgon2idKey(password, ByteArray(15), mKib = 19456, t = 2, p = 1)
        }
    }

    @Test
    fun testGroup3_hybridKemV2() {
        val vectors = loadVectors()
        val ids = vectors.getJSONObject("identity_v2")
        val kem = vectors.getJSONObject("hybrid_kem_v2")
        val (bobPub, bobPriv) = parseIdentity(ids.getJSONObject(kem.getString("recipient")))
        val vecArr = kem.getJSONArray("vectors")
        for (i in 0 until vecArr.length()) {
            val v = vecArr.getJSONObject(i)
            val kemCt = PqcCrypto.b64uDecode(v.getString("kem_ct_b64u"))
            val salt = PqcCrypto.b64uDecode(v.getString("salt_b64u"))
            val domainLabel = v.getString("domain_label").toByteArray(StandardCharsets.US_ASCII)
            val decap = PqcCrypto.hybridKemDecapsulate(bobPriv, bobPub, kemCt, salt, domainLabel)
            assertEquals(v.getString("ss_x25519_hex"), PqcCrypto.toHex(decap.ssX25519))
            assertEquals(v.getString("ss_mlkem_hex"), PqcCrypto.toHex(decap.ssMlKem))
            assertEquals(v.getString("transcript_hash_hex"), PqcCrypto.toHex(decap.transcriptHash))
            assertEquals(v.getString("aead_key_hex"), PqcCrypto.toHex(decap.aeadKey))
        }

        // Reject all-zero X25519 public key (produces all-zero shared secret)
        val zeroCt = ByteArray(PqcCrypto.HYBRID_KEM_CT_BYTES)
        assertThrows(SecurityException::class.java) {
            PqcCrypto.hybridKemDecapsulate(bobPriv, bobPub, zeroCt, ByteArray(16))
        }
    }

    @Test
    fun testGroup4_hybridSigV2And4NegativeCases() {
        val vectors = loadVectors()
        val ids = vectors.getJSONObject("identity_v2")
        val sigSection = vectors.getJSONObject("hybrid_sig_v2")
        val (alicePub, alicePriv) = parseIdentity(ids.getJSONObject(sigSection.getString("signer")))

        val matrix = sigSection.getJSONArray("matrix")
        for (i in 0 until matrix.length()) {
            val entry = matrix.getJSONObject(i)
            val ctx = entry.getString("ctx")
            val payload = PqcCrypto.b64uDecode(entry.getString("payload_b64u"))
            val sig = PqcCrypto.b64uDecode(entry.getString("sig_v2_b64u"))
            assertTrue(
                "Matrix verify failed for ${entry.getString("producer")} / $ctx",
                PqcCrypto.hybridVerify(alicePub, ctx, payload, sig)
            )
        }

        // Fresh sign/verify round-trip
        val msg = "fresh-pqc-v2-message".toByteArray(StandardCharsets.UTF_8)
        val freshSig = PqcCrypto.hybridSign(alicePriv, alicePub, PqcCrypto.CTX_SIG_AUTH, msg)
        assertTrue(PqcCrypto.hybridVerify(alicePub, PqcCrypto.CTX_SIG_AUTH, msg, freshSig))

        // 4 Negative tamper cases
        val negCases = sigSection.getJSONArray("negative_cases")
        assertEquals(4, negCases.length())
        for (i in 0 until negCases.length()) {
            val nc = negCases.getJSONObject(i)
            val ctx = nc.getString("ctx")
            val payload = PqcCrypto.b64uDecode(nc.getString("payload_b64u"))
            val sig = PqcCrypto.b64uDecode(nc.getString("sig_v2_b64u"))
            assertFalse(
                "Negative case ${nc.getString("name")} must fail verification",
                PqcCrypto.hybridVerify(alicePub, ctx, payload, sig)
            )
        }
    }

    @Test
    fun testGroup5_envelopesV2() {
        val vectors = loadVectors()
        val ids = vectors.getJSONObject("identity_v2")
        val (alicePub, alicePriv) = parseIdentity(ids.getJSONObject("alice"))
        val (bobPub, bobPriv) = parseIdentity(ids.getJSONObject("bob"))
        val envs = vectors.getJSONObject("envelopes_v2")

        // 5a. SERENITY_ENCZ_V2
        val enczArr = envs.getJSONArray("serenity_encz_v2")
        for (i in 0 until enczArr.length()) {
            val e = enczArr.getJSONObject(i)
            val key = PqcCrypto.fromHex(e.getString("key_hex"))
            val ctx = e.getString("context_id")
            val ptExpected = PqcCrypto.b64uDecode(e.getString("plaintext_b64u"))
            val blob = PqcCrypto.b64uDecode(e.getString("blob_b64u"))
            val decrypted = PqcCrypto.enczV2Decrypt(key, blob, ctx)
            assertArrayEquals(ptExpected, decrypted)
            val reEnc = PqcCrypto.enczV2Encrypt(key, ptExpected, ctx, compress = (e.getInt("flags") == 1))
            assertArrayEquals(ptExpected, PqcCrypto.enczV2Decrypt(key, reEnc, ctx))
        }

        // 5b. SERENITY_SMP_V2 (0x11 and 0x12)
        val smp = envs.getJSONObject("serenity_smp_v2")
        val innerExpected = smp.getJSONObject("inner_envelope")
        val m11 = smp.getJSONObject("mode_0x11_argon2id")
        val m11Inner = JSONObject(
            String(
                PqcCrypto.smpV2Decrypt(
                    m11.getString("blob_b64u"),
                    passwordUtf8 = m11.getString("password_utf8").toByteArray(StandardCharsets.UTF_8)
                ),
                StandardCharsets.UTF_8
            )
        )
        assertEquals(innerExpected.getString("body"), m11Inner.getString("body"))
        assertEquals(innerExpected.getString("sender_fp_v2"), m11Inner.getString("sender_fp_v2"))

        val m12 = smp.getJSONObject("mode_0x12_hybrid_kem")
        val m12Inner = JSONObject(
            String(
                PqcCrypto.smpV2Decrypt(
                    m12.getString("blob_b64u"),
                    recipientSk = bobPriv,
                    recipientPk = bobPub
                ),
                StandardCharsets.UTF_8
            )
        )
        assertEquals(innerExpected.getString("body"), m12Inner.getString("body"))
        val sigBytes = PqcCrypto.b64uDecode(m12Inner.getString("sig_v2"))
        val unsignedInner = JSONObject(m12Inner.toString()).apply { remove("sig_v2") }
        assertTrue(
            PqcCrypto.hybridVerify(
                alicePub,
                PqcCrypto.CTX_SIG_ENVELOPE,
                PqcCrypto.canonicalJsonBytes(unsignedInner),
                sigBytes
            )
        )

        // 5c. SERENITY_JSON_V2
        val jsonV2 = envs.getJSONObject("serenity_json_v2")
        val jsonPtExpected = PqcCrypto.b64uDecode(jsonV2.getString("plaintext_b64u"))
        val opened = PqcCrypto.jsonV2Open(
            jsonV2.getJSONObject("envelope").toString(),
            bobPriv,
            bobPub,
            alicePub
        )
        assertArrayEquals(jsonPtExpected, opened)
        val sealedJson = PqcCrypto.jsonV2Seal(bobPub, alicePriv, alicePub, jsonPtExpected)
        assertArrayEquals(jsonPtExpected, PqcCrypto.jsonV2Open(sealedJson, bobPriv, bobPub, alicePub))

        // 5d. pqc_v2: Secret String
        val sec = envs.getJSONObject("pqc_v2_secret")
        val masterKey = PqcCrypto.fromHex(sec.getString("master_key_hex"))
        val fieldCtx = sec.getString("field_ctx")
        val secPtExpected = PqcCrypto.b64uDecode(sec.getString("plaintext_b64u"))
        val secDecrypted = PqcCrypto.secretV2Decrypt(sec.getString("sealed"), fieldCtx, masterKey)
        assertArrayEquals(secPtExpected, secDecrypted)
        val reSealed = PqcCrypto.secretV2Encrypt(masterKey, fieldCtx, secPtExpected, 0x02)
        assertTrue(reSealed.startsWith("pqc_v2:"))
        assertArrayEquals(secPtExpected, PqcCrypto.secretV2Decrypt(reSealed, fieldCtx, masterKey))
        assertThrows(IllegalArgumentException::class.java) {
            PqcCrypto.secretV2Decrypt("pqc_v1:AAAA", fieldCtx, masterKey)
        }

        // 5e. Bridge Handshake v2
        val bh = envs.getJSONObject("bridge_handshake_v2")
        val clientHello = bh.getJSONObject("client_hello")
        val serverHello = bh.getJSONObject("server_hello")
        val serverNonce = PqcCrypto.b64uDecode(serverHello.getString("server_nonce"))
        val kemCtToClient = PqcCrypto.b64uDecode(serverHello.getString("kem_ct_to_client"))
        val sid = serverHello.getString("session_id")
        val th = PqcCrypto.bridgeTranscriptHash(
            PqcCrypto.canonicalJsonBytes(clientHello),
            serverNonce,
            kemCtToClient,
            sid
        )
        assertEquals(bh.getString("transcript_hash_hex"), PqcCrypto.toHex(th))
        assertTrue(
            PqcCrypto.hybridVerify(
                bobPub,
                PqcCrypto.CTX_SIG_HANDSHAKE,
                th,
                PqcCrypto.b64uDecode(serverHello.getString("server_sig"))
            )
        )

        val decapStatic = PqcCrypto.hybridKemDecapsulate(
            bobPriv,
            bobPub,
            PqcCrypto.b64uDecode(clientHello.getString("kem_ct_to_master")),
            ByteArray(16)
        )
        val clientEphPriv = PqcCrypto.IdentityPrivateV2(
            kemX25519Sk = PqcCrypto.fromHex(bh.getString("client_eph_x25519_sk_hex")),
            kemMlKem768Seed = PqcCrypto.fromHex(bh.getString("client_eph_mlkem768_seed_hex")),
            sigEd25519Sk = alicePriv.sigEd25519Sk,
            sigMlDsa65Seed = alicePriv.sigMlDsa65Seed
        )
        val clientEphPub = PqcCrypto.IdentityPublicV2(
            kemX25519Pk = PqcCrypto.b64uDecode(clientHello.getString("client_eph_x25519_pk")),
            kemMlKem768Pk = PqcCrypto.b64uDecode(clientHello.getString("client_eph_mlkem768_pk")),
            sigEd25519Pk = alicePub.sigEd25519Pk,
            sigMlDsa65Pk = alicePub.sigMlDsa65Pk
        )
        val decapEph = PqcCrypto.hybridKemDecapsulate(
            clientEphPriv,
            clientEphPub,
            kemCtToClient,
            ByteArray(16)
        )
        val sessionKeys = PqcCrypto.bridgeDeriveSessionKeys(
            ssEphMlKem = decapEph.ssMlKem,
            ssEphX25519 = decapEph.ssX25519,
            ssStaticMlKem = decapStatic.ssMlKem,
            ssStaticX25519 = decapStatic.ssX25519,
            clientNonce = PqcCrypto.b64uDecode(clientHello.getString("client_nonce")),
            serverNonce = serverNonce,
            transcriptHash = th
        )
        assertEquals(bh.getString("c2s_key_hex"), PqcCrypto.toHex(sessionKeys.c2sKey))
        assertEquals(bh.getString("s2c_key_hex"), PqcCrypto.toHex(sessionKeys.s2cKey))
        assertEquals(bh.getString("c2s_iv_prefix_hex"), PqcCrypto.toHex(sessionKeys.c2sIvPrefix))
        assertEquals(bh.getString("s2c_iv_prefix_hex"), PqcCrypto.toHex(sessionKeys.s2cIvPrefix))
        assertEquals(bh.getString("auth_key_hex"), PqcCrypto.toHex(sessionKeys.authKey))

        val c2sPt = PqcCrypto.bridgeDecryptFrame(
            sessionKeys.c2sKey,
            sessionKeys.c2sIvPrefix,
            "C2S",
            sid,
            bh.getJSONObject("c2s_frame")
        )
        assertArrayEquals(PqcCrypto.b64uDecode(bh.getString("c2s_plaintext_b64u")), c2sPt)

        val s2cPt = PqcCrypto.bridgeDecryptFrame(
            sessionKeys.s2cKey,
            sessionKeys.s2cIvPrefix,
            "S2C",
            sid,
            bh.getJSONObject("s2c_frame")
        )
        assertArrayEquals(PqcCrypto.b64uDecode(bh.getString("s2c_plaintext_b64u")), s2cPt)
    }

    @Test
    fun testBridgeClientHandshakeAndReplayRejection() {
        val clientVault = AndroidKeystoreVault.forTesting(tempFolder.newFolder("client_vault"))
        val (masterPub, masterPriv) = PqcCrypto.IdentityPrivateV2.generate()
        val bridge = BrainukePqcBridgeClient(clientVault)
        bridge.storePinnedMaster(masterPub, pairingOtp = "otp-123456")

        var serverKeys: PqcCrypto.BridgeSessionKeys? = null
        val sid = "sess-test-001"
        val session = bridge.performHandshake("https://127.0.0.1:8443") { _, req ->
            assertEquals("otp-123456", req.getString("pairing_otp"))
            val (clientPub, _) = clientVault.getOrCreateIdentity()
            val unsignedClient = JSONObject(req.toString()).apply {
                remove("client_sig")
                remove("pairing_otp")
            }
            assertTrue(
                PqcCrypto.hybridVerify(
                    clientPub,
                    PqcCrypto.CTX_SIG_HANDSHAKE,
                    PqcCrypto.canonicalJsonBytes(unsignedClient),
                    PqcCrypto.b64uDecode(req.getString("client_sig"))
                )
            )

            val staticDecap = PqcCrypto.hybridKemDecapsulate(
                masterPriv,
                masterPub,
                PqcCrypto.b64uDecode(req.getString("kem_ct_to_master")),
                ByteArray(16)
            )
            val clientEphPk = PqcCrypto.IdentityPublicV2(
                kemX25519Pk = PqcCrypto.b64uDecode(req.getString("client_eph_x25519_pk")),
                kemMlKem768Pk = PqcCrypto.b64uDecode(req.getString("client_eph_mlkem768_pk")),
                sigEd25519Pk = clientPub.sigEd25519Pk,
                sigMlDsa65Pk = clientPub.sigMlDsa65Pk
            )
            val ephEncap = PqcCrypto.hybridKemEncapsulate(clientEphPk)
            val serverNonce = PqcCrypto.randomBytes(32)
            val clientHelloOnly = JSONObject(req.toString()).apply { remove("pairing_otp") }
            val th = PqcCrypto.bridgeTranscriptHash(
                PqcCrypto.canonicalJsonBytes(clientHelloOnly),
                serverNonce,
                ephEncap.kemCt,
                sid
            )
            serverKeys = PqcCrypto.bridgeDeriveSessionKeys(
                ssEphMlKem = ephEncap.ssMlKem,
                ssEphX25519 = ephEncap.ssX25519,
                ssStaticMlKem = staticDecap.ssMlKem,
                ssStaticX25519 = staticDecap.ssX25519,
                clientNonce = PqcCrypto.b64uDecode(req.getString("client_nonce")),
                serverNonce = serverNonce,
                transcriptHash = th
            )
            val serverSig = PqcCrypto.hybridSign(masterPriv, masterPub, PqcCrypto.CTX_SIG_HANDSHAKE, th)
            JSONObject().apply {
                put("v", 2)
                put("session_id", sid)
                put("server_nonce", PqcCrypto.b64uEncode(serverNonce))
                put("kem_ct_to_client", PqcCrypto.b64uEncode(ephEncap.kemCt))
                put("server_sig", PqcCrypto.b64uEncode(serverSig))
            }
        }

        val sk = requireNotNull(serverKeys)
        val upFrame = session.encryptUplink("hello-master".toByteArray(StandardCharsets.UTF_8))
        val upPt = PqcCrypto.bridgeDecryptFrame(sk.c2sKey, sk.c2sIvPrefix, "C2S", sid, upFrame)
        assertEquals("hello-master", String(upPt, StandardCharsets.UTF_8))

        val downFrame1 = PqcCrypto.bridgeEncryptFrame(
            sk.s2cKey, sk.s2cIvPrefix, "S2C", sid, 1L, "ack-1".toByteArray(StandardCharsets.UTF_8)
        )
        assertEquals("ack-1", String(session.decryptDownlink(downFrame1), StandardCharsets.UTF_8))

        // Replay of seq=1 MUST be rejected
        assertThrows(SecurityException::class.java) {
            session.decryptDownlink(downFrame1)
        }
        // Rekey after 3600s MUST be enforced
        assertTrue(session.needsRekey(session.createdAtSec + 3600L))
    }

    @Test
    fun testMailCourierRoundTripAndV1Rejection() {
        val aliceVault = AndroidKeystoreVault.forTesting(tempFolder.newFolder("alice_vault"))
        val bobVault = AndroidKeystoreVault.forTesting(tempFolder.newFolder("bob_vault"))
        val aliceCourier = PqcMailCourier(aliceVault)
        val bobCourier = PqcMailCourier(bobVault)

        val aliceInviteUri = aliceCourier.generateInviteUri("Alice")
        val bobInviteUri = bobCourier.generateInviteUri("Bob")

        val parsedBob = aliceCourier.parseAndVerifyInviteUri(bobInviteUri)
        val parsedAlice = bobCourier.parseAndVerifyInviteUri(aliceInviteUri)
        aliceCourier.cachePeer(parsedBob)
        bobCourier.cachePeer(parsedAlice)
        assertNotNull(aliceCourier.getCachedPeer(parsedBob.fpV2))

        // v1 HMAC invite MUST be rejected
        assertThrows(SecurityException::class.java) {
            aliceCourier.parseAndVerifyInviteUri("serenity-peer://legacy-v1-hmac-invite")
        }

        val kemBlob = aliceCourier.sealP2PMessage(parsedBob.fpV2, "Hello Bob PQC!")
        val openedKem = bobCourier.openP2PMessage(kemBlob)
        assertEquals("Hello Bob PQC!", openedKem.body)
        assertTrue(openedKem.signatureVerified)

        val passBlob = aliceCourier.sealPassphraseMessage("shared-secret-2026!", parsedBob.fpV2, "Passphrase PQC")
        val openedPass = bobCourier.openP2PMessage(passBlob, passphrase = "shared-secret-2026!")
        assertEquals("Passphrase PQC", openedPass.body)
        assertTrue(openedPass.signatureVerified)
    }

    @Test
    fun testLegacyPlaintextSessionTransparentReadAndUpgrade() {
        val vault = AndroidKeystoreVault.forTesting(tempFolder.newFolder("session_vault"))
        val sessionDir = tempFolder.newFolder("sessions")
        val sessionFile = File(sessionDir, "session_1.json")
        val legacyJson = """{"id":"session_1","title":"Hi","timestamp":1700000000,"messages":[{"id":1,"sender":"USER","text":"Hi"}]}"""
        sessionFile.writeText(legacyJson, StandardCharsets.UTF_8)

        assertFalse(PqcCrypto.isEnczV2(sessionFile.readBytes()))
        val readBack = vault.readSessionText(sessionFile, "session_1", upgradeLegacyInPlace = true)
        assertEquals(legacyJson, readBack)
        assertTrue(PqcCrypto.isEnczV2(sessionFile.readBytes()))

        val readEncrypted = vault.readSessionText(sessionFile, "session_1", upgradeLegacyInPlace = false)
        assertEquals(legacyJson, readEncrypted)
    }

    private fun <T : Throwable> assertThrows(clazz: Class<T>, block: () -> Unit) {
        try {
            block()
            fail("Expected ${clazz.simpleName} to be thrown")
        } catch (t: Throwable) {
            if (!clazz.isInstance(t)) {
                throw AssertionError("Expected ${clazz.simpleName}, got ${t::class.java.simpleName}: ${t.message}", t)
            }
        }
    }
}
