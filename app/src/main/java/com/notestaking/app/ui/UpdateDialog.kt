package com.notestaking.app.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.notestaking.app.R
import com.notestaking.app.platform.update.AppUpdateController
import com.notestaking.app.platform.update.UpdatePhase
import com.notestaking.app.platform.update.UpdateSnapshot
import com.notestaking.app.ui.theme.LocalPalette
import com.notestaking.app.ui.theme.toComposeColor
import java.util.Locale

val LocalAppUpdater = staticCompositionLocalOf<AppUpdateController?> { null }

/** Modal dialog for NotesTaking App's verified in-app APK updater. */
@Composable
fun UpdateDialog() {
    val controller = LocalAppUpdater.current ?: return
    val snapshot by controller.state.collectAsState()
    if (!snapshot.dialogVisible) return

    val palette = LocalPalette.current
    val activity = LocalContext.current.findActivity()
    val accent = palette.accent.toComposeColor()
    val textColor = palette.text.toComposeColor()
    val dimColor = palette.textDim.toComposeColor()
    val surfaceColor = palette.panel.toComposeColor()
    val dividerColor = palette.border.toComposeColor()

    Dialog(
        onDismissRequest = { if (snapshot.isDismissible) controller.dismissDialog() },
        properties = DialogProperties(
            dismissOnBackPress = snapshot.isDismissible,
            dismissOnClickOutside = snapshot.isDismissible,
        ),
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = surfaceColor,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    val (badgeIcon, badgeTint) = phaseVisual(snapshot.phase, accent)
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(badgeTint.copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (snapshot.phase == UpdatePhase.CHECKING ||
                            snapshot.phase == UpdatePhase.STAGING ||
                            snapshot.phase == UpdatePhase.INSTALLING
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = badgeTint,
                            )
                        } else {
                            Icon(badgeIcon, contentDescription = null, tint = badgeTint, modifier = Modifier.size(22.dp))
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = phaseTitle(snapshot.phase),
                            color = textColor,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 18.sp,
                        )
                        val manifest = snapshot.manifest
                        val installed = snapshot.installed
                        if (manifest != null && installed != null) {
                            val displayBytes = snapshot.totalBytes.takeIf { it > 0L } ?: manifest.sizeBytes
                            Text(
                                text = stringResource(
                                    R.string.update_version_transition,
                                    installed.versionName,
                                    installed.versionCode,
                                    manifest.versionName,
                                    manifest.versionCode,
                                    formatMegabytes(displayBytes),
                                ),
                                color = dimColor,
                                fontSize = 12.sp,
                            )
                        } else if (installed != null) {
                            Text(
                                text = stringResource(
                                    R.string.update_installed_version,
                                    installed.versionName,
                                    installed.versionCode,
                                ),
                                color = dimColor,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))
                Text(
                    text = phaseMessage(snapshot),
                    color = textColor,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                )

                if (snapshot.phase == UpdatePhase.DOWNLOADING) {
                    Spacer(Modifier.height(14.dp))
                    val fraction = if (snapshot.totalBytes > 0L) {
                        (snapshot.receivedBytes.toFloat() / snapshot.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth().height(6.dp),
                        color = accent,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = stringResource(
                            R.string.update_download_progress,
                            (fraction * 100f).toInt(),
                            formatMegabytes(snapshot.receivedBytes),
                            formatMegabytes(snapshot.totalBytes),
                        ),
                        color = dimColor,
                        fontSize = 12.sp,
                    )
                }

                val notes = snapshot.manifest?.releaseNotes.orEmpty()
                if (notes.isNotEmpty() && snapshot.phase != UpdatePhase.DISABLED && snapshot.phase != UpdatePhase.CURRENT) {
                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(color = dividerColor)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.update_whats_new),
                        color = textColor,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    Column(
                        modifier = Modifier.heightIn(max = 160.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (note in notes) {
                            Text(
                                text = "• $note",
                                color = dimColor,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }

                if (snapshot.unsavedNotesBlocking &&
                    (snapshot.phase == UpdatePhase.READY ||
                        snapshot.phase == UpdatePhase.PERMISSION ||
                        snapshot.phase == UpdatePhase.CONFIRMATION)
                ) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.update_save_notes_first),
                        color = MaterialTheme.colorScheme.error,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }

                Spacer(Modifier.height(18.dp))
                UpdateActionButtons(snapshot, controller, activity, accent)

                if (snapshot.history.isNotEmpty() &&
                    (snapshot.phase == UpdatePhase.CURRENT ||
                        snapshot.phase == UpdatePhase.DISABLED ||
                        snapshot.phase == UpdatePhase.SUCCESS)
                ) {
                    Spacer(Modifier.height(14.dp))
                    HorizontalDivider(color = dividerColor)
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = stringResource(R.string.update_history_title),
                        color = textColor,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    for (entry in snapshot.history.take(5)) {
                        Text(
                            text = stringResource(
                                R.string.update_history_row,
                                entry.versionName,
                                entry.versionCode,
                                entry.observedAt.take(10),
                            ),
                            color = dimColor,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateActionButtons(
    snapshot: UpdateSnapshot,
    controller: AppUpdateController,
    activity: Activity?,
    accent: Color,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when (snapshot.phase) {
            UpdatePhase.AVAILABLE, UpdatePhase.REQUIRED -> {
                Button(
                    onClick = { controller.downloadUpdate() },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                ) {
                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.update_action_download))
                }
            }
            UpdatePhase.DOWNLOADING -> {
                OutlinedButton(
                    onClick = { controller.cancelDownload() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.update_action_cancel_download))
                }
            }
            UpdatePhase.READY -> {
                Button(
                    onClick = { if (activity != null) controller.stageAndInstall(activity) },
                    enabled = activity != null && !snapshot.unsavedNotesBlocking,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                ) {
                    Text(stringResource(R.string.update_action_install))
                }
            }
            UpdatePhase.PERMISSION -> {
                Button(
                    onClick = { if (activity != null) controller.openInstallPermission(activity) },
                    enabled = activity != null,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                ) {
                    Text(stringResource(R.string.update_action_open_settings))
                }
                OutlinedButton(
                    onClick = { controller.reconcile() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.update_action_check_permission))
                }
            }
            UpdatePhase.CONFIRMATION -> {
                Button(
                    onClick = { if (activity != null) controller.confirmInstallation(activity) },
                    enabled = activity != null && !snapshot.unsavedNotesBlocking,
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = accent),
                ) {
                    Text(stringResource(R.string.update_action_confirm_install))
                }
            }
            UpdatePhase.RECOVERY -> {
                OutlinedButton(
                    onClick = { controller.cancelInstallation() },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.update_action_cancel_session))
                }
            }
            UpdatePhase.ERROR, UpdatePhase.CURRENT, UpdatePhase.BLOCKED -> {
                OutlinedButton(
                    onClick = { controller.checkForUpdates(manual = true) },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(stringResource(R.string.update_action_check_again))
                }
            }
            else -> Unit
        }

        if (snapshot.isDismissible) {
            TextButton(
                onClick = { controller.dismissDialog() },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = if (snapshot.phase == UpdatePhase.AVAILABLE || snapshot.phase == UpdatePhase.READY) {
                        stringResource(R.string.update_action_later)
                    } else {
                        stringResource(R.string.update_action_close)
                    },
                )
            }
        }
    }
}

