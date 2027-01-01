package com.dualtranslator.app.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingButtonDimTest {

    @Test
    fun blocksFloatingButtonDimWhileSettingsOrDetailDialogIsOpen() {
        assertTrue(
            MainActivity.shouldAllowFloatingButtonDim(
                isActivityStarted = true,
                isDialogOpen = false,
                isButtonTouching = false,
                isBusy = false,
                isAiLoading = false,
                hasDisplayedTranslation = true,
            ),
        )
        assertFalse(
            "설정창·상세창이 열려 있는 동안에는 버튼이 흐려지면 안 됨",
            MainActivity.shouldAllowFloatingButtonDim(
                isActivityStarted = true,
                isDialogOpen = true,
                isButtonTouching = false,
                isBusy = false,
                isAiLoading = false,
                hasDisplayedTranslation = true,
            ),
        )
    }
}
