package com.chaska.inicio

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.chaska.inicio.pap.Pap
import com.chaska.inicio.pap.SelectorPap

/**
 * Servicio de accesibilidad que recoge la tecla de ajustes (la tuerca) del mando antes que el servicio
 * de MediaTek (com.mediatek.hotkey.dispatcher), que con TV en pantalla abre imagen y sonido.
 * Solo actúa con Stark TV delante o con el PAP en marcha; en Live TV y en el resto, la tecla sigue igual.
 * Se activa por adb: settings put secure enabled_accessibility_services com.chaska.inicio/.Teclas
 */
class Teclas : AccessibilityService() {
    private var delante: String? = null
    private var largo = false
    /**
     * Android solo espera ~0,5 s a que el servicio diga si se queda la tecla; si tarda más, se la pasa a MediaTek
     * (y sale su menú de imagen y sonido). Por eso aquí solo se decide y se contesta al momento: abrir el selector
     * (que lee la lista de apps) o cerrar el PAP se hace justo después (02/11).
     */
    private val luego = android.os.Handler(android.os.Looper.getMainLooper())
    private fun despues(accion: () -> Unit) { luego.post(accion) }

    override fun onAccessibilityEvent(e: AccessibilityEvent) {
        if (e.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) e.packageName?.toString()?.let {
            if (it != delante) Encendido.delante(this, it)
            delante = it
            if (Ajustes(this).tomarInicio && esInicioDeLaTele(it, e.className?.toString())) despues {
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                // Tras pulsar Inicio, Android hace esperar 5 s a cualquier app que no sea del sistema (visto el 1/12:
                // Inicio 08:01.46, Stark delante 08:06.47). La depuración sí puede saltarse esa espera: entra en ~0,5 s.
                if (Adb.conectado || java.io.File(filesDir, "adbkey").isFile) Adb.enSegundoPlano(this, "am start -n $packageName/.MainActivity")
            }
            // La app de TV de la tele se puso encima del PAP (HDMI-CEC: la Play 5 pide ser la fuente activa): se vuelve al PAP.
            if (com.chaska.inicio.pap.Pap.tapadoPorLaTele(this, it)) despues { com.chaska.inicio.pap.Pap.recuperar(this) }
        }
    }

    override fun onInterrupt() {}

    /**
     * ¿Es la pantalla de inicio de la tele (su launcher, o la de reserva de Android)? Con «Launcher por defecto»
     * Stark TV se pone delante en cuanto sale (1/12): así el launcher de la tele sigue activo y no se pierde lo que
     * depende de él (el panel de INPUT en las Xiaomi). Solo su pantalla de inicio: su panel de entradas no cuenta.
     */
    private fun esInicioDeLaTele(paquete: String, clase: String?): Boolean {
        if (paquete == packageName) return false
        // La app de Ajustes de la tele también se anuncia como inicio «de reserva»: no es el launcher (2/12, TCL:
        // al pulsar Ajustes, Stark TV se ponía delante y echaba de los ajustes).
        if (paquete in NO_SON_INICIO) return false
        val casa = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val inicios = try { packageManager.queryIntentActivities(casa, 0) } catch (e: Exception) { return false }
        // El que Android abre de verdad al pulsar Inicio; si es Stark TV o el selector, vale cualquiera de la lista.
        val elegido = try { packageManager.resolveActivity(casa, 0)?.activityInfo?.packageName } catch (e: Exception) { null }
        if (elegido != null && elegido != packageName && elegido != "android" && elegido != paquete) return false
        val suyo = inicios.firstOrNull { it.activityInfo.packageName == paquete } ?: return false
        // Con el mando, cuando el launcher ya estaba abierto el aviso no siempre trae el nombre de su pantalla
        // (llega una vista o nada). Vale todo lo de su paquete salvo otra pantalla suya (panel de INPUT, avisos…).
        val si = clase == null || clase == suyo.activityInfo.name || !esPantallaDe(paquete, clase)
        Log.i(TAG, "inicio de la tele: $paquete/$clase → ${if (si) "Stark TV delante" else "es un panel suyo, se deja"}")
        return si
    }

    private fun esPantallaDe(paquete: String, clase: String) = try {
        packageManager.getActivityInfo(android.content.ComponentName(paquete, clase), 0); true
    } catch (e: Exception) { false }

