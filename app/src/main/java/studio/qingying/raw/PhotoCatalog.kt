package studio.qingying.raw

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class LibraryPhoto(
    val uri: String,
    val name: String,
    val format: String = "",
    val rating: Int = 0,
    val added: Long = System.currentTimeMillis(),
    val edited: Boolean = false
)

internal data class PhotoAlbum(val id: String, val name: String, val members: Set<String> = emptySet())

internal enum class LibrarySort(val label: String) {
    Recent("最近导入"), Rating("星级从高到低"), Name("文件名")
}

internal data class PhotoCatalog(
    val photos: List<LibraryPhoto> = emptyList(),
    val albums: List<PhotoAlbum> = emptyList()
) {
    fun register(photo: LibraryPhoto): PhotoCatalog {
        val existing = photos.find { it.uri == photo.uri }
        val verified = existing?.copy(name = photo.name, format = photo.format.ifBlank { existing.format },
            edited = photo.edited) ?: photo
        return if (existing == verified) this else copy(photos =
            if (existing == null) photos + verified else photos.map { if (it.uri == photo.uri) verified else it })
    }

    fun rate(uri: String, stars: Int) = copy(photos = photos.map {
        if (it.uri == uri) it.copy(rating = stars.coerceIn(0, 5)) else it
    })

    fun markEdited(uri: String, edited: Boolean) = copy(photos = photos.map {
        if (it.uri == uri) it.copy(edited = edited) else it
    })

    fun createAlbum(title: String, id: String = UUID.randomUUID().toString()): PhotoCatalog {
        val name = title.trim().take(60)
        if (name.isBlank() || albums.any { it.name.equals(name, ignoreCase = true) }) return this
        return copy(albums = albums + PhotoAlbum(id, name))
    }

    fun renameAlbum(id: String, title: String): PhotoCatalog {
        val name = title.trim().take(60)
        if (name.isBlank() || albums.any { it.id != id && it.name.equals(name, ignoreCase = true) }) return this
        return copy(albums = albums.map { if (it.id == id) it.copy(name = name) else it })
    }

    fun deleteAlbum(id: String) = copy(albums = albums.filterNot { it.id == id })

    fun setMembership(album: String, uris: Set<String>, included: Boolean): PhotoCatalog {
        val known = photos.mapTo(HashSet(), LibraryPhoto::uri)
        val valid = uris.intersect(known)
        return copy(albums = albums.map {
            if (it.id == album) it.copy(members = if (included) it.members + valid else it.members - valid) else it
        })
    }

    fun visible(album: String?, rating: Int, exact: Boolean, sort: LibrarySort, query: String): List<LibraryPhoto> {
        val members = albums.find { it.id == album }?.members
        val search = query.trim()
        val filtered = photos.filter {
            (members == null || it.uri in members) && it.name.contains(search, ignoreCase = true) &&
                when {
                    rating < 0 -> true
                    rating == 0 || exact -> it.rating == rating
                    else -> it.rating >= rating
                }
        }
        return when (sort) {
            LibrarySort.Recent -> filtered.sortedByDescending(LibraryPhoto::added)
            LibrarySort.Rating -> filtered.sortedWith(compareByDescending<LibraryPhoto> { it.rating }.thenByDescending { it.added })
            LibrarySort.Name -> filtered.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }
    }

    fun encode(): String = JSONObject()
        .put("photos", JSONArray(photos.map {
            JSONObject().put("uri", it.uri).put("name", it.name).put("format", it.format)
                .put("rating", it.rating).put("added", it.added).put("edited", it.edited)
        }))
        .put("albums", JSONArray(albums.map {
            JSONObject().put("id", it.id).put("name", it.name).put("members", JSONArray(it.members.toList()))
        })).toString()

    companion object {
        fun decode(text: String): PhotoCatalog {
            val root = JSONObject(text)
            val rows = root.getJSONArray("photos")
            val photos = (0 until rows.length()).mapNotNull { i ->
                runCatching {
                    val row = rows.getJSONObject(i)
                    val uri = row.getString("uri")
                    require(Uri.parse(uri).scheme == "content")
                    LibraryPhoto(uri, row.getString("name"), row.optString("format"),
                        row.optInt("rating").coerceIn(0, 5), row.optLong("added"), row.optBoolean("edited"))
                }.getOrNull()
            }.distinctBy(LibraryPhoto::uri)
            val known = photos.mapTo(HashSet(), LibraryPhoto::uri)
            val albums = root.getJSONArray("albums")
            return PhotoCatalog(photos, (0 until albums.length()).mapNotNull { i ->
                runCatching {
                    val entry = albums.getJSONObject(i)
                    val members = entry.getJSONArray("members")
                    PhotoAlbum(entry.getString("id"), entry.getString("name"),
                        (0 until members.length()).mapNotNull { members.optString(it).takeIf(known::contains) }.toSet())
                }.getOrNull()
            }.distinctBy(PhotoAlbum::id))
        }
    }
}
