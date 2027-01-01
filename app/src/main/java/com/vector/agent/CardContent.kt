package com.vector.agent

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.toShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.isSensitiveData
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** What the floating card says. */
class CardMessage(
    val title: String,
    val detail: String,
    val mood: Mood = Mood.WORKING,
    val question: Question? = null,
) {
    enum class Mood { WORKING, ASKING, DONE, FAILED }

    /** @param onReply called with whether [yes] was pressed, and what was typed. */
    class Question(
        val yes: String,
        val no: String? = null,
        val wantsText: Boolean = false,
        val onReply: (Boolean, String) -> Unit,
    )
}

/** The card is always dark, so that it reads as separate from whatever app is underneath. */
@Composable
fun CardContent(
    message: CardMessage,
    onStop: () -> Unit,
    onScrollArea: (() -> Rect?) -> Unit,
) = VectorTheme(dark = true) {
    val scroll = remember(message) { ScrollState(initial = 0) }
    var textArea by remember { mutableStateOf<Rect?>(null) }
    val hasMore = { message.mood != CardMessage.Mood.WORKING && message.detail.isNotEmpty() && scroll.maxValue in 1 until Int.MAX_VALUE }
    SideEffect { onScrollArea { textArea.takeIf { hasMore() } } }
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
        shape = RoundedCornerShape(32.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
        shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // While it works the card stays as small as it can, because it covers part of the app.
            val working = message.mood == CardMessage.Mood.WORKING
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                MoodBadge(message)
                Column(Modifier.weight(1f)) {
                    Text(
                        message.title,
                        Modifier.semantics { if (!working) liveRegion = LiveRegionMode.Assertive },
                        overflow = TextOverflow.Ellipsis,
                        maxLines = 3,
                        style = MaterialTheme.typography.titleMediumEmphasized,
                    )
                    if (working) Detail(message.detail, maxLines = 2)
                }
                if (working || message.mood == CardMessage.Mood.ASKING) StopButton(onStop)
            }
            if (!working) {
                Detail(
                    message.detail,
                    maxLines = Int.MAX_VALUE,
                    Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(20.dp))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                        .onGloballyPositioned { textArea = it.boundsInRoot() }
                        .verticalScroll(scroll)
                        .padding(16.dp),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            message.question?.let { Answers(it, scroll.takeIf { message.detail.isNotEmpty() }) }
        }
    }
}

@Composable
private fun Detail(text: String, maxLines: Int, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    if (text.isEmpty()) return
    Text(
        text,
        modifier,
        color = color,
        overflow = TextOverflow.Ellipsis,
        maxLines = maxLines,
        style = MaterialTheme.typography.bodyMedium,
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun MoodBadge(message: CardMessage) {
    val colors = MaterialTheme.colorScheme
    when (message.mood) {
        CardMessage.Mood.WORKING -> ContainedLoadingIndicator(Modifier.size(44.dp))
        CardMessage.Mood.ASKING -> Badge(
            if (message.question?.wantsText == true) R.drawable.ic_help else R.drawable.ic_front_hand,
            size = 44.dp,
            container = colors.tertiary,
            content = colors.onTertiary,
            shape = MaterialShapes.Cookie9Sided.toShape(),
        )
        CardMessage.Mood.DONE -> 
            Badge(R.drawable.ic_check, size = 44.dp, container = colors.primary, content = colors.onPrimary, shape = MaterialShapes.Cookie9Sided.toShape())
        CardMessage.Mood.FAILED -> 
            Badge(R.drawable.ic_error, size = 44.dp, container = colors.errorContainer, content = colors.onErrorContainer, shape = MaterialShapes.Cookie9Sided.toShape())
    }
}

@Composable
private fun StopButton(onStop: () -> Unit) {
    Button(
        onClick = onStop,
        shapes = ButtonDefaults.shapes(),
        colors = ButtonDefaults.buttonColors(
            containerColor = MaterialTheme.colorScheme.errorContainer,
            contentColor = MaterialTheme.colorScheme.onErrorContainer,
        ),
    ) { Text(stringResource(R.string.stop)) }
}

@Composable
private fun ColumnScope.Answers(question: CardMessage.Question, scroll: ScrollState?) {
    val scope = rememberCoroutineScope()
    // The owner can say yes only once all of what they say yes to has been on the card.
    val unread = question.no != null && scroll?.canScrollForward == true
    val shownAt = remember(question, unread) { SystemClock.uptimeMillis() }
    val answer = remember(question) { TextFieldState() }
    if (question.wantsText) {
        val focus = remember(question) { FocusRequester() }
        TextField(
            state = answer,
            modifier = Modifier.fillMaxWidth().focusRequester(focus),
            placeholder = { Text(stringResource(R.string.answer_hint)) },
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            lineLimits = TextFieldLineLimits.MultiLine(maxHeightInLines = 4),
            shape = TextFieldDefaults.roundedShape,
            colors = TextFieldDefaults.colors(
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
            ),
        )
        LaunchedEffect(question) { focus.requestFocus() }
    }
    val quiet = ButtonDefaults.buttonColors(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.colorScheme.onSurface)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val reply = { accepted: Boolean ->
            // A tap that was meant for the app underneath, or for "More", is not an answer.
            val tooSoon = accepted && question.no != null && SystemClock.uptimeMillis() - shownAt < REACTION_MS
            if (!tooSoon) question.onReply(accepted, answer.text.trim().toString())
        }
        if (question.no != null) {
            AnswerButton(question.no, quiet, Modifier.weight(1f)) { reply(false) }
        }
        if (unread) {
            AnswerButton(stringResource(R.string.more), ButtonDefaults.buttonColors(), Modifier.weight(1f)) {
                scope.launch { scroll?.animateScrollBy(scroll.viewportSize * 0.8f) }
            }
        } else {
            AnswerButton(question.yes, ButtonDefaults.buttonColors(), Modifier.weight(1f)) { reply(true) }
        }
    }
}

private const val REACTION_MS = 600

/** Answers are for a person: other apps' accessibility services can't see or press these on Android 14 and later. */
@Composable
private fun AnswerButton(text: String, colors: ButtonColors, modifier: Modifier, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        shapes = ButtonDefaults.shapes(),
        modifier = modifier.heightIn(min = 56.dp).semantics { isSensitiveData = true },
        colors = colors,
    ) { Text(text) }
}
