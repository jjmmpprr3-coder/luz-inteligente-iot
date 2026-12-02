/*
  ============================================================
   Luz Inteligente IoT - Código del ESP32 (sensor de presencia)
   Ramo: Aplicaciones Móviles para IoT (TI3V42)
  ============================================================
   Qué hace:
   - Detecta presencia con un sensor PIR (movimiento) o con un
     sensor ultrasónico HC-SR04 (distancia).
   - En modo AUTOMÁTICO enciende el LED cuando detecta a alguien
     y lo apaga 10 segundos después de que ya no hay nadie.
   - En modo MANUAL obedece las órdenes de la app (ON / OFF).
   - Se comunica con la app Android por Bluetooth Serial (SPP).
   - Cada mensaje lleva un checksum para verificar que llegó completo.
   - Solo acepta órdenes si la app envía primero la clave correcta (AUTH).
   - Si la app no está conectada, guarda las lecturas en memoria
     (hasta 30) y las envía cuando la app se vuelve a conectar.

   Placa: ESP32 clásico (ESP32 Dev Module / WROOM-32).
   OJO: ESP32-S3, S2 y C3 NO tienen Bluetooth clásico y no sirven.

   >>> ELEGIR EL SENSOR: cambiar USAR_PIR más abajo <<<
       1 = sensor de movimiento PIR (HC-SR501)
       0 = sensor ultrasónico (HC-SR04)

   Conexiones PIR (HC-SR501):
   - VCC -> VIN (5V)      - GND -> GND      - OUT -> GPIO 13

   Conexiones ultrasónico (HC-SR04):
   - VCC -> VIN (5V)      - GND -> GND
   - TRIG -> GPIO 5
   - ECHO -> GPIO 18  (usar divisor: ECHO -> 1 kΩ -> GPIO 18, y GPIO 18 -> 2 kΩ -> GND,
                       porque ECHO entrega 5V y el ESP32 trabaja a 3,3V)

   LED:
   - GPIO 2 -> resistencia 220 Ω -> pata larga del LED (+); pata corta (-) -> GND.
     (El GPIO 2 también enciende el LED azul que trae la placa.)

   Formato de los mensajes (una línea por mensaje):
        CONTENIDO*CS
   donde CS es el XOR de todos los caracteres de CONTENIDO, en 2 dígitos hex.
   Ejemplo:  DATA;pres=1;valor=35;sensor=ULTRA;led=1;modo=AUTO*XX
  ============================================================
*/

#include "BluetoothSerial.h"

#if !defined(CONFIG_BT_ENABLED) || !defined(CONFIG_BLUEDROID_ENABLED)
#error "El Bluetooth no está habilitado. Usa la placa 'ESP32 Dev Module'."
#endif

#if !defined(CONFIG_BT_SPP_ENABLED)
#error "Esta placa no tiene Bluetooth Serial. Usa un ESP32 clásico (no S2/S3/C3)."
#endif

// ================= ELEGIR SENSOR =================
#define USAR_PIR 1          // 1 = PIR (movimiento), 0 = ultrasónico HC-SR04
// =================================================

BluetoothSerial SerialBT;

// ---------------- Configuración ----------------
const char* NOMBRE_BT  = "ESP32-Luz";   // Nombre que verá el teléfono
const char* CLAVE_APP  = "IOT2026";     // Debe ser IGUAL a la clave de la app (Protocolo.kt)

const int PIN_PIR  = 13;                // Salida del PIR
const int PIN_TRIG = 5;                 // Ultrasónico: TRIG
const int PIN_ECHO = 18;                // Ultrasónico: ECHO (con divisor de voltaje)
const int PIN_LED  = 2;                 // Salida para el LED

const int DISTANCIA_PRESENCIA_CM = 50;          // Ultrasónico: hay presencia si algo está a menos de 50 cm
const unsigned long TIEMPO_ENCENDIDO = 10000;   // En AUTO, el LED sigue 10 s encendido tras la última detección

const unsigned long INTERVALO_LECTURA = 300;    // Lee el sensor cada 0,3 s
const unsigned long INTERVALO_ENVIO   = 3000;   // Envía o guarda un dato cada 3 s

// ---------------- Estado ----------------
enum Modo { AUTOMATICO, MANUAL };
Modo modo = AUTOMATICO;
bool ledEncendido = false;
bool presencia = false;
int valorSensor = -1;                   // distancia en cm (ultrasónico) o -1 (PIR)
bool clienteConectado = false;
bool autenticado = false;

unsigned long ultimaDeteccion = 0;
unsigned long ultimoLectura = 0;
unsigned long ultimoEnvio = 0;
String lineaBT = "";
String lineaUSB = "";

// ---------------- Almacenamiento temporal (sin conexión) ----------------
const int MAX_BUFFER = 30;   // 30 lecturas x 3 s = 1,5 minutos sin conexión
struct Lectura {
    unsigned long ms;
    bool presencia;
    int valor;
    bool led;
    Modo modo;
};
Lectura buffer[MAX_BUFFER];
int bufInicio = 0;
int bufCantidad = 0;

// ============================================================
//  Funciones de apoyo
// ============================================================

