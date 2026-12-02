package cl.inacap.luzinteligente

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Una lectura del sensor guardada en el teléfono. */
data class Lectura(
    val id: Long,
    val timestamp: Long,
    val presencia: Boolean,
    val valor: Int,
    val sensor: String,
    val led: Boolean,
    val modo: String,
    val sincronizado: Boolean
)

/**
 * Base de datos local SQLite (almacenamiento temporal).
 * Guarda las lecturas aunque no haya internet; la columna "sincronizado"
 * indica si la lectura ya se subió a Firebase.
 * La base queda en la carpeta privada de la app (otras apps no pueden leerla).
 */
class BaseDatosLocal private constructor(context: Context) :
    SQLiteOpenHelper(context, "iluminacion.db", null, 1) {

    companion object {
        /** Lecturas ya subidas que se conservan en el teléfono (las más antiguas se borran). */
        private const val MAX_SINCRONIZADAS = 1000

        @Volatile
        private var instancia: BaseDatosLocal? = null

        fun obtener(context: Context): BaseDatosLocal =
            instancia ?: synchronized(this) {
                instancia ?: BaseDatosLocal(context.applicationContext).also { instancia = it }
            }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE lecturas (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                uid TEXT NOT NULL,
                timestamp INTEGER NOT NULL,
                presencia INTEGER NOT NULL,
                valor INTEGER NOT NULL,
                sensor TEXT NOT NULL,
                led INTEGER NOT NULL,
                modo TEXT NOT NULL,
                sincronizado INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_lecturas_uid ON lecturas(uid, sincronizado)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS lecturas")
        onCreate(db)
    }

    fun insertar(uid: String, timestamp: Long, dato: Protocolo.Dato): Long {
        val valores = ContentValues().apply {
            put("uid", uid)
            put("timestamp", timestamp)
            put("presencia", if (dato.presencia) 1 else 0)
            put("valor", dato.valor)
            put("sensor", dato.sensor)
            put("led", if (dato.led) 1 else 0)
            put("modo", dato.modo)
            put("sincronizado", 0)
        }
        return writableDatabase.insert("lecturas", null, valores)
    }

    fun pendientes(uid: String, limite: Int): List<Lectura> =
        consultar("uid = ? AND sincronizado = 0", arrayOf(uid), "timestamp ASC", limite)

    fun ultimas(uid: String, limite: Int): List<Lectura> =
        consultar("uid = ?", arrayOf(uid), "timestamp DESC", limite)

    fun contarPendientes(uid: String): Int =
        readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM lecturas WHERE uid = ? AND sincronizado = 0",
            arrayOf(uid)
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }

    fun marcarSincronizadas(ids: List<Long>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            val valores = ContentValues().apply { put("sincronizado", 1) }
            for (id in ids) {
                db.update("lecturas", valores, "id = ?", arrayOf(id.toString()))
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    /** Controla el espacio usado: borra las lecturas ya subidas más antiguas. */
    fun limpiarAntiguas(uid: String) {
        writableDatabase.execSQL(
            """
            DELETE FROM lecturas
            WHERE uid = ? AND sincronizado = 1 AND id NOT IN (
                SELECT id FROM lecturas
                WHERE uid = ? AND sincronizado = 1
                ORDER BY timestamp DESC
                LIMIT $MAX_SINCRONIZADAS
            )
            """.trimIndent(),
            arrayOf<Any>(uid, uid)
        )
    }

    private fun consultar(where: String, args: Array<String>, orden: String, limite: Int): List<Lectura> {
        val lista = mutableListOf<Lectura>()
        readableDatabase.query("lecturas", null, where, args, null, null, orden, limite.toString()).use { c ->
            while (c.moveToNext()) {
                lista.add(
                    Lectura(
                        id = c.getLong(c.getColumnIndexOrThrow("id")),
                        timestamp = c.getLong(c.getColumnIndexOrThrow("timestamp")),
                        presencia = c.getInt(c.getColumnIndexOrThrow("presencia")) == 1,
                        valor = c.getInt(c.getColumnIndexOrThrow("valor")),
                        sensor = c.getString(c.getColumnIndexOrThrow("sensor")),
                        led = c.getInt(c.getColumnIndexOrThrow("led")) == 1,
                        modo = c.getString(c.getColumnIndexOrThrow("modo")),
                        sincronizado = c.getInt(c.getColumnIndexOrThrow("sincronizado")) == 1
                    )
                )
            }
        }
        return lista
    }
}

