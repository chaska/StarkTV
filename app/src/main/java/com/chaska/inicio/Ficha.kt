package com.chaska.inicio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.drawable.Drawable
import android.os.SystemClock
import android.view.View
import android.view.animation.OvershootInterpolator

/**
 * Ficha de app en 3D: degradado de su color, brillo de cristal arriba, sombra, y con el foco
 * se levanta, se inclina hacia donde vas, se enciende un halo de su color, le da la vuelta una luz
 * por el borde y le cruza un destello. Debajo, su reflejo en el suelo.
 * Todo se dibuja a mano: sin imágenes ni librerías.
 */
class Ficha(
    ctx: Context,
    val paquete: String?,               // null = la ficha de Favoritos
    tam: Int,
    private val conReflejo: Boolean,
    private val conNombre: Boolean,
    private val animado: Boolean,
) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val esFav = paquete == null
    /** Ficha especial que empieza el PAP (ajuste «PAP en el dock»). */
    private val esPap = paquete == PAP
    /** Ficha especial «casa» (ajuste «Ocultar el dock»): enseña y esconde el resto del dock. */
    private val esCasa = paquete == CASA
    /** Ficha especial que abre el selector de entrada de la TV (ajuste «Entrada en el dock»): ver [VentanaTv.cambiarFuente]. */
    private val esEntrada = paquete == ENTRADA
    /** Las tres fichas especiales son solo un icono, sin banner ni degradado de una app de verdad. */
    private val esSoloIcono = esPap || esCasa || esEntrada
    private val ancho = ANCHOS[tam.coerceIn(0, 3)] * d * (if (esFav || esCasa) 0.66f else 1f)
    private val alto = ANCHOS[tam.coerceIn(0, 3)] * d * 9f / 16f
    /** El halo va en proporción a la ficha: en micro es pequeño, en grande más amplio (1 = tamaño mediano). */
    private val pad = margen(tam) * d                 // sitio para el halo y para crecer con el foco
    private val prop = pad / (26f * d)
    private val radio = 12f * d
    private val altoNombre = if (conNombre) 22f * d else 0f
    private val altoReflejo = if (conReflejo) alto * 0.4f else 0f
    private val r = RectF(pad, pad, pad + ancho, pad + alto)
    /** Rectángulo de la ficha dentro de la vista (sin el margen del halo). */
    val zona: RectF get() = RectF(r)
    private val rGiro = RectF(r).apply { inset(-3f * d, -3f * d) }
    private val camino = Path().apply { addRoundRect(r, radio, radio, Path.Direction.CW) }

    val nombre: String = when { paquete == null -> "Favoritos"; esPap -> "PAP"; esCasa -> "Dock"; esEntrada -> "Entrada"; else -> Apps.nombre(ctx, paquete) }
    private val banner: Drawable? = if (esSoloIcono) null else paquete?.let { Apps.banner(ctx, it) }
    private val icono: Drawable? = if (banner == null && !esSoloIcono) paquete?.let { Apps.icono(ctx, it) } else null
    val color: Int = when { esFav -> 0xFFE0A949.toInt(); esPap -> 0xFF3A6FD8.toInt(); esCasa -> 0xFF2F86FF.toInt(); esEntrada -> 0xFF3AA1D8.toInt(); else -> colorMedio(banner ?: icono) }
    /** Dibujo de las fichas que son solo un icono (PAP, casa y entrada): PAP y casa traen el suyo de siempre;
     * entrada se dibuja a mano (Icono), como el resto de iconos de línea de la interfaz. */
    private val iconoPap: Drawable = if (esEntrada) Icono(Icono.Tipo.TV, Color.WHITE, 48) else ctx.getDrawable(when {
        esCasa -> R.drawable.ic_casa
        com.chaska.inicio.pap.Pap.esPip(Ajustes(ctx).papReparto) -> R.drawable.ic_pip
        else -> R.drawable.ic_pap
    })!!.mutate()

    var esFavorita = false
        set(v) { field = v; invalidate() }
    var levantada = false
        set(v) { field = v; aplicarFoco() }
    var alEnfocar: ((Ficha) -> Unit)? = null

    private var halo: Bitmap? = null
    private var animador: ValueAnimator? = null

    private val pSombra = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF101014.toInt()
        setShadowLayer(14f * d, 0f, 8f * d, 0xA0000000.toInt())
    }
    private val pFondo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        shader = if (esFav) LinearGradient(r.left, r.top, r.right, r.bottom,
            intArrayOf(0xFFFFE3A3.toInt(), 0xFFE0A949.toInt(), 0xFF8A5A16.toInt(), 0xFF5C3B0C.toInt()),
            floatArrayOf(0f, .3f, .75f, 1f), Shader.TileMode.CLAMP)
        else LinearGradient(r.left, r.top, r.right, r.bottom,
            intArrayOf(mezclar(this@Ficha.color, Color.WHITE, .4f), this@Ficha.color, mezclar(this@Ficha.color, Color.BLACK, .45f)),
            floatArrayOf(0f, .38f, 1f), Shader.TileMode.CLAMP)
    }
    private val pBrillo = Paint().apply {
        shader = LinearGradient(0f, r.top, 0f, r.top + alto * .5f,
            intArrayOf(0x52FFFFFF, 0x0FFFFFFF, 0), floatArrayOf(0f, .84f, 1f), Shader.TileMode.CLAMP)
    }
    private val pSombraInt = Paint().apply {
        shader = LinearGradient(0f, r.bottom - alto * .45f, 0f, r.bottom, 0, 0x59000000, Shader.TileMode.CLAMP)
    }
    private val pApagado = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x24000000 }
    private val pBorde = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = d; color = 0x2EFFFFFF }
    private val pBordeFoco = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2.2f * d; color = 0xD9FFFFFF.toInt() }
    private val giroShader = SweepGradient(r.centerX(), r.centerY(),
        intArrayOf(0, 0, mezclar(color, Color.WHITE, .6f), Color.WHITE, 0), floatArrayOf(0f, .62f, .78f, .84f, .92f))
    private val matrizGiro = Matrix()
    private val pGiro = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f * d; shader = giroShader }
    private val anchoDestello = ancho * .35f
    private val destelloShader = LinearGradient(0f, 0f, anchoDestello, 0f, intArrayOf(0, 0x73FFFFFF, 0), null, Shader.TileMode.CLAMP)
    private val matrizDestello = Matrix()
    /** El destello se pinta con la forma de la ficha (sin recortes: un recorte redondeado en cada fotograma es caro). */
    private val pDestello = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = destelloShader }
    /**
     * Con la luz en marcha, todo lo que no se mueve (halo, reflejo, cuerpo, borde) se pinta una vez en esta imagen
     * y en cada fotograma solo se copia y se pinta encima la luz. Antes se redibujaba la ficha entera 36 veces por
     * segundo (medido 02/11: 115 % de un núcleo). Se pinta al tamaño al que se ve enfocada (×1,13): así cada punto de
     * la imagen cae en un punto de la pantalla y no se ve borrosa ni con dientes.
     */
    private var estatico: Bitmap? = null
    private val dstEstatico = RectF()
    /** Con suavizado: sin él, al copiar la imagen las esquinas redondeadas salían en escalera. */
    private val pEstatico = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val arribaReflejo = r.bottom + 4f * d + altoNombre
    private val pDesvanecer = Paint().apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        shader = LinearGradient(0f, arribaReflejo, 0f, arribaReflejo + altoReflejo.coerceAtLeast(1f) * .75f, 0x38000000, 0, Shader.TileMode.CLAMP)
    }
    private val pTexto = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (esFav) 0xFF2B1A03.toInt() else Color.WHITE
        textSize = alto * .16f
        textAlign = Paint.Align.CENTER
        typeface = Fuentes.medio(ctx)
        if (esFav) setShadowLayer(d, 0f, d, 0x99FFF0C8.toInt()) else setShadowLayer(4f * d, 0f, d, 0x73000000)
    }
    private val estrella = Icono(Icono.Tipo.ESTRELLA_LLENA, 0xFFF2A93B.toInt(), 0).apply {
        val l = (alto * .16f).toInt()
        val x = (r.right - 8f * d - l).toInt()
        val y = (r.top + 7f * d).toInt()
        setBounds(x, y, x + l, y + l)
    }
    private val estrellaFav = Icono(Icono.Tipo.ESTRELLA, 0xFF3A2405.toInt(), 0).apply {
        val l = (alto * .3f).toInt()
        val x = (r.centerX() - l / 2).toInt()
        val y = (r.centerY() - alto * .3f).toInt()
        setBounds(x, y, x + l, y + l)
    }
    private val pNombre = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Fuentes.normal(ctx)
        color = 0xB8FFFFFF.toInt()
        textSize = 12f * d
        textAlign = Paint.Align.CENTER
        setShadowLayer(4f * d, 0f, d, 0xCC000000.toInt())
    }

    init {
        isFocusable = true
        isClickable = true
        isLongClickable = true
        contentDescription = nombre
        cameraDistance = 9000f * d
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val abajo = maxOf(pad, 4f * d + altoNombre + altoReflejo)
        setMeasuredDimension((ancho + 2 * pad).toInt(), (r.bottom + abajo).toInt())
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        pivotX = r.centerX()
        pivotY = r.centerY()
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        aplicarFoco()
        if (gainFocus) alEnfocar?.invoke(this)
    }

    override fun onDetachedFromWindow() {
        parar()
        super.onDetachedFromWindow()
    }

    private fun aplicarFoco() {
        val activo = isFocused || levantada
        estatico?.recycle(); estatico = null
        // La casa, el PAP y la entrada no crecen enteros: crece solo su dibujo (en onDraw), así el nombre no se mueve de la fila.
        val soloIcono = esSoloIcono && !levantada
        val s = if (levantada) 1.16f else if (activo && !soloIcono) 1.13f else 1f
        if (soloIcono) invalidate()
        animate()
            .scaleX(s).scaleY(s)
            // La casa, el PAP y la entrada son solo un icono: crecen en su sitio para no salirse de la línea del dock.
            .translationY(if (levantada) -22f * d else if (activo && !esSoloIcono) -10f * d else 0f)
            .rotationX(if (levantada) 9f else if (activo && !esSoloIcono) 5f else 0f)
            .rotationY(if (activo) -2.5f * inclinacionActual else 0f)
            .translationZ(if (activo) 12f * d else 0f)
            .setDuration(280)
            .setInterpolator(OvershootInterpolator(1.3f))
            .start()
        if (activo) {
            if (halo == null) halo = crearHalo()
            // La casa, el PAP y la entrada no dibujan la luz que gira: sin esto se repintaban 50 veces por segundo
            // para nada (medido 02/11: 50 % de procesador con la casa seleccionada y el inicio quieto).
            if (animado && !esSoloIcono) arrancar() else parar()
        } else {
            parar()
            halo?.recycle()
            halo = null
        }
        invalidate()
    }

    /**
     * La luz que gira y el destello se mueven a 30 fotogramas por segundo, no a 60: cada fotograma obliga a Android
     * a componer toda la pantalla (36 ms en esta TV) y a una luz suave no se le nota (medido 02/11).
     */
    private val tic = object : Runnable {
        override fun run() { if (animador != null) { invalidate(); postDelayed(this, 1000L / FPS_LUZ) } }
    }

    private fun arrancar() {
        if (animador != null) return
        animador = ValueAnimator.ofFloat(0f, 1f)          // solo marca que la luz está en marcha
        removeCallbacks(tic); post(tic)
    }

    private fun parar() {
        animador = null
        removeCallbacks(tic)
    }

    /** El halo se pinta una vez en un bitmap (el desenfoque es caro) y luego solo se copia. */
    private fun crearHalo(): Bitmap {
        val b = Bitmap.createBitmap((ancho + 2 * pad).toInt(), (alto + 2 * pad).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val tono = mezclar(color, Color.WHITE, .25f)
        p.color = tono; p.alpha = 105; p.maskFilter = BlurMaskFilter(15f * d * prop, BlurMaskFilter.Blur.NORMAL)
        c.drawRoundRect(RectF(r).apply { inset(-4f * d * prop, -4f * d * prop) }, radio, radio, p)
        p.color = tono; p.alpha = 170; p.maskFilter = BlurMaskFilter(6f * d * prop, BlurMaskFilter.Blur.NORMAL)
        c.drawRoundRect(RectF(r).apply { inset(-2f * d * prop, -2f * d * prop) }, radio, radio, p)
        return b
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        estatico?.recycle(); estatico = null
        cuerpoCache?.recycle(); cuerpoCache = null
    }

    /**
     * El recorte de esquinas (`clipPath`) de `cuerpo()` no se suaviza con aceleración por hardware en GPUs
     * antiguas (Mali-470 de una Xiaomi, Android 9, visto el 28/11: esquinas en escalera). `cuerpo()` no cambia
     * en la vida de la ficha (icono, color y texto son fijos), así que se pinta UNA vez en un bitmap por software
     * (ahí el recorte siempre sale suave) y luego solo se copia.
     */
    private var cuerpoCache: Bitmap? = null
    private fun cuerpoBitmap(): Bitmap? {
        cuerpoCache?.let { return it }
        if (width <= 0 || height <= 0) return null
        val b = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        cuerpo(Canvas(b))
        cuerpoCache = b
        return b
    }

    private fun pintarEstatico(): Bitmap? {
        if (width <= 0 || height <= 0) return null
        val b = Bitmap.createBitmap((width * NITIDEZ).toInt(), (height * NITIDEZ).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.scale(NITIDEZ, NITIDEZ)
        halo?.let { c.drawBitmap(it, 0f, 0f, null) }
        if (conReflejo) reflejo(c)
        c.drawRoundRect(r, radio, radio, pSombra)
        cuerpo(c)
        c.drawRoundRect(r, radio, radio, pBordeFoco)
        return b
    }

    override fun onDraw(c: Canvas) {
        val activo = isFocused || levantada
        if (esSoloIcono) {
            // Solo el dibujo, tan grande como la ficha; el nombre («PAP», «Dock», «Entrada») va debajo si está activado.
            // Seleccionado, el dibujo crece un 15 % hacia arriba desde la base de la fila.
            val h = alto * if (activo) 1.15f else 1f
            val an = h * iconoPap.intrinsicWidth / iconoPap.intrinsicHeight.coerceAtLeast(1)
            val x = r.centerX() - an / 2
            iconoPap.setBounds(x.toInt(), (r.bottom - h).toInt(), (x + an).toInt(), r.bottom.toInt())
            iconoPap.alpha = if (activo) 255 else 210
            iconoPap.draw(c)
            if (conNombre) c.drawText(nombre, r.centerX(), r.bottom + 17f * d, pNombre)
            return
        }
        if (activo && animado && animador != null) {
            // Con la luz en marcha: la parte quieta, ya pintada, y encima solo lo que se mueve.
            val e = estatico ?: pintarEstatico()?.also { estatico = it }
            if (e != null) {
                dstEstatico.set(0f, 0f, width.toFloat(), height.toFloat())
                c.drawBitmap(e, null, dstEstatico, pEstatico)
                giro(c); destello(c)
                if (esFavorita) estrella.draw(c)
                if (conNombre) c.drawText(nombre, r.centerX(), r.bottom + 17f * d, pNombre)
                return
            }
        }
        if (activo) halo?.let { c.drawBitmap(it, 0f, 0f, null) }
        if (conReflejo) reflejo(c)
        c.drawRoundRect(r, radio, radio, pSombra)
        cuerpoBitmap()?.let { c.drawBitmap(it, 0f, 0f, pEstatico) } ?: cuerpo(c)
        if (!activo) c.drawPath(camino, pApagado)
        c.drawRoundRect(r, radio, radio, if (activo) pBordeFoco else pBorde)
        if (activo && animado) { giro(c); destello(c) }
        if (esFavorita) estrella.draw(c)
        if (conNombre) c.drawText(nombre, r.centerX(), r.bottom + 17f * d, pNombre)
    }

    private fun cuerpo(c: Canvas) {
        c.save()
        c.clipPath(camino)
        c.drawRect(r, pFondo)
        when {
            banner != null -> {
                banner.setBounds(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt())
                banner.draw(c)
            }
            esPap -> {
                val l = (alto * .5f).toInt()
                val an = l * 5 / 4
                val x = (r.centerX() - an / 2).toInt()
                val y = (r.centerY() - alto * .38f).toInt()
                iconoPap.setBounds(x, y, x + an, y + l)
                iconoPap.draw(c)
                c.drawText("PAP", r.centerX(), r.centerY() + alto * .28f, pTexto.apply { textSize = alto * .15f })
            }
            esFav -> {
                val y = r.centerY()
                estrellaFav.draw(c)
                c.drawText("Favoritos", r.centerX(), y + alto * .28f, pTexto.apply { textSize = alto * .15f })
            }
            else -> {
                val lado = (alto * .42f).toInt()
                val x = (r.centerX() - lado / 2).toInt()
                val y = (r.top + alto * .14f).toInt()
                icono?.setBounds(x, y, x + lado, y + lado)
                icono?.draw(c)
                c.drawText(nombre, r.centerX(), r.bottom - alto * .14f, pTexto)
            }
        }
        c.drawRect(r, pBrillo)
        c.drawRect(r, pSombraInt)
        c.restore()
    }

    /** La ficha dada la vuelta bajo ella, cada vez más transparente: el suelo brillante. */
    private fun reflejo(c: Canvas) {
        val arriba = arribaReflejo
        val abajo = arriba + altoReflejo
        // La capa se redondea a píxeles enteros: el borrado cubre de más para que no quede ninguna fila sin difuminar.
        val capa = c.saveLayer(0f, kotlin.math.floor(arriba), width.toFloat(), kotlin.math.ceil(abajo), null)
        c.save()
        c.scale(1f, -1f, 0f, (r.bottom + arriba) / 2f)
        cuerpoBitmap()?.let { c.drawBitmap(it, 0f, 0f, pEstatico) } ?: cuerpo(c)
        c.restore()
        c.drawRect(0f, arriba - 2f, width.toFloat(), abajo + 2f, pDesvanecer)
        c.restoreToCount(capa)
    }

    private fun giro(c: Canvas) {
        val ang = (SystemClock.uptimeMillis() % 3200) / 3200f * 360f
        matrizGiro.setRotate(ang, r.centerX(), r.centerY())
        giroShader.setLocalMatrix(matrizGiro)
        c.drawRoundRect(rGiro, radio + 3f * d, radio + 3f * d, pGiro)
    }

    private fun destello(c: Canvas) {
        val f = (SystemClock.uptimeMillis() % 2800) / 2800f
        if (f > .55f) return
        val x = r.left - anchoDestello * 1.5f + (f / .55f) * (ancho + anchoDestello * 3f)
        // La banda inclinada va en el degradado; fuera de ella es transparente, así basta con pintar la ficha.
        matrizDestello.setSkew(-.36f, 0f)
        matrizDestello.postTranslate(x + .36f * r.centerY(), 0f)
        destelloShader.setLocalMatrix(matrizDestello)
        c.drawRoundRect(r, radio, radio, pDestello)
    }

    companion object {
        private const val FPS_LUZ = 30
        private const val NITIDEZ = 1.13f            // la misma escala que la ficha enfocada (aplicarFoco)
        const val PAP = "stark:pap"
        const val CASA = "stark:casa"
        const val ENTRADA = "stark:entrada"
        val ANCHOS = floatArrayOf(112f, 144f, 176f, 208f)
        /** Margen interno de la ficha (dp) para el halo: en proporción a su tamaño (26 en la mediana). */
        fun margen(tam: Int) = 26f * ANCHOS[tam.coerceIn(0, 3)] / 176f

        /** -1 si te mueves a la izquierda, 1 a la derecha: la ficha que recibe el foco se inclina hacia ahí. */
        var inclinacionActual = 0f

        fun mezclar(a: Int, b: Int, t: Float): Int = Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
        )

        /** Color medio del banner o icono, para el halo y la luz ambiental. */
        fun colorMedio(dr: Drawable?): Int {
            if (dr == null) return 0xFF4A5A6E.toInt()
            val b = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
            dr.setBounds(0, 0, 8, 8)
            dr.draw(Canvas(b))
            var rr = 0L; var gg = 0L; var bb = 0L; var n = 0
            for (y in 0 until 8) for (x in 0 until 8) {
                val px = b.getPixel(x, y)
                if (Color.alpha(px) < 128) continue
                rr += Color.red(px); gg += Color.green(px); bb += Color.blue(px); n++
            }
            b.recycle()
            if (n == 0) return 0xFF4A5A6E.toInt()
            val c = Color.rgb((rr / n).toInt(), (gg / n).toInt(), (bb / n).toInt())
            val hsv = FloatArray(3)
            Color.colorToHSV(c, hsv)
            hsv[1] = (hsv[1] * 1.25f).coerceAtMost(1f)          // un poco más vivo
            hsv[2] = hsv[2].coerceIn(.45f, .9f)                 // ni negro ni blanco
            return Color.HSVToColor(hsv)
        }
    }
}
