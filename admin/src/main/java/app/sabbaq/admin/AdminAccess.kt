package app.sabbaq.admin

import app.sabbaq.network.SupabaseClient.FeatureFailure

/**
 * Whether the administration panel opens (Gemini 279 #43: it was decided inside the composable and tested as text).
 * [granted]: the server's answer to «is this account an administrator» (null when it could not be asked);
 * [roleRead]: whether its role was read (null when it was not asked); [failure]: what failed, if anything.
 */
object AdminAccess {
    enum class Access { CHECKING, GRANTED, DENIED, FAILED }

    fun resolve(granted: Boolean?, roleRead: Boolean?, failure: FeatureFailure?): Access = when {
        // A role that could not be read is a failed check to retry, never «full» (audit 05 H-04); only the server's
        // refusal of the session is a denial.
        roleRead == false -> if (failure == FeatureFailure.SESSION) Access.DENIED else Access.FAILED
        granted == true -> Access.GRANTED
        granted == false -> Access.DENIED
        // SESSION is only a refusal (a renewal lost to the network is OFFLINE, audit 05 H-05).
        else -> if (failure == FeatureFailure.SESSION) Access.DENIED else Access.FAILED
    }
}
