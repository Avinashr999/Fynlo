package app.fynlo.data.remote

import app.fynlo.data.BackupIntegrity
import app.fynlo.data.FinanceRepository
import app.fynlo.data.model.BackupData
import app.fynlo.logic.EncryptedBackup
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.Blob
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.tasks.await
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

@Serializable
internal data class BackupManifest(val metadata: JsonObject, val hashes: Map<String, String>) {
    fun changed(previous: BackupManifest?) = hashes.filter { previous?.hashes?.get(it.key) != it.value }.keys

    fun restore(blocks: Map<String, String>, uid: String): String {
        require(hashes.keys == blocks.keys)
        val data = JsonObject(metadata + blocks.mapValues { (name, value) ->
            require(digest(value) == hashes[name])
            Json.parseToJsonElement(value).jsonArray
        })
        val backup = Json.decodeFromJsonElement<BackupData>(data)
        require(backup.userId == uid && backup.schemaVersion >= 2 &&
            BackupIntegrity.check(backup) == BackupIntegrity.Check.Ok)
        return data.toString()
    }

    companion object {
        fun split(json: String): Pair<BackupManifest, Map<String, String>> {
            val fields = Json.parseToJsonElement(json).jsonObject
            val blocks = fields.filterValues { it is JsonArray }.mapValues { it.value.toString() }
            return BackupManifest(JsonObject(fields - blocks.keys), blocks.mapValues { digest(it.value) }) to blocks
        }
    }
}

internal fun sealBlock(text: String, password: String): ByteArray {
    val bytes = ByteArrayOutputStream()
    GZIPOutputStream(bytes).use { it.write(text.toByteArray()) }
    return EncryptedBackup.encrypt(Base64.getEncoder().encodeToString(bytes.toByteArray()), password)
}

internal fun openBlock(bytes: ByteArray, password: String): String {
    val compressed = Base64.getDecoder().decode(EncryptedBackup.decrypt(bytes, password))
    return GZIPInputStream(compressed.inputStream()).bufferedReader().use { it.readText() }
}

// Explicit operation only. A transaction swaps the encrypted manifest and all changed
// collections together. No password, plaintext hash or financial row goes in metadata.
internal suspend fun FinanceRepository.cloudArchive(password: String, save: Boolean): String? {
    val manager = syncManager
    val uid = manager.userId
    fun validateSession() {
        check(uid.isNotBlank() && manager === syncManager && !manager.quotaPaused &&
            FirebaseAuth.getInstance().currentUser?.uid == uid)
    }
    validateSession()
    val db = FirebaseFirestore.getInstance()
    val folder = db.collection("users").document(uid).collection("backup_meta")
    val head = folder.document("vault_v1")
    fun block(key: String) = folder.document("vault_v1_" + digest(key))
    try {
        val snapshot = head.get(Source.SERVER).await()
        check(!snapshot.metadata.hasPendingWrites())
        val original = snapshot.getBlob("encrypted")
        check(!snapshot.exists() || original != null)
        val previous = original?.let {
            Json.decodeFromString<BackupManifest>(openBlock(it.toBytes(), password)).also { manifest ->
                require(manifest.metadata["userId"]?.jsonPrimitive?.content == uid)
            }
        }
        validateSession()
        if (!save) {
            requireNotNull(previous)
            val plain = previous.hashes.keys.associateWith { key ->
                validateSession()
                val row = block(key).get(Source.SERVER).await()
                check(!row.metadata.hasPendingWrites())
                openBlock(requireNotNull(row.getBlob("encrypted")).toBytes(), password)
            }
            validateSession()
            return previous.restore(plain, uid)
        }
        val (manifest, blocks) = BackupManifest.split(getAllDataAsJson(uid))
        manifest.restore(blocks, uid)
        val writes = manifest.changed(previous).associate { key ->
            block(key) to sealBlock(blocks.getValue(key), password)
        } + (head to sealBlock(Json.encodeToString(manifest), password))
        require(writes.values.all { it.size < 900_000 } && writes.values.sumOf { it.size.toLong() } < 7_000_000)
        val job = currentCoroutineContext()
        db.runTransaction { tx ->
            job.ensureActive()
            validateSession()
            check(tx.get(head).data == snapshot.data)
            for ((ref, bytes) in writes) tx.set(ref, mapOf("encrypted" to Blob.fromBytes(bytes)))
            for (key in previous?.hashes.orEmpty().keys - manifest.hashes.keys) tx.delete(block(key))
            Unit
        }.await()
        return null
    } catch (e: Exception) {
        if (manager === syncManager) manager.handleQuota(e)
        throw e
    }
}
