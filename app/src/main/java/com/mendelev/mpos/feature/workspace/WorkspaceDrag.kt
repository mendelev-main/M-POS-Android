package com.mendelev.mpos.feature.workspace

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import kotlin.math.roundToInt

internal data class WorkspaceDrop(val source: Int, val target: Int, val intoFolder: Boolean = false, val outOfFolder: Boolean = false)
internal data class DragTile(val source: Int, val position: Offset, val size: IntSize)
internal data class WorkspaceDrag(
    val modifier: Modifier, val tile: DragTile?, val preview: WorkspaceDrop?,
    val folderHover: Int?, val folderReady: Boolean, val exitHover: Boolean,
)

@Composable internal fun workspaceDrag(
    state: LazyGridState, enabled: Boolean, saving: Boolean, revision: Long, context: Any,
    canStart: (Int) -> Boolean = { true }, canDropInto: (Int, Int) -> Boolean = { _, _ -> false },
    exitHeight: Dp = 0.dp, onDrop: (WorkspaceDrop) -> Unit,
): WorkspaceDrag {
    var tile by remember(revision, context) { mutableStateOf<DragTile?>(null) }
    var preview by remember(revision, context) { mutableStateOf<WorkspaceDrop?>(null) }
    var pending by remember(revision, context) { mutableStateOf<WorkspaceDrop?>(null) }
    var folderHover by remember(revision, context) { mutableStateOf<Int?>(null) }
    var folderReady by remember(revision, context) { mutableStateOf(false) }
    var exitHover by remember(revision, context) { mutableStateOf(false) }
    val drop by rememberUpdatedState(onDrop)
    val canEnter by rememberUpdatedState(canDropInto)
    val canGrab by rememberUpdatedState(canStart)
    val scope = rememberCoroutineScope()
    LaunchedEffect(pending, saving) {
        if (pending != null && !saving) {
            // A fast rejection can finish before Compose observes the saving state.
            delay(250)
            pending = null
        }
    }
    val modifier = if (!enabled || pending != null) Modifier else Modifier.pointerInput(state, revision, context, exitHeight) {
        var finger = Offset.Zero
        var grip = Offset.Zero
        var scrolling: Job? = null
        var opening: Job? = null
        fun overExit() = finger.y < 0 && finger.y >= -exitHeight.toPx() &&
            finger.x >= 0 && finger.x < state.layoutInfo.viewportSize.width
        fun hit(point: Offset) = state.layoutInfo.visibleItemsInfo.firstOrNull {
            point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
                point.y >= it.offset.y && point.y < it.offset.y + it.size.height
        }
        fun hoverFolder(index: Int?) {
            if (folderHover == index) return
            opening?.cancel()
            folderHover = index
            folderReady = false
            if (index != null) opening = scope.launch {
                delay(500)
                if (folderHover == index) folderReady = true
            }
        }
        fun retarget() {
            val current = tile ?: return
            exitHover = overExit()
            val hit = hit(finger)
            val index = hit?.index
            if (index != null && preview?.target != index) {
                state.requestScrollToItem(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
                preview = WorkspaceDrop(current.source, index)
            }
            val folder = hit?.takeIf {
                canEnter(current.source, it.index) &&
                    finger.x - it.offset.x in (it.size.width * .2f)..(it.size.width * .8f) &&
                    finger.y - it.offset.y in (it.size.height * .2f)..(it.size.height * .8f)
            }
            hoverFolder(folder?.index)
        }
        fun reset() {
            scrolling?.cancel()
            scrolling = null
            hoverFolder(null)
            opening = null
            tile = null
            preview = null
            exitHover = false
        }
        try {
            detectDragGesturesAfterLongPress(
                onDragStart = { point ->
                    val item = hit(point)?.takeIf { canGrab(it.index) }
                    if (item != null) {
                        finger = point
                        val origin = Offset(item.offset.x.toFloat(), item.offset.y.toFloat())
                        grip = point - origin
                        tile = DragTile(item.index, origin, item.size)
                        preview = WorkspaceDrop(item.index, item.index)
                        val edge = 48.dp.toPx()
                        scrolling = scope.launch {
                            while (isActive) {
                                val bottom = state.layoutInfo.viewportSize.height
                                val direction = when {
                                    exitHover -> 0
                                    finger.y < edge -> -1
                                    finger.y > bottom - edge -> 1
                                    else -> 0
                                }
                                if (direction != 0 && state.scrollBy(direction * 12.dp.toPx()) != 0f) retarget()
                                delay(16)
                            }
                        }
                    }
                },
                onDrag = { change, delta ->
                    tile?.let {
                        change.consume()
                        finger += delta
                        tile = it.copy(position = finger - grip)
                        retarget()
                    }
                },
                onDragEnd = {
                    val destination = preview?.let {
                        if (overExit()) WorkspaceDrop(it.source,it.source,outOfFolder=true)
                        else it.copy(intoFolder = folderReady && folderHover == it.target)
                    }
                    val viewport = state.layoutInfo.viewportSize
                    val inside = finger.x >= 0 && finger.x < viewport.width && finger.y >= 0 && finger.y < viewport.height
                    reset()
                    if (destination != null && (destination.outOfFolder || inside && destination.source != destination.target)) {
                        pending = destination
                        drop(destination)
                    }
                },
                onDragCancel = ::reset,
            )
        } finally {
            reset()
        }
    }
    return WorkspaceDrag(modifier, tile, preview ?: pending, folderHover, folderReady, exitHover)
}

@Composable internal fun DraggedWorkspaceTile(tile: DragTile, enteringFolder: Boolean = false, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    val scale by animateFloatAsState(if (enteringFolder) .76f else 1.035f, label = "workspaceTileLift")
    Box(
        Modifier.offset { IntOffset(tile.position.x.roundToInt(), tile.position.y.roundToInt()) }
            .requiredSize(with(density) { tile.size.width.toDp() }, with(density) { tile.size.height.toDp() })
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                shadowElevation = 14.dp.toPx()
                shape = RoundedCornerShape(16.dp)
            }
            .clearAndSetSemantics {},
    ) { content() }
}
