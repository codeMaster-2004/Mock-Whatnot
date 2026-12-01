package com.miniwhatnot.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.miniwhatnot.android.data.Auction
import com.miniwhatnot.android.data.UserDecision
import com.miniwhatnot.android.data.asMoney
import com.miniwhatnot.android.ui.theme.Danger
import com.miniwhatnot.android.ui.theme.Info
import com.miniwhatnot.android.ui.theme.Lime
import com.miniwhatnot.android.ui.theme.LiveRed
import com.miniwhatnot.android.ui.theme.Muted
import com.miniwhatnot.android.ui.theme.Warn
import kotlinx.coroutines.delay

@Composable
fun LiveShowScreen(showId: String, onBack: () -> Unit, onOpenControls: () -> Unit) {
    val vm: LiveShowViewModel = viewModel(key = showId) { LiveShowViewModel(showId) }
    val s by vm.state.collectAsStateWithLifecycle()
    var whyFor by remember { mutableStateOf<UserDecision?>(null) }

    Box(
        Modifier.fillMaxSize().background(
            Brush.verticalGradient(listOf(Color(0xFF2B2F6B), Color(0xFF3A1F4F), Color(0xFF0E0F13))),
        ),
    ) {
        // Stand-in for the video player. The rest of the screen is the auction overlay, as on the real thing.
        Text("📦", fontSize = 80.sp, modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 110.dp))

        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            TopBar(s, onBack)
            Spacer(Modifier.weight(1f))
            ChatFeed(s.feed, Modifier.fillMaxWidth().height(220.dp).padding(horizontal = 12.dp))
            s.auction?.let { AuctionCard(it, s, vm, onWhy = { d -> whyFor = d }) }
            ChatInput(vm::chat)
        }

        AnimatedVisibility(s.notice != null, modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 64.dp, start = 12.dp, end = 12.dp)) {
            s.notice?.let { n ->
                LaunchedEffect(n) { delay(8_000); vm.dismissNotice() }
                NoticeBanner(n.text, n.level, n.decision, onWhy = { whyFor = it }, onDismiss = vm::dismissNotice)
            }
        }
    }

    whyFor?.let { d ->
        WhySheet(d, onDismiss = { whyFor = null }, onVerify = { vm.verifyId(); whyFor = null }, onOpenControls = { whyFor = null; onOpenControls() })
    }
}

@Composable
private fun TopBar(s: LiveState, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Column(Modifier.weight(1f)) {
            Text("@${s.sellerHandle}", fontWeight = FontWeight.Bold)
            Text(s.title, fontSize = 12.sp, color = Color(0xCCFFFFFF), maxLines = 1)
        }
        Pill(if (s.connected) "LIVE" else "…", if (s.connected) LiveRed else Muted)
        Spacer(Modifier.width(6.dp))
        Pill("👀 ${s.viewers}", Color(0x88000000))
    }
}

@Composable
private fun Pill(text: String, bg: Color) =
    Text(text, fontSize = 11.sp, fontWeight = FontWeight.Bold, modifier = Modifier.clip(RoundedCornerShape(50)).background(bg).padding(horizontal = 8.dp, vertical = 3.dp))

