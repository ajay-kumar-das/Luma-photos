package com.luma.photos.feature

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.luma.photos.core.Outcome
import com.luma.photos.core.ScrubDates
import com.luma.photos.core.TimelinePosition
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun dateDialog(
    source: LibraryDateAccess,
    nav: TimelineNavigation,
    anchor: TimelinePosition?,
    close: () -> Unit,
    jump: (TimelinePosition) -> Unit,
) {
    Dialog(onDismissRequest = close) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(stringResource(R.string.library_jump_date), style = MaterialTheme.typography.headlineSmall)
                dateDialogContent(source, nav, anchor, close, jump)
            }
        }
    }
}

@Composable
private fun dateDialogContent(
    source: LibraryDateAccess,
    nav: TimelineNavigation,
    anchor: TimelinePosition?,
    close: () -> Unit,
    jump: (TimelinePosition) -> Unit,
) {
    var bounds by remember { mutableStateOf<Outcome<ScrubDates>?>(null) }
    var day by remember { mutableStateOf<LocalDate?>(null) }
    var pending by remember { mutableStateOf<LocalDate?>(null) }
    var failed by remember { mutableStateOf(false) }

    fun dismiss() {
        pending = null
        close()
    }
    val ticket = nav.ticket
    LaunchedEffect(source, ticket) {
        val result = source.bounds(nav.access, nav.zone)
        if (!nav.current(ticket)) return@LaunchedEffect
        bounds = result
        day = (result as? Outcome.Ok)?.value?.initialDay(anchor, nav.zone)
    }
    LaunchedEffect(pending) {
        val chosen = pending ?: return@LaunchedEffect
        val result = source.resolve(nav.access, chosen, nav.zone)
        currentCoroutineContext().ensureActive()
        if (pending == chosen && nav.current(ticket)) {
            if (result is Outcome.Ok) {
                close()
                jump(result.value)
            } else {
                failed = true
                pending = null
            }
        }
    }

    val range = (bounds as? Outcome.Ok)?.value
    val selected = day
    if (range != null && selected != null) {
        dateControls(range, selected) { value ->
            pending = null
            day = value
        }
        if (failed) Text(stringResource(R.string.library_date_unavailable))
    } else {
        val status = if (bounds == null) R.string.library_loading else R.string.library_date_unavailable
        Text(stringResource(status))
    }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = ::dismiss) { Text(stringResource(R.string.library_cancel_date)) }
        TextButton(enabled = day != null && pending == null, onClick = { pending = day }) {
            Text(stringResource(R.string.library_go_date))
        }
    }
}

@Composable
private fun dateControls(
    range: ScrubDates,
    day: LocalDate,
    select: (LocalDate) -> Unit,
) {
    val label = remember(day) { day.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG)) }
    val description = stringResource(R.string.library_scrub_date)
    Text(label)
    Text(stringResource(R.string.library_sparse_date))
    Slider(
        value = range.fraction(day),
        onValueChange = { select(range.day(it)) },
        enabled = range.first != range.last,
        modifier =
            Modifier.semantics {
                contentDescription = description
                stateDescription = label
            },
    )
    FlowRow {
        TextButton(onClick = { select(day.minusDays(1)) }, enabled = day > range.first) {
            Text(stringResource(R.string.library_previous_day))
        }
        TextButton(onClick = { select(day.plusDays(1)) }, enabled = day < range.last) {
            Text(stringResource(R.string.library_next_day))
        }
    }
}

private fun ScrubDates.initialDay(
    anchor: TimelinePosition?,
    zone: java.time.ZoneId,
): LocalDate {
    val visible = anchor?.let { Instant.ofEpochMilli(it.capturedMs).atZone(zone).toLocalDate() }
    return visible?.coerceIn(first, last) ?: last
}
