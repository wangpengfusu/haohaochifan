package app.chompass.services.ai
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.json.JSONObject
import org.json.JSONArray

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class FoodCompanionTest {
    private fun valid() = JSONObject().put("isFood",true).put("food","汉堡").put("shape","bun")
        .put("color","#e99537").put("origin",JSONArray(listOf("现代汉堡在美国发展流行。","名称与德国汉堡市有关。")))
    @Test fun validFoodAndNonFood() {
        assertEquals("bun",FoodCompanion.parse(valid().toString())?.shape)
        assertNull(FoodCompanion.parse("{\"isFood\":false}"))
    }
    @Test fun rejectsLongTextAndMarkup() {
        for (invalid in listOf(valid().put("food","<img>"),valid().put("shape","script"),
            valid().put("color","url(evil)"),valid().put("origin",JSONArray(listOf("字".repeat(24)+"。","第二句。"))),
            valid().put("origin",JSONArray(listOf("一句。两句。","第三句。"))))) {
            assertThrows(IllegalArgumentException::class.java) { FoodCompanion.parse(invalid.toString()) }
        }
    }
}