@Composable
private fun ChatFeed(feed: List<FeedItem>, modifier: Modifier) {
    val list = rememberLazyListState()
    LaunchedEffect(feed.size) { if (feed.isNotEmpty()) list.animateScrollToItem(feed.lastIndex) }
    LazyColumn(modifier, state = list, verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.Bottom)) {
        items(feed, key = { it.key }) { item ->
            when (item) {
                is FeedItem.Chat -> Text(buildString { append(item.handle); append("  "); append(item.text) }, fontSize = 14.sp)
                is FeedItem.System -> Text(item.text, fontSize = 13.sp, color = if (item.highlight) Lime else Color(0xCCFFFFFF), fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun AuctionCard(a: Auction, s: LiveState, vm: LiveShowViewModel, onWhy: (UserDecision) -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(a.id) { while (true) { now = System.currentTimeMillis(); delay(100) } }
    val left = (a.endsAtMs - (now + s.clockSkewMs)).coerceAtLeast(0)
    val urgent = a.running && left < 10_000
    val clockColor by animateColorAsState(if (urgent) Danger else Color.White, label = "clock")
    val elig = s.eligibility?.takeIf { it.blocksAction && a.running }

    Column(
        Modifier.fillMaxWidth().padding(12.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surface).padding(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(a.title, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 2)
            Pill(if (a.suddenDeath) "SUDDEN DEATH" else "ANTI-SNIPE", if (a.suddenDeath) Danger.copy(alpha = .3f) else Info.copy(alpha = .3f))
        }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(a.highBid?.let { "Top bid · @${it.bidderHandle}" } ?: "Starting at", color = Muted, fontSize = 12.sp)
                Text((a.highBid?.amountCents ?: a.startingPriceCents).asMoney(), fontSize = 30.sp, fontWeight = FontWeight.Bold)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(if (a.running) "Ends in" else a.status, color = Muted, fontSize = 12.sp)
                Text(if (a.running) "%.1fs".format(left / 1000.0) else "—", fontSize = 30.sp, fontWeight = FontWeight.Bold, color = clockColor)
            }
        }
        if (elig != null) {
            Column(
                Modifier.fillMaxWidth().padding(top = 10.dp).clip(RoundedCornerShape(10.dp))
                    .border(1.dp, if (elig.action == "BLOCK") Danger else Warn, RoundedCornerShape(10.dp)).padding(10.dp),
            ) {
                Text(if (elig.action == "BLOCK") "You can't bid on this" else "One more step", fontWeight = FontWeight.Bold, color = if (elig.action == "BLOCK") Danger else Warn)
                elig.messages.forEach { Text(it, fontSize = 13.sp) }
                TextButton(onClick = { onWhy(elig) }) { Text("Why? / What can I do?") }
            }
        }
        if (a.running) {
            Button(
                onClick = { vm.bid(a.minNextBid()) },
                enabled = elig == null,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp).height(52.dp),
            ) { Text("Bid ${a.minNextBid().asMoney()}", fontSize = 17.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun ChatInput(onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(value = text, onValueChange = { text = it.take(280) }, placeholder = { Text("Say something…") }, singleLine = true, modifier = Modifier.weight(1f))
        IconButton(onClick = { onSend(text); text = "" }) { Icon(Icons.AutoMirrored.Filled.Send, "Send") }
    }
}

@Composable
private fun NoticeBanner(text: String, level: String, decision: UserDecision?, onWhy: (UserDecision) -> Unit, onDismiss: () -> Unit) {
    val color = when (level) { "safety" -> Warn; "warning" -> Danger; else -> Info }
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
            .border(1.dp, color, RoundedCornerShape(14.dp)).padding(12.dp),
    ) {
        Text(if (level == "safety") "🛡️ ${if (decision?.action == "HOLD") "Held" else "Blocked"}" else "Heads up", fontWeight = FontWeight.Bold, color = color)
        Text(text, fontSize = 14.sp)
        Row {
            if (decision != null) TextButton(onClick = { onWhy(decision) }) { Text("Why?") }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = onDismiss) { Text("Dismiss") }
        }
    }
}

/**
 * The "why" screen. Every block or hold the user sees comes from a server-side Decision, so the
 * explanation and the way forward (remediation) are always the ones the engine actually used.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WhySheet(d: UserDecision, onDismiss: () -> Unit, onVerify: () -> Unit, onOpenControls: () -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 20.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (d.action == "HOLD") "This needs one more step" else "Why this was blocked", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            d.messages.forEach { Text("• $it") }
            d.remediations.forEach { r ->
                when (r.kind) {
                    "VERIFY_ID" -> Button(onClick = onVerify, modifier = Modifier.fillMaxWidth()) { Text(r.label) }
                    "OPEN_ACCOUNT_CONTROLS" -> OutlinedButton(onClick = onOpenControls, modifier = Modifier.fillMaxWidth()) { Text(r.label) }
                    else -> OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) { Text(r.label) }
                }
            }
            Text("Reference: ${d.id}", color = Muted, fontSize = 12.sp)
        }
    }
}
