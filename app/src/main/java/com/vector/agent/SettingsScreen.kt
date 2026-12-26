package com.vector.agent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecureTextField
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.SelectableDropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.TwoRowsTopAppBar
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.inputText
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt

private val STEP_LIMITS = listOf(5, 10, 15, 20, 30, 40, 60, 80, 100, 150, 200)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsScreen(model: SettingsModel, onBack: () -> Unit) {
    val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    Scaffold(
        modifier = Modifier.nestedScroll(scroll.nestedScrollConnection),
        topBar = {
            TwoRowsTopAppBar(
                title = { expanded ->
                    val type = MaterialTheme.typography
                    Text(
                        stringResource(R.string.settings),
                        style = if (expanded) type.displaySmallEmphasized else type.titleLargeEmphasized,
                    )
                },
                navigationIcon = {
                    IconButton(onBack, shapes = IconButtonDefaults.shapes()) {
                        Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.back))
                    }
                },
                windowInsets = topBarInsets,
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer,
                    scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                ),
                scrollBehavior = scroll,
            )
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = barsAndCutouts,
    ) { insets ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = insets.calculateTopPadding())
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(pagePadding(insets)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SectionTitle(stringResource(R.string.connection), Modifier)
            Connection(model)

            SectionTitle(stringResource(R.string.behaviour))
            Rows {
                AskFirst(model)
                StepLimit(model)
            }

            SectionTitle(stringResource(R.string.compatibility))
            Rows {
                Choice(
                    index = 0,
                    count = 2,
                    title = stringResource(R.string.format_label),
                    options = stringArrayResource(R.array.format_choices),
                    selected = model.format?.let { it.ordinal + 1 } ?: 0,
                    onSelect = { model.format = ApiFormat.entries.getOrNull(it - 1) },
                )
                Choice(
                    index = 1,
                    count = 2,
                    title = stringResource(R.string.coords_label),
                    help = stringResource(R.string.coords_help),
                    options = stringArrayResource(R.array.coords_choices),
                    selected = model.coords?.let { it.ordinal + 1 } ?: 0,
                    onSelect = { model.coords = CoordStyle.entries.getOrNull(it - 1) },
                )
            }
        }
    }
}

@Composable
private fun Rows(content: @Composable () -> Unit) {
    Column(Modifier.readableWidth(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) { content() }
}

// --- The model ---

@Composable
private fun Connection(model: SettingsModel) {
    val address = model.url.text.toString()
    val endpoint = model.endpoint
    Surface(Modifier.readableWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceBright) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Field(
                model.url,
                label = stringResource(R.string.url_label),
                hint = stringResource(R.string.url_hint),
                help = when {
                    address.isBlank() -> stringResource(R.string.url_help)
                    endpoint == null -> stringResource(R.string.url_invalid)
                    endpoint.exposed -> stringResource(R.string.url_exposed)
                    else -> stringResource(R.string.url_resolved, endpoint.url)
                },
                isError = address.isNotBlank() && endpoint?.exposed != false,
                keyboard = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            SecureTextField(
                state = model.key,
                modifier = Modifier.fillMaxWidth().keepsTextToItself(model.key),
                label = { Text(stringResource(R.string.key_label)) },
                placeholder = { Text(stringResource(R.string.key_hint)) },
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    keyboardType = KeyboardType.Password,
                    imeAction = ImeAction.Next,
                ),
                shape = TextFieldDefaults.roundedShape,
                colors = fieldColors(),
            )
            Field(
                model.name,
                label = stringResource(R.string.model_label),
                hint = stringResource(R.string.model_hint),
                keyboard = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
            )
            TestConnection(model)
        }
    }
}

@Composable
private fun Field(
    state: TextFieldState,
    label: String,
    hint: String,
    keyboard: KeyboardOptions,
    help: String? = null,
    isError: Boolean = false,
) {
    TextField(
        state = state,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        placeholder = { Text(hint) },
        supportingText = help?.let { { Text(it) } },
        isError = isError,
        keyboardOptions = keyboard,
        lineLimits = TextFieldLineLimits.SingleLine,
        shape = TextFieldDefaults.roundedShape,
        colors = fieldColors(),
    )
}

/**
 * Compose gives accessibility services what is really typed in a password field. This gives them dots instead, and on
 * Android 14 and later leaves the field out altogether for services that aren't accessibility tools.
 */
private fun Modifier.keepsTextToItself(state: TextFieldState) = semantics {
    val dots = AnnotatedString("•".repeat(state.text.length))
    isSensitiveData = true
    inputText = dots
    editableText = dots
}

