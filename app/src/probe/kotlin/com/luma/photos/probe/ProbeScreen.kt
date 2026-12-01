package com.luma.photos.probe

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.luma.photos.core.AccessKind

@Composable
internal fun probeScreen(
    status: String,
    image: Bitmap?,
    actions: @Composable () -> Unit,
) {
    Column(
        Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        BasicText(status)
        image?.let { Image(it.asImageBitmap(), "Last fixture thumbnail") }
        actions()
    }
}

@Composable
internal fun probeAccessActions(
    accessKind: AccessKind,
    requestingAccess: Boolean,
    requestAccess: () -> Unit,
    openSettings: () -> Unit,
) {
    when (accessKind) {
        AccessKind.DENIED -> {
            probeAction("Allow photo access", !requestingAccess, requestAccess)
            probeAction("Open Settings", !requestingAccess, openSettings)
        }
        AccessKind.SELECTED -> probeAction("Allow full photo access", !requestingAccess, requestAccess)
        AccessKind.FULL -> Unit
    }
}

@Composable
internal fun probeAction(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    BasicText(
        label,
        Modifier
            .border(1.dp, Color.DarkGray, RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 16.dp),
    )
}
