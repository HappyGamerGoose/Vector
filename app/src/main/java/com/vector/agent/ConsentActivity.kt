package com.vector.agent

import android.content.Intent
import android.os.Bundle
import android.provider.Settings as SystemSettings
import androidx.activity.ComponentActivity
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Says what screen control does and where the screen is sent, before asking for it. Nothing runs without agreement. */
class ConsentActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings(this)
        val host = settings.config()?.endpoint?.host ?: return finish()
        showScreen {
            ConsentScreen(
                host,
                onAgree = {
                    settings.agreedHost = host
                    if (AgentService.instance == null) startActivity(Intent(SystemSettings.ACTION_ACCESSIBILITY_SETTINGS))
                    finish()
                },
                onDecline = ::finish,
            )
        }
    }
}

/** The buttons come after the text instead of floating over it, so that agreeing means having passed all of it. */
@Composable
private fun ConsentScreen(host: String, onAgree: () -> Unit, onDecline: () -> Unit) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        contentWindowInsets = barsAndCutouts,
    ) { insets ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(top = insets.calculateTopPadding())
                .verticalScroll(rememberScrollState())
                .padding(pagePadding(insets)),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Badge(
                R.drawable.ic_vector,
                Modifier.padding(top = 32.dp),
                size = 96.dp,
                container = MaterialTheme.colorScheme.primary,
                content = MaterialTheme.colorScheme.onPrimary,
            )
            Text(
                stringResource(R.string.consent_title),
                Modifier.readableWidth().padding(horizontal = 8.dp, vertical = 24.dp).semantics { heading() },
                style = MaterialTheme.typography.headlineLargeEmphasized,
            )
            Column(Modifier.readableWidth(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                Point(0, R.drawable.ic_touch_app, stringResource(R.string.consent_why_title), stringResource(R.string.consent_why))
                Point(1, R.drawable.ic_cloud_upload, stringResource(R.string.consent_sent_title), stringResource(R.string.consent_sent, host))
                Point(2, R.drawable.ic_lock, stringResource(R.string.consent_limits_title), stringResource(R.string.consent_limits))
                Point(3, R.drawable.ic_front_hand, stringResource(R.string.consent_stop_title), stringResource(R.string.consent_stop))
            }
            MainButton(
                stringResource(R.string.consent_agree),
                onClick = onAgree,
                modifier = Modifier.readableWidth().padding(top = 24.dp),
            )
            MainButton(
                stringResource(R.string.consent_decline),
                onClick = onDecline,
                modifier = Modifier.readableWidth().padding(top = 8.dp),
                colors = ButtonDefaults.filledTonalButtonColors(),
            )
        }
    }
}

@Composable
private fun Point(index: Int, @DrawableRes icon: Int, title: String, detail: String) {
    SegmentedListItem(
        shapes = rowShapes(index, 4),
        colors = rowColors(),
        modifier = Modifier.fillMaxWidth(),
        leadingContent = { Badge(icon) },
        supportingContent = { Text(detail, Modifier.padding(top = 4.dp), style = MaterialTheme.typography.bodyLarge) },
        verticalAlignment = Alignment.Top,
        content = { Text(title, style = MaterialTheme.typography.titleMediumEmphasized) },
    )
}
