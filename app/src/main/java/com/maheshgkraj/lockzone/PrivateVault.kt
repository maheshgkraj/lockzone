package com.maheshgkraj.lockzone

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.File
import java.nio.ByteBuffer
import java.security.KeyStore
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class VaultFileItem(
    val file: File,
    val displayName: String,
    val isImage: Boolean,
    val dateLabel: String
)

data class VaultNoteItem(
    val file: File,
    val title: String,
    val body: String,
    val dateLabel: String
)

object PrivateVault {

    private const val KEY_ALIAS = "lockzone_aes_vault_key"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private fun encryptBytes(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain)
        return ByteBuffer.allocate(4 + iv.size + encrypted.size)
            .putInt(iv.size)
            .put(iv)
            .put(encrypted)
            .array()
    }

    private fun decryptBytes(blob: ByteArray): ByteArray {
        val buffer = ByteBuffer.wrap(blob)
        val ivLen = buffer.int
        val iv = ByteArray(ivLen)
        buffer.get(iv)
        val cipherText = ByteArray(buffer.remaining())
        buffer.get(cipherText)

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(cipherText)
    }

    private fun getMediaDir(context: Context): File =
        File(context.filesDir, "vault_media").apply { if (!exists()) mkdirs() }

    private fun getNotesDir(context: Context): File =
        File(context.filesDir, "vault_notes").apply { if (!exists()) mkdirs() }

    fun importDocument(context: Context, uri: Uri): Boolean {
        return try {
            val rawName = resolveDisplayName(context, uri)
            val mime = context.contentResolver.getType(uri) ?: ""
            val tag = if (mime.startsWith("image/") || rawName.lowercase().endsWith(".jpg") ||
                rawName.lowercase().endsWith(".jpeg") || rawName.lowercase().endsWith(".png")
            ) "IMG" else "DOC"

            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return false
            val encrypted = encryptBytes(bytes)
            val safeName = rawName.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(36).ifBlank { "Item" }
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
            val outFile = File(getMediaDir(context), "${stamp}__${tag}__${safeName}.enc")
            outFile.writeBytes(encrypted)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun listMedia(context: Context): List<VaultFileItem> {
        val fmt = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
        return getMediaDir(context)
            .listFiles { f -> f.extension.equals("enc", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?.map { file ->
                val parts = file.nameWithoutExtension.split("__", limit = 3)
                val isImg = parts.getOrNull(1) == "IMG"
                val name = parts.getOrNull(2)?.replace('_', ' ') ?: "Encrypted File"
                VaultFileItem(
                    file = file,
                    displayName = name,
                    isImage = isImg,
                    dateLabel = fmt.format(Date(file.lastModified()))
                )
            } ?: emptyList()
    }

    fun readDecryptedBytes(item: VaultFileItem): ByteArray? {
        return try {
            decryptBytes(item.file.readBytes())
        } catch (_: Exception) {
            null
        }
    }

    fun saveEncryptedNote(context: Context, title: String, body: String): Boolean {
        val cleanTitle = title.trim().ifBlank { "Untitled Note" }
        val cleanBody = body.trim()
        if (cleanBody.isEmpty()) return false
        return try {
            val payload = "$cleanTitle\n---\n$cleanBody".toByteArray(Charsets.UTF_8)
            val encrypted = encryptBytes(payload)
            val stamp = System.currentTimeMillis()
            val outFile = File(getNotesDir(context), "note_${stamp}.enc")
            outFile.writeBytes(encrypted)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun listNotes(context: Context): List<VaultNoteItem> {
        val fmt = SimpleDateFormat("dd MMM yyyy, hh:mm a", Locale.getDefault())
        return getNotesDir(context)
            .listFiles { f -> f.extension.equals("enc", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            ?.mapNotNull { file ->
                try {
                    val text = String(decryptBytes(file.readBytes()), Charsets.UTF_8)
                    val split = text.split("\n---\n", limit = 2)
                    VaultNoteItem(
                        file = file,
                        title = split.getOrElse(0) { "Note" },
                        body = split.getOrElse(1) { "" },
                        dateLabel = fmt.format(Date(file.lastModified()))
                    )
                } catch (_: Exception) {
                    null
                }
            } ?: emptyList()
    }

    fun deleteFile(file: File) {
        if (file.exists()) file.delete()
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0 && cursor.moveToFirst()) {
                return cursor.getString(idx) ?: "Vault_Item"
            }
        }
        return uri.lastPathSegment ?: "Vault_Item"
    }
}