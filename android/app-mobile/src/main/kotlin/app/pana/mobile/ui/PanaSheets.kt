package app.pana.mobile.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pana.core.model.AcquisitionJob
import app.pana.core.model.AcquisitionState
import app.pana.core.model.CollectionKind
import app.pana.core.model.MusicCollection
import app.pana.core.model.Track
import app.pana.mobile.R
import app.pana.mobile.ui.components.PanaArtwork
import app.pana.mobile.ui.theme.LocalPanaColors

@Composable
fun SoulseekActivitySheet(
    visible: Boolean,
    jobs: List<AcquisitionJob>,
    onDismiss: () -> Unit,
    onRetryJob: (AcquisitionJob) -> Unit
) {
    val colors = LocalPanaColors.current

    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(150))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bg.copy(alpha = 0.72f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.BottomCenter
        ) {
            Surface(
                shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                color = colors.chrome,
                border = BorderStroke(1.dp, colors.border),
                modifier = Modifier
                    .fillMaxWidth()
                    .animateEnterExit(
                        enter = slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it },
                        exit = slideOutVertically(tween(170, easing = FastOutSlowInEasing)) { it }
                    )
                    .clickable(enabled = false) {}
            ) {
                Column(
                    modifier = Modifier
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 14.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.CenterHorizontally)
                            .width(36.dp)
                            .height(4.dp)
                            .clip(CircleShape)
                            .background(colors.border)
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = stringResource(R.string.activity_title),
                        color = colors.text,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(12.dp))
                    HorizontalDivider(color = colors.border, thickness = 1.dp)

                    if (jobs.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 32.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(stringResource(R.string.activity_empty), color = colors.muted, fontSize = 13.sp)
                        }
                    } else {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 380.dp)
                        ) {
                            items(jobs, key = { it.jobId }) { job ->
                                val isDone = job.state == AcquisitionState.COMPLETED
                                val isFailed = job.state == AcquisitionState.FAILED
                                val isActive = !isDone && !isFailed

                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = job.displayTitle,
                                                color = colors.text,
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = listOfNotNull(
                                                    job.displayArtist.takeIf { it.isNotBlank() },
                                                    job.outputCodecSummary?.takeIf { it.isNotBlank() },
                                                    job.statusDetail?.takeIf { it.isNotBlank() }
                                                ).joinToString(" • "),
                                                color = colors.muted,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(Modifier.width(10.dp))
                                        when {
                                            isDone -> Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = colors.accent, modifier = Modifier.size(16.dp))
                                                Text(stringResource(R.string.activity_completed), color = colors.accent, fontSize = 12.sp)
                                            }
                                            isFailed -> TextButton(onClick = { onRetryJob(job) }) {
                                                Icon(Icons.Rounded.Refresh, contentDescription = null, tint = colors.accent, modifier = Modifier.size(15.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(stringResource(R.string.activity_retry), color = colors.accent, fontSize = 12.sp)
                                            }
                                            else -> {
                                                val label = when (job.state) {
                                                    AcquisitionState.QUEUED -> stringResource(R.string.detail_track_queued)
                                                    AcquisitionState.SEARCHING_PEERS -> stringResource(R.string.detail_track_searching)
                                                    AcquisitionState.DOWNLOADING -> if (job.progressPercent in 1..99) {
                                                        stringResource(R.string.detail_track_downloading, job.progressPercent)
                                                    } else stringResource(R.string.detail_track_downloading_active)
                                                    AcquisitionState.TRANSCODING -> stringResource(R.string.detail_track_transcoding)
                                                    AcquisitionState.IMPORTING -> stringResource(R.string.detail_track_importing)
                                                    else -> ""
                                                }
                                                Text(label, color = colors.accent, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                                            }
                                        }
                                    }

                                    if (isActive) {
                                        if (job.state == AcquisitionState.DOWNLOADING && job.progressPercent in 1..99) {
                                            LinearProgressIndicator(
                                                progress = { job.progressPercent / 100f },
                                                color = colors.accent,
                                                trackColor = colors.border,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(3.dp)
                                                    .clip(CircleShape)
                                            )
                                        } else {
                                            LinearProgressIndicator(
                                                color = colors.accent,
                                                trackColor = colors.border,
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .height(3.dp)
                                                    .clip(CircleShape)
                                            )
                                        }
                                    } else if (isFailed) {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = colors.muted, modifier = Modifier.size(13.dp))
                                            Text(stringResource(R.string.activity_failed), color = colors.muted, fontSize = 11.sp)
                                        }
                                    }
                                }
                                HorizontalDivider(color = colors.border, thickness = 1.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AddToPlaylistSheet(
    track: Track?,
    collections: List<MusicCollection>,
    onDismiss: () -> Unit,
    onSelectPlaylist: (String, Track) -> Unit,
    onCreatePlaylist: (String, Track) -> Unit
) {
    val colors = LocalPanaColors.current
    var lastTrack by remember { mutableStateOf<Track?>(null) }
    if (track != null) lastTrack = track

    var newName by remember(track?.id) { mutableStateOf("") }
    val playlists = remember(collections) {
        collections.filter { it.kind == CollectionKind.PLAYLIST && !it.id.startsWith("imp_") }
    }

    AnimatedVisibility(
        visible = track != null,
        enter = fadeIn(tween(180)),
        exit = fadeOut(tween(150))
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.bg.copy(alpha = 0.72f))
                .clickable(onClick = onDismiss),
            contentAlignment = Alignment.BottomCenter
        ) {
            val activeTrack = track ?: lastTrack
            if (activeTrack != null) {
                Surface(
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    color = colors.chrome,
                    border = BorderStroke(1.dp, colors.border),
                    modifier = Modifier
                        .fillMaxWidth()
                        .imePadding()
                        .animateEnterExit(
                            enter = slideInVertically(tween(220, easing = FastOutSlowInEasing)) { it },
                            exit = slideOutVertically(tween(170, easing = FastOutSlowInEasing)) { it }
                        )
                        .clickable(enabled = false) {}
                ) {
                    Column(
                        modifier = Modifier
                            .navigationBarsPadding()
                            .padding(horizontal = 20.dp, vertical = 14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .width(36.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(colors.border)
                        )
                        Spacer(Modifier.height(14.dp))
                        Text(stringResource(R.string.playlist_picker_title), color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(activeTrack.title, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedTextField(
                                value = newName,
                                onValueChange = { newName = it },
                                placeholder = { Text(stringResource(R.string.playlist_picker_new_placeholder), color = colors.muted, fontSize = 13.sp) },
                                singleLine = true,
                                shape = RoundedCornerShape(12.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = colors.bg,
                                    unfocusedContainerColor = colors.bg,
                                    focusedBorderColor = colors.accent,
                                    unfocusedBorderColor = colors.border,
                                    focusedTextColor = colors.text,
                                    unfocusedTextColor = colors.text
                                ),
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    if (newName.isNotBlank()) {
                                        onCreatePlaylist(newName, activeTrack)
                                        newName = ""
                                    }
                                },
                                enabled = newName.isNotBlank(),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg)
                            ) {
                                Text(stringResource(R.string.playlist_picker_create), fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        if (playlists.isNotEmpty()) {
                            Spacer(Modifier.height(14.dp))
                            HorizontalDivider(color = colors.border, thickness = 1.dp)
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 260.dp)
                            ) {
                                items(playlists, key = { it.id }) { pl ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { onSelectPlaylist(pl.id, activeTrack) }
                                            .padding(vertical = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        PanaArtwork(coverUrl = pl.coverUrl, size = 40.dp, cornerRadius = 8.dp)
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(pl.title, color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                            Text(pl.subtitle, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
