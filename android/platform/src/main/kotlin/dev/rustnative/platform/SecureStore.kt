package dev.rustnative.platform

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.GeneralSecurityException
import java.security.KeyStore
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Accessed only from the shared serial platform worker. */
internal class SecureStore(context: Context) {
    private val directory = context.noBackupFilesDir.toPath().resolve("native-credentials-v1")

    fun put(name: String, value: ByteArray): Outcome {
        Files.createDirectories(directory)
        val file = path(name)
        val previous = readRecord(file)
        val key = loadKey()
        if (previous != null) {
            if (key == null) return Outcome.Failed(Failure.Unavailable)
            decrypt(name, previous, key).fill(0)
        } else if (recordCount() >= MAX_ENTRIES) {
            return Outcome.Failed(Failure.Busy)
        }
        val encryptionKey =
            key
                ?: run {
                    if (recordCount() != 0L) return Outcome.Failed(Failure.Unavailable)
                    generateKey()
                }

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey)
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        check(iv.size == IV_BYTES)
        val ciphertext = cipher.doFinal(value)

        val temporary = directory.resolve(".pending")
        try {
            FileOutputStream(temporary.toFile()).use { output ->
                output.write(FORMAT)
                output.write(iv)
                output.write(ciphertext)
                output.fd.sync()
            }
            Files.move(
                temporary,
                file,
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (failure: IOException) {
            try {
                Files.deleteIfExists(temporary)
            } catch (cleanup: IOException) {
                failure.addSuppressed(cleanup)
            }
            throw failure
        }
        return Outcome.Done
    }

    fun get(name: String): Outcome {
        val record = readRecord(path(name)) ?: return Outcome.Failed(Failure.Missing)
        val key = loadKey() ?: return Outcome.Failed(Failure.Unavailable)
        return Outcome.Bytes(decrypt(name, record, key))
    }

    fun delete(name: String): Outcome =
        if (Files.deleteIfExists(path(name))) Outcome.Done else Outcome.Failed(Failure.Missing)

    private fun path(name: String): Path {
        val hash = MessageDigest.getInstance("SHA-256").digest(name.toByteArray(Charsets.UTF_8))
        val filename = buildString {
            for (byte in hash) {
                append(HEX[byte.toInt().ushr(4) and 15])
                append(HEX[byte.toInt() and 15])
            }
            append(EXTENSION)
        }
        return directory.resolve(filename)
    }

    private fun readRecord(file: Path): ByteArray? {
        val input =
            try {
                Files.newInputStream(file)
            } catch (_: NoSuchFileException) {
                return null
            }
        return input.use { stream ->
            val buffer = ByteArray(MAX_RECORD_BYTES)
            var size = 0
            while (size < buffer.size) {
                val count = stream.read(buffer, size, buffer.size - size)
                if (count < 0) break
                size += count
            }
            if (size < HEADER_BYTES + TAG_BYTES || stream.read() != -1) {
                throw IOException("Invalid credential record length")
            }
            buffer.copyOf(size)
        }
    }

    private fun recordCount(): Long =
        Files.list(directory).use { paths ->
            paths.filter { it.fileName.toString().endsWith(EXTENSION) }.limit(MAX_ENTRIES).count()
        }

    private fun loadKey(): SecretKey? {
        val store = KeyStore.getInstance(PROVIDER).apply { load(null) }
        val key = store.getKey(ALIAS, null) ?: return null
        return key as? SecretKey ?: throw GeneralSecurityException("Invalid credential key")
    }

    private fun generateKey(): SecretKey {
        val spec =
            KeyGenParameterSpec.Builder(
                    ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
                )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, PROVIDER).run {
            init(spec)
            generateKey()
        }
    }

    private fun decrypt(name: String, record: ByteArray, key: SecretKey): ByteArray {
        if (record[0].toInt() != FORMAT) throw IOException("Invalid credential record format")
        val cipher = Cipher.getInstance(TRANSFORMATION)
        val parameters = GCMParameterSpec(TAG_BYTES * Byte.SIZE_BITS, record, 1, IV_BYTES)
        cipher.init(Cipher.DECRYPT_MODE, key, parameters)
        cipher.updateAAD(name.toByteArray(Charsets.UTF_8))
        return cipher.doFinal(record, HEADER_BYTES, record.size - HEADER_BYTES)
    }

    private companion object {
        const val PROVIDER = "AndroidKeyStore"
        const val ALIAS = "dev.rustnative.platform.credentials.v1"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val FORMAT = 1
        const val IV_BYTES = 12
        const val TAG_BYTES = 16
        const val HEADER_BYTES = 1 + IV_BYTES
        const val MAX_RECORD_BYTES = HEADER_BYTES + MAX_SERVICE_PAYLOAD + TAG_BYTES
        const val MAX_ENTRIES = 128L
        const val EXTENSION = ".enc"
        const val HEX = "0123456789abcdef"
    }
}
