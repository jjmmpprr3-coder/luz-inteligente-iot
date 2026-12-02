package cl.inacap.luzinteligente

/**
 * Reglas de comunicación entre la app y el ESP32.
 *
 * Cada mensaje es una línea de texto con este formato:
 *      CONTENIDO*CS
 * CS es el checksum: XOR de todos los caracteres de CONTENIDO en 2 dígitos hex.
 * Si el checksum no coincide, el mensaje se descarta (integridad de datos).
 *
 * Ejemplo de dato enviado por el ESP32:
 *      DATA;pres=1;valor=35;sensor=ULTRA;led=1;modo=AUTO*XX
 *   pres   = 1 si detecta presencia, 0 si no
 *   valor  = distancia en cm (sensor ULTRA) o -1 (sensor PIR, que no mide distancia)
 *   sensor = PIR o ULTRA
 *   led    = 1 encendido, 0 apagado
 *   modo   = AUTO o MANUAL
 */
object Protocolo {

    /** Nombre Bluetooth del ESP32 (debe coincidir con NOMBRE_BT en el código Arduino). */
    const val NOMBRE_ESP32 = "ESP32-Luz"

    /** Clave compartida con el ESP32 (debe coincidir con CLAVE_APP en el código Arduino). */
    private const val CLAVE_DISPOSITIVO = "IOT2026"

    data class Dato(
        val presencia: Boolean,
        val valor: Int,
        val sensor: String,
        val led: Boolean,
        val modo: String,
        val edadSegundos: Long
    )

    fun checksum(contenido: String): String {
        var cs = 0
        for (b in contenido.toByteArray(Charsets.UTF_8)) {
            cs = cs xor (b.toInt() and 0xFF)
        }
        return "%02X".format(cs)
    }

    /** Agrega el checksum al contenido: "CMD;ON" -> "CMD;ON*70" */
    fun armar(contenido: String): String = "$contenido*${checksum(contenido)}"

    /** Devuelve el contenido si el checksum es correcto, o null si el mensaje llegó dañado. */
    fun validar(linea: String): String? {
        val texto = linea.trim()
        val pos = texto.lastIndexOf('*')
        if (pos <= 0) return null
        val contenido = texto.substring(0, pos)
        val csRecibido = texto.substring(pos + 1)
        return if (csRecibido.equals(checksum(contenido), ignoreCase = true)) contenido else null
    }

    fun mensajeAuth(): String = "AUTH;$CLAVE_DISPOSITIVO"

    /**
     * Convierte "DATA;pres=1;valor=35;sensor=ULTRA;led=1;modo=AUTO"
     * (o "HIST;...;edad=30") en un Dato.
     * Devuelve null si falta información o los valores no tienen sentido.
     */
    fun parsearDato(contenido: String): Dato? {
        val campos = contenido.split(";")
            .drop(1)
            .mapNotNull { parte ->
                val kv = parte.split("=")
                if (kv.size == 2) kv[0] to kv[1] else null
            }
            .toMap()

        val presencia = when (campos["pres"]) {
            "1" -> true
            "0" -> false
            else -> return null
        }
        val valor = campos["valor"]?.toIntOrNull() ?: return null
        if (valor < -1 || valor > 500) return null
        val sensor = campos["sensor"] ?: return null
        if (sensor != "PIR" && sensor != "ULTRA") return null
        val led = when (campos["led"]) {
            "1" -> true
            "0" -> false
            else -> return null
        }
        val modo = campos["modo"] ?: return null
        if (modo != "AUTO" && modo != "MANUAL") return null
        val edad = campos["edad"]?.toLongOrNull() ?: 0L

        return Dato(presencia, valor, sensor, led, modo, edad)
    }
}