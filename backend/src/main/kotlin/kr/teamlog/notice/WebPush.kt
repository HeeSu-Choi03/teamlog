package kr.teamlog.notice

import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** 웹 푸시 본문 암호화(RFC 8291, aes128gcm)와 VAPID 서명(RFC 8292). 외부 라이브러리 없이 JDK 암호로 */
object WebPush {
    private val P256: ECParameterSpec = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
        .getParameterSpec(ECParameterSpec::class.java)
    private val rnd = SecureRandom()
    fun b64(b: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trim().trimEnd('='))

    private fun unsigned32(n: BigInteger) = n.toByteArray().let { if (it.size > 32) it.copyOfRange(it.size - 32, it.size) else ByteArray(32 - it.size) + it }
    fun raw(k: ECPublicKey): ByteArray = byteArrayOf(4) + unsigned32(k.w.affineX) + unsigned32(k.w.affineY)
    fun publicKey(raw: ByteArray): ECPublicKey {
        require(raw.size == 65 && raw[0] == 4.toByte()) { "공개 키 형식이 맞지 않아요" }
        val p = ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(p, P256)) as ECPublicKey
    }
    fun privateKey(d: ByteArray): ECPrivateKey = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, d), P256)) as ECPrivateKey
    fun newKeyPair(): Pair<ECPublicKey, ECPrivateKey> =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair().let { it.public as ECPublicKey to it.private as ECPrivateKey }

    fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    fun ecdh(priv: ECPrivateKey, pub: ECPublicKey): ByteArray = KeyAgreement.getInstance("ECDH").apply { init(priv); doPhase(pub, true) }.generateSecret()

    /** 받는 쪽(ua) 키와 인증 비밀로 key·nonce를 만든다. 보내는 쪽·받는 쪽이 같은 함수를 쓴다(테스트의 복호화도) */
    fun keys(shared: ByteArray, auth: ByteArray, uaPublic: ByteArray, asPublic: ByteArray, salt: ByteArray): Pair<ByteArray, ByteArray> {
        val ikm = hmac(hmac(auth, shared), "WebPush: info\u0000".toByteArray() + uaPublic + asPublic + 1.toByte())
        val prk = hmac(salt, ikm)
        val cek = hmac(prk, "Content-Encoding: aes128gcm\u0000".toByteArray() + 1.toByte()).copyOf(16)
        val nonce = hmac(prk, "Content-Encoding: nonce\u0000".toByteArray() + 1.toByte()).copyOf(12)
        return cek to nonce
    }

    /** 한 레코드짜리 aes128gcm 본문: salt(16) | rs(4) | idlen(1) | 보내는 쪽 공개 키(65) | 암호문 */
    fun encrypt(payload: ByteArray, uaPublicRaw: ByteArray, auth: ByteArray): ByteArray {
        require(payload.size <= 3800) { "푸시 내용이 너무 길어요" }
        val (asPub, asPriv) = newKeyPair()
        val asRaw = raw(asPub)
        val salt = ByteArray(16).also(rnd::nextBytes)
        val (cek, nonce) = keys(ecdh(asPriv, publicKey(uaPublicRaw)), auth, uaPublicRaw, asRaw, salt)
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce)) }
            .doFinal(payload + 2.toByte()) // 2 = 마지막 레코드 구분자
        return ByteBuffer.allocate(16 + 4 + 1 + 65 + c.size).put(salt).putInt(4096).put(65.toByte()).put(asRaw).put(c).array()
    }

    /** VAPID: Authorization 헤더 값. aud는 푸시 서버 주소의 origin */
    fun vapid(endpoint: String, publicRaw: ByteArray, priv: ECPrivateKey, subject: String, nowSec: Long = System.currentTimeMillis() / 1000): String {
        val u = java.net.URI(endpoint)
        val aud = "${u.scheme}://${u.host}" + if (u.port > 0) ":${u.port}" else ""
        val head = b64("""{"typ":"JWT","alg":"ES256"}""".toByteArray())
        val body = b64("""{"aud":"$aud","exp":${nowSec + 12 * 3600},"sub":"$subject"}""".toByteArray())
        val sig = Signature.getInstance("SHA256withECDSAinP1363Format").apply { initSign(priv); update("$head.$body".toByteArray()) }.sign()
        return "vapid t=$head.$body.${b64(sig)}, k=${b64(publicRaw)}"
    }
}
