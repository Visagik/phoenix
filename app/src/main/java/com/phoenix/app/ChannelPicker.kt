package com.phoenix.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

/** Названия вариантов версии для экранов и журнала. */
internal fun channelTitle(channel: String): String = if (channel == UpdateCheck.CHANNEL_DEBUG) tr("Для тестировщиков") else tr("Обычная")

/**
 * Две карточки во всю ширину на шаге обучения «Какую версию получать?»: первая («Обычная») отмечена как рекомендуемая.
 * [selected] — выбранный вариант или null; [onSelect] получает [UpdateCheck.CHANNEL_RELEASE] или [UpdateCheck.CHANNEL_DEBUG].
 */
@Composable
internal fun ChannelCards(selected: String?, onSelect: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(
            Triple(UpdateCheck.CHANNEL_RELEASE, tr("Обычная") + " · " + tr("рекомендуется"), tr("Для тех, кто просто пользуется. Работает быстрее, занимает меньше места, обновляется только проверенными выпусками. Журнал для помощи разработчику в ней тоже есть.")),
            Triple(UpdateCheck.CHANNEL_DEBUG, tr("Для тестировщиков"), tr("Для тех, кто помогает разработке: проверяет приложение в тяжёлых условиях и присылает журналы. Работает медленнее, зато журнал подробнее. Большинство ошибок видно и в обычной, эта — для проверок на прочность.")),
        ).forEach { (id, title, text) ->
            val on = selected == id
            Card(
                Modifier.fillMaxWidth().selectable(selected = on, role = Role.RadioButton, onClick = { onSelect(id) }),
                colors = CardDefaults.cardColors(containerColor = if (on) scheme.primaryContainer else scheme.surfaceContainerHigh),
            ) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RadioButton(selected = on, onClick = null)
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Text(text, style = MaterialTheme.typography.bodyMedium, color = if (on) scheme.onPrimaryContainer else scheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Строка «Версия: Обычная / Для тестировщиков» на странице «Обновления»: два варианта в ряд. */
@Composable
internal fun ChannelRow(selected: String?, onSelect: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(tr("Версия"), style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(UpdateCheck.CHANNEL_RELEASE, UpdateCheck.CHANNEL_DEBUG).forEach { id ->
                FilterChip(selected = selected == id, onClick = { onSelect(id) }, label = { Text(channelTitle(id)) })
            }
        }
        Text(tr("Выбор начнёт действовать со следующего обновления."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
