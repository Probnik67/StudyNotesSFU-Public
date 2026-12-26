package ru.studynotes.sfu.model

/** Visible only for Test drafts that have originals and no clean copy. */
fun canReanalyzeTestDraft(channel: String, note: Note): Boolean =
    channel == "test" && note.draftText.isNotBlank() && note.imagePaths.isNotEmpty() &&
        note.finalText.isBlank() && note.status != NoteStatus.FINAL && note.status != NoteStatus.FINAL_SYNCED
