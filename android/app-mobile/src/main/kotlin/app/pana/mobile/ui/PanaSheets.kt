package app.pana.mobile.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.pana.core.model.AcquisitionJob
import app.pana.core.model.AcquisitionState
import app.pana.core.model.AlbumEdition
import app.pana.core.model.CollectionKind
import app.pana.core.model.MusicCollection
import app.pana.core.model.SMART_FAVOURITES_PLAYLIST_ID
import app.pana.core.model.SlskdCandidateFile
import app.pana.core.model.SlskdFolderCandidate
import app.pana.core.model.Track
import app.pana.mobile.R
import app.pana.mobile.ui.components.PanaArtwork
import app.pana.mobile.ui.theme.LocalPanaColors
import app.pana.mobile.viewmodel.CandidatePickerContext
import app.pana.mobile.viewmodel.EditionPickerContext
import app.pana.mobile.viewmodel.SleepTimerMode
import java.io.ByteArrayOutputStream
import java.util.Locale

@Composable
fun SoulseekActivitySheet(
    visible: Boolean,
    jobs: List<AcquisitionJob>,
    onDismiss: () -> Unit,
    onRetryJob: (AcquisitionJob) -> Unit,
    onCancelOrDismissJob: (AcquisitionJob) -> Unit,
    onClearFinished: () -> Unit
) {
    val colors = LocalPanaColors.current
    val hasFinishedJobs = jobs.any { it.state == AcquisitionState.COMPLETED || it.state == AcquisitionState.FAILED }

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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.activity_title),
                            color = colors.text,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (hasFinishedJobs) {
                            TextButton(onClick = onClearFinished) {
                                Text(
                                    text = stringResource(R.string.activity_clear_finished),
                                    color = colors.accent,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }
                        }
                    }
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
                                AcquisitionJobRow(
                                    job = job,
                                    onRetryJob = onRetryJob,
                                    onCancelOrDismissJob = onCancelOrDismissJob,
                                    modifier = Modifier.fillMaxWidth()
                                )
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
fun AcquisitionJobRow(
    job: AcquisitionJob,
    onRetryJob: (AcquisitionJob) -> Unit,
    onCancelOrDismissJob: (AcquisitionJob) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalPanaColors.current
    val isDone = job.state == AcquisitionState.COMPLETED
    val isFailed = job.state == AcquisitionState.FAILED
    val isActive = !isDone && !isFailed

    Column(
        modifier = modifier.padding(vertical = 12.dp),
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
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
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
                IconButton(
                    onClick = { onCancelOrDismissJob(job) },
                    modifier = Modifier.size(32.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.cd_cancel_request),
                        tint = colors.muted,
                        modifier = Modifier.size(16.dp)
                    )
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
}

@Composable
fun SleepTimerSheet(
    visible: Boolean,
    activeMode: SleepTimerMode,
    remainingSec: Int,
    onDismiss: () -> Unit,
    onSelectMode: (SleepTimerMode) -> Unit
) {
    val colors = LocalPanaColors.current
    val options = listOf(
        SleepTimerMode.OFF to stringResource(R.string.sleep_timer_off),
        SleepTimerMode.MIN_15 to stringResource(R.string.sleep_timer_15m),
        SleepTimerMode.MIN_30 to stringResource(R.string.sleep_timer_30m),
        SleepTimerMode.MIN_60 to stringResource(R.string.sleep_timer_60m),
        SleepTimerMode.END_OF_TRACK to stringResource(R.string.sleep_timer_end_track)
    )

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
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.sleep_timer_title), color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        if (activeMode != SleepTimerMode.OFF && remainingSec > 0) {
                            Text(
                                text = String.format(Locale.US, "%d:%02d", remainingSec / 60, remainingSec % 60),
                                color = colors.accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = colors.border, thickness = 1.dp)
                    Spacer(Modifier.height(6.dp))

                    options.forEach { (mode, label) ->
                        val selected = activeMode == mode
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { onSelectMode(mode) }
                                .padding(vertical = 12.dp, horizontal = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = label,
                                color = if (selected) colors.accent else colors.text,
                                fontSize = 14.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                            )
                            if (selected) {
                                Icon(Icons.Rounded.Check, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun AlbumEditionsSheet(
    picker: EditionPickerContext?,
    onDismiss: () -> Unit,
    onSelectEdition: (AlbumEdition) -> Unit
) {
    val colors = LocalPanaColors.current
    var lastPicker by remember { mutableStateOf<EditionPickerContext?>(null) }
    if (picker != null) lastPicker = picker

    AnimatedVisibility(
        visible = picker != null,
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
            val active = picker ?: lastPicker
            if (active != null) {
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
                        Text(stringResource(R.string.editions_title), color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text(active.album.title, color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(12.dp))
                        HorizontalDivider(color = colors.border, thickness = 1.dp)

                        when {
                            active.isLoading -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(vertical = 28.dp)
                                ) {
                                    CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                    Text(stringResource(R.string.editions_loading), color = colors.muted, fontSize = 13.sp)
                                }
                            }
                            active.editions.isEmpty() -> {
                                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                                    Text(stringResource(R.string.editions_empty), color = colors.muted, fontSize = 13.sp)
                                }
                            }
                            else -> {
                                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                                    items(active.editions, key = { it.releaseId }) { ed ->
                                        val isCurrent = ed.releaseId == active.album.musicBrainzReleaseId
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { onSelectEdition(ed) }
                                                .padding(vertical = 12.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = buildString {
                                                        append(ed.title)
                                                        if (!ed.disambiguation.isNullOrBlank()) append(" (${ed.disambiguation})")
                                                    },
                                                    color = if (isCurrent) colors.accent else colors.text,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = listOfNotNull(
                                                        ed.formatSummary,
                                                        ed.releaseYear?.toString(),
                                                        ed.country,
                                                        "${ed.trackCount} tracks"
                                                    ).joinToString(" • "),
                                                    color = colors.muted,
                                                    fontSize = 12.sp,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            if (isCurrent) {
                                                Icon(Icons.Rounded.Check, contentDescription = null, tint = colors.accent, modifier = Modifier.size(18.dp))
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
    }
}

@Composable
fun SoulseekCandidatesSheet(
    picker: CandidatePickerContext?,
    onDismiss: () -> Unit,
    onSelectTrack: (SlskdCandidateFile) -> Unit,
    onSelectFolder: (SlskdFolderCandidate) -> Unit
) {
    val colors = LocalPanaColors.current
    var lastPicker by remember { mutableStateOf<CandidatePickerContext?>(null) }
    if (picker != null) lastPicker = picker

    AnimatedVisibility(
        visible = picker != null,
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
            val active = picker ?: lastPicker
            if (active != null) {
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
                        Text(stringResource(R.string.candidates_title), color = colors.text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text("${active.artist} — ${active.title}".trim(' ', '—'), color = colors.muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Spacer(Modifier.height(12.dp))
                        HorizontalDivider(color = colors.border, thickness = 1.dp)

                        val folders = active.results?.albumFolders.orEmpty()
                        val tracks = active.results?.trackCandidates.orEmpty()
                        val isEmpty = if (active.isAlbum) folders.isEmpty() else tracks.isEmpty()

                        when {
                            active.isLoading -> {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    modifier = Modifier.padding(vertical = 28.dp)
                                ) {
                                    CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                    Text(stringResource(R.string.candidates_loading), color = colors.muted, fontSize = 13.sp)
                                }
                            }
                            isEmpty -> {
                                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 28.dp), contentAlignment = Alignment.Center) {
                                    Text(stringResource(R.string.candidates_empty), color = colors.muted, fontSize = 13.sp)
                                }
                            }
                            active.isAlbum -> {
                                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                                    items(folders, key = { "${it.username}_${it.directory}" }) { folder ->
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { onSelectFolder(folder) }
                                                .padding(vertical = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "${folder.formatSummary} • ${folder.fileCount} files",
                                                    color = colors.text,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                                if (folder.hasFreeSlot) {
                                                    Text(stringResource(R.string.candidates_free_slot), color = colors.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                            Text(
                                                text = "${folder.username} • ${folder.directory.substringAfterLast('/')}",
                                                color = colors.muted,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        HorizontalDivider(color = colors.border, thickness = 1.dp)
                                    }
                                }
                            }
                            else -> {
                                LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                                    items(tracks, key = { "${it.username}_${it.filename}" }) { cand ->
                                        val ext = cand.filename.substringAfterLast('.', "audio").uppercase(Locale.US)
                                        val sizeMb = String.format(Locale.US, "%.1f MB", cand.sizeBytes / (1024.0 * 1024.0))
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable { onSelectTrack(cand) }
                                                .padding(vertical = 12.dp),
                                            verticalArrangement = Arrangement.spacedBy(3.dp)
                                        ) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = listOfNotNull(
                                                        ext,
                                                        cand.bitRate?.let { "${it}k" },
                                                        sizeMb
                                                    ).joinToString(" • "),
                                                    color = colors.text,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Medium
                                                )
                                                if (cand.hasFreeSlot) {
                                                    Text(stringResource(R.string.candidates_free_slot), color = colors.accent, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                            Text(
                                                text = "${cand.username} • ${cand.filename.replace('\\', '/').substringAfterLast('/')}",
                                                color = colors.muted,
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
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
    }
}

@Composable
fun EditPlaylistSheet(
    playlist: MusicCollection?,
    onDismiss: () -> Unit,
    onSave: (playlistId: String, newName: String, isPublic: Boolean, coverJpegBytes: ByteArray?) -> Unit
) {
    val colors = LocalPanaColors.current
    val context = LocalContext.current
    var lastPlaylist by remember { mutableStateOf<MusicCollection?>(null) }
    if (playlist != null) lastPlaylist = playlist

    var nameInput by remember(playlist?.id) { mutableStateOf(playlist?.title.orEmpty()) }
    var isPublic by remember(playlist?.id, playlist?.isPublic) { mutableStateOf(playlist?.isPublic ?: false) }
    var pickedPreviewBitmap by remember(playlist?.id) { mutableStateOf<Bitmap?>(null) }
    var pickedJpegBytes by remember(playlist?.id) { mutableStateOf<ByteArray?>(null) }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            runCatching {
                val maxDim = 900
                val rawBmp: Bitmap? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    val src = ImageDecoder.createSource(context.contentResolver, uri)
                    ImageDecoder.decodeBitmap(src) { decoder, info, _ ->
                        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                        val maxSrc = maxOf(info.size.width, info.size.height)
                        if (maxSrc > maxDim) {
                            val ratio = maxDim.toFloat() / maxSrc.toFloat()
                            decoder.setTargetSize(
                                (info.size.width * ratio).toInt().coerceAtLeast(1),
                                (info.size.height * ratio).toInt().coerceAtLeast(1)
                            )
                        }
                    }
                } else {
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream)
                    }
                }
                if (rawBmp != null) {
                    val scaled = if (rawBmp.width > maxDim || rawBmp.height > maxDim) {
                        val ratio = maxDim.toFloat() / maxOf(rawBmp.width, rawBmp.height).toFloat()
                        Bitmap.createScaledBitmap(
                            rawBmp,
                            (rawBmp.width * ratio).toInt().coerceAtLeast(1),
                            (rawBmp.height * ratio).toInt().coerceAtLeast(1),
                            true
                        )
                    } else rawBmp
                    val baos = ByteArrayOutputStream()
                    scaled.compress(Bitmap.CompressFormat.JPEG, 88, baos)
                    pickedPreviewBitmap = scaled
                    pickedJpegBytes = baos.toByteArray()
                }
            }
        }
    }

    AnimatedVisibility(
        visible = playlist != null,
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
            val active = playlist ?: lastPlaylist
            if (active != null) {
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
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.CenterHorizontally)
                                .width(36.dp)
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(colors.border)
                        )
                        Text(
                            text = stringResource(R.string.edit_playlist_title),
                            color = colors.text,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.SemiBold
                        )

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(76.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        photoPicker.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    }
                            ) {
                                val bmp = pickedPreviewBitmap
                                if (bmp != null) {
                                    Image(
                                        bitmap = bmp.asImageBitmap(),
                                        contentDescription = null,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                } else {
                                    PanaArtwork(coverUrl = active.coverUrl, size = 76.dp, cornerRadius = 12.dp)
                                }
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .padding(4.dp)
                                        .size(24.dp)
                                        .clip(CircleShape)
                                        .background(colors.chrome.copy(alpha = 0.92f))
                                        .border(1.dp, colors.border, CircleShape),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(Icons.Rounded.Edit, contentDescription = null, tint = colors.accent, modifier = Modifier.size(13.dp))
                                }
                            }

                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                OutlinedTextField(
                                    value = nameInput,
                                    onValueChange = { nameInput = it },
                                    placeholder = { Text(stringResource(R.string.edit_playlist_name_placeholder), color = colors.muted, fontSize = 13.sp) },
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
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Text(
                                    text = stringResource(R.string.edit_playlist_change_cover),
                                    color = colors.accent,
                                    fontSize = 12.sp,
                                    modifier = Modifier.clickable {
                                        photoPicker.launch(
                                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                        )
                                    }
                                )
                            }
                        }

                        HorizontalDivider(color = colors.border, thickness = 1.dp)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.edit_playlist_public_title), color = colors.text, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                                Text(stringResource(R.string.edit_playlist_public_subtitle), color = colors.muted, fontSize = 12.sp)
                            }
                            Switch(
                                checked = isPublic,
                                onCheckedChange = { isPublic = it },
                                colors = SwitchDefaults.colors(checkedThumbColor = colors.accentFg, checkedTrackColor = colors.accent)
                            )
                        }

                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(
                                onClick = onDismiss,
                                shape = RoundedCornerShape(12.dp),
                                border = BorderStroke(1.dp, colors.border),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.import_cancel), color = colors.muted)
                            }
                            Button(
                                onClick = { onSave(active.id, nameInput, isPublic, pickedJpegBytes) },
                                enabled = nameInput.isNotBlank(),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = colors.accent, contentColor = colors.accentFg),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(stringResource(R.string.edit_playlist_save), fontWeight = FontWeight.SemiBold)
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
        collections.filter { it.kind == CollectionKind.PLAYLIST && !it.id.startsWith("imp_") && it.id != SMART_FAVOURITES_PLAYLIST_ID }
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