    /** Si Google Play actualiza (o algo activa) una app del registro de «Apps que sobran», se vuelve a desactivar. */
    private val cambiosDeApps = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            val p = i.data?.schemeSpecificPart ?: return
            if (p in Sobran.elegidas(Ajustes(c))) Sobran.repasar(c, siempre = true)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected(); servicio = this
        filtrarTeclas(Pap.activo(Ajustes(this)))           // de serie apagado (teclas.xml); encendido solo con el PAP
        // El servicio vive mientras la TV está encendida: buen sitio para enterarse de los cambios de apps.
        registerReceiver(cambiosDeApps, android.content.IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_REPLACED); addAction(Intent.ACTION_PACKAGE_CHANGED); addAction(Intent.ACTION_PACKAGE_ADDED)
            addDataScheme("package")
        })
        Sobran.repasar(this, siempre = true)                // tras encender la TV, con reintentos
        Encendido.empezar(this, recienEncendida = android.os.SystemClock.elapsedRealtime() < 3 * 60_000L)
        Monitor.aplicar(this)
        // TVs con MediaTek: cada cambio de canal (en su app de TV o en la nuestra) se anuncia con su número.
        try {
            registerReceiver(avisosMtk, android.content.IntentFilter(VentanaTv.AVISO_MTK), android.content.Context.RECEIVER_EXPORTED)
        } catch (e: Exception) { Log.w(TAG, "avisos de MediaTek: $e") }
    }

    /**
     * Se apunta el último canal visto en la TV, para que la ventanita y el PAP pongan el mismo que Live TV.
     * Y se aprende en qué fila de la lista del sistema está: MediaTek lo escribe en su registro justo al cambiar
     * («find channel id2097281==>1533»); con la depuración se lee y se guarda. Así no hace falta buscar canales.
     */
    private val avisosMtk = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context, i: Intent) {
            val n = VentanaTv.numeroMtk(i) ?: return
            @Suppress("DEPRECATION")
            val id = i.extras?.get("channel_id")?.toString() ?: return
            val p = Ajustes(c).p
            if (p.getInt(VentanaTv.K_ULTIMO, -1) != n) p.edit().putInt(VentanaTv.K_ULTIMO, n).apply()
            if (VentanaTv.filaConocida(p, n)) return
            val app = c.applicationContext
            Thread {
                val log = Adb.shell(app, "logcat -d -t 600") ?: return@Thread
                val fila = Regex("find channel id$id==>(\\d+)").findAll(log).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() ?: return@Thread
                VentanaTv.aprenderFila(p, fila, n)
                Log.i(TAG, "canal $n de la TV en la fila $fila")
            }.start()
        }
    }
    override fun onDestroy() {
        if (servicio === this) servicio = null
        try { unregisterReceiver(cambiosDeApps) } catch (e: Exception) { }
        try { unregisterReceiver(avisosMtk) } catch (e: Exception) { }
        Encendido.parar(this)
        Monitor.quitar()
        SelectorPap.actual?.cerrar(); super.onDestroy()
    }

    /**
     * Solo llega con el filtro encendido, es decir, con el PAP en pantalla (ver [filtrarTeclas]). Fuera del PAP
     * Stark TV no se mete en ninguna tecla de ninguna app: la tuerca y la estrella dentro del inicio las coge la
     * propia MainActivity, que es lo normal en una app (1/12, tras ver que el filtro fijo rompía el mando).
     */
    override fun onKeyEvent(e: KeyEvent): Boolean {
        if (!Pap.activo(Ajustes(this))) return false
        if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) android.util.Log.i("InicioTV", "PAP: tecla ${e.keyCode} (scan ${e.scanCode})")
        // Selector del PAP abierto (no tiene foco, para no molestar a la app de debajo): las teclas van a él.
        val selector = SelectorPap.actual
        if (selector != null && SelectorPap.visible && e.keyCode !in TECLAS_AJUSTES && e.keyCode !in TECLAS_ESTRELLA && e.keyCode !in TECLAS_PAP &&
            e.keyCode !in TECLAS_SISTEMA) {
            val copia = KeyEvent(e)
            despues { selector.tecla(copia) }
            return true
        }
        // La tuerca o la estrella abren el selector y mantenidas cierran el PAP. Es lo que llega siempre:
        // Inicio no llega si una app tiene un vídeo a pantalla completa.
        if (e.keyCode in TECLAS_AJUSTES || e.keyCode in TECLAS_ESTRELLA || e.keyCode in TECLAS_PAP) {
            if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 1) { largo = true; despues { Pap.cerrar(this, Ajustes(this)) } }
            if (e.action == KeyEvent.ACTION_UP) {
                if (!largo) despues { val s = SelectorPap.actual; if (s != null && SelectorPap.visible) s.seguir() else Pap.selector(this) }
                largo = false
            }
            return true
        }
        // Inicio en el PAP: se sale del PAP y se cierran sus apps.
        if (e.keyCode == KeyEvent.KEYCODE_HOME) {
            if (e.action == KeyEvent.ACTION_UP) despues { Pap.cerrar(this, Ajustes(this)) }
            return true
        }
        return false
    }

    companion object {
        /** Apps que se declaran inicio de reserva pero son los ajustes del sistema. */
        private val NO_SON_INICIO = setOf("com.android.tv.settings", "com.android.settings")

        private const val TAG = "InicioTV"
        /** El servicio en marcha: el selector del PAP es una capa suya. */
        @Volatile var servicio: Teclas? = null

        /**
         * Enciende o apaga el filtro de teclas. Solo se enciende con el PAP en pantalla (FondoPap): con el filtro
         * puesto, TODAS las teclas de todas las apps pasan antes por aquí, y mantener Volumen +/- dejaba de subir
         * solo (1/12, en las TVs de esta casa; sin Stark TV iba bien).
         */
        fun filtrarTeclas(si: Boolean) {
            val s = servicio ?: return
            val info = s.serviceInfo ?: return
            val f = android.accessibilityservice.AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
            val nuevo = if (si) info.flags or f else info.flags and f.inv()
            if (nuevo == info.flags) return
            info.flags = nuevo
            s.serviceInfo = info
            Log.i(TAG, "filtro de teclas ${if (si) "encendido (PAP)" else "apagado"}")
        }

        /**
         * Android apaga el servicio al actualizar la app. Si tenemos WRITE_SECURE_SETTINGS (concedido por adb),
         * se vuelve a encender solo, respetando los demás servicios de accesibilidad que haya.
         */
        fun asegurarActivo(ctx: android.content.Context) {
            if (ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
            val cr = ctx.contentResolver
            val nuestro = "${ctx.packageName}/${Teclas::class.java.name}"
            val actuales = android.provider.Settings.Secure.getString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                ?.split(':')?.filter { it.isNotBlank() } ?: emptyList()
            if (actuales.any { it == nuestro || it == "${ctx.packageName}/.Teclas" }) return
            try {
                android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (actuales + nuestro).joinToString(":"))
                android.provider.Settings.Secure.putInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                Log.i(TAG, "servicio de la tuerca reactivado")
            } catch (e: Exception) {
                Log.w(TAG, "no se pudo reactivar el servicio de la tuerca: $e")
            }
        }
        // La tuerca del mando Thomson llega como BUTTON_14 (201, scan 384); SETTINGS por si otro mando.
        val TECLAS_AJUSTES = setOf(KeyEvent.KEYCODE_BUTTON_14, KeyEvent.KEYCODE_SETTINGS)
        // La estrella del mando Thomson llega como ZOOM_OUT (169, scan 240); MediaTek la usa para sus favoritos.
        val TECLAS_ESTRELLA = setOf(KeyEvent.KEYCODE_ZOOM_OUT)
        // La «i» del mando TCL (INFO): ahí la tuerca no llega a ninguna app (4/12). Solo dentro del PAP hace de tuerca.
        val TECLAS_PAP = setOf(KeyEvent.KEYCODE_INFO)

        /**
         * Android a veces deja el servicio «conectándose» sin llegar a arrancarlo (02/11, tras actualizar): está
         * activado pero no recibe teclas y la tuerca se va a MediaTek. Si a los 5 s no está en marcha, se apaga
         * y se vuelve a encender (con WRITE_SECURE_SETTINGS, concedido por adb).
         */
        fun vigilar(ctx: android.content.Context) {
            val app = ctx.applicationContext
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (servicio != null) return@postDelayed
                if (app.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return@postDelayed
                val cr = app.contentResolver
                val nuestro = "${app.packageName}/${Teclas::class.java.name}"
                val actuales = android.provider.Settings.Secure.getString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
                    ?.split(':')?.filter { it.isNotBlank() } ?: emptyList()
                val otros = actuales.filter { it != nuestro && it != "${app.packageName}/.Teclas" }
                try {
                    android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, otros.joinToString(":"))
                    android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                        android.provider.Settings.Secure.putString(cr, android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (otros + nuestro).joinToString(":"))
                        android.provider.Settings.Secure.putInt(cr, android.provider.Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                        Log.i(TAG, "servicio de la tuerca vuelto a arrancar (estaba atascado)")
                    }, 1500)
                } catch (e: Exception) { Log.w(TAG, "no se pudo volver a arrancar el servicio de la tuerca: $e") }
            }, 5000)
        }
        /** Teclas que nunca se quedan en el selector. */
        private val TECLAS_SISTEMA = setOf(KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN,
            KeyEvent.KEYCODE_VOLUME_MUTE, KeyEvent.KEYCODE_POWER, KeyEvent.KEYCODE_HOME)
    }
}
