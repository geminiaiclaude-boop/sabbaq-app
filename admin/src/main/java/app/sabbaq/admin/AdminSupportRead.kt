package app.sabbaq.admin

import app.sabbaq.support.SupportDelivery
import app.sabbaq.support.SupportMessage
import app.sabbaq.support.SupportSender

/**
 * The driver's read mark on the administration's replies (audit 23 C-04): only the administration shows it, so it is
 * read here and never in the shared code the drivers' app is built from.
 */
object AdminSupportRead {
    /** The server's `driver_read_at`, or null when it is missing or not a time. */
    fun at(raw: String?): Long? = raw?.let { runCatching { java.time.Instant.parse(it).toEpochMilli() }.getOrNull() }

    /** True when the driver opened the conversation after the administration's [message] was sent. */
    fun readByDriver(message: SupportMessage, driverReadAtEpochMs: Long?): Boolean =
        message.sender == SupportSender.ADMIN && message.delivery == SupportDelivery.SENT &&
            driverReadAtEpochMs != null && driverReadAtEpochMs >= message.createdAtEpochMs
}
