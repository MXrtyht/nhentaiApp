package com.example.nhentai.ui.feature.settings.sections

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.nhentai.R
import com.example.nhentai.data.preferences.OverviewColumns
import com.example.nhentai.ui.feature.settings.components.SettingsRow

@Composable
internal fun OverviewColumnsSetting(columns: List<Int>, save: (List<Int>) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    val title = stringResource(R.string.settings_overview_title)
    SettingsRow(
        title = title,
        icon = Icons.Outlined.GridView,
        description = stringResource(R.string.settings_overview_summary, columns.joinToString(" · ")),
        onClick = { editing = true },
    )
    if (!editing) return
    var selected by rememberSaveable { mutableStateOf(columns) }
    AlertDialog(
        onDismissRequest = { editing = false },
        title = { Text(title) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(stringResource(R.string.settings_overview_hint))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    for (count in OverviewColumns.choices) {
                        val active = count in selected
                        FilterChip(
                            selected = active,
                            onClick = {
                                selected = if (active) selected - count else (selected + count).sorted()
                            },
                            label = { Text(count.toString()) },
                        )
                    }
                }
                if (selected.isEmpty()) {
                    Text(stringResource(R.string.settings_overview_empty), color = MaterialTheme.colorScheme.error)
                }
                TextButton(onClick = { selected = OverviewColumns.defaults }) {
                    Text(stringResource(R.string.settings_overview_reset))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = { editing = false }) { Text(stringResource(R.string.action_cancel)) }
        },
        confirmButton = {
            TextButton(
                enabled = selected.isNotEmpty(),
                onClick = { save(selected); editing = false },
            ) { Text(stringResource(android.R.string.ok)) }
        },
    )
}
