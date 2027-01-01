package com.vector.agent

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

/** What the main screen shows. A new one is made whenever something changes. */
class HomeState(
    val host: String? = null,
    val model: String = "",
    val agreed: Boolean = false,
    val hasControl: Boolean = false,
    val run: RunLog.State = RunLog.State.NONE,
    val task: String = "",
    val summary: String = "",
    val steps: List<RunLog.Entry> = emptyList(),
    val earlierSteps: Int = 0,
) {
    val ready get() = host != null && agreed && hasControl
    val running get() = run == RunLog.State.RUNNING
}

class HomeActions(
    val openSettings: () -> Unit,
    val review: () -> Unit,
    val openAccessibility: () -> Unit,
    val openAppInfo: () -> Unit,
    val turnOff: () -> Unit,
    val start: (String) -> Unit,
    val stop: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun HomeScreen(state: HomeState, actions: HomeActions) {
    val task = rememberTextFieldState()
    var showSteps by rememberSaveable { mutableStateOf(false) }
    val scroll = TopAppBarDefaults.pinnedScrollBehavior()
    // A run that is still going needs its Stop button, even if the settings have changed since.
    val usable = state.ready || state.running
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLargeEmphasized) },
                actions = {
                    FilledTonalIconButton(
                        onClick = actions.openSettings,
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.padding(end = 8.dp),
                    ) {
                        Icon(painterResource(R.drawable.ic_settings), stringResource(R.string.settings))
                    }
                },
                windowInsets = topBarInsets,
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
                scrollBehavior = scroll,
            )
        },
        bottomBar = { if (usable) Composer(task, state, actions) },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = barsAndCutouts,
    ) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(top = insets.calculateTopPadding()),
            contentPadding = pagePadding(insets),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (!usable) {
                item(key = "mark") { PageMark() }
                item(key = "welcome") {
                    Headline(stringResource(R.string.setup_title), stringResource(R.string.setup_detail), Modifier.padding(vertical = 24.dp))
                }
                item(key = "setup") { Setup(state, actions) }
            } else if (state.run == RunLog.State.NONE) {
                item(key = "mark") { PageMark() }
                item(key = "question") { Headline(stringResource(R.string.task_label), modifier = Modifier.padding(top = 24.dp)) }
                item(key = "ideas") { Ideas { task.setTextAndPlaceCursorAtEnd(it) } }
            }
            if (state.run != RunLog.State.NONE) {
                run(state, showSteps, { showSteps = !showSteps }) { task.setTextAndPlaceCursorAtEnd(state.task) }
            }
            if (usable) {
                item(key = "access-title") { SectionTitle(stringResource(R.string.access)) }
                item(key = "access") { Access(state, actions) }
            }
        }
    }
}

// --- Setting up ---

