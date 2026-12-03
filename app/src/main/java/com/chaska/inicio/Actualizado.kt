package com.chaska.inicio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings

/**
 * Al instalar una versión nueva encima, Android para el servicio Teclas y no vuelve hasta que se abre Stark TV:
 * mientras, Inicio se quedaba en el launcher de la tele (2/12, TCL). En Android 9 es peor: sale como «en marcha»
 * pero no recibe nada (3/12, MSSP3). Por eso, tras actualizar, se apaga y se vuelve a encender SIEMPRE.
 */
class Actualizado : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (ctx.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        val fin = goAsync()
        val cr = ctx.contentResolver
        val nuestro = "${ctx.packageName}/${Teclas::class.java.name}"
        val otros = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.split(':')?.filter { it.isNotBlank() && it != nuestro && it != "${ctx.packageName}/.Teclas" }.orEmpty()
        try {
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, otros.joinToString(":"))
        } catch (e: Exception) { fin.finish(); return }
        Handler(Looper.getMainLooper()).postDelayed({
            try {
                Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (otros + nuestro).joinToString(":"))
                Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
                android.util.Log.i("InicioTV", "servicio Teclas reiniciado tras actualizar")
            } catch (e: Exception) {}
            fin.finish()
        }, 1500)
    }
}
