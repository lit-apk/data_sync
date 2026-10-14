package top.lighilit.watch_data_sync

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun HistoryView(
    history: List<ReadingHistory>,
    editMode: Boolean,
    editingId: String?,
    editOffset: String,
    chunkSize: Int,
    editChapter: Int,
    editChapters: List<TextChapter>,
    editBackends: List<DocumentFormat>,
    editBackend: String,
    onBackendChange: (String) -> Unit,
    positionUnitOf: (ReadingHistory) -> PositionUnit,
    editPositionUnit: PositionUnit,
    editChapterExpanded: Boolean,
    editName: String,
    editSource: String,
    editBackup: Boolean,
    onEntryClick: (ReadingHistory) -> Unit,
    onEdit: (ReadingHistory) -> Unit,
    onCollapse: () -> Unit,
    onOffsetChange: (String) -> Unit,
    onChapterChange: (Int) -> Unit,
    onChapterToggle: () -> Unit,
    onNameChange: (String) -> Unit,
    onBackupChange: (Boolean) -> Unit,
    onChoosePath: () -> Unit,
    onHeaderAction: () -> Unit,
    onDelete: (ReadingHistory) -> Unit
) {
    if (history.isEmpty()) return
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(stringResource(R.string.reading_history), style = MaterialTheme.typography.titleMedium)
        IconButton(onClick = onHeaderAction) {
            Icon(
                painterResource(if (editMode) R.drawable.ic_save else R.drawable.ic_edit),
                stringResource(if (editMode) R.string.save else R.string.edit)
            )
        }
    }
    history.forEach { entry ->
        val expanded = editingId == entry.id
        // In edit mode the header toggles the entry's editor: tap to expand, tap again to collapse.
        val toggle = { if (expanded) onCollapse() else onEdit(entry) }
        // Collapsed in edit mode: the whole card expands it. Once expanded, only the header
        // collapses it, so taps on the editor's own controls are not swallowed.
        Card(Modifier.fillMaxWidth().then(if (editMode && !expanded) Modifier.clickable { onEdit(entry) } else Modifier)) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth().clickable { if (editMode) toggle() else onEntryClick(entry) },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (editMode) {
                        // ▶ collapsed, rotated to ▼ when expanded.
                        val angle by animateFloatAsState(if (expanded) 90f else 0f, label = "historyTriangle")
                        Text(
                            "▶",
                            Modifier.padding(end = 10.dp).rotate(angle),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    Text(entry.name, style = MaterialTheme.typography.titleSmall)
                }
                if (expanded) {
                    // Backend switcher: only when several backends can open this file type.
                    if (editBackends.size > 1) {
                        Text(stringResource(R.string.select_backend), style = MaterialTheme.typography.labelMedium)
                        editBackends.forEach { format ->
                            Row(
                                Modifier.fillMaxWidth().clickable { onBackendChange(format.id) },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                RadioButton(selected = format.id == editBackend, onClick = { onBackendChange(format.id) })
                                Text(stringResource(format.description))
                            }
                        }
                    }
                    if (editChapters.isNotEmpty()) {
                        val selectedChapter = editChapters.firstOrNull { it.index == editChapter }
                        Button(onClick = onChapterToggle, modifier = Modifier.fillMaxWidth()) {
                            Text(
                                if (editChapterExpanded) {
                                    stringResource(R.string.chapter_expanded, selectedChapter?.index?.plus(1) ?: editChapter + 1, selectedChapter?.title ?: stringResource(R.string.unknown))
                                } else {
                                    stringResource(R.string.chapter_collapsed, selectedChapter?.index?.plus(1) ?: editChapter + 1, selectedChapter?.title ?: stringResource(R.string.unknown))
                                }
                            )
                        }
                        if (editChapterExpanded) {
                            editChapters.forEach { chapter ->
                                Button(
                                    onClick = { onChapterChange(chapter.index) },
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(stringResource(R.string.chapter_item, chapter.index + 1, chapter.title))
                                }
                            }
                        }
                    } else {
                        NumberField(stringResource(editPositionUnit.label), editOffset, onOffsetChange)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(stringResource(R.string.backup_in_app))
                        Checkbox(editBackup, onBackupChange)
                    }
                    if (editBackup) {
                        OutlinedTextField(
                            editName,
                            onNameChange,
                            Modifier.fillMaxWidth(),
                            label = { Text(stringResource(R.string.backup_name)) },
                            singleLine = true
                        )
                    } else {
                        Text(
                            editSource,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(onClick = onChoosePath, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.choose_path))
                        }
                    }
                    Button(onClick = { onDelete(entry) }, modifier = Modifier.fillMaxWidth()) {
                        Icon(painterResource(R.drawable.ic_delete), stringResource(R.string.delete))
                        Text(stringResource(R.string.delete))
                    }
                } else {
                    val unit = positionUnitOf(entry)
                    Text(stringResource(unit.value, unit.display(entry.offset, chunkSize, entry.chapter)))
                    Text(
                        if (entry.backedUp) stringResource(R.string.internal_backup) else entry.source,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value,
        onChange,
        Modifier.fillMaxWidth(),
        label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        singleLine = true
    )
}
