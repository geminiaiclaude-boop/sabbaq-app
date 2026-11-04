package app.sabbaq.ui

import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable

/**
 * An activity-result launcher (photo picker, permission request, file save), or null where the
 * host provides no result registry (a screen hosted outside an activity, screen tests, previews).
 * Without it the page shows the action disabled instead of crashing while composing.
 */
@Composable
internal fun <I, O> rememberLauncherOrNull(contract: ActivityResultContract<I, O>, onResult: (O) -> Unit): ManagedActivityResultLauncher<I, O>? =
    if (LocalActivityResultRegistryOwner.current != null) rememberLauncherForActivityResult(contract, onResult) else null
