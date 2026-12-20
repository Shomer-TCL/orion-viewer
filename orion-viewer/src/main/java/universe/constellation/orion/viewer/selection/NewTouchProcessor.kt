package universe.constellation.orion.viewer.selection

import android.graphics.Point
import android.os.SystemClock
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import androidx.core.view.GestureDetectorCompat
import androidx.dynamicanimation.animation.FlingAnimation
import androidx.dynamicanimation.animation.FloatPropertyCompat
import universe.constellation.orion.viewer.ContextAction
import universe.constellation.orion.viewer.Controller
import universe.constellation.orion.viewer.OrionViewerActivity
import universe.constellation.orion.viewer.log
import universe.constellation.orion.viewer.view.OrionDrawScene
import universe.constellation.orion.viewer.view.PageLayoutManager
import universe.constellation.orion.viewer.dpToPixels
import universe.constellation.orion.viewer.prefs.GlobalOptions
import kotlin.math.abs

enum class State {
    UNDEFINED,
    MOVE,
    DOUBLE_TAP,
    SCALE;
}

enum class ClickType {
    SHORT,
    LONG,
    DOUBLE
}

class ClickInfo(val x: Int, val y: Int, val clickType: ClickType)

open class NewTouchProcessor(val view: OrionDrawScene, val activity: OrionViewerActivity) : GestureDetector.SimpleOnGestureListener() {

    private val minFlingDistance = activity.dpToPixels(32f)

    protected class TouchOwner(
        val controller: Controller?, val layout: PageLayoutManager?, val downTime: Long, val device: Int,
    ) {
        var interruptedFling = false
        fun matches(e: MotionEvent) = downTime == e.downTime && device == e.deviceId
    }

    private var currentTouch: TouchOwner? = null
    private var previousTouch: TouchOwner? = null
    private var flingOwner: TouchOwner? = null

    private val property = object : FloatPropertyCompat<View>("doScroll") {
        var prevValue = 0f

        override fun getValue(view2: View): Float {
            return prevValue
        }

        override fun setValue(view2: View, value: Float) {
            val delta = prevValue - value
            flingOwner?.takeIf(::isLive)?.layout?.doScroll(0f, 0f, 0f, -delta)
            prevValue = value
        }
    }

    private val flingAnim =
        FlingAnimation(
            view,
            property
        )
            .setMinValue(-20000f)
            .setFriction(0.5f)
            .setMaxValue(20000f)
            .addEndListener { _, _, _, _ -> flingOwner = null }

    private val detector = GestureDetectorCompat(activity, this)

    protected var state = State.UNDEFINED

    protected var nextState = State.UNDEFINED

    private val start0 = Point()
    private val last0 = Point()

    init {
        activity.globalOptions.LONG_TAP_ACTION.observe(activity) {
            detector.setIsLongpressEnabled(it != GlobalOptions.DISABLE)
        }

        detector.setOnDoubleTapListener(this)
    }

    protected fun isLive(owner: TouchOwner): Boolean =
        owner.controller === activity.controller && owner.layout === view.pageLayoutManager &&
            (owner.controller == null || owner.controller.rootJob.isActive) && !activity.isFinishing

    protected fun activeTouch(): TouchOwner? = currentTouch?.takeIf(::isLive)

    private fun ownerFor(e: MotionEvent, allowPrevious: Boolean = false): TouchOwner? =
        activeTouch()?.takeIf { it.matches(e) }
            ?: if (allowPrevious) previousTouch?.takeIf { it.matches(e) && isLive(it) } else null

