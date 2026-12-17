package dev.or2.central.admin

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory

@Serializable
data class CatalogObj(val name: String, val label: String, val stackable: Boolean)

@Serializable
data class CatalogInv(val name: String, val size: Int, val stackAll: Boolean)

@Serializable
data class CatalogStat(val id: Int, val name: String)

/** The file the game server's `exportSaveCatalog` task writes from its cache. */
@Serializable
data class SaveCatalogFile(val objs: List<CatalogObj>, val invs: List<CatalogInv>, val stats: List<CatalogStat>)

class SaveCatalog(val file: SaveCatalogFile) {
    private val objs = file.objs.associateBy { it.name }
    private val invs = file.invs.associateBy { it.name }
    private val stats = file.stats.associateBy { it.id }

    fun obj(name: String): CatalogObj? = objs[name]

    fun inv(name: String): CatalogInv? = invs[name]

    fun stat(id: Int): CatalogStat? = stats[id]

    fun search(query: String, limit: Int = 20): List<CatalogObj> {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return emptyList()
        val prefix = ArrayList<CatalogObj>()
        val contains = ArrayList<CatalogObj>()
        for (obj in file.objs) {
            val key = obj.name.removePrefix("obj.").lowercase()
            val label = obj.label.lowercase()
            when {
                key.startsWith(q) || label.startsWith(q) -> prefix += obj
                key.contains(q) || label.contains(q) -> contains += obj
            }
            if (prefix.size >= limit) break
        }
        return (prefix + contains).take(limit)
    }
}

private val catalogJson = Json { ignoreUnknownKeys = true }

fun loadSaveCatalog(path: Path): SaveCatalog? {
    val log = LoggerFactory.getLogger(SaveCatalog::class.java)
    if (!Files.isRegularFile(path)) {
        log.warn("Save catalog not found at {}; save editing is off", path.toAbsolutePath())
        return null
    }
    return runCatching {
        SaveCatalog(catalogJson.decodeFromString(SaveCatalogFile.serializer(), Files.readString(path)))
    }.onFailure {
        log.warn("Save catalog at {} could not be read; save editing is off", path.toAbsolutePath(), it)
    }.getOrNull()
}
