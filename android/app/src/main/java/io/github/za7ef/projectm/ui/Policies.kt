// Copyright © 2026 za7ef
// Usage and privacy policies for the Android app (same rules as iOS, with the Android storage details).
@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package io.github.za7ef.projectm.ui


import io.github.za7ef.projectm.R
import io.github.za7ef.projectm.core.L

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class PolicyKind { terms, privacy }

object Policies {
    val UPDATED: String get() = L.s(R.string.s0067)

    val terms = listOf(
        L.s(R.string.s0354) to L.s(R.string.s0188),
        L.s(R.string.s0749) to L.s(R.string.s0031),
        L.s(R.string.s0315) to L.s(R.string.s1092),
        L.s(R.string.s0190) to L.s(R.string.s1069),
        L.s(R.string.s0646) to L.s(R.string.s0830),
        L.s(R.string.s0267) to L.s(R.string.s1091),
        L.s(R.string.s0930) to L.s(R.string.s0381),
        L.s(R.string.s0317) to L.s(R.string.s1068),
        L.s(R.string.s0294) to L.s(R.string.s0508),
        L.s(R.string.s0651) to L.s(R.string.s0849),
        L.s(R.string.s0421) to L.s(R.string.s0292),
        L.s(R.string.s0295) to L.s(R.string.s1075),
    )

    val privacy = listOf(
        L.s(R.string.s0319) to L.s(R.string.s0747),
        L.s(R.string.s0900) to L.s(R.string.s0390),
        L.s(R.string.s0432) to L.s(R.string.s0623),
        L.s(R.string.s0897) to L.s(R.string.s0862),
        L.s(R.string.s0277) to L.s(R.string.s0276),
        L.s(R.string.s0898) to L.s(R.string.s1058),
        L.s(R.string.s0899) to L.s(R.string.s0399),
        L.s(R.string.s0256) to L.s(R.string.s0850),
        L.s(R.string.s0285) to L.s(R.string.s1080),
        L.s(R.string.s0284) to L.s(R.string.s0869),
        L.s(R.string.s0414) to L.s(R.string.s0346),
        L.s(R.string.s0491) to L.s(R.string.s0062),
        L.s(R.string.s0240) to L.s(R.string.s0289),
        L.s(R.string.s0299) to L.s(R.string.s0868),
    )
}

@Composable
fun PolicyScreen(kind: PolicyKind, back: () -> Unit) {
    BackHandler(onBack = back)
    val sections = if (kind == PolicyKind.terms) Policies.terms else Policies.privacy
    TextPage(if (kind == PolicyKind.terms) L.s(R.string.s0732) else L.s(R.string.s0733), back) {
        Text(Policies.UPDATED, color = PM.secondary, fontSize = 13.sp)
        sections.forEach { (t, b) ->
            Text(t, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, modifier = Modifier.padding(top = 18.dp))
            Text(b, color = PM.secondary, fontSize = 15.sp, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
fun TextPage(title: String, back: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, top = 100.dp).padding(bottom = listBottomPadding())
            .navigationBarsPadding(), content = content)
        SoftTopBar(title, back = back)
    }
}
