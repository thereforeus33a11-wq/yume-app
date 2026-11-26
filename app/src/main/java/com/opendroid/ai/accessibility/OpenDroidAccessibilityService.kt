package com.opendroid.ai.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.graphics.toColorInt
import com.opendroid.ai.R
import com.opendroid.ai.core.agent.AgentLoop
import com.opendroid.ai.core.agent.AgentState
import com.opendroid.ai.core.service.OpenDroidService
import com.opendroid.ai.core.voice.OpenMicrophones
import com.opendroid.ai.data.repository.SettingsRepository
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.first
import com.opendroid.ai.core.agent.herRouteHoldsBack
import kotlinx.coroutines.launch
import javax.inject.Inject
import android.os.Build
import android.graphics.Bitmap
import android.util.Base64
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine

@AndroidEntryPoint
class OpenDroidAccessibilityService : AccessibilityService() {

    @Inject
    lateinit var agentLoop: AgentLoop

    @Inject
    lateinit var settingsRepository: SettingsRepository

    @Inject
    lateinit var nodeTraversal: AccessibilityNodeTraversal

    @Inject
    lateinit var habitRoutineEngine: dagger.Lazy<com.opendroid.ai.core.routine.HabitRoutineEngine>

    /** His screen, lent to her: told what happens on the screen, and the bar that shows while it is lent. */
    @Inject
    lateinit var hisScreen: com.opendroid.ai.core.life.phone.HisScreen

    @Inject
    lateinit var mindPresence: com.opendroid.ai.core.mind.MindPresence

    // 1.0.16: her glance at his screen while he uses his phone ([com.opendroid.ai.core.life.phone.HisScreenWatch]).
    private val screenWatch by lazy { com.opendroid.ai.core.life.phone.HisScreenWatch(packageName) }
    private var glanceJob: kotlinx.coroutines.Job? = null

    private val serviceScope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private var windowManager: WindowManager? = null
    private var floatingView: FloatingWidgetView? = null
    private var touchTargetView: TouchTargetView? = null
    private var isButtonAdded = false
    private var isDeviceLocked = false
    private var showFloatingButtonSetting = false
    private val imeSubmitLabels = listOf("search", "go", "send", "done", "submit", "ok", "enter")

