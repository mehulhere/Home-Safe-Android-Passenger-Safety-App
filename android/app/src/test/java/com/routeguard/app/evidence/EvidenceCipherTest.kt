package com.routeguard.app.evidence

import com.google.common.truth.Truth.assertThat
import org.junit.Assert.assertThrows
import org.junit.Test
import java.nio.file.Files
import javax.crypto.AEADBadTagException
import javax.crypto.spec.SecretKeySpec

class EvidenceCipherTest {
    private val key = SecretKeySpec(ByteArray(32) { it.toByte() }, "AES")

    @Test
    fun encryptedEvidenceRoundTripsAndUsesAUniqueNonce() {
        val plain = "person-positive incident photo".encodeToByteArray()

        val first = EvidenceCipher.encryptBytes(plain, key)
        val second = EvidenceCipher.encryptBytes(plain, key)

        assertThat(first.contentEquals(second)).isFalse()
        assertThat(EvidenceCipher.decryptBytes(first, key)).isEqualTo(plain)
        assertThat(EvidenceCipher.decryptBytes(second, key)).isEqualTo(plain)
    }

    @Test
    fun tamperedCiphertextIsRejected() {
        val encrypted = EvidenceCipher.encryptBytes("evidence".encodeToByteArray(), key)
        encrypted[encrypted.lastIndex] = (encrypted.last().toInt() xor 1).toByte()

        assertThrows(AEADBadTagException::class.java) {
            EvidenceCipher.decryptBytes(encrypted, key)
        }
    }

    @Test
    fun malformedOrTruncatedPayloadIsRejectedBeforeDecryption() {
        assertThrows(IllegalArgumentException::class.java) {
            EvidenceCipher.decryptBytes(byteArrayOf(), key)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EvidenceCipher.decryptBytes(byteArrayOf(2, 1, 2), key)
        }
        assertThrows(IllegalArgumentException::class.java) {
            EvidenceCipher.decryptBytes(byteArrayOf(12, 1, 2), key)
        }
    }

    @Test
    fun fileApiCreatesParentDirectoriesAndDecryptsWithInjectedKey() {
        val directory = Files.createTempDirectory("routeguard-cipher").toFile()
        val destination = directory.resolve("nested/evidence.rge")
        val cipher = EvidenceCipher { key }

        cipher.encrypt("photo".encodeToByteArray(), destination)

        assertThat(destination.exists()).isTrue()
        assertThat(cipher.decrypt(destination)).isEqualTo("photo".encodeToByteArray())
        directory.deleteRecursively()
    }

    @Test
    fun productionCipherCanBeConstructedWithoutAccessingTheKeyUntilNeeded() {
        assertThat(EvidenceCipher()).isNotNull()
    }
}