@Composable
private fun Setup(state: HomeState, actions: HomeActions) {
    val blocked = state.agreed && !state.hasControl && state.host != null
    val count = if (blocked) 3 else 2
    Column(Modifier.readableWidth(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
        SetupStep(
            index = 0,
            count = count,
            done = state.host != null,
            title = stringResource(R.string.setup_model),
            detail = if (state.host == null) stringResource(R.string.setup_model_detail)
            else stringResource(R.string.setup_model_done, state.model, state.host),
            button = if (state.host == null) stringResource(R.string.setup_model_button) else null,
            onClick = actions.openSettings,
        )
        SetupStep(
            index = 1,
            count = count,
            done = false,
            title = stringResource(R.string.setup_control),
            detail = stringResource(if (state.agreed) R.string.setup_control_detail else R.string.setup_review_detail),
            button = when {
                state.host == null -> null
                state.agreed -> stringResource(R.string.setup_control_button)
                else -> stringResource(R.string.setup_review_button)
            },
            onClick = if (state.agreed) actions.openAccessibility else actions.review,
        )
        if (blocked) {
            SegmentedListItem(
                shapes = rowShapes(2, count),
                colors = rowColors(),
                leadingContent = { Badge(R.drawable.ic_help) },
                supportingContent = {
                    Column {
                        Text(stringResource(R.string.setup_restricted))
                        TextButton(
                            onClick = actions.openAppInfo,
                            shapes = ButtonDefaults.shapes(),
                            contentPadding = PaddingValues(horizontal = 0.dp),
                        ) { Text(stringResource(R.string.app_info)) }
                    }
                },
                content = { Text(stringResource(R.string.setup_restricted_title)) },
            )
        }
    }
}

/** @param button what to press to do this step, or null when it is done or can't be done yet. */
@Composable
private fun SetupStep(
    index: Int,
    count: Int,
    done: Boolean,
    title: String,
    detail: String,
    button: String?,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    SegmentedListItem(
        shapes = rowShapes(index, count),
        colors = rowColors(),
        leadingContent = {
            when {
                done -> Badge(R.drawable.ic_check, container = colors.primary, content = colors.onPrimary)
                else -> NumberBadge(index + 1, if (button != null) colors.primaryContainer else colors.surfaceContainerHighest)
            }
        },
        supportingContent = {
            Column {
                Text(detail)
                if (button != null) {
                    Button(onClick, shapes = ButtonDefaults.shapes(), Modifier.padding(top = 12.dp, bottom = 4.dp)) { Text(button) }
                }
            }
        },
        verticalAlignment = Alignment.Top,
        content = { Text(title, style = MaterialTheme.typography.titleMediumEmphasized) },
    )
}

@Composable
private fun NumberBadge(number: Int, container: Color) {
    Surface(Modifier.size(40.dp), shape = CircleShape, color = container) {
        Box(contentAlignment = Alignment.Center) {
            Text(number.toString(), style = MaterialTheme.typography.titleMediumEmphasized)
        }
    }
}

// --- Giving it a task ---

/** Examples to begin with. Tapping one only fills in the text, so that nothing starts by accident. */
@Composable
private fun Ideas(onPick: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val looks = listOf(
        Triple(R.drawable.ic_alarm, colors.primaryContainer, colors.onPrimaryContainer),
        Triple(R.drawable.ic_language, colors.tertiaryContainer, colors.onTertiaryContainer),
        Triple(R.drawable.ic_settings, colors.secondaryContainer, colors.onSecondaryContainer),
    )
    val ideas = stringArrayResource(R.array.idea_texts).zip(looks)
    Column(Modifier.readableWidth()) {
        SectionTitle(stringResource(R.string.ideas))
        // Large text would break words in three narrow cards.
        if (LocalDensity.current.fontScale > 1.3f) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ideas.forEach { (text, look) ->
                    val (icon, container, content) = look
                    Surface(
                        onClick = { onPick(text) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = MaterialTheme.shapes.extraLarge,
                        color = container,
                        contentColor = content,
                    ) {
                        Row(
                            Modifier.padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(painterResource(icon), contentDescription = null, Modifier.size(28.dp))
                            Text(text, style = MaterialTheme.typography.titleSmallEmphasized)
                        }
                    }
                }
            }
            return@Column
        }
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ideas.forEach { (text, look) ->
                val (icon, container, content) = look
                Surface(
                    onClick = { onPick(text) },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                    shape = MaterialTheme.shapes.extraLarge,
                    color = container,
                    contentColor = content,
                ) {
                    Column(
                        Modifier.heightIn(min = 148.dp).padding(16.dp),
                        verticalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Icon(painterResource(icon), contentDescription = null, Modifier.size(28.dp))
                        Text(text, Modifier.padding(top = 16.dp), style = MaterialTheme.typography.titleSmallEmphasized)
                    }
                }
            }
        }
    }
}

