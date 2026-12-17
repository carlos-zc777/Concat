// SPDX-License-Identifier: AGPL-3.0-or-later

package app.concat.editor.ui

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import app.concat.editor.R
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ConcatIcon
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing
import kotlinx.coroutines.launch

/** Whether the guide was ever shown: once, to whoever opens Corte for the first time. */
object GuideSeen {
    private fun prefs(context: Context) = context.getSharedPreferences("app.corte.guide", Context.MODE_PRIVATE)
    fun seen(context: Context) = prefs(context).getBoolean("seen", false)
    fun mark(context: Context) = prefs(context).edit { putBoolean("seen", true) }
}

private class GuidePage(val icon: ImageVector, @StringRes val title: Int, @StringRes val lines: List<Int>)

private val PAGES = listOf(
    GuidePage(ConcatIcons.Film, R.string.phoneGuide_startTitle, listOf(R.string.phoneGuide_start1, R.string.phoneGuide_start2, R.string.phoneGuide_start3)),
    GuidePage(ConcatIcons.Wand, R.string.phoneGuide_cleanTitle, listOf(R.string.phoneGuide_clean1, R.string.phoneGuide_clean2, R.string.phoneGuide_clean3)),
    GuidePage(ConcatIcons.Agent, R.string.phoneGuide_agentTitle, listOf(R.string.phoneGuide_agent1, R.string.phoneGuide_agent2, R.string.phoneGuide_agent3, R.string.phoneGuide_agent4)),
    GuidePage(ConcatIcons.Export, R.string.phoneGuide_endTitle, listOf(R.string.phoneGuide_end1, R.string.phoneGuide_end2, R.string.phoneGuide_end3)),
)

/** Four pages on how Corte is used, to swipe through or leave at once. */
@Composable
fun GuideScreen(onDone: () -> Unit, onAgents: () -> Unit) {
    BackHandler(onBack = onDone)
    val pager = rememberPagerState { PAGES.size }
    val scope = rememberCoroutineScope()
    val last = pager.currentPage == PAGES.lastIndex
    Column(Modifier.fillMaxSize().background(ConcatColors.page).safeDrawingPadding().padding(Spacing.lg)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onDone) { Text(stringResource(R.string.phoneGuide_skip), color = ConcatColors.fgMuted) }
        }
        HorizontalPager(pager, Modifier.fillMaxWidth().weight(1f)) { index ->
            val page = PAGES[index]
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.sm),
                verticalArrangement = Arrangement.spacedBy(Spacing.lg, Alignment.CenterVertically),
            ) {
                Box(Modifier.size(76.dp).clip(CircleShape).background(ConcatColors.accentSoft), contentAlignment = Alignment.Center) {
                    ConcatIcon(page.icon, tint = ConcatColors.accent, size = 34.dp)
                }
                Text(stringResource(page.title), style = ConcatType.display, color = ConcatColors.fg)
                page.lines.forEachIndexed { at, line ->
                    Row(horizontalArrangement = Arrangement.spacedBy(Spacing.md)) {
                        Text("${at + 1}", style = ConcatType.heading, color = ConcatColors.accent)
                        Text(stringResource(line), style = ConcatType.body, color = ConcatColors.fg)
                    }
                }
                if (page.icon == ConcatIcons.Agent) {
                    TextButton(onClick = onAgents) { Text(stringResource(R.string.phoneAgents_open), color = ConcatColors.accent) }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical = Spacing.md), horizontalArrangement = Arrangement.Center) {
            for (index in PAGES.indices) {
                val colour by animateColorAsState(if (index == pager.currentPage) ConcatColors.accent else ConcatColors.lineStrong, label = "page")
                Box(Modifier.padding(horizontal = 4.dp).size(8.dp).clip(CircleShape).background(colour))
            }
        }
        AccentButton(
            stringResource(if (last) R.string.phoneGuide_begin else R.string.phoneGuide_next),
            onClick = { if (last) onDone() else scope.launch { pager.animateScrollToPage(pager.currentPage + 1) } },
            modifier = Modifier.fillMaxWidth(), height = 48.dp,
        )
        Spacer(Modifier.height(Spacing.xs))
    }
}
