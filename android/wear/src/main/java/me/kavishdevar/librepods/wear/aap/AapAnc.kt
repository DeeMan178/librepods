/*
    LibrePods ANC for Wear OS
    Одна кнопка: включить шумоподавление (ANC) на наушниках,
    даже если надет только один наушник.

    Протокол — Apple Accessory Protocol (AAP) поверх L2CAP PSM 0x1001,
    тот же, что использует LibrePods. Основано на документации LibrePods (GPL-3.0).
*/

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

/** PSM канала AAP у AirPods (и их копий). */
private const val AAP_PSM = 0x1001

/** Односимвольный режим шумоподавления в команде 0x0D. */
private const val MODE_ANC = 0x02

/** Идентификатор команды "режим шумоподавления". */
private const val CMD_LISTENING_MODE = 0x0D

/** Идентификатор команды "ANC с одним наушником". */
private const val CMD_ONE_BUD_ANC = 0x1B

/** Значение "включено" для булевых команд AAP. */
private const val VALUE_ON = 0x01

/**
 * Устройство считается наушниками, если в его имени есть "airpods",
 * либо если оно уже сопряжено как аудиоустройство и подходит по имени.
 *
 * Копии на Airoha обычно представляются как "AirPods Pro 2" / "AirPods Pro (2nd gen)"
 * и т.п., поэтому фильтр по имени работает и для них.
 */
private fun BluetoothDevice.looksLikeAirPods(): Boolean {
    val n = (name ?: "").lowercase()
    return n.contains("airpods") || n.contains("airpod")
}

/**
 * Создаёт классический L2CAP-сокет на скрытом конструкторе BluetoothSocket.
 *
 * Публичный API Android (createL2capChannel) умеет только LE CoC и не подходит:
 * AAP живёт на классическом канале. Конструкторы спрятаны в blacklist,
 * поэтому сначала снимаем запрет через HiddenApiBypass (без root, только для своего процесса).
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
private fun openAapSocket(device: BluetoothDevice): BluetoothSocket? {
    try {
        HiddenApiBypass.setHiddenApiExemptions("Landroid/bluetooth/BluetoothSocket;")
    } catch (t: Throwable) {
        Log.w(TAG, "HiddenApiBypass не сработал: ${'$'}{t.message}")
    }

    val type = 3 // TYPE_L2CAP (classic)
    val uuid = ParcelUuid(UUID.fromString("00000000-0000-0000-0000-000000000000"))

    // Разные версии Android/производители — разные сигнатуры конструктора.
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
            Log.d(TAG, "конструктор не подошёл: ${'$'}{t.message}")
        }
    }
    return null
}

/** Одна команда AAP: 04 00 04 00 09 00 <id> <value> 00 00 00 */
private fun buildCommand(id: Int, value: Int): ByteArray =
    byteArrayOf(
        0x04, 0x00, 0x04, 0x00,
        0x09, 0x00,
        id.toByte(),
        value.toByte(),
        0x00, 0x00, 0x00
    )

/**
 * Находит наушники, открывает канал и отправляет две команды:
 *   1) ANC с одним наушником = вкл  (0x1B)
 *   2) режим шумоподавления = ANC  (0x0D)
 *
 * Возвращает текст результата для показа на часах.
 */
fun enableAnc(context: Context, onDone: (String) -> Unit) {
    Thread {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        val adapter: BluetoothAdapter? = manager?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onDone("Bluetooth выключен")
            return@Thread
        }

        val device = try {
            adapter.bondedDevices?.firstOrNull { it.looksLikeAirPods() }
        } catch (e: SecurityException) {
            null
        }

        if (device == null) {
            onDone("Наушники не найдены.\nСначала подключите их в настройках Bluetooth часов.")
            return@Thread
        }

        Log.i(TAG, "нашли устройство: ${'$'}{device.name} ${'$'}{device.address}")
        val socket = openAapSocket(device)
        if (socket == null) {
            onDone("Не удалось открыть канал AAP.\nBluetooth-стек часов не поддерживает L2CAP PSM 0x1001.")
            return@Thread
        }

        try {
            socket.connect()
            val out = socket.outputStream

            // 1. Разрешаем ANC при одном наушнике.
            out.write(buildCommand(CMD_ONE_BUD_ANC, VALUE_ON))
            out.flush()
            Thread.sleep(120)

            // 2. Переключаем в режим шумоподавления.
            out.write(buildCommand(CMD_LISTENING_MODE, MODE_ANC))
            out.flush()
            Thread.sleep(120)

            onDone("Шумоподавление включено\n(${'$'}{device.name})")
        } catch (t: Throwable) {
            Log.e(TAG, "ошибка", t)
            onDone("Ошибка: ${'$'}{t.message}")
        } finally {
            try {
                socket.close()
            } catch (_: Throwable) {
            }
        }
    }.start()
}
