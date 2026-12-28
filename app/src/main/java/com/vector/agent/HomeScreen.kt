package com.vector.agent

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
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
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = barsAndCutouts,
    ) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(top = insets.calculateTopPadding()).imePadding(),
            contentPadding = pagePadding(insets),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // A run that is still going needs its Stop button, even if the settings have changed since.
            if (state.ready || state.running) {
                item(key = "question") { Headline(stringResource(R.string.task_label), null) }
                item(key = "task") { TaskCard(task, state, actions) }
                item(key = "status") { Status(state, actions) }
            } else {
                item(key = "welcome") { Headline(stringResource(R.string.setup_title), stringResource(R.string.setup_detail)) }
                item(key = "setup") { Setup(state, actions) }
            }
            if (state.run != RunLog.State.NONE) run(state, showSteps) { showSteps = !showSteps }
        }
    }
}

@Composable
private fun Headline(text: String, detail: String?) {
    Column(Modifier.readableWidth().padding(start = 8.dp, end = 8.dp, top = 24.dp, bottom = 24.dp)) {
        Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmallEmphasized)
        if (detail != null) {
            Text(
                detail,
                Modifier.padding(top = 8.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
            )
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
    Surface(Modifier.size(40.dp), shape = MaterialTheme.shapes.medium, color = container) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                number.toString(),
                maxLines = 1,
                softWrap = false,
                style = if (number < 1_000) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.labelMediumEmphasized,
            )
        }
    }
}

// --- Giving it a task ---

@Composable
private fun TaskCard(task: TextFieldState, state: HomeState, actions: HomeActions) {
    val question = stringResource(R.string.task_label)
    val focus = LocalFocusManager.current
    Surface(Modifier.readableWidth(), shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceBright) {
        Column(Modifier.padding(12.dp)) {
            TextField(
                state = task,
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = question },
                textStyle = MaterialTheme.typography.titleLarge,
                placeholder = { Text(stringResource(R.string.task_hint), style = MaterialTheme.typography.titleLarge) },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 8),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            if (state.running) {
                MainButton(
                    stringResource(R.string.stop_task),
                    onClick = actions.stop,
                    modifier = Modifier.fillMaxWidth(),
                    icon = R.drawable.ic_stop,
                    colors = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.error, MaterialTheme.colorScheme.onError),
                )
            } else {
                MainButton(
                    stringResource(R.string.start_task),
                    onClick = {
                        focus.clearFocus() // Which also puts the keyboard away.
                        actions.start(task.text.trim().toString())
                    },
                    modifier = Modifier.fillMaxWidth(),
                    icon = R.drawable.ic_play_arrow,
                    enabled = task.text.isNotBlank(),
                )
            }
        }
    }
}

/** Where the screen is sent, and the switch that takes away Vector's access. */
@Composable
private fun Status(state: HomeState, actions: HomeActions) {
    Column(
        Modifier.readableWidth().padding(top = 16.dp),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        if (state.host != null) {
            SegmentedListItem(
                onClick = actions.openSettings,
                shapes = rowShapes(0, 2),
                colors = rowColors(),
                leadingContent = { Badge(R.drawable.ic_dns) },
                supportingContent = { Text(stringResource(R.string.privacy_note, state.host)) },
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

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun LazyListScope.run(state: HomeState, showSteps: Boolean, toggleSteps: () -> Unit) {
    val steps = if (showSteps) state.steps else emptyList()
    val count = steps.size + if (state.steps.isEmpty()) 1 else 2
    item(key = "run-title") {
        SectionTitle(stringResource(if (state.running) R.string.current_task else R.string.last_task), Modifier.animateItem())
    }
    item(key = "run") {
        SegmentedListItem(
            shapes = rowShapes(0, count),
            colors = rowColors(),
            modifier = Modifier.readableWidth().animateItem(),
            leadingContent = { RunBadge(state.run) },
            overlineContent = { Text(stringResource(runLabel(state.run))) },
            supportingContent = if (state.summary.isEmpty()) null else ({ SelectionContainer { Text(state.summary) } }),
            verticalAlignment = Alignment.Top,
            content = { Text(state.task, style = MaterialTheme.typography.titleMediumEmphasized) },
        )
    }
    if (state.steps.isEmpty()) return
    item(key = "steps") {
        val turn by animateFloatAsState(if (showSteps) 180f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec())
        val number = state.steps.size
        SegmentedListItem(
            onClick = toggleSteps,
            shapes = rowShapes(1, count),
            colors = rowColors(),
            modifier = Modifier.readableWidth().padding(top = ListItemDefaults.SegmentedGap).animateItem(),
            trailingContent = { Icon(painterResource(R.drawable.ic_expand_more), contentDescription = null, Modifier.rotate(turn)) },
            content = {
                Text(pluralStringResource(if (showSteps) R.plurals.hide_steps else R.plurals.show_steps, number, number))
            },
        )
    }
    itemsIndexed(steps, key = { i, _ -> state.earlierSteps + i }) { i, step ->
        SegmentedListItem(
            shapes = rowShapes(i + 2, count),
            colors = rowColors(),
            modifier = Modifier.readableWidth().padding(top = ListItemDefaults.SegmentedGap).animateItem(),
            leadingContent = { NumberBadge(state.earlierSteps + i + 1, MaterialTheme.colorScheme.surfaceContainerHighest) },
            supportingContent = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (step.thought.isNotEmpty()) Text(step.thought)
                    Text(step.result, color = MaterialTheme.colorScheme.primary)
                }
            },
            verticalAlignment = Alignment.Top,
            content = { Text(step.action) },
        )
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun RunBadge(state: RunLog.State) {
    val colors = MaterialTheme.colorScheme
    when (state) {
        RunLog.State.RUNNING -> LoadingIndicator(Modifier.size(40.dp))
        RunLog.State.DONE -> Badge(R.drawable.ic_check, container = colors.primary, content = colors.onPrimary)
        RunLog.State.FAILED -> Badge(R.drawable.ic_error, container = colors.errorContainer, content = colors.onErrorContainer)
        else -> Badge(R.drawable.ic_stop)
    }
}

private fun runLabel(state: RunLog.State) = when (state) {
    RunLog.State.RUNNING -> R.string.running
    RunLog.State.DONE -> R.string.run_done
    RunLog.State.FAILED -> R.string.run_failed
    else -> R.string.run_stopped
}
