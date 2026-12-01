package com.miniwhatnot.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.miniwhatnot.android.data.ShowSummary
import com.miniwhatnot.android.data.asMoney
import com.miniwhatnot.android.ui.theme.Danger
import com.miniwhatnot.android.ui.theme.Line
import com.miniwhatnot.android.ui.theme.LiveRed
import com.miniwhatnot.android.ui.theme.Muted

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(onOpenShow: (String) -> Unit, onOpenControls: () -> Unit, vm: HomeViewModel = viewModel()) {
    val s by vm.state.collectAsStateWithLifecycle()
    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("mini·whatnot", fontWeight = FontWeight.Bold) },
                actions = { IconButton(onClick = onOpenControls) { Icon(Icons.Outlined.Shield, "Account controls") } },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
            )
        },
    ) { pad ->
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize().padding(pad),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(span = { GridItemSpan(2) }) {
                Column {
                    Text("Shopping as", color = Muted, fontSize = 12.sp)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 6.dp)) {
                        items(vm.personaIds) { id ->
                            val u = s.users.find { it.id == id }
                            FilterChip(
                                selected = s.me == id,
                                onClick = { vm.switchUser(id) },
                                label = { Text("@" + (u?.handle ?: id) + (u?.let { " · " + (it.region ?: it.country) } ?: "")) },
                            )
                        }
                    }
                }
            }
            s.error?.let { err -> item(span = { GridItemSpan(2) }) { Text(err, color = Danger, fontSize = 13.sp) } }
            item(span = { GridItemSpan(2) }) { Text("Live now", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold) }
            items(s.shows, key = { it.show.id }) { ShowCard(it) { onOpenShow(it.show.id) } }
        }
    }
}

private val categoryEmoji = mapOf(
    "TRADING_CARDS" to "⚡️", "SPORTS_CARDS" to "🏈", "LIVE_PLANTS" to "🌿", "KNIVES" to "🔪",
    "FIREWORKS" to "🎆", "SNEAKERS" to "👟", "FUNKO" to "🧸", "COMICS" to "💥",
)

@Composable
private fun ShowCard(s: ShowSummary, onClick: () -> Unit) {
    Column(Modifier.clip(RoundedCornerShape(14.dp)).border(1.dp, Line, RoundedCornerShape(14.dp)).clickable(onClick = onClick)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(0.8f)
                .background(Brush.linearGradient(listOf(Color(0xFF2B2F6B), Color(0xFF4A1F4F)))),
        ) {
            Text(categoryEmoji[s.show.category] ?: "📦", fontSize = 48.sp, modifier = Modifier.align(Alignment.Center))
            Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("LIVE", fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(50)).background(LiveRed).padding(horizontal = 8.dp, vertical = 2.dp))
                Spacer(Modifier.width(6.dp))
                Text("👀 ${s.viewers}", fontSize = 11.sp, modifier = Modifier.clip(RoundedCornerShape(50)).background(Color(0x88000000)).padding(horizontal = 8.dp, vertical = 2.dp))
            }
            s.auction?.takeIf { it.running }?.let { a ->
                Text(
                    (a.highBid?.amountCents ?: a.startingPriceCents).asMoney(),
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.align(Alignment.BottomStart).padding(8.dp).clip(RoundedCornerShape(6.dp)).background(Color(0xAA000000)).padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Column(Modifier.padding(10.dp)) {
            Text("@${s.sellerHandle}", color = Muted, fontSize = 12.sp)
            Text(s.show.title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}
