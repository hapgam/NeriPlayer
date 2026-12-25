package moe.ouom.neriplayer.ui.viewmodel.tab

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExploreRecognitionStateTest {
    @Test
    fun completedRecognitionShowsInlineStatusWithoutAutoOpeningResultSheet() {
        val state = ExploreRecognitionState(phase = RecognitionPhase.Done, error = "failed")
        assertFalse(state.resultSheetOpen)
        assertTrue(state.copy(resultSheetVisible = true).resultSheetOpen)
    }

    @Test
    fun inProgressOrIdleNeverOpensResultSheet() {
        assertFalse(ExploreRecognitionState().resultSheetOpen)
        assertFalse(ExploreRecognitionState(phase = RecognitionPhase.Recording, resultSheetVisible = true).resultSheetOpen)
    }
}
