package com.vector.agent

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.viewModels
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import java.io.ByteArrayOutputStream
import kotlin.concurrent.thread
import kotlin.random.Random

class SettingsActivity : ComponentActivity() {
    private val model by viewModels<SettingsModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE) // The API key is typed here.
        showScreen { SettingsScreen(model, onBack = ::finish) }
    }

    override fun onPause() {
        model.save()
        super.onPause()
    }
}

/** What is being edited. It outlives a rotation, but the API key never reaches the state Android saves for the app. */
class SettingsModel(app: Application) : AndroidViewModel(app) {
    enum class TestState { RUNNING, PASSED, FAILED }

    class Test(val inputs: List<String?>, val state: TestState, val message: String)

    private val settings = Settings(app)
    val url = TextFieldState(settings.apiUrl)
    private var savedKey = settings.apiKey
    val key = TextFieldState(savedKey)
    val name = TextFieldState(settings.model)
    var format by mutableStateOf(settings.format)
    var coords by mutableStateOf(settings.coords)
    var maxSteps by mutableIntStateOf(settings.maxSteps)
    var confirmRisky by mutableStateOf(settings.confirmRisky)

    private var lastTest by mutableStateOf<Test?>(null)

    /** Null again once anything it tested has been edited. */
    val test: Test? get() = lastTest?.takeIf { it.inputs == inputs() }

    val endpoint: Endpoint? get() = Endpoint.resolve(url.text.toString(), format)

    private fun inputs() = listOf(url.text.toString(), key.text.toString(), name.text.toString(), format?.name)

    fun save() {
        settings.apiUrl = url.text.toString()
        // If the phone's keystore failed to give the key, the field is empty, and saving that would lose the key for good.
        val newKey = key.text.toString()
        if (newKey != savedKey) settings.apiKey = newKey
        savedKey = newKey
        settings.model = name.text.toString()
        settings.format = format
        settings.coords = coords
        settings.maxSteps = maxSteps
        settings.confirmRisky = confirmRisky
        AgentService.instance?.settingsChanged()
    }

    /** Asks the model to read a random number from a picture, which proves the key works and that it can see. */
    fun testConnection() {
        save()
        val app = getApplication<Application>()
        val inputs = inputs()
        val config = settings.config()
        if (config == null) {
            val problem = when {
                url.text.isBlank() || name.text.isBlank() -> R.string.test_incomplete
                endpoint?.exposed == true -> R.string.url_exposed
                else -> R.string.url_invalid
            }
            lastTest = Test(inputs, TestState.FAILED, app.getString(problem))
            return
        }
        val running = Test(inputs, TestState.RUNNING, app.getString(R.string.test_running))
        lastTest = running
        val number = Random.nextInt(1_000, 10_000).toString()
        thread {
            val result = try {
                val reply = VlmClient(config).complete(
                    "You read text in images.",
                    "Which number is in this image? Reply with the digits only.",
                    picture(number),
                )
                if (number in reply.filter { it.isDigit() }) Test(inputs, TestState.PASSED, app.getString(R.string.test_ok))
                else Test(inputs, TestState.FAILED, app.getString(R.string.test_blind, reply.trim().take(120)))
            } catch (e: Exception) {
                Test(inputs, TestState.FAILED, e.message ?: e.javaClass.simpleName)
            }
            app.mainExecutor.execute { if (lastTest === running) lastTest = result }
        }
    }

    private fun picture(text: String): ByteArray {
        val bitmap = Bitmap.createBitmap(560, 280, Bitmap.Config.ARGB_8888)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = 140f
            textAlign = Paint.Align.CENTER
        }
        Canvas(bitmap).apply {
            drawColor(Color.WHITE)
            drawText(text, 280f, 190f, paint)
        }
        return ByteArrayOutputStream().apply { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, this) }.toByteArray()
    }
}
