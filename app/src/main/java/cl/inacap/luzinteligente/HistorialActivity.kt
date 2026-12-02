package cl.inacap.luzinteligente

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Historial de lecturas.
 * - Con internet: lee desde Firebase (nube). Así se ven también las lecturas
 *   tomadas desde otro teléfono con la misma cuenta.
 * - Sin internet: lee desde SQLite (lo guardado en este teléfono).
 */
class HistorialActivity : AppCompatActivity() {

    companion object {
        private const val CANTIDAD = 50
    }

    private val formato = SimpleDateFormat("dd/MM HH:mm:ss", Locale.getDefault())
    private lateinit var txtFuente: TextView
    private lateinit var lista: ListView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uid = FirebaseAuth.getInstance().currentUser?.uid
        if (uid == null) {
            finish()
            return
        }

        setContentView(R.layout.activity_historial)
        txtFuente = findViewById(R.id.txtFuente)
        lista = findViewById(R.id.listaLecturas)
        findViewById<Button>(R.id.btnActualizar).setOnClickListener { cargar(uid) }
        findViewById<Button>(R.id.btnVolver).setOnClickListener { finish() }

        cargar(uid)
    }

    private fun cargar(uid: String) {
        if (!Sincronizador(this).hayInternet()) {
            cargarLocal(uid, "Sin internet")
            return
        }
        txtFuente.text = getString(R.string.cargando_nube)
        FirebaseFirestore.getInstance()
            .collection("usuarios").document(uid).collection("lecturas")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(CANTIDAD.toLong())
            .get()
            .addOnSuccessListener { resultado ->
                val filas = resultado.documents.map { doc ->
                    val momento = doc.getLong("timestamp") ?: 0L
                    val presencia = doc.getBoolean("presencia") ?: false
                    val valor = (doc.getLong("valor") ?: -1L).toInt()
                    val sensor = doc.getString("sensor") ?: "?"
                    val led = doc.getBoolean("led") ?: false
                    val modo = doc.getString("modo") ?: "?"
                    val origen = doc.getString("dispositivo") ?: "?"
                    fila(momento, presencia, valor, sensor, led, modo) + "\n☁ Subida desde: $origen"
                }
                mostrar("Fuente: Firebase (nube) — ${filas.size} lecturas", filas)
            }
            .addOnFailureListener {
                cargarLocal(uid, "No se pudo leer la nube")
            }
    }

    private fun cargarLocal(uid: String, motivo: String) {
        val filas = BaseDatosLocal.obtener(this).ultimas(uid, CANTIDAD).map { l ->
            val estado = if (l.sincronizado) "☁ ya subida a Firebase" else "📱 pendiente de subir"
            fila(l.timestamp, l.presencia, l.valor, l.sensor, l.led, l.modo) + "\n$estado"
        }
        mostrar("$motivo. Fuente: SQLite (este teléfono) — ${filas.size} lecturas", filas)
    }

    private fun fila(
        momento: Long, presencia: Boolean, valor: Int, sensor: String, led: Boolean, modo: String
    ): String {
        val textoPresencia = if (presencia) "Presencia: SÍ" else "Presencia: no"
        val textoValor = if (sensor == "ULTRA" && valor >= 0) " ($valor cm)" else ""
        val textoLed = if (led) "LED ON" else "LED OFF"
        return "${formato.format(Date(momento))}  ·  $textoPresencia$textoValor  ·  $textoLed  ·  $modo"
    }

    private fun mostrar(titulo: String, filas: List<String>) {
        txtFuente.text = titulo
        val datos = filas.ifEmpty { listOf("Todavía no hay lecturas guardadas.") }
        lista.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, datos)
    }
}

