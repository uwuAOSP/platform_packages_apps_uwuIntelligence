/*
 * SPDX-FileCopyrightText: The uwuAOSP Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.uwuaosp.assistant

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

@Composable
private fun DrawSelection(source: Bitmap, modifier: Modifier, onSelected: (Lasso?) -> Unit) {
    val points = remember(source) { mutableStateListOf<PixelPoint>() }
    val select by rememberUpdatedState(onSelected)
    val stroke = MaterialTheme.colorScheme.primaryContainer
    Box(modifier.background(Color.Black)) {
        Image(
            source.asImageBitmap(),
            stringResource(R.string.vision_draw),
            Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
        Canvas(
            Modifier.fillMaxSize().pointerInput(source) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val fit = ImageFit(source.width, source.height, size.width, size.height)
                    fun add(position: Offset) {
                        if (points.size < 4096) points.add(fit.source(position.x, position.y))
                    }
                    points.clear()
                    add(down.position)
                    down.consume()
                    val completed =
                        drag(down.id) { change ->
                            add(change.position)
                            change.consume()
                        }
                    if (completed) select(Lasso.from(points, source.width, source.height))
                    points.clear()
                }
            }
        ) {
            if (points.isEmpty()) return@Canvas
            val fit = ImageFit(source.width, source.height, size.width.toInt(), size.height.toInt())
            val path = Path()
            points.forEachIndexed { index, point ->
                val p = fit.display(point)
                if (index == 0) path.moveTo(p.x, p.y) else path.lineTo(p.x, p.y)
            }
            path.close()
            val shade =
                Path().apply {
                    fillType = PathFillType.EvenOdd
                    addRect(Rect(Offset.Zero, size))
                    addPath(path)
                }
            drawPath(shade, Color.Black.copy(alpha = .58f))
            drawPath(path, stroke, style = Stroke(width = 3.dp.toPx(), join = StrokeJoin.Round))
        }
    }
}

@Composable
internal fun VisionEditor(source: Bitmap, screen: Boolean, close: () -> Unit) {
    var selected by remember(source) { mutableStateOf(if (screen) null else source) }
    var invalid by remember { mutableStateOf(false) }
    val image = selected
    BackHandler(image != null && image !== source) { selected = null }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(if (screen) R.string.tool_screen else R.string.vision_title),
                style = MaterialTheme.typography.titleLarge,
            )
            TextButton(close) { Text(stringResource(R.string.tool_close)) }
        }
        val frame = Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(22.dp))
        if (image == null) {
            DrawSelection(source, frame) { lasso ->
                invalid = lasso == null
                if (lasso != null) selected = VisionBitmaps.select(source, lasso)
            }
            Text(
                stringResource(if (invalid) R.string.vision_too_small else R.string.vision_draw),
                color =
                    if (invalid) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurface,
            )
            OutlinedButton(
                {
                    selected = source
                    invalid = false
                },
                Modifier.fillMaxWidth(),
            ) {
                Text(stringResource(R.string.vision_whole))
            }
        } else {
            Image(
                image.asImageBitmap(),
                stringResource(R.string.vision_selection),
                frame.background(MaterialTheme.colorScheme.surfaceContainer),
                contentScale = ContentScale.Fit,
            )
            key(image) {
                VisionDetails(image, screen, Modifier.weight(1.1f).fillMaxWidth()) {
                    invalid = false
                    selected = null
                }
            }
        }
        Spacer(Modifier.height(2.dp))
    }
}

@Composable
private fun VisionDetails(image: Bitmap, screen: Boolean, modifier: Modifier, redraw: () -> Unit) {
    val context = LocalContext.current
    val provider = remember { Provider(context) }
    val target = provider.visualTarget
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var result by remember { mutableStateOf<VisionResult?>(null) }
    var names by remember { mutableStateOf("") }
    var review by remember { mutableStateOf(false) }
    var question by remember { mutableStateOf("") }
    var answer by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf<Job?>(null) }
    val scroll = rememberScrollState()
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                review = false
                sending?.cancel()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(image, screen) {
        val local = VisionBitmaps.recognize(context, image, screen)
        names = runCatching { VisionBitmaps.labels(context, local.objects) }.getOrDefault("")
        result = local
    }
    Column(modifier.verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            FilledTonalButton(redraw, enabled = sending == null) {
                Text(stringResource(R.string.vision_redraw))
            }
            if (target != null) {
                Button({ review = true }, enabled = sending == null && result != null) {
                    Text(stringResource(R.string.vision_ask))
                }
            }
        }
        if (sending != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton({ sending?.cancel() }) { Text(stringResource(R.string.assistant_stop)) }
        }
        if (answer.isNotBlank()) {
            Text(
                stringResource(R.string.vision_online),
                style = MaterialTheme.typography.labelLarge,
            )
            SelectionContainer { Text(answer) }
        }
        Text(stringResource(R.string.vision_local), style = MaterialTheme.typography.labelLarge)
        val local = result
        if (local == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            if (names.isNotEmpty()) {
                Text(
                    stringResource(R.string.vision_candidates, names),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            if (local.text.isNotBlank()) {
                SelectionContainer { Text(local.text) }
                if (local.truncated) Text(stringResource(R.string.vision_truncated))
            } else if (names.isBlank() && !local.failed)
                Text(stringResource(R.string.vision_unknown))
            if (local.failed) Text(stringResource(R.string.vision_model_error))
        }
        if (target == null) {
            Text(
                stringResource(R.string.vision_off),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (review && target != null) {
        ReviewImage(image, target, question, { question = it }, { review = false }) { jpeg ->
            if (
                sending != null ||
                    !context.unlocked() ||
                    !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
            )
                return@ReviewImage
            val prompt = question.trim().ifBlank { context.getString(R.string.vision_default) }
            review = false
            answer = ""
            sending =
                scope.launch {
                    try {
                        scroll.scrollTo(0)
                        answer =
                            RequestCall.run { call ->
                                provider.describeSelection(target, prompt, jpeg, call)
                            }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        answer = context.getString(R.string.vision_network_error)
                    } finally {
                        sending = null
                    }
                }
        }
    }
}

@Composable
private fun ReviewImage(
    image: Bitmap,
    target: VisualTarget,
    question: String,
    change: (String) -> Unit,
    cancel: () -> Unit,
    send: (ByteArray) -> Unit,
) {
    var preview by remember { mutableStateOf<Pair<ByteArray, Bitmap>?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(image) {
        preview =
            withContext(Dispatchers.Default) {
                runCatching {
                        val jpeg = VisionBitmaps.preview(image)
                        jpeg to checkNotNull(BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size))
                    }
                    .getOrNull()
            }
        failed = preview == null
    }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.vision_confirm)) },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                preview?.let {
                    Image(
                        it.second.asImageBitmap(),
                        stringResource(R.string.vision_selection),
                        Modifier.fillMaxWidth().height(180.dp),
                        contentScale = ContentScale.Fit,
                    )
                }
                    ?: if (failed) Text(stringResource(R.string.vision_failed))
                    else LinearProgressIndicator()
                Text(stringResource(R.string.vision_destination, target.base, target.model))
                OutlinedTextField(
                    value = question,
                    onValueChange = { change(it.take(500)) },
                    label = {
                        Text(
                            stringResource(
                                if (question.isBlank()) R.string.vision_default
                                else R.string.vision_question
                            )
                        )
                    },
                    maxLines = 4,
                )
            }
        },
        confirmButton = {
            Button({ preview?.let { send(it.first) } }, enabled = preview != null) {
                Text(stringResource(R.string.vision_send))
            }
        },
        dismissButton = { TextButton(cancel) { Text(stringResource(R.string.assistant_cancel)) } },
    )
}
