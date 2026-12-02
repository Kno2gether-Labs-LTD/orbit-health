package dev.avijit.orbithealth.ui.plan

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.avijit.orbithealth.coach.engine.CareStatus
import dev.avijit.orbithealth.coach.engine.SessionPlan
import dev.avijit.orbithealth.content.Gender
import dev.avijit.orbithealth.ui.coach.CareAdvice
import dev.avijit.orbithealth.ui.coach.CareCopy
import dev.avijit.orbithealth.ui.coach.CarePausedCard
import dev.avijit.orbithealth.ui.coach.CoachCopy
import dev.avijit.orbithealth.ui.components.OrbitSymbol
import dev.avijit.orbithealth.ui.components.orbitBottomClearance
import dev.avijit.orbithealth.ui.design.BackButton
import dev.avijit.orbithealth.ui.design.CoachCard
import dev.avijit.orbithealth.ui.design.CoachColors
import dev.avijit.orbithealth.ui.design.CoachGround
import dev.avijit.orbithealth.ui.design.CoachLine
import dev.avijit.orbithealth.ui.design.CoachMark
import dev.avijit.orbithealth.ui.design.CoachType
import dev.avijit.orbithealth.ui.design.GradientButton
import dev.avijit.orbithealth.ui.design.OptionButton
import dev.avijit.orbithealth.ui.design.Segmented
import dev.avijit.orbithealth.ui.design.SquareButton
import dev.avijit.orbithealth.ui.orb.Orb
import dev.avijit.orbithealth.ui.orb.OrbState
import dev.avijit.orbithealth.ui.workout.ExerciseMedia
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The Plan tab: Workouts (the programme and this week) or Meals (the meal plan). */
@Composable
fun PlanContent(
    s: PlanUi,
    onSession: (String) -> Unit,
    onLibrary: () -> Unit,
    onAccept: (String) -> Unit,
    onDecline: (String) -> Unit,
    onBuild: () -> Unit,
    initialTab: Int = 0,
    /** 0.9: "Show the scale" on a meal whose template names a portion (meal, grams). Null hides it. */
    onProvePortion: ((String, Int) -> Unit)? = null,
    /** 0.9: "Ask your coach for an idea" when the diet rules emptied a slot. */
    onAskCoach: ((String) -> Unit)? = null,
) {
    var tab by rememberSaveable { mutableStateOf(initialTab) }
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
            Column(Modifier.padding(start = 6.dp, top = 20.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    s.program?.let { "${it.name} · ${it.weeks} weeks" } ?: "Your plan",
                    style = CoachType.Small,
                )
                Text(if (tab == 0) "Training" else "Meals", style = CoachType.Title, modifier = Modifier.semantics { heading() })
            }
            Segmented(listOf("Workouts", "Meals"), tab, { tab = it }, Modifier.fillMaxWidth().padding(top = 14.dp))
            if (tab == 0) WorkoutsSection(s, onSession, onLibrary, onAccept, onDecline, onBuild)
            else MealsSection(s, onProvePortion, onAskCoach)
            // The whole plan is the coach's suggestion: the fixed note sits under it.
            if (s.loaded) dev.avijit.orbithealth.ui.design.SuggestionNote(Modifier.padding(top = 16.dp, start = 6.dp))
            Spacer(Modifier.height(orbitBottomClearance()))
        }
    }
}

