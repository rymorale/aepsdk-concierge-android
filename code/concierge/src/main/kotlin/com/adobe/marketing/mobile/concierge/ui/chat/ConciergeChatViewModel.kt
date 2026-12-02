/*
 * Copyright 2025 Adobe. All rights reserved.
 * This file is licensed to you under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License. You may obtain a copy
 * of the License at http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software distributed under
 * the License is distributed on an "AS IS" BASIS, WITHOUT WARRANTIES OR REPRESENTATIONS
 * OF ANY KIND, either express or implied. See the License for the specific language
 * governing permissions and limitations under the License.
 */

package com.adobe.marketing.mobile.concierge.ui.chat

import android.Manifest
import android.app.Application
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.viewModelScope
import com.adobe.marketing.mobile.Event
import com.adobe.marketing.mobile.MobileCore
import com.adobe.marketing.mobile.concierge.ActiveConciergeDataHandoffForwarder
import com.adobe.marketing.mobile.concierge.ConciergeDataHandoffEvent
import com.adobe.marketing.mobile.concierge.ConciergeDataHandoffForwarder
import com.adobe.marketing.mobile.concierge.ConciergeDataHandoffRejectReason
import com.adobe.marketing.mobile.concierge.ConciergeCloseReason
import com.adobe.marketing.mobile.concierge.ConciergeConstants
import com.adobe.marketing.mobile.concierge.ConciergeConversation
import com.adobe.marketing.mobile.concierge.ConciergeConversationPresenter
import com.adobe.marketing.mobile.concierge.ConciergeSendResult
import com.adobe.marketing.mobile.concierge.ConciergeSessionManager
import com.adobe.marketing.mobile.concierge.ConciergeStateRepository
import com.adobe.marketing.mobile.concierge.ConciergeTrackingEvent
import com.adobe.marketing.mobile.concierge.DataHandoffDeliveryResult
import com.adobe.marketing.mobile.concierge.cards.NativeCardController
import com.adobe.marketing.mobile.concierge.network.Citation
import com.adobe.marketing.mobile.concierge.network.ConciergeConversationServiceClient
import com.adobe.marketing.mobile.concierge.network.ConversationService
import com.adobe.marketing.mobile.concierge.network.ConversationState
import com.adobe.marketing.mobile.concierge.network.CtaButton
import com.adobe.marketing.mobile.concierge.network.CUSTOM_ELEMENT_TYPE
import com.adobe.marketing.mobile.concierge.network.LinkHint
import com.adobe.marketing.mobile.concierge.network.MultimodalElement
import com.adobe.marketing.mobile.concierge.network.ParsedConversationMessage
import com.adobe.marketing.mobile.concierge.network.ParsedMultimodalItem
import com.adobe.marketing.mobile.concierge.network.RawMultimodalElement
import com.adobe.marketing.mobile.concierge.ui.components.card.ProductActionButton
import com.adobe.marketing.mobile.concierge.ui.components.footer.FeedbackState
import com.adobe.marketing.mobile.concierge.ui.config.WelcomeConfig
import com.adobe.marketing.mobile.concierge.ui.stt.AndroidSpeechCapturing
import com.adobe.marketing.mobile.concierge.ui.stt.SpeechCaptureError
import com.adobe.marketing.mobile.concierge.ui.stt.SpeechCaptureListener
import com.adobe.marketing.mobile.concierge.ui.stt.SpeechCapturing
import com.adobe.marketing.mobile.concierge.ui.state.ChatEvent
import com.adobe.marketing.mobile.concierge.ui.state.ChatMessage
import com.adobe.marketing.mobile.concierge.ui.state.ChatScreenState
import com.adobe.marketing.mobile.concierge.ui.state.DisclaimerClickedEvent
import com.adobe.marketing.mobile.concierge.ui.state.Feedback
import com.adobe.marketing.mobile.concierge.ui.state.FeedbackEvent
import com.adobe.marketing.mobile.concierge.ui.state.FeedbackType
import com.adobe.marketing.mobile.concierge.ui.state.MessageContent
import com.adobe.marketing.mobile.concierge.ui.state.MessageInteractionEvent
import com.adobe.marketing.mobile.concierge.ui.state.MicEvent
import com.adobe.marketing.mobile.concierge.ui.state.UserInputState
import com.adobe.marketing.mobile.concierge.ui.theme.ConciergeThemeConfig
import com.adobe.marketing.mobile.concierge.ui.theme.toWelcomeConfig
import com.adobe.marketing.mobile.concierge.utils.WelcomeResponseParser
import com.adobe.marketing.mobile.concierge.utils.citation.CitationUtils
import com.adobe.marketing.mobile.concierge.utils.image.DefaultImageProvider
import com.adobe.marketing.mobile.concierge.utils.image.ImageProvider
import com.adobe.marketing.mobile.concierge.utils.isAllowedUrlScheme
import com.adobe.marketing.mobile.concierge.utils.isBlockedUrlScheme
import com.adobe.marketing.mobile.concierge.utils.tryOpenAsAppLink
import com.adobe.marketing.mobile.concierge.utils.tryOpenWithSystemHandler
import com.adobe.marketing.mobile.services.Log
import com.adobe.marketing.mobile.services.ServiceProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

class ConciergeChatViewModel : AndroidViewModel {
    companion object {
        private const val TAG = "ConciergeChatViewModel"

        /**
         * User-facing fallback shown in the chat when a conversation cannot be completed
         * (for example, due to a network, server, or parsing error). Intentionally generic —
         * the underlying technical detail is sent to logs and telemetry, never to the user.
         */
        private const val DEFAULT_CONVERSATION_ERROR_MESSAGE =
            "Sorry, I encountered an error. Please try again."

        /**
         * Initializes the welcome config using the parser example
         * In the finalized implementation, the config contained in the mock response would
         * be fetched from a concierge configuration service.
         */
        private fun initializeWelcomeConfig(): WelcomeConfig {
            // Setup a mock welcome response
            val mockResponse = """
                {
                "welcome.heading": "Explore what you can do with Adobe apps.",
                "welcome.subheading": "Choose an option or tell us what interests you and we'll point you in the right direction.",
                "welcome.examples": [
                    {
                        "text": "I'd like to explore templates to see what I can create.",
                        "image": "https://main--milo--adobecom.aem.page/drafts/methomas/assets/media_142fd6e4e46332d8f41f5aef982448361c0c8c65e.png",
                        "backgroundColor": "#FFFFFF"
                    },
                    {
                        "text": "I want to touch up and enhance my photos.",
                        "image": "https://main--milo--adobecom.aem.page/drafts/methomas/assets/media_1e188097a1bc580b26c8be07d894205c5c6ca5560.png",
                        "backgroundColor": "#FFFFFF"
                    },
                    {
                        "text": "I'd like to edit PDFs and make them interactive.",
                        "image": "https://main--milo--adobecom.aem.page/drafts/methomas/assets/media_1f6fed23045bbbd57fc17dadc3aa06bcc362f84cb.png",
                        "backgroundColor": "#FFFFFF"
                    },
                    {
                        "text": "I want to turn my clips into polished videos.",
                        "image": "https://main--milo--adobecom.aem.page/drafts/methomas/assets/media_16c2ca834ea8f2977296082ae6f55f305a96674ac.png",
                        "backgroundColor": "#FFFFFF"
                    }
                ]
            }
            """.trimIndent()

            val welcomeData = WelcomeResponseParser.parseWelcomeData(mockResponse)

            // Use default values if none are configured
            return WelcomeConfig(
                showWelcomeCard = true,
                welcomeHeader = welcomeData?.heading ?: ConciergeConstants.WelcomeCard.DEFAULT_HEADING,
                subHeader = welcomeData?.subheading ?: ConciergeConstants.WelcomeCard.DEFAULT_SUBHEADING,
                suggestedPrompts = welcomeData?.prompts ?: emptyList()
            )
        }
    }

    /**
     * Tracks the overall state of the chat flow
     */
    private val _state = MutableStateFlow<ChatScreenState>(
        ChatScreenState.Idle()
    )
    internal val state: StateFlow<ChatScreenState> = _state.asStateFlow()

    /**
     * Tracks state of the user input area (text input, voice recording, etc.)
     */
    private val _inputState = MutableStateFlow<UserInputState>(
        UserInputState.Empty
    )
    internal val inputState: StateFlow<UserInputState> = _inputState.asStateFlow()

