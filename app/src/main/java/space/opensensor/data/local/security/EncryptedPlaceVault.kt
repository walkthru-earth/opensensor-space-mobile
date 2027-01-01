package space.opensensor.data.local.security

import android.util.AtomicFile
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.sha256Hex
import space.opensensor.device.PlaceVault
import java.io.File

/**
 * The receipts of hosted places, one encrypted file for each sensor in [folder]. That folder is under
 * `Context.noBackupFilesDir`, which Android leaves out of each backup and transfer, and the key of [encrypt] never leaves
 * the phone. The name of a file is a hash, so the folder does not say for which sensor somebody asked for a place.
 */
class EncryptedPlaceVault(
    private val folder: File,
    private val io: CoroutineDispatcher,
    private val encrypt: (String) -> String,
    private val decrypt: (String) -> String,
) : PlaceVault {
    private fun file(thing: String) = File(folder, ParquetVerify.sha256Hex("place.$thing".encodeToByteArray()))

    /** A text that can never be read again counts as none. Any other failure of the Keystore can pass, so it is thrown. */
    override suspend fun read(thing: String): String? = withContext(io) {
        val file = file(thing)
        if (!file.exists()) return@withContext null
        val stored = AtomicFile(file).readFully().decodeToString()
        try {
            decrypt(stored)
        } catch (e: Exception) {
            if (KeystoreText.isDead(e)) null else throw e
        }
    }

    override suspend fun write(thing: String, text: String) = withContext(io) {
        val stored = encrypt(text).encodeToByteArray()
        check(folder.isDirectory || folder.mkdirs()) { "no folder" }
        val file = AtomicFile(file(thing))
        val out = file.startWrite()
        try {
            out.write(stored)
            file.finishWrite(out)
        } catch (e: Exception) {
            file.failWrite(out)
            throw e
        }
    }

    override suspend fun remove(thing: String) = withContext(io) { AtomicFile(file(thing)).delete() }

    companion object {
        const val FOLDER = "places"
        const val KEY_ALIAS = "opensensor_place_receipt_v1"
    }
}
