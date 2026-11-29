package com.floatclip.app

import com.floatclip.app.model.ClipEntry
import com.floatclip.app.prefs.ClipboardSortPreferences
import org.junit.Assert.assertEquals
import org.junit.Test

class Build60SortTest {
    private fun row(id:Long,updated:Long,pinned:Boolean=false,locked:Boolean=false)=
        ClipEntry(id=id,text="row-$id",createdAt=updated,updatedAt=updated,pinned=pinned,locked=locked)

    @Test fun timeSortIsStrictlyRecentFirstEvenWhenOlderRowsAreProtected() {
        val rows=listOf(row(1,10,pinned=true),row(2,30),row(3,20,locked=true))
        assertEquals(listOf(2L,3L,1L),ClipboardSortPreferences.sort(rows,ClipboardSortPreferences.Mode.TIME).map{it.id})
    }

    @Test fun importanceSortRanksPinnedThenLockedThenOrdinaryAndUsesRecencyInsideGroups() {
        val rows=listOf(row(1,10),row(2,15,locked=true),row(3,5,pinned=true),row(4,20,locked=true),row(5,1,pinned=true),row(6,30))
        assertEquals(listOf(3L,5L,4L,2L,6L,1L),ClipboardSortPreferences.sort(rows,ClipboardSortPreferences.Mode.IMPORTANCE).map{it.id})
    }
}
