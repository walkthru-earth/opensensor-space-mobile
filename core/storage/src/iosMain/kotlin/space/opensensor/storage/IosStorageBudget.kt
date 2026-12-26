package space.opensensor.storage

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext

/**
 * [StorageBudget] for iOS. Durable and Settings ask for the space iOS gives important data, Rebuildable
 * and Scratch for the space it gives optional data ([IosSpaceUse]). A figure iOS does not give throws a
 * [StorageException] that is not [StorageException.outOfSpace], so it never reads as a full phone.
 * iOS has no reservation call, so [reserve] only checks.
 */
class IosStorageBudget(
    private val roots: StorageRoots,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val space: IosVolumeSpace = IosVolumeSpace(),
) : StorageBudget {
    override suspend fun freeBytes(cls: StorageClass): Long = withContext(io) {
        val dir = roots.directories(cls).firstOrNull() ?: throw StorageException("no directory for ${cls.name}")
        val use = when (cls) {
            StorageClass.Durable, StorageClass.Settings -> IosSpaceUse.IMPORTANT
            StorageClass.Rebuildable, StorageClass.Scratch -> IosSpaceUse.OPPORTUNISTIC
        }
        space.freeBytes(dir, use) ?: throw StorageException("cannot read free space")
    }

    override suspend fun reserve(cls: StorageClass, bytes: Long) {
        if (bytes > freeBytes(cls)) throw StorageException("not enough free space", outOfSpace = true)
    }

    override suspend fun usage(): Map<StorageClass, Long> = withContext(io) {
        val tree = IosStorageTree()
        StorageClass.entries.associateWith { cls ->
            roots.directories(cls).sumOf { dir -> tree.list(dir).sumOf { it.bytes } }
        }
    }
}
