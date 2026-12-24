package com.limelight.binding.input.advance_setting.superpage

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat

import com.limelight.R

class SuperPagesController(
    private val superPagesBox: FrameLayout,
    private val context: Context
) {
    enum class BoxPosition {
        Right,
        Left
    }

    private var boxPosition = BoxPosition.Right
    private val rightListener: SuperPageLayout.DoubleFingerSwipeListener
    private val leftListener: SuperPageLayout.DoubleFingerSwipeListener
    val pageNull: SuperPageLayout
    var pageNow: SuperPageLayout
        private set

    private var openingPage: SuperPageLayout? = null
    private var closingPage: SuperPageLayout? = null
    private var pendingEdgeDockedInsets: WindowInsetsCompat? = null

    private var chromeVisibilityBeforeGesture = android.view.View.VISIBLE
    private var chromeSuspended = false
    var chromeAlpha: Float
        get() = superPagesBox.alpha
        set(value) {
            if (value <= 0f && !chromeSuspended) {
                chromeVisibilityBeforeGesture = superPagesBox.visibility
                chromeSuspended = true
                superPagesBox.visibility = android.view.View.INVISIBLE
            } else if (value > 0f && chromeSuspended) {
                chromeSuspended = false
                superPagesBox.visibility = chromeVisibilityBeforeGesture
            }
            superPagesBox.alpha = value
        }

    init {
        rightListener = object : SuperPageLayout.DoubleFingerSwipeListener {
            override fun onRightSwipe() {}
            override fun onLeftSwipe() {
                setPosition(BoxPosition.Left)
            }
        }
        leftListener = object : SuperPageLayout.DoubleFingerSwipeListener {
            override fun onRightSwipe() {
                setPosition(BoxPosition.Right)
            }
            override fun onLeftSwipe() {}
        }
        pageNull = LayoutInflater.from(context).inflate(R.layout.page_null, null) as SuperPageLayout
        pageNow = pageNull
        superPagesBox.addOnLayoutChangeListener { _, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom ->
            if ((right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) &&
                pageNow.parent === superPagesBox) {
                openingPage?.endAnimator()
                closingPage?.endAnimator()
                val edgeDocked = pageNow.edgeDocked
                val windowGeometry = if (edgeDocked) captureWindowGeometry() else null
                pageNow.layoutParams = pageNow.layoutParams.apply {
                    width = resolvePageWidth(pageNow, pageNow.fitToViewport)
                    if (edgeDocked) {
                        applySafeVerticalBounds(this as FrameLayout.LayoutParams, pageNow, windowGeometry!!)
                    }
                }
                pageNow.x = getVisiblePosition(pageNow).toFloat()
            }
        }
        ViewCompat.setOnApplyWindowInsetsListener(superPagesBox) { _, insets ->
            pendingEdgeDockedInsets = insets
            flushPendingEdgeDockedInsets()
            insets
        }
    }

    private fun flushPendingEdgeDockedInsets() {
        val insets = pendingEdgeDockedInsets ?: return
        if (openingPage != null || closingPage != null) return
        pendingEdgeDockedInsets = null
        if (pageNow.parent !== superPagesBox || !pageNow.edgeDocked) return
        val snapshot = captureWindowGeometry(insets)
        (pageNow.layoutParams as? FrameLayout.LayoutParams)?.let { params ->
            applySafeVerticalBounds(params, pageNow, snapshot)
            pageNow.layoutParams = params
        }
        pageNow.x = getVisiblePosition(pageNow).toFloat()
    }

    fun setPosition(position: BoxPosition) {
        openingPage?.endAnimator()
        closingPage?.endAnimator()

        val previousPosition = getVisiblePosition(pageNow)
        boxPosition = position
        val nextPosition = getVisiblePosition(pageNow)
        openingPage = pageNow
        pageNow.startAnimator(previousPosition.toFloat(), nextPosition.toFloat(), object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                pageNow.x = nextPosition.toFloat()
                val doubleFingerSwipeListener = if (boxPosition == BoxPosition.Right) rightListener else leftListener
                pageNow.setDoubleFingerSwipeListener(doubleFingerSwipeListener)
                openingPage = null
                flushPendingEdgeDockedInsets()
            }
        })
    }

    fun openNewPage(pageNew: SuperPageLayout) {
        openNewPage(pageNew, fitToViewport = false)
    }

    fun openNewPage(pageNew: SuperPageLayout, fitToViewport: Boolean) {
        openPage(pageNew, fitToViewport, rememberCurrentPage = true)
    }

    fun returnToPreviousPage(page: SuperPageLayout) {
        if (page !== pageNow) return
        val previousPage = page.lastPage ?: return
        openPage(previousPage, fitToViewport = previousPage.fitToViewport, rememberCurrentPage = false)
    }

    private fun openPage(
        pageNew: SuperPageLayout,
        fitToViewport: Boolean,
        rememberCurrentPage: Boolean
    ) {
        if (pageNew === pageNow) return

        closingPage?.endAnimator()
        openingPage?.endAnimator()

        closingPage = pageNow
        val closingPagePreviousPosition = getVisiblePosition(closingPage!!)
        val closingPageNextPosition = getHidePosition(closingPage!!)
        closingPage!!.startAnimator(closingPagePreviousPosition.toFloat(), closingPageNextPosition.toFloat(), object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                closingPage!!.x = closingPageNextPosition.toFloat()
                superPagesBox.removeView(closingPage)
                closingPage = null
                flushPendingEdgeDockedInsets()
            }
        })

        if (pageNew.preferLeftEdge) {
            boxPosition = BoxPosition.Left
        }
        openingPage = pageNew
        pageNew.fitToViewport = fitToViewport
        val edgeDocked = pageNew.edgeDocked
        val windowGeometry = if (edgeDocked) captureWindowGeometry() else null
        val layoutParams = FrameLayout.LayoutParams(
            resolvePageWidth(pageNew, fitToViewport),
            ViewGroup.LayoutParams.MATCH_PARENT
        ).apply {
            if (edgeDocked) {
                applySafeVerticalBounds(this, pageNew, windowGeometry!!)
                leftMargin = 0
                rightMargin = 0
            } else {
                topMargin = dpToPx(20)
                bottomMargin = dpToPx(20)
            }
        }
        superPagesBox.addView(openingPage, layoutParams)
        openingPage!!.setDoubleFingerSwipeListener(if (boxPosition == BoxPosition.Right) rightListener else leftListener)
        val previousPosition = getHidePosition(openingPage!!)
        val nextPosition = getVisiblePosition(openingPage!!)
        openingPage!!.x = previousPosition.toFloat()

        openingPage!!.startAnimator(previousPosition.toFloat(), nextPosition.toFloat(), object : AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: Animator) {
                openingPage!!.x = nextPosition.toFloat()
                openingPage = null
                flushPendingEdgeDockedInsets()
            }
        })

        if (rememberCurrentPage) {
            pageNew.lastPage = pageNow
        }
        pageNow = pageNew
    }

    fun returnOperation() {
        pageNow.pageReturn()
    }

    private fun getHidePosition(page: SuperPageLayout): Int {
        return if (boxPosition == BoxPosition.Right) {
            superPagesBox.width
        } else {
            -pageWidth(page)
        }
    }

    private data class WindowGeometrySnapshot(
        val insets: WindowInsetsCompat?,
        val containerLeft: Int,
        val containerTop: Int,
        val rootLeft: Int,
        val rootTop: Int
    )

    private fun captureWindowGeometry(
        insets: WindowInsetsCompat? = null
    ): WindowGeometrySnapshot {
        val location = IntArray(2)
        val rootLocation = IntArray(2)
        superPagesBox.getLocationInWindow(location)
        superPagesBox.rootView.getLocationInWindow(rootLocation)
        return WindowGeometrySnapshot(
            insets = insets ?: ViewCompat.getRootWindowInsets(superPagesBox),
            containerLeft = location[0],
            containerTop = location[1],
            rootLeft = rootLocation[0],
            rootTop = rootLocation[1]
        )
    }

    private fun applySafeVerticalBounds(
        params: FrameLayout.LayoutParams,
        page: SuperPageLayout,
        snapshot: WindowGeometrySnapshot
    ) {
        val safe = snapshot.insets?.getInsets(
            WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        params.topMargin = maxOf(dpToPx(page.edgeTopInsetDp),
            (snapshot.rootTop + (safe?.top ?: 0) - snapshot.containerTop).coerceAtLeast(0))
        params.bottomMargin = (snapshot.containerTop + superPagesBox.height -
            (snapshot.rootTop + superPagesBox.rootView.height - (safe?.bottom ?: 0))).coerceAtLeast(0)
    }

    private fun getVisiblePosition(page: SuperPageLayout): Int {
        return if (boxPosition == BoxPosition.Right) {
            if (page.edgeDocked) superPagesBox.width - pageWidth(page)
            else superPagesBox.width - dpToPx(PAGE_EDGE_MARGIN_DP) - pageWidth(page)
        } else if (page.edgeDocked) {
            0
        } else {
            dpToPx(PAGE_EDGE_MARGIN_DP)
        }
    }

    private fun resolvePageWidth(
        page: SuperPageLayout,
        fitToViewport: Boolean
    ): Int {
        if (superPagesBox.width <= 0) return requestedPageWidth(page)
        if (page.fillWidth) {
            val maxWidth = dpToPx(page.maxWidthDp)
            return minOf(maxWidth, superPagesBox.width).coerceAtLeast(1)
        }
        val requestedWidth = requestedPageWidth(page)
        if (page.edgeDocked) {
            return requestedWidth.coerceAtMost(superPagesBox.width).coerceAtLeast(1)
        }
        if (!fitToViewport) return requestedWidth

        val availableWidth = superPagesBox.width - dpToPx(PAGE_EDGE_MARGIN_DP * 2)
        return requestedWidth.coerceAtMost(availableWidth.coerceAtLeast(1))
    }

    private fun pageWidth(page: SuperPageLayout): Int {
        val layoutWidth = page.layoutParams?.width ?: 0
        return layoutWidth.takeIf { it > 0 } ?: requestedPageWidth(page)
    }

    private fun requestedPageWidth(page: SuperPageLayout): Int =
        dpToPx(page.tag.toString().toInt())

    private fun dpToPx(dp: Int): Int {
        return (dp * context.resources.displayMetrics.density).toInt()
    }

    companion object {
        private const val PAGE_EDGE_MARGIN_DP = 20
    }
}
