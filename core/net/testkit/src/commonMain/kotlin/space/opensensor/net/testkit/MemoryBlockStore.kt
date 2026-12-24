package space.opensensor.net.testkit

import space.opensensor.net.BlockStore
import space.opensensor.net.StoredBlock

/** [BlockStore] in memory, for tests. */
class MemoryBlockStore : BlockStore {
    private val files = LinkedHashMap<String, ByteArray>()
    private var tick = 0L
    private val modified = HashMap<String, Long>()

    override fun read(name: String): ByteArray? = files[name]?.copyOf()

    override fun write(name: String, bytes: ByteArray) {
        files[name] = bytes.copyOf()
        modified[name] = ++tick
    }

    override fun delete(name: String) {
        files.remove(name)
        modified.remove(name)
    }

    override fun list(): List<StoredBlock> = files.map { (name, bytes) -> StoredBlock(name, bytes.size.toLong(), modified.getValue(name)) }
}