@Composable
private fun WorkoutsSection(s: PlanUi, onSession: (String) -> Unit, onLibrary: () -> Unit, onAccept: (String) -> Unit, onDecline: (String) -> Unit, onBuild: () -> Unit) {
    val program = s.program
    if (!s.loaded) return
    if (s.care == CareStatus.PAUSED) {
        CarePausedCard(Modifier.padding(top = 16.dp))
        return
    }
    CareAdvice(s.care, Modifier.padding(top = 16.dp))
    if (program == null && s.care == CareStatus.ON) {
        Text(CareCopy.NO_PLAN_CHANGES, style = CoachType.Body, modifier = Modifier.padding(top = 16.dp, start = 6.dp))
        return
    }
    if (program == null) {
        CoachCard(Modifier.padding(top = 16.dp)) {
            Orb(if (s.building) OrbState.THINKING else OrbState.IDLE, Modifier.align(Alignment.CenterHorizontally), size = 90.dp)
            Text("Let's build your programme", style = CoachType.H2, modifier = Modifier.padding(top = 12.dp))
            Text("I'll pick sessions that fit your kit, limits and days. You can change anything later.", style = CoachType.Small, modifier = Modifier.padding(top = 6.dp))
            GradientButton(if (s.building) "Building…" else "Build my programme", onBuild, Modifier.fillMaxWidth().padding(top = 14.dp), enabled = !s.building)
        }
        return
    }
    val week = s.week ?: 1
    val phase = CoachCopy.phaseOf(week, program.weeks)
    val perPhase = CoachCopy.phaseWeeks(program.weeks)
    val weekInPhase = week - perPhase.take(phase).sum()
    CoachCard(Modifier.padding(top = 16.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text("Phase ${phase + 1} · ${CoachCopy.PHASES[phase]}", style = CoachType.H2, modifier = Modifier.weight(1f))
            Text("Week $weekInPhase of ${perPhase[phase]}", style = CoachType.Small)
        }
        Row(Modifier.padding(top = 14.dp).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (w in 1..program.weeks) {
                Box(
                    Modifier.weight(1f).height(8.dp).clip(RoundedCornerShape(4.dp))
                        .background(if (w < week) CoachColors.Violet else if (w == week) CoachColors.Pink else CoachColors.Track),
                )
            }
        }
        Row(Modifier.padding(top = 8.dp).fillMaxWidth()) {
            CoachCopy.PHASES.forEachIndexed { i, name ->
                if (perPhase[i] > 0) Text(
                    name, style = CoachType.Tiny.copy(color = if (i == phase) CoachColors.Lilac else CoachColors.Faint),
                    modifier = Modifier.weight(perPhase[i].toFloat()),
                )
            }
        }
        Text("Week $week of ${program.weeks}", style = CoachType.Tiny, modifier = Modifier.padding(top = 6.dp))
    }
    s.pending.firstOrNull()?.let { p ->
        CoachCard(Modifier.padding(top = 14.dp), color = CoachColors.Row) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                CoachMark(size = 24.dp)
                Text("Orbit suggests a change", style = CoachType.BodyStrong.copy(color = CoachColors.Lilac))
            }
            val text = (p.proposal as? dev.avijit.orbithealth.coach.engine.UpdateKit)?.let { dev.avijit.orbithealth.ui.coach.KitCopy.question(it, s.places) } ?: p.proposal.summary
            Text(text, style = CoachType.Body, modifier = Modifier.padding(top = 10.dp))
            if (p.big) Text("A bigger change, so it waits for your OK. You can undo it after.", style = CoachType.Tiny, modifier = Modifier.padding(top = 6.dp))
            Row(Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                GradientButton("Make the change", { onAccept(p.id) }, Modifier.weight(1f), height = 48.dp)
                OptionButton("Keep my plan", false, { onDecline(p.id) }, Modifier.weight(1f), height = 48.dp)
            }
            dev.avijit.orbithealth.ui.design.SuggestionNote(Modifier.padding(top = 6.dp))
        }
    }
    Text("This week's sessions", style = CoachType.Section, modifier = Modifier.padding(start = 6.dp, top = 20.dp, bottom = 10.dp))
    val athlete = s.setup?.athlete ?: Gender.FEMALE
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (s.thisWeek.isEmpty()) Text("No sessions this week: rest and recover.", style = CoachType.Small, modifier = Modifier.padding(start = 6.dp))
        s.thisWeek.forEach { (date, session) ->
            val shown = if (date == s.date) s.today?.session ?: session else session
            SessionCard(date, s.date, shown, s, athlete, onClick = { onSession(shown.id) })
        }
    }
    Row(
        Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 52.dp).clip(RoundedCornerShape(18.dp))
            .border(1.dp, CoachColors.Border, RoundedCornerShape(18.dp)).clickable(role = Role.Button, onClick = onLibrary).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Browse all ${s.pack.exercises.size} exercises", style = CoachType.Body.copy(color = CoachColors.Lilac), modifier = Modifier.weight(1f))
        dev.avijit.orbithealth.ui.components.Symbol(OrbitSymbol.Chev, size = 16.dp, tint = CoachColors.Lilac)
    }
}

