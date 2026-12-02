package me.kavishdevar.librepods.wear

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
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
    level < 0 -> Color(0xFF616161)
    level > 50 -> Color(0xFF4CAF50)
    level >= 20 -> Color(0xFFFFC107)
    else -> Color(0xFFF44336)
}

private fun modeTitle(mode: Int): String = when (mode) {
    NoiseMode.OFF -> "Выключено"
    NoiseMode.ANC -> "Шумоподавление"
    NoiseMode.TRANSPARENCY -> "Прозрачность"
    NoiseMode.ADAPTIVE -> "Адаптивный"
    else -> "—"
}

/** Иконка режима, нарисованная кодом (без внешних файлов). */
@Composable
private fun ModeIcon(kind: Int, tint: Color) {
    // 0 — выкл, 1 — прозрачность, 2 — шумодав, 3 — адаптивный
    androidx.compose.foundation.Canvas(modifier = Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val cx = w / 2f
        val cy = h / 2f
        val r = w * 0.22f
        val stroke = w * 0.075f

        // голова
        drawCircle(
            color = tint,
            radius = r,
            center = androidx.compose.ui.geometry.Offset(cx, cy),
            style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke)
        )

        when (kind) {
            0 -> {
                // перечёркнуто
                drawLine(
                    color = tint,
                    start = androidx.compose.ui.geometry.Offset(w * 0.15f, h * 0.85f),
                    end = androidx.compose.ui.geometry.Offset(w * 0.85f, h * 0.15f),
                    strokeWidth = stroke
                )
            }
            2 -> {
                // волны шумодава
                drawCircle(
                    color = tint, radius = r * 1.8f,
                    center = androidx.compose.ui.geometry.Offset(cx, cy),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke * 0.8f)
                )
            }
            3 -> {
                // звёздочка адаптива
                drawLine(
                    color = tint,
                    start = androidx.compose.ui.geometry.Offset(w * 0.72f, h * 0.2f),
                    end = androidx.compose.ui.geometry.Offset(w * 0.72f, h * 0.42f),
                    strokeWidth = stroke
                )
                drawLine(
                    color = tint,
                    start = androidx.compose.ui.geometry.Offset(w * 0.61f, h * 0.31f),
                    end = androidx.compose.ui.geometry.Offset(w * 0.83f, h * 0.31f),
                    strokeWidth = stroke
                )
            }
        }
    }
}

/**
 * Кнопка режима: иконка сверху, подпись снизу.
 * Выбранная — синяя, как в системном меню Samsung.
 */
@Composable
private fun ModeButton(
    kind: Int,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val bg = if (selected) Color(0xFF1E88E5) else Color(0xFF2A2A2A)
    val fg = if (selected) Color.White else Color(0xFFBDBDBD)

    Column(
        modifier = Modifier
            .width(60.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 6.dp, horizontal = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        androidx.compose.foundation.layout.Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(50))
                .background(if (selected) Color(0xFF42A5F5) else Color(0xFF333333)),
            contentAlignment = Alignment.Center
        ) {
            ModeIcon(kind, fg)
        }
        Text(
            text = label,
            color = fg,
            fontSize = 8.sp,
            lineHeight = 9.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            maxLines = 2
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
        status = if (applyMode == null) "Читаю…" else ""
        scope.launch {
            var error: String? = null
            withContext(Dispatchers.IO) {
                withPods(
                    context = context,
                    setMode = applyMode,
                    readMs = 900,
                    onState = { state = it },
                    onError = { error = it }
                )
            }
            status = error ?: ""
            busy = false
        }
    }

    LaunchedEffect(Unit) {
        if (permissionsGranted) refresh(null)
    }

    // Текущий режим: из наушников, иначе выбранный.
    val currentMode = state?.mode?.takeIf { it > 0 } ?: selected

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceEvenly
    ) {
        // Строка «наушники + заряд»
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = state?.name ?: "Наушники",
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1
            )
            val level = when {
                (state?.leftBattery ?: -1) >= 0 && (state?.rightBattery ?: -1) >= 0 ->
                    minOf(state!!.leftBattery, state!!.rightBattery)
                (state?.leftBattery ?: -1) >= 0 -> state!!.leftBattery
                (state?.rightBattery ?: -1) >= 0 -> state!!.rightBattery
                else -> -1
            }
            if (level >= 0) {
                Text(
                    text = "  $level%",
                    color = batteryColor(level),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        // Название текущего режима
        Text(
            text = modeTitle(currentMode),
            color = Color(0xFF4CAF50),
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1
        )

        // Четыре режима в один ряд
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            val canClick = permissionsGranted && !busy
            ModeButton(0, "Выкл", currentMode == NoiseMode.OFF, canClick) {
                if (canClick) {
                    selected = NoiseMode.OFF
                    refresh(NoiseMode.OFF)
                }
            }
            ModeButton(1, "Прозрач-\nность", currentMode == NoiseMode.TRANSPARENCY, canClick) {
                if (canClick) {
                    selected = NoiseMode.TRANSPARENCY
                    refresh(NoiseMode.TRANSPARENCY)
                }
            }
            ModeButton(2, "Шумо-\nподавление", currentMode == NoiseMode.ANC, canClick) {
                if (canClick) {
                    selected = NoiseMode.ANC
                    refresh(NoiseMode.ANC)
                }
            }
            ModeButton(3, "Адаптивный", currentMode == NoiseMode.ADAPTIVE, canClick) {
                if (canClick) {
                    selected = NoiseMode.ADAPTIVE
                    refresh(NoiseMode.ADAPTIVE)
                }
            }
        }

        // Статус / ошибка
        Text(
            text = when {
                !permissionsGranted -> "Нужны права Bluetooth"
                status.isNotEmpty() -> status
                busy -> "…"
                else -> ""
            },
            color = if (status.isNotEmpty()) Color(0xFFFF8A80) else Color(0xFF757575),
            fontSize = 8.sp,
            lineHeight = 10.sp,
            textAlign = TextAlign.Center,
            maxLines = 2
        )
    }
}
