package app.sabbaq.ui

/**
 * Where the condition that turned an offer down is set (audit 31-11): the zone pages for the zone reasons, the
 * conditions page for the rest; one tap from the decision log or the top reasons opens it.
 */
internal object DecisionFixMapper {
    fun actionFor(reason: String): DiagnosisAction {
        val r = reason.substringBefore('.').substringBefore(':')
        return when {
            r == "dest_global_excluded_zone" -> DiagnosisAction.ZONES_READY
            r.startsWith("dest_exclude_zone") || r == "dest_excluded_zone" -> DiagnosisAction.ZONES_AVOID
            r.startsWith("dest_zone") || r.startsWith("outside_dest_zone") -> DiagnosisAction.ZONES_GO
            else -> DiagnosisAction.CONDITIONS
        }
    }
}
