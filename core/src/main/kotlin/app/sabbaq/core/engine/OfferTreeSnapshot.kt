package app.sabbaq.core.engine

/**
 * The next offer's screen as text, for the driver's own eyes (audit 32-10): one line per element, indented by depth,
 * with its kind, its id and its text as the sampler keeps it (phone numbers, e-mails, links and a name before a rating
 * already removed; a rider's chat or a trip screen redacted whole). Built on the phone and never sent by Sabbaq.
 */
object OfferTreeSnapshot {
    const val MAX_LINES = 400

    fun render(sample: ScreenSampler.Sample): String {
        val sb = StringBuilder()
        for ((i, n) in sample.nodes.withIndex()) {
            if (i >= MAX_LINES) { sb.append("…\n"); break }
            sb.append("  ".repeat(n.depth.coerceIn(0, 20)))
            sb.append(n.className.substringAfterLast('.'))
            if (n.viewId.isNotBlank()) sb.append(" #").append(n.viewId.substringAfterLast('/'))
            if (n.clickable) sb.append(" [tap]")
            if (!n.enabled) sb.append(" [off]")
            n.text?.takeIf { it.isNotBlank() }?.let { sb.append(" «").append(it.replace('\n', ' ')).append('»') }
            sb.append('\n')
        }
        if (sample.capped) sb.append("(cap)\n")
        return sb.toString()
    }
}