    /**
     * Flips only when the input transitions between empty and non-empty.
     * Collected by the screen-level composable so it doesn't recompose on every character typed.
     */
    internal val isInputEmpty: StateFlow<Boolean> = _inputState
        .map { it is UserInputState.Empty || it is UserInputState.Error }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)

    /**
     * List of chat messages in the conversation
     */
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    internal val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    /**
     * Tracks the current conversation ID from the backend response
     */
    private var currentConversationId: String? = null

    /**
     * Tracks whether the app has audio recording permission
     */
    private val _hasAudioPermission = MutableStateFlow(checkAudioPermission())
    val hasAudioPermission: StateFlow<Boolean> = _hasAudioPermission.asStateFlow()

    /**
     * Tracks whether the welcome card should be shown
     */
    private val _showWelcomeCard = MutableStateFlow(false)
    val showWelcomeCard: StateFlow<Boolean> = _showWelcomeCard.asStateFlow()

    /**
     * Configuration for the welcome card
     */
    private val _welcomeConfig = MutableStateFlow(initializeWelcomeConfig())
    internal val welcomeConfig: StateFlow<WelcomeConfig> = _welcomeConfig.asStateFlow()

    private val stateRepository: ConciergeStateRepository
    private val sessionManager: ConciergeSessionManager
    private val sessionDispatcher: CoroutineDispatcher
    
    /**
     * Updates the welcome configuration from a theme config
     * @param themeConfig The theme configuration containing welcome data
     */
    fun updateWelcomeConfigFromTheme(themeConfig: ConciergeThemeConfig?) {
        if (themeConfig != null) {
            _welcomeConfig.value = themeConfig.toWelcomeConfig(showWelcomeCard = true)
        }
    }

    /**
     * Data store collection for persisting concierge
     */
    private val conciergeNamedCollection =
        ServiceProvider.getInstance().dataStoreService.getNamedCollection(ConciergeConstants.DATA_STORE_NAME)

    /**
     * Tracks whether the Concierge chat interface is active/open
     */
    private val _isConciergeActive = MutableStateFlow(false)
    val isConciergeActive: StateFlow<Boolean> = _isConciergeActive.asStateFlow()

    private var lastChatOpen: Long? = null

    /**
     * URL to show in the in-app fullscreen WebView overlay, or null when overlay is dismissed.
     */
    private val _webviewOverlay = MutableStateFlow<String?>(null)
    internal val webviewOverlay: StateFlow<String?> = _webviewOverlay.asStateFlow()

    /**
     * Opens the given URL in the in-app fullscreen WebView overlay.
     */
    internal fun openWebviewOverlay(url: String) {
        _webviewOverlay.value = url
    }

    /**
     * Dismisses the in-app WebView overlay.
     */
    internal fun dismissWebviewOverlay() {
        _webviewOverlay.value = null
    }

    /**
     * Handles a link click: host callback first, then App Link if host app is verified handler,
     * else WebView overlay. Dispatches a `LinkClicked` tracking event tagged with the [origin].
     *
     * @param url The URL to open
     * @param origin The surface that produced the click (see [ConciergeConstants.TrackingEvent.LinkClickOrigin])
     * @param handleLink Optional host callback; return true if handled
     */
    internal fun handleLinkClick(url: String, origin: String, handleLink: ((String) -> Boolean)?) {
        if (url.isBlank()) return
        dispatchTrackingEvent(ConciergeTrackingEvent.LinkClicked(linkUrl = url, origin = origin))
        when {
            handleLink?.invoke(url) == true -> {
                Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "handleLinkClick: handled by host callback")
            }
            tryOpenAsAppLink(getApplication(), url) -> {
                Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "handleLinkClick: opened as App Link")
            }
            isBlockedUrlScheme(url) -> {
                Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "handleLinkClick: blocked scheme, ignoring")
            }
            !isAllowedUrlScheme(url) -> {
                // Non-http/https scheme (e.g. tel:, geo:, mailto:) — forward to system.
                Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "handleLinkClick: forwarding system scheme to device")
                tryOpenWithSystemHandler(getApplication(), url)
            }
            else -> {
                Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "handleLinkClick: opening in WebView overlay")
                openWebviewOverlay(url)
            }
        }
    }

    /**
     * Speech capturing implementation that will be used for this session
     */
    private val speechCapturing: SpeechCapturing

    /**
     * Image provider for handling image loading and caching
     */
    internal val imageProvider: ImageProvider

    /**
     * Chat service client for handling conversation API calls
     */
    private val chatService: ConversationService

    /**
     * Dispatch function for sending tracking events to the AEP Event Hub.
     * Defaults to MobileCore::dispatchEvent; injectable for testing.
     */
    private val dispatch: ((Event) -> Unit)?

    /**
     * Prevents duplicate responseStarted events within a single conversation turn.
     * Reset at the start of each new user message.
     */
    private var responseStartedDispatched = false

    /**
     * Native JSON renderers of this chat and their element occurrences.
     * Main-thread confined.
     */
    internal val nativeCards: NativeCardController

    /** Identifies the turn being streamed; native card occurrences are keyed by it. */
    private var turnSequence = 0L
    private var currentTurnId = "turn-0"

    /** The latest backend interaction id seen in the turn being streamed. */
    private var currentTurnInteractionId: String? = null

    // Whether the host app is in the background (its process lifecycle has stopped). The
    // conversation resends a chat turn whose stream fails while backgrounded once this clears.
    private val isAppInBackground = MutableStateFlow(false)

    // The whole app's lifecycle (ProcessLifecycleOwner in production), so moving between the host
    // app's own activities isn't treated as backgrounding. Owned by the ViewModel so a pending
    // resend doesn't depend on the chat UI staying composed. Null disables background recovery.
    // Lifecycle observers must be added on the main thread, where ViewModelProvider creates this.
    private val appLifecycle: Lifecycle?
    private val appLifecycleObserver = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) = onAppForegrounded()
        override fun onStop(owner: LifecycleOwner) = onAppBackgrounded()
    }

    // The conversation that runs this chat's turns. Created on the first send, data handoff or
    // feedback, and renewed after it closes, for example when its session expires. The transcript
    // outlives it.
    private var conversation: ConciergeConversation? = null

    // Held while a send or data handoff waits for its conversation, including a handoff waiting to
    // reach the main thread from the event hub thread. Admits one at a time.
    private val preparingTurn = AtomicBoolean(false)

    // Whether the conversation is responding. Written on the main thread; data handoffs read it on
    // the event hub thread.
    @Volatile
    private var conversationResponding = false

    // A data handoff waiting for its conversation.
    @Volatile
    private var pendingHandoff: PendingHandoff? = null

    // Whether a response is in progress or being prepared. Drives the native cards' busy state.
    private val turnBusy = MutableStateFlow(false)

    // Where the presented response starts in the transcript, so a failed or discarded attempt rolls
    // back everything it added: one response can append several element messages.
    private var turnStartIndex = 0
    private var turnInProgress = false
    private var turnIsDataHandoff = false
    private var turnPresented = false
    private val turnContent = StringBuilder()

    // Draws the conversation's turns into the transcript.
    private val conversationPresenter = object : ConciergeConversationPresenter {
        override val hasTranscript: Boolean
            get() = _messages.value.isNotEmpty()

        override val presentedConversationId: String?
            get() = currentConversationId

        override fun onBusyChanged(busy: Boolean) {
            conversationResponding = busy
            if (busy) {
                // Carry forward any feedback dialog left open on an earlier turn.
                _state.update { currentState -> ChatScreenState.Processing(feedback = currentState.feedback) }
            } else {
                turnInProgress = false
                if (!preparingTurn.get()) finishConversation()
            }
            updateTurnBusy()
        }

        override fun onUserMessage(text: String) = appendUserMessage(text)

        override fun onLocalMessage(text: String) = appendAgentMessage(text)

        override fun onTurnStarted(isDataHandoff: Boolean) {
            currentTurnId = "turn-${++turnSequence}"
            currentTurnInteractionId = null
            // A resend is a new interaction, so it reports its own ResponseStarted.
            responseStartedDispatched = false
            turnIsDataHandoff = isDataHandoff
            turnInProgress = true
            turnPresented = false
            turnContent.setLength(0)
            turnStartIndex = _messages.value.size
            _messages.update { currentMessages -> currentMessages + newAssistantPlaceholder() }
        }

        override fun onTurnResponse(response: ParsedConversationMessage): Boolean =
            onParsedMessage(response, turnContent).also { if (it) turnPresented = true }

        override fun onTurnDiscarded() {
            turnPresented = false
            truncateMessagesTo(turnStartIndex)
        }

        override fun onTurnFailed(rendersError: Boolean, promptSuggestions: List<String>) {
            turnInProgress = false
            if (rendersError) {
                // A partial response may have appended cards or CTAs, so roll the whole attempt
                // back to one placeholder for the generic error copy.
                _messages.update { currentMessages ->
                    currentMessages.take(turnStartIndex) + newAssistantPlaceholder()
                }
                disposeRemovedNativeCards()
                renderTurnMessage(DEFAULT_CONVERSATION_ERROR_MESSAGE, promptSuggestions)
            } else {
                // A data handoff fails silently: the app owns failure UX. Its localMessage was
                // shown before the response started, so it stays, matching iOS.
                truncateMessagesTo(turnStartIndex)
                resetProcessingStateToIdle()
            }
        }

        override fun onTurnCancelled() {
            if (!turnInProgress) return
            turnInProgress = false
            if (turnIsDataHandoff || !turnPresented) {
                truncateMessagesTo(turnStartIndex)
            } else {
                setLastAssistantMessageSseComplete()
            }
        }

        override fun onClosed(reason: ConciergeCloseReason) {
            if (reason == ConciergeCloseReason.IDENTITY_RESET) clearForIdentityReset()
        }
    }

    private var observedResetGeneration = 0L
    private var clearedResetGeneration = 0L
    private val _identityResetInProgress = MutableStateFlow(false)
    internal val identityResetInProgress: StateFlow<Boolean> = _identityResetInProgress.asStateFlow()

    @Volatile
    private var isDataHandoffSessionActive = false

    private val dataHandoffForwarder = object : ConciergeDataHandoffForwarder {
        override fun forward(
            result: ConciergeDataHandoffEvent,
            completion: (DataHandoffDeliveryResult) -> Unit
        ) {
            enqueueDataHandoff(result, completion)
        }
    }

    constructor(application: Application) : this(
        application,
        AndroidSpeechCapturing(application),
        DefaultImageProvider(),
        ConciergeConversationServiceClient(),
        dispatch = MobileCore::dispatchEvent,
        appLifecycle = ProcessLifecycleOwner.get().lifecycle
    )

    internal constructor(application: Application, speechCapturing: AndroidSpeechCapturing) : this(
        application,
        speechCapturing,
        DefaultImageProvider(),
        ConciergeConversationServiceClient(),
        dispatch = MobileCore::dispatchEvent,
        appLifecycle = ProcessLifecycleOwner.get().lifecycle
    )

    internal constructor(
        application: Application,
        speechCapturing: SpeechCapturing,
        chatClient: ConversationService,
        sessionDispatcher: CoroutineDispatcher = Dispatchers.IO,
        appLifecycle: Lifecycle? = null
    ) : this(
        application, speechCapturing, DefaultImageProvider(), chatClient,
        sessionDispatcher = sessionDispatcher,
        dispatch = null,
        appLifecycle = appLifecycle
    )

    internal constructor(
        application: Application,
        speechCapturing: SpeechCapturing,
        imageProvider: ImageProvider,
        chatService: ConversationService,
        stateRepository: ConciergeStateRepository = ConciergeStateRepository.instance,
        sessionManager: ConciergeSessionManager = ConciergeSessionManager.instance,
        sessionDispatcher: CoroutineDispatcher = Dispatchers.IO,
        appLifecycle: Lifecycle? = null,
        dispatch: ((Event) -> Unit)? = null
    ) : super(application) {
        this.speechCapturing = speechCapturing
        this.imageProvider = imageProvider
        this.chatService = chatService
        this.dispatch = dispatch
        this.stateRepository = stateRepository
        this.sessionManager = sessionManager
        this.sessionDispatcher = sessionDispatcher
        this.appLifecycle = appLifecycle
        observedResetGeneration = stateRepository.state.value.resetGeneration
        clearedResetGeneration = observedResetGeneration
        captureListener = createCaptureListener(observedResetGeneration)
        this.nativeCards = NativeCardController(scope = viewModelScope)
        speechCapturing.setListener(captureListener)
        viewModelScope.launch {
            combine(turnBusy, stateRepository.state) { busy, state ->
                busy || state.resetInProgress
            }.collect(nativeCards::setBusy)
        }
        viewModelScope.launch {
            stateRepository.state.collect { state ->
                _identityResetInProgress.value = state.resetInProgress
                if (state.resetGeneration != observedResetGeneration) {
                    observedResetGeneration = state.resetGeneration
                    onIdentityReset(state.resetGeneration)
                }
            }
        }

        // Initialize welcome card state based on config and user history
        checkAndShowWelcomeCard()

        // Lifecycle observers must be added on the main thread, where ViewModels are created.
        appLifecycle?.addObserver(appLifecycleObserver)
    }

    /**
     * Checks if the welcome card should be shown based on configuration
     */
    private fun checkAndShowWelcomeCard() {
        // Show welcome card every time chat is opened if config allows
        if (welcomeConfig.value.showWelcomeCard) {
            _showWelcomeCard.value = true
        }
        dispatchTrackingEvent(ConciergeTrackingEvent.SessionInitialized)
    }

    private fun dispatchTrackingEvent(trackingEvent: ConciergeTrackingEvent) {
        val event = trackingEvent.toEvent()
        // Deliberately logs only the event identity, not `event` itself: the payload can carry
        // free-form user text (`query`, `notes`) and app-supplied `xdmFields`, which this SDK
        // treats as potential PII and strips from the outbound Edge request. The full payload is
        // still available on the event hub for an opt-in Assurance session.
        Log.debug(ConciergeConstants.LOG_TAG, TAG, "Dispatching tracking event: ${event.name}")
        dispatch?.invoke(event)
    }

    /**
     * Returns whether the user is a returning user (has seen the welcome card before)
     */
    internal fun isReturningUser(): Boolean {
        return conciergeNamedCollection.getBoolean(ConciergeConstants.DataStoreKeys.KEY_HAS_SEEN_WELCOME, false)
    }

    /**
     * Marks the user as a returning user (has seen and interacted with the welcome card)
     */
    private fun markUserAsReturning() {
        conciergeNamedCollection.setBoolean(ConciergeConstants.DataStoreKeys.KEY_HAS_SEEN_WELCOME, true)
    }

    /**
     * Dismisses the welcome card
     */
    fun dismissWelcomeCard() {
        _showWelcomeCard.value = false
    }

    private var captureListener = createCaptureListener(0)

    private fun createCaptureListener(generation: Long) = object : SpeechCaptureListener {
        override fun onSpeechStarted() {
            if (!isSpeechGenerationAdmitted(generation)) return
            _inputState.update { UserInputState.Recording("") }
        }

        override fun onSpeechEnded() {
            // no-op for now
        }

        override fun onPartialTranscription(text: String) {
            if (!isSpeechGenerationAdmitted(generation)) return
            handlePartialTranscription(text)
        }

        override fun onTranscriptionResult(text: String) {
            if (!isSpeechGenerationAdmitted(generation)) return
            handleTranscriptionResult(text)
        }

        override fun onError(error: SpeechCaptureError) {
            if (!isSpeechGenerationAdmitted(generation)) return
            handleSpeechError(error)
        }

        override fun onAudioLevelChanged(level: Float) {
            if (!isSpeechGenerationAdmitted(generation)) return
            val current = _inputState.value
            if (current is UserInputState.Recording) {
                _inputState.update { current.copy(audioLevel = level) }
            }
        }
    }

    /**
     * Process incoming events from the UI
     * @param event The event to process
     */
    internal fun processEvent(event: ChatEvent, handleLink: ((String) -> Boolean)? = null) {
        if (stateRepository.state.value.resetInProgress) {
            Log.warning(ConciergeConstants.EXTENSION_NAME, TAG, "Chat action ignored while identity reset is pending.")
            return
        }
        when (event) {
            is ChatEvent.Error -> handleProcessingError(event.message)
            is ChatEvent.Reset -> handleResetChat()
            is ChatEvent.SendMessage -> handleSendMessage(event.message)
            is MicEvent.StartRecording -> {
                dispatchTrackingEvent(ConciergeTrackingEvent.MicButtonClicked)
                startSpeechRecognition()
            }
            is MicEvent.StopRecording -> { handleStopRecording() }
            is FeedbackEvent.ThumbsUp -> handleFeedback(
                event.interactionId,
                ConciergeConstants.ChatInteraction.POSITIVE
            )
            is FeedbackEvent.ThumbsDown -> handleFeedback(
                event.interactionId,
                ConciergeConstants.ChatInteraction.NEGATIVE
            )
            is FeedbackEvent.SubmitFeedback -> handleFeedbackSubmission(event.feedback)
            is FeedbackEvent.DismissFeedbackDialog -> handleDismissFeedbackDialog()
            is MessageInteractionEvent.ProductActionClick -> handleProductActionClick(event.button, handleLink)
            is MessageInteractionEvent.ProductImageClick -> handleProductImageClick(event.element, handleLink)
            is MessageInteractionEvent.PromptSuggestionClick -> handlePromptSuggestionClick(event.suggestion)
            is MessageInteractionEvent.WelcomePromptSuggestionClick -> handleWelcomePromptSuggestionClick(event.suggestion)
            is DisclaimerClickedEvent -> handleDisclaimerLinkClickedEvent(event.url)
            is MessageInteractionEvent.CtaButtonClick -> handleCtaClicked(event.ctaButton)
        }
    }

    /**
     * Handle product action button clicks
     * @param button The [ProductActionButton] that was pressed
     */
    private fun handleProductActionClick(button: ProductActionButton, handleLink: ((String) -> Boolean)?) {
        val origin = ConciergeConstants.TrackingEvent.LinkClickOrigin.PRODUCT_CARD
        // Report the card's real product name; fall back to the button label only when the payload
        // carried no product name (e.g. a bare text action).
        val element = mutableMapOf<String, Any>("productName" to (button.productName ?: button.text))
        button.url?.let { element["productPageURL"] = it }
        dispatchTrackingEvent(ConciergeTrackingEvent.CardClicked(element))

        if (button.url.isNullOrEmpty()) {
            Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "No URL on action button, skipping navigation.")
            return
        }
        Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "Button pressed: ${button.text}, opening URL: ${button.url}")
        handleLinkClick(button.url, origin, handleLink)
    }

    /**
     * Handle product image clicks
     * @param element The [MultimodalElement] image that was clicked
     */
    private fun handleProductImageClick(element: MultimodalElement, handleLink: ((String) -> Boolean)?) {
        dispatchTrackingEvent(ConciergeTrackingEvent.CardClicked(ConciergeTrackingEvent.CardsRendered.cardElementDict(element.content)))

        val url = element.content["productPageURL"] as? String
        if (url.isNullOrEmpty()) {
            Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "No URL on card image, skipping navigation.")
            return
        }
        Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "Multimodal element image clicked: ${element.id}, opening URL: $url")
        handleLinkClick(url, ConciergeConstants.TrackingEvent.LinkClickOrigin.PRODUCT_CARD, handleLink)
    }

    /**
     * Handle welcome prompt suggestion clicks
     * @param suggestion The suggestion text that was clicked
     */
    private fun handleWelcomePromptSuggestionClick(suggestion: String) {
        Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "Welcome Prompt suggestion clicked: $suggestion")
        dispatchTrackingEvent(ConciergeTrackingEvent.WelcomePromptSuggestionClicked(suggestion))
        // Auto-send the suggestion as a message
        handleSendMessage(suggestion)
    }

    /**
     * Handle disclaimer link clicks
     * @param suggestion The suggestion text that was clicked
     */
    private fun handleDisclaimerLinkClickedEvent(url: String) {
        Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "Disclaimer Link clicked: $url")
        dispatchTrackingEvent(ConciergeTrackingEvent.DisclaimerLinkClicked(url))
    }

    /**
     * Handle cta click tracking
     * @param cta The suggestion text that was clicked
     */
    private fun handleCtaClicked(cta: CtaButton) {
        Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "CTA Button Clicked Link clicked {label: ${cta.label}, url: ${cta.url}}")
        dispatchTrackingEvent(ConciergeTrackingEvent.CtaButtonClicked(label = cta.label, linkUrl = cta.url.orEmpty()))
    }

    /**
     * Handle prompt suggestion clicks
     * @param suggestion The suggestion text that was clicked
     */
    private fun handlePromptSuggestionClick(suggestion: String) {
        Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "Prompt suggestion clicked: $suggestion")
        dispatchTrackingEvent(ConciergeTrackingEvent.PromptSuggestionClicked(suggestion))
        // Auto-send the suggestion as a message
        handleSendMessage(suggestion)
    }

    /**
     * Helper to update feedback dialog state
     * @param feedback The feedback data to set, or null to clear
     */
    private fun updateFeedback(feedback: Feedback?) {
        _state.update { currentState ->
            when (currentState) {
                is ChatScreenState.Idle -> currentState.copy(feedback = feedback)
                is ChatScreenState.Processing -> currentState.copy(feedback = feedback)
                is ChatScreenState.Error -> currentState.copy(feedback = feedback)
            }
        }
    }

    /**
     * Handles user feedback for responses
     * @param interactionId The interaction ID to associate with the feedback
     * @param feedbackType The type of feedback ("positive" or "negative")
     */
    private fun handleFeedback(interactionId: String, feedbackType: String) {
        // Show feedback dialog based on the type
        val type = when (feedbackType) {
            ConciergeConstants.ChatInteraction.POSITIVE -> FeedbackType.POSITIVE
            ConciergeConstants.ChatInteraction.NEGATIVE -> FeedbackType.NEGATIVE
            else -> return
        }

        updateFeedback(Feedback(interactionId, type))
    }

    /**
     * Handles feedback submission from the dialog
     * @param feedback The feedback data
     */
    private fun handleFeedbackSubmission(feedback: Feedback) {
        val submissionState = stateRepository.state.value
        if (submissionState.resetInProgress) {
            Log.warning(ConciergeConstants.EXTENSION_NAME, TAG, "Feedback rejected while identity reset is pending.")
            return
        }
        val generation = submissionState.resetGeneration
        // Update feedback state
        val feedbackState = when (feedback.feedbackType) {
            FeedbackType.POSITIVE -> FeedbackState.Positive
            FeedbackType.NEGATIVE -> FeedbackState.Negative
        }

        // Find and update the message with the feedback state
        _messages.update { currentMessages ->
            currentMessages.map { message ->
                if (message.interactionId == feedback.interactionId) {
                    message.copy(feedbackState = feedbackState)
                } else {
                    message
                }
            }
        }

        // Hide dialog
        updateFeedback(null)

        // The conversation ID can come from an earlier conversation, which the feedback is about.
        val conversationId = currentConversationId
        val submit = { target: ConciergeConversation ->
            target.submitFeedback(
                conversationId, feedback.interactionId, feedback.feedbackType,
                feedback.selectedCategories, feedback.notes
            )
        }
        val current = conversation?.takeIf { !it.state.value.isClosed }
        if (current != null) {
            submit(current)
            return
        }
        viewModelScope.launch {
            try {
                submit(liveConversation(generation))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.warning(ConciergeConstants.EXTENSION_NAME, TAG, "Unable to send feedback: ${e.message}")
            }
        }
    }

    /**
     * Handles dismissing the feedback dialog
     */
    private fun handleDismissFeedbackDialog() {
        updateFeedback(null)
    }

    /**
     * Called when the text input state changes (e.g. user types or deletes text)
     * @param currentText The current text content being edited
     */
    internal fun onTextStateChanged(currentText: String) {
        if (stateRepository.state.value.resetInProgress) return
        _inputState.value = if (currentText.isNotEmpty()) {
            UserInputState.Editing(currentText)
        } else {
            UserInputState.Empty
        }
    }

    /**
     * Handles errors that occur during message processing
     * @param message The error message to display
     */
    private fun handleProcessingError(message: String) {
        Log.error(
            ConciergeConstants.EXTENSION_NAME,
            TAG,
            "Processing error: $message"
        )
        _state.update { currentState ->
            // An open feedback dialog belongs to an earlier, completed turn - it's unrelated to
            // this failure, so carry it forward rather than silently closing it and discarding
            // whatever the user was part-way through entering.
            ChatScreenState.Error(DEFAULT_CONVERSATION_ERROR_MESSAGE, feedback = currentState.feedback)
        }
    }

    /**
     * Resets the chat to the initial idle state
     */
    private fun handleResetChat() {
        _state.update {
            ChatScreenState.Idle()
        }
        _inputState.update { UserInputState.Empty }
    }

    /**
     * Handles sending a user message. Ignored while a response is in progress, like on iOS.
     * @param messageText The text of the message to send
     */
    private fun handleSendMessage(messageText: String) {
        if (messageText.isBlank()) return
        if (stateRepository.state.value.resetInProgress) {
            Log.warning(ConciergeConstants.EXTENSION_NAME, TAG, "Message rejected while identity reset is pending.")
            return
        }
        if (conversationResponding || !preparingTurn.compareAndSet(false, true)) {
            Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, "Message ignored while a response is in progress.")
            return
        }
        // Taken now so the message, and a resend of it, carries the XDM context it was sent with.
        val contextSnapshot = stateRepository.captureXDMContext()

        if (_showWelcomeCard.value) {
            dismissWelcomeCard()
        }
        markUserAsReturning()
        _inputState.update { UserInputState.Empty }
        // Carry forward any feedback dialog left open on an earlier turn.
        _state.update { currentState -> ChatScreenState.Processing(feedback = currentState.feedback) }
        updateTurnBusy()

        val current = openConversation()
        if (current != null) {
            preparingTurn.set(false)
            sendOnConversation(current, messageText, contextSnapshot)
            return
        }
        viewModelScope.launch {
            try {
                val live = liveConversation(contextSnapshot.generation)
                preparingTurn.set(false)
                sendOnConversation(live, messageText, contextSnapshot)
            } catch (e: CancellationException) {
                preparingTurn.set(false)
                Log.warning(ConciergeConstants.EXTENSION_NAME, TAG, "Chat request was cancelled: ${e.message}")
                resetProcessingStateToIdle()
                throw e
            } catch (e: Exception) {
                preparingTurn.set(false)
                Log.warning(ConciergeConstants.EXTENSION_NAME, TAG, "Chat request failed unexpectedly: ${e.message}")
                handleProcessingError("Unable to prepare chat request: ${e.message}")
            } finally {
                updateTurnBusy()
            }
        }
    }

    private fun sendOnConversation(
        target: ConciergeConversation,
        messageText: String,
        contextSnapshot: ConciergeStateRepository.XdmContextSnapshot
    ) {
        val result = target.send(messageText, contextSnapshot)
        if (result != ConciergeSendResult.ACCEPTED) {
            Log.warning(ConciergeConstants.EXTENSION_NAME, TAG, "Message not sent: $result.")
            if (!conversationResponding) resetProcessingStateToIdle()
        }
        updateTurnBusy()
    }

    /** The conversation, unless it closed or its session expired, which closes it. */
    private fun openConversation(): ConciergeConversation? =
        conversation?.takeIf { !it.state.value.isClosed && !it.closeIfSessionExpired() }

    /**
     * Returns the open conversation, or renews it on the current session. The transcript stays, so
     * a renewal after the session expired continues the chat on a new session.
     */
    private suspend fun liveConversation(generation: Long): ConciergeConversation {
        openConversation()?.let { return it }
        val sessionId = withContext(sessionDispatcher) {
            stateRepository.withConversation(generation) { sessionManager.getSessionId() }
        }
        stateRepository.withConversation(generation) { }
        openConversation()?.let { return it }
        conversation?.presenter = null
        return ConciergeConversation(
            surfaces = stateRepository.state.value.surfaces,
            sessionId = sessionId,
            stateRepository = stateRepository,
            sessionManager = sessionManager,
            service = chatService,
            appInBackground = isAppInBackground,
            dispatch = { event -> dispatch?.invoke(event) },
            ownedByChatUi = true
        ).also {
            it.presenter = conversationPresenter
            conversation = it
        }
    }

    private fun updateTurnBusy() {
        turnBusy.value = preparingTurn.get() || conversationResponding
    }

    private fun newAssistantPlaceholder() = ChatMessage(
        content = MessageContent.Text(""),
        isFromUser = false,
        timestamp = System.currentTimeMillis(),
        citations = emptyList()
    )

    /**
     * Called when the host app moves to the background (process lifecycle `ON_STOP`).
     */
    private fun onAppBackgrounded() {
        isAppInBackground.value = true
        conversation?.onAppBackgrounded()
    }

    /**
     * Called when the host app returns to the foreground (process lifecycle `ON_START`). Resumes a
     * chat turn waiting to be resent after its connection dropped in the background.
     */
    private fun onAppForegrounded() {
        isAppInBackground.value = false
    }

    private fun appendUserMessage(messageText: String) {
        _messages.update { currentMessages ->
            currentMessages + ChatMessage(
                content = MessageContent.Text(messageText),
                isFromUser = true,
                timestamp = System.currentTimeMillis()
            )
        }
    }

    /**
     * Appends [messageText] as an agent-styled bubble.
     *
     * Used for a data handoff's `localMessage`. It is deliberately *not* a user message: nobody
     * typed it, app code fired the handoff after some real-world event, so attributing it to the
     * user misrepresents the transcript and makes the recommendations that follow read as though
     * the user asked for them. Matches the iOS SDK, which appends the same string with
     * `.basic(isUserMessage: false)`.
     *
     * Marked [ChatMessage.sseComplete] because it is static, complete copy that never streams,
     * and left feedback-ineligible - it is host-supplied text, not a model response.
     */
    private fun appendAgentMessage(messageText: String) {
        _messages.update { currentMessages ->
            currentMessages + ChatMessage(
                content = MessageContent.Text(messageText),
                isFromUser = false,
                timestamp = System.currentTimeMillis(),
                sseComplete = true
            )
        }
    }

    internal fun enqueueDataHandoff(
        result: ConciergeDataHandoffEvent,
        completion: (DataHandoffDeliveryResult) -> Unit
    ) {
        if (!isDataHandoffSessionActive || stateRepository.state.value.resetInProgress) {
            completion(DataHandoffDeliveryResult.Failed(ConciergeDataHandoffRejectReason.NO_ACTIVE_SESSION))
            return
        }
        if (conversationResponding || !preparingTurn.compareAndSet(false, true)) {
            completion(DataHandoffDeliveryResult.Failed(ConciergeDataHandoffRejectReason.CHAT_IN_PROGRESS))
            return
        }

        // Capture the held context here rather than on the main thread, so that an
        // updateXDMContext made after sendDataHandoff returns can't land in this handoff.
        val contextSnapshot = stateRepository.captureXDMContext()
        val request = PendingHandoff(completion)
        pendingHandoff = request
        if (!isDataHandoffSessionActive || stateRepository.state.value.resetInProgress) {
            pendingHandoff = null
            preparingTurn.set(false)
            request.complete(DataHandoffDeliveryResult.Failed(ConciergeDataHandoffRejectReason.NO_ACTIVE_SESSION))
            return
        }
        // Mark the chat busy now rather than when the handoff reaches the main thread, so the
        // composer can't send a message ahead of it.
        _state.update { currentState -> ChatScreenState.Processing(feedback = currentState.feedback) }
        turnBusy.value = true
        viewModelScope.launch {
            var released = false
            try {
                val live = liveConversation(contextSnapshot.generation)
                if (request.isCompleted || !isDataHandoffSessionActive) {
                    request.complete(DataHandoffDeliveryResult.Failed(ConciergeDataHandoffRejectReason.NO_ACTIVE_SESSION))
                    return@launch
                }
                pendingHandoff = null
                preparingTurn.set(false)
                released = true
                live.deliverHandoff(result, contextSnapshot, request::complete)
            } catch (e: CancellationException) {
                request.complete(DataHandoffDeliveryResult.Failed(ConciergeDataHandoffRejectReason.NO_ACTIVE_SESSION))
                throw e
            } catch (e: Exception) {
                Log.warning(
                    ConciergeConstants.EXTENSION_NAME,
                    TAG,
                    "Failed to forward data handoff (routingHint=${result.routingHint}): ${e.message}"
                )
                request.complete(
                    DataHandoffDeliveryResult.Failed(ConciergeDataHandoffRejectReason.DELIVERY_FAILED, e.message)
                )
            } finally {
                if (pendingHandoff === request) pendingHandoff = null
                if (!released) preparingTurn.set(false)
                // Hand the composer back unless the handoff is responding.
                if (!conversationResponding && !preparingTurn.get()) resetProcessingStateToIdle()
                updateTurnBusy()
            }
        }
    }

    /**
     * Truncates the transcript back to [index], dropping everything a turn added. Used to roll
     * back an empty or canceled data handoff turn in one step, rather than removing a fixed
     * number of trailing messages.
     */
    private fun truncateMessagesTo(index: Int) {
        _messages.update { currentMessages ->
            if (index in 0..currentMessages.size) currentMessages.take(index) else currentMessages
        }
        disposeRemovedNativeCards()
    }

    /** Disposes native cards whose transcript message was rolled back. */
    private fun disposeRemovedNativeCards() {
        nativeCards.disposeAllExcept(
            _messages.value.mapNotNullTo(HashSet()) { (it.content as? MessageContent.NativeCard)?.cardId }
        )
    }

    private fun finishConversation() {
        _state.update { currentState ->
            when (currentState) {
                is ChatScreenState.Processing -> ChatScreenState.Idle(feedback = currentState.feedback)
                else -> currentState
            }
        }
    }

    /**
     * Handles parsed event data by extracting conversation messages and updating the UI
     *
     * @param parsedMessage The parsed conversation message
     * @param contentBuilder StringBuilder tracking the full content
     * @return whether this update added renderable content to the transcript.
     */
    private fun onParsedMessage(
        parsedMessage: ParsedConversationMessage,
        contentBuilder: StringBuilder
    ): Boolean {
        Log.debug(
            ConciergeConstants.EXTENSION_NAME,
            TAG,
            "Parsed message: ${parsedMessage.messageContent}, state: ${parsedMessage.state}"
        )

        // Follow the backend's current conversationId rather than pinning to the first value
        // ever seen - the backend rolls the session after an idle timeout, after which it
        // answers on a new conversation, and pinning would tag later turns' tracking events and
        // feedback with a conversation that has already ended.
        parsedMessage.conversationId?.let { conversationId ->
            if (currentConversationId != conversationId) {
                currentConversationId = conversationId
                Log.debug(TAG, "onParsedMessage", "Captured conversationId: $conversationId")
            }
        }
        parsedMessage.interactionId?.let { currentTurnInteractionId = it }

        return when (parsedMessage.state) {
            ConversationState.IN_PROGRESS -> {
                val hasVisibleContent = parsedMessage.messageContent.isNotBlank()
                if (!responseStartedDispatched && hasVisibleContent) {
                    responseStartedDispatched = true
                    dispatchTrackingEvent(ConciergeTrackingEvent.ResponseStarted(
                        conversationId = currentConversationId ?: ConciergeConstants.TrackingEvent.UNKNOWN_ID,
                        interactionId = parsedMessage.interactionId ?: ConciergeConstants.TrackingEvent.UNKNOWN_ID
                    ))
                }
                appendToAssistantMessage(parsedMessage, contentBuilder)
                hasVisibleContent
            }

            ConversationState.COMPLETED -> {
                // For COMPLETED state, replace content if there is text or ordered elements.
                // If both are absent, keep existing streamed content and just transition to Idle.
                val hasVisibleContent = replaceAssistantMessageContent(parsedMessage)
                // Ensure ResponseStarted precedes ResponseCompleted even if the server jumped
                // straight to COMPLETED without an IN_PROGRESS chunk.
                if (!responseStartedDispatched && hasVisibleContent) {
                    responseStartedDispatched = true
                    dispatchTrackingEvent(ConciergeTrackingEvent.ResponseStarted(
                        conversationId = currentConversationId ?: ConciergeConstants.TrackingEvent.UNKNOWN_ID,
                        interactionId = parsedMessage.interactionId ?: ConciergeConstants.TrackingEvent.UNKNOWN_ID
                    ))
                }
                dispatchTrackingEvent(ConciergeTrackingEvent.ResponseCompleted(
                    conversationId = currentConversationId ?: ConciergeConstants.TrackingEvent.UNKNOWN_ID,
                    interactionId = parsedMessage.interactionId ?: ConciergeConstants.TrackingEvent.UNKNOWN_ID
                ))
                hasVisibleContent
            }

            // The conversation ends the turn at an ERROR state without presenting it.
            ConversationState.ERROR -> false

            else -> {
                appendToAssistantMessage(parsedMessage, contentBuilder)
                parsedMessage.messageContent.isNotBlank()
            }
        }
    }

    /**
     * Appends new content to the assistant message
     * @param parsedMessage The parsed message containing content
     * @param contentBuilder StringBuilder tracking the full content
     */
    private fun appendToAssistantMessage(
        parsedMessage: ParsedConversationMessage,
        contentBuilder: StringBuilder
    ) {
        if (parsedMessage.messageContent.isNotBlank()) {
            contentBuilder.append(parsedMessage.messageContent)
        }

        // Create text-only message content for streaming updates
        val messageContent = MessageContent.Text(contentBuilder.toString())

        Log.debug(
            ConciergeConstants.EXTENSION_NAME,
            TAG,
            "Appending text content with length (${contentBuilder.length} chars)"
        )

        // Use the interactionId as the turnId for feedback
        updateAssistantMessageContent(messageContent, interactionId = parsedMessage.interactionId)
    }

    /**
     * Replaces the assistant message content with the final complete message
     *
     * @param parsedMessage The parsed message containing the final complete content
     * @return whether the final content contains text or accepted render targets.
     */
    private fun replaceAssistantMessageContent(parsedMessage: ParsedConversationMessage): Boolean {
        if (hasElementCandidates(parsedMessage)) {
            // Native cards are activated here, once the turn has completed.
            val renderTargets = resolveElementRenderTargets(parsedMessage)
            if (renderTargets.isEmpty() && parsedMessage.messageContent.isBlank()) {
                setLastAssistantMessageSseComplete(parsedMessage.feedbackEligible)
                return false
            }
            if (parsedMessage.messageContent.isNotEmpty()) {
                // Text + ordered elements: keep the text message, then append elements.
                // Suppress interactionId (and thus feedback controls) when CTAs are present —
                // service-intent responses are deterministic and don't warrant thumbs up/down.
                val hasCtas = parsedMessage.orderedElements.any { it is ParsedMultimodalItem.Cta }
                Log.debug(
                    ConciergeConstants.EXTENSION_NAME,
                    TAG,
                    "Replacing with final Text message (${parsedMessage.messageContent.length} chars), then appending ${parsedMessage.orderedElements.size} ordered elements."
                )
                updateAssistantMessageContent(
                    MessageContent.Text(parsedMessage.messageContent),
                    // Suggestions go on an element row when there is one (see appendOrderedElementMessages).
                    parsedMessage.promptSuggestions.takeIf { renderTargets.isEmpty() }.orEmpty(),
                    parsedMessage.sources,
                    interactionId = if (hasCtas) null else parsedMessage.interactionId,
                    sseComplete = true,
                    feedbackEligible = if (hasCtas) false else parsedMessage.feedbackEligible,
                    linkHints = parsedMessage.linkHints
                )
            } else {
                // No text, ordered elements only: remove the streaming placeholder so feedback
                // controls don't appear on an empty bubble.
                Log.debug(
                    ConciergeConstants.EXTENSION_NAME,
                    TAG,
                    "No text content, removing placeholder and appending ${renderTargets.size} ordered elements."
                )
                removeLastAssistantPlaceholder()
            }
            appendOrderedElementMessages(renderTargets, parsedMessage.promptSuggestions)
            return parsedMessage.messageContent.isNotBlank() || renderTargets.isNotEmpty()
        } else {
            if (parsedMessage.messageContent.isBlank() && parsedMessage.multimodalElements.isEmpty()) {
                setLastAssistantMessageSseComplete(parsedMessage.feedbackEligible)
                return false
            }
            // Legacy path: text-only or mixed message
            val messageContent = if (parsedMessage.multimodalElements.isEmpty()) {
                MessageContent.Text(parsedMessage.messageContent)
            } else {
                MessageContent.Mixed(
                    text = parsedMessage.messageContent,
                    multimodalElements = parsedMessage.multimodalElements
                )
            }

            val logMessage = if (parsedMessage.multimodalElements.isEmpty()) {
                "Replacing with final Text message with length (${parsedMessage.messageContent.length} chars)"
            } else {
                "Replacing with final Mixed message with text (${parsedMessage.messageContent.length} chars) and ${parsedMessage.multimodalElements.size} multimodal elements."
            }

            Log.debug(ConciergeConstants.EXTENSION_NAME, TAG, logMessage)

            updateAssistantMessageContent(
                messageContent,
                parsedMessage.promptSuggestions,
                parsedMessage.sources,
                parsedMessage.interactionId,
                sseComplete = true,
                feedbackEligible = parsedMessage.feedbackEligible,
                linkHints = parsedMessage.linkHints
            )
            return true
        }
    }

    /** How one response element is placed in the transcript. */
    private sealed class ElementRenderTarget {
        data class BuiltInCard(val element: MultimodalElement) : ElementRenderTarget()
        data class Cta(val button: CtaButton) : ElementRenderTarget()
        data class NativeCard(val cardId: String) : ElementRenderTarget()
    }

    /** True when elements need resolution before their visibility can be determined. */
    private fun hasElementCandidates(parsedMessage: ParsedConversationMessage): Boolean =
        parsedMessage.orderedElements.isNotEmpty() ||
            parsedMessage.rawElements.any { it.type == CUSTOM_ELEMENT_TYPE }

    /**
     * Routes custom elements only to their registered renderer; other elements use their parsed
     * built-in representation. Custom elements without an accepted renderer are omitted.
     */
    private fun resolveElementRenderTargets(parsedMessage: ParsedConversationMessage): List<ElementRenderTarget> {
        // Services that only fill orderedElements (no raw dictionaries) keep built-in rendering.
        if (parsedMessage.rawElements.isEmpty()) {
            return parsedMessage.orderedElements.map(::toBuiltInRenderTarget)
        }
        return parsedMessage.rawElements.mapNotNull { element ->
            if (element.type != CUSTOM_ELEMENT_TYPE) return@mapNotNull element.parsedBuiltIn?.let(::toBuiltInRenderTarget)
            val rendererId = element.rendererId ?: return@mapNotNull null
            if (!nativeCards.hasRenderer(rendererId)) {
                Log.warning(
                    ConciergeConstants.EXTENSION_NAME,
                    TAG,
                    "Dropping custom element ${element.position + 1}: no renderer registered for rendererId '$rendererId'."
                )
                return@mapNotNull null
            }
            when (val activation = nativeCards.activate(toActivationRequest(element))) {
                is NativeCardController.ActivationResult.Activated -> ElementRenderTarget.NativeCard(activation.cardId)
                // Already in the transcript from an earlier pass over this same response.
                is NativeCardController.ActivationResult.AlreadyActive -> null
                NativeCardController.ActivationResult.Rejected -> null
            }
        }
    }

    private fun toActivationRequest(element: RawMultimodalElement) = NativeCardController.ActivationRequest(
        element = element.payload,
        rendererId = element.rendererId.orEmpty(),
        turnId = currentTurnId,
        sessionId = sessionManager.currentSessionIdOrNull(),
        conversationId = currentConversationId,
        interactionId = currentTurnInteractionId,
        position = element.position
    )

    private fun toBuiltInRenderTarget(item: ParsedMultimodalItem): ElementRenderTarget = when (item) {
        is ParsedMultimodalItem.Card -> ElementRenderTarget.BuiltInCard(item.element)
        is ParsedMultimodalItem.Cta -> ElementRenderTarget.Cta(item.button)
    }

    /**
     * Appends one message per render target, in response order.
     * - Built-in product cards are batched into one Mixed message at the first one's position.
     * - Each CTA becomes its own CtaButton message.
     * - Each native card becomes its own NativeCard message; it is never merged into a carousel.
     *
     * Prompt suggestions are never dropped: they go on the product-card message, else on the last
     * native card, else on the last CTA. With no element rows, the turn's text message carries them.
     */
    private fun appendOrderedElementMessages(
        renderTargets: List<ElementRenderTarget>,
        promptSuggestions: List<String> = emptyList()
    ) {
        val builtInCardElements = renderTargets
            .filterIsInstance<ElementRenderTarget.BuiltInCard>()
            .map { it.element }
        var cardMessageAppended = false

        if (builtInCardElements.isNotEmpty()) {
            dispatchTrackingEvent(ConciergeTrackingEvent.CardsRendered.forCards(builtInCardElements))
        }

        val suggestionsIndex = when {
            builtInCardElements.isNotEmpty() -> renderTargets.indexOfFirst { it is ElementRenderTarget.BuiltInCard }
            renderTargets.any { it is ElementRenderTarget.NativeCard } -> renderTargets.indexOfLast { it is ElementRenderTarget.NativeCard }
            else -> renderTargets.indexOfLast { it is ElementRenderTarget.Cta }
        }
        val newMessages = mutableListOf<ChatMessage>()
        renderTargets.forEachIndexed { index, element ->
            val suggestions = if (index == suggestionsIndex) promptSuggestions else emptyList()
            val message = when (element) {
                is ElementRenderTarget.Cta -> ChatMessage(
                    content = MessageContent.CtaButton(element.button),
                    isFromUser = false,
                    timestamp = System.currentTimeMillis(),
                    sseComplete = true,
                    promptSuggestions = suggestions
                )
                is ElementRenderTarget.BuiltInCard -> if (cardMessageAppended) {
                    null
                } else {
                    cardMessageAppended = true
                    ChatMessage(
                        content = MessageContent.Mixed(text = "", multimodalElements = builtInCardElements),
                        isFromUser = false,
                        timestamp = System.currentTimeMillis(),
                        sseComplete = true,
                        promptSuggestions = suggestions
                    )
                }
                is ElementRenderTarget.NativeCard -> ChatMessage(
                    content = MessageContent.NativeCard(element.cardId),
                    isFromUser = false,
                    timestamp = System.currentTimeMillis(),
                    sseComplete = true,
                    promptSuggestions = suggestions
                )
            } ?: return@forEachIndexed
            newMessages += message
        }
        if (newMessages.isNotEmpty()) {
            _messages.update { it + newMessages }
        }
    }

    /**
     * Updates the assistant message content in the UI
     * @param content The new content for the assistant message
     * @param promptSuggestions Optional prompt suggestions to include with the message
     * @param sources Optional sources to include with the message
     * @param interactionId Optional interaction ID from the backend to use as a turnId for feedback
     * @param sseComplete True when SSE stream has completed for this message
     */
    private fun updateAssistantMessageContent(
        content: MessageContent,
        promptSuggestions: List<String> = emptyList(),
        sources: List<Citation> = emptyList(),
        interactionId: String? = null,
        sseComplete: Boolean? = null,
        feedbackEligible: Boolean? = null,
        linkHints: List<LinkHint> = emptyList()
    ) {
        // Pre-compute unique citations once to avoid redundant processing
        val uniqueSources = if (sources.isNotEmpty()) {
            CitationUtils.createUniqueSources(sources)
        } else {
            null
        }

        _messages.update { existingMessages ->
            val lastIndex = existingMessages.lastIndex
            if (lastIndex >= 0 && !existingMessages[lastIndex].isFromUser) {
                val updatedMessages = existingMessages.toMutableList()
                val lastAssistantMessage = existingMessages[lastIndex]
                updatedMessages[lastIndex] = lastAssistantMessage.copy(
                    content = content,
                    promptSuggestions = promptSuggestions,
                    citations = sources,
                    uniqueCitations = uniqueSources,
                    interactionId = interactionId,
                    sseComplete = sseComplete ?: lastAssistantMessage.sseComplete,
                    feedbackEligible = feedbackEligible ?: lastAssistantMessage.feedbackEligible,
                    linkHints = linkHints
                )
                updatedMessages
            } else {
                existingMessages
            }
        }
    }

    /** Removes the trailing assistant placeholder after an ordered-elements-only response. */
    private fun removeLastAssistantPlaceholder() {
        _messages.update { existingMessages ->
            val lastIndex = existingMessages.lastIndex
            if (lastIndex >= 0 && !existingMessages[lastIndex].isFromUser) {
                existingMessages.dropLast(1)
            } else {
                existingMessages
            }
        }
    }

    private fun setLastAssistantMessageSseComplete(feedbackEligible: Boolean = false) {
        _messages.update { existing ->
            val lastIdx = existing.lastIndex
            if (lastIdx >= 0 && !existing[lastIdx].isFromUser) {
                existing.toMutableList().apply {
                    set(lastIdx, this[lastIdx].copy(sseComplete = true, feedbackEligible = feedbackEligible))
                }
            } else existing
        }
    }

    /**
     * Replaces this turn's assistant placeholder with [message] and returns the chat to Idle.
     *
     * Rendering and the state reset stay together so they're atomic.
     */
    private fun renderTurnMessage(message: String, promptSuggestions: List<String> = emptyList()) {
        replaceAssistantMessageContent(
            ParsedConversationMessage(
                messageContent = message,
                state = ConversationState.COMPLETED,
                promptSuggestions = promptSuggestions,
            )
        )
        resetProcessingStateToIdle()
    }

    private fun resetProcessingStateToIdle() {
        // Always carry the current feedback forward - regardless of which state this is called
        // from - rather than only when the current state happens to be Processing, which used to
        // silently close a dialog opened (or still open) on any other state.
        _state.update { currentState -> ChatScreenState.Idle(feedback = currentState.feedback) }
    }

    /**
     * Starts speech recognition if permission is granted
     */
    private fun startSpeechRecognition() {
        if (_hasAudioPermission.value) {
            speechCapturing.startCapture()
        } else {
            _inputState.update {
                UserInputState.Error("Microphone permission required")
            }
        }
    }


    /**
     * Handles stopping speech recognition
     */
    private fun handleStopRecording() {
        speechCapturing.endCapture()

        Log.debug(
            ConciergeConstants.EXTENSION_NAME,
            TAG,
            "Stopped speech recognition, current input state: ${_inputState.value}"
        )
        // Immediately transition UI state based on current partial text
        val currentState = _inputState.value
        if (currentState is UserInputState.Recording) {
            if (currentState.transcription.isNotBlank()) {
                // If we have partial text, transition to Editing state and keep accepting late partials
                _inputState.update { UserInputState.Editing(currentState.transcription, isPendingTranscription = true) }
            } else {
                // If no partial text, go back to Empty
                _inputState.update { UserInputState.Empty }
            }
        }
        Log.debug(
            ConciergeConstants.EXTENSION_NAME,
            TAG,
            "Input state after stopping recording: ${_inputState.value}"
        )
    }

    /**
     * Handles partial transcription results during recording
     * @param partialText The partial transcribed text
     */
    private fun handlePartialTranscription(partialText: String) {
        Log.debug(
            ConciergeConstants.EXTENSION_NAME,
            TAG,
            "handlePartialTranscription: partialText='$partialText'"
        )
        val current = _inputState.value
        when (current) {
            is UserInputState.Recording -> {
                // Normal streaming while recording (preserve the live audio level)
                _inputState.update { current.copy(transcription = partialText) }
            }
            is UserInputState.Editing -> {
                if (current.isPendingTranscription) {
                    // After stop: continue showing latest partials while staying in Editing
                    _inputState.update { UserInputState.Editing(partialText, isPendingTranscription = true) }
                } else {
                    // Stay in current state
                    _inputState.update { current }
                }
            }
            else -> {
                Log.trace(
                    ConciergeConstants.EXTENSION_NAME,
                    TAG,
                    "Ignoring partial transcription in state: $current"
                )
            }
        }
    }

    /**
     * Handles the result of speech transcription
     * @param transcription The transcribed text
     */
    private fun handleTranscriptionResult(transcription: String) {
        val currentState = _inputState.value
        Log.debug(
            ConciergeConstants.EXTENSION_NAME,
            TAG,
            "handleTranscriptionResult: transcription='$transcription', currentState=$currentState"
        )

        if (transcription.isNotBlank()) {
            Log.debug(
                ConciergeConstants.EXTENSION_NAME,
                TAG,
                "Transitioning to Editing state with transcription: '$transcription'"
            )
            _inputState.update { UserInputState.Editing(transcription, isPendingTranscription = false) }
        } else {
            Log.debug(
                ConciergeConstants.EXTENSION_NAME,
                TAG,
                "Transitioning to Empty state (blank transcription)"
            )
            _inputState.update { UserInputState.Empty }
        }
    }

    /**
     * Handles speech recognition errors
     * @param errorCode The error code from the speech recognizer
     */
    private fun handleSpeechError(error: SpeechCaptureError) {
        val message = when (error) {
            is SpeechCaptureError.NoMatch -> "No speech recognized"
            is SpeechCaptureError.Client -> "Speech client error"
            is SpeechCaptureError.Permission -> "Microphone permission required"
            is SpeechCaptureError.Network -> "Network error during speech recognition"
            is SpeechCaptureError.Unknown -> "Speech recognition error: ${error.code}"
        }
        _inputState.update { UserInputState.Error(message) }
    }


    private fun checkAudioPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            getApplication(),
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun refreshPermissionStatus() {
        _hasAudioPermission.update { checkAudioPermission() }
    }

    /**
     * Opens the Concierge chat interface (dialog mode).
     * ChatOpened tracking is handled by the [DisposableEffect] in the [ConciergeChat] composable,
     * which fires when the chat composable enters composition.
     */
    fun openConcierge() {
        if (stateRepository.state.value.resetInProgress) {
            Log.warning(
                ConciergeConstants.EXTENSION_NAME, TAG,
                "Ignoring chat open while identity reset is in progress."
            )
            return
        }
        _isConciergeActive.value = true
    }

    /**
     * Closes the Concierge chat interface (dialog mode).
     * ChatClosed tracking is handled by the [DisposableEffect] onDispose in the [ConciergeChat]
     * composable, which fires when the chat composable leaves composition.
     *
     * The data handoff session is deliberately *not* torn down here. Its lifetime belongs to that
     * same [DisposableEffect], which is the only signal that works in every integration mode: in
     * dialog mode closing removes the chat from composition, so onDispose deactivates anyway,
     * while in direct-Compose and [ConciergeChatView] embedding the chat stays composed and
     * still owns a live transcript. Deactivating here would leave those modes permanently
     * rejecting handoffs with [ConciergeDataHandoffRejectReason.NO_ACTIVE_SESSION], because
     * [openConcierge] has no matching re-activation and the effect never re-runs.
     */
    fun closeConcierge() {
        _isConciergeActive.value = false
    }

    internal fun activateDataHandoffSession() {
        isDataHandoffSessionActive = true
        ActiveConciergeDataHandoffForwarder.register(dataHandoffForwarder)
    }

    internal fun deactivateDataHandoffSession() {
        isDataHandoffSessionActive = false
        ActiveConciergeDataHandoffForwarder.unregister(dataHandoffForwarder)
        pendingHandoff?.complete(DataHandoffDeliveryResult.Failed(ConciergeDataHandoffRejectReason.NO_ACTIVE_SESSION))
        conversation?.abandonHandoff()
    }

    private fun isSpeechGenerationAdmitted(generation: Long): Boolean =
        stateRepository.state.value.let { !it.resetInProgress && it.resetGeneration == generation }

    /**
     * Ends the conversation for an identity reset. The conversation is the reset participant: it
     * acknowledges the reset after [clearForIdentityReset] clears the chat through its presenter.
     */
    private fun onIdentityReset(generation: Long) {
        pendingHandoff?.complete(DataHandoffDeliveryResult.Failed(ConciergeDataHandoffRejectReason.NO_ACTIVE_SESSION))
        val current = conversation
        if (current != null && !current.state.value.isClosed) {
            current.close(ConciergeCloseReason.IDENTITY_RESET, generation)
        }
        // Clears the chat when there was no open conversation to do it.
        clearForIdentityReset(generation)
    }

    private fun clearForIdentityReset(generation: Long = stateRepository.state.value.resetGeneration) {
        if (generation <= clearedResetGeneration) return
        clearedResetGeneration = generation
        turnInProgress = false
        speechCapturing.setListener(null)
        speechCapturing.endCapture()
        captureListener = createCaptureListener(generation)
        speechCapturing.setListener(captureListener)
        _inputState.value = UserInputState.Empty
        _messages.value = emptyList()
        nativeCards.disposeAll()
        imageProvider.clear()
        currentConversationId = null
        responseStartedDispatched = false
        _state.value = ChatScreenState.Idle()
        _webviewOverlay.value = null
        _showWelcomeCard.value = welcomeConfig.value.showWelcomeCard
    }

    /**
     * Dispatches a ChatOpened tracking event.
     * Called from the [DisposableEffect] in the [ConciergeChat] composable when it enters
     * composition. This covers all integration modes: Compose direct, dialog, and XML.
     */
    internal fun trackChatOpened() {
        val now = System.currentTimeMillis()
        lastChatOpen = now
        dispatchTrackingEvent(ConciergeTrackingEvent.ChatOpened(now))
    }

    /**
     * Dispatches a ChatClosed tracking event.
     * Called from the [DisposableEffect] onDispose in the [ConciergeChat] composable when it
     * leaves composition. This covers the close button, back-press dismissal, and XML view
     * detachment — exactly once per open, with no double-tracking.
     */
    internal fun trackChatClosed() {
        val currentTime = System.currentTimeMillis()
        // If trackChatClosed somehow runs before trackChatOpened, report a 0 duration rather
        // than a ~50-year value derived from an uninitialized epoch.
        val duration = lastChatOpen?.let { currentTime - it } ?: 0L
        dispatchTrackingEvent(ConciergeTrackingEvent.ChatClosed(currentTime, duration))
        lastChatOpen = null
    }

    override fun onCleared() {
        appLifecycle?.removeObserver(appLifecycleObserver)
        deactivateDataHandoffSession()
        nativeCards.disposeAll()
        imageProvider.clear()
        speechCapturing.setListener(null)
        speechCapturing.release()
        // Closing acknowledges a pending identity reset and leaves the reset participants.
        conversation?.close()
        conversation?.presenter = null
        chatService.cleanup()
        super.onCleared()
    }

    /** A data handoff waiting for its conversation, whose [completion] runs exactly once. */
    private class PendingHandoff(private val completion: (DataHandoffDeliveryResult) -> Unit) {
        private val completed = AtomicBoolean(false)

        val isCompleted: Boolean
            get() = completed.get()

        fun complete(result: DataHandoffDeliveryResult) {
            if (!completed.compareAndSet(false, true)) return
            // The completion is app code; a throw must not take the conversation down with it.
            try {
                completion(result)
            } catch (e: Exception) {
                Log.warning(ConciergeConstants.EXTENSION_NAME, TAG, "Data handoff completion threw: ${e.message}")
            }
        }
    }
}
