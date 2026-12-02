package me.kavishdevar.librepods.wear.aap

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.ParcelUuid
import android.util.Log
import java.util.UUID

private const val TAG = "WearAAP"

/** PSM канала AAP у AirPods и их копий. */
private const val AAP_PSM = 0x1001

/** Заголовок всех пакетов AAP. */
private val HEADER = byteArrayOf(0x04, 0x00, 0x04, 0x00)

/** Режимы шумоподавления (значение для команды 0x0D). */
object NoiseMode {
    const val OFF = 0x01
    const val ANC = 0x02
    const val TRANSPARENCY = 0x03
    const val ADAPTIVE = 0x04
}

/** Идентификатор команды «режим шумоподавления». */
private const val CMD_LISTENING_MODE = 0x0D

/** Идентификатор команды «ANC с одним наушником». */
private const val CMD_ONE_BUD_ANC = 0x1B

private const val VALUE_ON = 0x01

/** Состояние наушников, прочитанное по AAP. */
data class PodsState(
    val name: String,
    val leftBattery: Int,
    val rightBattery: Int,
    val caseBattery: Int,
    val mode: Int,
    val connected: Boolean
)

/**
 * Наушники ищем по имени: «AirPods», «Buds4 Pro», «AirPods Pro 2» и т.п.
 * Копии на Airoha представляются по-разному, поэтому фильтр широкий:
 * имя из известных серий либо просто наличие сопряжённого аудиоустройства.
 */
private fun BluetoothDevice.looksLikePods(): Boolean {
    val n = (name ?: "").lowercase()
    return n.contains("airpod") || n.contains("buds") || n.contains("pods")
}

/**
 * Классический L2CAP-сокет на скрытом конструкторе BluetoothSocket.
 * Публичный createL2capChannel умеет только LE CoC и для PSM 0x1001 не годится.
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

/** Пакет данных AAP: заголовок + 04 00 04 00 <opcode> 00 <данные...> */
private fun dataPacket(payload: ByteArray): ByteArray = HEADER + HEADER + payload

/** Команда управления: 04 00 04 00 09 00 <id> <значение> 00 00 00 */
private fun controlPacket(id: Int, value: Int): ByteArray = dataPacket(
    byteArrayOf(
        0x09, 0x00,
        id.toByte(),
        value.toByte(),
        0x00, 0x00, 0x00
    )
)

/** Рукопожатие — открывает канал AAP. */
private fun handshakePacket(): ByteArray = byteArrayOf(
    0x00, 0x00, 0x04, 0x00, 0x01, 0x00, 0x02, 0x00,
    0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
)

/** Запрос уведомлений: после него наушники начинают присылать заряд, режим и т.д. */
private fun notificationRequestPacket(): ByteArray = dataPacket(
    byteArrayOf(0x0F, 0x00, 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())
)

private fun ByteArray.hex(): String = joinToString(" ") { "%02X".format(it) }

/**
 * Один сеанс связи с наушниками.
 *
 * Открывает канал, делает рукопожатие, читает заряд и текущий режим,
 * затем отправляет нужные команды (если заданы) и при необходимости
 * продолжает слушать уведомления [listenMs] миллисекунд.
 *
 * Все операции — блокирующие, вызывать из фонового потока.
 */
fun withPods(
    context: Context,
    setMode: Int? = null,
    listenMs: Long = 1500,
    onPodsFound: (BluetoothDevice) -> Unit = {},
    onState: (PodsState) -> Unit,
    onError: (String) -> Unit
) {
    val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    val adapter: BluetoothAdapter? = manager?.adapter
    if (adapter == null || !adapter.isEnabled) {
        onError("Bluetooth выключен")
        return
    }

    val device = try {
        val bonded = adapter.bondedDevices?.toList().orEmpty()
        bonded.firstOrNull { it.looksLikePods() } ?: bonded.firstOrNull()
    } catch (e: SecurityException) {
        null
    }

    if (device == null) {
        onError("Наушники не найдены.\nПодключите их в Bluetooth часов.")
        return
    }
    onPodsFound(device)

    val socket = openAapSocket(device)
    if (socket == null) {
        onError("Не удалось открыть канал AAP.\nСтек часов не поддерживает L2CAP.")
        return
    }

    try {
        socket.connect()

        var left = -1
        var right = -1
        var case = -1
        var mode = -1

        val out = socket.outputStream
        val input = socket.inputStream

        fun send(bytes: ByteArray) {
            out.write(bytes)
            out.flush()
            Log.d(TAG, "-> ${bytes.hex()}")
        }

        // Рукопожатие (дважды, как делает LibrePods — для надёжности).
        send(handshakePacket())
        Thread.sleep(150)
        send(handshakePacket())
        Thread.sleep(150)
        send(notificationRequestPacket())
        Thread.sleep(150)

        // Применяем команды режимов, если запрошено.
        if (setMode != null) {
            send(controlPacket(CMD_ONE_BUD_ANC, VALUE_ON))
            Thread.sleep(100)
            send(controlPacket(CMD_LISTENING_MODE, setMode))
            mode = setMode
        } else {
            // Просим текущий режим: наушники пришлют его в уведомлении.
            send(notificationRequestPacket())
        }

        // Читаем входящие уведомления.
        val deadline = System.currentTimeMillis() + listenMs
        val buffer = ByteArray(1024)
        while (System.currentTimeMillis() < deadline) {
            val available = try {
                input.available()
            } catch (t: Throwable) {
                0
            }
            if (available > 0) {
                val read = try {
                    input.read(buffer)
                } catch (t: Throwable) {
                    -1
                }
                if (read <= 0) break
                val packet = buffer.copyOfRange(0, read)
                Log.d(TAG, "<- ${packet.hex()}")

                // Пакеты могут прийти пачкой — разбираем по 4-байтовому заголовку.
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
                        // Заряд: уровни в байтах 7 / 12 / 17.
                        left = body[7].toInt() and 0xFF
                        right = body[12].toInt() and 0xFF
                        case = body[17].toInt() and 0xFF
                    }
                    if (opcode == 0x09 && body.size >= 9) {
                        val id = body[6].toInt() and 0xFF
                        if (id == CMD_LISTENING_MODE) mode = body[7].toInt() and 0xFF
                    }
                    offset += total
                }
            } else {
                Thread.sleep(60)
            }
        }

        onState(
            PodsState(
                name = device.name ?: "Наушники",
                leftBattery = left,
                rightBattery = right,
                caseBattery = case,
                mode = mode,
                connected = true
            )
        )
    } catch (t: Throwable) {
        Log.e(TAG, "ошибка связи", t)
        onError("Ошибка: ${t.message}")
    } finally {
        try {
            socket.close()
        } catch (_: Throwable) {
        }
    }
}
