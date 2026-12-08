package studio.qingying.raw

import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Serializes committed edits away from the touch thread and retains pending values for immediate re-open. */
internal class ProjectEditSaver(private val preferences: SharedPreferences) {
    private val signal = Channel<Unit>(Channel.CONFLATED)
    private val lock = Any()
    private val pending = LinkedHashMap<String, Edits>()
    private var writing: Map<String, Edits> = emptyMap()
    private var recent: String? = null

    init {
        CoroutineScope(Dispatchers.IO).launch {
            for (ignored in signal) {
                val recentUri = synchronized(lock) {
                    writing = pending.toMap()
                    pending.clear()
                    recent.also { recent = null }
                }
                editorTrace("qy.persist_edit") {
                    val editor = preferences.edit()
                    writing.forEach { (uri, edits) -> editor.putString(uri, edits.json().toString()) }
                    recentUri?.let { editor.putString("last", it) }
                    editor.apply()
                }
                synchronized(lock) { writing = emptyMap() }
            }
        }
    }

    fun get(uri: String): Edits? = synchronized(lock) { pending[uri] ?: writing[uri] }
        ?: preferences.getString(uri, null)?.let { runCatching { Edits.read(it) }.getOrNull() }

    fun enqueue(uri: String, value: Edits, markRecent: Boolean) {
        synchronized(lock) {
            pending[uri] = value
            if (markRecent) recent = uri
        }
        signal.trySend(Unit)
    }

    fun close() {
        signal.close()
    }
}