/** A rounded field has no straight edge for the usual line underneath. */
@Composable
private fun fieldColors(): TextFieldColors = TextFieldDefaults.colors(
    focusedIndicatorColor = Color.Transparent,
    unfocusedIndicatorColor = Color.Transparent,
    errorIndicatorColor = Color.Transparent,
)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun TestConnection(model: SettingsModel) {
    val test = model.test
    val running = test?.state == SettingsModel.TestState.RUNNING
    MainButton(
        stringResource(R.string.test),
        onClick = model::testConnection,
        modifier = Modifier.fillMaxWidth(),
        enabled = !running,
        leading = if (running) ({ LoadingIndicator(Modifier.size(24.dp)) }) else null,
    )
    if (test == null) return
    val colors = MaterialTheme.colorScheme
    val (container, content) = when (test.state) {
        SettingsModel.TestState.FAILED -> colors.errorContainer to colors.onErrorContainer
        SettingsModel.TestState.PASSED -> colors.primaryContainer to colors.onPrimaryContainer
        SettingsModel.TestState.RUNNING -> colors.surfaceContainerHigh to colors.onSurface
    }
    Surface(
        Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
        shape = MaterialTheme.shapes.medium,
        color = container,
        contentColor = content,
    ) {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (test.state == SettingsModel.TestState.PASSED) Icon(painterResource(R.drawable.ic_check_circle), null)
            if (test.state == SettingsModel.TestState.FAILED) Icon(painterResource(R.drawable.ic_error), null)
            Text(test.message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// --- During a task ---

@Composable
private fun AskFirst(model: SettingsModel) {
    var leaving by rememberSaveable { mutableStateOf(false) }
    SegmentedListItem(
        checked = model.confirmRisky,
        onCheckedChange = { on -> if (on) model.confirmRisky = true else leaving = true },
        shapes = rowShapes(0, 2),
        trailingContent = { Switch(model.confirmRisky, onCheckedChange = null) },
        supportingContent = { Text(stringResource(R.string.confirm_detail)) },
        colors = rowColors(),
        content = { Text(stringResource(R.string.confirm_label)) },
    )
    if (!leaving) return
    AlertDialog(
        onDismissRequest = { leaving = false },
        title = { Text(stringResource(R.string.approvals_off_title)) },
        text = {
            // A dialog is a window of its own, so it needs its own guard against touches through another app's window.
            val window = LocalView.current.rootView
            SideEffect { window.filterTouchesWhenObscured = true }
            Text(stringResource(R.string.approvals_off_detail))
        },
        confirmButton = {
            TextButton(
                onClick = { model.confirmRisky = false; leaving = false },
                shapes = ButtonDefaults.shapes(),
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text(stringResource(R.string.approvals_off)) }
        },
        dismissButton = {
            TextButton({ leaving = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.approvals_keep)) }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StepLimit(model: SettingsModel) {
    val title = stringResource(R.string.steps_label)
    val value = pluralStringResource(R.plurals.steps_value, model.maxSteps, model.maxSteps)
    val closest = STEP_LIMITS.indices.minBy { abs(STEP_LIMITS[it] - model.maxSteps) }
    val slider = rememberSliderState(closest.toFloat(), STEP_LIMITS.size - 2, 0f..STEP_LIMITS.lastIndex.toFloat())
    SegmentedListItem(
        shapes = rowShapes(1, 2),
        colors = rowColors(),
        supportingContent = {
            Column {
                Text(stringResource(R.string.steps_detail))
                Slider(
                    state = slider,
                    onValueChange = {
                        slider.value = it
                        model.maxSteps = STEP_LIMITS[it.roundToInt()]
                    },
                    modifier = Modifier.padding(top = 8.dp).semantics {
                        contentDescription = title
                        stateDescription = value
                    },
                )
            }
        },
        content = {
            Row {
                Text(title, Modifier.weight(1f))
                Text(value, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleMediumEmphasized)
            }
        },
    )
}

// --- Compatibility ---

@Composable
private fun Choice(
    index: Int,
    count: Int,
    title: String,
    options: Array<String>,
    selected: Int,
    onSelect: (Int) -> Unit,
    help: String? = null,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        SegmentedListItem(
            onClick = { open = true },
            shapes = rowShapes(index, count),
            colors = rowColors(),
            modifier = Modifier.semantics { role = Role.DropdownList },
            trailingContent = { Icon(painterResource(R.drawable.ic_unfold_more), contentDescription = null) },
            supportingContent = {
                Column {
                    Text(options[selected], color = MaterialTheme.colorScheme.primary)
                    if (help != null) Text(help)
                }
            },
            content = { Text(title) },
        )
        DropdownMenuPopup(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, 1)) {
                options.forEachIndexed { i, option ->
                    SelectableDropdownMenuItem(
                        selected = i == selected,
                        onClick = { onSelect(i); open = false },
                        text = { Text(option) },
                        shapes = MenuDefaults.itemShape(i, options.size),
                        colors = MenuDefaults.selectableItemColors(
                            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ),
                        selectedLeadingIcon = { Icon(painterResource(R.drawable.ic_check), contentDescription = null) },
                    )
                }
            }
        }
    }
}
