package animiru.feature.ncoverlay

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.ui.player.controls.components.dialogs.PlayerDialog
import tachiyomi.i18n.animiru.AMMR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun NcOverlayDialog(
    controller: NcOverlayController,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    opacity: Float,
    onOpacityChange: (Float) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val selected = remember(controller.results) { mutableStateListOf(*controller.results.map { it.id }.toTypedArray()) }

    PlayerDialog(
        title = stringResource(AMMR.strings.ncoverlay_title),
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier.verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(AMMR.strings.ncoverlay_show), Modifier.weight(1f))
                Switch(checked = enabled, onCheckedChange = onEnabledChange)
            }

            OutlinedTextField(
                value = controller.title,
                onValueChange = { controller.title = it },
                label = { Text(stringResource(AMMR.strings.ncoverlay_query)) },
                suffix = { Text("#${controller.episodeNumber}") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { controller.searchManually() }, enabled = !controller.busy) {
                    Text(stringResource(AMMR.strings.ncoverlay_search))
                }
                Button(
                    onClick = { controller.load(selected.toList()) },
                    enabled = !controller.busy && selected.isNotEmpty(),
                ) {
                    Text(stringResource(AMMR.strings.ncoverlay_load))
                }
            }
            if (controller.busy) LinearProgressIndicator(Modifier.fillMaxWidth())

            if (controller.results.isEmpty() && !controller.busy) {
                val message = if (controller.searchFailed) {
                    AMMR.strings.ncoverlay_network_error
                } else {
                    AMMR.strings.ncoverlay_no_results
                }
                Text(stringResource(message))
            }
            LazyColumn(Modifier.heightIn(max = 240.dp)) {
                items(controller.results, key = { it.id }) { video ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().clickable {
                            if (video.id in selected) selected -= video.id else selected += video.id
                        },
                    ) {
                        Checkbox(checked = video.id in selected, onCheckedChange = null)
                        Text("${video.title} (${video.id} / ${video.comments})")
                    }
                }
            }
            controller.loadedComments?.let {
                Text(stringResource(AMMR.strings.ncoverlay_loaded, it))
            }

            Text(stringResource(AMMR.strings.ncoverlay_opacity, (opacity * 100).toInt()))
            Slider(value = opacity, onValueChange = onOpacityChange, valueRange = 0.1f..1f)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(AMMR.strings.ncoverlay_offset, controller.offsetSec), Modifier.weight(1f))
                TextButton(onClick = { controller.setOffset(controller.offsetSec - 1) }) { Text("-1s") }
                TextButton(onClick = { controller.setOffset(controller.offsetSec + 1) }) { Text("+1s") }
            }
        }
    }
}
