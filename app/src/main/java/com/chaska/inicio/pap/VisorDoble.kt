package com.chaska.inicio.pap

import com.chaska.inicio.*

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.widget.FrameLayout

/**
 * PAP con dos fuentes de TV (antena, HDMI, AV) en UNA sola pantalla, sin ventanas libres.
 * En Android 12 de TV (TCL, 4/12) el sistema deja ocultas las ventanas libres: las partes del PAP existían y
 * sonaban, pero no se pintaban. Aquí las dos imágenes van en la misma ventana a pantalla completa.
 * ←/→ (o ↑/↓ en «Arriba y abajo») elige la parte que manejas; CH+/CH− cambian de canal en ella; OK abre el
 * selector y Atrás sale del PAP.
 */
class VisorDoble : Activity() {
    private val ventanas = mutableListOf<VentanaTv>()
    private val aj by lazy { Ajustes(this) }
    private var fuentes = intArrayOf(0, 1)
    private var parte = 1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fuentes = intent.getIntArrayExtra(EXTRA_FUENTES)?.takeIf { it.size == 2 } ?: fuentes
        parte = intent.getIntExtra(EXTRA_PARTE, 1).coerceIn(1, 2)
        Fuentes.actual = aj.fuente
        Tema.color = aj.colorSel
        Tema.opacidad = aj.opacidad
        Tema.oscuridad = aj.oscuridad
        val z = intent.getIntArrayExtra(EXTRA_ZONAS)?.takeIf { it.size == 8 }
        val raiz = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        for (i in 0..1) {
            val ventana = VentanaTv(this, aj.colorSel, aj.p).apply {
                isFocusable = false; onFocusChangeListener = null; foreground = null; elevation = 0f; clipToOutline = false
            }
            ventanas += ventana
            val caja = FrameLayout(this).apply {
                setBackgroundColor(Color.BLACK)
                addView(ventana, FrameLayout.LayoutParams(0, 0, Gravity.CENTER))
            }
            raiz.addView(caja, if (z == null) FrameLayout.LayoutParams(1, 1)
                else FrameLayout.LayoutParams(z[i * 4 + 2], z[i * 4 + 3]).apply { leftMargin = z[i * 4]; topMargin = z[i * 4 + 1] })
            // Sin zonas: mitad y mitad.
            if (z == null) raiz.post {
                val w = raiz.width / 2
                caja.layoutParams = FrameLayout.LayoutParams(w, raiz.height).apply { leftMargin = i * w }
            }
            // La imagen en 16:9 centrada en su parte (bandas negras), como en Visor.
            caja.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
                val w = r - l; val h = b - t
                var vw = w; var vh = w * 9 / 16
                if (vh > h) { vh = h; vw = h * 16 / 9 }
                val p = ventana.layoutParams as FrameLayout.LayoutParams
                if (p.width != vw || p.height != vh) caja.post { p.width = vw; p.height = vh; ventana.layoutParams = p }
            }
        }
        setContentView(raiz)
        actual = this
    }

    /** Cambio de fuente o de reparto desde el selector: se vuelve a montar con lo nuevo. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra(EXTRA_VOLVER, false)) return      // solo volver delante, sin cambiar nada
        setIntent(intent)
        recreate()
    }

    override fun onDestroy() {
        if (actual === this) actual = null
        super.onDestroy()
    }

    // Como FondoPap: mientras se ve, el servicio Teclas recoge la tuerca (selector) y la tuerca mantenida (salir).
    override fun onStart() {
        super.onStart()
        visible = true
        Teclas.filtrarTeclas(true)
        // La imagen de la antena (TCL, 4/12) se va al último hueco de vídeo que se abre: con el HDMI abierto después,
        // salía encima de la Play en la otra mitad. Por eso la antena se enciende la última, cuando el HDMI ya está,
        // y a los pocos segundos se le recuerda su sitio (se encoge 2 px y vuelve).
        val orden = (0..1).sortedBy { if (fuentes[it] == 0) 1 else 0 }
        val (primera, segunda) = orden[0] to orden[1]
        ventanas[primera].encender(fuentes[primera], conSonido = Pap.suena(aj, primera + 1))
        val espera = if (fuentes[segunda] == 0 && fuentes[primera] != 0) 2000L else 0L
        tareas.postDelayed({ if (visible) ventanas[segunda].encender(fuentes[segunda], conSonido = Pap.suena(aj, segunda + 1)) }, espera)
        if (fuentes[segunda] == 0) for (t in listOf(espera + 3000, espera + 7000)) tareas.postDelayed({ if (visible) recolocar(ventanas[segunda]) }, t)
    }

    private val tareas = android.os.Handler(android.os.Looper.getMainLooper())

    private fun recolocar(v: VentanaTv) {
        val p = v.layoutParams as? FrameLayout.LayoutParams ?: return
        if (p.width < 10) return
        p.width -= 2; v.layoutParams = p
        tareas.postDelayed({ p.width += 2; v.layoutParams = p }, 300)
    }

    override fun onStop() {
        visible = false
        tareas.removeCallbacksAndMessages(null)
        Teclas.filtrarTeclas(false)
        ventanas.forEach { it.apagar() }
        super.onStop()
    }

    fun sonido(parte: Int, con: Boolean) = ventanas.getOrNull(parte - 1)?.sonido(con)

    /** La parte que maneja el mando (CH+/CH−). */
    fun manejar(p: Int) { parte = p.coerceIn(1, 2); aj.papParte = parte }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val abajo = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN -> {
                if (abajo) ventanas.getOrNull(parte - 1)?.cambiarCanal(if (e.keyCode == KeyEvent.KEYCODE_CHANNEL_UP) 1 else -1)
                return true
            }
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> { if (abajo) manejar(1); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> { if (abajo) manejar(2); return true }
            // En la TCL la tuerca no llega a ninguna app (se la queda Android): aquí OK abre el selector y Atrás sale.
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { if (e.action == KeyEvent.ACTION_UP) Pap.selector(this); return true }
            KeyEvent.KEYCODE_BACK -> { if (e.action == KeyEvent.ACTION_UP) Pap.cerrar(this, aj); return true }
        }
        return super.dispatchKeyEvent(e)
    }

    companion object {
        /** Fuente de cada parte (0 antena, 1-3 HDMI, …). */
        const val EXTRA_FUENTES = "fuentes"
        /** Sitio de cada parte: izquierda, arriba, ancho y alto de la 1 y luego de la 2. */
        const val EXTRA_ZONAS = "zonas"
        const val EXTRA_PARTE = "parte"
        private const val EXTRA_VOLVER = "volver"
        var actual: VisorDoble? = null
        @Volatile var visible = false
    }
}
