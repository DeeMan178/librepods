package me.kavishdevar.librepods.wear.aap

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

private const val TAG = "WearAAP"

/** PSM канала AAP у AirPods и их копий. */
private const val AAP_PSM = 0x1001

/** Заголовок пакета AAP — ровно один на пакет. */
private val HEADER = byteArrayOf(0x04, 0x00, 0x04, 0x00)

/** Режимы шумоподавления (значение команды 0x0D). */
object NoiseMode {
    const val OFF = 0x01
    const val ANC = 0x02
    const val TRANSPARENCY = 0x03
    const val ADAPTIVE = 0x04
}

/** Команда «режим шумоподавления». */
private const val CMD_LISTENING_MODE = 0x0D

/** Команда «ANC с одним наушником». */
private const val CMD_ONE_BUD_ANC = 0x1B

/** Команда «разрешить режим Выкл» (иначе наушники пищат и не переключаются). */
private const val CMD_ALLOW_OFF = 0x34

private const val VALUE_ON = 0x01

/** Состояние наушников. */
data class PodsState(
    val name: String,
    val leftBattery: Int,
    val rightBattery: Int,
    val caseBattery: Int,
    val mode: Int,
    val connected: Boolean
)

private fun BluetoothDevice.looksLikePods(): Boolean {
    val n = (name ?: "").lowercase()
    return n.contains("airpod") || n.contains("buds") || n.contains("pods")
}

/**
 * Устройства, реально подключённые как аудио (A2DP).
 * Если наушники подключены к телефону, а не к часам, L2CAP не откроется.
 */
private fun connectedAudioAddresses(context: Context, adapter: BluetoothAdapter): Set<String> {
    val result = mutableSetOf<String>()
    val latch = CountDownLatch(1)
    try {
        adapter.getProfileProxy(context, object : BluetoothProfile.ServiceListener {
            override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
                try {
                    proxy?.connectedDevices?.forEach { result.add(it.address) }
                } catch (_: Throwable) {
                }
                latch.countDown()
            }

            override fun onServiceDisconnected(profile: Int) {
                latch.countDown()
            }
        }, BluetoothProfile.A2DP)
        latch.await(1200, TimeUnit.MILLISECONDS)
    } catch (t: Throwable) {
        Log.w(TAG, "не удалось узнать подключённые аудиоустройства: ${t.message}")
    }
    return result
}

/**
 * Выбираем наушники: сначала среди подключённых по аудио, потом среди сопряжённых.
 */
private fun findPodsDevice(context: Context, adapter: BluetoothAdapter): BluetoothDevice? {
    val bonded = try {
        adapter.bondedDevices?.toList().orEmpty()
    } catch (e: SecurityException) {
        emptyList()
    }
    if (bonded.isEmpty()) return null

    val connected = connectedAudioAddresses(context, adapter)
    val named = bonded.filter { it.looksLikePods() }
    val candidates = if (named.isNotEmpty()) named else bonded

    return candidates.firstOrNull { it.address in connected }
        ?: candidates.firstOrNull()
}

/**
 * Классический L2CAP-сокет на скрытом конструкторе BluetoothSocket.
 * Ограничение на скрытые API снимает libwear_anc_hook.so при загрузке процесса.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
private fun openAapSocket(device: BluetoothDevice): BluetoothSocket? {
    val type = 3 // TYPE_L2CAP (классический)
    val uuid = ParcelUuid(UUID.fromString("00000000-0000-0000-0000-000000000000"))

    val specs = listOf(
        arrayOf(device, type, true, true, AAP_PSM, uuid),
        arrayOf(type, 1, true, true, device, AAP_PSM, uuid),
        arrayOf(type, true, true, device, AAP_PSM, uuid),
    )

    for (spec in specs) {
        try {
            val types = spec.map { it::class.javaPrimitiveType ?: it::class.java }.toTypedArray()
            val ctor = BluetoothSocket::class.java.getDeclaredConstructor(*types)
            ctor.isAccessible = true
            return ctor.newInstance(*spec) as BluetoothSocket
        } catch (t: Throwable) {
            Log.d(TAG, "конструктор не подошёл: ${t.message}")
        }
    }
    return null
}

/**
 * Пакет управления: 04 00 04 00 | 09 00 <id> <значение> 00 00 00
 * Заголовок ровно один — двойной заголовок ломает связь с наушниками.
 */
private fun controlPacket(id: Int, value: Int): ByteArray = HEADER + byteArrayOf(
    0x09, 0x00,
    id.toByte(),
    value.toByte(),
    0x00, 0x00, 0x00
)

/** Пакет данных: 04 00 04 00 | <opcode> 00 <данные...> */
private fun dataPacket(payload: ByteArray): ByteArray = HEADER + payload

private fun handshakePacket(): ByteArray = byteArrayOf(
    0x00, 0x00, 0x04, 0x00, 0x01, 0x00, 0x02, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
)

