package studio.qingying.raw

import android.os.Trace

internal inline fun <T> editorTrace(name: String, work: () -> T): T {
    if (!Trace.isEnabled()) return work()
    Trace.beginSection(name)
    try {
        return work()
    } finally {
        Trace.endSection()
    }
}

internal fun editorCounter(name: String, value: Long) {
    if (Trace.isEnabled()) Trace.setCounter(name, value)
}
