package me.kavishdevar.librepods.wear

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.kavishdevar.librepods.wear.aap.NoiseMode
import me.kavishdevar.librepods.wear.aap.PodsState
import me.kavishdevar.librepods.wear.aap.withPods

class MainActivity : ComponentActivity() {

    init {
        // Снимает запрет на скрытые API (нужен для L2CAP-канала к наушникам).
        System.loadLibrary("wear_anc_hook")
    }

    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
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
                AncScreen(permissionsGranted = granted)
            }
        }
    }
}

/** Цвет заряда: зелёный >50, жёлтый 20..49, красный <20. */
private fun batteryColor(level: Int): Color = when {
    level > 50 -> Color(0xFF4CAF50)
    level >= 20 -> Color(0xFFFFC107)
    else -> Color(0xFFF44336)
}

/**
 * Маленькая «таблетка» с названием наушника и процентом.
 * Цветной — заряд. Никаких прокруток: всё влезает в один экран.
 */
@Composable
private fun BatteryChip(label: String, level: Int) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            color = Color(0xFF9E9E9E),
            fontSize = 9.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = if (level < 0) "—" else "$level%",
            color = batteryColor(level),
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold
        )
    }
}

/**
 * Круглая кнопка режима. Выбранный режим — залитый, остальные — контурные.
 */
@Composable
private fun ModeButton(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(46.dp),
        colors = ButtonDefaults.buttonColors(
            backgroundColor = if (selected) Color(0xFF2E7D32) else Color(0xFF1E1E1E),
            contentColor = if (selected) Color.White else Color(0xFFBDBDBD)
        ),
        contentPadding = PaddingValues(0.dp)
    ) {
        Text(
            text = label,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

@Composable
private fun AncScreen(permissionsGranted: Boolean) {
    var state by remember { mutableStateOf<PodsState?>(null) }
    var status by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf(NoiseMode.ANC) }

    val context = LocalContext.current
    val scope = remember { CoroutineScope(Dispatchers.Main) }

    fun refresh(applyMode: Int?) {
        if (busy) return
        busy = true
        status = if (applyMode == null) "Читаю..." else "Применяю..."
        scope.launch {
            var error: String? = null
            withContext(Dispatchers.IO) {
                withPods(
                    context = context,
                    setMode = applyMode,
                    listenMs = 1200,
                    onState = { state = it },
                    onError = { error = it }
                )
            }
            status = error ?: ""
            busy = false
        }
    }

    // При открытии сразу читаем заряд и текущий режим.
    LaunchedEffect(Unit) {
        if (permissionsGranted) refresh(null)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly
    ) {
        // Название наушников и заряд.
        Text(
            text = state?.name ?: "Наушники",
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            textAlign = TextAlign.Center
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            BatteryChip("L", state?.leftBattery ?: -1)
            BatteryChip("R", state?.rightBattery ?: -1)
            BatteryChip("Кейс", state?.caseBattery ?: -1)
        }

        // Текущий режим — виден всегда.
        Text(
            text = when (state?.mode) {
                NoiseMode.ANC -> "Шумодав"
                NoiseMode.TRANSPARENCY -> "Прозрачность"
                NoiseMode.ADAPTIVE -> "Адаптивный"
                NoiseMode.OFF -> "Выкл"
                else -> if (selected == NoiseMode.ANC) "Шумодав" else "—"
            },
            color = Color(0xFF4CAF50),
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )

        // Три режима в один ряд.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            ModeButton("ШУМ", selected == NoiseMode.ANC, permissionsGranted && !busy) {
                selected = NoiseMode.ANC
                refresh(NoiseMode.ANC)
            }
            ModeButton("ПРОЗР", selected == NoiseMode.TRANSPARENCY, permissionsGranted && !busy) {
                selected = NoiseMode.TRANSPARENCY
                refresh(NoiseMode.TRANSPARENCY)
            }
            ModeButton("АДАПТ", selected == NoiseMode.ADAPTIVE, permissionsGranted && !busy) {
                selected = NoiseMode.ADAPTIVE
                refresh(NoiseMode.ADAPTIVE)
            }
        }

        // Строка состояния/обновления.
        Text(
            text = when {
                !permissionsGranted -> "Нужны права Bluetooth"
                status.isNotEmpty() -> status
                busy -> "…"
                else -> "Обновить"
            },
            color = Color(0xFF757575),
            fontSize = 9.sp,
            textAlign = TextAlign.Center,
            maxLines = 2,
            modifier = Modifier.padding(top = 2.dp)
        )
    }
}