/** Stays at the bottom, within reach of a thumb: the text field, or what is going on and a way to stop it. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Composer(task: TextFieldState, state: HomeState, actions: HomeActions) {
    val question = stringResource(R.string.task_label)
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier
            .fillMaxWidth()
            .background(colors.surfaceContainer)
            .windowInsetsPadding(barsAndCutouts.union(WindowInsets.ime).only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
            .padding(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (state.running) {
            MainButton(
                stringResource(R.string.stop_task),
                onClick = actions.stop,
                modifier = Modifier.readableWidth(),
                icon = R.drawable.ic_stop,
                colors = ButtonDefaults.buttonColors(colors.errorContainer, colors.onErrorContainer),
            )
        } else {
            Surface(Modifier.readableWidth(), shape = RoundedCornerShape(32.dp), color = colors.surfaceBright) {
                Row(Modifier.padding(start = 8.dp, top = 4.dp, end = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.Bottom) {
                    TextField(
                        state = task,
                        modifier = Modifier.weight(1f).semantics { contentDescription = question },
                        textStyle = MaterialTheme.typography.bodyLarge,
                        placeholder = { Text(stringResource(R.string.task_hint)) },
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                        lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 6),
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = Color.Transparent,
                            unfocusedContainerColor = Color.Transparent,
                            focusedIndicatorColor = Color.Transparent,
                            unfocusedIndicatorColor = Color.Transparent,
                        ),
                    )
                    FilledIconButton(
                        onClick = {
                            focus.clearFocus() // Which also puts the keyboard away.
                            actions.start(task.text.trim().toString())
                            task.clearText() // It is on the page from now on, and can be taken from there again.
                        },
                        shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.size(56.dp),
                        enabled = task.text.isNotBlank(),
                    ) {
                        Icon(painterResource(R.drawable.ic_arrow_upward), stringResource(R.string.start_task))
                    }
                }
            }
        }
        if (state.host != null) {
            Text(
                stringResource(R.string.privacy_note, state.host),
                Modifier.readableWidth().padding(start = 16.dp, top = 8.dp, end = 16.dp),
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

/** Which model is used, and the switch that takes away Vector's access. */
@Composable
private fun Access(state: HomeState, actions: HomeActions) {
    Column(
        Modifier.readableWidth(),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        if (state.host != null) {
            SegmentedListItem(
                onClick = actions.openSettings,
                shapes = rowShapes(0, 2),
                colors = rowColors(),
                leadingContent = { Badge(R.drawable.ic_smart_toy) },
                supportingContent = { Text(state.host) },
                content = { Text(state.model) },
            )
        }
        SegmentedListItem(
            checked = state.hasControl,
            onCheckedChange = { on -> if (!on) actions.turnOff() },
            shapes = if (state.host != null) rowShapes(1, 2) else rowShapes(0, 1),
            leadingContent = { Badge(R.drawable.ic_touch_app) },
            trailingContent = { Switch(state.hasControl, onCheckedChange = null) },
            supportingContent = { Text(stringResource(R.string.control_detail)) },
            colors = rowColors(),
            content = { Text(stringResource(R.string.control)) },
        )
    }
}

// --- The last task ---

private fun LazyListScope.run(state: HomeState, showSteps: Boolean, toggleSteps: () -> Unit, reuse: () -> Unit) {
    item(key = "run") { RunCard(state, reuse, Modifier.animateItem()) }
    if (state.steps.isEmpty()) return
    val steps = if (showSteps) state.steps else emptyList()
    val count = if (showSteps) 2 else 1
    item(key = "steps") {
        val turn by animateFloatAsState(if (showSteps) 180f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec())
        val number = state.steps.size
        SegmentedListItem(
            onClick = toggleSteps,
            shapes = rowShapes(0, count),
            colors = rowColors(),
            modifier = Modifier.readableWidth().padding(top = 8.dp).animateItem(),
            trailingContent = { Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null, Modifier.rotate(turn)) },
            content = {
                Text(pluralStringResource(if (showSteps) R.plurals.hide_steps else R.plurals.show_steps, number, number))
            },
        )
    }
    itemsIndexed(steps, key = { i, _ -> state.earlierSteps + i }) { i, step ->
        StepRow(step, isFirst = i == 0, isLast = i == steps.lastIndex, Modifier.animateItem())
    }
}

