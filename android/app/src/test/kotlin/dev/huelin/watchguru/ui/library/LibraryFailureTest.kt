package dev.huelin.watchguru.ui.library

import dev.huelin.watchguru.data.ApiResult
import dev.huelin.watchguru.ui.components.UiState
import org.junit.Assert.assertEquals
import org.junit.Test

/** A failed Library load keeps titles only for the filter they belong to (#345). */
class LibraryFailureTest {

    @Test
    fun `a failed reload of the same filter keeps the titles`() {
        assertEquals(
            UiState.Content(listOf("a")),
            LibraryViewModel.afterFailure(listOf("a"), sameFilter = true, ApiResult.Failure.Offline),
        )
    }

    @Test
    fun `a failed filter change shows the error, not the old filter's titles`() {
        assertEquals(
            UiState.Error(ApiResult.Failure.Offline),
            LibraryViewModel.afterFailure(listOf("a"), sameFilter = false, ApiResult.Failure.Offline),
        )
    }

    @Test
    fun `a failed first load shows the error`() {
        assertEquals(
            UiState.Error(ApiResult.Failure.Upstream),
            LibraryViewModel.afterFailure<List<String>>(null, sameFilter = true, ApiResult.Failure.Upstream),
        )
    }
}
