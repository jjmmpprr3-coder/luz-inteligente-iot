package cl.inacap.luzinteligente

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Sube a Firebase (Cloud Firestore) las lecturas que están guardadas en SQLite
 * y que todavía no se han subido. Si no hay internet, las lecturas esperan en
 * el teléfono y se suben cuando vuelve la conexión.
 *
 * Ruta en Firestore:  usuarios/{uid}/lecturas/{id}
 * Las reglas de seguridad de Firestore solo permiten que cada usuario lea y
 * escriba sus propios datos.
 */
class Sincronizador(context: Context) {

    companion object {
        /** Firestore permite hasta 500 escrituras por lote. */
        private const val TAMANO_LOTE = 400
    }

    private val appContext = context.applicationContext
    private val db = BaseDatosLocal.obtener(appContext)
    private val firestore = FirebaseFirestore.getInstance()
    private val enCurso = AtomicBoolean(false)

    /** Se llama al terminar: (cantidad subida, mensaje de error o null). */
    var alTerminar: ((Int, String?) -> Unit)? = null

    /** Identificador de esta instalación; evita lecturas duplicadas en la nube. */
    private val idInstalacion: String by lazy {
        val prefs = appContext.getSharedPreferences("configuracion", Context.MODE_PRIVATE)
        prefs.getString("id_instalacion", null) ?: UUID.randomUUID().toString().also {
            prefs.edit().putString("id_instalacion", it).apply()
        }
    }

    fun hayInternet(): Boolean {
        val cm = appContext.getSystemService(ConnectivityManager::class.java) ?: return false
        val red = cm.activeNetwork ?: return false
        val capacidades = cm.getNetworkCapabilities(red) ?: return false
        return capacidades.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun sincronizar() {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        if (!hayInternet()) {
            alTerminar?.invoke(0, "Sin internet: las lecturas quedan guardadas en el teléfono")
            return
        }
        if (!enCurso.compareAndSet(false, true)) return

        val pendientes = db.pendientes(uid, TAMANO_LOTE)
        if (pendientes.isEmpty()) {
            enCurso.set(false)
            alTerminar?.invoke(0, null)
            return
        }

        val coleccion = firestore.collection("usuarios").document(uid).collection("lecturas")
        val lote = firestore.batch()
        for (l in pendientes) {
            val datos = hashMapOf(
                "presencia" to l.presencia,
                "valor" to l.valor,
                "sensor" to l.sensor,
                "led" to l.led,
                "modo" to l.modo,
                "timestamp" to l.timestamp,
                "dispositivo" to "${Build.MANUFACTURER} ${Build.MODEL}"
            )
            // ID fijo: si se reintenta, se sobrescribe en vez de duplicarse
            lote.set(coleccion.document("${idInstalacion}_${l.id}"), datos)
        }

        lote.commit()
            .addOnSuccessListener {
                db.marcarSincronizadas(pendientes.map { it.id })
                db.limpiarAntiguas(uid)
                enCurso.set(false)
                alTerminar?.invoke(pendientes.size, null)
                if (pendientes.size == TAMANO_LOTE) sincronizar() // quedan más
            }
            .addOnFailureListener { e ->
                enCurso.set(false)
                alTerminar?.invoke(0, "No se pudo subir a Firebase: ${e.localizedMessage}")
            }
    }
}