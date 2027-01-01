package ru.studynotes.sfu.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import ru.studynotes.sfu.ai.plan.*
import ru.studynotes.sfu.model.Note
import ru.studynotes.sfu.model.PlanOcrDetails
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.style.TextDecoration

private fun planError(e: Exception): String = when (e) {
    is PlanException -> e.message ?: "OpenAI отклонил запрос."
    is java.io.IOException -> PlanProtocol.networkFailure(e) + ". Проверь соединение в настройках ChatGPT."
    else -> "Не удалось проверить сеанс или формат ответа OpenAI. Попробуй заново войти."
}

@Composable
internal fun ChatGptPlanSettings() {
    val context = LocalContext.current
    val client = remember(context) { ChatGptPlanClient(context) }
    val scope = rememberCoroutineScope()
    var accounts by remember { mutableStateOf(emptyList<PlanAccount>()) }
    var models by remember { mutableStateOf(emptyList<PlanProtocol.Model>()) }
    var busy by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf("") }
    var finishGate by remember { mutableStateOf<CompletableDeferred<Unit>?>(null) }
    var confirmingTest by remember { mutableStateOf(false) }
    var confirmingLogout by remember { mutableStateOf<PlanAccount?>(null) }
    val active = accounts.firstOrNull { it.active }

    suspend fun waitForFinish() {
        val gate = CompletableDeferred<Unit>()
        finishGate = gate
        try { gate.await() } finally { finishGate = null }
    }

    fun run(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        info = ""
        scope.launch {
            try { action(); accounts = client.accounts() }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { info = planError(e) }
            finally { busy = false }
        }
    }

    LaunchedEffect(client) {
        try { accounts = client.accounts() } catch (e: CancellationException) { throw e }
        catch (e: Exception) { info = planError(e) }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(15.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("ChatGPT · тестовый режим", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text("Использует разрешённый лимит ChatGPT. Запросы идут напрямую в OpenAI. Платный API не включается автоматически. Чтобы запретить дополнительные кредиты, отключи их использование приложениями в «Управление лимитом ChatGPT».", fontSize = 12.sp)
            Text("Проверка сети бесплатна и не проверяет остаток лимита. VPN нужен только если OpenAI недоступен через текущую сеть.", fontSize = 12.sp)
            accounts.forEach { account ->
                OutlinedButton(onClick = {
                    run { client.selectAccount(account.clientId); models = emptyList() }
                }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                    Text((if (account.active) "✓ " else "") + account.label +
                        if (account.enabled) " · вход выполнен" else " · нужен вход",
                        fontSize = 12.sp)
                }
            }
            OutlinedButton(onClick = {
                run { info = client.testNetwork { info = it } }
            }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Проверить сеть OpenAI") }
            finishGate?.let { gate ->
                Button(onClick = { gate.complete(Unit) }, enabled = !gate.isCompleted,
                    modifier = Modifier.fillMaxWidth()) { Text("Завершить вход") }
                Text("Код уже получен. Нажми эту кнопку, чтобы обменять его на токен при открытом приложении.", fontSize = 12.sp)
            }
            Button(onClick = {
                run {
                    info = "Заверши вход в браузере OpenAI и вернись в приложение."
                    accounts = client.signIn(context, active?.clientId, consentAgain = active != null,
                        awaitReturn = { waitForFinish() }) { info = it }
                    models = emptyList()
                    info = if (accounts.any { it.active && it.enabled }) "Разрешение получено. Загрузи доступные модели."
                    else "Вход выполнен, но разрешение на использование подписки не выдано."
                }
            }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (active == null) "Continue with ChatGPT" else "Повторить вход / разрешение")
            }
            if (active != null) {
                TextButton(onClick = {
                    run {
                        info = "Заверши вход в браузере OpenAI и вернись в приложение."
                        accounts = client.signIn(context, awaitReturn = { waitForFinish() }) { info = it }
                        models = emptyList()
                        info = "Аккаунт добавлен. Проверь разрешение и выбери модель."
                    }
                }, enabled = !busy) { Text("Добавить аккаунт") }
                TextButton(onClick = { confirmingLogout = active }, enabled = !busy) { Text("Выйти из аккаунта") }
            }
            if (active?.enabled == true) {
                Text("Модель: " + active.model.ifBlank { "не выбрана" }, fontSize = 13.sp)
                OutlinedButton(onClick = {
                    run { models = client.listModels(); info = "Выбери модель из списка, доступного твоему аккаунту." }
                }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text("Загрузить доступные модели") }
                models.forEach { model ->
                    OutlinedButton(onClick = {
                        run { client.chooseModel(model.slug); info = "Модель выбрана: ${model.displayName}" }
                    }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                        Text((if (active.model == model.slug) "✓ " else "") + model.displayName, fontSize = 12.sp)
                    }
                }
                OutlinedButton(onClick = {
                    run { info = client.checkAccess() }
                }, enabled = !busy && active.model.isNotBlank(), modifier = Modifier.fillMaxWidth()) { Text("Проверить авторизацию и модель") }
                OutlinedButton(onClick = { confirmingTest = true }, enabled = !busy && active.model.isNotBlank(),
                    modifier = Modifier.fillMaxWidth()) { Text("Проверить ответ ChatGPT") }
            }
            TextButton(onClick = {
                try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PlanProtocol.USAGE))) }
                catch (_: Exception) { info = "Не удалось открыть браузер." }
            }) { Text("Управление лимитом ChatGPT") }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (info.isNotBlank()) Text(info, fontSize = 12.sp)
        }
    }
    if (confirmingTest) AlertDialog(
        onDismissRequest = { confirmingTest = false },
        title = { Text("Проверить ответ?") },
        text = { Text("Будет отправлен один короткий текстовый запрос с использованием лимита ChatGPT.") },
        confirmButton = { Button(onClick = {
            confirmingTest = false
            run { info = "Ответ ChatGPT получен: " + client.testText().take(120) }
        }) { Text("Проверить") } },
        dismissButton = { TextButton(onClick = { confirmingTest = false }) { Text("Отмена") } }
    )
    confirmingLogout?.let { account ->
        AlertDialog(onDismissRequest = { confirmingLogout = null },
            title = { Text("Выйти из ChatGPT?") },
            text = { Text("Локальные данные авторизации будут удалены. Конспекты останутся.") },
            confirmButton = { Button(onClick = {
                confirmingLogout = null
                run {
                    info = if (client.signOut(account.clientId)) "Выход выполнен."
                        else "Локальная сессия удалена. Отозвать разрешение на сервере не удалось; проверь подключённые приложения ChatGPT."
                    models = emptyList()
                }
            }) { Text("Выйти") } },
            dismissButton = { TextButton(onClick = { confirmingLogout = null }) { Text("Отмена") } }
        )
    }
}

