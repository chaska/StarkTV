package com.chaska.inicio.pap

import com.chaska.inicio.*

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager

/**
 * Selector del PAP: capa transparente encima de las dos partes.
 * - Recuadro del color de la selección sobre la parte marcada; ◀ ▶ (▲ ▼ si es arriba y abajo) la cambian.
 * - Debajo de cada parte, su fuente («◀ YouTube ▶»): ▼ baja a ella, ◀ ▶ la cambian, OK la aplica.
 * - Abajo del todo, el círculo con la X: OK cierra el PAP. Mantener Atrás también; Atrás corto vuelve.
 * Mientras está abierto, el mando no toca las apps de debajo.
 *
 * Es una ventana del servicio Teclas (capa de accesibilidad), no una pantalla: así la app que maneja el
 * mando sigue siendo la de debajo y no pierde el foco. Antes era una pantalla sin foco y Android cerraba
 * Stark TV («no responde») cuando una tecla le llegaba a ella, con el PAP descolocado y parado.
 * Las teclas le llegan desde el servicio Teclas.
 */
class SelectorPap private constructor(private val ctx: Context) {
    private val aj = Ajustes(ctx)
    private val wm = ctx.getSystemService(WindowManager::class.java)
    private val principal = Handler(Looper.getMainLooper())
    private val lienzo: Lienzo
    private val ops: List<Pair<String, String>>
    /** Fuente elegida (índice en [ops]) para la parte 1 y la 2, aún sin aplicar. */
    private val elegida = IntArray(2)

    init {
        Fuentes.actual = aj.fuente
        Tema.color = aj.colorSel
        Tema.opacidad = aj.opacidad
        Tema.oscuridad = aj.oscuridad
        ops = Pap.opciones(ctx)
        elegida[0] = ops.indexOfFirst { it.first == aj.papIzq }.coerceAtLeast(0)
        elegida[1] = ops.indexOfFirst { it.first == aj.papDer }.coerceAtLeast(0)
        val (r1, r2) = Pap.limites(ctx, aj.papReparto)
        lienzo = Lienzo(ctx, r1, r2, aj.colorSel, aj.papReparto == 3)
        lienzo.dibujos = listOf(R.drawable.ic_sonido, R.drawable.ic_cerrar, R.drawable.ic_modos).map { ctx.getDrawable(it)!!.mutate() }
        lienzo.apagado = aj.papSonido == 3
        lienzo.marca = Marca(Marca.PARTE, aj.papParte.coerceIn(1, 2))
        pintarNombres()
        lienzo.sonido = Pap.sonidos(aj.papReparto)[aj.papSonido.coerceIn(0, 3)]
        lienzo.modo = Pap.REPARTOS.getOrElse(aj.papReparto) { "" }
    }