private fun notificationRequestPacket(): ByteArray = dataPacket(
    byteArrayOf(0x0F, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
)

private fun ByteArray.hex(): String = joinToString(" ") { "%02X".format(it) }

private fun friendlyError(t: Throwable): String {
    val m = t.message ?: ""
    return when {
        m.contains("ACL", true) ->
            "Наушники не подключены к часам.\nОтключите их от телефона и подключите\nв Bluetooth часов."
        m.contains("Broken pipe", true) || m.contains("socket", true) ->
            "Связь прервалась.\nПопробуйте ещё раз."
        else -> "Ошибка: $m"
    }
}

/**
 * Один сеанс связи с наушниками.
 *
 * Порядок важен: сначала команда режима (так работала первая версия),
 * и только потом — рукопожатие и запрос заряда. Если заряд прочитать
 * не удалось, режим всё равно уже применён.
 */
fun withPods(
    context: Context,
    setMode: Int? = null,
    readMs: Long = 900,
    onState: (PodsState) -> Unit,
    onError: (String) -> Unit
) {
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    val adapter: BluetoothAdapter? = manager?.adapter
    if (adapter == null || !adapter.isEnabled) {
        onError("Bluetooth выключен")
        return
    }

    val device = findPodsDevice(context, adapter)
    if (device == null) {
        onError("Наушники не найдены.\nПодключите их в Bluetooth часов.")
        return
    }
    Log.i(TAG, "устройство: ${device.name} ${device.address}")

    // Пробуем подключиться несколько раз: ACL-соединение иногда поднимается не сразу.
    var socket: BluetoothSocket? = null
    var lastError: Throwable? = null
    for (attempt in 0 until 3) {
        val s = openAapSocket(device)
        if (s == null) {
            onError("Стек часов не поддерживает L2CAP.")
            return
        }
        try {
            s.connect()
            socket = s
            Log.i(TAG, "подключено с попытки ${attempt + 1}")
            break
        } catch (t: Throwable) {
            Log.w(TAG, "попытка ${attempt + 1} не удалась: ${t.message}")
            lastError = t
            try {
                s.close()
            } catch (_: Throwable) {
            }
            Thread.sleep(350)
        }
    }

    val sock = socket
    if (sock == null) {
        onError(friendlyError(lastError ?: IOException("ACL connection failed")))
        return
    }

    try {
        val out = sock.outputStream
        val input = sock.inputStream

        fun send(bytes: ByteArray) {
            out.write(bytes)
            out.flush()
            Log.d(TAG, "-> ${bytes.hex()}")
        }

        // 1. Команды режима — сразу после подключения, как в рабочей версии.
        if (setMode != null) {
            if (setMode == NoiseMode.OFF) {
                // Разрешаем режим «Выкл», иначе наушники его не принимают.
                try {
                    send(controlPacket(CMD_ALLOW_OFF, VALUE_ON))
                    Thread.sleep(80)
                } catch (_: Throwable) {
                }
            }
            // Разрешаем шумодав с одним наушником.
            send(controlPacket(CMD_ONE_BUD_ANC, VALUE_ON))
            Thread.sleep(80)
            // Переключаем режим.
            send(controlPacket(CMD_LISTENING_MODE, setMode))
            Thread.sleep(120)
        }

        // 2. Рукопожатие и запрос данных — только ради заряда, ошибки не критичны.
        var left = -1
        var right = -1
        var caseBattery = -1
        var mode = setMode ?: -1
        try {
            send(handshakePacket())
            Thread.sleep(120)
            send(notificationRequestPacket())

            val deadline = System.currentTimeMillis() + readMs
            val buffer = ByteArray(1024)
            while (System.currentTimeMillis() < deadline) {
                val available = try {
                    input.available()
                } catch (t: Throwable) {
                    0
                }
                if (available <= 0) {
                    Thread.sleep(50)
                    continue
                }
                val read = try {
                    input.read(buffer)
                } catch (t: Throwable) {
                    -1
                }
                if (read <= 0) break
                val packet = buffer.copyOfRange(0, read)
                Log.d(TAG, "<- ${packet.hex()}")

                var offset = 0
                while (offset + 7 <= packet.size) {
                    if (packet[offset] != 0x04.toByte() ||
                        packet[offset + 2] != 0x04.toByte()
                    ) {
                        offset++
                        continue
                    }
                    val bodyLen = packet[offset + 4].toInt() and 0xFF
                    val total = 4 + bodyLen
                    if (offset + total > packet.size) break
                    val body = packet.copyOfRange(offset, offset + total)
                    val opcode = body[4].toInt() and 0xFF

                    if (opcode == 0x04 && body.size >= 21) {
                        left = body[7].toInt() and 0xFF
                        right = body[12].toInt() and 0xFF
                        caseBattery = body[17].toInt() and 0xFF
                    }
                    if (opcode == 0x09 && body.size >= 9) {
                        val id = body[6].toInt() and 0xFF
                        if (id == CMD_LISTENING_MODE) mode = body[7].toInt() and 0xFF
                    }
                    offset += total
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "заряд прочитать не удалось: ${t.message}")
        }

        onState(
            PodsState(
                name = device.name ?: "Наушники",
                leftBattery = left,
                rightBattery = right,
                caseBattery = caseBattery,
                mode = mode,
                connected = true
            )
        )
    } catch (t: Throwable) {
        Log.e(TAG, "ошибка связи", t)
        onError(friendlyError(t))
    } finally {
        try {
            sock.close()
        } catch (_: Throwable) {
        }
    }
}
