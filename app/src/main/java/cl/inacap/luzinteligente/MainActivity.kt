package cl.inacap.luzinteligente

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.firebase.auth.FirebaseAuth
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Panel de control: conecta con el ESP32 por Bluetooth, muestra si hay presencia,
 * permite encender / apagar / modo automático, guarda las lecturas en SQLite
 * y las sube a Firebase cuando hay internet.
 */
class MainActivity : AppCompatActivity(), ConexionBluetooth.Listener {

    companion object {
        /** Cada cuánto subir lecturas a Firebase (ahorra batería y datos). */
        private const val INTERVALO_SYNC_MS = 30_000L
    }

    private lateinit var conexion: ConexionBluetooth
    private lateinit var db: BaseDatosLocal
    private lateinit var sincronizador: Sincronizador
    private lateinit var uid: String

    private lateinit var txtUsuario: TextView
    private lateinit var txtEstadoBt: TextView
    private lateinit var txtPresencia: TextView
    private lateinit var txtDetalle: TextView
    private lateinit var txtLed: TextView
    private lateinit var txtModo: TextView
    private lateinit var txtUltima: TextView
    private lateinit var txtSync: TextView
    private lateinit var btnConectar: Button
    private lateinit var btnDesconectar: Button
    private lateinit var btnEncender: Button
    private lateinit var btnApagar: Button
    private lateinit var btnAuto: Button
    private lateinit var btnSincronizar: Button
    private lateinit var btnHistorial: Button
    private lateinit var btnSalir: Button

    private var autenticadoEnEsp32 = false
    private var ultimaSincronizacion = 0L
    private var mensajesDanados = 0
    private var callbackRed: ConnectivityManager.NetworkCallback? = null
    private val formatoHora = SimpleDateFormat("HH:mm:ss", Locale.getDefault())

    private val pedirPermisos =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { resultado ->
            if (resultado.values.all { it }) {
                iniciarConexion()
            } else {
                toast("Sin el permiso de Bluetooth la app no puede conectarse al ESP32")
            }
        }

    private val pedirActivarBluetooth =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
            if (conexion.bluetoothActivo()) mostrarDispositivos()
            else toast("Debes activar el Bluetooth para conectarte")
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Control de acceso: sin sesión iniciada no se puede usar el panel
        val usuario = FirebaseAuth.getInstance().currentUser
        if (usuario == null) {
            irAlLogin()
            return
        }
        uid = usuario.uid

        setContentView(R.layout.activity_main)
        txtUsuario = findViewById(R.id.txtUsuario)
        txtEstadoBt = findViewById(R.id.txtEstadoBt)
        txtPresencia = findViewById(R.id.txtPresencia)
        txtDetalle = findViewById(R.id.txtDetalle)
        txtLed = findViewById(R.id.txtLed)
        txtModo = findViewById(R.id.txtModo)
        txtUltima = findViewById(R.id.txtUltima)
        txtSync = findViewById(R.id.txtSync)
        btnConectar = findViewById(R.id.btnConectar)
        btnDesconectar = findViewById(R.id.btnDesconectar)
        btnEncender = findViewById(R.id.btnEncender)
        btnApagar = findViewById(R.id.btnApagar)
        btnAuto = findViewById(R.id.btnAuto)
        btnSincronizar = findViewById(R.id.btnSincronizar)
        btnHistorial = findViewById(R.id.btnHistorial)
        btnSalir = findViewById(R.id.btnSalir)

        txtUsuario.text = getString(R.string.usuario_conectado, usuario.email ?: "")

        db = BaseDatosLocal.obtener(this)
        conexion = ConexionBluetooth(this, this)
        sincronizador = Sincronizador(this)
        sincronizador.alTerminar = { subidas, error ->
            runOnUiThread { actualizarTextoSync(subidas, error) }
        }