@Composable
private fun SessionCard(date: LocalDate, today: LocalDate, session: SessionPlan, s: PlanUi, athlete: Gender, onClick: () -> Unit) {
    val first = session.items.firstOrNull()?.exerciseId
    val day = if (date == today) "Today" else date.dayOfWeek.getDisplayName(java.time.format.TextStyle.FULL, Locale.UK)
    val isToday = date == today
    val shape = RoundedCornerShape(20.dp)
    Row(
        Modifier.fillMaxWidth().clip(shape).background(if (isToday) CoachColors.Row else CoachColors.Card)
            .border(1.dp, if (isToday) CoachColors.Violet.copy(alpha = 0.3f) else CoachColors.Hairline, shape)
            .clickable(role = Role.Button, onClick = onClick).padding(10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        ExerciseMedia(first ?: "", athlete, Modifier.size(64.dp, 80.dp).clip(RoundedCornerShape(14.dp)), loop = false, orbSize = 40.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text("$day · ${CoachCopy.whereName(session.where)}", style = CoachType.Tiny.copy(color = if (isToday) CoachColors.PinkText else CoachColors.Muted))
            Text(session.name, style = CoachType.BodyStrong)
            Text("${session.items.size} exercises · ${CoachCopy.minutes(session)} min · ${CoachCopy.kitLine(session, s.pack)}", style = CoachType.Small)
        }
    }
}

@Composable
private fun MealsSection(s: PlanUi, onProvePortion: ((String, Int) -> Unit)? = null, onAskCoach: ((String) -> Unit)? = null) {
    val monday = s.date.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
    var day by rememberSaveable { mutableStateOf(s.date.toEpochDay()) }
    val swaps = remember { mutableStateMapOf<String, Int>() }
    val date = LocalDate.ofEpochDay(day)
    val slots = MealPlanner.day(s.pack.meals, date, s.facts, s.mealMoves, swaps, diet = s.diet)
    val kcal = slots.sumOf { it.template?.kcal ?: 0 }
    val protein = slots.sumOf { it.template?.proteinG ?: 0 }
    Text(
        (s.program?.name?.let { "$it · " } ?: "") + "about ${"%,d".format(kcal)} kcal · $protein g protein",
        style = CoachType.Small, modifier = Modifier.padding(start = 6.dp, top = 14.dp),
    )
    Row(Modifier.fillMaxWidth().padding(top = 12.dp).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in 0L..6L) {
            val d = monday.plusDays(i)
            val on = d.toEpochDay() == day
            val shape = RoundedCornerShape(16.dp)
            Column(
                Modifier.width(44.dp).heightIn(min = 58.dp).clip(shape).background(if (on) CoachColors.Selected else CoachColors.Card)
                    .border(if (on) 1.5.dp else 1.dp, if (on) CoachColors.Violet else CoachColors.Hairline, shape)
                    .clickable(role = Role.Tab) { day = d.toEpochDay() },
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
            ) {
                Text(CoachCopy.dayShort(d.dayOfWeek.value), style = CoachType.Tiny.copy(color = if (on) CoachColors.Lilac else CoachColors.Faint))
                Text("${d.dayOfMonth}", style = CoachType.BodyStrong.copy(color = if (on) Color.White else CoachColors.Soft))
            }
        }
    }
    val hhmm = DateTimeFormatter.ofPattern("HH:mm")
    Column(Modifier.padding(top = 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        slots.forEach { slot ->
            val t = slot.template
            val shape = RoundedCornerShape(20.dp)
            Column(
                Modifier.fillMaxWidth().clip(shape).background(CoachColors.Card).border(1.dp, CoachColors.Hairline, shape)
                    .clickable(role = Role.Button) { val k = "$date/${slot.meal}"; swaps[k] = (swaps[k] ?: 0) + 1 }
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row {
                    Text("${slot.meal.uppercase()} · ${hhmm.format(slot.time)}", style = CoachType.Eyebrow, modifier = Modifier.weight(1f))
                    if (t != null) Text("${t.kcal} kcal · ${t.proteinG} g", style = CoachType.Tiny.copy(color = CoachColors.Lilac))
                }
                Text(t?.name ?: "No ideas fit your preferences yet", style = CoachType.BodyStrong)
                Text(slot.note ?: t?.let { "${it.prepMin} min" + if ("quick" in it.tags) " · quick" else "" } ?: "", style = CoachType.Small)
                val grams = t?.portionGrams
                if (grams != null && onProvePortion != null && date == s.date) {
                    dev.avijit.orbithealth.ui.design.ChipAction("Show the scale", { onProvePortion(slot.meal, grams) }, color = CoachColors.Lilac)
                }
                if (t == null && slot.note == MealPlanner.ASK_COACH && onAskCoach != null) {
                    dev.avijit.orbithealth.ui.design.ChipAction("Ask your coach", { onAskCoach(slot.meal) }, color = CoachColors.Lilac)
                }
                if (t != null) dev.avijit.orbithealth.ui.design.SuggestionNote()
            }
        }
    }
    var shopping by rememberSaveable { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        OptionButton("Swap a meal", false, { slots.firstOrNull()?.let { val k = "$date/${it.meal}"; swaps[k] = (swaps[k] ?: 0) + 1 } }, Modifier.weight(1f), height = 48.dp)
        OptionButton(if (shopping) "Hide list" else "Shopping list", shopping, { shopping = !shopping }, Modifier.weight(1f), height = 48.dp)
    }
    if (shopping) ShoppingListCard(ShoppingList.build(ShoppingList.week(s.pack.meals, date, s.facts, s.mealMoves, swaps)), Modifier.padding(top = 12.dp))
    Text("Tap a meal to swap it. Values are estimates.", style = CoachType.Tiny, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
}

/** The week's shopping list, by aisle, with how many meals use each item. */
@Composable
private fun ShoppingListCard(groups: List<Pair<String, List<ShoppingItem>>>, modifier: Modifier = Modifier) {
    CoachCard(modifier, radius = 22.dp, padding = 16.dp) {
        Text("Shopping list for the week", style = CoachType.H2, modifier = Modifier.semantics { heading() })
        Text("From this week's meals. A guide: check your cupboards first.", style = CoachType.Small, modifier = Modifier.padding(top = 4.dp))
        if (groups.isEmpty()) Text("No meals planned yet.", style = CoachType.Small, modifier = Modifier.padding(top = 10.dp))
        groups.forEach { (aisle, items) ->
            Text(aisle.uppercase(Locale.UK), style = CoachType.Eyebrow, modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
            items.forEach { item ->
                Row(Modifier.fillMaxWidth().heightIn(min = 32.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(item.name, style = CoachType.Body, modifier = Modifier.weight(1f))
                    if (item.meals > 1) Text("× ${item.meals} meals", style = CoachType.Tiny.copy(color = CoachColors.Lilac))
                }
            }
        }
    }
}

/** Session preview (Session.dc.html): what's in it, the loads, why it changed, and Start. */
@Composable
fun SessionPreviewContent(
    s: PlanUi,
    sessionId: String,
    onBack: () -> Unit,
    onStart: () -> Unit,
    onChange: () -> Unit,
    onExercise: (String) -> Unit,
) {
    val session = s.session(sessionId)
    val athlete = s.setup?.athlete ?: Gender.FEMALE
    CoachGround {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 18.dp)) { BackButton(onBack) }
            if (s.care == CareStatus.PAUSED) {
                CarePausedCard(Modifier.padding(16.dp))
                return@Column
            }
            if (session == null) {
                Text(if (s.care == CareStatus.ON) CareCopy.REST_DAY else "This session isn't in your plan any more.", style = CoachType.Body, modifier = Modifier.padding(20.dp))
                return@Column
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                val isToday = s.today?.session?.id == session.id
                Text(
                    (if (isToday) "Today" else CoachCopy.dayLong(session.dayOfWeek)) + " · ${CoachCopy.whereName(session.where)} · ${CoachCopy.minutes(session)} min",
                    style = CoachType.Small, modifier = Modifier.padding(top = 18.dp),
                )
                Text(session.name, style = CoachType.H1.copy(fontSize = 28.sp), modifier = Modifier.padding(top = 4.dp).semantics { heading() })
                val why = (if (isToday) s.today?.reason else null) ?: limitsLine(s)
                if (why != null) CoachLine(why, Modifier.padding(top = 16.dp))
                CareAdvice(s.care, Modifier.padding(top = 16.dp))
                Column(Modifier.padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    session.items.forEach { item ->
                        val e = s.pack.exercise(item.exerciseId)
                        val load = s.loads[item.exerciseId] ?: item.loadKg
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).background(CoachColors.Card).clickable(role = Role.Button) { onExercise(item.exerciseId) }.padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically,
                        ) {
                            ExerciseMedia(item.exerciseId, athlete, Modifier.size(52.dp, 64.dp).clip(RoundedCornerShape(12.dp)), loop = false, orbSize = 32.dp)
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(e?.name ?: item.exerciseId, style = CoachType.BodyStrong)
                                Text(CoachCopy.prescription(item.sets, item.reps, load), style = CoachType.Small)
                            }
                            val old = item.loadKg
                            if (load != null && old != null && load > old) {
                                Text(
                                    "+${CoachCopy.load(load - old)}", style = CoachType.Tiny.copy(color = CoachColors.Mint, fontWeight = FontWeight(600)),
                                    modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(CoachColors.MintDeep).padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
            Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GradientButton("Start workout", onStart, Modifier.weight(1f), height = 58.dp, play = true)
                SquareButton(OrbitSymbol.Chat, "Change this session", onChange, size = 58.dp)
            }
        }
    }
}

private fun limitsLine(s: PlanUi): String? {
    val l = s.setup?.limits ?: return null
    val parts = listOfNotNull("knee".takeIf { l.knees }, "back".takeIf { l.back }, "wrist".takeIf { l.wrists })
    return when {
        parts.isNotEmpty() -> "${parts.joinToString("- and ").replaceFirstChar(Char::uppercase)}-friendly picks only, as you asked. Tell me if anything feels off."
        l.noJumping -> "No jumping today, as you asked."
        else -> null
    }
}