// Calcula el checksum (XOR) de un texto y lo devuelve en 2 dígitos hex.
String calcularChecksum(const String& texto) {
    uint8_t cs = 0;
    for (size_t i = 0; i < texto.length(); i++) {
        cs ^= (uint8_t)texto[i];
    }
    char hex[3];
    sprintf(hex, "%02X", cs);
    return String(hex);
}

// Envía un mensaje a la app con su checksum.
void enviar(const String& contenido) {
    String mensaje = contenido + "*" + calcularChecksum(contenido);
    SerialBT.println(mensaje);
    Serial.println("-> App: " + mensaje);
}

const char* textoModo(Modo m) {
    return (m == AUTOMATICO) ? "AUTO" : "MANUAL";
}

const char* textoSensor() {
    return USAR_PIR ? "PIR" : "ULTRA";
}

void aplicarLed(bool encender) {
    ledEncendido = encender;
    digitalWrite(PIN_LED, encender ? HIGH : LOW);
}

// Mide la distancia con el ultrasónico. Devuelve cm, o -1 si no hay eco.
int medirDistanciaCm() {
    digitalWrite(PIN_TRIG, LOW);
    delayMicroseconds(2);
    digitalWrite(PIN_TRIG, HIGH);
    delayMicroseconds(10);
    digitalWrite(PIN_TRIG, LOW);
    unsigned long duracion = pulseIn(PIN_ECHO, HIGH, 30000);  // máx. ~5 m
    if (duracion == 0) return -1;
    int cm = (int)(duracion / 58);
    if (cm > 400) return -1;
    return cm;
}

// Lee el sensor elegido y actualiza "presencia" y "valorSensor".
void leerSensor() {
    if (USAR_PIR) {
        presencia = digitalRead(PIN_PIR) == HIGH;
        valorSensor = -1;
    } else {
        valorSensor = medirDistanciaCm();
        presencia = (valorSensor > 0 && valorSensor < DISTANCIA_PRESENCIA_CM);
    }
    if (presencia) ultimaDeteccion = millis();
}

String armarDato(const char* tipo, bool pres, int valor, bool led, Modo m) {
    return String(tipo) +
           ";pres=" + String(pres ? 1 : 0) +
           ";valor=" + String(valor) +
           ";sensor=" + textoSensor() +
           ";led=" + String(led ? 1 : 0) +
           ";modo=" + textoModo(m);
}

void enviarLecturaActual() {
    enviar(armarDato("DATA", presencia, valorSensor, ledEncendido, modo));
}

// Guarda una lectura en el buffer circular (si se llena, reemplaza la más antigua).
void guardarEnBuffer() {
    int posicion = (bufInicio + bufCantidad) % MAX_BUFFER;
    buffer[posicion] = { millis(), presencia, valorSensor, ledEncendido, modo };
    if (bufCantidad < MAX_BUFFER) {
        bufCantidad++;
    } else {
        bufInicio = (bufInicio + 1) % MAX_BUFFER;  // se pierde la más antigua
    }
    Serial.println("Sin app conectada: lectura guardada en memoria (" + String(bufCantidad) + "/" + String(MAX_BUFFER) + ")");
}

// Envía a la app todas las lecturas guardadas mientras no había conexión.
void enviarPendientes() {
    if (bufCantidad == 0) return;
    Serial.println("Enviando " + String(bufCantidad) + " lecturas guardadas...");
    while (bufCantidad > 0) {
        Lectura& l = buffer[bufInicio];
        unsigned long edadSeg = (millis() - l.ms) / 1000;
        enviar(armarDato("HIST", l.presencia, l.valor, l.led, l.modo) + ";edad=" + String(edadSeg));
        bufInicio = (bufInicio + 1) % MAX_BUFFER;
        bufCantidad--;
        delay(20);  // pequeña pausa para no saturar el Bluetooth
    }
}

// ============================================================
//  Procesar un mensaje recibido desde la app
// ============================================================
void procesarMensajeApp(String linea) {
    linea.trim();
    if (linea.length() == 0) return;
    Serial.println("<- App: " + linea);

    // 1) Verificar formato y checksum (integridad del mensaje)
    int pos = linea.lastIndexOf('*');
    if (pos <= 0) {
        enviar("ERR;FORMATO");
        return;
    }
    String contenido = linea.substring(0, pos);
    String csRecibido = linea.substring(pos + 1);
    if (!csRecibido.equalsIgnoreCase(calcularChecksum(contenido))) {
        Serial.println("Checksum incorrecto: mensaje descartado");
        enviar("ERR;CHECKSUM");
        return;
    }

    // 2) Autenticación de la app
    if (contenido.startsWith("AUTH;")) {
        String clave = contenido.substring(5);
        if (clave == CLAVE_APP) {
            autenticado = true;
            Serial.println("App autenticada correctamente");
            enviar("OK;AUTH");
            enviarPendientes();
            enviarLecturaActual();
        } else {
            autenticado = false;
            Serial.println("Clave incorrecta: acceso denegado");
            enviar("ERR;AUTH");
        }
        return;
    }

    // 3) Control de acceso: sin clave no se aceptan órdenes
    if (!autenticado) {
        enviar("ERR;NOAUTH");
        return;
    }

    // 4) Órdenes
    if (contenido == "CMD;ON") {
        modo = MANUAL;
        aplicarLed(true);
        enviar("ACK;ON");
    } else if (contenido == "CMD;OFF") {
        modo = MANUAL;
        aplicarLed(false);
        enviar("ACK;OFF");
    } else if (contenido == "CMD;AUTO") {
        modo = AUTOMATICO;
        enviar("ACK;AUTO");
    } else if (contenido == "PING") {
        enviar("PONG");
    } else {
        enviar("ERR;COMANDO");
        return;
    }
    enviarLecturaActual();  // la app ve el cambio al instante
}