@Composable
internal fun PlanNoteDialog(note: Note, onDismiss: () -> Unit, onResult: (PlanDraft) -> Unit) {
    val context = LocalContext.current
    val client = remember(context) { ChatGptPlanClient(context) }
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var account by remember { mutableStateOf<PlanAccount?>(null) }
    var loading by remember { mutableStateOf(true) }
    var checking by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf(true) }
    var science by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<PlanResumeInfo?>(null) }
    var checkpointUnreadable by remember { mutableStateOf(false) }
    var restartConfirmation by remember { mutableStateOf(false) }
    var skipPageConfirmation by remember { mutableStateOf<Int?>(null) }

    fun runRecognition(finishPartial: Boolean = false, compactAuditPage: Int? = null, skipAuditPage: Int? = null) {
        if (busy || checking || loading || checkpointUnreadable) return
        busy = true
        failure = ""
        scope.launch {
            try {
                val result = client.recognize(note, review, science, finishPartial,
                    compactAuditPage = compactAuditPage, skipAuditPage = skipAuditPage) { info = it }
                onResult(result)
                // onResult persists the candidate through the existing guarded repository path.
                // Keep the checkpoint until then, even if the screen is removed by recomposition.
                withContext(NonCancellable) {
                    runCatching { client.discardCheckpoint(note.id, result.checkpointId) }
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                failure = planError(e) + "\nТекущий черновик не изменён."
                info = failure
                try { pending = client.pending(note) }
                catch (cancel: CancellationException) { throw cancel }
                catch (readError: Exception) { checkpointUnreadable = true; info += "\n" + planError(readError) }
            } finally { busy = false }
        }
    }
    LaunchedEffect(client) {
        try {
            account = client.accounts().firstOrNull { it.active }
            if (account?.enabled == true && !account?.model.isNullOrBlank()) {
                try {
                    pending = client.pending(note)
                    pending?.let {
                        review = it.review; science = it.science
                        if (it.lastError.isNotBlank()) {
                            failure = it.lastError + "\nТекущий черновик не изменён."
                            info = failure
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { checkpointUnreadable = true; info = planError(e) }
            }
        }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { info = planError(e) }
        finally { loading = false }
    }
    AlertDialog(
        onDismissRequest = { if (!busy && !checking) onDismiss() },
        title = { Text("Распознать через ChatGPT") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (loading) Text("Проверка локального сеанса…")
                else if (account?.enabled != true || account?.model.isNullOrBlank()) {
                    Text("Сначала войди в аккаунт и выбери модель: Настройки → ChatGPT · тестовый режим.")
                } else {
                    Text("Аккаунт: ${account?.label}\nМодель: ${account?.model}", fontSize = 13.sp)
                    Text("Страниц: ${note.imagePaths.size}. Фото отправятся напрямую в OpenAI, по одной странице за запрос. Используется лимит ChatGPT, не баланс API.")
                    if (note.draftText.isNotBlank()) Text("Новый результат сохранится отдельно в версиях черновика для сверки.")
                    Text("Оригиналы и текущий текст сохранятся. Прогресс чтения и сверки хранится отдельно, до завершения операции.")
                    pending?.let { saved ->
                        Text("Сохранённый прогресс: чтение ${saved.primary}/${saved.total} · сверка ${saved.audited}/${saved.total} · попыток: ${saved.requests}.",
                            fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                        Text("Уже завершённые запросы не повторятся. Не меняй фото, их порядок, модель или аккаунт до завершения.", fontSize = 12.sp)
                        if (saved.skippedAuditPages.isNotEmpty())
                            Text("Сверка пропущена для страниц: ${saved.skippedAuditPages.joinToString(", ")}.", fontSize = 12.sp)
                    }
                    if (pending != null || checkpointUnreadable) {
                        TextButton(onClick = { restartConfirmation = true }, enabled = !busy && !checking) {
                            Text("Начать заново")
                        }
                    }
                    OutlinedButton(onClick = {
                        checking = true
                        scope.launch {
                            try {
                                val network = client.testNetwork { info = it }
                                info = network
                                if (network.contains("Сеть OpenAI доступна.")) {
                                    info = network + "\n" + client.checkAccess()
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { info += "\n" + planError(e) }
                            finally { checking = false }
                        }
                    }, enabled = !busy && !checking, modifier = Modifier.fillMaxWidth()) { Text("Проверить сеть OpenAI") }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = review, onCheckedChange = { review = it }, enabled = !busy && !checking && pending == null && !checkpointUnreadable)
                        Text("Полная сверка всего текста с фото (1 дополнительный запрос на каждую страницу)", fontSize = 12.sp)
                    }
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = science, onCheckedChange = { science = it }, enabled = !busy && !checking && pending == null && !checkpointUnreadable)
                        Text("Научный поиск для уточнения терминов и формул (1 дополнительный запрос; подтверждённые подсказки помогут полной сверке)", fontSize = 12.sp)
                    }
                }
                if (!loading && account?.enabled == true && !account?.model.isNullOrBlank()) {
                    val remaining = pending?.remaining ?: (note.imagePaths.size * (if (review) 2 else 1) + (if (science) 1 else 0))
                    Text("Осталось до $remaining запросов модели, если все стадии доступны. Поиск может включать несколько обращений к источникам.", fontSize = 12.sp)
                    pending?.failedAuditPage?.let { page ->
                        if (!checkpointUnreadable) {
                            OutlinedButton(onClick = { runRecognition(compactAuditPage = page) },
                                enabled = !busy && !checking, modifier = Modifier.fillMaxWidth()) {
                                Text("Повторить сверку стр. $page с компактным фото")
                            }
                            Text("Фото для этого запроса сжато сильнее; все строки и научные подсказки проверяются как раньше. Оригинал сохранён. Мелкие символы могут распознаваться хуже.", fontSize = 12.sp)
                            TextButton(onClick = { skipPageConfirmation = page }, enabled = !busy && !checking) {
                                Text("Пропустить только сверку стр. $page")
                            }
                        }
                    }
                    if (pending?.let { it.primary == it.total && it.remaining > 0 } == true && !checkpointUnreadable) {
                        OutlinedButton(onClick = { runRecognition(finishPartial = true) }, enabled = !busy && !checking,
                            modifier = Modifier.fillMaxWidth()) { Text("Сохранить без оставшихся проверок") }
                    }
                }
                if (busy || checking || loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (info.isNotBlank()) Text(info, fontSize = 12.sp)
                if (failure.isNotBlank()) TextButton(onClick = {
                    clipboard.setText(AnnotatedString("StudyNotesSFU — ошибка распознавания\nМодель: ${account?.model.orEmpty()}\n$failure"))
                }) { Text("Копировать диагностику ошибки") }
            }
        },
        confirmButton = {
            Button(onClick = { runRecognition() }, enabled = !loading && !busy && !checking &&
                !checkpointUnreadable && account?.enabled == true && !account?.model.isNullOrBlank()) {
                Text(if (pending != null) "Продолжить" else "Распознать")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy && !checking) { Text(if (pending != null) "Закрыть" else "Отмена") } }
    )
    skipPageConfirmation?.let { page ->
        AlertDialog(
            onDismissRequest = { skipPageConfirmation = null },
            title = { Text("Пропустить сверку страницы $page?") },
            text = { Text("Первичное чтение и фото этой страницы сохранятся. Другие страницы будут сверены, а пропуск будет отмечен в диагностике. Нового запроса для страницы $page не будет.") },
            confirmButton = { TextButton(onClick = {
                skipPageConfirmation = null
                runRecognition(skipAuditPage = page)
            }) { Text("Пропустить и продолжить") } },
            dismissButton = { TextButton(onClick = { skipPageConfirmation = null }) { Text("Отмена") } }
        )
    }
    if (restartConfirmation) AlertDialog(
        onDismissRequest = { restartConfirmation = false },
        title = { Text("Начать распознавание заново?") },
        text = { Text("Будет удалён только незавершённый промежуточный результат. Все фото, черновики и чистовики сохранятся. Уже выполненные запросы придётся повторить.") },
        confirmButton = { TextButton(onClick = {
            restartConfirmation = false
            checking = true
            scope.launch {
                try {
                    client.discardCheckpoint(note.id)
                    pending = null; checkpointUnreadable = false; failure = ""; info = "Промежуточный прогресс удалён."
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { info = planError(e) }
                finally { checking = false }
            }
        }) { Text("Начать заново") } },
        dismissButton = { TextButton(onClick = { restartConfirmation = false }) { Text("Отмена") } }
    )
}


/** Metadata belongs to a particular machine draft; the science report never edits that draft. */
@Composable
internal fun PlanOcrDetailsPanel(details: PlanOcrDetails) {
    val context = LocalContext.current
    val linkColor = MaterialTheme.colorScheme.primary
    Text("Запросов модели: ${details.requests}", fontSize = 12.sp)
    if (details.reportedRequests > 0) {
        Text("Токены: вход ${details.inputTokens} · выход ${details.outputTokens}" +
            if (details.reportedRequests < details.requests) " (частичные данные)" else "", fontSize = 12.sp)
    } else Text("Данные о токенах не получены.", fontSize = 12.sp)
    Text("Процент лимита смотри в настройках использования ChatGPT; токены не равны процентам.", fontSize = 11.sp)
    details.layoutJoins?.let {
        Text("Объединено переносов: $it · слов: ${details.wordJoins ?: 0} · формул: ${details.formulaJoins ?: 0}", fontSize = 12.sp)
        details.repeatedOperatorJoins?.let { count -> Text("Подтверждённых повторов знака при переносе: $count", fontSize = 12.sp) }
    }
    if (details.fullReview) {
        Text("Полная сверка: ${details.recheckedPages} стр. · замен фрагментов: ${details.textEdits} · осталось маркеров: ${details.remainingMarkers}", fontSize = 12.sp)
        if (details.unresolved > 0) {
            Text("Дополнительно отмечено сомнительных мест: ${details.unresolved}", fontSize = 12.sp)
        }
        details.reviewWarnings.take(8).forEach { Text(it, fontSize = 12.sp) }
        if (details.scienceUsedPages > 0) Text("Научные подсказки переданы при сверке ${details.scienceUsedPages} стр.", fontSize = 12.sp)
        if (details.changes.isNotEmpty()) {
            Text("Принятые изменения (по мнению модели, подтверждены фото):", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
            details.changes.take(12).forEach { edit ->
                Text("Стр. ${edit.page}, строка ${edit.line}: «${edit.old}» → «${edit.newText}»", fontSize = 12.sp)
            }
            if (details.textEdits > 12) Text("Показано 12 из ${details.textEdits} изменений.", fontSize = 11.sp)
        }
    } else Text("Повторно прочитано: ${details.recheckedPages} стр. · уточнено отметок: ${details.resolvedMarkers} · осталось: ${details.remainingMarkers}", fontSize = 12.sp)
    when (details.reviewStatus) {
        "skipped_by_user" -> Text("Незавершённая сверка пропущена по твоему выбору.", fontSize = 12.sp)
        "failed" -> Text("Дополнительная перепроверка прервана; первое чтение сохранено.", fontSize = 12.sp)
        "partial_full" -> Text("Часть страниц не прошла полную сверку; для них оставлено первое чтение.", fontSize = 12.sp)
        "limit" -> Text("Сверка остановлена из-за лимита ChatGPT; первое чтение сохранено.", fontSize = 12.sp)
        "bounded" -> Text("Перепроверка ограничена двумя страницами за один запуск.", fontSize = 12.sp)
        "disabled" -> Text("Повторное чтение отключено.", fontSize = 12.sp)
    }
    if (details.searchCalls != null) Text("Подтверждённые завершённые вызовы веб-инструмента: ${details.searchCalls} · ссылки: ${details.citationCount ?: 0}", fontSize = 12.sp)
    if (details.scienceError.isNotBlank()) Text(details.scienceError, fontSize = 11.sp)
    when (details.scienceStatus) {
        "sources" -> {
            Text("Научные подсказки к первому чтению (не доказательство содержания рукописи)", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
            Text(buildAnnotatedString {
                append(details.scienceText)
                append("\n\nИсточники:")
                details.sources.forEachIndexed { index, source ->
                    append("\n")
                    withLink(LinkAnnotation.Url(source.url, TextLinkStyles(style = SpanStyle(
                        color = linkColor, textDecoration = TextDecoration.Underline)))) {
                        append("${index + 1}. ${source.title}")
                    }
                }
            }, fontSize = 12.sp)
        }
        "skipped_by_user" -> Text("Незавершённая научная проверка пропущена.", fontSize = 12.sp)
        "not_requested" -> Text("Научная проверка отключена.", fontSize = 12.sp)
        "unsupported" -> Text("Веб-поиск не разрешён для текущей модели или аккаунта.", fontSize = 12.sp)
        "limit" -> Text("Лимит ChatGPT исчерпан; научная проверка остановлена.", fontSize = 12.sp)
        "no_search" -> Text("Сервер завершил запрос, но не подтвердил вызов веб-инструмента; подсказки не использованы.", fontSize = 12.sp)
        "no_citations" -> Text("Веб-инструмент вызван, но не получены проверяемые ссылки; подсказки не использованы.", fontSize = 12.sp)
        "no_sources" -> Text("Нет подтверждённого веб-поиска со ссылками; научный отчёт не сохранён.", fontSize = 12.sp)
        "too_long" -> Text("Научная проверка пропущена: больше 12 000 знаков.", fontSize = 12.sp)
        "skipped" -> Text("Научная проверка пропущена после сбоя повторного чтения.", fontSize = 12.sp)
        else -> Text("Научная проверка не завершена. Первое чтение сохранено.", fontSize = 12.sp)
    }
    TextButton(onClick = {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PlanProtocol.USAGE))) }
    }) { Text("Управление лимитом ChatGPT") }
}
