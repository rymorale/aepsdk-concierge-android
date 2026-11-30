/*
 * Copyright 2026 Adobe. All rights reserved.
 * This file is licensed to you under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy
 * of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under
 * the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR REPRESENTATIONS
 * OF ANY KIND, either express or implied. See the License for the specific language
 * governing permissions and limitations under the License.
 */

package com.adobe.marketing.mobile.conciergetestapp.headless

import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import com.adobe.marketing.mobile.concierge.Concierge
import com.adobe.marketing.mobile.concierge.ConciergeAction
import com.adobe.marketing.mobile.concierge.ConciergeConfigurationException
import com.adobe.marketing.mobile.concierge.ConciergeConversation
import com.adobe.marketing.mobile.concierge.ConciergeConversationState
import com.adobe.marketing.mobile.concierge.ConciergeElement
import com.adobe.marketing.mobile.concierge.ConciergeFeedback
import com.adobe.marketing.mobile.concierge.ConciergeInteraction
import com.adobe.marketing.mobile.concierge.ConciergeMessage
import com.adobe.marketing.mobile.concierge.ConciergeSendResult
import com.adobe.marketing.mobile.conciergetestapp.theme.ConciergeAppTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import java.util.UUID

private const val TAG = "HeadlessChat"
private const val SURFACE =
    "web://brand-concierge-demo-stage.corp.ethos270-stage-va7.ethos.adobe.net/customer-pages/745F37C35E4B776E0A49421B@AdobeOrg/acom_m15/index.html"

// Brand Concierge routes the handoff by this keyword. Use the one your agent is configured for.
private const val CHECKOUT_ROUTING_HINT = "successful-checkout"
private val CARD_WIDTH = 240.dp
private val CARD_SPACING = 12.dp
private val SUGGESTION_MAX_WIDTH = 240.dp

// The empty state. A headless app owns its content; nothing is read from a theme JSON.
private const val WELCOME_HEADING = "Welcome to Brand Concierge!"
private const val WELCOME_SUBHEADING = "I'm your personal guide to sports gear, training and stores. Try one of these:"
private val WELCOME_PROMPTS = listOf(
    "I would like basketball shoes.",
    "I want to see volleyball training plans.",
    "Help me find running gear for my first 10K.",
    "Where is the nearest store?"
)

/**
 * A chat UI drawn by the app on top of [ConciergeConversation]. The extension handles the session,
 * identity, consent and analytics; the app draws every message.
 */
class HeadlessChatActivity : ComponentActivity() {

    private val viewModel: HeadlessChatViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ConciergeAppTheme {
                Surface(Modifier.fillMaxSize()) {
                    HeadlessChatScreen(viewModel)
                }
            }
        }
    }
}


/** Keeps the conversation across configuration changes and closes it with the screen. */
class HeadlessChatViewModel : ViewModel() {

    /** Null while the conversation starts, or if it failed to start. */
    var conversation by mutableStateOf<ConciergeConversation?>(null)
        private set

    /** Why the conversation failed to start, or null. */
    var error by mutableStateOf<String?>(null)
        private set

    private var startJob: Job? = null

    init {
        start()
    }

    /** Replaces the conversation with an empty one. The Concierge session stays the same. */
    fun newChat() {
        end()
        start()
    }

    /**
     * Simulates a completed checkout for [card] and hands it to Brand Concierge, which replies in
     * the conversation. A real app would call this after its own checkout flow finishes.
     */
    fun buy(card: ConciergeElement.ProductCard) {
        val name = card.productName ?: card.id
        Concierge.sendDataHandoff(
            routingHint = CHECKOUT_ROUTING_HINT,
            xdmFields = mapOf(
                "commerce" to mapOf(
                    "purchases" to mapOf("value" to 1),
                    "order" to mapOf("purchaseID" to UUID.randomUUID().toString())
                ),
                "productListItems" to listOf(mapOf("name" to name, "quantity" to 1))
            ),
            localMessage = "Your order for $name is confirmed!"
        ) { accepted, rejectReason ->
            Log.d(TAG, "Checkout handoff for $name: accepted=$accepted, rejectReason=$rejectReason")
        }
    }

    override fun onCleared() = end()

