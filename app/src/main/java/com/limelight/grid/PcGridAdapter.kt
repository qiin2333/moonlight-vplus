package com.limelight.grid

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.AnimatedVectorDrawable
import android.os.Handler
import android.os.Looper
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.content.res.AppCompatResources
import androidx.core.graphics.ColorUtils
import androidx.preference.PreferenceManager

import com.limelight.utils.AppTheme
import com.limelight.utils.UiHelper
import com.limelight.LimeLog
import com.limelight.PcView
import com.limelight.R
import com.limelight.ui.CenterAlignedImageSpan
import com.limelight.networkquality.StreamNetworkQualityStore
import com.limelight.networkquality.supportsNetworkQualityProbe
import com.limelight.nvstream.http.ComputerDetails
import com.limelight.nvstream.http.NvApp
import com.limelight.nvstream.http.NvHTTP
import com.limelight.nvstream.http.PairingManager
import com.limelight.preferences.PreferenceConfiguration
import com.limelight.utils.CacheHelper
import com.limelight.utils.HostCacheKey
import com.limelight.utils.easytier.LanDirectRuntime
import com.limelight.utils.easytier.LanEnrolledHostRoute

import java.io.StringReader
import java.lang.ref.WeakReference
import java.security.cert.X509Certificate
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

class PcGridAdapter(
    context: Context,
    prefs: PreferenceConfiguration
) : GenericGridAdapter<PcView.ComputerObject>(context, R.layout.pc_grid_item) {

    private val inflater: LayoutInflater = context.getSystemService(Context.LAYOUT_INFLATER_SERVICE) as LayoutInflater
    private val sharedPreferences: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val boxArtCache: MutableMap<String, Bitmap> = ConcurrentHashMap()
    private val loadingUuids: MutableSet<String> = Collections.synchronizedSet(HashSet())
    private var verifiedDirectHost: ComputerDetails? = null
    private var enrolledHosts = emptyMap<String, X509Certificate>()
    private var probingHost: String? = null

    internal fun setEnrolledHosts(hosts: Map<String, X509Certificate>) {
        if (hosts == enrolledHosts) return
        enrolledHosts = hosts
        notifyDataSetChanged()
    }

    internal fun setProbingHost(uuid: String?) {
        if (uuid == probingHost) return
        probingHost = uuid
        notifyDataSetChanged()
    }

    internal fun isEnrolled(host: ComputerDetails) =
        host.pairState != PairingManager.PairState.NOT_PAIRED && host.serverCert != null &&
            enrolledHosts[host.uuid] == host.serverCert

    private fun isProbing(host: ComputerDetails) = probingHost != null && probingHost == host.uuid &&
        host.state != ComputerDetails.State.ONLINE && isEnrolled(host) && !hasVerifiedDirectHost(host)

    private var showUnpairedDevices: Boolean = sharedPreferences.getBoolean(PREF_SHOW_UNPAIRED_DEVICES, true)
    private val hostRowIds = mutableMapOf<String?, Long>()

    var onAvatarClick: ((ComputerDetails) -> Unit)? = null

    internal fun setVerifiedDirectHost(host: ComputerDetails?) {
        if (verifiedDirectHost === host) return
        verifiedDirectHost = host
        resort()
        notifyDataSetChanged()
    }

    internal fun hasVerifiedDirectHost(details: ComputerDetails): Boolean {
        val verified = verifiedDirectHost ?: return false
        val certificate = LanEnrolledHostRoute.probeCertificate(details) ?: return false
        return details.uuid == verified.uuid && certificate == verified.serverCert
    }

    fun updateLayoutWithPreferences(context: Context, prefs: PreferenceConfiguration) {
        setLayoutId(R.layout.pc_grid_item)
    }

    private fun loadFirstAppBoxArt(imgView: ImageView, computer: ComputerDetails, allowAsyncLoad: Boolean): Boolean {
        if (computer.uuid == null) return false

        val cachedBitmap = boxArtCache[computer.uuid]
        if (cachedBitmap != null && !cachedBitmap.isRecycled) {
            applyBoxArt(imgView, cachedBitmap)
            return true
        }

        if (!allowAsyncLoad) {
            val diskCachedBitmap = loadBoxArtFromDiskCache(computer)
            if (diskCachedBitmap != null) {
                boxArtCache[computer.uuid!!] = diskCachedBitmap
                applyBoxArt(imgView, diskCachedBitmap)
                return true
            }
            return false
        }

        if (computer.uuid!! in loadingUuids) return false

        loadingUuids.add(computer.uuid!!)
        LoadBoxArtTask.execute(imgView, computer, context, this)
        return false
    }

    private fun loadBoxArtFromDiskCache(computer: ComputerDetails): Bitmap? {
        if (computer.uuid == null) return null
        return loadBoxArtFromDisk(context, computer.uuid!!, false)
    }

    internal fun cacheBoxArt(uuid: String?, bitmap: Bitmap?) {
        if (uuid != null && bitmap != null) {
            boxArtCache[uuid] = bitmap
        }
        loadingUuids.remove(uuid)
    }

    internal fun markLoadingComplete(uuid: String?) {
        loadingUuids.remove(uuid)
    }

    private object LoadBoxArtTask {
        private val executor = Executors.newSingleThreadExecutor()
        private val mainHandler = Handler(Looper.getMainLooper())

        fun execute(imageView: ImageView, computer: ComputerDetails, context: Context, adapter: PcGridAdapter) {
            val imageViewRef = WeakReference(imageView)
            val contextRef = WeakReference(context)
            val adapterRef = WeakReference(adapter)

            executor.execute {
                val ctx = contextRef.get()
                val bitmap = loadBoxArtFromDisk(ctx, computer.uuid, true)

                mainHandler.post {
                    val a = adapterRef.get()
                    if (a != null) {
                        if (bitmap != null) {
                            a.cacheBoxArt(computer.uuid, bitmap)
                        } else {
                            a.markLoadingComplete(computer.uuid)
                        }
                    }

                    val iv = imageViewRef.get()
                    if (iv != null && bitmap != null) {
                        applyBoxArt(iv, bitmap)
                    }
                }
            }
        }
    }

    fun addComputer(computer: PcView.ComputerObject) {
        itemList.add(computer)
        sortList()
    }

    fun resort() {
        val beforeOrder = itemList.map { obj ->
            obj?.details?.uuid ?: ""
        }

        sortList()

        if (beforeOrder.size != itemList.size) return

        for (i in itemList.indices) {
            val obj = itemList[i]
            val currentUuid = obj?.details?.uuid ?: ""
            if (beforeOrder[i] != currentUuid) return
        }
    }

    private fun sortList() {
        itemList.sortWith { lhs, rhs ->
            val lhsIsAdd = isAddComputerCard(lhs)
            val rhsIsAdd = isAddComputerCard(rhs)
            if (lhsIsAdd && !rhsIsAdd) return@sortWith 1
            if (!lhsIsAdd && rhsIsAdd) return@sortWith -1
            if (lhsIsAdd) return@sortWith 0

            val lhsOnline = lhs.details.state == ComputerDetails.State.ONLINE || hasVerifiedDirectHost(lhs.details)
            val rhsOnline = rhs.details.state == ComputerDetails.State.ONLINE || hasVerifiedDirectHost(rhs.details)
            if (lhsOnline && !rhsOnline) return@sortWith -1
            if (!lhsOnline && rhsOnline) return@sortWith 1

            if (lhsOnline) {
                val lhsUnpaired = isUnpairedComputer(lhs)
                val rhsUnpaired = isUnpairedComputer(rhs)
                if (lhsUnpaired && !rhsUnpaired) return@sortWith 1
                if (!lhsUnpaired && rhsUnpaired) return@sortWith -1
            }

            (lhs.details.name ?: "").lowercase().compareTo((rhs.details.name ?: "").lowercase())
        }
    }

    fun removeComputer(computer: PcView.ComputerObject) {
        itemList.remove(computer)
    }

    val rawCount: Int
        get() = itemList.size

    fun getRawItem(i: Int): PcView.ComputerObject = itemList[i]

    fun setShowUnpairedDevices(show: Boolean) {
        if (showUnpairedDevices != show) {
            showUnpairedDevices = show
            sharedPreferences.edit()
                .putBoolean(PREF_SHOW_UNPAIRED_DEVICES, show)
                .apply()
            notifyDataSetChanged()
        }
    }

    fun isShowUnpairedDevices(): Boolean = showUnpairedDevices

    private fun getFilteredItems(): List<PcView.ComputerObject> {
        if (showUnpairedDevices) return itemList

        return itemList.filter { !isUnpairedComputer(it) }
    }

    override fun getCount(): Int = getFilteredItems().size

    override fun hasStableIds(): Boolean = true

    override fun getItemId(i: Int): Long {
        val computer = getItem(i) as? PcView.ComputerObject ?: return -1L
        return rowId(computer)
    }

    private fun rowId(computer: PcView.ComputerObject): Long =
        hostRowIds.getOrPut(computer.details.uuid) { hostRowIds.size.toLong() }

    override fun getItem(i: Int): Any? {
        val filtered = getFilteredItems()
        if (i < 0 || i >= filtered.size) return null
        return filtered[i]
    }

    override fun getView(i: Int, convertView: View?, viewGroup: ViewGroup?): View {
        val filtered = getFilteredItems()
        if (i < 0 || i >= filtered.size) {
            return convertView ?: inflater.inflate(R.layout.pc_grid_item, viewGroup, false)
        }

        val view = convertView ?: inflater.inflate(R.layout.pc_grid_item, viewGroup, false)

        val imgView = view.findViewById<ImageView>(R.id.grid_image)
        val overlayView = view.findViewById<ImageView>(R.id.grid_overlay)
        val txtView = view.findViewById<TextView>(R.id.grid_text)
        val spinnerView = view.findViewById<View>(R.id.grid_spinner)

        val computer = filtered[i]
        // 把 UUID 挂到 view tag 上，PcView FLIP 重排动画需要从可见 view 反查"当前显示的 PC"
        // —— 不能依赖 adapter.getItem(pos) 因为 itemList 在 sortList() 后已同步重排
        view.setTag(R.id.grid_text, computer.details?.uuid)
        view.setTag(R.id.grid_avatar_highlight, rowId(computer))
        populateView(view, imgView, spinnerView, txtView, overlayView, computer)
        updateCardFooter(view, computer)

        if (imgView != null) {
            bindAvatarActions(imgView, view, computer)
        }

        return view
    }

    private fun updateCardFooter(view: View, computer: PcView.ComputerObject) {
        val routeIcon = view.findViewById<ImageView>(R.id.grid_route_icon)
        val badge = view.findViewById<View>(R.id.grid_p2p_badge)
        val icon = view.findViewById<ImageView>(R.id.grid_remote_icon)
        val spinner = view.findViewById<View>(R.id.grid_remote_probe)
        val networkQualityView = view.findViewById<LinearLayout>(R.id.grid_network_quality)
        val networkQualityText = view.findViewById<TextView>(R.id.grid_network_quality_text)
        updateNetworkQuality(networkQualityView, networkQualityText, computer)

        val isAddCard = isAddComputerCard(computer)
        val details = computer.details
        val hasP2pRoute = !isAddCard && (hasVerifiedDirectHost(details) ||
            (details.state == ComputerDetails.State.ONLINE &&
                details.pairState != PairingManager.PairState.NOT_PAIRED &&
                details.activeAddress?.let { it == LanDirectRuntime.activeAddress(details) } == true))
        val showRemote = hasP2pRoute || (!isAddCard && isEnrolled(details))
        val probing = showRemote && isProbing(details)
        badge.visibility = if (showRemote) View.VISIBLE else View.GONE
        spinner.visibility = if (probing) View.VISIBLE else View.GONE
        icon.visibility = if (showRemote && !probing) View.VISIBLE else View.GONE
        if (icon.visibility == View.VISIBLE) {
            icon.setImageResource(if (hasP2pRoute) R.drawable.ic_host_remote_ready else R.drawable.ic_host_remote)
            icon.imageTintList = ColorStateList.valueOf(
                if (hasP2pRoute) UiHelper.accentColor(context) else PcCardDecor.textColor(context, disabled = true)
            )
        }
        val hasMultipleRoutes = !isAddCard && details.state == ComputerDetails.State.ONLINE &&
                details.availableAddresses.size > 1
        routeIcon.visibility = if (hasMultipleRoutes) View.VISIBLE else View.GONE
        val hasNetworkQuality = networkQualityView.visibility == View.VISIBLE
        view.findViewById<View>(R.id.grid_card_footer).visibility =
            if (showRemote || hasMultipleRoutes || hasNetworkQuality) View.VISIBLE else View.GONE

        // Announce the marker with the card instead of adding a separate accessibility target.
        view.contentDescription = if (isAddCard) null else {
            val title = view.findViewById<TextView>(R.id.grid_text)
            buildList {
                add(title.contentDescription ?: title.text)
                if (showRemote) add(context.getString(when {
                    hasP2pRoute -> R.string.lan_direct_probe_ready
                    probing -> R.string.lan_direct_probe_running
                    else -> R.string.lan_direct_status_ready
                }))
                if (hasMultipleRoutes) add(context.getString(R.string.pc_multiple_addresses_description))
                if (hasNetworkQuality) add(networkQualityText.text)
            }.joinToString(", ")
        }
    }

    private fun updateNetworkQuality(
        container: LinearLayout?,
        textView: TextView?,
        computer: PcView.ComputerObject
    ) {
        if (container == null || textView == null || isAddComputerCard(computer)) {
            container?.visibility = View.GONE
            return
        }

        val details = computer.details
        val supportsProbe = details.state == ComputerDetails.State.ONLINE &&
                details.pairState == PairingManager.PairState.PAIRED &&
                details.supportsNetworkQualityProbe()
        if (!supportsProbe) {
            container.visibility = View.GONE
            return
        }

        val endpointIdentity = details.activeAddress?.let { "${it.address}:${it.port}" }
        val result = StreamNetworkQualityStore.load(context, details.uuid, endpointIdentity)
        if (result == null) {
            container.visibility = View.GONE
            return
        }

        textView.text = context.getString(
            R.string.network_quality_card_summary,
            result.responseLatencyMs,
            result.bandwidthMbps
        )
        container.visibility = View.VISIBLE
    }

    private fun bindAvatarActions(imageView: ImageView, itemView: View, computer: PcView.ComputerObject) {
        if (isAddComputerCard(computer) || onAvatarClick == null) {
            imageView.setOnClickListener(null)
            imageView.setOnLongClickListener(null)
            imageView.isClickable = false
            imageView.isLongClickable = false
            imageView.contentDescription = null
            return
        }

        imageView.setOnClickListener { onAvatarClick?.invoke(computer.details) }
        imageView.setOnLongClickListener {
            itemView.performLongClick()
            true
        }
        imageView.contentDescription = context.getString(R.string.pc_avatar_quick_start, computer.details.name)
        imageView.isFocusable = false
    }

    @SuppressLint("SetTextI18n")
    override fun populateView(parentView: View, imgView: ImageView?, spinnerView: View?, txtView: TextView?, overlayView: ImageView?, obj: PcView.ComputerObject) {
        val accentBucket = AppTheme.activeBucket(context)
        val accentColor = UiHelper.accentColor(context)
        parentView.findViewById<ImageView>(R.id.grid_network_quality_icon)?.imageTintList =
            ColorStateList.valueOf(accentColor)
        parentView.findViewById<ImageView>(R.id.grid_route_icon)?.imageTintList =
            ColorStateList.valueOf(ColorUtils.blendARGB(PcCardDecor.textColor(context), accentColor, 0.22f))
        // 装饰层按色相桶换装（光晕/图标底；表面渐变在 populate* 里设置）
        parentView.findViewById<View>(R.id.pcIconGlow)?.background = PcCardDecor.glow(context, accentBucket)
        parentView.findViewById<View>(R.id.pcIconBg)?.background = PcCardDecor.iconBg(context, accentBucket)

        if (isAddComputerCard(obj)) {
            populateAddComputerCard(parentView, imgView!!, spinnerView!!, txtView!!, overlayView!!, accentBucket)
            return
        }

        populateComputerCard(parentView, imgView!!, spinnerView!!, txtView!!, overlayView!!, obj.details, accentBucket)
    }

    private fun populateAddComputerCard(parentView: View, imgView: ImageView, spinnerView: View, txtView: TextView, overlayView: ImageView, accentBucket: Int) {
        imgView.setImageResource(R.drawable.ic_add)
        imgView.scaleType = ImageView.ScaleType.FIT_CENTER
        imgView.alpha = 0.7f

        parentView.background = PcCardDecor.selector(context, accentBucket)
        spinnerView.visibility = View.INVISIBLE
        overlayView.visibility = View.GONE

        txtView.text = context.getString(R.string.title_add_pc)
        txtView.contentDescription = null
        txtView.alpha = 0.7f
        txtView.setTextColor(PcCardDecor.textColor(context))
    }

    private fun populateComputerCard(parentView: View, imgView: ImageView, spinnerView: View, txtView: TextView, overlayView: ImageView, details: ComputerDetails, accentBucket: Int) {
        val isOnline = details.state == ComputerDetails.State.ONLINE || hasVerifiedDirectHost(details)
        val isUnknown = !isOnline && details.state == ComputerDetails.State.UNKNOWN
        val isOffline = !isOnline && details.state == ComputerDetails.State.OFFLINE

        val hasBoxArt = details.uuid != null &&
            loadFirstAppBoxArt(imgView, details, details.state == ComputerDetails.State.ONLINE)
        if (!hasBoxArt) {
            imgView.setImageResource(R.drawable.ic_computer)
            imgView.scaleType = ImageView.ScaleType.FIT_CENTER
        }
        imgView.alpha = if (isOnline) ONLINE_ALPHA else OFFLINE_ALPHA

        parentView.background = PcCardDecor.selector(context, accentBucket)

        val isLoadingBoxArt = details.uuid != null && details.uuid in loadingUuids
        val probing = isProbing(details)
        updateSpinner(spinnerView as ImageView, !probing && (isUnknown || isLoadingBoxArt))

        val displayName = SpannableStringBuilder(details.name)
        val hasFoundationBadge = isOnline && details.sunshineVersion?.endsWith("杂鱼") == true
        if (hasFoundationBadge) {
            val badge = AppCompatResources.getDrawable(context, R.drawable.ic_foundation_verified)!!.mutate()
            badge.setTint(UiHelper.accentColor(context))
            val size = txtView.textSize.toInt().coerceAtLeast(1)
            badge.setBounds(0, 0, size, size)
            displayName.append('\u00a0').append('\uFFFC')
            displayName.setSpan(
                CenterAlignedImageSpan(badge),
                displayName.length - 1, displayName.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        txtView.text = displayName
        txtView.contentDescription = if (hasFoundationBadge) {
            context.getString(R.string.pc_name_foundation_sunshine_description, details.name)
        } else null
        txtView.alpha = if (isOffline) 0.5f else 1.0f
        txtView.setTextColor(PcCardDecor.textColor(context, disabled = isOffline))

        updateOverlay(overlayView, details, isOnline, isOffline && !probing)
    }

    private fun updateSpinner(spinnerView: ImageView, shouldShow: Boolean) {
        spinnerView.visibility = if (shouldShow) View.VISIBLE else View.INVISIBLE
        val drawable = spinnerView.drawable
        if (drawable is AnimatedVectorDrawable) {
            if (shouldShow) drawable.start() else drawable.stop()
        }
    }

    private fun updateOverlay(overlayView: ImageView, details: ComputerDetails, isOnline: Boolean, isOffline: Boolean) {
        when {
            isOffline -> {
                overlayView.setImageResource(R.drawable.ic_pc_offline)
                overlayView.alpha = 0.35f
                overlayView.visibility = View.VISIBLE
                overlayView.setPadding(0, 0, 10, 12)
                overlayView.scaleX = 1.4f
                overlayView.scaleY = 1.4f
            }
            isOnline && details.pairState == PairingManager.PairState.NOT_PAIRED -> {
                overlayView.setImageResource(R.drawable.ic_lock)
                overlayView.alpha = 1.0f
                overlayView.visibility = View.VISIBLE
                overlayView.setPadding(0, 0, 0, 0)
                overlayView.scaleX = 1.0f
                overlayView.scaleY = 1.0f
                overlayView.bringToFront()
            }
            else -> {
                overlayView.visibility = View.GONE
            }
        }
    }

    companion object {
        const val ADD_COMPUTER_UUID = "__ADD_COMPUTER__"

        private const val PREF_SHOW_UNPAIRED_DEVICES = "show_unpaired_devices"
        private const val TARGET_SIZE = 128
        private const val ONLINE_ALPHA = 0.95f
        private const val OFFLINE_ALPHA = 0.45f

        fun isAddComputerCard(obj: PcView.ComputerObject?): Boolean {
            return obj != null && ADD_COMPUTER_UUID == obj.details.uuid
        }

        private fun isUnpairedComputer(obj: PcView.ComputerObject?): Boolean {
            if (obj?.details == null) return false
            if (isAddComputerCard(obj)) return false
            return obj.details.state == ComputerDetails.State.ONLINE &&
                    obj.details.pairState == PairingManager.PairState.NOT_PAIRED
        }

        private fun applyBoxArt(imgView: ImageView, bitmap: Bitmap) {
            imgView.setImageBitmap(bitmap)
            imgView.scaleType = ImageView.ScaleType.CENTER_CROP
            imgView.clipToOutline = true
        }

        private fun loadBoxArtFromDisk(ctx: Context?, uuid: String?, useAdaptiveSampleSize: Boolean): Bitmap? {
            if (ctx == null || uuid == null) return null
            val cacheKey = HostCacheKey.fromUuid(uuid) ?: return null

            try {
                val rawAppList = CacheHelper.readInputStreamToString(
                    CacheHelper.openCacheFileForInput(ctx.cacheDir, "applist", cacheKey)
                )

                if (rawAppList.isEmpty()) return null

                val appList: List<NvApp> = NvHTTP.getAppListByReader(StringReader(rawAppList))
                if (appList.isEmpty()) return null

                val cacheDir = ctx.cacheDir
                for (app in appList) {
                    val boxArtFile = CacheHelper.openPath(false, cacheDir, "boxart", cacheKey, "${app.appId}.png")
                    if (!boxArtFile.exists() || boxArtFile.length() == 0L) continue

                    val options = BitmapFactory.Options()
                    if (useAdaptiveSampleSize) {
                        options.inJustDecodeBounds = true
                        BitmapFactory.decodeFile(boxArtFile.absolutePath, options)
                        options.inSampleSize = calculateSampleSize(options.outWidth, options.outHeight)
                        options.inJustDecodeBounds = false
                    } else {
                        options.inSampleSize = 2
                    }

                    val bitmap = BitmapFactory.decodeFile(boxArtFile.absolutePath, options)
                    if (bitmap != null) {
                        LimeLog.info("Loaded box art from disk: ${app.appName}")
                        return bitmap
                    }
                }
            } catch (e: Exception) {
                LimeLog.warning("Failed to load disk cached box art: ${e.message}")
            }

            return null
        }

        private fun calculateSampleSize(width: Int, height: Int): Int {
            var sampleSize = 1
            if (height > TARGET_SIZE || width > TARGET_SIZE) {
                val halfHeight = height / 2
                val halfWidth = width / 2
                while (halfHeight / sampleSize >= TARGET_SIZE && halfWidth / sampleSize >= TARGET_SIZE) {
                    sampleSize *= 2
                }
            }
            return sampleSize
        }
    }
}
