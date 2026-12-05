package com.phoenix.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.io.File

/** Запрос ручного ввода пути: показывается, когда системный диалог недоступен, или по ссылке «Ввести путь вручную». */
class ManualRequest(val save: Boolean, val title: String, val defaultName: String, val run: suspend (File) -> Unit)

/**
 * Порядок выбора файла для окна: системный диалог ([FilePicker]), при отказе — поле пути ([ManualPathDialog]).
 * [busy] истинно от нажатия кнопки до конца действия с файлом: кнопки в это время неактивны.
 */
class FilePickFlow(private val picker: FilePicker, private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var manual by mutableStateOf<ManualRequest?>(null)
        private set

    /** [run] получает выбранный файл и выполняется не в потоке окна, если сам переключит поток. */
    fun start(save: Boolean, title: String, defaultName: String, manualOnly: Boolean = false, run: suspend (File) -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            var waitManual = false
            try {
                val r = if (manualOnly) PickResult.Unavailable("вручную") else picker.pick(save, title, defaultName)
                when (r) {
                    is PickResult.Picked -> run(r.file)
                    PickResult.Cancelled -> Unit
                    is PickResult.Unavailable -> { manual = ManualRequest(save, title, defaultName, run); waitManual = true }
                }
            } finally {
                if (!waitManual) busy = false
            }
        }
    }

    fun startDir(): String = picker.startDir()

    /** Итог диалога ввода пути: null — «Отмена». */
    fun finishManual(file: File?) {
        val m = manual ?: return
        manual = null
        if (file == null) { busy = false; return }
        picker.manualPicked(file)
        scope.launch { try { m.run(file) } finally { busy = false } }
    }
}

/** Диалог «Путь к файлу». При сохранении поверх существующего файла спрашивает «Заменить?». */
@Composable
fun ManualPathDialog(req: ManualRequest, startDir: String, onDone: (File?) -> Unit) {
    var text by remember { mutableStateOf(if (req.save) startDir.trimEnd('/') + "/" + req.defaultName else startDir.trimEnd('/') + "/") }
    var error by remember { mutableStateOf("") }
    var askReplace by remember { mutableStateOf<File?>(null) }

    fun submit() {
        val e = FilePick.checkManualPath(text, req.save, { File(it).isFile }, { File(it).isDirectory })
        if (e != null) { error = e; return }
        var p = FilePick.expandPath(text)
        if (req.save) p = FilePick.ensureTxt(p)
        val f = File(p)
        if (req.save && f.exists()) askReplace = f else onDone(f)
    }

    val pending = askReplace
    if (pending != null) {
        AlertDialog(
            onDismissRequest = { askReplace = null },
            title = { Text("Заменить файл?") },
            text = { Text("Файл уже есть: ${pending.name}. Он будет заменён.") },
            confirmButton = { TextButton(onClick = { askReplace = null; onDone(pending) }) { Text("Заменить") } },
            dismissButton = { TextButton(onClick = { askReplace = null }) { Text("Назад") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { onDone(null) },
        title = { Text("Путь к файлу") },
        text = {
            Column {
                Text(
                    if (req.save) "Куда сохранить копию. Полный путь, можно начать с ~." else "Какой файл загрузить. Полный путь, можно начать с ~.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(text, { text = it; error = "" }, singleLine = true, modifier = Modifier.fillMaxWidth(), label = { Text(req.title) })
                if (error.isNotBlank()) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { submit() }) { Text(if (req.save) "Сохранить" else "Загрузить") } },
        dismissButton = { TextButton(onClick = { onDone(null) }) { Text("Отмена") } },
    )
}
