# Luz Inteligente IoT

Sistema de iluminación automática por presencia, controlado y monitoreado desde una aplicación Android.
Proyecto del ramo **Aplicaciones Móviles para IoT (TI3V42)** – INACAP.

## Descripción

Un ESP32 detecta la presencia de una persona con un sensor (PIR de movimiento o ultrasónico HC-SR04)
y enciende un LED automáticamente; lo apaga 10 segundos después de que ya no hay nadie.
Desde la app Android el usuario inicia sesión, se conecta al ESP32 por **Bluetooth Serial (SPP)**,
ve en tiempo real si hay presencia y el estado de la luz, y puede encenderla, apagarla o volver al modo automático.
Las lecturas se guardan en el teléfono (**SQLite**) y se sincronizan con la nube (**Firebase Cloud Firestore**)
cuando hay internet.

```
[ESP32 + sensor + LED] <-- Bluetooth Serial --> [App Android (Kotlin)] <-- HTTPS/TLS --> [Firebase]
```

## Tecnologías

| Componente | Herramienta |
|---|---|
| App móvil | Android Studio, Kotlin, minSdk 24 (Android 7.0) |
| Autenticación | Firebase Authentication (correo y contraseña) |
| Datos en la nube | Firebase Cloud Firestore |
| Datos locales (sin conexión) | SQLite (`SQLiteOpenHelper`) |
| Comunicación inalámbrica | Bluetooth clásico, perfil SPP (serial) |
| Microcontrolador | ESP32 DevKit, programado con Arduino IDE (`BluetoothSerial`) |
| Sensor | PIR HC-SR501 o ultrasónico HC-SR04 |

## Funcionalidades

- Login y registro de usuarios (contraseña mínima de 8 caracteres con letras y números).
- Bloqueo temporal tras 5 intentos fallidos de ingreso.
- Conexión con el ESP32 y **reconexión automática** si se pierde la señal.
- Monitoreo en tiempo real: presencia, distancia (sensor ultrasónico), estado del LED y modo.
- Control: Encender / Apagar (modo manual) y modo Automático.
- Almacenamiento temporal en SQLite y sincronización automática con Firestore al volver internet.
- El ESP32 guarda hasta 30 lecturas si la app no está conectada y las envía al reconectarse.
- Historial de lecturas (desde la nube o desde el teléfono si no hay internet).

## Protocolo de comunicación

Cada mensaje es una línea: `CONTENIDO*CS`, donde `CS` es el XOR de los caracteres de `CONTENIDO` (2 dígitos hex).

| Dirección | Mensaje | Significado |
|---|---|---|
| App → ESP32 | `AUTH;<clave>` | Autenticación de la app |
| App → ESP32 | `CMD;ON` / `CMD;OFF` / `CMD;AUTO` | Órdenes |
| ESP32 → App | `OK;AUTH` / `ERR;AUTH` | Resultado de la autenticación |
| ESP32 → App | `DATA;pres=1;valor=35;sensor=ULTRA;led=1;modo=AUTO` | Lectura actual |
| ESP32 → App | `HIST;...;edad=30` | Lectura guardada sin conexión |
| ESP32 → App | `ACK;ON` / `ERR;CHECKSUM` / `ERR;NOAUTH` | Confirmaciones y errores |

## Seguridad (ISO/IEC 27400)

- Contraseñas gestionadas por Firebase Authentication (almacenadas con hash, nunca en el teléfono).
- Toda la comunicación con Firebase viaja cifrada por HTTPS/TLS.
- Reglas de Firestore: cada usuario solo accede a `usuarios/{su uid}`.
- El ESP32 solo acepta órdenes después de recibir la clave correcta (`AUTH`).
- Checksum en cada mensaje para detectar datos dañados.
- Emparejamiento Bluetooth requerido antes de conectar.
- Base SQLite en el almacenamiento privado de la app y `allowBackup=false`.
- Actividades internas con `exported=false`.

## Estructura

```
app/src/main/java/cl/inacap/luzinteligente/
    LoginActivity.kt       Pantalla de login y registro
    MainActivity.kt        Panel de control y monitoreo
    HistorialActivity.kt   Historial de lecturas
    ConexionBluetooth.kt   Conexión SPP y reconexión automática
    Protocolo.kt           Formato de mensajes y checksum
    BaseDatosLocal.kt      SQLite (almacenamiento temporal)
    Sincronizador.kt       Subida de datos a Firestore
esp32/LuzInteligenteESP32.ino
firebase/firestore.rules
```

## Hardware

- ESP32 DevKit (WROOM-32)
- Sensor PIR HC-SR501 → GPIO 13, o sensor ultrasónico HC-SR04 → TRIG GPIO 5, ECHO GPIO 18 (con divisor de voltaje)
- LED + resistencia 220 Ω → GPIO 2