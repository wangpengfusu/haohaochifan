package app.chompass.data

import app.chompass.models.*
import app.chompass.ui.home.portionQuestion
import app.chompass.ui.home.scale
import app.chompass.ui.home.withFood
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class IngredientSelectionTest {
    private val now = Instant.parse("2026-12-17T12:00:00Z")
    private val at = now.toEpochMilli()
    private val date = now.atZone(ZoneId.systemDefault()).toLocalDate().toString()
    private val row = MenuItem("酸汤牛肉", "28", index = 1, id = "1", verified = true, kind = "other")
    private val base = MealTask(day = date, draft = MealDraft(menuMode = true, scene = "贵州菜", restaurant = "东店"))
    private fun draft(choice: IngredientPreference) =
        MemoryGraphDraft("我不吃" + choice.name, "user", at, ZoneId.systemDefault().id, choice)

    private fun add(state: CoachMemoryState, choice: IngredientPreference): CoachMemoryState {
        val input = draft(choice)
        val decision = requireNotNull(CoachMemoryGraph.resolve(state, input, at))
        val command = CoachMemoryCommand("add-" + state.revision, state.revision, "confirm_graph",
            draft = input, graphOutcome = decision.outcome, graphTargets = requireNotNull(decision.assertion).targets)
        return state.apply(command, at)
    }

    private fun task(vararg items: MenuItem) = base.copy(draft = base.draft.copy(menu = items.toList()))

    // Fixed replay with six groups of twenty checks. Live language understanding is measured separately.
    private val ingredients = listOf(
        "折耳根" to "鱼腥草", "洋葱" to "圆葱", "马铃薯" to "土豆", "番茄" to "西红柿",
        "玉米" to "苞米", "茄子" to "落苏", "黄瓜" to "青瓜", "空心菜" to "蕹菜",
        "卷心菜" to "包菜", "西兰花" to "绿花椰菜", "芋头" to "芋艿", "山药" to "淮山",
        "红薯" to "地瓜", "莲藕" to "藕", "蒜" to "大蒜", "香菇" to "冬菇",
        "花生" to "落花生", "菠萝" to "凤梨", "猕猴桃" to "奇异果", "芝麻" to "胡麻",
    )

    @Test fun replayAliasAndWording() {
        val verbs = listOf("我别放", "我不吃", "以后不要放", "我不爱吃", "我不喜欢吃")
        ingredients.forEachIndexed { i, (name, alias) ->
            val state = add(CoachMemoryState(), IngredientPreference(name, alias))
            val text = verbs[i % verbs.size] + alias
            val proposed = requireNotNull(IngredientPreference.local(text))
            val fact = requireNotNull(CoachMemoryGraph.ingredientAssertion(state, proposed, "x", at))
            assertEquals(text, "ingredient:$name", fact.concept)
            assertEquals(text, "avoid", fact.value)
        }
    }

    @Test fun replayNegationAndReportedSpeech() {
        val phrases = listOf("我同事", "我朋友", "据说我", "我妈", "我爸", "我家人", "我的孩子", "我老婆",
            "我老公", "我听说他", "如果我", "假设我", "我不是", "我并非", "我没说", "我不一定",
            "我要是", "我可能", "我好像", "比如我")
        for ((index, subject) in phrases.withIndex()) {
            val text = subject + "不吃" + ingredients[index].first
            assertFalse(text, IngredientPreference.canExtract(text))
            assertFalse(text, CoachMemoryGraph.resolve(CoachMemoryState(), draft(IngredientPreference("")).copy(
                text = text, ingredient = null), at)?.saveable == true)
        }
    }

    @Test fun replaySceneAndExpiry() {
        for ((name, _) in ingredients) {
            val choice = IngredientPreference(name, scene = "贵州菜")
            val state = add(CoachMemoryState(), choice)
            val input = task(row)
            assertThrows(name, MenuProblem::class.java) { input.rankMenu(state, null, now) }
            val other = input.copy(draft = input.draft.copy(scene = "湘菜"))
            assertFalse(name, other.rankMenu(state, null, now).offers.single().avoid)
            val tonight = choice.forMeal(draft(choice).copy(text = "今晚别放$name"))
            val expired = input.copy(draft = input.draft.copy(thisMeal = tonight))
            assertThrows(name, MenuProblem::class.java) { expired.rankMenu(state, null, Instant.ofEpochMilli(requireNotNull(tonight.until))) }
        }
    }

    @Test fun replayReplacementAndForget() {
        for ((name, alias) in ingredients) {
            val original = add(CoachMemoryState(), IngredientPreference(name, alias, avoid = false))
            val replaced = add(original, IngredientPreference(alias))
            assertEquals(name, "superseded", replaced.records.first().status)
            assertThrows(name, MenuProblem::class.java) { task(row).rankMenu(replaced, null, now) }
            val forget = CoachMemoryCommand("forget", replaced.revision, "forget", id = replaced.records.last().id)
            val cleared = replaced.apply(forget, at)
            assertTrue(name, cleared.active(at).isEmpty())
            assertFalse(name, task(row).rankMenu(cleared, null, now).offers.single().avoid)
        }
    }

    @Test fun replayAllIngredientChecks() {
        for ((name, _) in ingredients) {
            val state = add(add(CoachMemoryState(), IngredientPreference("姜")), IngredientPreference(name))
            val key = "ingredient:$name"
            for (value in listOf("unknown", "contains", "future")) {
                val facts = mapOf("ginger" to "remove", key to value)
                assertThrows(name, MenuProblem::class.java) { task(row.copy(ingredients = facts)).rankMenu(state, null, now) }
            }
            val facts = mapOf("ginger" to "remove", key to "none")
            val result = task(row.copy(ingredients = facts)).rankMenu(state, null, now)
            assertEquals(listOf("姜"), result.offers.single().removals)
            assertEquals(listOf(name), result.offers.single().verifiedAbsent)
        }
    }

    @Test fun replayNewFoodProposals() {
        for ((name, alias) in ingredients) {
            val text = "记住我的口味，贵州菜里碰见${name}就帮我绕开。"
            val raw = """{"name":"$name","alias":"$alias","scene":"贵州菜","avoid":true}"""
            val choice = requireNotNull(IngredientPreference.fromResponse(text, raw))
            assertEquals(IngredientPreference(name, alias, "贵州菜"), choice)
            assertNull(IngredientPreference.fromResponse(text, raw.replace(name, "未提到")))
            assertNull(IngredientPreference.fromResponse(text, raw.replace("贵州菜", "湘菜")))
            assertNull(IngredientPreference.fromResponse(text, "{}"))
            assertNull(IngredientPreference.fromResponse("我不吃$name", raw.replace("贵州菜", "").replace("true", "false")))
            val state = add(CoachMemoryState(), choice)
            assertEquals(name, "ingredient:$name", state.active(at).single().assertion?.concept)
        }
    }

    @Test fun newIngredientAndAliasAreScopedAndReversible() {
        val state = add(CoachMemoryState(), IngredientPreference("折耳根", "鱼腥草", "贵州菜"))
        val fact = requireNotNull(state.records.single().assertion)
        assertEquals(listOf("折耳根", "鱼腥草"), CoachMemoryGraph.names(fact))
        assertEquals(fact.concept, CoachMemoryGraph.ingredientAssertion(state, IngredientPreference("鱼腥草"), "x", at)?.concept)
        assertThrows(MenuProblem::class.java) { task(row).rankMenu(state, null, now) }
        val removal = row.copy(ingredients = mapOf(fact.concept to "remove"))
        val safe = row.copy(id = "2", name = "米线", ingredients = mapOf(fact.concept to "none"))
        assertEquals("米线", task(removal, safe).rankMenu(state, null, now).draft.name)
        val choice = task(removal).rankMenu(state, null, now).offers.single()
        assertTrue(choice.explanation().contains("折耳根"))
        val other = base.copy(draft = base.draft.copy(scene = "湘菜", menu = listOf(row)))
        assertFalse(other.rankMenu(state, null, now).offers.single().avoid)
        val forgotten = state.apply(CoachMemoryCommand("del", state.revision, "forget", id = state.records.single().id), at)
        assertFalse(task(row).rankMenu(forgotten, null, now).offers.single().avoid)
    }

    @Test fun requireEvidenceForEveryAvoidanceAndApplyJustThisMeal() {
        val state = add(CoachMemoryState(), IngredientPreference("生姜"))
        val gingerFree = row.copy(ingredients = mapOf("ginger" to "none"))
        assertThrows(MenuProblem::class.java) { task(row).rankMenu(state, null, now) }
        val once = task(gingerFree).let { it.copy(draft = it.draft.copy(thisMeal = IngredientPreference("木姜子"))) }
        assertThrows(MenuProblem::class.java) { once.rankMenu(state, null, now) }
        assertTrue(task(gingerFree).rankMenu(state, null, now).offers.single().avoid)
        assertNull(CoachMemoryGraph.ingredientAssertion(state, IngredientPreference("姜", "葱"), "x", at))
        assertNull(IngredientPreference.local("我朋友不吃姜"))
        assertNull(IngredientPreference.local("我对花生过敏"))
    }

    @Test fun feedbackIsScopedToTheShopBatchAndOffer() {
        val state = add(CoachMemoryState(mealLearning = "on"), IngredientPreference("姜"))
        val input = task(row.copy(ingredients = mapOf("ginger" to "remove")))
        val chosen = input.rankMenu(state, null, now)
        val offer = chosen.offers.single()
        val note = chosen.copy(selectedOffer = offer.id, stage = MealStage.NOTE, confirmedName = row.name,
            note = chosen.draft.copy(response = "forgot", remindOnce = true), updatedAt = at)
        val past = pastOrders(listOf(note), "on", emptyMap())
        val second = input.rankMenu(state, null, now, past)
        assertEquals(offer.id, second.offers.single().reminderSource)
        assertTrue(pastOrders(listOf(note, second), "on", emptyMap()).reminders.isEmpty())
        assertTrue(pastOrders(listOf(note), "new", emptyMap()).reminders.isEmpty())
        val failure = pastOrders(listOf(note.copy(note = chosen.draft.copy(response = "kitchen"))), "on", emptyMap())
        assertThrows(MenuProblem::class.java) { input.rankMenu(state, null, now, failure) }
        val elsewhere = input.copy(draft = input.draft.copy(restaurant = "西店"))
        assertEquals(row.name, elsewhere.rankMenu(state, null, now, failure).draft.name)
    }

    @Test fun tonightIsTaskBoundAndCannotBecomePermanent() {
        val message = "今晚这顿别放圆葱，明天照旧。"
        val choice = requireNotNull(IngredientPreference.local(message))
        assertEquals("圆葱", choice.name)
        assertEquals("洋葱", IngredientPreference.local("今儿晚饭洋葱就免了吧。")?.name)
        val input = draft(choice).copy(text = message)
        val state = add(CoachMemoryState(), IngredientPreference("洋葱", "圆葱", avoid = false))
        assertFalse(requireNotNull(CoachMemoryGraph.resolve(state, input, at)).saveable)
        val contains = task(row.copy(ingredients = mapOf("ingredient:洋葱" to "contains")))
        val once = contains.copy(draft = contains.draft.copy(thisMeal = choice.forMeal(input)))
        assertThrows(MenuProblem::class.java) { once.rankMenu(state, null, now) }
        assertThrows(MenuProblem::class.java) { once.rankMenu(state, null, now.plusSeconds(86400)) }
        assertEquals(row.name, contains.rankMenu(state, null, now).draft.name)
        assertNotEquals("ingredient:洋葱", CoachMemoryGraph.ingredientAssertion(state, IngredientPreference("大葱"), "x", at)?.concept)
    }

    @Test fun weeklyFeedbackSeparatesDinerAndKitchen() {
        val state = add(CoachMemoryState(mealLearning = "batch"), IngredientPreference("姜"))
        fun order(response: String): MealTask {
            val chosen = task(row.copy(ingredients = mapOf("ginger" to "remove"))).rankMenu(state, null, now)
            return chosen.copy(selectedOffer = chosen.draft.pick, stage = MealStage.NOTE, confirmedName = row.name,
                note = chosen.draft.copy(response = response))
        }
        val tasks = listOf("forgot", "kitchen", "ok", "").map(::order)
        val days = listOf(java.time.LocalDate.parse(date))
        val result = requireNotNull(orderSummary(tasks, emptyMap(), "batch", days, ZoneId.systemDefault()))
        assertTrue(result.notes == "2/3" && result.followed == "1/2" && result.unknown == 1)
        assertNull(orderSummary(tasks, emptyMap(), "changed", days, ZoneId.systemDefault()))
        val firstSeenLastWeek = order("ok").copy(shownAt = now.minusSeconds(7 * 86400L).toEpochMilli())
        assertTrue(firstSeenLastWeek.shownInWeek(days, ZoneId.systemDefault(), "batch"))
        assertFalse(firstSeenLastWeek.shownInWeek(days, ZoneId.systemDefault(), "expired"))
        val removed = order("kitchen").copy(stage = MealStage.EATEN, entryId = "deleted", note = null)
        assertTrue(pastOrders(listOf(removed), "batch", emptyMap()).checkAgain.isEmpty())
    }

    @Test fun oneQuestionScalesOnlyTheSelectedConstituent() {
        val entry = FoodEntry(name = "黄焖鸡米饭", source = FoodSource.SNAP_FOOD,
            calories = 720, carbs = 76.0, fat = 23.0, protein = 45.0, mealType = "dinner",
            constituents = listOf(
                FoodConstituent("米饭", 240, 5.0, 52.0, 1.0, 200.0),
                FoodConstituent("鸡肉", 230, 31.0, 4.0, 10.0, 120.0),
                FoodConstituent("配菜", 120, 9.0, 20.0, 2.0, 110.0),
                FoodConstituent("油", 130, 0.0, 0.0, 10.0, 15.0)))
        val source = MealDraft().withFood(entry)
        assertEquals(0, source.portionQuestion())
        val half = source.scale(0, .5)
        assertNull(half.portionQuestion())
        assertEquals("600", half.scale(0, .5).kcal)
        assertEquals("480", half.scale(0, 0.0).kcal)
        assertEquals("720", half.scale(0, 1.0).kcal)
        assertEquals(entry.constituents.drop(1), half.estimate?.constituents?.drop(1))
    }
}
