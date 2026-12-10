package com.iconforge.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowForward
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.iconforge.app.core.Updater

/**
 * In-app "What's new" update bottom sheet: pops automatically once when a newer GitHub
 * release is discovered, and stays open while downloading the APK.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun UpdateSheet(vm: MainViewModel) {
    val open by vm.showUpdateSheet.collectAsState()
    val update by vm.update.collectAsState()
    if (!open) return

    val release: Updater.Release? = when (val u = update) {
        is MainViewModel.Update.Available -> u.release
        is MainViewModel.Update.Downloading -> u.release
        is MainViewModel.Update.Failed -> u.release
        else -> null
    }
    if (release == null) return

    val downloading = update is MainViewModel.Update.Downloading
    val progress = (update as? MainViewModel.Update.Downloading)?.progress
    val failed = (update as? MainViewModel.Update.Failed)?.message
    val cs = MaterialTheme.colorScheme
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = { if (!downloading) vm.dismissUpdateSheet() },
        sheetState = sheet,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp).navigationBarsPadding().padding(bottom = 16.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(cs.primaryContainer),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Outlined.SystemUpdate, null, tint = cs.onPrimaryContainer)
                }
                Gap(w = 14.dp)
                Column(Modifier.weight(1f)) {
                    Text("Update available", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Gap(h = 4.dp)
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        VersionPill("v${vm.appVersion}", cs.surfaceContainerHighest, cs.onSurfaceVariant)
                        Icon(
                            Icons.AutoMirrored.Outlined.ArrowForward, null,
                            Modifier.size(14.dp), tint = cs.onSurfaceVariant,
                        )
                        VersionPill("v${release.version}", cs.primary, cs.onPrimary)
                        if (release.apkSize > 0L) {
                            Text(
                                formatBytes(release.apkSize),
                                style = MaterialTheme.typography.labelSmall,
                                color = cs.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            Gap(h = 16.dp)
            Text("What's new", style = MaterialTheme.typography.labelLarge, color = cs.primary)
            Gap(h = 6.dp)

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = cs.surfaceContainerLow,
                modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp),
            ) {
                Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 14.dp, vertical = 12.dp)) {
                    ChangelogText(release.notes)
                }
            }

            if (failed != null) {
                Gap(h = 10.dp)
                Text(failed, style = MaterialTheme.typography.bodySmall, color = cs.error)
            }

            Gap(h = 16.dp)
            if (downloading && progress != null) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Downloading…", style = MaterialTheme.typography.labelMedium)
                    val pct = (progress * 100).toInt().coerceIn(0, 100)
                    val label = if (release.apkSize > 0L) {
                        "${formatBytes((release.apkSize * progress).toLong())} of ${formatBytes(release.apkSize)} · $pct%"
                    } else "$pct%"
                    Text(label, style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant)
                }
                Gap(h = 6.dp)
                if (progress <= 0f) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                }
                Gap(h = 8.dp)
                Text(
                    "Android will ask you to confirm the install when it's done.",
                    style = MaterialTheme.typography.labelSmall,
                    color = cs.onSurfaceVariant,
                )
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { vm.dismissUpdateSheet() },
                        modifier = Modifier.weight(1f),
                    ) { Text("Later") }
                    Button(
                        onClick = { vm.installUpdate(release) },
                        modifier = Modifier.weight(2f),
                    ) {
                        Icon(Icons.Outlined.FileDownload, null, Modifier.size(18.dp))
                        Gap(w = 8.dp)
                        Text(if (failed != null) "Retry" else "Download & install")
                    }
                }
            }
        }
    }
}

@Composable
private fun VersionPill(text: String, bg: Color, fg: Color) {
    Box(
        Modifier.clip(CircleShape).background(bg).padding(horizontal = 8.dp, vertical = 2.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = MaterialTheme.typography.labelSmall, color = fg, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ChangelogText(notes: String) {
    val lines = notes.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) {
        Text(
            "Includes bug fixes and improvements.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        lines.forEach { raw ->
            val clean = raw.replace("__", "").replace("`", "").trim()
            when {
                clean.startsWith("#") -> {
                    val heading = clean.replace("**", "").trimStart('#', ' ')
                    if (heading.isNotEmpty() && !heading.equals("What's new", ignoreCase = true)) {
                        Text(
                            heading,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                clean.startsWith("- ") || clean.startsWith("* ") -> {
                    val item = clean.drop(2).trim()
                    Row(verticalAlignment = Alignment.Top) {
                        Text("•", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.padding(end = 8.dp))
                        Text(withBold(item), style = MaterialTheme.typography.bodyMedium)
                    }
                }
                else -> {
                    Text(withBold(clean), style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}

/** "**x**" parts of a release note in semi-bold, the markers dropped. */
private fun withBold(s: String) = androidx.compose.ui.text.buildAnnotatedString {
    s.split("**").forEachIndexed { i, part ->
        if (i % 2 == 1) withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold)) { append(part) } else append(part)
    }
}

private fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "${kb.toInt()} KB"
    val mb = kb / 1024.0
    return String.format(java.util.Locale.US, "%.1f MB", mb)
}
