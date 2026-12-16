package cn.tingxu.lab

import android.app.Activity
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.*
import android.content.res.ColorStateList
import android.view.*
import android.widget.*
import android.text.TextUtils

/** All coordinates below are in 24-unit view boxes. Decorative glyphs have no focus stop. */
class Glyph(val kind:String,val tint:Int):Drawable(){
    val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{strokeJoin=Paint.Join.ROUND;strokeCap=Paint.Cap.ROUND}
    override fun draw(c:Canvas){
        val b=bounds
        c.save();c.translate(b.left.toFloat(),b.top.toFloat());c.scale(b.width()/24f,b.height()/24f)
        p.color=tint;p.style=Paint.Style.STROKE;p.strokeWidth=1.9f
        fun line(vararg xy:Int){for(i in 2 until xy.size step 2)c.drawLine(xy[i-2].toFloat(),xy[i-1].toFloat(),xy[i].toFloat(),xy[i+1].toFloat(),p)}
        fun circle(x:Int,y:Int,r:Float){c.drawCircle(x.toFloat(),y.toFloat(),r,p)}
        fun fill(){p.style=Paint.Style.FILL}
        fun rect(x:Int,y:Int,w:Int,h:Int,r:Float){c.drawRoundRect(x.toFloat(),y.toFloat(),(x+w).toFloat(),(y+h).toFloat(),r,r,p)}
        when(kind){
            "wave"->{p.strokeWidth=2.4f;for((i,h) in listOf(2,6,10,5,2).withIndex())line(2+i*5,12-h,2+i*5,12+h)}
            "queue"->{for(y in 6..18 step 6)line(10,y,21,y);line(2,6,4,8,7,4);line(3,12,5,12);line(3,18,5,18)}
            "contacts"->{circle(9,8,3.6f);c.drawArc(2f,14f,16f,26f,180f,180f,false,p);c.drawArc(10f,4.5f,18f,11.5f,-65f,130f,false,p);c.drawArc(10f,14f,22f,26f,-80f,80f,false,p)}
            "gear"->{circle(12,12,7.6f);circle(12,12,3f);p.strokeWidth=3f;repeat(8){line(12,2,12,4);c.rotate(45f,12f,12f)}}
            "back"->line(15,4,7,12,15,20)
            "next"->line(9,6,15,12,9,18)
            "locate"->{circle(12,12,7.5f);line(12,2,12,6);line(12,18,12,22);line(2,12,6,12);line(18,12,22,12);fill();circle(12,12,2.4f)}
            "plus"->{line(5,12,19,12);line(12,5,12,19)}
            "search"->{circle(10,10,6.7f);line(15,15,21,21)}
            "filter"->{line(3,7,6,7);circle(9,7,2.6f);line(12,7,21,7);line(3,17,12,17);circle(15,17,2.6f);line(18,17,21,17)}
            "more"->{fill();for(x in listOf(5,12,19))circle(x,12,1.85f)}
            "edit"->{line(4,16,17,3,21,7,8,20,3,21,4,16);line(14,6,18,10);line(14,21,21,21)}
            "share"->{line(5,10,3,10,3,21,21,21,21,10,19,10);line(7,7,12,2,17,7);line(12,3,12,15)}
            "clear"->{line(6,6,18,18);line(18,6,6,18)}
            "check"->line(4,12,10,18,20,6)
            "play"->{fill();c.drawPath(Path().apply{moveTo(6f,3f);lineTo(21f,12f);lineTo(6f,21f);close()},p)}
            "pause"->{fill();rect(5,4,5,16,1f);rect(14,4,5,16,1f)}
            "rewind","skip"->{
                c.save();if(kind=="skip")c.scale(-1f,1f,12f,12f)
                c.drawArc(3f,4f,21f,22f,-112f,313f,false,p);line(11,1,7,5,12,7);c.restore()
                fill();p.textSize=11f;p.typeface=Typeface.DEFAULT_BOLD;p.textAlign=Paint.Align.CENTER;c.drawText("5",12f,17.5f,p)
            }
            "history"->{circle(12,12,9f);line(12,7,12,13,16,15)}
            "refresh"->{c.drawArc(3f,3f,21f,21f,-43f,305f,false,p);line(19,2,19,8,13,8)}
            "phone"->c.drawPath(Path().apply{moveTo(4f,3f);lineTo(8f,3f);lineTo(10f,8f);lineTo(7f,10f);quadTo(9f,15f,14f,17f);lineTo(16f,14f);lineTo(21f,16f);lineTo(21f,20f);quadTo(20f,23f,13f,20f);quadTo(3f,15f,2.5f,5f);close()},p)
            "chat"->{rect(2,4,20,14,5f);line(6,18,5,22,11,18);fill();for(x in 7..17 step 5)circle(x,11,1.2f)}
            "star"->{fill();val path=Path();repeat(10){val a=it*Math.PI/5;val r=if(it%2==0)11 else 5;val x=(12+r*Math.sin(a)).toFloat();val y=(12-r*Math.cos(a)).toFloat();if(it==0)path.moveTo(x,y)else path.lineTo(x,y)};path.close();c.drawPath(path,p)}
            "folder"->{line(2,7,2,4,9,4,11,7,22,7,22,20,2,20,2,7)}
        }
        c.restore()
    }
    override fun setAlpha(alpha:Int){p.alpha=alpha}
    override fun setColorFilter(filter:ColorFilter?){p.colorFilter=filter}
    @Deprecated("Deprecated in Java") override fun getOpacity()=PixelFormat.TRANSLUCENT
}