@Composable
private fun phaseVisual(phase: UpdatePhase, accent: Color): Pair<ImageVector, Color> = when (phase) {
    UpdatePhase.CURRENT, UpdatePhase.SUCCESS -> Icons.Outlined.CheckCircle to accent
    UpdatePhase.REQUIRED, UpdatePhase.BLOCKED, UpdatePhase.RECOVERY -> Icons.Outlined.WarningAmber to MaterialTheme.colorScheme.error
    UpdatePhase.ERROR -> Icons.Outlined.ErrorOutline to MaterialTheme.colorScheme.error
    UpdatePhase.PERMISSION, UpdatePhase.DISABLED -> Icons.Outlined.Security to accent
    else -> Icons.Outlined.SystemUpdate to accent
}

@Composable
private fun phaseTitle(phase: UpdatePhase): String = when (phase) {
    UpdatePhase.DISABLED -> stringResource(R.string.update_title_disabled)
    UpdatePhase.CHECKING -> stringResource(R.string.update_title_checking)
    UpdatePhase.CURRENT -> stringResource(R.string.update_title_current)
    UpdatePhase.AVAILABLE -> stringResource(R.string.update_title_available)
    UpdatePhase.REQUIRED -> stringResource(R.string.update_title_required)
    UpdatePhase.BLOCKED -> stringResource(R.string.update_title_blocked)
    UpdatePhase.DOWNLOADING -> stringResource(R.string.update_title_downloading)
    UpdatePhase.READY -> stringResource(R.string.update_title_ready)
    UpdatePhase.PERMISSION -> stringResource(R.string.update_title_permission)
    UpdatePhase.STAGING -> stringResource(R.string.update_title_staging)
    UpdatePhase.INSTALLING -> stringResource(R.string.update_title_installing)
    UpdatePhase.CONFIRMATION -> stringResource(R.string.update_title_confirmation)
    UpdatePhase.RECOVERY -> stringResource(R.string.update_title_recovery)
    UpdatePhase.SUCCESS -> stringResource(R.string.update_title_success)
    UpdatePhase.ERROR -> stringResource(R.string.update_title_error)
    UpdatePhase.IDLE -> stringResource(R.string.update_title_check)
}

@Composable
private fun phaseMessage(snapshot: UpdateSnapshot): String = when (snapshot.phase) {
    UpdatePhase.DISABLED -> stringResource(R.string.update_msg_disabled)
    UpdatePhase.CHECKING -> stringResource(R.string.update_msg_checking)
    UpdatePhase.CURRENT -> stringResource(R.string.update_msg_current)
    UpdatePhase.AVAILABLE -> stringResource(R.string.update_msg_available)
    UpdatePhase.REQUIRED -> stringResource(R.string.update_msg_required)
    UpdatePhase.BLOCKED -> stringResource(R.string.update_msg_blocked)
    UpdatePhase.DOWNLOADING -> stringResource(R.string.update_msg_downloading)
    UpdatePhase.READY -> stringResource(R.string.update_msg_ready)
    UpdatePhase.PERMISSION -> stringResource(R.string.update_msg_permission)
    UpdatePhase.STAGING -> stringResource(R.string.update_msg_staging)
    UpdatePhase.INSTALLING -> stringResource(R.string.update_msg_installing)
    UpdatePhase.CONFIRMATION -> stringResource(R.string.update_msg_confirmation)
    UpdatePhase.RECOVERY -> stringResource(R.string.update_msg_recovery)
    UpdatePhase.SUCCESS -> stringResource(R.string.update_msg_success)
    UpdatePhase.ERROR -> stringResource(
        R.string.update_msg_error,
        snapshot.detailCode ?: stringResource(R.string.update_error_unknown),
    )
    UpdatePhase.IDLE -> stringResource(R.string.update_msg_idle)
}

private fun formatMegabytes(bytes: Long): String =
    String.format(Locale.US, "%.1f", bytes.coerceAtLeast(0L) / (1024.0 * 1024.0))

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
