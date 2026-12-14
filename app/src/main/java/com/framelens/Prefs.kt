package com.framelens

/**
 * Preferences shared between the activity and the overlay.
 *
 * The target package name lives here because both sides need it: the activity
 * edits it, and the overlay starts captures with it while the game is in front.
 */
object Prefs {
    const val NAME = "framelens"

    /** Target app package whose frame layer is sampled. */
    const val KEY_PACKAGE = "target_package"
}
