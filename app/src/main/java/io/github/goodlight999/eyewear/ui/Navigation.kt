package io.github.goodlight999.eyewear.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal enum class Page(val title: String, val glyph: String? = null) {
    HOME("ホーム", "M3 11 L12 3 L21 11 M5 10 V21 H10 V15 H14 V21 H19 V10"),
    DEVICE("メガネ", "M2 11 L4 5 H6 M22 11 L20 5 H18 M2 11 H10 V14 A4 4 0 0 1 2 14 Z M14 11 H22 V14 A4 4 0 0 1 14 14 Z M10 12 Q12 10 14 12"),
    LOG("記録", "M3 10 A9 9 0 1 1 4 16 M3 5 V10 H8 M12 7 V12 L16 14"),
    SETTINGS("設定", "M3 7 H7 M11 7 H21 M3 17 H13 M17 17 H21 M7 7 A2 2 0 1 0 11 7 A2 2 0 1 0 7 7 M13 17 A2 2 0 1 0 17 17 A2 2 0 1 0 13 17"),
    TRANSLATION("翻訳の設定"), ENGINE("翻訳方式とAPIキー"), VOICE("読み上げ"),
    AGENT("エージェント"), ROUTES("呼び名と送信先"), MODELS("端末のモデル"),
    PERFORMANCE("処理とメモリ"), BACKUP("設定の移行"), SETUP("権限と常駐")
}

private val tabs = Page.entries.filter { it.glyph != null }

@Composable
internal fun Symbol(data: String) {
    val path = remember(data) { PathParser().parsePathString(data).toPath() }
    val ink = LocalContentColor.current
    Canvas(Modifier.size(24.dp)) {
        scale(size.width / 24f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            drawPath(path, ink, style = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun Tab(page: Page, current: Page, modifier: Modifier, go: (Page) -> Unit) {
    val selected = current == page
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalContentColor provides if (selected) colors.primary else colors.onSurfaceVariant) {
        Column(
            modifier.selectable(selected, role = Role.Tab, onClick = { go(page) })
                .heightIn(min = 64.dp).padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
        ) {
            Symbol(requireNotNull(page.glyph))
            Text(page.title, style = MaterialTheme.typography.labelMedium,
                fontWeight = if (selected) androidx.compose.ui.text.font.FontWeight.Bold else null)
        }
    }
}

@Composable
internal fun Destination(page: Page, detail: String = "", go: (Page) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { go(page) }
        .heightIn(min = 56.dp).padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(page.title, style = MaterialTheme.typography.titleMedium)
            if (detail.isNotBlank()) Text(detail, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Symbol("M10 7 L15 12 L10 17")
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
internal fun PageTitle(title: String, back: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().heightIn(min = 60.dp), verticalAlignment = Alignment.CenterVertically) {
        if (back != null) {
            IconButton(onClick = back, modifier = Modifier.semantics {
                contentDescription = "戻る"
            }) { Symbol("M20 12 H4 M11 5 L4 12 L11 19") }
        }
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
internal fun CompanionLayout(
    active: String?, stop: () -> Unit,
    body: LazyListScope.(Page, (Page) -> Unit) -> Unit,
) {
    var selectedPage by rememberSaveable { mutableStateOf(Page.HOME) }
    val page = selectedPage
    var parent by rememberSaveable { mutableStateOf(Page.SETTINGS) }
    val go: (Page) -> Unit = {
        if (it !in tabs) parent = page
        selectedPage = it
    }
    val back: () -> Unit = { selectedPage = if (page in tabs) Page.HOME else parent }
    BackHandler(enabled = page != Page.HOME, onBack = back)
    val holder = rememberSaveableStateHolder()
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        val rail = maxWidth >= 600.dp && maxHeight >= 300.dp
        val current = if (page in tabs) page else parent
        val keyboard = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
        Row(Modifier.fillMaxSize()) {
            if (rail && !keyboard) {
                Column(Modifier.width(100.dp).fillMaxHeight().selectableGroup(),
                    verticalArrangement = Arrangement.Center) {
                    tabs.forEach { Tab(it, current, Modifier.fillMaxWidth(), go) }
                }
                VerticalDivider(color = colors.outlineVariant)
            }
            Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                if (active != null) {
                    Row(Modifier.fillMaxWidth().background(colors.primaryContainer).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Text(active, Modifier.weight(1f), color = colors.onPrimaryContainer,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        TextButton(onClick = stop) { Text("停止") }
                    }
                }
                holder.SaveableStateProvider(page.name) {
                    val state = rememberLazyListState()
                    LazyColumn(Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth().clipToBounds().testTag("page-${page.name}"), state = state,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        item {
                            val title = when (page) {
                                Page.HOME -> "Eyewear Companion"
                                Page.SETTINGS -> "アプリ設定"
                                Page.DEVICE -> "デバイス"
                                Page.LOG -> "活動記録"
                                else -> page.title
                            }
                            PageTitle(title, if (page in tabs) null else back)
                        }
                        body(page, go)
                        item { Spacer(Modifier.height(24.dp)) }
                    }
                }
                if (!rail && !keyboard && page in tabs) {
                    HorizontalDivider(color = colors.outlineVariant)
                    Row(Modifier.fillMaxWidth().background(colors.surface).selectableGroup()) {
                        tabs.forEach { Tab(it, current, Modifier.weight(1f), go) }
                    }
                }
            }
        }
    }
}

// 正面から見たフレーム。画面密度に合わせて線とレンズを同じ比率で描く。
@Composable
internal fun EyewearDrawing() {
    val colors = MaterialTheme.colorScheme
    val lens = remember {
        PathParser().parsePathString(
            "M10 34 C22 30 83 30 100 36 Q106 38 104 48 L99 73 " +
                "Q96 85 82 86 L36 86 Q18 85 15 71 L9 43 Q8 37 10 34 Z"
        ).toPath()
    }
    val arm = remember {
        PathParser().parsePathString("M6 39 L50 10 Q56 6 64 8 L93 14").toPath()
    }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.widthIn(max = 300.dp).fillMaxWidth().aspectRatio(2.4f)) {
            val origin = androidx.compose.ui.geometry.Offset.Zero
            scale(size.width / 240f, pivot = origin) {
                for (side in listOf(1f, -1f)) {
                    scale(side, 1f, pivot = androidx.compose.ui.geometry.Offset(120f, 50f)) {
                        drawPath(arm, colors.onSurfaceVariant, style = Stroke(5f, cap = StrokeCap.Round))
                        drawPath(lens, colors.surfaceContainerHigh)
                        drawPath(lens, colors.onSurface, style = Stroke(5f))
                        drawLine(colors.onSurface, androidx.compose.ui.geometry.Offset(104f, 41f),
                            androidx.compose.ui.geometry.Offset(120f, 39f), strokeWidth = 5f)
                        drawLine(colors.primary, androidx.compose.ui.geometry.Offset(3f, 39f),
                            androidx.compose.ui.geometry.Offset(10f, 39f), strokeWidth = 6f)
                    }
                }
            }
        }
    }
}
