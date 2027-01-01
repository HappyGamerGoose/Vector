package com.vector.agent

import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemColors
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.ListItemShapes
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Fills the activity with [content]. Touches are ignored while another app's window covers part of it. */
fun ComponentActivity.showScreen(content: @Composable () -> Unit) {
    enableEdgeToEdge()
    val view = ComposeView(this)
    view.filterTouchesWhenObscured = true
    view.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
    view.setContent { VectorTheme(content = content) }
    setContentView(view)
}

/** Keeps lines readable on tablets and in landscape. */
fun Modifier.readableWidth(): Modifier = widthIn(max = 640.dp).fillMaxWidth()

val barsAndCutouts: WindowInsets
    @Composable get() = WindowInsets.systemBars.union(WindowInsets.displayCutout)

val topBarInsets: WindowInsets
    @Composable get() = barsAndCutouts.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)

/** Goes inside the scrolling part, so that the page runs on under the navigation bar. */
@Composable
fun pagePadding(insets: PaddingValues): PaddingValues {
    val direction = LocalLayoutDirection.current
    return PaddingValues(
        start = insets.calculateStartPadding(direction) + 16.dp,
        end = insets.calculateEndPadding(direction) + 16.dp,
        bottom = insets.calculateBottomPadding() + 24.dp,
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        modifier
            .readableWidth()
            .padding(start = 16.dp, top = 28.dp, bottom = 10.dp)
            .semantics { heading() },
        color = MaterialTheme.colorScheme.primary,
        style = MaterialTheme.typography.titleSmallEmphasized,
    )
}

/** An icon on a tinted shape, for the start of a list item. Rows have a plain circle, so that other shapes stand out. */
@Composable
fun Badge(
    @DrawableRes icon: Int,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    container: Color = MaterialTheme.colorScheme.secondaryContainer,
    content: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    shape: Shape = CircleShape,
) {
    Box(modifier.size(size).background(container, shape), contentAlignment = Alignment.Center) {
        Icon(painterResource(icon), contentDescription = null, Modifier.size(size * 0.55f), tint = content)
    }
}

/** [Mark] at the top of a page. Left out where the window is low, as on a phone held sideways, so that the page itself is in view. */
@Composable
fun PageMark() {
    val height = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() }
    if (height >= 480.dp) Box(Modifier.readableWidth().padding(start = 8.dp, top = 16.dp)) { Mark() }
}

/** Vector's mark on two of Material's shapes. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun Mark(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.size(128.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxSize().rotate(12f).background(colors.primaryContainer, MaterialShapes.Cookie12Sided.toShape()))
        Badge(R.drawable.ic_vector, size = 76.dp, container = colors.primary, content = colors.onPrimary, shape = MaterialShapes.Cookie4Sided.toShape())
    }
}

/** What a page is about, in large letters. */
@Composable
fun Headline(text: String, detail: String? = null, modifier: Modifier = Modifier) {
    Column(modifier.readableWidth().padding(horizontal = 8.dp)) {
        Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.displaySmallEmphasized)
        if (detail != null) {
            Text(
                detail,
                Modifier.padding(top = 12.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

/** Shapes for one of [count] joined rows that never looks selected, whatever its switch says. */
@Composable
fun rowShapes(index: Int, count: Int): ListItemShapes =
    ListItemDefaults.segmentedShapes(index, count).let { it.copy(selectedShape = it.shape) }

/** Rows stand out from the page in dark mode too. One with a switch looks the same on or off: the switch says enough. */
@Composable
fun rowColors(): ListItemColors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceBright).let {
    it.copy(
        selectedContainerColor = it.containerColor,
        selectedContentColor = it.contentColor,
        selectedLeadingContentColor = it.leadingContentColor,
        selectedTrailingContentColor = it.trailingContentColor,
        selectedSupportingContentColor = it.supportingContentColor,
    )
}

/** The one button on a screen that matters most. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun MainButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    enabled: Boolean = true,
    colors: ButtonColors = ButtonDefaults.buttonColors(),
    leading: (@Composable RowScope.() -> Unit)? = null,
) {
    val height = ButtonDefaults.MediumContainerHeight
    Button(
        onClick = onClick,
        shapes = ButtonDefaults.shapesFor(height),
        modifier = modifier.heightIn(min = height),
        enabled = enabled,
        colors = colors,
        contentPadding = ButtonDefaults.contentPaddingFor(height),
    ) {
        if (icon != null) {
            Icon(painterResource(icon), contentDescription = null, Modifier.size(ButtonDefaults.iconSizeFor(height)))
        }
        leading?.invoke(this)
        if (icon != null || leading != null) Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(height)))
        Text(text, style = ButtonDefaults.textStyleFor(height))
    }
}
