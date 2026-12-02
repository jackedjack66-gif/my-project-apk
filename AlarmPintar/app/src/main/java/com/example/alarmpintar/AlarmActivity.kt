package com.example.alarmpintar

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

class AlarmActivity : ComponentActivity() {

    private val stopped = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { finish() }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        ContextCompat.registerReceiver(
            this, stopped, IntentFilter(AlarmService.ACTION_STOPPED),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        val alarm = AlarmStore.get(this, intent.getIntExtra(EXTRA_ID, -1))
        if (alarm == null) { finish(); return }
        setContent {
            AppTheme {
                AlarmScreen(alarm) {
                    AlarmService.stop(this)
                    finish()
                }
            }
        }
    }

    override fun onDestroy() {
        unregisterReceiver(stopped)
        super.onDestroy()
    }

    companion object {
        fun intent(ctx: Context, id: Int) =
            Intent(ctx, AlarmActivity::class.java)
                .putExtra(EXTRA_ID, id)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}

@Composable
fun AlarmScreen(alarm: Alarm, onDone: () -> Unit) {
    BackHandler { } // tombol back tidak mematikan alarm
    val ctx = LocalContext.current

    var index by rememberSaveable { mutableIntStateOf(0) }
    var attempt by rememberSaveable { mutableIntStateOf(0) }
    var error by remember { mutableStateOf(false) }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Text("%02d:%02d".format(alarm.hour, alarm.minute), style = MaterialTheme.typography.displayLarge)
            if (alarm.label.isNotBlank()) Text(alarm.label, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(32.dp))

            if (alarm.steps.isEmpty()) {
                Button(onClick = onDone) { Text("Matikan alarm") }
            } else {
                val step = alarm.steps[index]
                // Jika "acak soal jika salah" mati, soal tidak diganti saat salah
                val reroll = if (alarm.shuffleOnWrong) attempt else 0
                val ai = remember(index, reroll) {
                    if (step.type == StepType.AI) QuestionBank.pop(ctx) else null
                }
                val math = remember(index, reroll) {
                    when {
                        step.type == StepType.MATH -> MathGen.generate(step.difficulty)
                        // simpanan AI kosong -> diganti soal matematika supaya alarm tidak macet
                        step.type == StepType.AI && ai == null -> MathGen.generate(Difficulty.MEDIUM)
                        else -> null
                    }
                }
                var input by rememberSaveable(index, attempt) { mutableStateOf("") }

                fun next() {
                    error = false
                    if (index + 1 >= alarm.steps.size) onDone() else index++
                }
                fun wrong() {
                    error = true
                    attempt++
                }

                Text("Langkah ${index + 1} dari ${alarm.steps.size}", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(12.dp))

                if (ai != null) {
                    Text(ai.question, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(16.dp))
                    ai.options.forEachIndexed { i, opt ->
                        OutlinedButton(
                            onClick = { if (i == ai.correct) next() else wrong() },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(opt) }
                        Spacer(Modifier.height(8.dp))
                    }
                    if (error) Text("Salah, coba lagi", color = MaterialTheme.colorScheme.error)
                } else {
                    Text(
                        math?.let { "${it.text} = ?" } ?: step.question,
                        style = MaterialTheme.typography.headlineMedium
                    )
                    Spacer(Modifier.height(16.dp))
                    OutlinedTextField(
                        value = input,
                        onValueChange = { input = it; error = false },
                        singleLine = true,
                        isError = error,
                        modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = when {
                                math != null -> KeyboardType.Number
                                step.type == StepType.PASSWORD -> KeyboardType.Password
                                else -> KeyboardType.Text
                            }
                        ),
                        visualTransformation =
                            if (step.type == StepType.PASSWORD) PasswordVisualTransformation()
                            else VisualTransformation.None
                    )
                    if (error) Text("Salah, coba lagi", color = MaterialTheme.colorScheme.error)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = {
                        val ok = when {
                            math != null -> input.trim() == math.answer.toString()
                            step.type == StepType.PASSWORD -> input == step.answer
                            else -> input.trim().equals(step.answer.trim(), ignoreCase = true)
                        }
                        if (ok) next() else wrong()
                    }) { Text("Jawab") }
                }
            }
        }
    }
}