    private fun start() {
        error = null
        Log.d(TAG, "Starting conversation")
        startJob = viewModelScope.launch {
            val started = try {
                Concierge.conversation(listOf(SURFACE)).also { it.track(ConciergeInteraction.Opened) }
            } catch (e: ConciergeConfigurationException) {
                error = e.message
                Log.d(TAG, "Conversation failed to start: ${e.message}")
                return@launch
            }
            conversation = started
            Log.d(TAG, "Conversation started")
            logState(started)
        }
    }

    private fun end() {
        startJob?.cancel()
        conversation?.let {
            it.track(ConciergeInteraction.Closed)
            it.close()
            Log.d(TAG, "Conversation closed")
        }
        conversation = null
    }

    /**
     * For debugging: logs what the conversation holds. Filter with `adb logcat -s HeadlessChat`.
     * Messages are logged when anything but streaming text changes, so a streaming response logs
     * once when it starts and once when it finishes.
     */
    private fun CoroutineScope.logState(conversation: ConciergeConversation) {
        launch { conversation.state.collect { Log.d(TAG, "state: $it") } }
        launch {
            conversation.messages
                .distinctUntilChangedBy { messages -> messages.map { if (it.isStreaming) it.copy(text = "") else it } }
                .collect { messages ->
                    Log.d(TAG, "messages (${messages.size}):")
                    messages.forEachIndexed { i, message -> Log.d(TAG, "  [$i] ${message.describe()}") }
                }
        }
    }
}

private fun ConciergeMessage.describe() = buildString {
    append("$role id=$id")
    if (isStreaming) append(" streaming")
    append(" text=\"${text.replace("\n", "\\n")}\"")
    if (elements.isNotEmpty()) append(" elements=${elements.map { it.describe() }}")
    if (promptSuggestions.isNotEmpty()) append(" suggestions=$promptSuggestions")
    if (sources.isNotEmpty()) append(" sources=${sources.map { "[${it.citationNumber}] ${it.url}" }}")
    if (linkHints.isNotEmpty()) append(" linkHints=$linkHints")
    if (feedbackEnabled) append(" feedback=${feedback ?: "none"}")
}

// The raw maps are left out to keep lines short.
private fun ConciergeElement.describe() = when (this) {
    is ConciergeElement.ProductCard ->
        "ProductCard(id=$id, name=$productName, price=$productPrice, badge=$productBadge, primary=$primary, secondary=$secondary)"
    is ConciergeElement.CtaButton -> "CtaButton(label=$label, url=$url)"
    is ConciergeElement.Custom -> "Custom(rendererId=$rendererId)"
    is ConciergeElement.Unknown -> "Unknown(type=$type)"
}

@Composable
private fun HeadlessChatScreen(viewModel: HeadlessChatViewModel) {
    val conversation = viewModel.conversation
    if (conversation != null) {
        ConversationScreen(viewModel, conversation)
        return
    }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        val error = viewModel.error
        if (error == null) {
            Text("Starting…")
        } else {
            Text(error, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = viewModel::newChat) { Text("Retry") }
        }
    }
}

