package br.com.rotalivre.monitor

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import br.com.rotalivre.engine.LatLng

/**
 * Abre o app Google Maps em navegação até o destino, a partir da posição atual do aparelho.
 *
 * Só o destino é enviado: sem waypoints, sem tentar impor o trajeto do Rota Livre.
 * O Rota Livre não controla, não fecha e não lê nada do Google Maps; usa apenas um Intent público.
 * Não usa Google Maps SDK, Navigation SDK nem Routes API.
 */
object GoogleMapsHandoff {

    fun isInstalled(context: Context): Boolean = try {
        if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(GoogleMapsLink.PACKAGE, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(GoogleMapsLink.PACKAGE, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    /** true se o Google Maps foi aberto. */
    fun launchNavigation(context: Context, destination: LatLng): Boolean {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(GoogleMapsLink.navigationUri(destination)))
            .setPackage(GoogleMapsLink.PACKAGE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }

    /** Loja de aplicativos na página do Google Maps (alternativa quando não está instalado). */
    fun openStore(context: Context): Boolean {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse(GoogleMapsLink.PLAY_STORE_URI)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            context.startActivity(market)
            true
        } catch (_: ActivityNotFoundException) {
            false
        }
    }
}
