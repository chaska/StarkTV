package com.chaska.inicio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * Al instalar una versión nueva encima, Android para el servicio Teclas y no vuelve hasta que se abre Stark TV:
 * mientras, Inicio se quedaba en el launcher de la tele (2/12, TCL). Aquí se vuelve a encender nada más actualizar.
 */
class Actualizado : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val fin = goAsync()
        Teclas.asegurarActivo(ctx)
        Teclas.vigilar(ctx)   // si a los 5 s no está en marcha, lo apaga y lo vuelve a encender
        Handler(Looper.getMainLooper()).postDelayed({ fin.finish() }, 8000)
    }
}