@Composable
private fun ConversationScreen(viewModel: HeadlessChatViewModel, conversation: ConciergeConversation) {
    val messages by conversation.messages.collectAsStateWithLifecycle()
    val state by conversation.state.collectAsStateWithLifecycle()
    var input by rememberSaveable { mutableStateOf("") }
    var grid by rememberSaveable { mutableStateOf(false) }
    var stackSuggestions by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val uriHandler = LocalUriHandler.current
    val open: (String?) -> Unit = { url -> url?.let { runCatching { uriHandler.openUri(it) } } }

    // The conversation only reports interactions; the app sends suggestions, opens links and
    // runs checkout. The primary product CTA (Buy now) checks out; other CTAs open their link.
    val onInteraction: (ConciergeInteraction) -> Unit = { interaction ->
        conversation.track(interaction)
        when (interaction) {
            is ConciergeInteraction.PromptSuggestionClicked -> conversation.send(interaction.suggestion)
            is ConciergeInteraction.CtaClicked -> open(interaction.url)
            is ConciergeInteraction.ProductCardClicked -> open(interaction.card.productPageUrl)
            is ConciergeInteraction.ProductActionClicked ->
                if (interaction.action == interaction.card.primary) viewModel.buy(interaction.card) else open(interaction.action.url)
            is ConciergeInteraction.SourceClicked -> open(interaction.source.url)
            is ConciergeInteraction.LinkClicked -> open(interaction.url)
            is ConciergeInteraction.LinkHintClicked -> open(interaction.hint.href)
            else -> Unit
        }
    }

    LaunchedEffect(messages.size) {
        if (messages.isNotEmpty()) listState.animateScrollToItem(messages.lastIndex)
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Headless chat", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = viewModel::newChat) { Text("New chat") }
        }
        Row(
            Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            LabeledSwitch("Grid", grid) { grid = it }
            LabeledSwitch("Stack prompts", stackSuggestions) { stackSuggestions = it }
        }
        HorizontalDivider()
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            state = listState,
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (messages.isEmpty() && !state.isClosed) {
                item { WelcomeView(onPromptClick = { conversation.send(it) }) }
            }
            items(messages, key = { it.id }) { message ->
                MessageView(
                    message = message,
                    showSuggestions = message.id == messages.last().id && state == ConciergeConversationState.Idle,
                    grid = grid,
                    stackSuggestions = stackSuggestions,
                    onInteraction = onInteraction,
                    onRate = { conversation.sendFeedback(message.id, ConciergeFeedback(it)) }
                )
            }
            if (state == ConciergeConversationState.Responding && messages.lastOrNull()?.isStreaming != true) {
                item { Text("…") }
            }
            when (val current = state) {
                is ConciergeConversationState.Failed -> item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Something went wrong (${current.error}).", color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = { conversation.retry() }) { Text("Retry") }
                    }
                }
                is ConciergeConversationState.Closed -> item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("This chat has ended (${current.reason}).", color = MaterialTheme.colorScheme.error)
                        TextButton(onClick = viewModel::newChat) { Text("New chat") }
                    }
                }
                else -> Unit
            }
        }
        Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                modifier = Modifier.weight(1f),
                placeholder = { Text("Ask something") },
                maxLines = 4
            )
            Spacer(Modifier.width(8.dp))
            if (state == ConciergeConversationState.Responding) {
                OutlinedButton(onClick = conversation::cancel) { Text("Stop") }
            } else {
                Button(
                    onClick = {
                        // Keep the text if the message wasn't sent, for example during a reset.
                        if (conversation.send(input) == ConciergeSendResult.ACCEPTED) input = ""
                    },
                    enabled = input.isNotBlank() && !state.isClosed
                ) { Text("Send") }
            }
        }
    }
}

/** The welcome text and example prompts, shown until the first message. A tapped prompt is sent. */
@Composable
private fun WelcomeView(onPromptClick: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(WELCOME_HEADING, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Text(WELCOME_SUBHEADING, style = MaterialTheme.typography.bodyMedium)
        WELCOME_PROMPTS.forEach { prompt ->
            Text(
                prompt,
                Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onPromptClick(prompt) }
                    .padding(16.dp),
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MessageView(
    message: ConciergeMessage,
    showSuggestions: Boolean,
    grid: Boolean,
    stackSuggestions: Boolean,
    onInteraction: (ConciergeInteraction) -> Unit,
    onRate: (ConciergeFeedback.Rating) -> Unit
) {
    if (message.role == ConciergeMessage.Role.APP) {
        Text(
            text = message.text,
            modifier = Modifier.fillMaxWidth(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )
        return
    }
    if (message.role == ConciergeMessage.Role.USER) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Text(
                text = message.text,
                modifier = Modifier
                    .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(12.dp))
                    .padding(12.dp)
            )
        }
        return
    }

    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (message.text.isNotEmpty()) Text(message.text)
        val (products, others) = message.elements.partition { it is ConciergeElement.ProductCard }
        val cards = products.filterIsInstance<ConciergeElement.ProductCard>()
        if (cards.size > 1 && grid) {
            ProductGrid(cards, onInteraction)
        } else if (cards.size > 1) {
            ProductCarousel(cards, onInteraction)
        } else {
            products.forEach { ElementView(it, onInteraction) }
        }
        others.forEach { ElementView(it, onInteraction) }
        if (message.sources.isNotEmpty()) {
            Text("Sources", style = MaterialTheme.typography.labelMedium)
            message.sources.forEachIndexed { i, source ->
                Text(
                    text = "${source.citationNumber ?: (i + 1)}. ${source.title}",
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.clickable { onInteraction(ConciergeInteraction.SourceClicked(source)) }
                )
            }
        }
        if (message.feedbackEnabled) {
            Row {
                ConciergeFeedback.Rating.values().forEach { rating ->
                    val label = if (rating == ConciergeFeedback.Rating.POSITIVE) "👍" else "👎"
                    TextButton(onClick = { onRate(rating) }, enabled = message.feedback == null) {
                        Text(if (message.feedback == rating) "$label Sent" else label)
                    }
                }
            }
        }
        if (showSuggestions && message.promptSuggestions.isNotEmpty()) {
            val onClick: (String) -> Unit = { onInteraction(ConciergeInteraction.PromptSuggestionClicked(it)) }
            if (stackSuggestions) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    message.promptSuggestions.forEach { SuggestionPrompt(it, onClick) }
                }
            } else {
                Row(
                    Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    message.promptSuggestions.forEach {
                        SuggestionPrompt(it, onClick, Modifier.widthIn(max = SUGGESTION_MAX_WIDTH), maxLines = 3)
                    }
                }
            }
        }
    }
}

