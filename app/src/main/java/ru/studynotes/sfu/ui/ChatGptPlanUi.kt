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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import ru.studynotes.sfu.ai.plan.*
import ru.studynotes.sfu.model.Note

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
            Text("Использует разрешённый лимит твоего аккаунта ChatGPT (включая дополнительные кредиты, если они доступны и разрешены). Запросы идут напрямую в OpenAI, не в Vercel. Платный API не включается автоматически.", fontSize = 12.sp)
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
    var account by remember { mutableStateOf<PlanAccount?>(null) }
    var loading by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf("") }
    LaunchedEffect(client) {
        try { account = client.accounts().firstOrNull { it.active } }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { info = planError(e) }
        finally { loading = false }
    }
    AlertDialog(
        onDismissRequest = { if (!busy) onDismiss() },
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
                    Text("Оригиналы и текущий текст сохранятся. Нечитаемые места отмечаются как [неразборчиво].")
                }
                if (busy || loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (info.isNotBlank()) Text(info, fontSize = 12.sp)
            }
        },
        confirmButton = {
            Button(onClick = {
                busy = true
                scope.launch {
                    try {
                        val result = client.recognize(note) { info = it }
                        onResult(result)
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { info = planError(e) + " Текущий черновик не изменён." }
                    finally { busy = false }
                }
            }, enabled = !loading && !busy && account?.enabled == true && !account?.model.isNullOrBlank()) {
                Text("Распознать")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !busy) { Text("Отмена") } }
    )
}
