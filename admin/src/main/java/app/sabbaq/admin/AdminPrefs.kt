package app.sabbaq.admin

/** The administration app's own settings on this phone (never the drivers' app's). */
internal object AdminPrefs {
    const val FILE = "sabbaq_admin_app"
    const val IDLE_MS = "idle_limit_ms"
    const val QUIET_NIGHTS = "quiet_nights"

    /** 01:00 to 07:00 on the phone's clock. */
    fun quietNow(hour: Int = java.time.LocalTime.now().hour): Boolean = hour in 1..6

    /** The server's alarms keep their sound at night: the engine, the scheduled jobs, the database, the functions. */
    fun alarm(title: String): Boolean = listOf("المحرك", "مهمة مجدولة", "قاعدة البيانات", "دوال الخادم", "إشعارات فورية").any { it in title }
}
