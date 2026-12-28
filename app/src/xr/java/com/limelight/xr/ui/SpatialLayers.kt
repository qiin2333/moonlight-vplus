package com.limelight.xr.ui

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.Shader


/** Render-thread-only canvas cache. The native hit boxes are also the drawing bounds. */
internal class SpatialLayers @JvmOverloads constructor(private val zh: Boolean, private val preview: Boolean = false) {
    private val bitmaps = arrayOfNulls<Bitmap>(6)
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        textAlign = Paint.Align.CENTER
    }
    private val scenes = SpatialScenes()
    private val medium = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    // V+ night shell palette, kept dark even when Android is in light mode.
    private val accent = 0xffff8fa3.toInt()
    private val muted = 0xffc9d0d8.toInt()
    private val base = 0xff1c1d22.toInt()
    private val tile = 0xff303037.toInt()
    private fun t(cn: String, en: String) = if (zh) cn else en
    // IDs match vplus::Button in Controls.h.
    private val labels = if (zh) arrayOf("", "屏幕", "环境", "输入", "回正", "收起", "退出", "拖动屏幕", "×",
        "宽度", "距离", "恢复默认布局", "星海", "纯黑", "动态背光", "射线鼠标", "仅操作菜单", "取消", "断开并返回", "立体", "2D 大屏", "AI 转 3D", "强度",
        "分屏", "整屏", "双屏", "三屏", "放大 1", "放大 2", "放大 3", "透视", "手势优先", "头部瞄准", "灵敏度", "樱月", "暮光", "静夜", "性能", "独立双流", "左右互换")
    else arrayOf("", "Screen", "Scene", "Input", "Center", "Hide", "Exit", "Move screen", "×",
        "Width", "Distance", "Reset layout", "Stars", "Black", "Glow", "Pointer", "Menus only", "Cancel", "Disconnect", "Stereo", "2D screen", "AI stereo", "Strength",
        "Split", "Whole", "Dual", "Triple", "Focus 1", "Focus 2", "Focus 3", "Room", "Hands first", "Head aim", "Sensitivity", "Bloom", "Dusk", "Lake", "Stats", "Two feeds", "Swap sides")

    fun draw(d: IntArray): Bitmap {
        val kind = d[0]
        val bitmap = bitmaps[kind] ?: when (kind) {
            1 -> Bitmap.createBitmap(1536, 1024, Bitmap.Config.ARGB_8888)
            2 -> Bitmap.createBitmap(1200, 720, Bitmap.Config.ARGB_8888)
            5 -> Bitmap.createBitmap(864, 456, Bitmap.Config.ARGB_8888)
            4 -> Bitmap.createBitmap(16, 128, Bitmap.Config.ARGB_8888)
            else -> Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        }.also { bitmaps[kind] = it }
        bitmap.eraseColor(Color.TRANSPARENT)
        with(Canvas(bitmap)) {
            // Canvas starts at top left, GLES texture row zero is at the bottom.
            scale(1f, -1f, 0f, height / 2f)
            when (kind) {
                1 -> scenes.draw(this, d[1])
                2 -> toolbar(d)
                5 -> performance(d)
                4 -> {
                    ink.shader = LinearGradient(0f,0f,0f,128f,0xdcff8fa3.toInt(),
                        0x25ff8fa3, Shader.TileMode.CLAMP)
                    drawPaint(ink)
                    ink.shader = null
                }
                else -> {
                    ink.style = Paint.Style.STROKE
                    ink.strokeWidth = 12f
                    ink.color = 0xcc21161e.toInt()
                    drawCircle(48f, 48f, 31f, ink)
                    ink.strokeWidth = 6f
                    ink.color = Color.WHITE
                    drawCircle(48f, 48f, 31f, ink)
                    ink.style = Paint.Style.FILL
                    ink.color = accent
                    drawCircle(48f, 48f, if (d[1] != 0) 24f else 11f, ink)
                }
            }
        }
        return bitmap
    }

    private fun Canvas.panel(x: Float, y: Float, w: Float, h: Float) {
        box(x,y,w,h,0x58ffffff,42f)
        ink.shader = LinearGradient(x,y,x+w,y+h,
            intArrayOf(0xff342933.toInt(),0xff23242b.toInt(),base),floatArrayOf(0f,.37f,1f),Shader.TileMode.CLAMP)
        box(x+2,y+2,w-4,h-4,Color.WHITE,40f)
        ink.shader = null
    }

    private fun Canvas.sceneCard(id: Int, x: Float, y: Float, w: Float, fg: Int) {
        val area = RectF(x+11,y+11,x+w-11,y+102)
        save()
        clipPath(Path().apply { addRoundRect(area,16f,16f,Path.Direction.CW) })
        when (id) {
            13 -> drawColor(Color.BLACK)
            30 -> {
                ink.shader = LinearGradient(x,y,x+w,y+95,0xff555563.toInt(),0xff202126.toInt(), Shader.TileMode.CLAMP)
                drawRect(area,ink)
                ink.shader = null
                ink.style = Paint.Style.STROKE
                ink.strokeWidth = 4f
                ink.color = Color.WHITE
                drawOval(area.centerX()-32,area.centerY()-16,area.centerX()+32,area.centerY()+16,ink)
                drawCircle(area.centerX(),area.centerY(),9f,ink)
                ink.style = Paint.Style.FILL
            }
            else -> scenes.preview(this, if (id == 12) 1 else id-32, area)
        }
        restore()
        label(if(id == 30 && fg == disabledText) t("不可用","Off") else labels[id], x+w/2, y+131, 30f, fg)
    }

    private val disabledText = 0xff98949d.toInt()

    private fun Canvas.box(x: Float, y: Float, w: Float, h: Float, color: Int, radius: Float = 26f) {
        ink.color = color
        drawRoundRect(x, y, x+w, y+h, radius, radius, ink)
    }

    private fun Canvas.label(text: String, x: Float, y: Float, size: Float, color: Int = Color.WHITE) {
        ink.color = color
        ink.textSize = size
        ink.typeface = medium
        drawText(text, x, y - (ink.ascent() + ink.descent()) / 2, ink)
    }

    private fun Canvas.icon(id: Int, x: Float, y: Float, color: Int) {
        ink.color = color
        ink.style = Paint.Style.STROKE
        ink.strokeWidth = 4f
        fun line(a: Int,b: Int,c: Int,d: Int) = drawLine(x+a,y+b,x+c,y+d,ink)
        when (id) {
            1 -> { drawRoundRect(x-25,y-18,x+25,y+12,5f,5f,ink); line(-12,20,12,20) }
            2 -> {
                drawArc(x-22,y-21,x+19,y+20,16f,242f,false,ink)
                drawArc(x-5,y-30,x+32,y+5,114f,94f,false,ink)
                line(15,-22,15,-8)
                line(8,-15,22,-15)
            }
            3 -> { line(-16,-20,-9,20); line(-16,-20,21,-3); line(21,-3,3,1); line(3,1,-9,20) }
            4 -> { drawCircle(x,y,18f,ink); line(0,-26,0,-12); line(0,12,0,26); line(-26,0,-12,0); line(12,0,26,0) }
            5 -> { line(-19,-12,0,5); line(0,5,19,-12); line(-12,17,12,17) }
            23 -> {
                drawRoundRect(x-26,y-17,x+26,y+17,5f,5f,ink)
                line(0,-17,0,17)
            }
            19 -> {
                line(-22,-10,0,-22); line(0,-22,22,-10); line(-22,-10,0,1); line(0,1,22,-10)
                line(-22,-10,-22,12); line(22,-10,22,12); line(0,1,0,23)
                line(-22,12,0,23); line(0,23,22,12)
            }
            37 -> {
                line(-23,15,-23,-14)
                line(-23,15,23,15)
                line(-15,4,-6,-6)
                line(-6,-6,3,0)
                line(3,0,19,-17)
            }
            6 -> { drawArc(x-20,y-20,x+20,y+20,-60f,300f,false,ink); line(0,-23,0,1) }
        }
        ink.style = Paint.Style.FILL
    }

    // Values are reported over the previous window. Missing data must not look like zero latency.
    private fun Canvas.performance(d: IntArray) {
        fun value(i: Int, unit: String = "") = if (d[i] < 0) "—" else d[i].toString() + unit
        fun decimal(i: Int, scale: Int, unit: String) = if (d[i] < 0) "—" else
            String.format(java.util.Locale.ROOT, "%.2f", d[i].toDouble() / scale) + unit
        fun ms(i: Int) = decimal(i, 1000, " ms")
        box(0f,0f,864f,456f,0xee1c1d22.toInt(),36f)
        box(25f,19f,79f,49f,0x36ff8fa3,17f)
        label("V+",64f,43f,32f,accent)
        val mode = when (d[8]) {
            1 -> t("估算深度","Depth")
            2 -> "AI 3D"
            3 -> t("AI 降频","AI reduced")
            4 -> t("AI 节能","AI eco")
            else -> "2D"
        }
        ink.textAlign = Paint.Align.LEFT
        label(if(d[20] == 1) t("手机测试","Phone test") else if (preview) t("预览性能","Preview") else t("实时性能","Performance"),124f,43f,32f)
        ink.textAlign = Paint.Align.RIGHT
        val status = if(d[1] < 0) t("采样中","Sampling") else
            mode + "    " + value(9,"p") + "    " + value(4," Hz")
        label(status,831f,43f,28f,accent)
        ink.textAlign = Paint.Align.CENTER
        fun cell(index: Int, title: String, text: String, warn: Boolean = false) {
            val x = 152f + index%3 * 280f
            val y = 119f + index/3 * 88f
            box(x-135,y-40,270f,81f,0x14ffffff,17f)
            label(title,x,y-18,24f,muted)
            label(text,x,y+16,33f,if(warn) accent else Color.WHITE)
        }
        cell(0,t("接收帧率","Received"),value(15," fps"))
        cell(1,t("取帧率","Latched"),value(2," fps"))
        cell(2,if(preview) t("预览循环","Preview loop") else t("XR 循环","XR loop"),value(3," Hz"))
        cell(3,t("网络往返","Network RTT"),value(14," ms"))
        cell(4,t("平均解码","Decode avg"),ms(16))
        cell(5,t("网络丢帧","Frame loss"),decimal(17,100,"%"),d[17]>0)
        cell(6,t("通知到取帧","Ready to latch"),ms(12))
        cell(7,t("帧处理 P95","Frame work P95"),ms(5),d[4]>0 && d[5]*d[4]>1000000)
        cell(8,t("视频 GPU P95","Video GPU P95"),ms(6),d[4]>0 && d[6]*d[4]>1000000)
        cell(9,t("慢帧间隔","Long intervals"),value(7),d[7]>0)
        cell(10,t("合并通知","Coalesced"),value(13))
        if (d.getOrNull(23)?.let { it > 0 } == true) cell(11,t("副屏绘制 / 上限","Side / cap"),value(22)+" / "+value(23," fps"))
        else if (d[8] in 1..4) cell(11,t("深度图年龄","Depth age"),value(11," ms"))
        else cell(11,t("背光更新","Light updates"),value(10," Hz"))
    }

    private fun Canvas.toolbar(d: IntArray) {
        val tab = d[1]
        val columns = d[13]
        val zoom = d[14]
        val side = d[22]
        val room = d[15] == 1
        val hands = d[18] == 1
        val aim = d[19] == 1
        panel(0f,530f,1200f,188f)
        val hint = when {
            d[21] < 0 -> t("性能面板不可用，可再次点按重试", "Stats unavailable. Tap Stats to retry.")
            d[12] >= 5 && tab != 19 -> t("已回到 2D，请在立体面板查看原因", "Back in 2D. Open Stereo for details.")
            d[9] == 0 -> t("正在连接主机…", "Connecting…")
            preview && aim && tab == 3 -> t("开启体感或转头，收起菜单开始瞄准","Enable Gyro or Look, then hide the menu to aim")
            preview && tab == 19 -> t("开启 AI 后，点上方双眼切换左右眼","With AI enabled, tap Both eyes to compare views")
            preview -> t("轻触选择，按住拖动。开启转头后可滑动视角", "Tap to select, hold to drag. Enable Look to pan.")
            aim && tab == 3 -> t("收起菜单开始瞄准，打开菜单暂停", "Hide the menu to aim. Open it to pause.")
            else -> null
        }
        if (hint != null) label(hint,600f,685f,27f,muted)
        else {
            fun help(x: Float, key: String, action: String) {
                ink.textSize = 25f
                ink.typeface = medium
                val w = ink.measureText(key)+32
                val a = ink.measureText(action)
                val start = x-(w+a+15)/2
                box(start,665f,w,40f,0x28ff8fa3,14f)
                label(key,start+w/2,685f,25f,accent)
                label(action,start+w+15+a/2,685f,25f,muted)
            }
            help(222f,if(hands) t("捏食指","Pinch index") else t("扳机","Trigger"),t("选择","Select"))
            help(600f,if(hands) t("捏中指","Pinch middle") else "A / X",t("切换菜单","Menu"))
            help(978f,if(hands) t("长捏中指","Hold middle") else t("长按 A / X","Hold A / X"),t("回正","Center"))
        }
        if (tab != 0) {
            panel(80f,4f,1040f,428f)
            box(124f,33f,91f,57f,0x28ff8fa3,21f)
            label("V+",169f,61f,36f,accent)
            ink.textAlign = Paint.Align.LEFT
            label(labels[tab],238f,61f,40f)
            ink.textAlign = Paint.Align.CENTER
            when (tab) {
                19 -> {
                    val status = when (d[12]) {
                        1 -> t("正在估算深度，暂时显示 2D", "Estimating depth in 2D")
                        2 -> t("每眼 900p，目标每秒更新 20 次", "900p per eye, targeting 20 updates/s")
                        3 -> t("已降低负载，目标每秒更新 10 次", "Reduced load, targeting 10 updates/s")
                        4 -> t("节能模式下每眼 720p，每秒更新 8 次", "720p per eye, targeting 8 updates/s")
                        5 -> t("持续超时，已恢复 2D。可手动重试", "Back in 2D. Tap AI stereo to retry.")
                        6 -> t("深度处理不可用，已恢复 2D", "Stereo unavailable. Back in 2D.")
                        else -> t("快速转身时可能出现拖影", "Fast motion can cause ghosting")
                    }
                    label(status, 600f, 371f, 32f, if (d[12]>=5) 0xffffc486.toInt() else muted)
                }
                2 -> {
                    val message = when {
                        room -> t("由头显显示周围环境", "Your headset provides the room view")
                        d[7] == 0 -> t("纯黑环境已关闭背光", "Lighting is off in Black")
                        d[6] < 0 -> t("当前设备无法开启动态背光", "Dynamic lighting unavailable")
                        else -> null
                    }
                    if (message != null) label(message,600f,342f,30f,muted)
                }
                23 -> {
                    val note = when {
                        side == -3 -> t("主机未提供应用实例，无法安全加入", "Host session identity unavailable")
                        side == -2 -> t("未识别到另一台显示器，请先在游戏库指定主屏", "Select a primary display in the library first")
                        side < 0 -> t("副屏连接中断，点独立双流重试", "Second feed unavailable. Tap Two feeds to retry")
                        side == 1 -> t("正在连接另一台显示器，再次点按取消", "Connecting to another display. Tap again to cancel")
                        side == 2 -> {
                            val owner = if (d[23] == 0) t("主屏", "Main") else t("副屏", "Side")
                            t("当前操作$owner，副屏上限 ${d[24]} FPS，点按画面切换",
                              "$owner active, side capped at ${d[24]} FPS. Tap to switch")
                        }
                        columns == 1 -> t("将同一条桌面流等分为多个窗口，分屏时关闭立体和头瞄", "Splitting one stream turns off stereo and head aim")
                        zoom == 0 -> t("选择一个分区放大，鼠标仍指向原桌面", "Choose a panel to enlarge it")
                        else -> t("再次点按已选分区，回到全部窗口", "Tap the selected panel again to show all")
                    }
                    label(note, 600f, 367f, 31f, muted)
                }
                3 -> {
                    val source = if (preview) t("触控射线","Touch ray") else if (hands) t("正在使用手势", "Using hands") else t("正在使用控制器", "Using controllers")
                    label(if (!preview && d[17] < 0) t("当前设备未提供手势", "Hands unavailable") else source, 756f, 253f, 29f, muted)
                    if (!aim) label(if(preview) t("轻触左击，开启右键后轻触右击","Tap to click. Enable Right click for secondary clicks.") else t("扳机左键，握把右键。头部瞄准会回到整屏。", "Trigger clicks and grip right-clicks. Aim uses the whole screen."),
                        600f, 358f, 30f, muted)
                }
                6 -> {
                    label(t("断开串流并返回游戏库？", "Disconnect and return to the library?"), 600f, 148f, 40f)
                    label(t("主机上的游戏将继续运行。", "The game will keep running on the PC."), 600f, 214f, 32f, muted)
                }
            }
        }
        for (i in 25 until d.size step 5) {
            val id = d[i]
            val x = d[i+1].toFloat()
            val y = d[i+2].toFloat()
            val w = d[i+3].toFloat()
            val h = d[i+4].toFloat()
            val cx = x + w/2
            val cy = y + h/2
            val focus = d[2] == id || d[3] == id
            val disabled = (id == 30 && d[16] == 0) || (id == 31 && d[17] < 0)
            val active = (id == 38 && side > 0) || (id == 37 && d[21] == 1) || (!room && id in 34..36 && id-32 == d[7]) || tab == id || (side <= 0 && id == 23 + columns) || (zoom > 0 && id == 26 + zoom) ||
                (id == 30 && room) || (id == 31 && d[17] == 1) || (id == 32 && aim) || (id == 20 && d[10] == 0) || (id == 21 && d[10] == 1) || (!room && id == 12 && d[7] == 1) || (!room && id == 13 && d[7] == 0) ||
                (!aim && id == 15 && d[8] == 1) || (!aim && id == 16 && d[8] == 0)
            val dock = id == 37 || id in 1..6 || id == 19 || id == 23
            val bg = when {
                disabled -> 0xff28282c.toInt()
                active -> 0xff593240.toInt()
                id == 18 -> 0xff89394a.toInt()
                focus -> 0xff49454f.toInt()
                dock -> Color.TRANSPARENT
                else -> tile
            }
            val fg = when {
                disabled -> disabledText
                active || (dock && focus) -> accent
                else -> 0xfff7f3f7.toInt()
            }
            if (focus && !disabled || active) {
                box(x,y,w,h, if (focus) Color.WHITE else accent)
                box(x+4,y+4,w-8,h-8,bg,22f)
            } else box(x+4,y+4,w-8,h-8,bg,22f)
            when (id) {
                12,13,30,34,35,36 -> sceneCard(id,x,y,w,fg)
                in 1..6, 19, 23, 37 -> {
                    icon(id,cx,cy-23,fg)
                    label(labels[id],cx,cy+26,30f,fg)
                }
                7 -> {
                    box(cx-142,cy-3,36f,6f,accent)
                    label(labels[id],cx,cy,28f,fg)
                    box(cx+106,cy-3,36f,6f,accent)
                }
                9,10,14,22,33 -> {
                    val ratio = when (id) {
                        33 -> (d[20]-2)/18f
                        22 -> (d[11]-5)/95f
                        9 -> (d[4]-65)/70f
                        10 -> (d[5]-15)/15f
                        else -> d[6]/100f
                    }
                    val value = when (id) {
                        33 -> d[20].toString()+" px/°"
                        22 -> d[11].toString()+"%"
                        9 -> d[4].toString()+"%"
                        10 -> (d[5]/10f).toString()+" m"
                        else -> d[6].toString()+"%"
                    }
                    label(labels[id], 222f, cy-18, 30f, muted)
                    label(value, 222f, cy+19, 34f)
                    box(x+30,cy-5,w-60,10f,base)
                    box(x+30,cy-5,(w-60)*ratio,10f,accent)
                    ink.color = accent
                    drawCircle(x+30+(w-60)*ratio,cy,21f,ink)
                    ink.color = base
                    drawCircle(x+30+(w-60)*ratio,cy,8f,ink)
                }
                else -> {
                    val text = when {
                        disabled -> t("手势不可用", "No hands")
                        side == 2 && id == 27 -> t("聚焦主屏", "Focus main")
                        side == 2 && id == 28 -> t("聚焦副屏", "Focus side")
                        else -> labels[id]
                    }
                    label(text,cx,cy,if (id == 8) 52f else 32f,if (disabled) muted else fg)
                }
            }
        }
    }
}