@Composable
private fun SuggestionPrompt(
    suggestion: String,
    onClick: (String) -> Unit,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE
) {
    SuggestionChip(
        onClick = { onClick(suggestion) },
        label = { Text(suggestion, Modifier.padding(vertical = 8.dp), maxLines = maxLines, overflow = TextOverflow.Ellipsis) },
        modifier = modifier
    )
}

@Composable
private fun LabeledSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        Modifier.toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = null)
    }
}


@Composable
private fun ElementView(element: ConciergeElement, onInteraction: (ConciergeInteraction) -> Unit) {
    when (element) {
        is ConciergeElement.ProductCard -> ProductCardView(element, onInteraction, Modifier.width(CARD_WIDTH))
        is ConciergeElement.CtaButton -> OutlinedButton(
            onClick = { onInteraction(ConciergeInteraction.CtaClicked(element.label, element.url)) }
        ) { Text(element.label) }
        is ConciergeElement.Custom ->
            Text("Custom element: ${element.rendererId}", style = MaterialTheme.typography.labelSmall)
        is ConciergeElement.Unknown ->
            Text("Unsupported element: ${element.type ?: "untyped"}", style = MaterialTheme.typography.labelSmall)
    }
}

/**
 * Two or more product cards scroll sideways with previous and next arrows and page dots, like the
 * extension's default paged carousel.
 */
@Composable
private fun ProductCarousel(cards: List<ConciergeElement.ProductCard>, onInteraction: (ConciergeInteraction) -> Unit) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    val stride = with(LocalDensity.current) { (CARD_WIDTH + CARD_SPACING).roundToPx() }
    // The last cards can't scroll to the start of the row, so the end of the row is the last page.
    val page = if (scroll.canScrollForward) (scroll.value + stride / 2) / stride else cards.lastIndex
    val scrollTo: (Int) -> Unit = { index -> scope.launch { scroll.animateScrollTo(index * stride) } }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        // IntrinsicSize.Max makes the row as tall as its tallest card, and fillMaxHeight stretches
        // the others to match.
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(scroll)
                .height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(CARD_SPACING)
        ) {
            cards.forEach { card ->
                ProductCardView(card, onInteraction, Modifier.width(CARD_WIDTH).fillMaxHeight())
            }
        }
        if (scroll.maxValue > 0) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { scrollTo(page - 1) }, enabled = scroll.canScrollBackward) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous")
                }
                cards.indices.forEach { index ->
                    val color = if (index == page) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.outlineVariant
                    }
                    Box(
                        Modifier
                            .clip(CircleShape)
                            .clickable { scrollTo(index) }
                            .padding(4.dp)
                            .size(8.dp)
                            .background(color, CircleShape)
                    )
                }
                IconButton(onClick = { scrollTo(page + 1) }, enabled = scroll.canScrollForward) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next")
                }
            }
        }
    }
}

/**
 * Two or more product cards as a catalog-style grid of compact tiles, two per row. Each row is as
 * tall as its tallest tile, so prices and CTAs line up across the row.
 */
