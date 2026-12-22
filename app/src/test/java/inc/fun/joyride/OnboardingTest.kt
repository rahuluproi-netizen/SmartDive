package inc.`fun`.joyride

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OnboardingStateTest {
    @Test fun firstLaunchStartsAtWelcome() {
        assertEquals(OnboardingLogic.Step.WELCOME,
            OnboardingLogic.initialStep(setupDone = false, hasKey = false))
        // Setup flag without a key (key removed) goes back to setup.
        assertEquals(OnboardingLogic.Step.WELCOME,
            OnboardingLogic.initialStep(setupDone = true, hasKey = false))
    }

    @Test fun keySavedButSetupUnfinishedGoesToPermissions() {
        assertEquals(OnboardingLogic.Step.PERMISSIONS,
            OnboardingLogic.initialStep(setupDone = false, hasKey = true))
    }

    @Test fun returningUserGoesStraightHome() {
        assertEquals(OnboardingLogic.Step.DONE,
            OnboardingLogic.initialStep(setupDone = true, hasKey = true))
    }

    @Test fun stepOrderAndLabels() {
        assertEquals(OnboardingLogic.Step.API_KEY,
            OnboardingLogic.next(OnboardingLogic.Step.WELCOME))
        assertEquals(OnboardingLogic.Step.PERMISSIONS,
            OnboardingLogic.next(OnboardingLogic.Step.API_KEY))
        assertEquals(OnboardingLogic.Step.DONE,
            OnboardingLogic.next(OnboardingLogic.Step.PERMISSIONS))
        assertEquals(OnboardingLogic.Step.DONE,
            OnboardingLogic.next(OnboardingLogic.Step.DONE))
        assertEquals("Step 1 of 3",
            OnboardingLogic.stepLabel(OnboardingLogic.Step.WELCOME))
        assertEquals("Step 2 of 3",
            OnboardingLogic.stepLabel(OnboardingLogic.Step.API_KEY))
        assertEquals("Step 3 of 3",
            OnboardingLogic.stepLabel(OnboardingLogic.Step.PERMISSIONS))
        assertEquals("", OnboardingLogic.stepLabel(OnboardingLogic.Step.DONE))
    }
}

class PermissionStateTest {
    @Test fun allGranted() {
        val state = OnboardingLogic.PermissionState(
            accessibility = true, overlay = true,
            microphone = true, notifications = true)
        assertTrue(state.allGranted)
        assertTrue(state.essentialsGranted)
        assertEquals(4, state.grantedCount)
        assertTrue(state.missingLabels().isEmpty())
        assertEquals("Start", state.startLabel())
        assertTrue(state.summary().contains("All set"))
    }

    @Test fun essentialsOnlyStillStarts() {
        val state = OnboardingLogic.PermissionState(
            accessibility = true, overlay = false,
            microphone = true, notifications = false)
        assertFalse(state.allGranted)
        assertTrue(state.essentialsGranted)
        assertEquals(2, state.grantedCount)
        assertEquals(listOf("Display over other apps", "Notifications"),
            state.missingLabels())
        assertEquals("Start anyway", state.startLabel())
        assertTrue(state.summary().contains("Display over other apps"))
    }

    @Test fun nothingGrantedListsEverything() {
        val state = OnboardingLogic.PermissionState(
            accessibility = false, overlay = false,
            microphone = false, notifications = false)
        assertFalse(state.essentialsGranted)
        assertEquals(0, state.grantedCount)
        assertEquals(
            listOf("Accessibility", "Display over other apps",
                "Microphone", "Notifications"),
            state.missingLabels())
        assertTrue(state.summary().contains("Still needed"))
    }
}

class KeyValidationTest {
    @Test fun successParsesModelCount() {
        val body = """{"models":[{"name":"models/gemini-live-1"},
            {"name":"models/gemini-4-live"}]}"""
        val result = KeyValidation.parseResponse(200, body)
        assertTrue(result.ok)
        assertEquals(KeyValidation.Kind.SUCCESS, result.kind)
        assertEquals(2, result.modelCount)
    }

    @Test fun malformedSuccessBody() {
        assertEquals(KeyValidation.Kind.MALFORMED,
            KeyValidation.parseResponse(200, "not json").kind)
        assertEquals(KeyValidation.Kind.MALFORMED,
            KeyValidation.parseResponse(200, null).kind)
        assertEquals(KeyValidation.Kind.MALFORMED,
            KeyValidation.parseResponse(200, "{}").kind)
    }

    @Test fun invalidKeyStatuses() {
        val body = """{"error":{"status":"INVALID_ARGUMENT",
            "message":"API key not valid. Please pass a valid API key."}}"""
        val result = KeyValidation.parseResponse(400, body)
        assertEquals(KeyValidation.Kind.INVALID_KEY, result.kind)
        assertFalse(result.ok)
        assertEquals(KeyValidation.Kind.INVALID_KEY,
            KeyValidation.parseResponse(401, "").kind)
        assertEquals(KeyValidation.Kind.INVALID_KEY,
            KeyValidation.parseResponse(403, "").kind)
    }

    @Test fun quotaStatus() {
        val body = """{"error":{"status":"RESOURCE_EXHAUSTED",
            "message":"Quota exceeded"}}"""
        assertEquals(KeyValidation.Kind.QUOTA,
            KeyValidation.parseResponse(429, body).kind)
    }

    @Test fun otherHttpErrors() {
        val result = KeyValidation.parseResponse(503, "")
        assertEquals(KeyValidation.Kind.HTTP_ERROR, result.kind)
        assertTrue(result.message.contains("503"))
    }

    @Test fun messagesNeverEchoKeyOrBody() {
        val secretBody = """{"error":{"message":"key AIzaSECRETVALUE bad"}}"""
        val result = KeyValidation.parseResponse(400, secretBody)
        assertFalse(result.message.contains("AIzaSECRETVALUE"))
        assertFalse(KeyValidation.networkError().message.contains("AIza"))
        assertEquals(KeyValidation.Kind.NETWORK,
            KeyValidation.networkError().kind)
        assertEquals(KeyValidation.Kind.INVALID_KEY,
            KeyValidation.emptyKey().kind)
        assertEquals(KeyValidation.Kind.INVALID_KEY,
            KeyValidation.implausibleKey().kind)
    }

    @Test fun validatorRejectsEmptyAndImplausibleWithoutNetwork() {
        assertEquals(KeyValidation.Kind.INVALID_KEY,
            GeminiKeyValidator.validate("").kind)
        assertEquals(KeyValidation.Kind.INVALID_KEY,
            GeminiKeyValidator.validate("short").kind)
        assertEquals(KeyValidation.Kind.INVALID_KEY,
            GeminiKeyValidator.validate("has spaces in it ok").kind)
    }
}