// Órdenes por el cable USB (Monitor Serie), solo para pruebas en el laboratorio.
// Escribir: ON, OFF, AUTO o ESTADO
void procesarMensajeUSB(String linea) {
    linea.trim();
    linea.toUpperCase();
    if (linea == "ON")       { modo = MANUAL; aplicarLed(true); }
    else if (linea == "OFF") { modo = MANUAL; aplicarLed(false); }
    else if (linea == "AUTO"){ modo = AUTOMATICO; }
    else if (linea != "ESTADO") {
        Serial.println("Comandos USB: ON, OFF, AUTO, ESTADO");
        return;
    }
    Serial.println("Sensor=" + String(textoSensor()) +
                   " Presencia=" + String(presencia ? "SI" : "NO") +
                   " Valor=" + String(valorSensor) +
                   " LED=" + String(ledEncendido ? "ON" : "OFF") +
                   " Modo=" + textoModo(modo) +
                   " App=" + String(clienteConectado ? "conectada" : "no conectada"));
}

// ============================================================
//  setup y loop
// ============================================================
void setup() {
    Serial.begin(115200);
    setCpuFrequencyMhz(80);  // Ahorro de energía: 80 MHz es suficiente (por defecto 240 MHz)

    pinMode(PIN_LED, OUTPUT);
    aplicarLed(false);
    pinMode(PIN_PIR, INPUT);
    pinMode(PIN_TRIG, OUTPUT);
    pinMode(PIN_ECHO, INPUT);

    SerialBT.begin(NOMBRE_BT);
    Serial.println();
    Serial.println("=== Luz Inteligente IoT ===");
    Serial.println("Sensor: " + String(USAR_PIR ? "PIR (movimiento)" : "Ultrasonico HC-SR04"));
    Serial.println("Bluetooth listo. Nombre: " + String(NOMBRE_BT));
    Serial.println("Empareja el telefono con este nombre y abre la app.");
    if (USAR_PIR) Serial.println("El PIR necesita 30-60 s para estabilizarse.");
}

void loop() {
    // --- Detectar conexión / desconexión de la app ---
    bool conectadoAhora = SerialBT.hasClient();
    if (conectadoAhora && !clienteConectado) {
        Serial.println("Telefono conectado. Esperando clave...");
        autenticado = false;
    }
    if (!conectadoAhora && clienteConectado) {
        Serial.println("Telefono desconectado. Las lecturas se guardaran en memoria.");
        autenticado = false;
        lineaBT = "";
    }
    clienteConectado = conectadoAhora;

    // --- Leer mensajes de la app (Bluetooth) ---
    while (SerialBT.available()) {
        char c = (char)SerialBT.read();
        if (c == '\n') {
            procesarMensajeApp(lineaBT);
            lineaBT = "";
        } else if (c != '\r') {
            lineaBT += c;
            if (lineaBT.length() > 100) lineaBT = "";  // protección: mensaje demasiado largo
        }
    }

    // --- Leer órdenes por USB (pruebas) ---
    while (Serial.available()) {
        char c = (char)Serial.read();
        if (c == '\n') {
            procesarMensajeUSB(lineaUSB);
            lineaUSB = "";
        } else if (c != '\r') {
            lineaUSB += c;
        }
    }

    unsigned long ahora = millis();

    // --- Leer sensor y control automático ---
    if (ahora - ultimoLectura >= INTERVALO_LECTURA) {
        ultimoLectura = ahora;
        bool presenciaAntes = presencia;
        bool ledAntes = ledEncendido;
        leerSensor();
        if (modo == AUTOMATICO) {
            bool debeEncender = presencia || (millis() - ultimaDeteccion < TIEMPO_ENCENDIDO && ultimaDeteccion != 0);
            if (debeEncender != ledEncendido) aplicarLed(debeEncender);
        }
        // Si algo cambió y la app está conectada, avisar al instante
        if ((presencia != presenciaAntes || ledEncendido != ledAntes) && clienteConectado && autenticado) {
            enviarLecturaActual();
            ultimoEnvio = ahora;
        }
    }

    // --- Enviar a la app o guardar si no hay conexión ---
    if (ahora - ultimoEnvio >= INTERVALO_ENVIO) {
        ultimoEnvio = ahora;
        if (clienteConectado && autenticado) {
            enviarLecturaActual();
        } else {
            guardarEnBuffer();
        }
    }

    delay(10);
}