        btnConectar.setOnClickListener { iniciarConexion() }
        btnDesconectar.setOnClickListener { conexion.desconectar() }
        btnEncender.setOnClickListener { enviarComando("ON") }
        btnApagar.setOnClickListener { enviarComando("OFF") }
        btnAuto.setOnClickListener { enviarComando("AUTO") }
        btnSincronizar.setOnClickListener { sincronizador.sincronizar() }
        btnHistorial.setOnClickListener {
            startActivity(Intent(this, HistorialActivity::class.java))
        }
        btnSalir.setOnClickListener { cerrarSesion() }

        onEstado(ConexionBluetooth.Estado.DESCONECTADO, "")
        actualizarTextoSync(0, null)
        registrarMonitorDeRed()
        sincronizador.sincronizar() // sube lo que haya quedado pendiente
    }

    override fun onDestroy() {
        super.onDestroy()
        if (::conexion.isInitialized) conexion.desconectar(avisar = false)
        callbackRed?.let {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(it)
        }
    }

    // ------------------------- Bluetooth -------------------------

    /** Permisos que faltan. En Android 12 o superior se pide BLUETOOTH_CONNECT. */
    private fun permisosFaltantes(): Array<String> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return emptyArray()
        return arrayOf(Manifest.permission.BLUETOOTH_CONNECT)
            .filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
            .toTypedArray()
    }

    private fun iniciarConexion() {
        if (!conexion.tieneBluetooth()) {
            toast("Este teléfono no tiene Bluetooth")
            return
        }
        val faltan = permisosFaltantes()
        if (faltan.isNotEmpty()) {
            pedirPermisos.launch(faltan)
            return
        }
        if (!conexion.bluetoothActivo()) {
            pedirActivarBluetooth.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            return
        }
        mostrarDispositivos()
    }

    @SuppressLint("MissingPermission")
    private fun mostrarDispositivos() {
        val lista = conexion.dispositivosEmparejados()
        if (lista.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("No hay dispositivos emparejados")
                .setMessage(
                    "Primero empareja el ESP32 desde Ajustes > Bluetooth del teléfono. " +
                            "Aparece con el nombre \"${Protocolo.NOMBRE_ESP32}\"."
                )
                .setPositiveButton("Entendido", null)
                .show()
            return
        }
        // El ESP32 aparece primero en la lista
        val ordenada = lista.sortedByDescending { (it.name ?: "") == Protocolo.NOMBRE_ESP32 }
        val nombres = ordenada.map { "${it.name ?: "Sin nombre"}\n${it.address}" }.toTypedArray()

        AlertDialog.Builder(this)
            .setTitle("Elige el ESP32")
            .setItems(nombres) { _, posicion -> conexion.conectar(ordenada[posicion]) }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun enviarComando(comando: String) {
        if (!autenticadoEnEsp32) {
            toast("Primero conéctate al ESP32")
            return
        }
        if (!conexion.enviar("CMD;$comando")) {
            toast("No se pudo enviar. Revisa la conexión.")
        }
    }

    override fun onEstado(estado: ConexionBluetooth.Estado, detalle: String) {
        autenticadoEnEsp32 = false
        habilitarControles(false)
        txtEstadoBt.text = when (estado) {
            ConexionBluetooth.Estado.DESCONECTADO ->
                if (detalle.isBlank()) "🔴 Desconectado" else "🔴 Desconectado: $detalle"
            ConexionBluetooth.Estado.CONECTANDO -> "🟡 Conectando ($detalle)…"
            ConexionBluetooth.Estado.CONECTADO -> "🟡 Conectado a $detalle. Verificando clave…"
            ConexionBluetooth.Estado.RECONECTANDO -> "🟠 Conexión perdida. Reconectando ($detalle)…"
        }
        btnConectar.isEnabled = estado == ConexionBluetooth.Estado.DESCONECTADO
        btnDesconectar.isEnabled = estado != ConexionBluetooth.Estado.DESCONECTADO
    }

    override fun onMensaje(contenido: String) {
        when {
            contenido == "OK;AUTH" -> {
                autenticadoEnEsp32 = true
                txtEstadoBt.text = "🟢 Conectado y autenticado"
                habilitarControles(true)
            }
            contenido == "ERR;AUTH" -> {
                toast("El ESP32 rechazó la clave de la app")
                conexion.desconectar()
            }
            contenido == "ERR;NOAUTH" -> conexion.enviar(Protocolo.mensajeAuth())
            contenido == "ERR;CHECKSUM" -> toast("El ESP32 recibió un mensaje dañado. Intenta de nuevo.")
            contenido == ConexionBluetooth.MENSAJE_DANADO -> {
                mensajesDanados++
                actualizarTextoSync(0, null)
            }
            contenido.startsWith("ACK;") -> toast("El ESP32 confirmó: ${contenido.removePrefix("ACK;")}")
            contenido.startsWith("DATA;") -> Protocolo.parsearDato(contenido)?.let {
                mostrarDato(it)
                guardar(it)
            }
            contenido.startsWith("HIST;") -> Protocolo.parsearDato(contenido)?.let { guardar(it) }
        }
    }

    private fun mostrarDato(dato: Protocolo.Dato) {
        txtPresencia.text = if (dato.presencia) "🚶 Presencia: DETECTADA" else "🚫 Presencia: sin presencia"
        txtDetalle.text = when {
            dato.sensor == "ULTRA" && dato.valor >= 0 -> "Sensor ultrasónico: ${dato.valor} cm"
            dato.sensor == "ULTRA" -> "Sensor ultrasónico: sin objeto cerca"
            else -> "Sensor de movimiento PIR"
        }
        txtLed.text = if (dato.led) "💡 Luz: ENCENDIDA" else "⚫ Luz: APAGADA"
        txtModo.text = if (dato.modo == "AUTO") "⚙ Modo: AUTOMÁTICO" else "⚙ Modo: MANUAL"
        txtUltima.text = getString(R.string.ultima_lectura, formatoHora.format(Date()))
    }

    // ------------------- Almacenamiento y sincronización -------------------

    private fun guardar(dato: Protocolo.Dato) {
        val ahora = System.currentTimeMillis()
        val momento = ahora - dato.edadSegundos * 1000
        db.insertar(uid, momento, dato)

        if (ahora - ultimaSincronizacion >= INTERVALO_SYNC_MS) {
            ultimaSincronizacion = ahora
            sincronizador.sincronizar()
        } else {
            actualizarTextoSync(0, null)
        }
    }

    private fun actualizarTextoSync(subidas: Int, error: String?) {
        val pendientes = db.contarPendientes(uid)
        txtSync.text = buildString {
            append(if (sincronizador.hayInternet()) "🌐 Internet: conectado" else "📴 Internet: sin conexión")
            append("\n📱 Lecturas guardadas sin subir: $pendientes")
            if (subidas > 0) append("\n☁ Se subieron $subidas lecturas a Firebase")
            if (mensajesDanados > 0) append("\n⚠ Mensajes dañados descartados: $mensajesDanados")
            if (error != null) append("\n$error")
        }
    }

    /** Detecta cuando vuelve internet para subir automáticamente lo pendiente. */
    private fun registrarMonitorDeRed() {
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread {
                    actualizarTextoSync(0, "Internet disponible: sincronizando…")
                    sincronizador.sincronizar()
                }
            }

            override fun onLost(network: Network) {
                runOnUiThread { actualizarTextoSync(0, null) }
            }
        }
        cm.registerDefaultNetworkCallback(callback)
        callbackRed = callback
    }

    // ------------------------- Otros -------------------------

    private fun habilitarControles(activos: Boolean) {
        btnEncender.isEnabled = activos
        btnApagar.isEnabled = activos
        btnAuto.isEnabled = activos
    }

    private fun cerrarSesion() {
        conexion.desconectar(avisar = false)
        FirebaseAuth.getInstance().signOut()
        irAlLogin()
    }

    private fun irAlLogin() {
        startActivity(Intent(this, LoginActivity::class.java))
        finish()
    }

    private fun toast(texto: String) {
        Toast.makeText(this, texto, Toast.LENGTH_SHORT).show()
    }
}