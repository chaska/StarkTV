package com.chaska.inicio

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.media.tv.TvContract
import android.media.tv.TvInputInfo
import android.media.tv.TvInputManager
import android.media.tv.TvView
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.TextView

/**
 * Ventanita flotante con la TDT en directo (sin sonido) y el canal que se ve.
 * Lee los canales de la lista de Android (permiso READ_EPG_DATA) y sintoniza en el sintonizador
 * principal (HW0; el HW1 es el de imagen dentro de imagen y en esta Thomson da error).
 * CH+ / CH− del mando cambian de canal; el último se recuerda en "tv_canal".
 * Si la TV no da canales (esta Thomson solo se los enseña a Live TV), se pide la fila del canal
 * por número (el actual era la 1533) en HW0 y luego en HW1.
 */
class VentanaTv(ctx: Context, sel: Int, private val prefs: SharedPreferences) : FrameLayout(ctx) {
    private class Canal(val id: Long, val numero: String, val nombre: String, val entrada: String)

    private val tv = TvView(ctx)
    private val estado = TextView(ctx).apply {
        textSize = 13f
        setTextColor(0xCCFFFFFF.toInt())
        gravity = Gravity.CENTER
        text = "Conectando con la TDT…"
    }.conFuente()
    private val rotulo = TextView(ctx).apply {
        text = "TDT en directo"
        textSize = 12f
        setTextColor(Color.WHITE)
        maxLines = 1
        setPadding(ctx.dp(10), ctx.dp(14), ctx.dp(10), ctx.dp(6))
        background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), 0))
    }.conFuente(medio = true)
    /** Enseña u oculta el nombre del canal o de la fuente (ajuste «Nombre del canal y la fuente»). */
    fun mostrarRotulo(si: Boolean) { rotulo.visibility = if (si) View.VISIBLE else View.GONE }

    private var canales: List<Canal> = emptyList()
    private var actual = -1
    private var entrada: String? = null
    private var sintonizadores: List<String> = emptyList()
    /** Sin lista de canales: se prueba por número de fila del canal (Live TV usa ~1500). */
    private var idCanal = -1L
    private var intento = 0
    /** Sube en cada encendido y apagado: una lectura del registro que llega tarde no cambia un canal ya distinto. */
    private var vezEncendido = 0
    private val siguiente = Runnable { probarSinCanal() }
    private val vigia = Runnable { if (estado.visibility == View.VISIBLE) otroIntento() }
    /** Ya hubo imagen y se perdió (en el PAP, otra app que reproduce vídeo se queda la vía de vídeo del chip). */
    private var tuvoImagen = false
    private var recuperaciones = 0
    /** Tras perder la imagen se pasa al segundo sintonizador (HW1, el de imagen dentro de imagen) y no se vuelve al HW0. */
    private var enSegundo = false
    private val recuperar = Runnable {
        if (estado.visibility != View.VISIBLE) return@Runnable
        val hw1 = sintonizadores.firstOrNull { it != entrada }
        if (enSegundo || hw1 == null) {
            // Ni el segundo sintonizador: el chip no deja TV y el vídeo de otra app a la vez. Se avisa y no se pelea.
            Log.i(TAG, "sin imagen tampoco en ${hw1 ?: "el segundo sintonizador"}: se deja de intentar")
            estado.text = "La TV y el vídeo de la otra app no caben a la vez"
            return@Runnable
        }
        enSegundo = true
        Log.i(TAG, "se perdió la imagen (otra app con vídeo): se pasa a $hw1")
        val uri = canales.getOrNull(actual)?.let { TvContract.buildChannelUri(it.id) } ?: TvContract.buildChannelUri(idCanal)
        try { tv.tune(hw1, uri) } catch (e: Exception) { Log.w(TAG, "tune en $hw1 falló: $e") }
    }

    init {
        isFocusable = true
        isClickable = true
        clipToOutline = true
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(v: View, o: Outline) = o.setRoundRect(0, 0, v.width, v.height, ctx.dp(14).toFloat())
        }
        elevation = ctx.dp(16).toFloat()
        setBackgroundColor(Color.BLACK)
        addView(tv, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(estado, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(rotulo, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        mostrarRotulo(prefs.getBoolean("tv_rotulo", true))
        // Marco: borde fino, que se enciende del color de la selección con el foco.
        foreground = GradientDrawable().apply { cornerRadius = ctx.dp(14).toFloat(); setStroke(ctx.dp(1), 0x40FFFFFF) }
        setOnFocusChangeListener { v, f ->
            (foreground as GradientDrawable).setStroke(ctx.dp(if (f) 3 else 1), if (f) sel else 0x40FFFFFF)
            v.animate().scaleX(if (f) 1.06f else 1f).scaleY(if (f) 1.06f else 1f).setDuration(200).start()
            outlineSpotShadowColor = if (f) sel else Color.BLACK
            elevation = ctx.dp(if (f) 24 else 16).toFloat()
        }
        tv.setStreamVolume(0f)
        tv.setCallback(object : TvView.TvInputCallback() {
            override fun onVideoAvailable(inputId: String) {
                if (sonda != null) { terminarSonda(1); return }
                Log.i(TAG, "imagen disponible en $inputId")
                tuvoImagen = true
                removeCallbacks(vigia)
                estado.visibility = View.GONE
            }
            override fun onVideoUnavailable(inputId: String, reason: Int) {
                if (sonda != null) {
                    // Sintonizando o cargando: se espera. Solo sonido: es una radio (existe, pero no se guarda).
                    when (reason) {
                        TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING, TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING -> {}
                        TvInputManager.VIDEO_UNAVAILABLE_REASON_AUDIO_ONLY -> terminarSonda(0)
                        else -> terminarSonda(-1)
                    }
                    return
                }
                Log.i(TAG, "sin imagen en $inputId, motivo $reason")
                estado.visibility = View.VISIBLE
                // Sin imagen después de tenerla: otra app con vídeo (YouTube) se ha quedado el sintonizador principal.
                // Se prueba una vez el segundo (02/11: volver al principal era un tira y afloja con YouTube).
                if (RECUPERAR && tuvoImagen && reason != TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING && recuperaciones < MAX_RECUPERAR) {
                    recuperaciones++
                    removeCallbacks(recuperar); postDelayed(recuperar, 2000)
                }
                // Una radio no es un fallo: no se prueba el otro sintonizador ni se dice «la TV no deja».
                if (reason == TvInputManager.VIDEO_UNAVAILABLE_REASON_AUDIO_ONLY) { removeCallbacks(vigia); removeCallbacks(siguiente) }
                estado.text = when (reason) {
                    TvInputManager.VIDEO_UNAVAILABLE_REASON_TUNING -> "Sintonizando…"
                    TvInputManager.VIDEO_UNAVAILABLE_REASON_WEAK_SIGNAL -> "Sin señal"
                    TvInputManager.VIDEO_UNAVAILABLE_REASON_BUFFERING -> "Cargando…"
                    TvInputManager.VIDEO_UNAVAILABLE_REASON_AUDIO_ONLY -> "Radio · solo sonido"
                    else -> "Sin imagen"
                }
            }
            override fun onConnectionFailed(inputId: String) { if (sonda != null) { terminarSonda(-1); return }; Log.w(TAG, "conexión fallida $inputId"); otroIntento() }
            override fun onDisconnected(inputId: String) { if (sonda != null) { terminarSonda(-1); return }; Log.w(TAG, "desconectado $inputId"); otroIntento() }
        })
    }

    /** [fuente]: 0 Antena, 1-3 HDMI, 4 AV. Por defecto, la de la ventanita del inicio. */
    fun encender(fuente: Int = prefs.getInt("tv_fuente", 0), conSonido: Boolean = prefs.getBoolean("tv_sonido", false)) {
        val tim = context.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
        sonido(conSonido)
        if (fuente > 0) { externa(tim, fuente); return }
        entradaExterna = null
        prepararSintonizadores(tim)
        canales = leerCanales(sintonizadores.toSet())
        Log.i(TAG, "sintonizadores=$sintonizadores canales=${canales.size}")
        if (canales.isNotEmpty()) {
            val guardado = prefs.getLong("tv_canal", -1)
            // Primero el canal que se está viendo en la TV (lo que dice el fabricante o el aviso de MediaTek con su
            // número); si no se sabe, el último de la MiniTV. MOOR2, 7/12: con lista de canales salía siempre el de
            // la MiniTV, no el que tenías puesto en la tele.
            val deLaTele = ultimoCanalDelFabricante()?.let { id -> canales.indexOfFirst { it.id == id } }?.takeIf { it >= 0 }
                ?: prefs.getInt(K_ULTIMO, -1).takeIf { it > 0 }?.let { n -> canales.indexOfFirst { it.numero.trim().toIntOrNull() == n } }?.takeIf { it >= 0 }
            actual = deLaTele ?: canales.indexOfFirst { it.id == guardado }.takeIf { it >= 0 } ?: 0
            sintonizar()
        } else if (entrada != null) {
            intento = 0
            idCanal = prefs.getLong("tv_id", 1533)
            // Con la lista propia (Ajustes › Canales de la antena), siempre un canal de ella.
            propios().let { l -> if (l.isNotEmpty() && idCanal !in l) idCanal = l.first() }
            // El mismo canal que se vio la última vez en la TV (Live TV), si sabemos en qué fila está
            // (MediaTek), o directamente si el fabricante lo deja mirar en sus Ajustes (TCL).
            filaDe(prefs.getInt(K_ULTIMO, -1))?.let { idCanal = it }
            ultimoCanalDelFabricante()?.let { idCanal = it }
            // MediaTek sin lista (Xiaomi MOOR2, 7/12): Live TV no avisa al cambiar de canal, así que K_ULTIMO se
            // quedaba con el último que sintonizó Stark TV. Su sintonizador sí apunta en el registro la fila de
            // cada cambio («onTune, channelUri = …/channel/1036»): la última es la que se estaba viendo en la tele.
            // Se lee ANTES de sintonizar (si no, la última sería la nuestra); si tarda más de 2,5 s, se sintoniza lo
            // que había y, si luego llega otra fila, se cambia.
            if (entrada?.startsWith("com.mediatek") == true) {
                val vez = ++vezEncendido
                var puesto = false
                val poner = { fila: Long? ->
                    if (vez == vezEncendido) {
                        val cambia = fila != null && fila != idCanal
                        if (cambia) { Log.i(TAG, "la tele estaba en la fila $fila (registro de MediaTek)"); idCanal = fila!! }
                        if (!puesto || cambia) { puesto = true; intento = 0; probarSinCanal() }
                    }
                }
                postDelayed({ poner(null) }, 2500)
                val app = context.applicationContext
                Thread { val f = ultimaFilaSintonizada(app); post { poner(f) } }.start()
            } else probarSinCanal()
        } else {
            estado.text = "Esta TV no deja ver el sintonizador"
        }
    }

    private fun prepararSintonizadores(tim: TvInputManager?) {
        // Solo los sintonizadores DE VERDAD: alguna app (Google Play Películas, para sus vídeos de muestra)
        // también se anuncia como «sintonizador» sin serlo. Un sintonizador de hardware real acaba en «/HWn»
        // (visto en MediaTek y en TCL); si ninguno sigue esa forma, se prueba con todos (27/11, TCL Smart TV Pro:
        // sin este filtro, por orden alfabético ganaba el de Google y nunca se llegaba al de la TV).
        // Red de seguridad para cuando ninguno acaba en «/HWn» (no debería pasar, pero por si acaso):
        // nunca los de apps que se sabe que no son un sintonizador de verdad.
        val NO_SON = setOf("com.google.android.videos")
        val todos = tim?.tvInputList?.filter { it.type == TvInputInfo.TYPE_TUNER && !it.isPassthroughInput }
            ?.map { it.id }?.filterNot { id -> NO_SON.any { id.startsWith("$it/") } } ?: emptyList()
        val deHardware = todos.filter { it.matches(Regex(".*/HW\\d+$")) }
        sintonizadores = deHardware.ifEmpty { todos }.sorted()
        // El principal primero (HW0).
        entrada = sintonizadores.firstOrNull { it.endsWith("HW0") } ?: sintonizadores.firstOrNull()
    }

    /** Entrada HDMI o AV que se está viendo (null con la antena). */
    private var entradaExterna: String? = null

    /** Sonido de la ventana: apagado por defecto para no pisar al resto. */
    fun sonido(con: Boolean) = tv.setStreamVolume(if (con) 1f else 0f)

    /** HDMI 1-3 o AV: entradas directas (passthrough), no necesitan canal. */
    private fun externa(tim: TvInputManager?, fuente: Int) {
        val todas = tim?.tvInputList ?: emptyList()
        val id = puerto(todas, fuente)?.id
        canales = emptyList()
        entrada = null
        entradaExterna = id
        rotulo.text = nombresFuentes(context).getOrElse(fuente) { "Entrada" }
        if (id == null) { estado.visibility = View.VISIBLE; estado.text = "Esta TV no tiene esa entrada"; return }
        estado.visibility = View.VISIBLE
        estado.text = "Conectando…"
        Log.i(TAG, "entrada externa $id")
        try { tv.tune(id, TvContract.buildChannelUriForPassthroughInput(id)) }
        catch (e: Exception) { estado.text = "La TV no deja mostrar esta entrada aquí" }
    }

    fun apagar() {
        vezEncendido++
        removeCallbacks(recuperar)
        tuvoImagen = false; recuperaciones = 0; enSegundo = false
        removeCallbacks(siguiente)
        removeCallbacks(vigia)
        try { tv.reset() } catch (e: Exception) { }
    }

    /** CH+ / CH−. Sin lista, va al número de fila de al lado. */
    fun cambiarCanal(paso: Int): Boolean {
        if (canales.isEmpty()) {
            if (entrada == null) return false
            val l = propios()
            idCanal = if (l.isNotEmpty()) l[((l.indexOf(idCanal).coerceAtLeast(0) + paso) % l.size + l.size) % l.size]
                else (idCanal + paso).coerceAtLeast(1)
            prefs.edit().putLong("tv_id", idCanal).apply()
            intento = 0
            probarSinCanal()
            return true
        }
        actual = (actual + paso + canales.size) % canales.size
        sintonizar()
        return true
    }

    private fun leerCanales(entradas: Set<String>): List<Canal> = try {
        val l = mutableListOf<Canal>()
        context.contentResolver.query(TvContract.Channels.CONTENT_URI, arrayOf(
            TvContract.Channels._ID, TvContract.Channels.COLUMN_DISPLAY_NUMBER,
            TvContract.Channels.COLUMN_DISPLAY_NAME, TvContract.Channels.COLUMN_INPUT_ID), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val ent = c.getString(3) ?: continue
                if (entradas.isNotEmpty() && ent !in entradas) continue
                l += Canal(c.getLong(0), c.getString(1) ?: "", c.getString(2) ?: "", ent)
            }
        }
        // Por número de canal (1, 2, 3… no 1, 10, 11…).
        l.sortedWith(compareBy({ it.numero.substringBefore('.').toIntOrNull() ?: Int.MAX_VALUE }, { it.numero }))
    } catch (e: Exception) {
        Log.w(TAG, "no se pueden leer los canales: $e")
        emptyList()
    }

    private fun sintonizar() {
        val c = canales.getOrNull(actual) ?: return
        prefs.edit().putLong("tv_canal", c.id).apply()
        rotulo.text = listOf(c.numero, c.nombre).filter { it.isNotBlank() }.joinToString("  ·  ").ifBlank { "TDT en directo" }
        estado.visibility = View.VISIBLE
        estado.text = "Sintonizando…"
        Log.i(TAG, "sintonizando ${c.numero} ${c.nombre} (${c.id}) en ${c.entrada}")
        try {
            tv.tune(c.entrada, TvContract.buildChannelUri(c.id))
        } catch (e: Exception) {
            Log.w(TAG, "tune falló: $e")
            estado.text = "La TV no deja mostrar la TDT aquí"
        }
    }

    private fun probarSinCanal() {
        removeCallbacks(vigia)
        val hw0 = entrada ?: return
        val hw1 = sintonizadores.firstOrNull { it != hw0 } ?: hw0
        val (id, uri) = when (intento) {
            0 -> hw0 to TvContract.buildChannelUri(idCanal)
            1 -> hw1 to TvContract.buildChannelUri(idCanal)
            // Sin canal (null) NO: en esta Thomson hace caer el servicio del sintonizador (com.mediatek.tvinput).
            else -> { estado.visibility = View.VISIBLE; estado.text = "La TV no deja mostrar la TDT aquí"; return }
        }
        val l = propios()
        rotulo.text = when {
            // Solo el número, como en la app de TV. Sin número conocido no se enseña la fila (no es un canal).
            numeros()[idCanal] != null -> "${numeros()[idCanal]}"
            l.isNotEmpty() && idCanal in l -> "${l.indexOf(idCanal) + 1}"
            intento <= 1 -> "TDT"
            else -> "TDT en directo"
        }
        Log.i(TAG, "sin lista de canales: intento $intento en $id con $uri")
        try {
            tv.tune(id, uri)
        } catch (e: Exception) {
            otroIntento()
            return
        }
        // Si en 10 s no hay imagen, se prueba en el otro sintonizador.
        removeCallbacks(vigia)
        postDelayed(vigia, 10_000)
    }

    private fun otroIntento() {
        if (canales.isNotEmpty()) return            // con canales no hay plan B: se queda el aviso
        intento++
        removeCallbacks(vigia)
        removeCallbacks(siguiente)
        post(siguiente)
    }

    // ---------- Búsqueda de canales propia ----------
    // Cuando la TV no deja leer su lista de canales (solo a su app de TV, como esta Thomson), se reconstruye:
    // se sintoniza cada fila de la lista del sistema y se guardan las que dan imagen, en orden. Las radios
    // (solo sonido) se saltan. Se sube desde el canal conocido y luego se baja, hasta 15 filas seguidas sin nada.

    private var sonda: ((Int) -> Unit)? = null
    private val sondaTarde = Runnable { terminarSonda(-1) }
    private var buscando = false

    private fun terminarSonda(r: Int) {
        val s = sonda ?: return
        sonda = null
        removeCallbacks(sondaTarde)
        s(r)
    }

    /** La lista propia guardada (filas del sistema en el orden elegido) y, si se quiere, las radios detrás. */
    fun propios(): List<Long> = filas(K_PROPIOS) + if (conRadios()) radios() else emptyList()

    private fun filas(k: String) = (prefs.getString(k, "") ?: "").split(',').mapNotNull { it.toLongOrNull() }

    /** Las radios encontradas (en el orden de la app de TV si se sabe). */
    fun radios(): List<Long> = filas(K_RADIOS)
    fun conRadios() = prefs.getBoolean(K_CON_RADIOS, false)
    fun ponerRadios(si: Boolean) = prefs.edit().putBoolean(K_CON_RADIOS, si).apply()

    fun guardarPropios(l: List<Long>) = prefs.edit().putString(K_PROPIOS, l.joinToString(",")).apply()

    /** Número de canal (el de la app de TV) de cada fila, si la TV lo dice (MediaTek). */
    fun numeros(): Map<Long, Int> = (prefs.getString(K_NUMEROS, "") ?: "").split(',').mapNotNull { e ->
        val partes = e.split(':')
        if (partes.size != 2) return@mapNotNull null
        val f = partes[0].toLongOrNull() ?: return@mapNotNull null
        val n = partes[1].toIntOrNull() ?: return@mapNotNull null
        f to n
    }.toMap()

    /**
     * La fila que la propia TV dice que está viendo ahora en su app de TV, para la MiniTV y el PAP la sigan sin
     * tener que pasar canal a canal buscándola. En TCL vive en Ajustes del sistema, de lectura libre (sin adb):
     * `recent_play_channel_id` ya es la misma fila que usa Stark TV para sintonizar (comprobado el 27/11).
     * Se amplía con la clave de cada fabricante que se vaya probando.
     */
    private fun ultimoCanalDelFabricante() = ultimoCanalDelFabricante(context)

    /** La fila del canal [numero]; si un canal de TV y una radio lo comparten (número mal leído), gana el de TV. */
    private fun filaDe(numero: Int): Long? {
        if (numero < 0) return null
        val con = numeros().entries.filter { it.value == numero }.map { it.key }
        val tv = filas(K_PROPIOS)
        return con.firstOrNull { it in tv } ?: con.firstOrNull { it !in radios() || conRadios() }
    }

    /** Mientras se busca: el número que anuncia MediaTek para la fila que acaba de dar imagen. */
    private var numeroVisto: ((Int) -> Unit)? = null
    private val avisoNumero = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: Context, i: android.content.Intent) {
            val n = numeroMtk(i) ?: return
            numeroVisto?.let { numeroVisto = null; it(n) }
        }
    }

    /** Busca los canales; [avanza] (fila probada, canales encontrados) y [fin] con la lista nueva (ya guardada). */
    fun buscarCanales(anclaForzada: Long? = null, avanza: (Long, Int) -> Unit, fin: (List<Long>) -> Unit) {
        val tim = context.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
        prepararSintonizadores(tim)
        val hw = entrada ?: return fin(emptyList())
        removeCallbacks(siguiente); removeCallbacks(vigia)
        sonido(false)
        buscando = true
        // Se parte de los números que ya se sabían (de Live TV o de otra búsqueda): una búsqueda no los olvida.
        val nums = leerNumeros(prefs)
        try { context.registerReceiver(avisoNumero, android.content.IntentFilter(AVISO_MTK), Context.RECEIVER_EXPORTED) } catch (e: Exception) { }

        fun empezar(inicio: Long) {
        val vistos = sortedSetOf<Long>()
        val radiosVistas = sortedSetOf<Long>()
        var subiendo = true
        var fallos = 0
        fun cerrar() {
            buscando = false
            try { context.unregisterReceiver(avisoNumero) } catch (e: Exception) { }
            // Un número solo puede ser de una fila: si una radio tiene el de un canal de TV (se leyó mal), se le quita.
            val deTv = vistos.mapNotNull { nums[it] }.toSet()
            radiosVistas.filter { nums[it] in deTv }.forEach { nums.remove(it) }
            // Con número (MediaTek), en el mismo orden que la app de TV; si no, en el orden encontrado.
            val l = vistos.sortedWith(compareBy({ nums[it] ?: Int.MAX_VALUE }, { it }))
            val rs = radiosVistas.sortedWith(compareBy({ nums[it] ?: Int.MAX_VALUE }, { it }))
            if (l.isNotEmpty()) {
                guardarPropios(l)
                prefs.edit().putString(K_RADIOS, rs.joinToString(",")).apply()
                prefs.edit().putString(K_NUMEROS, nums.entries.joinToString(",") { "${it.key}:${it.value}" }).apply()
            }
            Log.i(TAG, "búsqueda de canales: ${l.size} canales y ${rs.size} radios, ${nums.size} con número")
            fin(l)
        }
        // Segunda vuelta solo para los que se quedaron sin número: se espera más (5 s) a MediaTek o a su registro.
        fun segundaVuelta(pendientes: List<Long>, i: Int) {
            if (!buscando) return
            if (i >= pendientes.size) return cerrar()
            val id = pendientes[i]
            avanza(id, vistos.size)
            estado.text = "Número de $id…"
            val sig = Runnable { numeroVisto = null; segundaVuelta(pendientes, i + 1) }
            val reg = Runnable {
                numeroVisto = null
                val app = context.applicationContext
                Thread {
                    val log = Adb.shell(app, "logcat -d -t 800")
                    val n = log?.let { Regex("find channel id(\\d+)==>$id\\b").findAll(it).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() }
                        ?.let { (it shr 18).toInt() }?.takeIf { it in 1..9999 }
                    post { if (n != null) nums[id] = n; segundaVuelta(pendientes, i + 1) }
                }.start()
            }
            numeroVisto = { n -> nums[id] = n; removeCallbacks(reg); post(sig) }
            postDelayed(reg, 5000)
            try { tv.tune(hw, TvContract.buildChannelUri(id)) } catch (e: Exception) { removeCallbacks(reg); post(sig) }
        }
        fun probar(id: Long) {
            if (!buscando) return
            if (id < 1 || fallos >= MAX_FALLOS) {
                if (subiendo) { subiendo = false; fallos = 0; return probar(inicio - 1) }
                return segundaVuelta((vistos + radiosVistas).filter { nums[it] == null }, 0)
            }
            estado.visibility = View.VISIBLE
            estado.text = "Probando $id…"
            sonda = { r ->
                if (r == 1) vistos += id
                if (r == 0) radiosVistas += id
                fallos = if (r >= 0) 0 else fallos + 1
                avanza(id, vistos.size)
                val seguir = Runnable { numeroVisto = null; probar(if (subiendo) id + 1 else id - 1) }
                // Si el aviso no llega a tiempo, el número se saca del registro de MediaTek («find channel id…==>fila»),
                // con la depuración. En otras TVs no hay ni aviso ni registro: el canal se queda sin número.
                val delRegistro = Runnable {
                    numeroVisto = null
                    val app = context.applicationContext
                    Thread {
                        val log = Adb.shell(app, "logcat -d -t 800")
                        val n = log?.let { Regex("find channel id(\\d+)==>$id\\b").findAll(it).lastOrNull()?.groupValues?.get(1)?.toLongOrNull() }
                            ?.let { (it shr 18).toInt() }?.takeIf { it in 1..9999 }
                        post { if (n != null) nums[id] = n; probar(if (subiendo) id + 1 else id - 1) }
                    }.start()
                }
                if (r >= 0) {
                    // Se espera el aviso de MediaTek con su número de canal (1,5 s no siempre bastaba: 15 de 33).
                    numeroVisto = { n -> nums[id] = n; removeCallbacks(delRegistro); post(seguir) }
                    postDelayed(delRegistro, 3000)
                } else post(seguir)
            }
            postDelayed(sondaTarde, ESPERA_SONDA)
            try { tv.tune(hw, TvContract.buildChannelUri(id)) } catch (e: Exception) { terminarSonda(-1) }
        }
        probar(inicio)
        }

        // Antes de la búsqueda fina: encontrar DÓNDE empiezan los canales en esta TV, probando pocas filas muy
        // espaciadas (de la 1 a la 8000, con poca espera cada una). Así no hace falta saber de antemano el rango
        // de cada fabricante (1533 en la Thomson, ~500 en una TCL…): el número que ya funcionó la vez anterior en
        // esta TV se prueba el primero. Al encontrar la primera fila con imagen (o solo sonido: una radio también
        // vale como ancla), ahí empieza la búsqueda fina de siempre.
        if (anclaForzada != null) { empezar(anclaForzada); return }
        val guardado = prefs.getLong("tv_id", -1).takeIf { it > 0 }
        val candidatos = (listOfNotNull(guardado) + listOf(1L, 50L, 150L, 300L, 500L, 800L, 1200L, 1533L, 2000L, 3000L, 5000L, 8000L)).distinct()
        var i = 0
        fun probarAncla() {
            if (!buscando) return
            if (i >= candidatos.size) {
                buscando = false
                try { context.unregisterReceiver(avisoNumero) } catch (e: Exception) { }
                estado.text = "No se encuentra ningún canal en esta TV"
                return fin(emptyList())
            }
            val id = candidatos[i]
            estado.visibility = View.VISIBLE
            estado.text = "Buscando dónde empiezan los canales ($id)…"
            avanza(id, 0)
            sonda = { r -> if (r >= 0) empezar(id) else { i++; probarAncla() } }
            postDelayed(sondaTarde, ESPERA_ANCLA)
            try { tv.tune(hw, TvContract.buildChannelUri(id)) } catch (e: Exception) { terminarSonda(-1) }
        }
        probarAncla()
    }

    fun pararBusqueda() {
        buscando = false; sonda = null; numeroVisto = null; removeCallbacks(sondaTarde)
        try { context.unregisterReceiver(avisoNumero) } catch (e: Exception) { }
    }

    /** Pone en la ventana una fila concreta (para probar un canal de la lista). */
    fun verFila(id: Long) {
        pararBusqueda()
        val tim = context.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
        prepararSintonizadores(tim)
        idCanal = id; intento = 0
        prefs.edit().putLong("tv_id", id).apply()
        probarSinCanal()
    }

    companion object {
        const val TAG = "InicioTV"

        /** Apps de TV en directo de fabricante conocidas, para abrir un canal o preguntarle dónde está. */
        val APPS_TV = listOf("com.mediatek.wwtv.tvcenter", "com.google.android.tv", "com.android.tv", "com.tcl.tv")

        /**
         * La fila que la propia TV dice que está viendo ahora en su app de TV (ver [preguntarAFabricante]). En
         * TCL vive en Ajustes del sistema, de lectura libre (sin adb): `recent_play_channel_id` ya es la misma
         * fila que usa Stark TV para sintonizar (comprobado el 27/11). Se amplía con la clave de cada fabricante.
         */
        private val CLAVES_ULTIMO_CANAL = listOf("recent_play_channel_id")

        /** Última fila que sintonizó el sintonizador MediaTek (Live TV o Stark TV), leída del registro por adb. Bloquea. */
        fun ultimaFilaSintonizada(ctx: Context): Long? {
            val log = Adb.shell(ctx, "logcat -d -v raw") ?: return null
            return Regex("""onTune, channelUri = content://android\.media\.tv/channel/(\d+)""").findAll(log)
                .lastOrNull()?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 }
        }

        fun ultimoCanalDelFabricante(ctx: Context): Long? {
            val cr = ctx.contentResolver
            for (clave in CLAVES_ULTIMO_CANAL) {
                val v = try { android.provider.Settings.System.getLong(cr, clave) } catch (e: Exception) { continue }
                if (v > 0) return v
            }
            return null
        }

        /**
         * En vez de adivinar por dónde empiezan los canales, se le pregunta a la app de TV de la tele: se abre
         * un instante, se lee dónde se ha quedado (el aviso del fabricante de arriba) y se vuelve al inicio.
         * [listo] trae esa fila, o null si no hay ninguna app conocida o no ha dado ninguna pista (entonces la
         * búsqueda cae en probar unas pocas filas sueltas, en [buscarCanales]).
         */
        fun preguntarAFabricante(ctx: Context, listo: (Long?) -> Unit) {
            val intent = appTv(ctx)?.let { Apps.intentDe(ctx, it) }
            if (intent == null) { listo(null); return }
            try { ctx.startActivity(intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            catch (e: Exception) { Log.w(TAG, "preguntar a la app de TV: $e"); listo(null); return }
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                val fila = ultimoCanalDelFabricante(ctx)
                // Traer de vuelta nuestra propia tarea (no relanzar con un intent: con «clearTaskOnLaunch»
                // reiniciaba la pantalla de Ajustes y se perdía el diálogo de «Canales de la antena», 27/11).
                try {
                    (ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager)
                        .appTasks.firstOrNull()?.moveToFront()
                } catch (e: Exception) { Log.w(TAG, "volver tras preguntar: $e") }
                listo(fila)
            }, 1800)
        }

        /**
         * Entrada de la TV para la fuente [fuente] (1-3 HDMI, 4 AV). Solo los puertos: los aparatos que se anuncian
         * por HDMI-CEC salen como entradas «hijas» del suyo y, si se contaran, correrían los números.
         */
        fun puerto(todas: List<TvInputInfo>, fuente: Int): TvInputInfo? {
            val tipo = if (fuente <= 3) TvInputInfo.TYPE_HDMI else TvInputInfo.TYPE_COMPOSITE
            val l = todas.filter { it.type == tipo && it.parentId == null }.sortedBy { it.id }
            return if (fuente <= 3) l.getOrNull(fuente - 1) else l.firstOrNull()
        }

        /**
         * Nombres de las fuentes (Antena, HDMI 1-3, AV) como los ve el usuario: el que se le puso en los ajustes de
         * la TV o el que da el propio aparato por HDMI-CEC («PlayStation 5»), con el puerto al lado. Idea del
         * módulo Sources de CleanYourTV (MIT).
         */
        fun nombresFuentes(ctx: Context): List<String> {
            val tim = ctx.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
            val todas = try { tim?.tvInputList ?: emptyList() } catch (e: Exception) { emptyList() }
            return Ajustes.FUENTES_TV.mapIndexed { i, base ->
                val p = if (i == 0) null else puerto(todas, i) ?: return@mapIndexed base
                if (p == null) return@mapIndexed base
                val propio = try { p.loadCustomLabel(ctx)?.toString() } catch (e: Exception) { null }?.takeIf { it.isNotBlank() && it != base }
                val aparato = todas.firstOrNull { it.parentId == p.id }
                    ?.let { try { it.loadCustomLabel(ctx)?.toString()?.takeIf { s -> s.isNotBlank() } ?: it.loadLabel(ctx).toString() } catch (e: Exception) { null } }
                    ?.takeIf { it.isNotBlank() && it != base }
                val nombre = propio ?: aparato
                if (nombre == null) base else "$nombre ($base)"
            }
        }
        /**
         * Abre la fuente [fuente] (0 Antena, 1-3 HDMI, 4 AV) a pantalla completa con la app de TV de la propia tele,
         * que es la que pone bien la imagen y tiene sus ajustes (tuerca: imagen, sonido, formato). El 1/12 se probó
         * un visor propio de Stark TV y se quitó: salía ampliado y sin esos ajustes. La lentitud de entonces (un
         * minuto) era de cómo estaba la tele (apps desactivadas); tras el reseteo la app de la tele va rápida.
         * Se le dice el paquete de la app de TV: con el launcher de Google activo, el «ver canal» sin paquete se lo
         * podía quedar él.
         */
        /**
         * La app de TV de la tele. Primero las conocidas; si no está ninguna, la que Android dice que abre un canal
         * (MOOR2, 7/12: es com.mitv.livetv y, con solo la lista fija, OK en la MiniTV no hacía nada).
         */
        fun appTv(ctx: Context): String? {
            val pm = ctx.packageManager
            APPS_TV.firstOrNull { Apps.intentDe(ctx, it) != null }?.let { return it }
            val ver = android.content.Intent(android.content.Intent.ACTION_VIEW)
                .setDataAndType(TvContract.buildChannelUri(1), TvContract.Channels.CONTENT_ITEM_TYPE)
            return pm.queryIntentActivities(ver, 0).map { it.activityInfo.packageName }
                .firstOrNull { it != ctx.packageName && it != "android" }
        }

        fun cambiarFuente(ctx: Context, fuente: Int) {
            val tv = appTv(ctx)
            if (fuente > 0 && tv != null) {
                val tim = ctx.getSystemService(Context.TV_INPUT_SERVICE) as? TvInputManager
                val todas = try { tim?.tvInputList ?: emptyList() } catch (e: Exception) { emptyList() }
                val id = puerto(todas, fuente)?.id
                if (id != null) {
                    val ver = android.content.Intent(android.content.Intent.ACTION_VIEW)
                        .setDataAndType(TvContract.buildChannelUriForPassthroughInput(id), TvContract.Channels.CONTENT_ITEM_TYPE)
                        .setPackage(tv).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    try { ctx.startActivity(ver); return } catch (e: Exception) { Log.w(TAG, "abrir fuente $fuente: $e") }
                }
            }
            if (tv == null) { Log.w(TAG, "abrir la TV: esta tele no tiene app de TV"); return }
            // La antena: su app de TV (si no se deja abrir como app, se le pide que muestre el último canal).
            val app = Apps.intentDe(ctx, tv) ?: android.content.Intent(android.content.Intent.ACTION_VIEW)
                .setDataAndType(TvContract.buildChannelUri(ctx.getSharedPreferences("ajustes", Context.MODE_PRIVATE).getLong("tv_canal", 1)),
                    TvContract.Channels.CONTENT_ITEM_TYPE).setPackage(tv)
            try { ctx.startActivity(app.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { Log.w(TAG, "abrir la app de TV: $e") }
        }

        const val K_PROPIOS = "canales_propios"
        const val K_NUMEROS = "canales_numeros"
        const val K_RADIOS = "canales_radios"
        const val K_CON_RADIOS = "canales_con_radios"
        /** Último canal visto en la TV (número de la app de TV), según los avisos de MediaTek. */
        const val K_ULTIMO = "tv_ultimo_numero"
        /** MediaTek anuncia cada cambio de canal con channel_id = número de canal × 2^18 + 129 (visto en la Thomson). */
        const val AVISO_MTK = "mtk.intent.event_update_pf"

        fun numeroMtk(i: android.content.Intent): Int? {
            @Suppress("DEPRECATION")
            val id = i.extras?.get("channel_id")?.toString()?.toLongOrNull() ?: return null
            val n = (id shr 18).toInt()
            return n.takeIf { it in 1..9999 }
        }

        private fun leerNumeros(p: SharedPreferences): MutableMap<Long, Int> = (p.getString(K_NUMEROS, "") ?: "").split(',').mapNotNull { e ->
            val partes = e.split(':')
            if (partes.size != 2) return@mapNotNull null
            val f = partes[0].toLongOrNull() ?: return@mapNotNull null
            val n = partes[1].toIntOrNull() ?: return@mapNotNull null
            f to n
        }.toMap().toMutableMap()

        /** ¿Sabemos ya en qué fila está el canal [numero] de la TV? */
        fun filaConocida(p: SharedPreferences, numero: Int) = numero in leerNumeros(p).values

        /** Apunta que el canal [numero] de la TV está en la fila [fila] (lo aprende al verlo en Live TV). */
        fun aprenderFila(p: SharedPreferences, fila: Long, numero: Int) {
            val m = leerNumeros(p)
            m.entries.removeAll { it.value == numero }
            m[fila] = numero
            p.edit().putString(K_NUMEROS, m.entries.joinToString(",") { "${it.key}:${it.value}" }).apply()
        }
        private const val MAX_FALLOS = 15
        private const val ESPERA_SONDA = 4000L
        // Más corta que ESPERA_SONDA: aquí solo se busca una fila cualquiera con imagen, no todas.
        private const val ESPERA_ANCLA = 2000L
        private const val MAX_RECUPERAR = 2
        /** Apagado (02/11): volver a sintonizar al perder la imagen le quitaba el vídeo a la app de la otra parte del PAP. */
        private const val RECUPERAR = false
    }
}