@Composable
private fun ProductGrid(cards: List<ConciergeElement.ProductCard>, onInteraction: (ConciergeInteraction) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(CARD_SPACING)) {
        cards.chunked(2).forEach { row ->
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(CARD_SPACING)
            ) {
                row.forEach { ProductTile(it, onInteraction, Modifier.weight(1f).fillMaxHeight()) }
                // Keeps a lone last tile at half width.
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }
}

/**
 * A compact grid tile: square image with an optional badge, name, price and was-price, then the
 * primary CTA. Tapping the tile opens the product page.
 */
@Composable
private fun ProductTile(
    card: ConciergeElement.ProductCard,
    onInteraction: (ConciergeInteraction) -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedCard(modifier.clickable { onInteraction(ConciergeInteraction.ProductCardClicked(card)) }) {
        card.productImageUrl?.let { url ->
            ProductImage(url, card, Modifier.fillMaxWidth().aspectRatio(1f))
        }
        Column(Modifier.fillMaxHeight().padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = card.productName ?: card.id,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            // Pushes the price and CTA to the bottom so they line up across a row.
            Spacer(Modifier.weight(1f))
            card.productPrice?.let { Text(it, style = MaterialTheme.typography.labelLarge) }
            card.productWasPrice?.let {
                Text(
                    text = "was $it",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            card.primary?.takeIf { it.isUsable() }?.let { action ->
                Button(
                    onClick = { onInteraction(ConciergeInteraction.ProductActionClicked(card, action)) },
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp)
                ) {
                    Text(action.text.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** The product image with its badge, if any, in the bottom-left corner. */
@Composable
private fun ProductImage(url: String, card: ConciergeElement.ProductCard, modifier: Modifier) {
    val placeholder = ColorPainter(MaterialTheme.colorScheme.surfaceVariant)
    Box {
        AsyncImage(
            model = url,
            contentDescription = card.productName,
            modifier = modifier,
            placeholder = placeholder,
            error = placeholder,
            contentScale = ContentScale.Crop,
            onError = { Log.w(TAG, "Failed to load image: $url", it.result.throwable) }
        )
        card.productBadge?.let {
            Text(
                text = it,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .background(MaterialTheme.colorScheme.primary)
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                color = MaterialTheme.colorScheme.onPrimary,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold
            )
        }
    }
}

/**
 * A product card in the style of the extension's `productDetail` cards: image with an optional
 * badge, name, description, price and was-price, then primary (filled) and secondary (outlined)
 * CTAs.
 */
@Composable
private fun ProductCardView(
    card: ConciergeElement.ProductCard,
    onInteraction: (ConciergeInteraction) -> Unit,
    modifier: Modifier = Modifier
) {
    OutlinedCard(modifier.clickable { onInteraction(ConciergeInteraction.ProductCardClicked(card)) }) {
        card.productImageUrl?.let { url ->
            ProductImage(url, card, Modifier.fillMaxWidth().height(190.dp))
        }
        Column(Modifier.fillMaxHeight().padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                text = card.productName ?: card.id,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            (card.productDescription ?: card.description)?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // Pushes the price and CTAs to the bottom so they line up across a carousel.
            Spacer(Modifier.weight(1f))
            card.productPrice?.let { Text(it, style = MaterialTheme.typography.titleSmall) }
            card.productWasPrice?.let {
                Text(
                    text = "was $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            val primary = card.primary?.takeIf { it.isUsable() }
            val secondary = card.secondary?.takeIf { it.isUsable() }
            if (primary != null || secondary != null) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // Two CTAs share the row; a single CTA wraps its text.
                    val ctaModifier = if (primary != null && secondary != null) Modifier.weight(1f) else Modifier
                    val ctaPadding = PaddingValues(horizontal = 12.dp)
                    val onAction = { action: ConciergeAction ->
                        onInteraction(ConciergeInteraction.ProductActionClicked(card, action))
                    }
                    primary?.let {
                        Button(onClick = { onAction(it) }, modifier = ctaModifier, contentPadding = ctaPadding) {
                            Text(it.text.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    secondary?.let {
                        OutlinedButton(onClick = { onAction(it) }, modifier = ctaModifier, contentPadding = ctaPadding) {
                            Text(it.text.orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/** Like the extension, a CTA needs both a label and a URL. */
private fun ConciergeAction.isUsable() = !text.isNullOrBlank() && !url.isNullOrBlank()
