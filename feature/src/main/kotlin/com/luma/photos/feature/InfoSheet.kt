package com.luma.photos.feature

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.luma.photos.core.Outcome
import com.luma.photos.core.PhotoInfo
import kotlinx.coroutines.flow.Flow
import java.text.DateFormat
import java.util.Date

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun infoSheet(
    source: Flow<Outcome<PhotoInfo>>,
    close: () -> Unit,
) {
    val result by source.collectAsState(null)
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismissRequest = close, sheetState = sheet) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * SHEET_FRACTION).dp)
                .verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                stringResource(R.string.photo_info_title),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            when (val current = result) {
                is Outcome.Ok -> infoRows(current.value)
                is Outcome.Error -> Text(stringResource(R.string.photo_info_unavailable))
                null -> Text(stringResource(R.string.photo_info_loading))
            }
            TextButton(onClick = close) { Text(stringResource(R.string.photo_info)) }
        }
    }
}

@Composable
private fun infoRows(info: PhotoInfo) {
    infoRow(R.string.info_name, info.name)
    infoRow(R.string.info_type, info.mime)
    infoRow(R.string.info_extension, info.name?.substringAfterLast('.', "")?.takeIf { it.isNotBlank() })
    infoRow(R.string.info_size, info.bytes?.let { stringResource(R.string.info_bytes, it) })
    infoRow(R.string.info_width, info.width?.let { stringResource(R.string.info_pixels, it) })
    infoRow(R.string.info_height, info.height?.let { stringResource(R.string.info_pixels, it) })
    infoRow(R.string.info_taken, info.capturedMs?.let { DateFormat.getDateTimeInstance().format(Date(it)) })
    infoRow(R.string.info_folder, info.folder)
    info.camera?.let {
        infoRow(R.string.info_make, it.make)
        infoRow(R.string.info_model, it.model)
        infoRow(R.string.info_lens, it.lens)
        infoRow(R.string.info_focal, it.focalMm)
        infoRow(R.string.info_iso, it.iso)
        infoRow(R.string.info_aperture, it.aperture)
        infoRow(R.string.info_shutter, it.shutterSeconds)
    }
}

@Composable
private fun infoRow(
    label: Int,
    value: String?,
) {
    if (!value.isNullOrBlank()) {
        Text(stringResource(label), style = MaterialTheme.typography.labelMedium)
        Text(value, Modifier.padding(bottom = 8.dp))
    }
}

private const val SHEET_FRACTION = 0.7f
