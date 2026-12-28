package com.vector.agent

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings as SystemSettings
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MainActivity : ComponentActivity() {
    private var config: Config? = null
    private var agreed = false
    private var state by mutableStateOf(HomeState())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val actions = HomeActions(
            openSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
            review = { startActivity(Intent(this, ConsentActivity::class.java)) },
            openAccessibility = { startActivity(Intent(SystemSettings.ACTION_ACCESSIBILITY_SETTINGS)) },
            openAppInfo = {
                val app = Uri.fromParts("package", packageName, null)
                startActivity(Intent(SystemSettings.ACTION_APPLICATION_DETAILS_SETTINGS, app))
            },
            turnOff = ::turnOff,
            start = ::start,
            stop = { AgentService.instance?.stopTask() },
        )
        showScreen { HomeScreen(state, actions) }
    }

    override fun onResume() {
        super.onResume()
        val settings = Settings(this)
        config = settings.config()
        agreed = config?.let(settings::hasAgreed) == true
        RunLog.onChange = ::refresh
        refresh()
        AgentService.instance?.overlay?.dismissResult() // This page shows the result too, and the card would cover part of it.
    }

    override fun onPause() {
        RunLog.onChange = null
        super.onPause()
    }

    /** Turning it back on starts from the explanation again. */
    private fun turnOff() {
        AgentService.instance?.turnOff()
        Settings(this).agreedHost = ""
        agreed = false
        refresh()
    }

    private fun start(task: String) {
        val service = AgentService.instance ?: return
        val config = config ?: return
        if (RunLog.state != RunLog.State.RUNNING && task.isNotEmpty()) service.startTask(config, task)
    }

    private fun refresh() {
        state = HomeState(
            host = config?.endpoint?.host,
            model = config?.model.orEmpty(),
            agreed = agreed,
            hasControl = AgentService.instance != null,
            run = RunLog.state,
            task = RunLog.task,
            summary = RunLog.summary,
            steps = RunLog.entries.toList(),
            earlierSteps = RunLog.dropped,
        )
    }
}
