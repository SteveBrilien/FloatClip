package com.floatclip.app.prefs

import android.content.Context
import com.floatclip.app.model.ClipEntry

/** Display-only ordering. Storage order and sync chronology stay untouched. */
class ClipboardSortPreferences(context:Context) {
    enum class Mode { TIME, IMPORTANCE }
    private val prefs=context.applicationContext.getSharedPreferences("floatclip_clipboard_sort",Context.MODE_PRIVATE)
    fun mode():Mode=when(prefs.getString("mode","importance")) {
        "time" -> Mode.TIME
        else -> Mode.IMPORTANCE
    }
    fun save(mode:Mode) { prefs.edit().putString("mode",if(mode==Mode.TIME)"time" else "importance").apply() }

    companion object {
        fun sort(entries:List<ClipEntry>,mode:Mode):List<ClipEntry> = when(mode) {
            Mode.TIME -> entries.sortedWith(
                compareByDescending<ClipEntry>{it.updatedAt}.thenByDescending{it.createdAt}.thenByDescending{it.id}
            )
            Mode.IMPORTANCE -> entries.sortedWith(
                compareByDescending<ClipEntry>{it.pinned}
                    .thenByDescending{it.locked}
                    .thenByDescending{it.updatedAt}
                    .thenByDescending{it.createdAt}
                    .thenByDescending{it.id}
            )
        }
    }
}
