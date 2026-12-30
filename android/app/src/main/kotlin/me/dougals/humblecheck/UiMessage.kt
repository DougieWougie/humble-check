package me.dougals.humblecheck

/** A snackbar shown over whichever screen is open, optionally with an Undo action. */
data class UiMessage(val text: String, val undo: (suspend () -> Unit)? = null)
