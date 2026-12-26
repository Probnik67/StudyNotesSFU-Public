package ru.studynotes.sfu.model

/** Explicit opt-in; no automatic retries or sending notes to arbitrary hosts. */
enum class BackendRoute(val url: String, val label: String) {
    PRIMARY("https://study-notes-sfu-backend.vercel.app", "Основной"),
    DIRECT("https://study-notes-sfu-backend-2yxau0joe-study-notes-sfu.vercel.app", "Прямой");
}
