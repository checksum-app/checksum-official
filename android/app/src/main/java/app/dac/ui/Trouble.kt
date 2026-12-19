package app.dac.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * In place of the whole app when its records can't be opened: why, and a way to try again.
 * [again] says whether that worked.
 */
@Composable
fun TroubleScreen(why: String, again: () -> Boolean) {
    val haptics = rememberHaptics()
    Box(Modifier.fillMaxSize().background(Page).safeDrawingPadding().verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
        Box(Modifier.widthIn(max = 440.dp).padding(16.dp)) {
            EmptyState(Scene.Receipt, "Your groups can't be opened", why) {
                BigButton("Try again") { if (again()) haptics.confirm() else haptics.reject() }
            }
        }
    }
}

/** What to tell the person when the database says [said] on opening. */
fun troubleFor(said: String): String =
    if ("malformed" in said || "not a database" in said) "The file they're kept in is damaged. Everyone else in a group still has it on their own phone, so they can invite you back in."
    else "This usually means the phone's storage is full. Make some room and try again. Nothing you've added is lost."
