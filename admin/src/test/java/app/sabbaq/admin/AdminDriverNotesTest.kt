package app.sabbaq.admin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 0122: the notes as the server answers them; a row without an id or a body is left out, a removed author is null. */
class AdminDriverNotesTest {
    @Test fun notes_are_read_newest_first_as_answered() {
        val notes = AdminRepository.parseNotes(
            """[{"id":7,"body":"Called him","at":"2026-11-22T10:00:00+00:00","author_id":"a","author":"Admin One"},""" +
                """{"id":5,"body":"Old note","at":"2026-11-20T10:00:00Z","author_id":null,"author":null},""" +
                """{"body":"no id"},{"id":9,"body":"  "}]""")
        assertEquals(listOf(7L, 5L), notes.map { it.id })
        assertEquals("Admin One", notes[0].author)
        assertNull("an author whose account is gone", notes[1].author)
        assertEquals(java.time.Instant.parse("2026-11-22T10:00:00Z"), notes[0].at)
    }
}