open class Studio:Activity(){
    val dark get()=resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK==Configuration.UI_MODE_NIGHT_YES
    fun tone(a:Int,b:Int)=(if(dark)b else a) or Color.BLACK
    val paper get()=tone(0xF3F4F8,0x101114)
    val sheet get()=tone(0xFFFFFF,0x1E2026)
    val ink get()=tone(0x181C27,0xF2F3FA)
    val gray get()=tone(0x565F71,0xB6BED1)
    val accent get()=tone(0x244EC0,0x9FB8FF)
    val orange get()=tone(0x994307,0xFFB77E)
    val soft get()=tone(0xE5ECFF,0x273457)
    val edge get()=tone(0xDFE2EA,0x373B46)
    val inverse get()=tone(0xFFFFFF,0x101732)
    val danger get()=tone(0xB12632,0xFF949C)
    val roomy get()=resources.configuration.screenWidthDp>=520
    val large get()=resources.configuration.fontScale>1.29f
    fun dp(v:Int)=(resources.displayMetrics.density*v+.5f).toInt()
    fun View.pad(x:Int,y:Int){setPadding(dp(x),dp(y),dp(x),dp(y))}
    fun txt(s:String,size:Int=15,color:Int=ink,bold:Boolean=false)=TextView(this).apply{
        text=s;textSize=size.toFloat();setTextColor(color);setLineSpacing(dp(2).toFloat(),1f)
        if(bold)typeface=Typeface.DEFAULT_BOLD
        pad(0,3)
    }
    fun TextView.trimTo(n:Int=1){maxLines=n;ellipsize=TextUtils.TruncateAt.END}
    fun box()=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL}
    fun row()=LinearLayout(this).apply{gravity=Gravity.CENTER_VERTICAL}
    fun LinearLayout.cell(view:View,w:Float=1f){addView(view,LinearLayout.LayoutParams(0,-2,w))}
    fun LinearLayout.gap(n:Int=12){addView(Space(context),if(orientation==LinearLayout.HORIZONTAL)dp(n) else 1,if(orientation==LinearLayout.VERTICAL)dp(n) else 1)}
    fun LinearLayout.rule(inset:Int=0){addView(View(context).apply{setBackgroundColor(edge)},LinearLayout.LayoutParams(-1,1).apply{leftMargin=dp(inset)})}
    fun bg(c:Int,r:Int=16)=GradientDrawable().apply{setColor(c);cornerRadius=dp(r).toFloat()}
    fun View.tap(color:Int=Color.TRANSPARENT,r:Int=13,action:()->Unit){
        background=RippleDrawable(ColorStateList.valueOf(0x277E8DC9),bg(color,r),bg(Color.WHITE,r))
        isFocusable=true;setOnClickListener{action()}
    }
    fun button(s:String,primary:Boolean=false,action:()->Unit)=txt(s,16,if(primary)inverse else accent,true).apply{
        gravity=Gravity.CENTER;minHeight=dp(50);pad(8,8)
        tap(if(primary)accent else Color.TRANSPARENT,16,action)
    }
    fun glyph(kind:String,color:Int=accent,size:Int=22)=ImageView(this).apply{
        setImageDrawable(Glyph(kind,color));layoutParams=LinearLayout.LayoutParams(dp(size),dp(size))
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    fun icon(kind:String,label:String,color:Int=accent,base:Int=Color.TRANSPARENT,action:()->Unit)=ImageView(this).apply{
        contentDescription=label;setImageDrawable(Glyph(kind,color));pad(13,13)
        layoutParams=LinearLayout.LayoutParams(dp(48),dp(48));tap(base,24,action)
    }
    fun field(value:String,placeholder:String)=EditText(this).apply{
        textSize=17f;hint=placeholder;setTextColor(ink);setHintTextColor(gray);minHeight=dp(52)
        setText(value);setSelection(text.length);background=bg(paper,12);pad(12,10)
    }
    fun panelBody()=box().apply{pad(18,10)}
    fun options(vararg items:String)=Spinner(this).apply{
        adapter=ArrayAdapter(this@Studio,android.R.layout.simple_spinner_dropdown_item,items)
        minimumHeight=dp(50)
    }
    fun menu(title:String,labels:List<String>,chosen:(Int)->Unit){
        val content=box().apply{pad(10,6)}
        val dialog=android.app.Dialog(this)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        content.addView(txt(title,15,gray,true).apply{pad(14,10);trimTo(2)})
        for((i,label) in labels.withIndex()){
            content.rule(14)
            content.addView(txt(label,17,if(label.startsWith("删除")||label.startsWith("解除"))danger else ink).apply{
                minHeight=dp(52);pad(14,10);gravity=Gravity.CENTER_VERTICAL;tap{dialog.dismiss();chosen(i)}
            })
        }
        content.addView(button("取消"){dialog.dismiss()})
        dialog.setContentView(ScrollView(this).apply{addView(content)})
        dialog.window?.apply{
            setBackgroundDrawable(bg(sheet,24));setGravity(Gravity.BOTTOM)
            setLayout(minOf(dp(530),resources.displayMetrics.widthPixels-dp(16)),-2)
        }
        dialog.setCanceledOnTouchOutside(true);dialog.show()
    }
}

