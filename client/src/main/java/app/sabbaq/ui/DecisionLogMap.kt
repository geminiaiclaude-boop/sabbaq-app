package app.sabbaq.ui

import android.net.Uri

/**
 * An accepted ride on the phone's map from the decision log: the route from the pickup's area to the destination's
 * when both were read, the destination alone otherwise. Google Maps' public link opens the maps app (or the browser);
 * nothing leaves the phone but what the driver taps.
 */
internal object DecisionLogMap {
    fun link(pickup: String?, destination: String): String {
        val to = Uri.encode(destination)
        val from = pickup?.trim()?.takeIf { it.isNotEmpty() && it != destination }
        return if (from != null) "https://www.google.com/maps/dir/?api=1&origin=${Uri.encode(from)}&destination=$to"
            else "https://www.google.com/maps/search/?api=1&query=$to"
    }

    fun uri(pickup: String?, destination: String): Uri = Uri.parse(link(pickup, destination))
}