    /**
     * BroadcastReceiver that tracks device lock/unlock state.
     * Hides the floating button when the device is locked to prevent
     * unintended interaction from the lock screen.
     */
    private val screenStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    isDeviceLocked = true
                    refreshFloatingButtonVisibility()
                    hisScreen.onScreenOff(System.currentTimeMillis())
                }
                Intent.ACTION_USER_PRESENT -> {
                    // ACTION_USER_PRESENT is broadcast when the user unlocks the device
                    isDeviceLocked = false
                    hisScreen.onUnlocked(System.currentTimeMillis())
                    refreshFloatingButtonVisibility()
                    // After a long quiet, her next moment of her own may come sooner. It never fails here.
                    serviceScope.launch {
                        try {
                            agentLoop.personaPhoneUnlocked()
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            android.util.Log.w("OpenDroidA11y", "Unlock not passed on: ${e.javaClass.simpleName}")
                        }
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    // Screen turned on but may still be locked; check KeyguardManager
                    val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
                    isDeviceLocked = keyguardManager?.isKeyguardLocked == true
                    refreshFloatingButtonVisibility()
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // An outing on his screen broken off by a stopped app left his sound at nothing: it is put back.
        hisScreen.restoreLeftovers()

        // Initialize lock state
        val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        isDeviceLocked = keyguardManager?.isKeyguardLocked == true

        // Register receiver for screen on/off/unlock events
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        registerReceiver(screenStateReceiver, filter)

        serviceScope.launch {
            settingsRepository.llmConfig
                .map { it.showFloatingButton }
                .collectLatest { show ->
                    showFloatingButtonSetting = show
                    refreshFloatingButtonVisibility()
                }
        }

        serviceScope.launch {
            // The button follows the loop's state, and shows listening while the
            // microphone is open for his answer to a waiting plan: the loop keeps the
            // proposal as its state through that listen.
            // With her on the ring moves only for the phone: its microphone open, and the phone acting on his screen.
            // Her voice and a reply of hers the old way show nothing (HER_PRINCIPLES, "Nothing obliges her").
            agentLoop.agentState
                .combine(OpenMicrophones.open) { state, open -> state to open }
                .combine(OpenMicrophones.forHer) { (state, open), forHer -> Triple(state, open, forHer) }
                .combine(settingsRepository.llmConfig) { (state, open, forHer), config ->
                    hersOnButton = config.personaEnabled
                    com.opendroid.ai.core.agent.PhoneSignals.shownOnButton(state, open, hers = config.personaEnabled, forHer = forHer)
                }
                .collectLatest { shown ->
                    floatingView?.updateState(shown)
                }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event == null) return
        // What happens on the screen: when he last touched the phone, and while it is lent to her, what ends it.
        hisScreen.onEvent(event.eventType, event.packageName?.toString().orEmpty(), System.currentTimeMillis())
        glanceLater(event)
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            // While his screen is lent to her, or a plan she started is running, what opens is
            // hers: no habit of his is learned from it.
            if (!pkg.isNullOrBlank() && pkg != packageName && !hisScreen.lent && !agentLoop.herPlanInFlight()) {
                habitRoutineEngine.get().recordAppOpen(pkg)
            }
        }
    }

    /**
     * 1.0.16: while he uses his phone and her mind runs, what reads on his screen once it has settled is put before her
     * now and then ([com.opendroid.ai.core.life.phone.HisScreenWatch]): she can comment on it, or not, as she likes. Not
     * while his screen is lent to her (that is her own outing), and only where her own life and his screen for her are on.
     */
    private fun glanceLater(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED, AccessibilityEvent.TYPE_VIEW_SCROLLED, AccessibilityEvent.TYPE_VIEW_CLICKED -> Unit
            else -> return
        }
        val pkg = event.packageName?.toString().orEmpty()
        if (pkg.isBlank() || pkg == packageName || hisScreen.lent || !mindPresence.live) return
        glanceJob?.cancel()
        glanceJob = serviceScope.launch {
            kotlinx.coroutines.delay(com.opendroid.ai.core.life.phone.HisScreenWatch.SETTLE_MILLIS)
            try {
                val config = settingsRepository.llmConfig.first()
                if (!config.personaEnabled || !config.personaOwnLife || !config.personaLendScreen || config.herRouteHoldsBack()) return@launch
                if (hisScreen.lent || !mindPresence.live) return@launch
                val now = System.currentTimeMillis()
                val screen = LentScreenHands.read(this@OpenDroidAccessibilityService, now) ?: return@launch
                val name = try {
                    packageManager.getApplicationLabel(packageManager.getApplicationInfo(screen.packageName, 0)).toString()
                } catch (e: Exception) {
                    ""
                }
                val line = screenWatch.glance(screen, name, now) ?: return@launch
                mindPresence.offer(com.opendroid.ai.core.mind.Seen(now, line))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("HisScreenWatch", "glance failed: ${e.javaClass.simpleName}")
            }
        }
    }

    // --- His screen, lent to her ---

    private var lendBar: View? = null
    private var lendWatcher: View? = null

    /**
     * The bar at the top of his screen while it is lent to her ([text]), and a one-pixel watcher
     * that feels every touch outside it: either calls [onTouch]. The bar takes no touch itself, so
     * her taps reach the app under it.
     */
    fun showLendBar(text: String, onTouch: () -> Unit) {
        hideLendBar()
        val manager = windowManager ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { windowManager = it }
        val bar = android.widget.TextView(this).apply {
            this.text = text
            setTextColor(android.graphics.Color.WHITE)
            textSize = 11f
            setBackgroundColor("#CC121216".toColorInt())
            setPadding(dpToPx(12), dpToPx(3), dpToPx(12), dpToPx(3))
        }
        val barParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = Gravity.TOP or Gravity.START }
        val watcher = View(this)
        @Suppress("ClickableViewAccessibility")
        watcher.setOnTouchListener { _, motion ->
            if (motion.actionMasked == MotionEvent.ACTION_OUTSIDE || motion.actionMasked == MotionEvent.ACTION_DOWN) onTouch()
            false
        }
        val watcherParams = WindowManager.LayoutParams(
            1, 1,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
            PixelFormat.TRANSPARENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 0
            y = 0
        }
        try {
            manager.addView(bar, barParams)
            lendBar = bar
            manager.addView(watcher, watcherParams)
            lendWatcher = watcher
        } catch (e: Exception) {
            android.util.Log.w("OpenDroidA11y", "The bar on his screen did not show: ${e.javaClass.simpleName}")
        }
    }

    /** Takes the bar and the watcher off his screen. */
    fun hideLendBar() {
        for (view in listOfNotNull(lendBar, lendWatcher)) {
            try {
                windowManager?.removeView(view)
            } catch (e: Exception) {
                // Already gone.
            }
        }
        lendBar = null
        lendWatcher = null
    }

    override fun onInterrupt() {
        // Handle interruption
    }

    override fun onUnbind(intent: Intent?): Boolean {
        // Android let go of the service while the app ran: he or a security feature turned it off, and it is never put back (I20).
        com.opendroid.ai.core.alive.HandsBack.turnedOffWhileRunning(this)
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(screenStateReceiver)
        } catch (e: Exception) {
            // Receiver may not have been registered
        }
        serviceScope.cancel()
        removeFloatingButton()
        hideLendBar()
        instance = null
    }

    /**
     * Refreshes the floating button visibility based on both the user setting
     * and the device lock state. The button is only shown when the setting is
     * enabled AND the device is unlocked.
     */
    private fun refreshFloatingButtonVisibility() {
        if (showFloatingButtonSetting && !isDeviceLocked) {
            addFloatingButton()
        } else {
            removeFloatingButton()
        }
    }

    // Whether she is on, as the button's state was last read; until it is read, the button shows nothing of hers.
    @Volatile private var hersOnButton = true

    private fun addFloatingButton() {
        if (isButtonAdded) return

        if (windowManager == null) {
            windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        }

        val view = FloatingWidgetView(this)
        // The same rule as every change after: a button put up while she answers the old way or speaks shows nothing of it.
        view.updateState(
            com.opendroid.ai.core.agent.PhoneSignals.shownOnButton(
                agentLoop.agentState.value, OpenMicrophones.open.value, hers = hersOnButton, forHer = OpenMicrophones.forHer.value
            )
        )
        floatingView = view

        // Draw layer: renders the icon, including its animated glow, which can reach the
        // full edge of this 64dp box. It is deliberately not touchable (FLAG_NOT_TOUCHABLE):
        // without that, the transparent margin around the visible icon (the box is a square,
        // the icon is a circle inscribed in it) would swallow taps meant for whatever app is
        // underneath. See #107.
        val params = WindowManager.LayoutParams(
            dpToPx(64),
            dpToPx(64),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 100
            y = 300
        }

        // Touch layer: an invisible window sized and centered to match the icon's static
        // footprint (matches the inset used in FloatingWidgetView.onDraw's radius calc), kept
        // in lockstep with the draw layer's position. This is the only part of the widget that
        // is actually touchable, so a tap or drag has to land on the visible icon to be caught
        // by the widget at all — everywhere else in the old 64dp square now falls through to
        // whatever is underneath, same as if the widget weren't there.
        val touchTarget = TouchTargetView(this)
        touchTargetView = touchTarget

        val touchInset = dpToPx(8)
        val touchParams = WindowManager.LayoutParams(
            dpToPx(64) - 2 * touchInset,
            dpToPx(64) - 2 * touchInset,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = params.x + touchInset
            y = params.y + touchInset
        }

        touchTarget.setOnTouchListener(object : View.OnTouchListener {
            private var initialX = 0
            private var initialY = 0
            private var initialTouchX = 0f
            private var initialTouchY = 0f
            private var isClick = false
            private val touchSlop = 10f
            private val longPressRunnable = Runnable {
                isClick = false
                triggerMicrophoneAction()
            }

            override fun onTouch(v: View, event: MotionEvent): Boolean {
                when (event.action) {
                    MotionEvent.ACTION_DOWN -> {
                        initialX = params.x
                        initialY = params.y
                        initialTouchX = event.rawX
                        initialTouchY = event.rawY
                        isClick = true
                        touchTarget.postDelayed(longPressRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                        return true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = event.rawX - initialTouchX
                        val dy = event.rawY - initialTouchY
                        if (Math.abs(dx) > touchSlop || Math.abs(dy) > touchSlop) {
                            if (isClick) {
                                isClick = false
                                touchTarget.removeCallbacks(longPressRunnable)
                            }
                        }
                        params.x = initialX + dx.toInt()
                        params.y = initialY + dy.toInt()

                        val displayMetrics = resources.displayMetrics
                        val screenWidth = displayMetrics.widthPixels
                        val screenHeight = displayMetrics.heightPixels
                        params.x = params.x.coerceIn(0, screenWidth - params.width)
                        params.y = params.y.coerceIn(0, screenHeight - params.height)

                        touchParams.x = params.x + touchInset
                        touchParams.y = params.y + touchInset

                        try {
                            windowManager?.updateViewLayout(view, params)
                            windowManager?.updateViewLayout(touchTarget, touchParams)
                        } catch (e: Exception) {
                            // View might have been removed
                        }
                        return true
                    }
                    MotionEvent.ACTION_UP -> {
                        touchTarget.removeCallbacks(longPressRunnable)
                        if (isClick) {
                            touchTarget.performClick()
                        }
                        return true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        touchTarget.removeCallbacks(longPressRunnable)
                        return true
                    }
                }
                return false
            }
        })

        try {
            windowManager?.addView(view, params)
            windowManager?.addView(touchTarget, touchParams)
            isButtonAdded = true
        } catch (e: Exception) {
            e.printStackTrace()
            try {
                windowManager?.removeView(view)
            } catch (removeError: Exception) {
                // Ignore: view may not have been added.
            }
            try {
                windowManager?.removeView(touchTarget)
            } catch (removeError: Exception) {
                // Ignore: view may not have been added.
            }
            floatingView = null
            touchTargetView = null
        }
    }

    private fun removeFloatingButton() {
        if (!isButtonAdded) return
        try {
            floatingView?.let { windowManager?.removeView(it) }
            touchTargetView?.let { windowManager?.removeView(it) }
        } catch (e: Exception) {
            e.printStackTrace()
        } finally {
            floatingView = null
            touchTargetView = null
            isButtonAdded = false
        }
    }

    private fun triggerMicrophoneAction() {
        // His tap on her button calls her up: a sleep of his Stop ends here (I17).
        if (com.opendroid.ai.core.alive.HerStart.heCalls(this, com.opendroid.ai.core.alive.WokeBy.HER_BUTTON) !=
            com.opendroid.ai.core.alive.StartGate.Decision.GO
        ) {
            return
        }
        val intent = Intent(this, OpenDroidService::class.java).apply {
            action = OpenDroidService.ACTION_TRIGGER_RECORD
        }
        try {
            startForegroundService(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun openMainActivityAction() {
        val intent = Intent(this, com.opendroid.ai.MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        try {
            startActivity(intent)
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun dpToPx(dp: Float): Float {
        return dp * resources.displayMetrics.density
    }

    private fun dpToPx(dp: Int): Int {
        return Math.round(dp * resources.displayMetrics.density)
    }

    /**
     * The invisible window that actually receives touches for the floating widget, sized to
     * just the icon's footprint (see [addFloatingButton]). Given its own named type — rather
     * than plain [android.view.View] — so it draws the same treatment [FloatingWidgetView]
     * already gets from the Lint `StaticFieldLeak` check.
     */
    private inner class TouchTargetView(context: Context) : View(context) {
        override fun performClick(): Boolean {
            super.performClick()
            openMainActivityAction()
            return true
        }
    }

    inner class FloatingWidgetView(context: Context) : android.widget.ImageView(context) {

        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var pulseRadius = 0f
        private var pulseAlpha = 255
        private var state: AgentState = AgentState.Idle

        private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1500
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            addUpdateListener { animation ->
                val value = animation.animatedValue as Float
                pulseRadius = value * dpToPx(8f)
                pulseAlpha = ((1f - value) * 150).toInt()
                invalidate()
            }
        }

        init {
            setImageResource(R.drawable.bot)
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            val padding = dpToPx(12)
            setPadding(padding, padding, padding, padding)
        }

        fun updateState(newState: AgentState) {
            if (this.state == newState) return
            this.state = newState

            animator.cancel()
            when (newState) {
                is AgentState.Thinking -> {
                    animator.duration = 600
                    animator.repeatMode = ValueAnimator.RESTART
                }
                is AgentState.Listening -> {
                    animator.duration = 1000
                    animator.repeatMode = ValueAnimator.REVERSE
                }
                is AgentState.Speaking -> {
                    animator.duration = 800
                    animator.repeatMode = ValueAnimator.REVERSE
                }
                else -> {
                    animator.duration = 2000
                    animator.repeatMode = ValueAnimator.REVERSE
                }
            }
            if (isAttachedToWindow) {
                animator.start()
            }
            invalidate()
        }

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            animator.start()
        }

        override fun onDetachedFromWindow() {
            super.onDetachedFromWindow()
            animator.cancel()
        }

        override fun onDraw(canvas: Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val radius = (width / 2f) - dpToPx(8f)

            // Draw cyber grey background circle
            paint.color = "#121216".toColorInt()
            paint.style = Paint.Style.FILL
            canvas.drawCircle(cx, cy, radius, paint)

            // Draw center logo
            super.onDraw(canvas)

            // Draw glow border
            val color = when (state) {
                is AgentState.Idle -> "#FFFFFF".toColorInt() // Platinum pure white
                is AgentState.Listening -> "#FF3B30".toColorInt() // Pulsing red
                is AgentState.Thinking -> "#00F0FF".toColorInt() // Cyan
                is AgentState.Speaking -> "#007AFF".toColorInt() // Neon blue
                is AgentState.ExecutingPlan -> "#38BDF8".toColorInt() // Sky sapphire
                else -> "#FFFFFF".toColorInt()
            }

            paint.color = color
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpToPx(3f)

            // Draw main border ring
            canvas.drawCircle(cx, cy, radius, paint)

            // Draw glowing pulse ring
            glowPaint.color = color
            glowPaint.style = Paint.Style.STROKE

            if (state is AgentState.Listening || state is AgentState.Thinking || state is AgentState.Speaking) {
                glowPaint.strokeWidth = dpToPx(1.5f)
                glowPaint.alpha = pulseAlpha
                canvas.drawCircle(cx, cy, radius + pulseRadius, glowPaint)
            }
        }
    }

    // --- Node Automation Methods ---

    fun findAndClick(text: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        return nodeTraversal.findAndClick(rootNode, text)
    }

    fun findAndClickById(viewId: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val nodes = rootNode.findAccessibilityNodeInfosByViewId(viewId)
        for (node in nodes) {
            if (node.isClickable) {
                node.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                node.recycle()
                return true
            }
            var parent = node.parent
            while (parent != null) {
                if (parent.isClickable) {
                    parent.performAction(AccessibilityNodeInfo.ACTION_CLICK)
                    parent.recycle()
                    node.recycle()
                    return true
                }
                parent = parent.parent
            }
            node.recycle()
        }
        return false
    }

    fun findAndType(searchText: String, content: String): Boolean =
        findAndTypeOutcome(searchText, content).typed

    fun findAndTypeOutcome(searchText: String, content: String): TypeOutcome {
        val rootNode = rootInActiveWindow ?: return TypeOutcome.NOT_FOUND
        return nodeTraversal.findAndType(rootNode, searchText, content)
    }

    fun findAndTypeById(viewId: String, content: String): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val nodes = rootNode.findAccessibilityNodeInfosByViewId(viewId)
        for (node in nodes) {
            if (node.isEditable) {
                val arguments = Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, content)
                }
                node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, arguments)
                node.recycle()
                return true
            }
            node.recycle()
        }
        return false
    }

    /**
     * Performs the IME 'enter/search/go' action on the currently focused editable
     * field — used to submit a search box after TYPE_TEXT/TYPE_ID types into it.
     * Uses AccessibilityNodeInfo.ACTION_IME_ENTER on API 30+ (the only reliable way
     * to trigger the IME action programmatically). On older API levels — or if that
     * fails — falls back to tapping a nearby clickable control whose label reads like
     * a submit action ("search", "go", "send", "done", "submit", "ok", "enter").
     */
    fun performImeEnter(): Boolean {
        val focusedNode = rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
        val success = if (focusedNode != null) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    focusedNode.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
                } else {
                    false
                }
            } finally {
                focusedNode.recycle()
            }
        } else {
            false
        }
        return success || performSubmitFallback()
    }

    private fun performSubmitFallback(): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val result = nodeTraversal.findAndClickSubmitControl(rootNode, imeSubmitLabels)
        rootNode.recycle()
        return result
    }

    fun performScroll(forward: Boolean): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        val success = performScrollOnNode(rootNode, action)
        rootNode.recycle()
        return success
    }

    private fun performScrollOnNode(node: AccessibilityNodeInfo, action: Int): Boolean {
        if (node.isScrollable) {
            return node.performAction(action)
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            if (performScrollOnNode(child, action)) {
                child.recycle()
                return true
            }
            child.recycle()
        }
        return false
    }

    // --- Gesture Automation Methods (Coordinate Taps) ---

    fun clickCoordinates(x: Float, y: Float): Boolean {
        val path = Path().apply {
            moveTo(x, y)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 100)
        val gesture = GestureDescription.Builder().apply {
            addStroke(stroke)
        }.build()

        return dispatchGesture(gesture, null, null)
    }

    // --- Screen Text Extraction ---

    /** True when the window in front is this app's own; see [isOwnWindowInFront]. */
    fun isOwnWindowInFront(): Boolean {
        val rootNode = rootInActiveWindow ?: return false
        val own = isOwnWindowInFront(rootNode.packageName, packageName)
        rootNode.recycle()
        return own
    }

    /**
     * The text on screen, or nothing while this app's own window is in front: its chat
     * and her notebook are never handed back as "what is on the screen". Callers that
     * report to the user ask [isOwnWindowInFront] first and say so.
     */
    fun getScreenText(): String {
        val rootNode = rootInActiveWindow ?: return ""
        val text = if (isOwnWindowInFront(rootNode.packageName, packageName)) "" else nodeTraversal.screenText(rootNode)
        rootNode.recycle()
        return text
    }

    /** A picture of the screen, or null when there is none to give, which includes this app's own window being in front. */
    suspend fun takeScreenshotAndEncode(): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return null
        }
        if (isOwnWindowInFront()) {
            return null
        }
        return suspendCoroutine { continuation ->
            try {
                takeScreenshot(
                    android.view.Display.DEFAULT_DISPLAY,
                    mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(screenshotResult: ScreenshotResult) {
                            // The buffer is let go on every path, the failed ones too.
                            val hardwareBuffer = screenshotResult.hardwareBuffer
                            try {
                                val colorSpace = screenshotResult.colorSpace
                                val bitmap = Bitmap.wrapHardwareBuffer(hardwareBuffer, colorSpace)
                                if (bitmap == null) {
                                    continuation.resume(null)
                                    return
                                }
                                val softwareBitmap = bitmap.copy(Bitmap.Config.ARGB_8888, false)
                                bitmap.recycle()
                                hardwareBuffer.close()

                                if (softwareBitmap == null) {
                                    continuation.resume(null)
                                    return
                                }

                                val outputStream = ByteArrayOutputStream()
                                softwareBitmap.compress(Bitmap.CompressFormat.JPEG, 70, outputStream)
                                val byteArray = outputStream.toByteArray()
                                val base64String = Base64.encodeToString(byteArray, Base64.NO_WRAP)
                                softwareBitmap.recycle()
                                continuation.resume(base64String)
                            } catch (e: Exception) {
                                e.printStackTrace()
                                continuation.resume(null)
                            } finally {
                                hardwareBuffer.close()
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            continuation.resume(null)
                        }
                    }
                )
            } catch (e: Exception) {
                e.printStackTrace()
                continuation.resume(null)
            }
        }
    }

    companion object {
        // The connected service itself, which owns its views (the floating button, the lend
        // bar and its watcher) and removes them when it goes. onDestroy clears this place, so
        // nothing holds the service or its views once the system has let it go.
        @SuppressLint("StaticFieldLeak")
        @Volatile
        private var instance: OpenDroidAccessibilityService? = null

        fun getInstance(): OpenDroidAccessibilityService? = instance

        /**
         * Puts [service] where the connected service stands, or clears the place. For
         * tests only: the system connects the real one, which a unit test cannot do, and
         * without one nothing that reads the screen through this service can be run.
         */
        @androidx.annotation.VisibleForTesting
        internal fun setInstanceForTest(service: OpenDroidAccessibilityService?) {
            instance = service
        }
    }
}
