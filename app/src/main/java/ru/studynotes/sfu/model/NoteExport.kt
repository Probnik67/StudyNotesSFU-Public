package ru.studynotes.sfu.model

import java.time.LocalDate

/** Local export of exactly one selected note/variant, with its stored date and subject. */
internal fun singleNoteExport(subject: String, date: LocalDate, text: String): String =
    "Дисциплина: $subject\nДата: $date\n\n$text"