/** A tick is a real speech interval, with silence left blank. Keep native seek gestures and TalkBack. */
class DialogueSeek(private val host:Studio):SeekBar(host){
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private var spans=IntArray(0)
    fun bind(data:org.json.JSONArray?){
        spans=IntArray((data?.length()?:0)*3)
        if(data!=null)for(i in 0 until data.length()){
            val t=data.getJSONObject(i)
            spans[3*i]=t.getInt("start");spans[3*i+1]=t.getInt("end");spans[3*i+2]=t.getInt("speaker")
        }
        invalidate()
    }
    init{setPadding(host.dp(7),0,host.dp(7),0)}
    override fun onDraw(canvas:Canvas){
        val left=paddingLeft.toFloat()
        val right=(width-paddingRight).toFloat()
        val unit=(right-left)/max.coerceAtLeast(1)
        val y=height/2f
        val d=resources.displayMetrics.density
        val cursor=left+progress*unit
        paint.color=host.edge
        canvas.drawRoundRect(left,y-1.6f*d,right,y+1.6f*d,2*d,2*d,paint)
        if(spans.isEmpty()){
            paint.color=host.accent
            canvas.drawRoundRect(left,y-2*d,cursor,y+2*d,2*d,2*d,paint)
        }
        for(i in spans.indices step 3){
            val x=left+spans[i]*unit
            val end=left+spans[i+1]*unit
            val who=spans[i+2]
            val h=if(who%2==0)5*d else 3*d
            paint.color=when(who){0->host.accent;1->host.tone(0x086957,0x7BE1C6);-1->host.orange;else->host.gray}
            paint.alpha=if(progress in spans[i]..spans[i+1])255 else 160
            canvas.drawRoundRect(x,y-h,minOf(right,maxOf(x+1,end-d)),y+h,2*d,2*d,paint)
        }
        paint.color=host.sheet
        canvas.drawRoundRect(cursor-3*d,y-12*d,cursor+3*d,y+12*d,3*d,3*d,paint)
        paint.color=host.ink
        canvas.drawRoundRect(cursor-1.6f*d,y-11*d,cursor+1.6f*d,y+11*d,2*d,2*d,paint)
    }
}
