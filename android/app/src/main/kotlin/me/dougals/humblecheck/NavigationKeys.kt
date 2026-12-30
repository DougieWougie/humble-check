package me.dougals.humblecheck

import androidx.navigation3.runtime.NavKey
import kotlinx.serialization.Serializable

@Serializable data object CheckHome : NavKey

@Serializable data object ReadingList : NavKey

@Serializable data object LibrarySync : NavKey

@Serializable data object SyncSettingsRoute : NavKey

@Serializable data class HumbleLogin(val autoSync: Boolean = false, val saveSession: Boolean = true) : NavKey

@Serializable data class BundleDetail(val bundleId: Long) : NavKey
