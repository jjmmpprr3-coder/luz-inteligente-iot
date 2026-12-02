package cl.inacap.luzinteligente

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.util.Patterns
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.firebase.FirebaseNetworkException
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthUserCollisionException

/**
 * Pantalla de inicio de sesión con Firebase Authentication (correo y contraseña).
 * - Firebase guarda las contraseñas cifradas (hash) y se comunica por HTTPS/TLS.
 * - Se exige contraseña segura al crear la cuenta.
 * - Tras 5 intentos fallidos se bloquea el ingreso por 30 segundos.
 */
class LoginActivity : AppCompatActivity() {

    companion object {
        private const val MAX_INTENTOS = 5
        private const val TIEMPO_BLOQUEO_MS = 30_000L
    }

    private lateinit var auth: FirebaseAuth
    private lateinit var etCorreo: EditText
    private lateinit var etClave: EditText
    private lateinit var btnIngresar: Button
    private lateinit var btnRegistrar: Button
    private lateinit var progreso: ProgressBar
    private lateinit var txtMensaje: TextView

    private var intentosFallidos = 0
    private var bloqueadoHasta = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        auth = FirebaseAuth.getInstance()

        // Si ya hay una sesión iniciada, se va directo al panel
        if (auth.currentUser != null) {
            irAlPanel()
            return
        }

        setContentView(R.layout.activity_login)
        etCorreo = findViewById(R.id.etCorreo)
        etClave = findViewById(R.id.etClave)
        btnIngresar = findViewById(R.id.btnIngresar)
        btnRegistrar = findViewById(R.id.btnRegistrar)
        progreso = findViewById(R.id.progreso)
        txtMensaje = findViewById(R.id.txtMensaje)

        btnIngresar.setOnClickListener { ingresar() }
        btnRegistrar.setOnClickListener { registrar() }
    }

    private fun ingresar() {
        if (estaBloqueado()) return
        val correo = etCorreo.text.toString().trim()
        val clave = etClave.text.toString()
        if (!datosValidos(correo, clave, esRegistro = false)) return

        cargando(true)
        auth.signInWithEmailAndPassword(correo, clave)
            .addOnCompleteListener(this) { tarea ->
                cargando(false)
                if (tarea.isSuccessful) {
                    intentosFallidos = 0
                    irAlPanel()
                } else if (tarea.exception is FirebaseNetworkException) {
                    mostrar("Sin conexión a internet. Revisa tu red e intenta de nuevo.")
                } else {
                    intentosFallidos++
                    if (intentosFallidos >= MAX_INTENTOS) {
                        intentosFallidos = 0
                        bloqueadoHasta = SystemClock.elapsedRealtime() + TIEMPO_BLOQUEO_MS
                        mostrar("Demasiados intentos fallidos. Espera 30 segundos.")
                    } else {
                        // Mensaje genérico: no revela si el correo existe
                        mostrar("Correo o contraseña incorrectos (intento $intentosFallidos de $MAX_INTENTOS)")
                    }
                }
            }
    }

    private fun registrar() {
        val correo = etCorreo.text.toString().trim()
        val clave = etClave.text.toString()
        if (!datosValidos(correo, clave, esRegistro = true)) return

        cargando(true)
        auth.createUserWithEmailAndPassword(correo, clave)
            .addOnCompleteListener(this) { tarea ->
                cargando(false)
                when {
                    tarea.isSuccessful -> irAlPanel()
                    tarea.exception is FirebaseAuthUserCollisionException ->
                        mostrar("Ese correo ya tiene una cuenta. Usa \"Ingresar\".")
                    tarea.exception is FirebaseNetworkException ->
                        mostrar("Sin conexión a internet. Revisa tu red e intenta de nuevo.")
                    else ->
                        mostrar("No se pudo crear la cuenta: ${tarea.exception?.localizedMessage}")
                }
            }
    }

    private fun datosValidos(correo: String, clave: String, esRegistro: Boolean): Boolean {
        if (!Patterns.EMAIL_ADDRESS.matcher(correo).matches()) {
            mostrar("Escribe un correo válido.")
            return false
        }
        if (esRegistro) {
            val segura = clave.length >= 8 && clave.any { it.isDigit() } && clave.any { it.isLetter() }
            if (!segura) {
                mostrar("La contraseña debe tener al menos 8 caracteres, con letras y números.")
                return false
            }
        } else if (clave.isEmpty()) {
            mostrar("Escribe tu contraseña.")
            return false
        }
        return true
    }

    private fun estaBloqueado(): Boolean {
        val restante = bloqueadoHasta - SystemClock.elapsedRealtime()
        if (restante > 0) {
            mostrar("Ingreso bloqueado por seguridad. Espera ${restante / 1000 + 1} segundos.")
            return true
        }
        return false
    }

    private fun cargando(activo: Boolean) {
        progreso.visibility = if (activo) View.VISIBLE else View.GONE
        btnIngresar.isEnabled = !activo
        btnRegistrar.isEnabled = !activo
        if (activo) txtMensaje.text = ""
    }

    private fun mostrar(texto: String) {
        txtMensaje.text = texto
    }

    private fun irAlPanel() {
        startActivity(Intent(this, MainActivity::class.java))
        finish()
    }
}
