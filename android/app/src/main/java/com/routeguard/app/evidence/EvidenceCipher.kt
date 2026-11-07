package com.routeguard.app.evidence

import java.io.File
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class EvidenceCipher internal constructor(
    private val keyProvider: () -> SecretKey = AndroidEvidenceKeyStore::getOrCreate,
) {
    fun encrypt(plainBytes: ByteArray, destination: File) {
        destination.parentFile?.mkdirs()
        destination.writeBytes(encryptBytes(plainBytes, keyProvider()))
    }

    fun decrypt(source: File): ByteArray = decryptBytes(source.readBytes(), keyProvider())

    companion object {
        private const val Transformation = "AES/GCM/NoPadding"

        internal fun encryptBytes(plainBytes: ByteArray, key: SecretKey): ByteArray {
            val cipher = Cipher.getInstance(Transformation)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val encrypted = cipher.doFinal(plainBytes)
            return ByteBuffer.allocate(1 + cipher.iv.size + encrypted.size)
                .put(cipher.iv.size.toByte())
                .put(cipher.iv)
                .put(encrypted)
                .array()
        }

        internal fun decryptBytes(payload: ByteArray, key: SecretKey): ByteArray {
            require(payload.isNotEmpty()) { "Invalid evidence payload" }
            val buffer = ByteBuffer.wrap(payload)
            val ivLength = buffer.get().toInt() and 0xff
            require(ivLength in 12..16) { "Invalid evidence IV" }
            require(buffer.remaining() >= ivLength + 16) { "Invalid evidence payload" }
            val iv = ByteArray(ivLength).also(buffer::get)
            val encrypted = ByteArray(buffer.remaining()).also(buffer::get)
            val cipher = Cipher.getInstance(Transformation)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, iv))
            return cipher.doFinal(encrypted)
        }
    }
}