    protected fun admitTouch(e: MotionEvent): Boolean {
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            previousTouch = activeTouch()
            nextState = State.UNDEFINED
            reset()
            currentTouch = TouchOwner(activity.controller, view.pageLayoutManager, e.downTime, e.deviceId)
        }
        return ownerFor(e) != null
    }

    protected fun sendCancel(teardown: (MotionEvent) -> Unit) {
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            teardown(cancel)
        } finally {
            cancel.recycle()
        }
    }

    // Invalidate detector callbacks as well as the visible/animated gesture's owner.
    open fun invalidateTouchOwnership() {
        currentTouch = null
        previousTouch = null
        flingOwner = null
        flingAnim.cancel()
        sendCancel { detector.onTouchEvent(it) }
        nextState = State.UNDEFINED
        reset()
    }

    open fun onTouch(e: MotionEvent): Boolean =
        if (admitTouch(e)) dispatchTouch(e) else true

    protected fun dispatchTouch(e: MotionEvent): Boolean {
        log("onTouch state = $state")
        var onTouchEvent = detector.onTouchEvent(e)
        if (e.actionMasked == MotionEvent.ACTION_CANCEL) {
            currentTouch = null
            previousTouch = null
            resetNextState()
        }
        if (e.actionMasked == MotionEvent.ACTION_UP) {
            if (state == State.MOVE) {
                resetNextState()
                onTouchEvent = true
            }
            if (state == State.DOUBLE_TAP)  {
                resetNextState()
                onTouchEvent = true
            }
        }
        log("onTouch nextState = $nextState")
        if (nextState != state) {
           onChangingState()
        }
        state = nextState
        return onTouchEvent
    }

    protected open fun onChangingState() {
        if (nextState == State.UNDEFINED) {
            log("onChangingState")
            reset()
        }
    }

    protected open fun reset() {
        state = State.UNDEFINED
        start0.x = -1
        start0.y = -1
        last0.x = -1
        last0.y = -1
    }

    protected open fun resetNextState() {
        log("resetNextState")
        nextState = State.UNDEFINED
    }

    override fun onDown(e: MotionEvent): Boolean {
        val owner = ownerFor(e) ?: return false
        owner.interruptedFling = flingAnim.isRunning
        if (owner.interruptedFling) {
            flingAnim.cancel()
        }

        log("gesture: onDown")
        return true
    }

    override fun onFling(
        e1: MotionEvent?,
        e2: MotionEvent,
        velocityX: Float,
        velocityY: Float
    ): Boolean {
        val owner = ownerFor(e2)?.takeIf { it.layout != null } ?: return false
        if (abs(velocityX) > abs(velocityY)) return false
        if (e1 == null || !owner.matches(e1) || abs(velocityY) < 500) return false
        val yDist = abs(e1.y - e2.y)
        if (abs(e1.x - e2.x) > yDist) return false
        if (yDist < minFlingDistance) return false

        flingAnim.cancel()
        flingOwner = owner
        property.prevValue = 0f
        flingAnim.setStartVelocity(velocityY)
        flingAnim.start()
        return true
    }

    override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
        val owner = ownerFor(e2) ?: return false
        if (e1 != null && !owner.matches(e1)) return false
        val layout = owner.layout ?: return false
        val enableTouchMove = activity.globalOptions.ENABLE_TOUCH_MOVE.value
        log("gesture: onScroll $enableTouchMove")
        if (!enableTouchMove) {
            return false
        }
        nextState = State.MOVE
        layout.doScroll(e2.x, e2.y, -distanceX, -distanceY)
        return true
    }

    override fun onSingleTapUp(e: MotionEvent): Boolean {
        if (activity.globalOptions.DOUBLE_TAP_ACTION.value == GlobalOptions.DISABLE) {
            return processSingleTap(e, "onSingleTapUp")
        }
        return false
    }


    override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
        if (activity.globalOptions.DOUBLE_TAP_ACTION.value != GlobalOptions.DISABLE) {
            return processSingleTap(e, "onSingleTapConfirmed", allowPrevious = true)
        }
        return false
    }

    private fun processSingleTap(e: MotionEvent, msg: String, allowPrevious: Boolean = false): Boolean {
        val owner = ownerFor(e, allowPrevious) ?: return false
        if (owner.interruptedFling) return true

        log("processSingleTap: $msg")
        if (activeTouch() === owner) resetNextState()
        doAction(ContextAction.TAP_ACTION, e, ClickType.SHORT)
        return true
    }

    override fun onDoubleTap(e: MotionEvent): Boolean {
        if (ownerFor(e, allowPrevious = true) == null) return false
        if (activity.globalOptions.DOUBLE_TAP_ACTION.value == GlobalOptions.DISABLE) {
            return processSingleTap(e, "onDoubleTap skipped", allowPrevious = true)
        }

        log("gesture: onDoubleTap")
        nextState = State.DOUBLE_TAP
        doAction(
            ContextAction.findAction(activity.globalOptions.DOUBLE_TAP_ACTION.value),
            e,
            ClickType.DOUBLE
        )
        return true
    }

    override fun onLongPress(e: MotionEvent) {
        val owner = ownerFor(e) ?: return
        if (owner.interruptedFling) return

        log("gesture: onLongPress $state $nextState")
        if (state != State.UNDEFINED) return
        doAction(
            ContextAction.findAction(activity.globalOptions.LONG_TAP_ACTION.value),
            e,
            ClickType.LONG
        )
    }

    private fun doAction(action: ContextAction?, e: MotionEvent, clickType: ClickType) {
        action?.doAction(activity, ClickInfo(e.x.toInt(), e.y.toInt(), clickType))
    }

}