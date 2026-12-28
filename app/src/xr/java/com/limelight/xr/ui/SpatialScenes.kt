package com.limelight.xr.ui

import android.graphics.*
import kotlin.math.*
import kotlin.random.Random

/** Draw once on scene changes. Miniatures share the same landscape and seed. */
internal class SpatialScenes {
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG)
    private val miniatures = arrayOfNulls<Bitmap>(5)
    private lateinit var rng: Random

    fun preview(c: Canvas, scene: Int, bounds: RectF) {
        val image = miniatures[scene] ?: Bitmap.createBitmap(224, 150, Bitmap.Config.ARGB_8888).also {
            val canvas = Canvas(it)
            canvas.scale(224f / 1536, 150f / 1024)
            draw(canvas, scene, true)
            miniatures[scene] = it
        }
        c.drawBitmap(image, null, bounds, brush)
    }

    private fun paint(rgb: Int, alpha: Int = 255): Paint {
        brush.shader = null
        brush.style = Paint.Style.FILL
        brush.color = rgb or Color.BLACK
        brush.alpha = alpha
        return brush
    }

    private fun Canvas.haze(x: Float, y: Float, radius: Float, rgb: Int, opacity: Int) {
        val center = paint(rgb, opacity).color
        brush.shader = RadialGradient(x, y, radius, center, rgb and 0xffffff, Shader.TileMode.CLAMP)
        brush.alpha = 255
        drawCircle(x, y, radius, brush)
        brush.shader = null
    }

    fun draw(c: Canvas, scene: Int, small: Boolean = false) = with(c) {
        rng = Random(1729 + scene)
        val colors = when (scene) {
            1 -> intArrayOf(0x090b26, 0x352761, 0x141a38)
            2 -> intArrayOf(0x231534, 0xb35b79, 0x301734)
            3 -> intArrayOf(0x261b44, 0xbb5368, 0xffae66)
            else -> intArrayOf(0x071028, 0x155069, 0x79c8bd)
        }.map { it or Color.BLACK }.toIntArray()
        paint(0).shader = LinearGradient(0f, 0f, 0f, 640f, colors, null, Shader.TileMode.CLAMP)
        drawRect(0f, 0f, 1536f, 1024f, brush)
        val x = if (scene == 3 || scene == 1) 1110f else 411f
        val y = if (scene == 3) 431f else 304f
        val light = when (scene) { 1 -> 0xb9adff; 2 -> 0xffc0cc; 3 -> 0xffb55a; else -> 0x88f5ec }
        haze(x,y,415f,light,115)
        if (scene == 1) {
            for (i in 0..55) {
                val u = i * 30f
                val v = 650 - u * .31f + 60 * sin(u * .007f)
                haze(u, v + rng.nextInt(-95,95), rng.nextInt(80,198).toFloat(),
                    if (i % 3 == 0) 0x509be7 else 0xc57ada, 34)
            }
        }
        repeat(if (small) 60 else if (scene == 1) 3000 else 320) {
            val sx = rng.nextFloat()*1536
            val sy = rng.nextFloat() * (if (scene == 1) 1024 else 480)
            val r = rng.nextFloat().pow(6)*1.7f + .35f
            drawCircle(sx,sy,r,paint(0xfff5ee,rng.nextInt(60,224)))
            if (r > 2f) {
                haze(sx,sy,13f,light,124)
                drawOval(sx-1,sy-7,sx+1,sy+7,paint(0xfff8eb,202))
                drawOval(sx-5,sy-.8f,sx+5,sy+.8f,brush)
            }
        }
        val radius = when (scene) { 1 -> 119f; 2 -> 96f; 3 -> 85f; else -> 63f }
        val disc = RectF(x-radius,y-radius,x+radius,y+radius)
        if (scene == 1) {
            save()
            rotate(-23f,x,y)
            val orbit = RectF(x-240,y-39,x+240,y+39)
            paint(0xe5b5ee,170).style = Paint.Style.STROKE
            brush.strokeWidth = 9f
            drawArc(orbit,180f,180f,false,brush)
            brush.style = Paint.Style.FILL
            brush.shader = RadialGradient(x-54,y-64,182f, intArrayOf(0xffefc2fa.toInt(),0xff7363c5.toInt(),0xff131335.toInt()),null,Shader.TileMode.CLAMP)
            drawOval(disc,brush)
            for (i in 0..4) {
                paint(0xffd7ed,210-i*28).style = Paint.Style.STROKE
                brush.strokeWidth = if (i == 1) 8f else 2f
                drawArc(orbit,0f,180f,false,brush)
                orbit.inset(-10f,-3f)
            }
            restore()
        } else {
            paint(0).shader = LinearGradient(x,y-radius,x,y+radius,Color.WHITE,light or Color.BLACK,Shader.TileMode.CLAMP)
            drawOval(disc,brush)
            repeat(35) {
                val sx = rng.nextFloat()*1536
                val sy = rng.nextFloat()*230+255
                drawOval(sx-160,sy,sx+160,sy+rng.nextFloat()*7,paint(light,39))
            }
            val night = scene == 4
            val ridges = when(scene) {
                2 -> intArrayOf(0x834462,0x562950,0x331932,0x1d1126)
                3 -> intArrayOf(0xc16a66,0x91405a,0x54244b,0x24152f)
                else -> intArrayOf(0x326877,0x1d475c,0x103043,0x091c31)
            }
            ridges.forEachIndexed { i, rgb ->
                val path = Path()
                path.moveTo(0f,1024f)
                var drift = 0f
                for (u in 0..1536 step 4) {
                    drift = drift * .94f + rng.nextFloat()*10-5
                    val v = (if(night) 528+i*42 else 542+i*94) + drift + 49*sin(u*.009f+i*2) +
                        15*sin(u*.025f-i) - abs(u-800)*.126f
                    path.lineTo(u.toFloat(),v)
                    if (i == 3 && !small) {
                        val h = 6f + rng.nextFloat().pow(4)*54
                        for (j in 1..3) {
                            val w = h*j*.053f
                            drawOval(u-w,v-h+j*h*.16f,u+w,v+1,paint(rgb))
                        }
                    }
                }
                path.lineTo(1536f,1024f)
                drawPath(path,paint(rgb))
            }
            if (night) {
                paint(0).shader = LinearGradient(0f,633f,0f,910f,0xff265161.toInt(),0xff051327.toInt(),Shader.TileMode.CLAMP)
                drawRect(0f,633f,1536f,1024f,brush)
                repeat(if (small) 100 else 1700) {
                    val sy = rng.nextFloat()*320+633
                    val sx = if(it%3 == 0) x+(rng.nextFloat()-.5f)*(sy-470)*.65f else rng.nextFloat()*1536
                    val a = (1-abs(sx-x)/140).coerceIn(0f,1f)
                    drawOval(sx-15,sy,sx+rng.nextFloat()*55,sy+2,paint(0xacfaff,(16+145*a*a*rng.nextFloat()).toInt()))
                }
            }
            if (scene == 2) blossom(small)
            if (scene == 3) repeat(9) {
                val u = 805f+it*23
                val v = 382f+sin(it*.7f)*14-it*4
                val bird = Path()
                bird.moveTo(u-10,v-6)
                bird.quadTo(u-3,v-6,u,v)
                bird.quadTo(u+5,v-8,u+12,v-8)
                bird.lineTo(u,v+3)
                drawPath(bird,paint(0x4e2444))
            }
        }
        // Fade the edge of the fixed environment quad into the unlit surround.
        paint(0).shader = RadialGradient(768f,512f,793f,
            intArrayOf(0x25050011,0x01050011,0xb3000000.toInt()), floatArrayOf(0f,.53f,1f),Shader.TileMode.CLAMP)
        drawRect(0f,0f,1536f,1024f,brush)
        brush.shader = null
    }

    private fun Canvas.blossom(small: Boolean) {
        fun branch(x: Float, y: Float, angle: Float, length: Float, depth: Int) {
            val u = x + cos(angle)*length
            val v = y + sin(angle)*length
            paint(0x2a142c).strokeWidth = .6f + depth*depth*.72f
            drawLine(x,y,u,v,brush)
            if (depth > 0) {
                branch(u,v,angle+rng.nextFloat()*.65f-.24f,length*.76f,depth-1)
                branch(u,v,angle-rng.nextFloat()*.95f,length*.67f,depth-1)
            } else repeat(if (small) 3 else 14) {
                val px = u + rng.nextFloat()*58-29
                val py = v + rng.nextFloat()*48-24
                drawCircle(px,py,rng.nextFloat()*7+2,paint(when(it%3){
                    0 -> 0xc34270
                    1 -> 0xff8fa3
                    else -> 0xffd1db
                },190))
            }
        }
        branch(-16f,538f,-1.23f,178f,7)
        branch(-15f,211f,-.18f,175f,7)
        branch(1544f,430f,3.98f,163f,7)
        repeat(if(small) 30 else 160) {
            val x = rng.nextFloat()*1536
            val y = rng.nextFloat()*850
            save()
            rotate(rng.nextFloat()*150,x,y)
            drawOval(x-6,y-2.6f,x+6,y+2.6f,paint(0xffb6cd,rng.nextInt(65,233)))
            restore()
        }
    }
}
