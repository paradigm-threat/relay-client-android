package com.relay.client

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.text.TextUtils
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.GravityCompat
import androidx.drawerlayout.widget.DrawerLayout
import com.clevertree.relayruntime.demo.ExternalMediaIntents
import com.clevertree.relayruntime.demo.HevcCapability
import com.clevertree.relayruntime.demo.PlaybackErrors
import com.clevertree.relayruntime.demo.RelayGalleryStore
import com.clevertree.relayruntime.demo.RelayMarkdownView
import com.clevertree.relayruntime.demo.RelayMediaUrls
import com.clevertree.relayruntime.demo.RelayVideoPlayerView

/**
 * Flashback flavor UI without CleverScript: home (Now Showing) → title → ownership → Play.
 * Affirmation unlocks theater chrome only; playback starts when the user taps Play.
 * Mobile: sliding [DrawerLayout]. Widescreen / TV: docked left menu (open by default, closable).
 */
class FlashbackNativeShell(
    context: Context,
    private val origin: String,
) : FrameLayout(context) {

    private val main = Handler(Looper.getMainLooper())
    private val house = Color.parseColor("#0d0505")
    private val cream = Color.parseColor("#f5e6be")
    private val creamMuted = Color.parseColor("#c9b896")
    private val gold = Color.parseColor("#e8c872")
    private val drawerBg = Color.parseColor("#1a0a0c")

    private val contentHost = FrameLayout(context)
    private val drawerPanel: View
    /** TV / wide desktop: docked sidebar. Phones keep a sliding drawer. */
    private val wideLayout: Boolean
    private val drawerLayout: DrawerLayout?
    private val sidebarHost: FrameLayout?
    /** Widescreen only — menu open by default, user can hide it. */
    private var sidebarOpen: Boolean = true
    private var navChromeEnabled: Boolean = true

    private var projects: List<FlashbackProject> = emptyList()
    private var nowShowingSlugs: List<String> = emptyList()
    private var selected: FlashbackProject? = null
    private var playerView: RelayVideoPlayerView? = null
    private var inTheater: Boolean = false
    private var pendingUpdate: RemoteAppVersion? = null
    private var updateCheckStarted: Boolean = false
    private var bannerDismissedThisSession: Boolean = false
    private var currentScreen: String = "library"
    private var lastPlaybackError: String? = null
    private val theatreBackdrop: View
    private var lobbyAudio: FlashbackLobbyAudio? = null
    /** Tracks Activity resume so lobby OST is not stuck muted if created after onResume. */
    private var hostResumed: Boolean = false
    private var nowShowingMarquee: NowShowingMarquee? = null

    private var chatListener: FlashbackChatSession.Listener? = null
    private var chatActiveChannel: String = FlashbackChatApi.DEFAULT_CHANNEL
    private var chatChannelCatalog: List<FlashbackChatChannel> = emptyList()

    init {
        background = FlashbackTheaterChrome.houseBackground()
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        RelayMediaUrls.fetchBaseUrl = origin.trim().trimEnd('/')
        FlashbackChatRuntime.bind(context, origin)

        wideLayout = isWideLayout(resources.configuration)
        contentHost.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        contentHost.setBackgroundColor(Color.TRANSPARENT)
        drawerPanel = buildNavDrawer()

        // Atmosphere behind chrome (curtains + sconces + screen glow) — web fb-backdrop.
        theatreBackdrop = FlashbackTheaterChrome.createBackdrop(context)
        addView(theatreBackdrop)

        if (wideLayout) {
            drawerLayout = null
            val side = FrameLayout(context).apply {
                background = FlashbackTheaterChrome.sidebarBackground()
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                addView(
                    drawerPanel,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
                // Right edge hairline against content.
                addView(
                    View(context).apply {
                        setBackgroundColor(Color.parseColor("#66e8c872"))
                        layoutParams = FrameLayout.LayoutParams(
                            dp(1),
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            Gravity.END,
                        )
                    },
                )
            }
            sidebarHost = side
            contentHost.layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                1f,
            )
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                setBackgroundColor(Color.TRANSPARENT)
                addView(side)
                addView(contentHost)
            }
            addView(row)
            applySidebarVisibility()
        } else {
            sidebarHost = null
            val dl = DrawerLayout(context).apply {
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
                setBackgroundColor(Color.TRANSPARENT)
                setScrimColor(Color.parseColor("#99000000"))
            }
            contentHost.layoutParams = DrawerLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            dl.addView(contentHost)
            drawerPanel.layoutParams = DrawerLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                GravityCompat.START,
            )
            dl.addView(drawerPanel)
            dl.addDrawerListener(
                object : DrawerLayout.SimpleDrawerListener() {
                    override fun onDrawerOpened(drawerView: View) {
                        contentHost.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                        FlashbackFocus.seedFocus(findFirstFocusable(drawerPanel))
                    }

                    override fun onDrawerClosed(drawerView: View) {
                        contentHost.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                    }
                },
            )
            drawerLayout = dl
            addView(dl)
        }

        showLoading("Loading library…")
        // Only warm Kubo when seeding kept titles (master switch on) — no tray spam on every launch.
        if (IpfsNetworkState.shouldKeepAlive(context)) {
            IpfsNetworkState.reconcile(context)
        }
        Thread { loadLibraryAsync(showErrorOnFail = true, afterPaint = true) }.start()
    }

    /**
     * Paint from `index.json` first, then merge CIDs from `assets.manifest.json` in the
     * background so a slow tip does not leave the user on "Loading library…" for a minute.
     */
    private fun loadLibraryAsync(showErrorOnFail: Boolean, afterPaint: Boolean) {
        try {
            val library = FlashbackCatalog.fetchIndex(origin)
            main.post {
                applyLibrary(library)
                showLibrary()
                if (afterPaint) {
                    maybeCheckForUpdates(silent = true)
                    if (IpfsNetworkState.shouldKeepAlive(context)) {
                        IpfsNetworkState.reconcile(context)
                    }
                }
            }
            val enriched = FlashbackCatalog.enrichWithManifest(origin, library)
            if (enriched !== library) {
                main.post {
                    applyLibrary(enriched)
                    // Refresh list/poster strip only while still on library (avoid clobbering title).
                    if (currentScreen == "library") showLibrary()
                }
            }
        } catch (e: Exception) {
            main.post {
                if (showErrorOnFail) {
                    showError(e.message ?: "Could not load library")
                    if (afterPaint) maybeCheckForUpdates(silent = true)
                }
            }
        }
    }

    /**
     * Pop one navigation step. Returns true if consumed (do not finish Activity).
     * Only library root (drawer closed) returns false so Back may leave the app.
     */
    fun onBackPressed(): Boolean {
        val dl = drawerLayout
        if (dl != null && dl.isDrawerOpen(GravityCompat.START)) {
            dl.closeDrawer(GravityCompat.START)
            return true
        }
        if (inTheater || currentScreen == "theater") {
            leaveTheater()
            return true
        }
        return when (currentScreen) {
            "title" -> {
                showLibrary()
                true
            }
            "markdown", "lab", "seeding", "bug-report", "chat-notify" -> {
                if (currentScreen == "chat-notify") {
                    showChat(chatActiveChannel)
                } else {
                    leaveOverlay()
                }
                true
            }
            "chat" -> {
                detachChatListener()
                leaveOverlay()
                true
            }
            "library" -> false
            else -> {
                // Loading / error / unknown → return to library instead of exiting.
                if (projects.isNotEmpty()) {
                    showLibrary()
                    true
                } else {
                    false
                }
            }
        }
    }

    /** Same path as theater Back chip and system Back from theater. */
    private fun leaveTheater() {
        IpfsNetworkState.setPlaybackHold(false)
        // Reclaim unpinned ephemeral blocks if the on-device repo is over budget.
        Thread {
            try {
                IpfsSession.maybeGcIfOverBudget(context)
            } catch (_: Exception) {
            }
            IpfsNetworkState.reconcile(context)
        }.start()
        val p = selected
        if (p != null) showTitle(p) else showLibrary()
    }

    private fun leaveOverlay() {
        val sel = selected
        if (sel != null) showTitle(sel) else showLibrary()
    }

    private fun applyLibrary(library: FlashbackLibrary) {
        projects = library.projects
        nowShowingSlugs = library.nowShowingSlugs
        ensureLobbyAudio()
    }

    private fun ensureLobbyAudio() {
        if (lobbyAudio != null) return
        lobbyAudio = FlashbackLobbyAudio(
            context.applicationContext,
            origin,
            onKeepAwakeChanged = { syncKeepAwake() },
        ).also { audio ->
            // Sync to real host visibility before the playlist fetch callback runs apply().
            audio.onForeground(hostResumed)
            audio.start()
        }
        syncLobbyTheater()
        syncKeepAwake()
    }

    fun onHostResume() {
        hostResumed = true
        // Library fetch may create lobby audio after the first onResume — start it here too.
        ensureLobbyAudio()
        lobbyAudio?.onForeground(true)
        syncKeepAwake()
    }

    fun onHostPause() {
        hostResumed = false
        lobbyAudio?.onForeground(false)
        syncKeepAwake()
    }

    private fun syncLobbyTheater() {
        lobbyAudio?.setTheater(inTheater)
        syncKeepAwake()
    }

    /**
     * Hold the display awake while lobby music is playing or theater is open.
     * Clears when music is off and no movie is playing so the TV can sleep.
     */
    private fun syncKeepAwake() {
        val music = lobbyAudio?.isKeepingAwake() == true
        val movie = inTheater
        val hold = music || movie
        keepScreenOn = hold
        val win = (context as? Activity)?.window ?: return
        if (hold) {
            win.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            win.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    fun onConfigurationChanged() {
        // Fullscreen theater uses MATCH_PARENT — no rebuild (avoids restarting the stream).
        if (inTheater || currentScreen == "theater") return
        // Phone landscape ↔ portrait: refresh title stage (side-by-side vs stacked poster).
        val sel = selected
        if (currentScreen == "title" && sel != null) {
            showTitle(sel)
        }
    }

    private fun clear() {
        if (currentScreen == "chat" || currentScreen == "chat-notify") {
            detachChatListener()
        }
        nowShowingMarquee?.stop()
        nowShowingMarquee = null
        playerView?.releasePlayer()
        playerView = null
        contentHost.removeAllViews()
        inTheater = false
        theatreBackdrop.visibility = View.VISIBLE
        setDrawerEnabled(true)
        syncLobbyTheater()
    }

    private fun setDrawerEnabled(enabled: Boolean) {
        navChromeEnabled = enabled
        if (wideLayout) {
            if (!enabled) {
                sidebarHost?.visibility = View.GONE
            } else {
                applySidebarVisibility()
            }
            return
        }
        val dl = drawerLayout ?: return
        if (!enabled) dl.closeDrawer(GravityCompat.START)
        dl.setDrawerLockMode(
            if (enabled) DrawerLayout.LOCK_MODE_UNLOCKED else DrawerLayout.LOCK_MODE_LOCKED_CLOSED,
        )
    }

    private fun openDrawer() {
        if (wideLayout) {
            sidebarOpen = true
            applySidebarVisibility()
            FlashbackFocus.seedFocus(findFirstFocusable(drawerPanel))
            return
        }
        drawerLayout?.openDrawer(GravityCompat.START)
    }

    private fun toggleSidebar() {
        if (!wideLayout || !navChromeEnabled) return
        sidebarOpen = !sidebarOpen
        applySidebarVisibility()
        if (sidebarOpen) {
            FlashbackFocus.seedFocus(findFirstFocusable(drawerPanel))
        }
    }

    private fun applySidebarVisibility() {
        val side = sidebarHost ?: return
        side.visibility = if (sidebarOpen && navChromeEnabled) View.VISIBLE else View.GONE
    }

    /** Fire TV often reports sw540dp at 320dpi — use TV flag / width, not only smallestWidth. */
    private fun isWideLayout(cfg: Configuration): Boolean {
        val uiType = cfg.uiMode and Configuration.UI_MODE_TYPE_MASK
        if (uiType == Configuration.UI_MODE_TYPE_TELEVISION) return true
        if (cfg.screenWidthDp >= 900) return true
        if (cfg.smallestScreenWidthDp >= 720) return true
        return false
    }

    /**
     * Title/details poster stage (not nav chrome). True for tablets/TV and for
     * phone landscape — so a wide short viewport gets poster | scrolling notes
     * instead of a full-width 2:3 poster that clips.
     */
    private fun useWideTitleStage(cfg: Configuration = resources.configuration): Boolean {
        if (wideLayout) return true
        if (cfg.orientation == Configuration.ORIENTATION_LANDSCAPE && cfg.screenWidthDp >= 560) {
            return true
        }
        // Foldables / multi-window: wider than tall even if not reported as landscape.
        return cfg.screenWidthDp >= 640 && cfg.screenWidthDp > cfg.screenHeightDp + 40
    }

    private fun showLoading(msg: String) {
        clear()
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT,
                Gravity.CENTER,
            )
            setPadding(dp(28), dp(24), dp(28), dp(24))
            addView(
                ImageView(context).apply {
                    setImageResource(com.relay.client.R.drawable.fb_logo_header)
                    adjustViewBounds = true
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        dp(280),
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(20) }
                    contentDescription = "Flashback Repository"
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
                },
            )
            addView(
                ProgressBar(context).apply {
                    layoutParams = LinearLayout.LayoutParams(dp(40), dp(40)).apply {
                        gravity = Gravity.CENTER_HORIZONTAL
                        bottomMargin = dp(12)
                    }
                },
            )
            addView(
                TextView(context).apply {
                    text = msg
                    setTextColor(creamMuted)
                    gravity = Gravity.CENTER
                    textSize = 14f
                    layoutParams = LinearLayout.LayoutParams(
                        LayoutParams.MATCH_PARENT,
                        LayoutParams.WRAP_CONTENT,
                    )
                },
            )
        }
        contentHost.addView(col)
    }

    private fun showError(msg: String) {
        clear()
        currentScreen = "error"
        val col = column()
        col.addView(body(msg))
        val retry = primaryButton("Try again") {
            showLoading("Loading library…")
            Thread { loadLibraryAsync(showErrorOnFail = true, afterPaint = false) }.start()
        }
        col.addView(retry)
        wrapScroll(col, retry, "Flashback Repository", brandSlogan)
    }

    private fun showLibrary() {
        clear()
        currentScreen = "library"
        activity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        exitImmersive()
        selected = null
        val col = column()
        // Brand header scrolls with content; App / Setup / Legal / Why / Request are in the menu.
        var firstFocus: View? = null
        val showing = FlashbackCatalog.resolveNowShowing(projects, nowShowingSlugs)
        if (showing.isNotEmpty()) {
            col.addView(sectionTitle("Now showing"))
            val strip = nowShowingRow(showing)
            col.addView(strip)
            firstFocus = findFirstFocusable(strip)
        }
        updateBanner()?.let { col.addView(it) }

        val mixes = projects.filter { it.category == "FanMixes" }
        val kids = projects.filter { it.category == "KidFriendly" }
        if (mixes.isNotEmpty()) {
            col.addView(sectionTitle("FanMixes"))
            for (p in mixes) {
                val row = projectRow(p)
                col.addView(row)
                if (firstFocus == null) firstFocus = row
            }
        }
        if (kids.isNotEmpty()) {
            col.addView(sectionTitle("KidFriendly"))
            for (p in kids) {
                val row = projectRow(p)
                col.addView(row)
                if (firstFocus == null) firstFocus = row
            }
        }
        if (showing.isEmpty() && mixes.isEmpty() && kids.isEmpty()) {
            col.addView(body("No titles in the catalog yet."))
        }
        wrapScroll(col, firstFocus, "Flashback Repository", brandSlogan)
    }

    /**
     * Horizontal poster strip with continuous slow auto-scroll (marquee loop).
     *
     * Cards are laid out twice ([A B C][A B C]); scroll resets at the halfway
     * mark so the strip loops forever — same pattern as the web LCD marquee.
     * DPAD focus only chains within the first copy. Touch / focus pauses autoplay.
     */
    private fun nowShowingRow(items: List<FlashbackProject>): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(8))
        }
        // First copy — focusable / keyboard-nav.
        val focusCards = ArrayList<View>(items.size)
        for (p in items) {
            val card = nowShowingCard(p).also { it.id = View.generateViewId() }
            focusCards.add(card)
            row.addView(card)
        }
        // Second copy — visual only (seamless marquee). Still tappable.
        val loop = items.size > 1 &&
            NowShowingMarquee.animationsEnabled(context.contentResolver)
        if (loop) {
            for (p in items) {
                row.addView(
                    nowShowingCard(p).apply {
                        isFocusable = false
                        isFocusableInTouchMode = false
                        // Keep click; strip DPAD decoration noise.
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                )
            }
        }
        if (focusCards.size > 1) {
            for (i in focusCards.indices) {
                focusCards[i].nextFocusRightId =
                    focusCards[(i + 1) % focusCards.size].id
                if (i > 0) {
                    focusCards[i].nextFocusLeftId = focusCards[i - 1].id
                }
            }
        }
        val hsv = object : HorizontalScrollView(context) {
            override fun focusSearch(focused: View?, direction: Int): View? {
                if (focused != null && focusCards.isNotEmpty()) {
                    val idx = focusCards.indexOf(focused)
                    if (idx >= 0) {
                        when (direction) {
                            View.FOCUS_RIGHT -> {
                                if (focusCards.size > 1) {
                                    return focusCards[(idx + 1) % focusCards.size]
                                }
                            }
                            View.FOCUS_LEFT -> {
                                if (idx > 0) return focusCards[idx - 1]
                            }
                        }
                    }
                }
                return super.focusSearch(focused, direction)
            }

            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN && focusCards.isNotEmpty()) {
                    val focused = findFocus()
                    val idx = focusCards.indexOf(focused)
                    if (idx >= 0) {
                        nowShowingMarquee?.pauseForUser()
                        when (event.keyCode) {
                            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                if (focusCards.size > 1) {
                                    focusCards[(idx + 1) % focusCards.size].requestFocus()
                                    return true
                                }
                            }
                            KeyEvent.KEYCODE_DPAD_LEFT -> {
                                if (idx > 0) {
                                    focusCards[idx - 1].requestFocus()
                                    return true
                                }
                            }
                        }
                    }
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            isHorizontalScrollBarEnabled = false
            FlashbackFocus.keepFocusedChildVisible(this)
            addView(row)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        if (loop) {
            nowShowingMarquee?.stop()
            nowShowingMarquee = NowShowingMarquee(
                scroll = hsv,
                firstSetWidthPx = {
                    // Width of the first copy = half of total content when duplicated.
                    val w = row.width
                    if (w > 0) w / 2 else 0
                },
                main = main,
            ).also {
                it.attachInteractionListeners()
                hsv.post { it.start() }
            }
        }
        return hsv
    }

    /** Large Now Showing posters — most of the viewport on TV, still oversized on phones. */
    private fun nowShowingPosterSize(): Pair<Int, Int> {
        val dm = resources.displayMetrics
        val screenH = dm.heightPixels
        val screenW = dm.widthPixels
        // No under-poster titles — leave only header/section chrome; posters fill the strip.
        val posterH =
            if (wideLayout) {
                (screenH * 0.82f).toInt().coerceIn(dp(300), screenH - dp(72))
            } else {
                (screenH * 0.58f).toInt().coerceIn(dp(220), screenH - dp(120))
            }
        var posterW = (posterH * 2f / 3f).toInt()
        val maxW = (screenW * if (wideLayout) 0.42f else 0.55f).toInt()
        if (posterW > maxW) {
            posterW = maxW
        }
        return posterW to (posterW * 3f / 2f).toInt()
    }

    private fun nowShowingCard(p: FlashbackProject): View {
        val (cardW, posterH) = nowShowingPosterSize()
        // Fixed poster-only height so DPAD focus never jumps between 1- vs 2-line labels.
        return FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(cardW, posterH).apply {
                marginEnd = dp(16)
            }
            setPadding(dp(2), dp(2), dp(2), dp(2))
            setOnClickListener { showTitle(p) }
            FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, p.title)
            val poster = ImageView(context).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
                setBackgroundColor(Color.parseColor("#2a1018"))
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            addView(poster)
            loadPoster(poster, p.posterUrl(origin))
        }
    }

    private fun buildNavDrawer(): View {
        val scroll = ScrollView(context).apply {
            background = FlashbackTheaterChrome.sidebarBackground()
            isFillViewport = false
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // Tight rail: text + modest pad only (no fixed-width stretch).
            setPadding(dp(12), dp(16), dp(12), dp(16))
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        col.addView(
            ImageView(context).apply {
                setImageResource(com.relay.client.R.drawable.fb_logo_mark)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    dp(132),
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(8) }
                contentDescription = "Flashback Repository"
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            },
        )
        for (item in FlashbackSiteContent.drawerItems(context)) {
            if (item.id == "lobby-music") {
                col.addView(lobbyMusicControls())
                continue
            }
            col.addView(
                TextView(context).apply {
                    text = item.title
                    setTextColor(cream)
                    textSize = 15f
                    setPadding(dp(4), dp(6), dp(4), dp(6))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                    setOnClickListener { onDrawerItem(item) }
                    FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, item.title)
                    if (item.id == "theme") tag = "fb_drawer_theme"
                },
            )
        }
        FlashbackFocus.keepFocusedChildVisible(scroll)
        scroll.addView(col)
        return scroll
    }

    private fun onDrawerItem(item: FlashbackSiteContent.NavItem) {
        if (!wideLayout) drawerLayout?.closeDrawer(GravityCompat.START)
        when (val action = item.action) {
            is FlashbackSiteContent.NavAction.Library -> {
                selected = null
                showLibrary()
            }
            is FlashbackSiteContent.NavAction.Markdown ->
                showMarkdownDoc(action.title, action.path)
            is FlashbackSiteContent.NavAction.PlaybackLab -> showPlaybackLab()
            is FlashbackSiteContent.NavAction.SeedingManage -> showSeedingManage()
            is FlashbackSiteContent.NavAction.Board -> showBugReportForm()
            is FlashbackSiteContent.NavAction.Chat -> showChat(null)
            is FlashbackSiteContent.NavAction.CheckUpdates -> maybeCheckForUpdates(silent = false)
            is FlashbackSiteContent.NavAction.CycleTheaterTheme -> cycleTheaterTheme()
            is FlashbackSiteContent.NavAction.LobbyMusic -> Unit
        }
    }

    /** Playlist dropdown and volume slider. Stays in the drawer; does not cycle modes. */
    private fun lobbyMusicControls(): LinearLayout {
        ensureLobbyAudio()
        val modes = FlashbackLobbyPrefs.PLAYLISTS
        val labels = modes.map { FlashbackLobbyPrefs.playlistLabel(it) }
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "fb_drawer_lobby_music"
            setPadding(dp(4), dp(6), dp(4), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addView(
                TextView(context).apply {
                    text = "Music"
                    setTextColor(creamMuted)
                    textSize = 12f
                },
            )
            val todayLine = TextView(context).apply {
                tag = "fb_lobby_today"
                setTextColor(creamMuted)
                textSize = 12f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(4), 0, 0)
            }
            val nowPlaying = TextView(context).apply {
                tag = "fb_somafm_now"
                setTextColor(creamMuted)
                textSize = 12f
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2), 0, 0)
            }
            fun syncCaption(mode: String) {
                val selected = FlashbackLobbyPrefs.normalize(mode)
                val resolved = FlashbackLobbyPrefs.resolve(selected)
                if (selected == FlashbackLobbyPrefs.MODE_DEFAULT && resolved != null) {
                    todayLine.visibility = View.VISIBLE
                    todayLine.text = "Today: ${resolved.label}"
                } else {
                    todayLine.visibility = View.GONE
                    todayLine.text = ""
                }
                val radioId = resolved?.takeIf { it.kind == FlashbackLobbyPrefs.Kind.RADIO }?.id
                if (radioId != null) {
                    nowPlaying.visibility = View.VISIBLE
                    refreshSomaNowPlaying(nowPlaying, radioId)
                } else {
                    nowPlaying.tag = null
                    nowPlaying.visibility = View.GONE
                    nowPlaying.text = ""
                }
            }
            addView(
                creamSpinner(
                    labels = labels.toMutableList(),
                    widthDp = 220,
                    description = "Lobby playlist",
                ).apply {
                    val current = modes.indexOf(FlashbackLobbyPrefs.mode(context)).let {
                        if (it < 0) 0 else it
                    }
                    setSelection(current, false)
                    onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                        override fun onItemSelected(
                            parent: AdapterView<*>?,
                            view: View?,
                            position: Int,
                            id: Long,
                        ) {
                            (view as? TextView)?.setTextColor(cream)
                            val next = modes.getOrElse(position) { FlashbackLobbyPrefs.MODE_OFF }
                            syncCaption(next)
                            if (next == FlashbackLobbyPrefs.mode(context)) return
                            ensureLobbyAudio()
                            lobbyAudio?.setMode(next)
                        }

                        override fun onNothingSelected(parent: AdapterView<*>?) {}
                    }
                },
            )
            addView(todayLine)
            addView(nowPlaying)
            syncCaption(FlashbackLobbyPrefs.mode(context))
            val poll = object : Runnable {
                override fun run() {
                    if (!isAttachedToWindow) return
                    val mode = FlashbackLobbyPrefs.mode(context)
                    syncCaption(mode)
                    if (mode == FlashbackLobbyPrefs.MODE_DEFAULT) {
                        lobbyAudio?.refresh()
                    }
                    postDelayed(this, 45_000)
                }
            }
            addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    post(poll)
                }

                override fun onViewDetachedFromWindow(v: View) {
                    removeCallbacks(poll)
                }
            })
            addView(
                TextView(context).apply {
                    text = "Volume"
                    setTextColor(creamMuted)
                    textSize = 12f
                    setPadding(0, dp(6), 0, 0)
                },
            )
            addView(
                SeekBar(context).apply {
                    max = 100
                    progress = (FlashbackLobbyPrefs.volume(context) * 100f).toInt()
                        .coerceIn(0, 100)
                    contentDescription = "Lobby volume"
                    isFocusable = true
                    isFocusableInTouchMode = true
                    layoutParams = LinearLayout.LayoutParams(
                        dp(220),
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                    FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, "Lobby volume")
                    // DPAD left/right adjust volume on TV (SeekBar ignores those by default).
                    setOnKeyListener { _, keyCode, event ->
                        if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                        val step = 5
                        when (keyCode) {
                            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MINUS -> {
                                progress = (progress - step).coerceAtLeast(0)
                                ensureLobbyAudio()
                                lobbyAudio?.setVolume(progress / 100f)
                                true
                            }
                            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PLUS -> {
                                progress = (progress + step).coerceAtMost(max)
                                ensureLobbyAudio()
                                lobbyAudio?.setVolume(progress / 100f)
                                true
                            }
                            else -> false
                        }
                    }
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(
                            seekBar: SeekBar?,
                            progress: Int,
                            fromUser: Boolean,
                        ) {
                            if (!fromUser) return
                            ensureLobbyAudio()
                            lobbyAudio?.setVolume(progress / 100f)
                        }

                        override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                        override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                    })
                },
            )
        }
    }

    private fun creamSpinner(
        labels: MutableList<String>,
        widthDp: Int,
        description: String,
    ): Spinner {
        return Spinner(context).apply {
            adapter = object : ArrayAdapter<String>(
                context,
                android.R.layout.simple_spinner_item,
                labels,
            ) {
                private fun styleRow(view: View?, dropdown: Boolean): View {
                    val tv = (view as? TextView) ?: TextView(context).apply {
                        setPadding(dp(12), dp(10), dp(12), dp(10))
                    }
                    tv.textSize = if (dropdown) 16f else 15f
                    tv.setTextColor(cream)
                    tv.setBackgroundColor(if (dropdown) drawerBg else Color.TRANSPARENT)
                    tv.maxLines = 1
                    tv.ellipsize = TextUtils.TruncateAt.END
                    return tv
                }

                override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                    val tv = styleRow(convertView, dropdown = false) as TextView
                    tv.text = getItem(position)
                    return tv
                }

                override fun getDropDownView(
                    position: Int,
                    convertView: View?,
                    parent: ViewGroup,
                ): View {
                    val tv = styleRow(convertView, dropdown = true) as TextView
                    tv.text = getItem(position)
                    return tv
                }
            }
            setPopupBackgroundDrawable(android.graphics.drawable.ColorDrawable(drawerBg))
            contentDescription = description
            layoutParams = LinearLayout.LayoutParams(
                dp(widthDp),
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, description)
        }
    }

    private fun refreshSomaNowPlaying(label: TextView, stationId: String) {
        val id = FlashbackLobbyPrefs.normalizeStation(stationId)
        label.tag = id
        Thread {
            val line = SomaFm.fetchNowPlaying(id)
            main.post {
                if (!label.isAttachedToWindow) return@post
                if (label.tag != id) return@post
                if (!line.isNullOrBlank()) label.text = line
            }
        }.start()
    }

    private fun cycleTheaterTheme() {
        val next = FlashbackTheaterPrefs.cycle(context)
        FlashbackTheaterChrome.applyTheme(theatreBackdrop, next)
        refreshDrawerThemeLabel()
        Toast.makeText(
            context,
            "Theater theme: ${FlashbackTheaterPrefs.label(next)}",
            Toast.LENGTH_SHORT,
        ).show()
    }

    private fun refreshDrawerThemeLabel() {
        val label = "Theme: ${FlashbackTheaterPrefs.label(FlashbackTheaterPrefs.theme(context))}"
        fun walk(v: View) {
            if (v.tag == "fb_drawer_theme" && v is TextView) {
                v.text = label
                return
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
        }
        walk(drawerPanel)
    }

    /** Open native IRC chat (notification deep-link / menu). */
    fun openChat(channel: String?) {
        showChat(channel)
    }

    /** Notification tray / deep-link → Downloads & seeding manage panel. */
    fun openSeedingManage() {
        showSeedingManage()
    }

    private val brandSlogan = "Reaffirming our First Amendment one Movie at a time"

    /** Floating menu control — stays put while the page header scrolls away. */
    private fun menuNavChip(): TextView {
        return if (wideLayout) {
            val open = sidebarOpen
            TextView(context).apply {
                text = if (open) "⟨ Menu" else "☰ Menu"
                setTextColor(gold)
                textSize = 15f
                setPadding(dp(12), dp(10), dp(14), dp(10))
                setBackgroundColor(Color.parseColor("#E01a0a0c"))
                elevation = dp(6).toFloat()
                setOnClickListener { toggleSidebar() }
                FlashbackFocus.decorate(
                    this,
                    FlashbackFocus.Style.CHIP,
                    if (open) "Hide menu" else "Show menu",
                )
            }
        } else {
            TextView(context).apply {
                text = "☰"
                setTextColor(gold)
                textSize = 22f
                setPadding(dp(12), dp(10), dp(14), dp(10))
                setBackgroundColor(Color.parseColor("#E01a0a0c"))
                elevation = dp(6).toFloat()
                setOnClickListener { openDrawer() }
                FlashbackFocus.decorate(this, FlashbackFocus.Style.CHIP, "Open menu")
            }
        }
    }

    private fun attachFloatingMenu(host: FrameLayout) {
        // Widescreen already has the docked sidebar. A second Menu chip sits on Now Showing.
        if (!navChromeEnabled || wideLayout) return
        host.addView(
            menuNavChip(),
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START,
            ).apply {
                topMargin = dp(8)
                marginStart = dp(8)
            },
        )
    }

    /**
     * Scrollable page chrome: movie title + slogan, or a simple page name
     * (Settings / Chat / …). Replaces the old fixed topBar brand block.
     */
    private fun pageBrandHeader(title: String, subtitle: String? = brandSlogan): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            // Phones keep a floating menu chip on the start edge.
            val startPad = if (wideLayout) dp(12) else dp(52)
            setPadding(startPad, dp(10), dp(12), dp(14))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            addView(
                TextView(context).apply {
                    text = title
                    setTextColor(gold)
                    textSize = 20f
                    typeface = Typeface.SERIF
                    maxLines = 3
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    )
                },
            )
            if (!subtitle.isNullOrBlank()) {
                addView(
                    TextView(context).apply {
                        text = subtitle
                        setTextColor(creamMuted)
                        textSize = 12f
                        maxLines = 3
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        gravity = Gravity.CENTER_HORIZONTAL
                        setPadding(0, dp(4), 0, 0)
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                        )
                    },
                )
            }
        }
    }

    private fun projectRow(p: FlashbackProject): View {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(10), dp(8), dp(10))
            // Whole row is one tap / D-pad target — children must not steal clicks
            // (Markwon linkify installs a MovementMethod that eats blurb taps).
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setOnClickListener { showTitle(p) }
            FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, p.title)
            addView(
                TextView(context).apply {
                    text = p.title
                    setTextColor(gold)
                    textSize = 17f
                    typeface = Typeface.SERIF
                    isClickable = false
                    isFocusable = false
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                },
            )
            if (p.blurb.isNotBlank()) {
                addView(
                    RelayMarkdownView(context).apply {
                        setMarkdown(p.blurb)
                        maxLines = 3
                        setPadding(0, dp(2), 0, 0)
                        movementMethod = null
                        linksClickable = false
                        isClickable = false
                        isFocusable = false
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                )
            }
            val stats = p.statsLine()
            if (stats.isNotBlank()) {
                addView(
                    TextView(context).apply {
                        text = stats
                        setTextColor(creamMuted)
                        textSize = 12f
                        setPadding(0, dp(4), 0, 0)
                        isClickable = false
                        isFocusable = false
                        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    },
                )
            }
        }
    }

    /**
     * Blurb + full project README + stats/changes (async). Shown below the poster on phones,
     * or in the scrolling column beside the poster on widescreen (web carousel layout).
     */
    private fun titleNotesBlock(p: FlashbackProject): LinearLayout {
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }
        if (p.blurb.isNotBlank()) {
            wrap.addView(
                RelayMarkdownView(context).apply {
                    setMarkdown(p.blurb)
                    setPadding(0, 0, 0, dp(10))
                },
            )
        }
        wrap.addView(sectionTitle("Notes"))
        val readmeView = RelayMarkdownView(context).apply {
            setPadding(0, 0, 0, dp(8))
            setMarkdown("_Loading notes…_")
        }
        wrap.addView(readmeView)
        val stats = p.statsLine()
        val meta = RelayMarkdownView(context).apply {
            textSize = 12f
            bodyColor = creamMuted
            setPadding(0, dp(8), 0, dp(4))
            if (stats.isNotBlank()) {
                setMarkdown("**Stats** — $stats")
            }
        }
        wrap.addView(meta)
        Thread {
            val readme = FlashbackCatalog.fetchText(origin, "${p.path}/README.md")
            val body = readmeBodyForNotes(readme)
            val changes = FlashbackCatalog.changesBriefFromReadme(readme)
            main.post {
                if (body.isNotBlank()) {
                    readmeView.setMarkdown(body)
                } else {
                    readmeView.setMarkdown("_No README notes for this title._")
                }
                val md = buildString {
                    if (stats.isNotBlank()) append("**Stats** — $stats")
                    if (changes.isNotBlank()) {
                        if (isNotEmpty()) append("\n\n")
                        append("**Changes**\n")
                        append(changes)
                    }
                }
                if (md.isNotBlank()) meta.setMarkdown(md)
            }
        }.start()
        return wrap
    }

    /** Drop a leading H1 that duplicates the page title; keep the rest of the README. */
    private fun readmeBodyForNotes(readme: String?): String {
        if (readme.isNullOrBlank()) return ""
        val lines = readme.replace("\r\n", "\n").lines().toMutableList()
        while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
        if (lines.isNotEmpty() && lines.first().trimStart().startsWith("# ")) {
            lines.removeAt(0)
            while (lines.isNotEmpty() && lines.first().isBlank()) lines.removeAt(0)
        }
        return lines.joinToString("\n").trim()
    }

    private fun titlePosterView(
        p: FlashbackProject,
        posterUrl: String,
        width: Int,
        height: Int,
    ): ImageView {
        return ImageView(context).apply {
            layoutParams = LinearLayout.LayoutParams(width, height)
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.parseColor("#2a1018"))
            contentDescription = "View poster for ${p.title}"
            isClickable = true
            isFocusable = true
            FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, "View poster")
            setOnClickListener {
                RelayGalleryStore.openLightbox(context, posterUrl, p.title)
            }
            loadPoster(this, posterUrl)
        }
    }

    /**
     * Widescreen details: poster left, scrolling header + notes + watch on the right.
     * Menu chip floats; brand header scrolls away with the side column.
     */
    private fun wrapTitleWide(
        pageTitle: String,
        pageSubtitle: String?,
        poster: View,
        sideColumn: LinearLayout,
        preferredFocus: View?,
    ) {
        sideColumn.addView(pageBrandHeader(pageTitle, pageSubtitle), 0)
        val sideScroll = ScrollView(context).apply {
            isFillViewport = true
            FlashbackFocus.keepFocusedChildVisible(this)
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            addView(sideColumn)
        }
        val stage = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(18), dp(8), dp(18), dp(12))
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT,
            )
            addView(poster)
            addView(sideScroll)
        }
        val root = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT,
            )
            background = FlashbackTheaterChrome.contentScrim()
            addView(stage)
            attachFloatingMenu(this)
        }
        contentHost.addView(root)
        FlashbackFocus.seedFocus(preferredFocus)
    }

    private fun showTitle(p: FlashbackProject) {
        selected = p
        clear()
        currentScreen = "title"
        activity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        exitImmersive()

        val movieAck = FlashbackOwnership.hasAck(context, FlashbackOwnership.movieKey(p.slug))
        // Stream ladder only for Now showing (bytes on this server). Others: IPFS download.
        val onServer =
            p.isShowing || nowShowingSlugs.any { it.equals(p.slug, ignoreCase = true) }
        val ladder =
            if (onServer) FlashbackStreamLadder.options(p, origin) else emptyList()
        val hevc = HevcCapability.probe()
        val preferredIdx = FlashbackStreamLadder.preferredIndex(
            ladder,
            maxHevcHeight = hevc.maxHeight,
            masterHeight = p.height,
        )
        val preferred = ladder.getOrNull(preferredIdx)

        val notes = titleNotesBlock(p)

        // Confirm / Ways share one slot so OK does not rebuild the page (which reset ScrollView to top).
        val watchSlot = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        var seed: View? = null
        fun revealWays(focusFirst: Boolean): View? {
            watchSlot.removeAllViews()
            val first =
                fillWaysToWatch(
                    host = watchSlot,
                    p = p,
                    ladder = ladder,
                    preferredIdx = preferredIdx,
                    preferred = preferred,
                    hevc = hevc,
                )
            if (focusFirst && first != null) {
                // Focus the new controls without recreating the ScrollView (keeps scrollY).
                first.post { first.requestFocus() }
            }
            return first
        }

        if (!movieAck) {
            watchSlot.addView(sectionTitle("CONFIRM"))
            watchSlot.addView(
                body(
                    "I confirm I own a legal copy of ${p.originalTitle.ifBlank { p.title }} before I play its edit.",
                ),
            )
            watchSlot.addView(
                body(
                    "Same house rule fanedit communities have used for years: the edit is for people who already have the movie.",
                ),
            )
            val affirm = primaryButton("OK — I confirm") {
                FlashbackHits.acknowledgeTitle(context, origin, p.slug)
                revealWays(focusFirst = true)
            }
            watchSlot.addView(affirm)
            seed = affirm
            watchSlot.addView(
                linkRow(
                    "Ownership policy" to { showMarkdownDoc("Ownership policy", "content/legal.md") },
                    "Terms" to { showMarkdownDoc("Terms", "content/terms.md") },
                ),
            )
        } else {
            seed = revealWays(focusFirst = false)
        }

        val posterUrl = p.posterUrl(origin)
        val hasPoster = !posterUrl.isNullOrBlank()
        val pageTitle = p.title
        val pageSub = brandSlogan

        if (useWideTitleStage() && hasPoster) {
            // Carousel-style: poster fills stage height | scrolling header + notes + watch.
            // Stage padding is top 8 / bottom 12 (see wrapTitleWide).
            val stagePadV = dp(8) + dp(12)
            val posterH =
                (resources.displayMetrics.heightPixels - stagePadV).coerceAtLeast(dp(200))
            val posterW = (posterH * 2f / 3f).toInt()
            val poster = titlePosterView(p, posterUrl!!, posterW, posterH).apply {
                layoutParams = LinearLayout.LayoutParams(
                    posterW,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                ).apply { marginEnd = dp(16) }
            }
            val side = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                )
                setPadding(0, 0, dp(4), dp(24))
                addView(notes)
                addView(watchSlot)
            }
            wrapTitleWide(pageTitle, pageSub, poster, side, seed)
        } else {
            // Phone portrait: scrollable header, full-width poster, notes, watch.
            val col = column()
            if (hasPoster) {
                val articleW = resources.displayMetrics.widthPixels - dp(36)
                val posterH = (articleW * 3f / 2f).toInt()
                val poster = titlePosterView(
                    p,
                    posterUrl!!,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    posterH,
                ).apply {
                    (layoutParams as LinearLayout.LayoutParams).bottomMargin = dp(14)
                }
                col.addView(poster)
            }
            col.addView(notes)
            col.addView(watchSlot)
            wrapScroll(col, seed, pageTitle, pageSub)
        }
    }

    /**
     * Ways to watch panel into [host]. Returns the preferred focus seed (Play or Request).
     */
    private fun fillWaysToWatch(
        host: LinearLayout,
        p: FlashbackProject,
        ladder: List<FlashbackStreamLadder.Option>,
        preferredIdx: Int,
        preferred: FlashbackStreamLadder.Option?,
        hevc: HevcCapability.Report,
    ): View? {
        val catalogShowing =
            p.isShowing || nowShowingSlugs.any { it.equals(p.slug, ignoreCase = true) }
        val keepCid = (preferred?.cid ?: "").ifBlank { p.ipfsCid }.trim()
        val inCatalog = keepCid.length >= 8
        val streamUrl = preferred?.url.orEmpty()
        val hasStreamUrl = catalogShowing && streamUrl.isNotEmpty()
        var seed: View? = null

        host.addView(sectionTitle("Ways to watch"))
        host.addView(
            body("Stream when this server has the file (Now showing), download via IPFS when catalogued, or request Drive links."),
        )

        host.addView(sectionTitle("1. Stream it now"))
        host.addView(
            body("Only for Now showing titles — those files are uploaded on this server."),
        )
        if (preferred != null &&
            !hevc.canDecodeHeight(p.height) &&
            ladder.any { it.kind != FlashbackStreamLadder.Kind.MASTER }
        ) {
            host.addView(
                body(
                    "This device’s HEVC decode tops out below the 4K master — " +
                        "Play uses ${preferred.label} when streaming is available.",
                ),
            )
        }

        val streamControls = ArrayList<View>()
        val streamStatus = body(
            when {
                catalogShowing && hasStreamUrl -> "Ready on this server (Now showing)."
                catalogShowing -> "No stream URL for this title yet."
                else ->
                    "Not on this server (not Now showing). Use Download via IPFS or Request Drive links."
            },
        )
        var streamReady = catalogShowing && hasStreamUrl

        fun applyStreamEnabled(on: Boolean) {
            streamReady = on
            for (v in streamControls) {
                setActionEnabled(v, on)
            }
        }

        if (preferred != null && catalogShowing) {
            val play = primaryButton("Play · ${preferred.label}") {
                if (!streamReady) {
                    Toast.makeText(
                        context,
                        "Not ready to stream on this server yet.",
                        Toast.LENGTH_SHORT,
                    ).show()
                    return@primaryButton
                }
                showTheater(p, ladder, preferredIdx)
            }
            host.addView(play)
            streamControls.add(play)
            seed = play
            if (ladder.size > 1) {
                host.addView(
                    body("Default quality is picked for this TV/phone. Other rungs stay available to try."),
                )
                for ((idx, opt) in ladder.withIndex()) {
                    val mark = if (idx == preferredIdx) "★ " else ""
                    val q = secondaryButton("$mark${opt.label}") {
                        if (!streamReady) {
                            Toast.makeText(
                                context,
                                "Not ready to stream on this server yet.",
                                Toast.LENGTH_SHORT,
                            ).show()
                            return@secondaryButton
                        }
                        showTheater(p, ladder, idx)
                    }
                    host.addView(q)
                    streamControls.add(q)
                }
            }
            val openBrowser = secondaryButton("Open in browser") {
                if (!streamReady) return@secondaryButton
                if (!ExternalMediaIntents.openInBrowser(context, preferred.url)) {
                    Toast.makeText(context, "No browser found", Toast.LENGTH_SHORT).show()
                }
            }
            host.addView(openBrowser)
            streamControls.add(openBrowser)
            val openExternal = secondaryButton("Open in external player") {
                if (!streamReady) return@secondaryButton
                val playUrl =
                    if (keepCid.isNotEmpty() && IpfsSession.isReady()) {
                        IpfsSession.gatewayUrl(keepCid)
                    } else {
                        preferred.url
                    }
                if (!ExternalMediaIntents.open(context, playUrl)) {
                    Toast.makeText(context, PlaybackErrors.shortNoHandlerToast(), Toast.LENGTH_SHORT).show()
                }
            }
            host.addView(openExternal)
            streamControls.add(openExternal)
        }
        host.addView(streamStatus)
        applyStreamEnabled(streamReady)

        host.addView(sectionTitle("2. Download the file"))
        host.addView(
            body("Needs an IPFS CID in the catalog. Save via on-device Kubo when possible."),
        )
        val dlStatus = body(
            if (inCatalog) {
                "Ready to download via IPFS."
            } else {
                "This title is not in the IPFS catalog yet."
            },
        )
        val downloadControls = ArrayList<View>()

        fun applyDownloadEnabled(on: Boolean) {
            for (v in downloadControls) {
                setActionEnabled(v, on)
            }
        }

        if (inCatalog) {
            host.addView(
                body(
                    "Seed / keep pins this title in the on-device Kubo node (Bitswap). " +
                        "When checked, Flashback shares it on the network. " +
                        "Play can stream from the local gateway while blocks download.",
                ),
            )
            val store = IpfsOfflineStore(context)
            val keepBox =
                CheckBox(context).apply {
                    text = "Seed / keep offline"
                    isChecked = store.isKept(keepCid) && store.seedingEnabled()
                    setTextColor(cream)
                    textSize = 15f
                    FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, text.toString())
                    setOnCheckedChangeListener { _, checked ->
                        if (!isEnabled) return@setOnCheckedChangeListener
                        isEnabled = false
                        Thread {
                            val ok =
                                try {
                                    if (checked) {
                                        store.setSeedingEnabled(true)
                                        IpfsNetworkState.beginPinJob()
                                        IpfsNetworkState.reconcile(context)
                                        try {
                                            if (!IpfsSession.ensureStartedAndReady(context, 120_000L)) {
                                                false
                                            } else {
                                                IpfsSession.ensureFetching(keepCid)
                                                val pinned = IpfsSession.pinAdd(keepCid)
                                                if (pinned) {
                                                    store.keep(keepCid, p.title, p.slug)
                                                }
                                                pinned
                                            }
                                        } finally {
                                            IpfsNetworkState.endPinJob()
                                            IpfsNetworkState.reconcile(context)
                                        }
                                    } else {
                                        if (IpfsSession.isReady() ||
                                            IpfsSession.ensureStartedAndReady(context, 60_000L)
                                        ) {
                                            IpfsSession.pinRm(keepCid)
                                            IpfsSession.repoGc()
                                        }
                                        store.remove(keepCid)
                                        IpfsNetworkState.reconcile(context)
                                        true
                                    }
                                } catch (_: Exception) {
                                    IpfsNetworkState.reconcile(context)
                                    false
                                }
                            main.post {
                                isEnabled = true
                                if (!ok) {
                                    isChecked = store.isKept(keepCid) && store.seedingEnabled()
                                    Toast.makeText(
                                        context,
                                        IpfsSession.lastError().ifBlank { "IPFS seed failed" },
                                        Toast.LENGTH_LONG,
                                    ).show()
                                } else {
                                    Toast.makeText(
                                        context,
                                        if (checked) "Seeding offline (pinned)" else "Seed removed",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            }
                        }.start()
                    }
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { topMargin = dp(4); bottomMargin = dp(8) }
                }
            host.addView(keepBox)
            downloadControls.add(keepBox)

            val saveBtn = secondaryButton("Save offline file") {
                Toast.makeText(
                    context,
                    "Starting IPFS… saving via local gateway",
                    Toast.LENGTH_SHORT,
                ).show()
                Thread {
                    val ready = IpfsSession.ensureStartedAndReady(context, 120_000L)
                    val src =
                        if (ready) {
                            IpfsSession.ensureFetching(keepCid)
                            IpfsSession.gatewayUrl(keepCid)
                        } else {
                            streamUrl.ifBlank { "$origin/ipfs/$keepCid" }
                        }
                    val dest = MovieDownloadService.fileFor(context, src)
                    main.post {
                        if (java.io.File(dest.path + ".done").isFile) {
                            Toast.makeText(
                                context,
                                "Already saved — play in-app or Open in external player",
                                Toast.LENGTH_LONG,
                            ).show()
                            return@post
                        }
                        val intent = android.content.Intent(context, MovieDownloadService::class.java)
                            .putExtra(MovieDownloadService.EXTRA_URL, src)
                        try {
                            if (android.os.Build.VERSION.SDK_INT >= 26) {
                                context.startForegroundService(intent)
                            } else {
                                context.startService(intent)
                            }
                            Toast.makeText(
                                context,
                                if (ready) {
                                    "Saving offline from local IPFS gateway…"
                                } else {
                                    "IPFS unavailable — saving via site HTTPS…"
                                },
                                Toast.LENGTH_LONG,
                            ).show()
                        } catch (e: Exception) {
                            Toast.makeText(
                                context,
                                "Save failed: ${e.message ?: "unknown"}",
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                    }
                }.start()
            }
            host.addView(saveBtn)
            downloadControls.add(saveBtn)
        }
        host.addView(dlStatus)
        applyDownloadEnabled(inCatalog)

        host.addView(sectionTitle("3. Get links by email"))
        host.addView(
            body("Send the request email — the automatic reply includes the shared Drive library."),
        )
        val requestDrive = secondaryButton("Request Drive links") {
            val url = origin.trim().trimEnd('/') + "/request"
            if (!ExternalMediaIntents.openInBrowser(context, url)) {
                Toast.makeText(context, "No browser found", Toast.LENGTH_SHORT).show()
            }
        }
        host.addView(requestDrive)
        if (seed == null) seed = requestDrive

        host.addView(
            secondaryButton("Get VLC") {
                if (!ExternalMediaIntents.openVlcPlayStore(context)) {
                    Toast.makeText(context, "Could not open Play Store", Toast.LENGTH_SHORT).show()
                }
            },
        )
        return seed
    }

    /**
     * Full-bleed landscape theater — player fills the window; chrome is overlay only.
     * Edge chrome (Back / External / CC) shows and hides with the Media3 controller.
     * Playback errors use [PlaybackErrors] card inside [RelayVideoPlayerView] (not Toast).
     */
    private fun showTheater(
        p: FlashbackProject,
        ladder: List<FlashbackStreamLadder.Option> = FlashbackStreamLadder.options(p, origin),
        startIndex: Int = 0,
    ) {
        clear()
        inTheater = true
        syncLobbyTheater()
        selected = p
        currentScreen = "theater"
        theatreBackdrop.visibility = View.GONE
        setDrawerEnabled(false)
        // Lock landscape before attaching the player so the first bind is not torn down mid-prepare.
        activity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        enterImmersive()

        var ladderIndex = startIndex.coerceIn(0, (ladder.size - 1).coerceAtLeast(0))
        fun currentOption(): FlashbackStreamLadder.Option? = ladder.getOrNull(ladderIndex)
        fun catalogStream(): String = currentOption()?.url.orEmpty()
        if (catalogStream().isEmpty()) return

        val root = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT,
            )
            setBackgroundColor(Color.BLACK)
        }

        val ipfsStatus = TextView(context).apply {
            text = "IPFS…"
            setTextColor(creamMuted)
            textSize = 12f
            setPadding(dp(12), dp(8), dp(12), dp(8))
            setBackgroundColor(Color.parseColor("#CC1a0a0c"))
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM,
            )
            visibility = View.GONE
        }

        val player = RelayVideoPlayerView(context).apply {
            id = View.generateViewId()
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            onPlaybackFailed = { line -> lastPlaybackError = line }
            onRequestFallbackStream = { _ ->
                val next = FlashbackStreamLadder.nextIndex(ladder, ladderIndex)
                if (next < 0) {
                    null
                } else {
                    ladderIndex = next
                    Toast.makeText(
                        context,
                        "Switching to ${ladder[next].label}…",
                        Toast.LENGTH_SHORT,
                    ).show()
                    // Fallback also goes through local IPFS when CID present.
                    FlashbackStreamLadder.resolveLocalPlayUrl(ladder[next])
                        ?: ladder[next].url.takeIf { ladder[next].cid.isBlank() }
                }
            }
        }
        playerView = player
        root.addView(player)
        root.addView(ipfsStatus)

        // Edge chrome only (wrap_content) so empty screen areas still reach PlayerView taps.
        // Visibility mirrors the Media3 controller — not permanently over the picture.
        val chromeViews = ArrayList<View>(3)

        val back = TextView(context).apply {
            text = "← Back"
            setTextColor(gold)
            textSize = 14f
            setPadding(dp(10), dp(6), dp(10), dp(6))
            includeFontPadding = false
            setOnClickListener { leaveTheater() }
            FlashbackFocus.decorate(this, FlashbackFocus.Style.CHIP, "Back to title")
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.START,
            ).apply {
                topMargin = dp(8)
                marginStart = dp(8)
            }
            id = View.generateViewId()
        }
        chromeViews.add(back)
        root.addView(back)

        val topEnd = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.END,
            ).apply {
                topMargin = dp(8)
                marginEnd = dp(8)
            }
        }
        fun endChip(label: String, desc: String, onClick: () -> Unit): TextView =
            TextView(context).apply {
                text = label
                setTextColor(cream)
                textSize = 13f
                setPadding(dp(10), dp(6), dp(10), dp(6))
                includeFontPadding = false
                setOnClickListener { onClick() }
                FlashbackFocus.decorate(this, FlashbackFocus.Style.CHIP, desc)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { marginStart = dp(8) }
                id = View.generateViewId()
            }
        // Sidecar list and/or muxed Matroska text tracks (masters often ship ASS/SRT in-MKV).
        val hasSidecarSubs = try {
            org.json.JSONArray(p.subtitlesJson).length() > 0
        } catch (_: Exception) {
            false
        }
        val streamLooksMkv = listOf(
            p.media,
            p.streamHttps,
            p.streamHttpsWeb,
            p.streamHttpsMobile,
        ).any { FlashbackSubtitles.looksLikeMatroska(it) }
        val hasSubs = hasSidecarSubs || streamLooksMkv
        val ccChip = if (hasSubs) {
            endChip("CC", "Subtitles") {
                player.showController()
                player.showSubtitlePicker()
            }.also { topEnd.addView(it) }
        } else {
            null
        }
        val browserChip = endChip("Browser", "Open stream in browser") {
            val url = catalogStream().ifBlank {
                FlashbackStreamLadder.resolveLocalPlayUrl(currentOption()!!) ?: ""
            }
            if (url.isBlank() || !ExternalMediaIntents.openInBrowser(context, url)) {
                Toast.makeText(context, "No browser found", Toast.LENGTH_SHORT).show()
            }
        }
        topEnd.addView(browserChip)
        val externalChip = endChip("External", "Open in external player") {
            val url =
                FlashbackStreamLadder.resolveLocalPlayUrl(currentOption()!!)
                    ?: catalogStream()
            if (!ExternalMediaIntents.open(context, url)) {
                Toast.makeText(context, PlaybackErrors.shortNoHandlerToast(), Toast.LENGTH_SHORT).show()
            }
        }
        topEnd.addView(externalChip)
        val saveChip = endChip("Save offline", "Save offline") {
            player.promptSaveOffline()
        }
        topEnd.addView(saveChip)
        chromeViews.add(topEnd)
        root.addView(topEnd)

        // D-pad: Back ← → player ← → CC / Browser / External / Save offline
        back.nextFocusRightId = player.id
        player.nextFocusLeftId = back.id
        player.nextFocusUpId = back.id
        if (ccChip != null) {
            ccChip.nextFocusLeftId = player.id
            browserChip.nextFocusLeftId = ccChip.id
            externalChip.nextFocusLeftId = browserChip.id
            player.nextFocusRightId = ccChip.id
        } else {
            browserChip.nextFocusLeftId = player.id
            externalChip.nextFocusLeftId = browserChip.id
            player.nextFocusRightId = browserChip.id
        }
        externalChip.nextFocusRightId = saveChip.id
        saveChip.nextFocusLeftId = externalChip.id

        // Save offline rides the same show/hide cycle as Back / CC / Browser / External.
        player.onControllerVisibilityChanged = { visible ->
            val v = if (visible) View.VISIBLE else View.GONE
            for (chip in chromeViews) chip.visibility = v
        }

        contentHost.addView(root)
        // Bind after Kubo is ready (when CID present) so Ranges hit the local gateway.
        player.post {
            if (player.released) return@post
            val opt = currentOption() ?: return@post
            val cid = opt.cid.trim()
            if (cid.isEmpty()) {
                player.bindSrc(opt.url, autoPlay = true, subtitlesJson = p.subtitlesJson)
                player.requestPlayerFocus()
                return@post
            }
            ipfsStatus.visibility = View.VISIBLE
            ipfsStatus.text = "Starting IPFS (${IpfsSession.abiLabel()})…"
            IpfsNetworkState.setPlaybackHold(true)
            IpfsNetworkState.reconcile(context)
            Thread {
                val ready = IpfsSession.ensureStartedAndReady(context, 120_000L)
                if (!ready) {
                    IpfsNetworkState.setPlaybackHold(false)
                    IpfsNetworkState.reconcile(context)
                    main.post {
                        ipfsStatus.text =
                            "IPFS unavailable: ${IpfsSession.lastError().ifBlank { "node failed" }}"
                        lastPlaybackError = ipfsStatus.text.toString()
                        player.showSimulatedError(PlaybackErrors.Kind.NETWORK)
                    }
                    return@Thread
                }
                IpfsSession.ensureFetching(cid)
                val local = FlashbackStreamLadder.resolveLocalPlayUrl(opt)
                main.post {
                    if (player.released) {
                        IpfsNetworkState.setPlaybackHold(false)
                        IpfsNetworkState.reconcile(context)
                        return@post
                    }
                    if (local.isNullOrBlank()) {
                        ipfsStatus.text = "IPFS ready but play URL missing"
                        player.showSimulatedError(PlaybackErrors.Kind.NETWORK)
                        return@post
                    }
                    ipfsStatus.text =
                        "IPFS ${IpfsSession.abiMode()} · peers ${IpfsSession.peerCount()} · streaming via localhost"
                    ipfsStatus.postDelayed({
                        if (ipfsStatus.parent != null) ipfsStatus.visibility = View.GONE
                    }, 8_000)
                    player.bindSrc(local, autoPlay = true, subtitlesJson = p.subtitlesJson)
                    player.requestPlayerFocus()
                    // Refresh peer count while watching.
                    main.postDelayed({ IpfsSession.refreshPeersAsync() }, 5_000)
                }
            }.start()
        }
    }

    /**
     * Quick controls from the IPFS / download notification: pause all seeding,
     * re-enable seeds, cancel file downloads.
     */
    private fun showSeedingManage() {
        clear()
        currentScreen = "seeding"
        activity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        setDrawerEnabled(true)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(28))
        }
        col.addView(
            body(
                "Tray notification appears only while seeding kept titles or an active download. " +
                    "Tap the notification anytime to return here.",
            ),
        )
        val store = IpfsOfflineStore(context)
        val status = body(
            "Master seeding: ${if (store.seedingEnabled()) "ON" else "OFF"}\n" +
                "Kept titles: ${store.all().size}\n" +
                "Active downloads: ${IpfsNetworkState.activeDownloadCount()}\n" +
                "Pin jobs: ${IpfsNetworkState.activePinJobCount()}\n" +
                "IPFS ready: ${IpfsSession.isReady()} · peers: ${IpfsSession.peerCount()}\n" +
                "Notification: ${if (IpfsNetworkState.shouldNotify(context)) IpfsNetworkState.notificationText(context) else "hidden"}",
        )
        col.addView(status)

        fun refreshStatus() {
            val s = IpfsOfflineStore(context)
            status.text =
                "Master seeding: ${if (s.seedingEnabled()) "ON" else "OFF"}\n" +
                    "Kept titles: ${s.all().size}\n" +
                    "Active downloads: ${IpfsNetworkState.activeDownloadCount()}\n" +
                    "Pin jobs: ${IpfsNetworkState.activePinJobCount()}\n" +
                    "IPFS ready: ${IpfsSession.isReady()} · peers: ${IpfsSession.peerCount()}\n" +
                    "Notification: ${if (IpfsNetworkState.shouldNotify(context)) IpfsNetworkState.notificationText(context) else "hidden"}"
        }

        col.addView(
            primaryButton("Disable all seeding") {
                status.text = "Disabling seeding…"
                Thread {
                    IpfsSeedingActions.disableAllSeeding(context)
                    main.post {
                        refreshStatus()
                        Toast.makeText(context, "Seeding disabled", Toast.LENGTH_SHORT).show()
                    }
                }.start()
            },
        )
        col.addView(
            primaryButton("Enable all seeding") {
                status.text = "Enabling / re-pinning…"
                Thread {
                    IpfsSeedingActions.enableAllSeeding(context)
                    main.post {
                        refreshStatus()
                        Toast.makeText(context, "Seeding enabled", Toast.LENGTH_SHORT).show()
                    }
                }.start()
            },
        )
        col.addView(
            secondaryButton("Cancel all downloads") {
                IpfsSeedingActions.cancelAllDownloads(context)
                refreshStatus()
                Toast.makeText(context, "Cancel requested", Toast.LENGTH_SHORT).show()
            },
        )
        col.addView(
            secondaryButton("Remove all offline titles") {
                AlertDialog.Builder(context)
                    .setTitle("Remove all offline?")
                    .setMessage("Unpins and clears every kept title. Files already saved separately are not deleted.")
                    .setPositiveButton("Remove all") { _, _ ->
                        status.text = "Removing…"
                        Thread {
                            IpfsSeedingActions.removeAllOffline(context)
                            main.post {
                                refreshStatus()
                                Toast.makeText(context, "Offline list cleared", Toast.LENGTH_SHORT).show()
                            }
                        }.start()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            },
        )
        col.addView(
            secondaryButton("Stop IPFS node now") {
                IpfsNetworkState.setPlaybackHold(false)
                IpfsNodeService.stop(context)
                refreshStatus()
                Toast.makeText(context, "IPFS stop requested", Toast.LENGTH_SHORT).show()
            },
        )

        val kept = store.all()
        col.addView(sectionTitle("Kept titles"))
        if (kept.isEmpty()) {
            col.addView(body("None yet — use Seed / keep offline on a title."))
        } else {
            for (e in kept) {
                col.addView(
                    body("• ${e.title.ifBlank { e.cid.take(18) }}"),
                )
            }
        }
        wrapScroll(col, null, "Downloads & seeding", null)
    }

    /**
     * Device / error-overlay sandbox for APK compatibility checks (also documented at /android-lab).
     */
    private fun showPlaybackLab() {
        clear()
        currentScreen = "lab"
        activity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        exitImmersive()
        val report = HevcCapability.probe()
        val col = column()
        col.addView(
            body(
                "App ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}). " +
                    report.summaryLine(),
            ),
        )
        col.addView(
            body(
                "API ${report.apiLevel}. In-app Play prefers 4K HEVC when this device can decode it; " +
                    "otherwise it auto-picks 1080p/720p H.264 when catalogued.",
            ),
        )
        updateBanner()?.let { col.addView(it) }
        col.addView(
            secondaryButton("Check for updates") {
                maybeCheckForUpdates(silent = false)
            },
        )
        col.addView(sectionTitle("Theater theme"))
        col.addView(
            body(
                "Velvet (illustrated curtains) is the default. Classic is the photo aisle. " +
                    "Same choice as the web header Theme control.",
            ),
        )
        val themeStatus = body(
            "Current: ${FlashbackTheaterPrefs.label(FlashbackTheaterPrefs.theme(context))}",
        )
        col.addView(themeStatus)
        col.addView(
            secondaryButton("Switch theater theme") {
                val next = FlashbackTheaterPrefs.cycle(context)
                FlashbackTheaterChrome.applyTheme(theatreBackdrop, next)
                refreshDrawerThemeLabel()
                themeStatus.text = "Current: ${FlashbackTheaterPrefs.label(next)}"
            },
        )

        col.addView(sectionTitle("Subtitles"))
        col.addView(
            body(
                "Captions turn on automatically when a title has subtitle files. " +
                    "On TV they use a larger outline style. Change these before Play.",
            ),
        )
        val subPrefs = FlashbackSubtitlePrefs(context)
        col.addView(
            CheckBox(context).apply {
                text = "Auto-enable first available subtitles"
                isChecked = subPrefs.autoEnable
                setTextColor(cream)
                textSize = 15f
                FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, text.toString())
                setOnCheckedChangeListener { _, checked -> subPrefs.autoEnable = checked }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4) }
            },
        )
        col.addView(
            CheckBox(context).apply {
                text = "Prefer Enhanced / Citations track when present"
                isChecked = subPrefs.preferEnhanced
                setTextColor(cream)
                textSize = 15f
                FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, text.toString())
                setOnCheckedChangeListener { _, checked -> subPrefs.preferEnhanced = checked }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(4); bottomMargin = dp(8) }
            },
        )
        if (report.decoderNames.isNotEmpty()) {
            col.addView(sectionTitle("Decoders"))
            col.addView(body(report.decoderNames.joinToString("\n")))
        }

        col.addView(sectionTitle("IPFS (embedded Kubo)"))
        val ipfsInfo = body(
            "Mode: ${IpfsSession.abiLabel()}\n" +
                "Ready: ${IpfsSession.isReady()}  peers: ${IpfsSession.peerCount()}\n" +
                "Node: ${IpfsSession.nodeId().ifBlank { "—" }}\n" +
                "Error: ${IpfsSession.lastError().ifBlank { "—" }}\n" +
                "Kept: ${IpfsOfflineStore(context).all().size} title(s)",
        )
        col.addView(ipfsInfo)
        col.addView(
            primaryButton("Start / refresh IPFS node") {
                ipfsInfo.text = "Starting Kubo…"
                Thread {
                    val ok = IpfsSession.ensureStartedAndReady(context, 120_000L)
                    IpfsSession.refreshPeersAsync()
                    Thread.sleep(800)
                    main.post {
                        ipfsInfo.text =
                            if (ok) {
                                "Mode: ${IpfsSession.abiLabel()}\n" +
                                    "Ready: true  peers: ${IpfsSession.peerCount()}\n" +
                                    "Node: ${IpfsSession.nodeId()}\n" +
                                    "Gateway: ${IpfsSession.gatewayBaseUrl()}"
                            } else {
                                "IPFS failed: ${IpfsSession.lastError()}"
                            }
                    }
                }.start()
            },
        )
        col.addView(
            secondaryButton("Gateway Range probe (sample CID)") {
                val sampleCid =
                    sampleStreamProject()?.ipfsCid?.trim().orEmpty().ifBlank {
                        // Tiny well-known empty dir CID as last resort for node liveness.
                        "bafybeigdyrzt5sfp7udm7hu76uh7y26nf3efuylqabf3oclgtqy55fbzdi"
                    }
                ipfsInfo.text = "Probing gateway Range for ${sampleCid.take(20)}…"
                Thread {
                    val ready = IpfsSession.ensureStartedAndReady(context, 120_000L)
                    if (ready) IpfsSession.ensureFetching(sampleCid)
                    val ok = ready && IpfsSession.gatewayRangeOk(sampleCid)
                    main.post {
                        ipfsInfo.text =
                            "Range probe ${if (ok) "OK" else "FAIL"} · ready=$ready · " +
                                "peers=${IpfsSession.peerCount()} · ${IpfsSession.lastError().ifBlank { "no error" }}"
                    }
                }.start()
            },
        )
        col.addView(
            secondaryButton("Stop IPFS node") {
                IpfsNetworkState.setPlaybackHold(false)
                IpfsNodeService.stop(context)
                ipfsInfo.text = "IPFS stop requested"
            },
        )
        col.addView(
            secondaryButton("Downloads & seeding…") {
                showSeedingManage()
            },
        )
        val kept = IpfsOfflineStore(context).all()
        if (kept.isNotEmpty()) {
            col.addView(sectionTitle("Kept offline"))
            col.addView(body(kept.joinToString("\n") { "• ${it.title.ifBlank { it.cid.take(16) }}" }))
        }

        val sample = sampleStreamProject()
        val sampleUrl = sample?.masterStreamUrl(origin)

        val player = RelayVideoPlayerView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(240),
            )
            onPlaybackFailed = { line -> lastPlaybackError = line }
        }
        playerView = player
        col.addView(player)

        col.addView(
            primaryButton("Simulate decode error") {
                val msg = PlaybackErrors.messageFor(PlaybackErrors.Kind.DECODER)
                lastPlaybackError = msg.bannerLine()
                player.showSimulatedError(PlaybackErrors.Kind.DECODER)
            },
        )
        col.addView(
            secondaryButton("Simulate network error") {
                val msg = PlaybackErrors.messageFor(PlaybackErrors.Kind.NETWORK)
                lastPlaybackError = msg.bannerLine()
                player.showSimulatedError(PlaybackErrors.Kind.NETWORK)
            },
        )
        if (sample != null && !sampleUrl.isNullOrBlank()) {
            col.addView(
                primaryButton("Try sample via IPFS localhost (${sample.title})") {
                    val cid = sample.ipfsCid.trim()
                    if (cid.isEmpty()) {
                        Toast.makeText(context, "Sample has no CID", Toast.LENGTH_SHORT).show()
                        return@primaryButton // leave onClick early
                    }
                    ipfsInfo.text = "Fetching $cid via Bitswap…"
                    Thread {
                        val ready = IpfsSession.ensureStartedAndReady(context, 120_000L)
                        if (!ready) {
                            main.post { ipfsInfo.text = "IPFS failed: ${IpfsSession.lastError()}" }
                            return@Thread
                        }
                        IpfsSession.ensureFetching(cid)
                        val local = IpfsSession.gatewayUrl(cid)
                        main.post {
                            ipfsInfo.text = "Playing $local"
                            player.bindSrc(local, autoPlay = true)
                        }
                    }.start()
                },
            )
            col.addView(
                secondaryButton("Open sample externally (catalog URL)") {
                    if (!ExternalMediaIntents.open(context, sampleUrl)) {
                        Toast.makeText(context, PlaybackErrors.shortNoHandlerToast(), Toast.LENGTH_SHORT).show()
                    }
                },
            )
        } else {
            col.addView(body("No catalogued master stream yet — load the library online first."))
        }
        col.addView(
            linkRow(
                "Web lab notes" to { showMarkdownDoc("Android lab", "content/android-lab.md") },
            ),
        )
        wrapScroll(col, null, "Playback lab", null)
    }

    /** Prefer a `showing` title (e.g. The Mummy Debugged) for Lab sample streams. */
    private fun sampleStreamProject(): FlashbackProject? {
        val withMedia = projects.filter { !it.masterStreamUrl(origin).isNullOrBlank() }
        return withMedia.firstOrNull { it.isShowing && it.slug.contains("mummy") }
            ?: withMedia.firstOrNull { it.isShowing }
            ?: withMedia.firstOrNull()
    }

    private fun showMarkdownDoc(title: String, path: String) {
        clear()
        currentScreen = "markdown"
        activity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        exitImmersive()
        val col = column()
        val mdView = RelayMarkdownView(context)
        mdView.setPlainFallback("Loading…")
        col.addView(mdView)
        wrapScroll(col, null, title, null)
        Thread {
            val text = FlashbackSiteContent.loadMarkdown(context, origin, path)
            main.post {
                if (text.isNullOrBlank()) {
                    mdView.setPlainFallback(
                        "Could not load $path (offline copy missing). Check your connection.",
                    )
                } else {
                    mdView.setMarkdown(text)
                }
            }
        }.start()
    }

    private fun openSitePath(path: String) {
        val uri = if (path.startsWith("http://") || path.startsWith("https://")) {
            Uri.parse(path)
        } else {
            val base = origin.trim().trimEnd('/')
            val rel = if (path.startsWith("/")) path else "/$path"
            Uri.parse("$base$rel")
        }
        try {
            context.startActivity(
                Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        } catch (_: Exception) {
            Toast.makeText(context, "Could not open link", Toast.LENGTH_SHORT).show()
        }
    }


    private fun detachChatListener() {
        val session = FlashbackChatSession.peek()
        chatListener?.let { session?.removeListener(it) }
        chatListener = null
        session?.setFocusedChannel(null)
    }

    private fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        val act = activity() ?: return
        if (ContextCompat.checkSelfPermission(act, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        ActivityCompat.requestPermissions(
            act,
            arrayOf(Manifest.permission.POST_NOTIFICATIONS),
            4101,
        )
    }

    private fun showChat(channel: String?) {
        detachChatListener()
        clear()
        currentScreen = "chat"
        inTheater = false
        activity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        exitImmersive()
        setDrawerEnabled(true)
        FlashbackChatNotifier.ensureChannel(context)
        ensureNotificationPermission()

        chatActiveChannel =
            FlashbackChatApi.normalizeChannel(
                channel ?: chatActiveChannel.ifBlank { FlashbackChatApi.DEFAULT_CHANNEL },
            )

        val session = FlashbackChatSession.get(context, origin)
        session.start()
        session.setActiveChannel(chatActiveChannel)
        session.setFocusedChannel(chatActiveChannel)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT,
            )
            background = FlashbackTheaterChrome.contentScrim()
        }
        root.addView(pageBrandHeader("Chat", brandSlogan))

        val chatServerHost =
            try {
                java.net.URI(origin.trim()).host?.ifBlank { null }
            } catch (_: Exception) {
                null
            } ?: origin.trim().trimEnd('/').removePrefix("https://").removePrefix("http://")
                .substringBefore('/')
        fun connectedStatus(): String = "Connected to $chatServerHost"
        val status = TextView(context).apply {
            setTextColor(creamMuted)
            textSize = 13f
            setPadding(dp(18), dp(4), dp(18), dp(4))
            text = "Connecting…"
        }
        val topicView = TextView(context).apply {
            setTextColor(creamMuted)
            textSize = 13f
            text = "#$chatActiveChannel"
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val notifyBtn = TextView(context).apply {
            text = "Notify…"
            setTextColor(gold)
            textSize = 14f
            setPadding(dp(12), dp(6), dp(4), dp(6))
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setOnClickListener { showChatNotifySettings() }
            FlashbackFocus.decorate(this, FlashbackFocus.Style.CHIP, "Chat notifications")
        }
        val topicRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(18), 0, dp(14), dp(4))
            addView(topicView)
            addView(notifyBtn)
        }
        val chipRow = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        val chips = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipRow.addView(chips)

        val msgScroll = ScrollView(context).apply {
            isFillViewport = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        }
        val msgCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(8), dp(18), dp(12))
        }
        msgScroll.addView(msgCol)

        fun appendMessage(msg: FlashbackChatMessage) {
            if (msg.channel != chatActiveChannel) return
            val line = TextView(context).apply {
                setTextColor(cream)
                textSize = 15f
                setPadding(0, dp(4), 0, dp(4))
                setTextIsSelectable(true)
                text =
                    if (msg.kind == "action") {
                        "* ${msg.nick} ${msg.text}"
                    } else {
                        "<${msg.nick}> ${msg.text}"
                    }
            }
            msgCol.addView(line)
            msgScroll.post { msgScroll.fullScroll(View.FOCUS_DOWN) }
        }

        fun rebuildChips() {
            chips.removeAllViews()
            val names =
                (listOf(FlashbackChatApi.DEFAULT_CHANNEL) + chatChannelCatalog.map { it.name })
                    .distinct()
            for (name in names) {
                val active = name == chatActiveChannel
                chips.addView(
                    TextView(context).apply {
                        text = "#$name"
                        setTextColor(if (active) gold else creamMuted)
                        textSize = 14f
                        setPadding(dp(10), dp(8), dp(10), dp(8))
                        setOnClickListener {
                            chatActiveChannel = name
                            session.setActiveChannel(name)
                            session.setFocusedChannel(name)
                            topicView.text = "#$name"
                            msgCol.removeAllViews()
                            rebuildChips()
                            Thread {
                                val hist = FlashbackChatApi.fetchHistory(origin, name, 80)
                                main.post {
                                    if (chatActiveChannel != name) return@post
                                    msgCol.removeAllViews()
                                    hist.forEach { appendMessage(it) }
                                }
                            }.start()
                        }
                        FlashbackFocus.decorate(this, FlashbackFocus.Style.CHIP, "#$name")
                    },
                )
            }
        }

        val nickInput = EditText(context).apply {
            hint = "Nick"
            setText(session.currentNick().ifBlank { FlashbackChatPrefs.nick(context) })
            setTextColor(cream)
            setHintTextColor(creamMuted)
            setBackgroundColor(Color.parseColor("#1a0a0c"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(dp(120), ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val input = EditText(context).apply {
            hint = "Message"
            setTextColor(cream)
            setHintTextColor(creamMuted)
            setBackgroundColor(Color.parseColor("#1a0a0c"))
            setPadding(dp(10), dp(10), dp(10), dp(10))
            setSingleLine(true)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val sendBtn = Button(context).apply {
            text = "Send"
            isAllCaps = false
            setTextColor(gold)
            FlashbackFocus.decorate(this, FlashbackFocus.Style.PRIMARY, "Send")
            setOnClickListener {
                val text = input.text?.toString().orEmpty().trim()
                if (text.isEmpty()) return@setOnClickListener
                val nick = nickInput.text?.toString().orEmpty().trim()
                if (nick.length >= 2 && nick != session.currentNick()) {
                    session.changeNick(nick)
                }
                session.privmsg(chatActiveChannel, text)
                input.setText("")
            }
        }
        val composer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(16))
            addView(nickInput)
            addView(input)
            addView(sendBtn)
        }

        root.addView(status)
        root.addView(topicRow)
        root.addView(chipRow)
        root.addView(msgScroll)
        root.addView(composer)
        val chatHost = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT,
            )
            addView(root)
            attachFloatingMenu(this)
        }
        contentHost.addView(chatHost)
        rebuildChips()
        FlashbackFocus.seedFocus(input)

        val listener =
            object : FlashbackChatSession.Listener {
                override fun onState(state: String) {
                    status.text =
                        when (state) {
                            "connecting" -> "Connecting…"
                            "open" -> connectedStatus()
                            "closed", "error" -> "Reconnecting…"
                            "stopped" -> "Disconnected"
                            else -> state
                        }
                    if (session.currentNick().isNotBlank() && nickInput.text.isNullOrBlank()) {
                        nickInput.setText(session.currentNick())
                    }
                }

                override fun onHello(nick: String) {
                    status.text = connectedStatus()
                    if (nickInput.text.isNullOrBlank()) nickInput.setText(nick)
                }

                override fun onMessage(msg: FlashbackChatMessage) {
                    appendMessage(msg)
                }

                override fun onTopic(channel: String, topic: String) {
                    if (channel == chatActiveChannel && topic.isNotBlank()) {
                        topicView.text = "#$channel — $topic"
                    }
                }
            }
        chatListener = listener
        session.addListener(listener)
        status.text = if (session.isConnected()) connectedStatus() else "Connecting…"

        Thread {
            val health = FlashbackChatApi.fetchHealth(origin)
            val channels = FlashbackChatApi.fetchChannels(origin)
            val hist = FlashbackChatApi.fetchHistory(origin, chatActiveChannel, 80)
            main.post {
                if (currentScreen != "chat") return@post
                chatChannelCatalog = channels
                rebuildChips()
                if (!health) {
                    status.text = "Chat edge unavailable — retrying…"
                }
                msgCol.removeAllViews()
                hist.forEach { appendMessage(it) }
            }
        }.start()
    }

    private fun showChatNotifySettings() {
        detachChatListener()
        clear()
        currentScreen = "chat-notify"
        inTheater = false
        activity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        exitImmersive()
        setDrawerEnabled(true)
        ensureNotificationPermission()
        FlashbackChatNotifier.ensureChannel(context)

        val col = column()
        col.addView(
            body(
                "Every public channel is listed below — opt in to the ones you care about. " +
                    "Alerts coalesce into one digest (quiet window: " +
                    "${FlashbackChatPrefs.quietMinutes(context)} minutes between alert sounds). " +
                    "IRC stays realtime while the app is open; background listen is opt-in.",
            ),
        )

        val bgBox = CheckBox(context).apply {
            text = "Keep listening in background (uses a persistent notification)"
            setTextColor(cream)
            isChecked = FlashbackChatPrefs.listenWhileBackground(context)
            FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, "Background listen")
            setOnCheckedChangeListener { _, checked ->
                FlashbackChatPrefs.setListenWhileBackground(context, checked)
                FlashbackChatRuntime.onNotifyPrefsChanged()
                if (checked) ensureNotificationPermission()
            }
        }
        col.addView(bgBox)

        col.addView(sectionTitle("Channels"))
        val listHost = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        var allChannels: List<FlashbackChatChannel> = emptyList()

        fun rebuildChecks() {
            listHost.removeAllViews()
            val selected = FlashbackChatPrefs.notifyChannels(context).toMutableSet()
            for (ch in allChannels) {
                listHost.addView(
                    CheckBox(context).apply {
                        text = "#${ch.name}" +
                            if (ch.topic.isNotBlank()) " — ${ch.topic}" else ""
                        setTextColor(cream)
                        isChecked = ch.name in selected
                        FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, "#${ch.name}")
                        setOnCheckedChangeListener { _, checked ->
                            val next = FlashbackChatPrefs.notifyChannels(context).toMutableSet()
                            if (checked) next.add(ch.name) else next.remove(ch.name)
                            FlashbackChatPrefs.setNotifyChannels(context, next)
                            FlashbackChatSession.peek()?.refreshJoinsFromPrefs()
                            if (checked) ensureNotificationPermission()
                        }
                    },
                )
            }
            if (allChannels.isEmpty()) {
                listHost.addView(body("Loading channels…"))
            }
        }

        col.addView(
            secondaryButton("Clear all watches") {
                FlashbackChatPrefs.selectNone(context)
                FlashbackChatSession.peek()?.refreshJoinsFromPrefs()
                FlashbackChatRuntime.onNotifyPrefsChanged()
                rebuildChecks()
            },
        )
        col.addView(listHost)
        wrapScroll(col, null, "Chat notifications", null)

        Thread {
            val channels = FlashbackChatApi.fetchChannels(origin)
            main.post {
                if (currentScreen != "chat-notify") return@post
                allChannels =
                    if (channels.isEmpty()) {
                        listOf(FlashbackChatChannel(FlashbackChatApi.DEFAULT_CHANNEL, "Lobby"))
                    } else {
                        channels
                    }
                chatChannelCatalog = allChannels
                rebuildChecks()
            }
        }.start()
    }

    private fun boardPagePath(): String {
        val slug = selected?.slug?.trim().orEmpty()
        return if (slug.isNotEmpty()) "/$slug" else "/android"
    }

    private fun collectDebugSnapshot(): FlashbackBugReport.DebugSnapshot {
        return FlashbackBugReport.DebugSnapshot(
            versionName = BuildConfig.VERSION_NAME,
            versionCode = BuildConfig.VERSION_CODE,
            packageName = context.packageName,
            deviceModel = FlashbackBugReport.deviceModelLabel(),
            sdkInt = android.os.Build.VERSION.SDK_INT,
            origin = origin.trim().trimEnd('/'),
            screen = currentScreen,
            slug = selected?.slug,
            lastPlaybackError = lastPlaybackError,
            logcatSnippet = FlashbackBugReport.readLogcatSnippet(),
        )
    }

    private fun showBugReportForm() {
        clear()
        currentScreen = "bug-report"
        inTheater = false
        activity()?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        exitImmersive()
        setDrawerEnabled(true)

        val col = column()
        col.addView(
            body(
                "Posts publicly on the git comments branch (same Board as the website). " +
                    "A short Android debug snapshot is attached automatically.",
            ),
        )

        val titleInput = EditText(context).apply {
            hint = "Title"
            setTextColor(cream)
            setHintTextColor(creamMuted)
            setBackgroundColor(Color.parseColor("#1a0a0c"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setSingleLine(true)
        }
        col.addView(
            TextView(context).apply {
                text = "Title"
                setTextColor(creamMuted)
                textSize = 13f
                setPadding(0, dp(8), 0, dp(4))
            },
        )
        col.addView(titleInput)

        val bodyInput = EditText(context).apply {
            hint = "What happened?"
            setTextColor(cream)
            setHintTextColor(creamMuted)
            setBackgroundColor(Color.parseColor("#1a0a0c"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            minLines = 5
            gravity = Gravity.TOP or Gravity.START
        }
        col.addView(
            TextView(context).apply {
                text = "Message"
                setTextColor(creamMuted)
                textSize = 13f
                setPadding(0, dp(12), 0, dp(4))
            },
        )
        col.addView(bodyInput)

        val nameInput = EditText(context).apply {
            hint = "Optional"
            setTextColor(cream)
            setHintTextColor(creamMuted)
            setBackgroundColor(Color.parseColor("#1a0a0c"))
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setSingleLine(true)
        }
        col.addView(
            TextView(context).apply {
                text = "Name (optional)"
                setTextColor(creamMuted)
                textSize = 13f
                setPadding(0, dp(12), 0, dp(4))
            },
        )
        col.addView(nameInput)

        val status = TextView(context).apply {
            setTextColor(creamMuted)
            textSize = 14f
            setPadding(0, dp(10), 0, 0)
        }
        val submit = primaryButton("Post publicly") {}
        submit.setOnClickListener {
            val title = titleInput.text?.toString().orEmpty()
            val message = bodyInput.text?.toString().orEmpty()
            val name = nameInput.text?.toString().orEmpty()
            submit.isEnabled = false
            status.setTextColor(creamMuted)
            status.text = "Posting…"
            Thread {
                val result = FlashbackBugReport.submit(
                    origin,
                    FlashbackBugReport.SubmitRequest(
                        title = title,
                        body = message,
                        name = name,
                        pagePath = boardPagePath(),
                        snapshot = collectDebugSnapshot(),
                    ),
                )
                main.post {
                    submit.isEnabled = true
                    when (result) {
                        is FlashbackBugReport.SubmitResult.Ok -> {
                            status.setTextColor(gold)
                            status.text =
                                "Posted. Thank you — it is public on the comments branch."
                            bodyInput.setText("")
                            titleInput.setText("")
                        }
                        is FlashbackBugReport.SubmitResult.ValidationError -> {
                            status.setTextColor(Color.parseColor("#e8a0a0"))
                            status.text = result.message
                        }
                        is FlashbackBugReport.SubmitResult.HttpError -> {
                            status.setTextColor(Color.parseColor("#e8a0a0"))
                            status.text =
                                "Could not post (HTTP ${result.status}: ${result.detail}). " +
                                    "This site’s publish node must accept PUT on branch comments."
                        }
                        is FlashbackBugReport.SubmitResult.NetworkError -> {
                            status.setTextColor(Color.parseColor("#e8a0a0"))
                            status.text =
                                "Could not post (${result.message}). Check your connection and try again."
                        }
                    }
                }
            }.start()
        }
        col.addView(submit)
        col.addView(status)
        col.addView(
            linkRow(
                "View public Board" to { openSitePath("/board?kind=bug") },
            ),
        )
        wrapScroll(col, submit, "Report a bug", null)
    }

    private fun loadPoster(view: ImageView, src: String?) {
        val url = src?.trim().orEmpty()
        if (url.isEmpty()) return
        // Soft-retry + cache-bust (same schedule as web / gallery lightbox).
        RelayGalleryStore.bindImage(view, url)
    }

    /**
     * Fetch `{origin}/downloads/flashback.json` and compare to [BuildConfig.VERSION_CODE].
     * Silent launch checks only refresh the library banner; manual checks show a dialog.
     */
    private fun maybeCheckForUpdates(silent: Boolean) {
        if (silent && updateCheckStarted) return
        if (silent) updateCheckStarted = true
        Thread {
            val remote = try {
                FlashbackAppUpdate.fetch(origin)
            } catch (_: Exception) {
                null
            }
            main.post {
                if (remote == null) {
                    if (!silent) {
                        AlertDialog.Builder(context)
                            .setTitle("Updates")
                            .setMessage("Could not reach the update check. Try again when online.")
                            .setPositiveButton("OK", null)
                            .show()
                    }
                    return@post
                }
                val outdated = FlashbackAppUpdate.isOutdated(BuildConfig.VERSION_CODE, remote)
                pendingUpdate = if (outdated) remote else null
                if (!outdated) {
                    if (!silent) {
                        AlertDialog.Builder(context)
                            .setTitle("Up to date")
                            .setMessage(
                                "You’re on ${BuildConfig.VERSION_NAME} " +
                                    "(${BuildConfig.VERSION_CODE}). Latest is ${remote.versionName}.",
                            )
                            .setPositiveButton("OK", null)
                            .show()
                    }
                    return@post
                }
                if (silent) {
                    if (FlashbackAppUpdate.shouldShowPrompt(context) &&
                        !bannerDismissedThisSession &&
                        selected == null &&
                        !inTheater
                    ) {
                        showLibrary()
                    }
                } else {
                    showUpdateDialog(remote)
                }
            }
        }.start()
    }

    private fun updateBanner(): View? {
        val remote = pendingUpdate ?: return null
        if (bannerDismissedThisSession) return null
        if (!FlashbackAppUpdate.shouldShowPrompt(context)) return null
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setBackgroundColor(Color.parseColor("#2a1018"))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(12) }
            addView(
                TextView(context).apply {
                    text = "Update available"
                    setTextColor(gold)
                    textSize = 16f
                    typeface = Typeface.DEFAULT_BOLD
                },
            )
            addView(
                TextView(context).apply {
                    text =
                        "Installed ${BuildConfig.VERSION_NAME} → ${remote.versionName}. " +
                            "Install the latest APK from the site."
                    setTextColor(creamMuted)
                    textSize = 14f
                    setPadding(0, dp(4), 0, dp(8))
                    setLineSpacing(0f, 1.2f)
                },
            )
            addView(
                primaryButton("Install update") {
                    startUpdateInstall(remote)
                },
            )
            addView(
                secondaryButton("Not now") {
                    bannerDismissedThisSession = true
                    FlashbackAppUpdate.markDismissed(context)
                    showLibrary()
                },
            )
        }
    }

    private fun showUpdateDialog(remote: RemoteAppVersion) {
        AlertDialog.Builder(context)
            .setTitle("Update available")
            .setMessage(
                "A newer Flashback is available: ${remote.versionName} " +
                    "(${remote.versionCode}). You have ${BuildConfig.VERSION_NAME} " +
                    "(${BuildConfig.VERSION_CODE}).",
            )
            .setPositiveButton("Install update") { _, _ -> startUpdateInstall(remote) }
            .setNegativeButton("Not now") { _, _ ->
                bannerDismissedThisSession = true
                FlashbackAppUpdate.markDismissed(context)
                if (selected == null && !inTheater) showLibrary()
            }
            .show()
    }

    private fun startUpdateInstall(remote: RemoteAppVersion) {
        val act = activity() ?: return
        val apkUrl = FlashbackAppUpdate.resolveApkUrlForDevice(origin, remote)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            !act.packageManager.canRequestPackageInstalls()
        ) {
            when (FlashbackAppUpdate.installApk(act, apkUrl)) {
                FlashbackAppUpdate.InstallResult.NEEDS_UNKNOWN_SOURCES -> {
                    AlertDialog.Builder(context)
                        .setTitle("Allow installs")
                        .setMessage(
                            "Turn on “Allow from this source” for Flashback, then tap Install update again.",
                        )
                        .setPositiveButton("OK", null)
                        .show()
                }
                FlashbackAppUpdate.InstallResult.FAILED -> openApkFallback(apkUrl)
                FlashbackAppUpdate.InstallResult.ALREADY_IN_PROGRESS ->
                    Toast.makeText(context, "Update already in progress…", Toast.LENGTH_SHORT).show()
                FlashbackAppUpdate.InstallResult.STARTED_INSTALLER -> Unit
            }
            return
        }
        // Acquire on the UI thread so a double-tap cannot spawn two downloaders.
        if (!FlashbackAppUpdate.tryBeginInstall()) {
            Toast.makeText(context, "Update already in progress…", Toast.LENGTH_SHORT).show()
            return
        }
        Toast.makeText(context, "Downloading update…", Toast.LENGTH_SHORT).show()
        Thread {
            val result = FlashbackAppUpdate.installApk(act, apkUrl, gateAlreadyHeld = true)
            main.post {
                when (result) {
                    FlashbackAppUpdate.InstallResult.STARTED_INSTALLER -> Unit
                    FlashbackAppUpdate.InstallResult.NEEDS_UNKNOWN_SOURCES -> Unit
                    FlashbackAppUpdate.InstallResult.ALREADY_IN_PROGRESS ->
                        Toast.makeText(
                            context,
                            "Update already in progress…",
                            Toast.LENGTH_SHORT,
                        ).show()
                    FlashbackAppUpdate.InstallResult.FAILED -> openApkFallback(apkUrl)
                }
            }
        }.start()
    }

    private fun openApkFallback(apkUrl: String) {
        if (!FlashbackAppUpdate.openApkUrl(context, apkUrl)) {
            AlertDialog.Builder(context)
                .setTitle("Update")
                .setMessage("Could not open the APK. Download it from Setup on the website.")
                .setPositiveButton("OK", null)
                .show()
        }
    }

    /**
     * Page shell: floating menu + scrollable content. [pageTitle] / [pageSubtitle] sit at the
     * top of the scroll so they leave the viewport when the user scrolls down.
     */
    private fun wrapScroll(
        col: LinearLayout,
        preferredFocus: View? = null,
        pageTitle: String,
        pageSubtitle: String? = brandSlogan,
    ) {
        col.addView(pageBrandHeader(pageTitle, pageSubtitle), 0)
        // Top pad leaves a little air under the status edge; start pad is in the header for the chip.
        col.setPadding(dp(18), dp(4), dp(18), dp(24))
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            FlashbackFocus.keepFocusedChildVisible(this)
            setBackgroundColor(Color.TRANSPARENT)
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT,
            )
            addView(col)
        }
        val root = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT,
            )
            background = FlashbackTheaterChrome.contentScrim()
            addView(scroll)
            attachFloatingMenu(this)
        }
        contentHost.addView(root)
        FlashbackFocus.seedFocus(preferredFocus)
    }

    private fun column(): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(40))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

    private fun heading(text: String): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(gold)
            textSize = 22f
            typeface = Typeface.SERIF
            setPadding(0, 0, 0, dp(10))
        }

    private fun sectionTitle(text: String): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(gold)
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(0, dp(18), 0, dp(8))
            letterSpacing = 0.08f
        }

    private fun body(text: String): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(creamMuted)
            textSize = 15f
            setPadding(0, 0, 0, dp(10))
            setLineSpacing(0f, 1.25f)
        }

    private fun primaryButton(label: String, onClick: () -> Unit): Button =
        Button(context).apply {
            text = label
            isAllCaps = false
            setTextColor(gold)
            setOnClickListener { onClick() }
            FlashbackFocus.decorate(this, FlashbackFocus.Style.PRIMARY, label)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
        }

    private fun secondaryButton(label: String, onClick: () -> Unit): Button =
        Button(context).apply {
            text = label
            isAllCaps = false
            setTextColor(cream)
            setOnClickListener { onClick() }
            FlashbackFocus.decorate(this, FlashbackFocus.Style.SECONDARY, label)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4) }
        }

    /** Dim and defocus actions that are not available (catalog / Now showing / IPFS). */
    private fun setActionEnabled(view: View, enabled: Boolean) {
        view.isEnabled = enabled
        view.alpha = if (enabled) 1f else 0.42f
        view.isFocusable = enabled
        view.isFocusableInTouchMode = enabled
        if (view is Button) {
            view.isClickable = enabled
        }
    }

    private fun linkRow(vararg links: Pair<String, () -> Unit>): LinearLayout =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(8), 0, dp(8))
            for ((label, action) in links) {
                addView(
                    TextView(context).apply {
                        text = label
                        setTextColor(gold)
                        textSize = 15f
                        setPadding(dp(8), dp(10), dp(16), dp(10))
                        setOnClickListener { action() }
                        FlashbackFocus.decorate(this, FlashbackFocus.Style.ROW, label)
                    },
                )
            }
        }

    private fun findFirstFocusable(root: View): View? {
        if (root.isFocusable && root.visibility == View.VISIBLE) return root
        if (root is ViewGroup) {
            for (i in 0 until root.childCount) {
                findFirstFocusable(root.getChildAt(i))?.let { return it }
            }
        }
        return null
    }

    private fun enterImmersive() {
        val act = activity() ?: return
        @Suppress("DEPRECATION")
        act.window.decorView.systemUiVisibility =
            (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
    }

    private fun exitImmersive() {
        val act = activity() ?: return
        @Suppress("DEPRECATION")
        act.window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
    }

    private fun activity(): AppCompatActivity? = context as? AppCompatActivity

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}