    private fun poner(): Boolean = try {
        // Sin foco y sin toques: la app de debajo conserva el mando (algunas, como TDT Live, se van a su
        // inicio si lo pierden). La capa de accesibilidad queda siempre por encima de las apps.
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT)
        wm.addView(lienzo, lp)
        true
    } catch (e: Exception) { Log.w(TAG, "PAP: no se pudo poner el selector: $e"); false }

    /** Quita la capa. */
    fun cerrar() {
        if (actual === this) { actual = null; visible = false }
        try { wm.removeView(lienzo) } catch (e: Exception) { }
    }

    private fun pintarNombres() {
        lienzo.nombres = elegida.map { ops.getOrNull(it)?.second ?: "" }
        lienzo.invalidate()
    }

    private var atrasLargo = false

    /** Teclas que le pasa el servicio Teclas. Siempre se quedan aquí: nunca llegan a la app de debajo. */
    fun tecla(e: KeyEvent): Boolean {
        val ok = e.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || e.keyCode == KeyEvent.KEYCODE_ENTER
        if (lienzo.lista >= 0) return teclaLista(e)
        if (e.action == KeyEvent.ACTION_DOWN) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK) {
                if (e.repeatCount == 1) { atrasLargo = true; cerrarPap() }
                return true
            }
            if (!ok) abajo(e.keyCode)
            return true
        }
        if (e.action == KeyEvent.ACTION_UP) {
            if (e.keyCode == KeyEvent.KEYCODE_BACK) { if (!atrasLargo) volver(aj.papParte); atrasLargo = false; return true }
            if (ok) arriba()
        }
        return true
    }

    /** Lista de MODO abierta: ▲ ▼ eligen, OK aplica, Atrás la cierra sin cambiar nada. */
    private fun teclaLista(e: KeyEvent): Boolean {
        val n = Pap.REPARTOS.size + 1                 // + «Intercambiar lados»
        if (e.action == KeyEvent.ACTION_DOWN) when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> { lienzo.lista = (lienzo.lista - 1 + n) % n; lienzo.invalidate() }
            KeyEvent.KEYCODE_DPAD_DOWN -> { lienzo.lista = (lienzo.lista + 1) % n; lienzo.invalidate() }
        }
        if (e.action == KeyEvent.ACTION_UP) when (e.keyCode) {
            KeyEvent.KEYCODE_BACK -> { lienzo.lista = -1; lienzo.invalidate() }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> aplicarModo(lienzo.lista)
        }
        return true
    }

    /** Un modo de reparto (las ventanas se recolocan solas) o intercambiar lo que va en cada parte. */
    private fun aplicarModo(i: Int) {
        lienzo.lista = -1
        if (i == Pap.REPARTOS.size) {
            aj.papIzq = aj.papDer.also { aj.papDer = aj.papIzq }
            Visor.abiertos.toList().forEach { it.finishAndRemoveTask() }
            VisorWeb.abiertos.toList().forEach { it.finishAndRemoveTask() }
            cerrar()
            Pap.lanzar(ctx, aj, aj.papParte, cambio = true)
            return
        }
        aj.papReparto = i
        cerrar()
        Pap.lanzar(ctx, aj, if (Pap.esPip(i)) 2 else aj.papParte)
    }

    /** La tuerca otra vez con el selector abierto: se cierra y se sigue en la parte de antes. */
    fun seguir() = volver(aj.papParte)

    private fun abajo(code: Int) {
        val m = lienzo.marca
        val ab = aj.papReparto == 3
        val nueva: Marca? = when (code) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val paso = if (code == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                when {
                    m.tipo == Marca.FUENTE -> {
                        val i = m.parte - 1
                        // Una app solo se abre una vez: la que ya está en la otra parte se salta (si no, el colocador
                        // la llevaba de una mitad a la otra sin parar, 02/11). TV y YouTube (web) sí se repiten.
                        val otra = ops.getOrNull(elegida[1 - i])?.first
                        var n = 0
                        do { elegida[i] = (elegida[i] + paso + ops.size) % ops.size; n++ }
                        while (n < ops.size && ops[elegida[i]].first == otra && Adb.esPaquete(otra ?: ""))
                        pintarNombres(); m
                    }
                    m.tipo == Marca.PARTE && !ab -> Marca(Marca.PARTE, if (paso > 0) 2 else 1)
                    m.tipo == Marca.CERRAR && paso < 0 -> Marca(Marca.ALTAVOZ, m.parte)
                    m.tipo == Marca.CERRAR && paso > 0 -> Marca(Marca.MODO, m.parte)
                    m.tipo == Marca.ALTAVOZ && paso > 0 -> Marca(Marca.CERRAR, m.parte)
                    m.tipo == Marca.MODO && paso < 0 -> Marca(Marca.CERRAR, m.parte)
                    else -> m
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> when {
                m.tipo == Marca.PARTE -> Marca(Marca.FUENTE, m.parte)
                m.tipo == Marca.FUENTE && ab && m.parte == 1 -> Marca(Marca.PARTE, 2)
                m.tipo == Marca.FUENTE -> Marca(Marca.CERRAR, m.parte)
                else -> m
            }
            KeyEvent.KEYCODE_DPAD_UP -> when {
                m.tipo == Marca.CERRAR || m.tipo == Marca.ALTAVOZ || m.tipo == Marca.MODO -> Marca(Marca.FUENTE, m.parte)
                m.tipo == Marca.FUENTE -> Marca(Marca.PARTE, m.parte)
                m.tipo == Marca.PARTE && ab && m.parte == 2 -> Marca(Marca.FUENTE, 1)
                else -> m
            }
            else -> null
        }
        if (nueva != null) lienzo.marca = nueva
    }

    private fun arriba() {
        val m = lienzo.marca
        when (m.tipo) {
            Marca.CERRAR -> cerrarPap()
            Marca.MODO -> { lienzo.lista = aj.papReparto.coerceIn(0, Pap.REPARTOS.size - 1); lienzo.invalidate() }
            Marca.ALTAVOZ -> {
                // Izquierda → derecha → las dos → apagado.
                aj.papSonido = (aj.papSonido.coerceIn(0, 3) + 1) % 4
                lienzo.sonido = Pap.sonidos(aj.papReparto)[aj.papSonido]
                lienzo.apagado = aj.papSonido == 3
                lienzo.invalidate()
                Pap.aplicarSonido(ctx, aj)
            }
            Marca.FUENTE -> aplicarFuente(m.parte)
            else -> volver(m.parte)
        }
    }

    /** Cambia lo que va en una parte y deja manejándola. Si antes era TV, se cierra su visor. */
    private fun aplicarFuente(parte: Int) {
        val clave = ops.getOrNull(elegida[parte - 1])?.first ?: return
        val antes = if (parte == 1) aj.papIzq else aj.papDer
        if (clave != antes) {
            if (parte == 1) aj.papIzq = clave else aj.papDer = clave
            Visor.abiertos.filter { it.parte == parte }.forEach { it.finishAndRemoveTask() }
            VisorWeb.abiertos.filter { it.parte == parte }.forEach { it.finishAndRemoveTask() }
        }
        volver(parte, cambio = clave != antes)
    }

    /**
     * Deja manejando [parte]. Si solo se cambia de parte, no se vuelve a abrir nada: se pone delante
     * la ventana de esa parte (la busca por adb) y el mando va con ella. Si cambió su fuente, se abre.
     */
    private fun volver(parte: Int, cambio: Boolean = false) {
        if (cambio) { cerrar(); Pap.lanzar(ctx, aj, parte, cambio = true); return }
        aj.papParte = parte
        Pap.aplicarSonido(ctx, aj)
        // PAP de dos TV en una sola pantalla: no hay ventanas que poner delante, solo cambia la parte que se maneja.
        VisorDoble.actual?.let { it.manejar(parte); principal.postDelayed({ cerrar() }, 250); return }
        // La capa se queda puesta hasta que la parte elegida está delante: si se quitaba antes, el mando seguía en la
        // otra parte y el OK siguiente le llegaba a ella (02/11). Mientras, las teclas se las queda el selector.
        val b = Pap.busqueda(if (parte == 1) aj.papIzq else aj.papDer, parte)
        Thread {
            val t = Adb.tareas(ctx)?.let { Pap.buscar(it, b) }
            principal.post {
                if (t != null) Pap.alFrente(ctx, t.id) else Pap.traerParte(ctx, aj, parte)    // sin adb: se vuelve a abrir
                principal.postDelayed({ cerrar() }, 250)
            }
        }.start()
    }

    private fun cerrarPap() {
        cerrar()
        Pap.cerrar(ctx, aj)
    }

    companion object {
        private const val TAG = "InicioTV"
        @Volatile var visible = false
        var actual: SelectorPap? = null

        /** Abre el selector (o lo deja si ya está). Necesita el servicio Teclas: sin él no le llegarían las teclas. */
        fun abrir(): Boolean {
            if (actual != null) return true
            val servicio = Teclas.servicio ?: return false
            if (!Pap.lanzadoEnEsteProceso) { Ajustes(servicio).papActivo = false; return false }
            val s = SelectorPap(servicio)
            if (!s.poner()) return false
            actual = s; visible = true
            return true
        }
    }

    /** Qué está marcado: una parte, la fuente de una parte o el círculo de cerrar. */
    private data class Marca(val tipo: Int, val parte: Int) {
        companion object { const val PARTE = 0; const val FUENTE = 1; const val CERRAR = 2; const val ALTAVOZ = 3; const val MODO = 4 }
    }

    /** Dibuja los dos recuadros, la fuente bajo cada uno, el círculo con la X y la leyenda. */
    private class Lienzo(ctx: Context, r1: Rect, r2: Rect, private val sel: Int, private val arribaAbajo: Boolean) : View(ctx) {
        private val d = resources.displayMetrics.density
        private val partes = listOf(RectF(r1), RectF(r2)).onEach { it.inset(6 * d, 6 * d) }
        var marca = Marca(Marca.PARTE, 1)
            set(v) { field = v; invalidate() }
        var nombres: List<String> = listOf("", "")
        var sonido = ""
        /** Altavoz, X y modos (de la lámina de iconos). */
        var dibujos: List<android.graphics.drawable.Drawable> = emptyList()
        var apagado = false
        var modo = ""
        /** Lista de MODO abierta: índice marcado; -1 cerrada. */
        var lista = -1
        private val pMarco = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 4 * d }
        private val pHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 10 * d; maskFilter = BlurMaskFilter(12 * d, BlurMaskFilter.Blur.NORMAL)
        }
        private val pRelleno = Paint(Paint.ANTI_ALIAS_FLAG)
        private val pX = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3.5f * d; strokeCap = Paint.Cap.ROUND }
        private val pTexto = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = 15 * d; textAlign = Paint.Align.CENTER
            typeface = Fuentes.normal(ctx); setShadowLayer(6 * d, 0f, d, Color.BLACK)
        }
        private val pFuente = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 16 * d; textAlign = Paint.Align.CENTER; typeface = Fuentes.medio(ctx)
        }
        private val pFondoTexto = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3000000.toInt() }

        init { setLayerType(LAYER_TYPE_SOFTWARE, null) }     // para el halo difuminado

        override fun onDraw(c: Canvas) {
            val radio = 14 * d
            partes.forEachIndexed { i, r ->
                val parte = i + 1
                val activa = marca.tipo == Marca.PARTE && marca.parte == parte
                if (activa) { pHalo.color = conAlfa(sel, 0xB0); c.drawRoundRect(r, radio, radio, pHalo) }
                pMarco.color = if (activa) sel else 0x55FFFFFF
                pMarco.strokeWidth = (if (activa) 4f else 1.5f) * d
                c.drawRoundRect(r, radio, radio, pMarco)
                pastilla(c, r, parte)
            }
            // Abajo, entre las dos partes: altavoz · X · modos, con los iconos de la lámina.
            val cx = width / 2f
            val cy = height - 96 * d
            val rc = 28 * d
            val ax = cx - 78 * d
            val mx = cx + 78 * d
            circulo(c, ax, cy, rc, 0, marca.tipo == Marca.ALTAVOZ, apagado)
            circulo(c, cx, cy, rc, 1, marca.tipo == Marca.CERRAR, false)
            circulo(c, mx, cy, rc, 2, marca.tipo == Marca.MODO, false)
            pFuente.color = Color.WHITE
            val ty0 = cy + rc * 1.3f + 18 * d
            c.drawText(sonido, ax, ty0, pFuente)
            c.drawText("Salir", cx, ty0, pFuente)
            c.drawText("Modo", mx, ty0, pFuente)
            if (lista >= 0) dibujarLista(c, mx, cy - rc - 30 * d)
            // Leyenda.
            val flechas = if (arribaAbajo) "▲ ▼" else "◀ ▶"
            val texto = "$flechas elige · ▼ cambia la fuente · OK aplica · Tuerca: volver · Mantén la tuerca o pulsa la X: salir"
            val ty = 40 * d
            val w = pTexto.measureText(texto) / 2 + 16 * d
            c.drawRoundRect(cx - w, ty - 22 * d, cx + w, ty + 10 * d, 14 * d, 14 * d, pFondoTexto)
            c.drawText(texto, cx, ty, pTexto)
        }

        /** Un círculo de abajo: halo del color de la selección si está marcado, y su icono dentro. */
        private fun circulo(c: Canvas, x: Float, y: Float, rc: Float, i: Int, marcado: Boolean, tenue: Boolean) {
            val dib = dibujos.getOrNull(i) ?: return
            val lado = (rc * if (marcado) 2.5f else 1.9f).toInt()
            val an = lado * dib.intrinsicWidth / dib.intrinsicHeight.coerceAtLeast(1)
            dib.setBounds((x - an / 2).toInt(), (y - lado / 2).toInt(), (x + an / 2).toInt(), (y + lado / 2).toInt())
            dib.alpha = when { tenue -> 90; marcado -> 255; else -> 170 }
            dib.draw(c)
            if (tenue) { pX.color = 0xFFE5484D.toInt(); c.drawLine(x - rc * .6f, y + rc * .6f, x + rc * .6f, y - rc * .6f, pX) }
        }

        /** Lista de MODO encima del círculo: los repartos y «Intercambiar lados». */
        private fun dibujarLista(c: Canvas, cx: Float, abajo: Float) {
            val items = Pap.REPARTOS + "Intercambiar lados"
            val alto = 34 * d
            val ancho = 260 * d
            val arriba = abajo - alto * items.size - 16 * d
            val x = (cx - ancho / 2).coerceAtMost(width - ancho - 16 * d)
            pFondoTexto.color = 0xE6141823.toInt()
            c.drawRoundRect(RectF(x, arriba, x + ancho, abajo), 16 * d, 16 * d, pFondoTexto)
            pFondoTexto.color = 0xB3000000.toInt()
            items.forEachIndexed { i, t ->
                val y = arriba + 8 * d + i * alto
                if (i == lista) {
                    pRelleno.color = sel
                    c.drawRoundRect(RectF(x + 6 * d, y, x + ancho - 6 * d, y + alto - 4 * d), 12 * d, 12 * d, pRelleno)
                }
                pFuente.color = if (i == lista) Color.BLACK else if (t == modo) sel else Color.WHITE
                c.drawText(t, x + ancho / 2, y + alto * .62f, pFuente)
            }
        }

        /** «◀ YouTube ▶» abajo dentro de la parte; brilla cuando está marcada. */
        private fun pastilla(c: Canvas, r: RectF, parte: Int) {
            val marcada = marca.tipo == Marca.FUENTE && marca.parte == parte
            val texto = if (marcada) "◀   ${nombres.getOrElse(parte - 1) { "" }}   ▶" else nombres.getOrElse(parte - 1) { "" }
            val w = pFuente.measureText(texto) / 2 + 18 * d
            val cx = r.centerX()
            // Si la parte de abajo toca el borde inferior, la pastilla se sube para no chocar con la X.
            val base = if (r.bottom > height - 110 * d) r.bottom - 120 * d else r.bottom - 22 * d
            val p = RectF(cx - w, base - 24 * d, cx + w, base + 12 * d)
            if (marcada) { pHalo.color = conAlfa(sel, 0xC0); c.drawRoundRect(p, 18 * d, 18 * d, pHalo) }
            pRelleno.color = if (marcada) sel else 0xCC1A1D26.toInt()
            c.drawRoundRect(p, 18 * d, 18 * d, pRelleno)
            pFuente.color = if (marcada) Color.BLACK else Color.WHITE
            c.drawText(texto, cx, base, pFuente)
        }
    }
}
