package cl.inacap.luzinteligente

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.os.Handler
import android.os.Looper
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Maneja la conexión Bluetooth Serial (SPP) con el ESP32.
 * - Conecta en un hilo aparte para no congelar la pantalla.
 * - Si la conexión se pierde, reintenta sola (reconexión automática).
 * - Verifica el checksum de cada mensaje recibido.
 *
 * Los permisos de Bluetooth se piden en MainActivity antes de usar esta clase.
 */
@SuppressLint("MissingPermission")
class ConexionBluetooth(context: Context, private val listener: Listener) {

    interface Listener {
        fun onEstado(estado: Estado, detalle: String)
        fun onMensaje(contenido: String)
    }

    enum class Estado { DESCONECTADO, CONECTANDO, CONECTADO, RECONECTANDO }

    companion object {
        /** UUID estándar del perfil Serial Port Profile (SPP). */
        private val UUID_SPP: UUID = UUID.fromString("00001101-0000-1000-8000-00805F9B34FB")
        private const val ESPERA_MAXIMA_MS = 10_000L

        /** Mensaje interno que se entrega cuando llega un mensaje dañado. */
        const val MENSAJE_DANADO = "LOCAL;DANADO"
    }

    private val adaptador: BluetoothAdapter? =
        (context.applicationContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter

    private val hiloPrincipal = Handler(Looper.getMainLooper())
    private val escritor = Executors.newSingleThreadExecutor()

    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var dispositivo: BluetoothDevice? = null
    @Volatile private var generacion = 0

    fun tieneBluetooth(): Boolean = adaptador != null

    fun bluetoothActivo(): Boolean = adaptador?.isEnabled == true

    fun dispositivosEmparejados(): List<BluetoothDevice> =
        adaptador?.bondedDevices?.toList() ?: emptyList()

    fun conectar(device: BluetoothDevice) {
        desconectar(avisar = false)
        dispositivo = device
        val miGeneracion = ++generacion
        Thread({ bucleConexion(miGeneracion) }, "conexion-bt").apply {
            isDaemon = true
            start()
        }
    }

    fun desconectar(avisar: Boolean = true) {
        generacion++
        cerrarSocketActual()
        if (avisar) notificar(generacion, Estado.DESCONECTADO, "")
    }

    /** Envía un mensaje al ESP32 (se le agrega el checksum). */
    fun enviar(contenido: String): Boolean {
        val s = socket ?: return false
        if (!s.isConnected) return false
        val bytes = (Protocolo.armar(contenido) + "\n").toByteArray(Charsets.UTF_8)
        escritor.execute {
            try {
                s.outputStream.write(bytes)
                s.outputStream.flush()
            } catch (e: IOException) {
                cerrar(s) // fuerza la reconexión automática
            }
        }
        return true
    }

    // ---------------------------------------------------------------------

    private fun activo(gen: Int) = gen == generacion

    private fun bucleConexion(gen: Int) {
        var intento = 0
        while (activo(gen)) {
            val device = dispositivo ?: break
            notificar(
                gen,
                if (intento == 0) Estado.CONECTANDO else Estado.RECONECTANDO,
                "intento ${intento + 1}"
            )

            var s: BluetoothSocket? = null
            try {
                val nuevo: BluetoothSocket = device.createRfcommSocketToServiceRecord(UUID_SPP)
                s = nuevo
                socket = nuevo
                nuevo.connect()
                if (!activo(gen)) break
                intento = 0
                notificar(gen, Estado.CONECTADO, device.name ?: device.address)
                enviar(Protocolo.mensajeAuth())
                escuchar(nuevo, gen) // se queda aquí mientras la conexión esté viva
            } catch (e: IOException) {
                // No se pudo conectar o se perdió la conexión: se reintenta abajo
            } catch (e: SecurityException) {
                notificar(gen, Estado.DESCONECTADO, "Falta permiso de Bluetooth")
                break
            } finally {
                cerrar(s)
                if (socket === s) socket = null
            }

            if (!activo(gen)) break
            intento++
            val espera = minOf(2_000L * intento, ESPERA_MAXIMA_MS)
            notificar(gen, Estado.RECONECTANDO, "nuevo intento en ${espera / 1000} s")
            try {
                Thread.sleep(espera)
            } catch (e: InterruptedException) {
                break
            }
        }
    }

    private fun escuchar(s: BluetoothSocket, gen: Int) {
        val lector = BufferedReader(InputStreamReader(s.inputStream, Charsets.UTF_8))
        while (activo(gen)) {
            val linea = lector.readLine() ?: throw IOException("Conexión cerrada por el ESP32")
            if (linea.isBlank()) continue
            val contenido = Protocolo.validar(linea) ?: MENSAJE_DANADO
            hiloPrincipal.post { if (activo(gen)) listener.onMensaje(contenido) }
        }
    }

    private fun notificar(gen: Int, estado: Estado, detalle: String) {
        hiloPrincipal.post { if (activo(gen)) listener.onEstado(estado, detalle) }
    }

    private fun cerrarSocketActual() {
        val s = socket
        socket = null
        cerrar(s)
    }

    private fun cerrar(s: BluetoothSocket?) {
        try {
            s?.close()
        } catch (e: IOException) {
            // ya estaba cerrado
        }
    }
}