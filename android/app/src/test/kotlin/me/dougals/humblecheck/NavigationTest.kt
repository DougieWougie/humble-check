package me.dougals.humblecheck

import androidx.navigation3.runtime.NavKey
import org.junit.Assert.assertEquals
import org.junit.Test

class NavigationTest {
  @Test
  fun back_from_another_tab_returns_to_check() {
    val stack = mutableListOf<NavKey>(CheckHome)
    stack.switchTab(ReadingList)
    stack.switchTab(LibrarySync)
    assertEquals(listOf<NavKey>(CheckHome, LibrarySync), stack)
  }
}
