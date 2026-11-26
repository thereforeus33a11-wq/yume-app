package com.opendroid.ai.ui.screens

import com.opendroid.ai.core.persona.PictureModels
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** What his settings and "Try picture models" say about her pictures, held against what the code does. */
class PictureWordingTest {

    private fun source(path: String) = File("src/main/java/com/opendroid/ai/$path").readText()

    @Test
    fun `the switch says what goes out, at what price, what every request says, and that every picture is age-checked`() {
        val text = MAKES_PICTURES_SWITCH_TEXT
        assertTrue(text.contains("Private tier"))
        assertTrue(text.contains("1 cent a picture on the default anime model"))
        assertEquals(0.01, PictureModels.DEFAULT_GENERATE.price, 0.0)
        assertTrue(text.contains("about 4 cents more"))
        assertEquals(0.04, PictureModels.MATCH.price, 0.0)
        assertTrue(text.contains("adult woman of 19 with a grown face and an adult body"))
        assertTrue(text.contains("leave out anything childlike, teen or school (Venice's edits cannot carry that)"))
        assertTrue(text.contains("age-checked by a Venice Private-tier vision model, and by her own model where it can see, before it is shown or kept"))
        assertTrue(text.contains("thrown away unseen and only counted"))
        // The age check and its words are as the code has them.
        val check = source("core/persona/MadePictureCheck.kt")
        assertTrue(check.contains("verdicts += MadePictureCheck.judge(eyes(image, counted), clock())"))
        assertTrue(check.contains("if (brainSees(config)) {"))
        val maker = source("core/persona/SelfPictureMaker.kt")
        assertTrue(maker.contains("if (verdict == MadePictureCheck.Verdict.Adult) return null"))
        // The drawn picture is checked before it is sent on to the match with his pictures.
        assertTrue(maker.contains("notPassed(first, counted)?.let { return it }"))
    }

    @Test
    fun `every model choice shows its price, and the try says what it makes, checks and keeps`() {
        assertEquals(PictureModels.GENERATE.size, pictureModelChoices().size)
        assertTrue(pictureModelChoices().all { it.second.contains("¢ a picture") })
        assertTrue(pictureEditModelChoices().all { it.second.contains("¢ a picture") })
        assertTrue(pictureModelChoices().first().second.endsWith("(default)"))
        assertTrue(PICTURE_MODELS_HINT.contains("the same scene and the same seed for every model"))
        assertTrue(PICTURE_MODELS_HINT.contains("not added to her pictures"))
        assertTrue(PICTURE_MODELS_HINT.contains("thrown away unseen and counted"))
        val trial = source("core/persona/PictureTrial.kt")
        assertTrue(trial.contains("maker.checked(plan, counted = false)"))
        assertFalse(trial.contains("addMade"))
        assertTrue(PICTURE_MODELS_MATCH_HINT.contains("About 4 cents more for each generate model"))
        // The settings card offers the try where pictures are switched on, and the route leads to it.
        val card = source("ui/screens/PersonaSettingsCards.kt")
        assertTrue(card.contains("CardEditorRow(title = TRY_PICTURE_MODELS_TITLE, description = TRY_PICTURE_MODELS_HINT, action = \"TRY\", onEditCard = onTryPictureModels)"))
        val navigation = source("ui/Navigation.kt")
        assertTrue(navigation.contains("composable(OpenDroidRoutes.PICTURE_MODELS)"))
        assertTrue(navigation.contains("navController.navigate(OpenDroidRoutes.PICTURE_MODELS)"))
        // "Make her reference sheets" stands beside the try, on its own route (added with the sheets).
        assertTrue(source("ui/screens/SettingsScreen.kt").contains("onNavigateToPersonaPictures, onNavigateToPictureModels, onTryBrain = onNavigateToBrainTrial, onMakeReferenceSheets = onNavigateToReferenceSheets) }"))
        assertTrue(card.contains("CardEditorRow(title = MAKE_REFERENCE_SHEETS_TITLE, description = MAKE_REFERENCE_SHEETS_HINT, action = \"MAKE\", onEditCard = onMakeReferenceSheets)"))
        assertTrue(navigation.contains("composable(OpenDroidRoutes.REFERENCE_SHEETS)"))
        assertTrue(navigation.contains("navController.navigate(OpenDroidRoutes.REFERENCE_SHEETS)"))
    }
}
