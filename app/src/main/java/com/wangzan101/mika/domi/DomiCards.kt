package com.wangzan101.mika.domi

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.wangzan101.mika.R
import com.wangzan101.mika.ui.components.*
import com.wangzan101.mika.ui.theme.*

internal data class Source(val id: String, val name: String, val icon: Int)
internal val sources = listOf(
    Source("workbuddy", "WorkBuddy", R.drawable.domi_workbuddy),
    Source("qoder", "Qoder", R.drawable.domi_qoder),
    Source("kiro", "Kiro", R.drawable.domi_kiro),
    Source("cursor", "Cursor", R.drawable.domi_cursor),
    Source("qwenwork", "Qwen", R.drawable.domi_qwenwork),
)

@Composable
internal fun Source.label() = if (id == "qwenwork") stringResource(R.string.domi_qwen) else name

@Composable
internal fun Logo(icon: Int = R.drawable.domi_mark, size: Int = 38) {
    val mark = icon == R.drawable.domi_mark
    Box(Modifier.size(size.dp).clip(RoundedCornerShape((size * .27f).dp))
        .background(if (mark) Color.Black else Color.White), contentAlignment = Alignment.Center) {
        Image(painterResource(icon), null, Modifier.requiredSize((size * when {
            mark -> 1.55f
            icon == R.drawable.domi_mika -> 1f
            else -> .76f
        }).dp))
    }
}

@Composable
internal fun DomiCard(first: Boolean = false, connected: Boolean = false) {
    val c = MikaTheme.colors
    val ctx = LocalContext.current
    val installed = remember(ctx) { ctx.domiStatus() == Installation.Ready }
    val open = { DomiRequest.open(detail = connected) }
    GroupCard(Modifier.padding(bottom = 4.dp)) {
        Column(Modifier.fillMaxWidth().clickable(onClick = open).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Logo(size = if (first) 48 else 38)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(if (first) stringResource(R.string.domi_hero) else "Domi", style = MikaType.Title, color = c.ink)
                    Text(stringResource(when {
                        connected -> R.string.domi_connected
                        first -> R.string.domi_intro
                        else -> R.string.domi_hero
                    }), style = MikaType.Caption, color = if (connected) c.ok else c.ink2)
                }
                if (!first) RowChevron()
            }
            if (first) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    sources.forEach { Logo(it.icon, 27) }
                    Spacer(Modifier.weight(1f))
                    Text("Domi", color = c.ink3, style = MikaType.Label)
                }
                MikaButton(stringResource(if (installed) R.string.domi_connect else R.string.domi_about), open, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun DomiSources(query: String = "", heading: Boolean = true, leave: () -> Unit = {}): Boolean {
    val matches = sources.filter { it.id.contains(query, true) || it.label().contains(query, true) }
    if (matches.isEmpty()) return false
    val c = MikaTheme.colors
    if (heading) GroupLabel(stringResource(R.string.domi_more))
    GroupCard {
        matches.forEachIndexed { index, source ->
            if (index > 0) Box(Modifier.fillMaxWidth().padding(start = 60.dp).height(1.dp).background(c.hair))
            Row(Modifier.fillMaxWidth().clickable {
                leave()
                DomiRequest.open(source.id)
            }.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Logo(source.icon, 32)
                Text(source.label(), Modifier.weight(1f), style = MikaType.Body, color = c.ink)
                Text("Domi", style = MikaType.Hint, color = c.ink3)
                RowChevron()
            }
        }
    }
    return true
}

@Composable
internal fun ModelRow(id: String, selected: Boolean, first: Boolean, pick: () -> Unit) {
    val service = id.substringBefore('/', "")
    val source = sources.firstOrNull { service.startsWith(it.id, true) }
    ListRow(null, id.substringAfter('/'), source?.label() ?: service, first = first, onClick = pick) {
        if (selected) Icon(MikaIcons.Check, null, Modifier.size(21.dp), tint = MikaTheme.colors.ink)
    }
}

@Composable
internal fun ColumnScope.AllModels(options: List<com.wangzan101.mika.settings.ModelOption>, selection: String, pick: (String) -> Unit) {
    var query by remember { mutableStateOf("") }
    SearchField(query, { query = it }, stringResource(R.string.domi_search), Modifier.padding(16.dp), onClear = { query = "" })
    val matches = options.filter { it.id.contains(query.trim(), true) || it.displayName.contains(query.trim(), true) }
    if (matches.isEmpty()) FooterNote(stringResource(R.string.domi_no_result))
    val state = androidx.compose.foundation.lazy.rememberLazyListState()
    LaunchedEffect(query) { state.scrollToItem(0) }
    androidx.compose.foundation.lazy.LazyColumn(Modifier.fillMaxWidth().weight(1f).padding(horizontal = 16.dp), state = state) {
        items(matches.size, key = { matches[it].id }) { index ->
            val id = matches[index].id
            ModelRow(id, id == selection, index == 0) { pick(id) }
        }
    }
}
