package app.sabbaq.admin

/** The administration app's own settings on this phone (never the drivers' app's). */
internal object AdminPrefs {
    const val FILE = "sabbaq_admin_app"
    const val IDLE_MS = "idle_limit_ms"
    const val QUIET_NIGHTS = "quiet_nights"
    /** When the panel last deleted orphaned support files (0085) and receipt photos (0114), each once a day; in the
     *  administration app's own preferences (audit 23 A-08: they were the drivers' app's settings). */
    const val SUPPORT_CLEANUP_AT = "support_cleanup_at"
    const val RECEIPT_CLEANUP_AT = "receipt_cleanup_at"
    /** The panel kept out of screenshots and screen recording (FLAG_SECURE; audit 22 §2.2), the owner's choice. */
    const val SECURE_SCREEN = "secure_screen"

    /** 01:00 to 07:00 on the phone's clock. */
    fun quietNow(hour: Int = java.time.LocalTime.now().hour): Boolean = hour in 1..6

    /** The server's alarms keep their sound at night: the engine, the scheduled jobs, the database, the functions. */
    fun alarm(title: String): Boolean = listOf("المحرك", "مهمة مجدولة", "قاعدة البيانات", "دوال الخادم", "إشعارات فورية").any { it in title }
}
