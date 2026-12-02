package me.kavishdevar.librepods.wear

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import me.kavishdevar.librepods.wear.aap.enableAnc

class MainActivity : ComponentActivity() {

    init {
        // Снимает запрет на скрытые API (нужен для L2CAP-канала к наушникам).
        System.loadLibrary("wear_anc_hook")
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
            // После выдачи прав просто перерисуем экран.
            recreate()
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val needed = buildList {
            add(Manifest.permission.BLUETOOTH_CONNECT)
            if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.R) {
                add(Manifest.permission.BLUETOOTH)
                add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }

        val granted = needed.all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        if (!granted) permissionLauncher.launch(needed.toTypedArray())

        setContent {
            MaterialTheme {
                AncScreen(
                    permissionsGranted = granted,
                    onEnable = { callback -> enableAnc(this) { msg -> runOnUiThread { callback(msg) } } }
                )
            }
        }
    }
}

@Composable
private fun AncScreen(permissionsGranted: Boolean, onEnable: ((String) -> Unit) -> Unit) {
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }

    ScalingLazyColumn(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        item {
            Text(
                text = if (permissionsGranted) "LibrePods ANC" else "Нужны права Bluetooth",
                style = MaterialTheme.typography.title3,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 8.dp)
            )
        }

        item {
            Button(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                enabled = permissionsGranted && !busy,
                onClick = {
                    busy = true
                    status = "Подключаюсь..."
                    onEnable { msg ->
                        status = msg
                        busy = false
                    }
                }
            ) {
                Text("Включить шумодав")
            }
        }

        if (status.isNotEmpty()) {
            item {
                Text(
                    text = status,
                    style = MaterialTheme.typography.body2,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp, start = 8.dp, end = 8.dp)
                )
            }
        }
    }
}
