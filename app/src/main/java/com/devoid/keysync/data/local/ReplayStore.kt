package com.devoid.keysync.data.local

import com.devoid.keysync.model.ReplayEntry
import com.devoid.keysync.model.ReplayEntryMeta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 回放库的磁盘存储。
 *
 * 布局：`<root>/index.json` 存列表元数据，`<root>/<id>.json` 存完整轨迹。
 * 录制 60 秒最大约 600KB，最多保留 [MAX_ENTRIES] 条，写入/读取都在 IO 线程。
 */
class ReplayStore(private val root: File) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }
    private val indexFile get() = File(root, "index.json")

    /** 保存一条录制；返回实际写入后的元数据。超过上限时删除最旧的。 */
    suspend fun save(entry: ReplayEntry): ReplayEntryMeta = withContext(Dispatchers.IO) {
        root.mkdirs()
        val file = File(root, "${entry.id}.json")
        val text = json.encodeToString(ReplayEntry.serializer(), entry)
        file.writeText(text)
        val meta = ReplayEntryMeta.from(entry, text.toByteArray().size.toLong())
        val list = readIndex().filterNot { it.id == entry.id } + meta
        val sorted = list.sortedByDescending { it.createdAt }
        sorted.drop(MAX_ENTRIES).forEach { deleteFiles(it.id) }
        writeIndex(sorted.take(MAX_ENTRIES))
        meta
    }

    suspend fun list(): List<ReplayEntryMeta> = withContext(Dispatchers.IO) {
        readIndex().sortedByDescending { it.createdAt }
    }

    suspend fun load(id: String): ReplayEntry? = withContext(Dispatchers.IO) {
        val file = File(root, "$id.json")
        if (!file.exists()) return@withContext null
        runCatching { json.decodeFromString(ReplayEntry.serializer(), file.readText()) }.getOrNull()
    }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        deleteFiles(id)
        writeIndex(readIndex().filterNot { it.id == id })
    }

    private fun readIndex(): List<ReplayEntryMeta> {
        if (!indexFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString(kotlinx.serialization.builtins.ListSerializer(ReplayEntryMeta.serializer()), indexFile.readText())
        }.getOrDefault(emptyList())
    }

    private fun writeIndex(list: List<ReplayEntryMeta>) {
        runCatching {
            root.mkdirs()
            indexFile.writeText(
                json.encodeToString(kotlinx.serialization.builtins.ListSerializer(ReplayEntryMeta.serializer()), list)
            )
        }
    }

    private fun deleteFiles(id: String) {
        runCatching { File(root, "$id.json").delete() }
    }

    companion object {
        const val MAX_ENTRIES = 20
    }
}