/** What was asked for, and how it went. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RunCard(state: HomeState, reuse: () -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val (container, content) = when (state.run) {
        RunLog.State.FAILED -> colors.errorContainer to colors.onErrorContainer
        RunLog.State.STOPPED -> colors.surfaceContainerHighest to colors.onSurface
        else -> colors.primaryContainer to colors.onPrimaryContainer
    }
    Surface(modifier.readableWidth().padding(top = 8.dp), shape = RoundedCornerShape(32.dp), color = container, contentColor = content) {
        Column(Modifier.padding(24.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                when (state.run) {
                    RunLog.State.RUNNING -> LoadingIndicator(Modifier.size(40.dp), color = content)
                    RunLog.State.DONE -> RunBadge(R.drawable.ic_check, content, container)
                    RunLog.State.FAILED -> RunBadge(R.drawable.ic_error, content, container)
                    else -> RunBadge(R.drawable.ic_stop, content, container)
                }
                Text(stringResource(runLabel(state.run)), style = MaterialTheme.typography.titleMediumEmphasized)
            }
            Text(
                state.task,
                Modifier.padding(top = 20.dp).semantics { heading() },
                overflow = TextOverflow.Ellipsis,
                maxLines = 8,
                style = MaterialTheme.typography.headlineSmallEmphasized,
            )
            if (state.running) {
                state.steps.lastOrNull()?.let { Text(it.action, Modifier.padding(top = 12.dp), style = MaterialTheme.typography.bodyLarge) }
                LinearWavyProgressIndicator(
                    Modifier.fillMaxWidth().padding(top = 20.dp),
                    color = content,
                    trackColor = content.copy(alpha = 0.2f),
                )
            }
            if (state.summary.isNotEmpty()) {
                SelectionContainer(Modifier.padding(top = 12.dp)) { Text(state.summary, style = MaterialTheme.typography.bodyLarge) }
            }
            if (state.run == RunLog.State.FAILED || state.run == RunLog.State.STOPPED) {
                Button(
                    onClick = reuse,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.padding(top = 20.dp),
                    colors = ButtonDefaults.buttonColors(content, container),
                ) { Text(stringResource(R.string.try_again)) }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RunBadge(@DrawableRes icon: Int, container: Color, content: Color) =
    Badge(icon, container = container, content = content, shape = MaterialShapes.Cookie9Sided.toShape())

/** One step on a line that runs through all of them. */
@Composable
private fun StepRow(step: RunLog.Entry, isFirst: Boolean, isLast: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val line = colors.outlineVariant
    val end = if (isLast) 20.dp else 4.dp
    Surface(
        modifier.readableWidth().padding(top = if (isFirst) ListItemDefaults.SegmentedGap else 0.dp),
        shape = RoundedCornerShape(topStart = if (isFirst) 4.dp else 0.dp, topEnd = if (isFirst) 4.dp else 0.dp, bottomStart = end - 4.dp, bottomEnd = end - 4.dp),
        color = colors.surfaceBright,
    ) {
        Row(
            Modifier
                .drawBehind {
                    // Through the middle of the icons, which are drawn over it.
                    val x = (16.dp + 18.dp).toPx().let { if (layoutDirection == LayoutDirection.Rtl) size.width - it else it }
                    val middle = (12.dp + 18.dp).toPx()
                    drawLine(line, Offset(x, if (isFirst) middle else 0f), Offset(x, if (isLast) middle else size.height), 2.dp.toPx())
                }
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Badge(iconFor(step.kind), size = 36.dp)
            Column(Modifier.weight(1f).padding(top = 6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(step.action, style = MaterialTheme.typography.titleMediumEmphasized)
                if (step.thought.isNotEmpty()) Text(step.thought, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                // That a tap was a tap needs no saying.
                if (!History.isRoutine(step.result)) Text(step.result, color = colors.primary, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

@DrawableRes
private fun iconFor(kind: String): Int = when (kind) {
    "open_app", "recents" -> R.drawable.ic_apps
    "open_url" -> R.drawable.ic_language
    "type" -> R.drawable.ic_keyboard
    "scroll", "swipe" -> R.drawable.ic_swipe_vertical
    "back" -> R.drawable.ic_undo
    "home" -> R.drawable.ic_home
    "notifications", "quick_settings" -> R.drawable.ic_notifications
    "wait" -> R.drawable.ic_schedule
    "ask" -> R.drawable.ic_chat
    "handoff" -> R.drawable.ic_front_hand
    else -> R.drawable.ic_touch_app
}

private fun runLabel(state: RunLog.State) = when (state) {
    RunLog.State.RUNNING -> R.string.running
    RunLog.State.DONE -> R.string.run_done
    RunLog.State.FAILED -> R.string.run_failed
    else -> R.string.run_stopped
}
