package cn.tingxu.lab

import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.*
import android.text.style.*
import android.view.*
import android.widget.*
import org.json.JSONObject
import java.util.Locale

internal fun readerLines(d:JSONObject):List<ReaderLine>{
    val arr=d.getJSONArray("turns")
    return List(arr.length()){i->
        val t=arr.getJSONObject(i)
        ReaderLine(i,t.getInt("speaker"),t.getInt("start"),t.getInt("end"),t.getString("text"))
    }
}

internal fun Studio.emphasis(text:String,q:String):CharSequence{
    if(q.isBlank())return text
    val hits=ReaderGuide.occurrences(text,q)
    if(hits.isEmpty())return text
    return SpannableString(text).apply{
        for(pos in hits){
            setSpan(ForegroundColorSpan(accent),pos,pos+q.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(Typeface.BOLD),pos,pos+q.length,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }
}

internal fun Studio.readerSheet(doc:JSONObject,initial:ReaderFilter,choose:(ReaderHit,ReaderFilter)->Unit){
    val all=readerLines(doc)
    val speakers=all.map{it.speaker}.distinct().sortedBy{if(it<0)Int.MAX_VALUE else it}
    val dialog=Dialog(this).apply{requestWindowFeature(Window.FEATURE_NO_TITLE)}
    val query=field(initial.needle,"搜索本篇原话").apply{
        isSingleLine=true;imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        filters=arrayOf(InputFilter.LengthFilter(120))
        setOnEditorActionListener{v,_,_->
            getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(v.windowToken,0)
            v.clearFocus();true
        }
    }
    val pick=options(*((listOf("全部说话人")+speakers.map{Edits.name(doc,it)}).toTypedArray())).apply{
        contentDescription="按说话人筛选";setSelection(speakers.indexOf(initial.speaker)+1)
    }
    val leads=CheckBox(this).apply{
        text="跟进线索";textSize=15f;minHeight=dp(48);isChecked=initial.leads
        setTextColor(ink);buttonTintList=ColorStateList.valueOf(accent)
    }
    val count=txt("",14,gray).apply{accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE;pad(2,8)}
    var filter=initial
    var hits=emptyList<ReaderHit>()
    val rows=object:BaseAdapter(){
        override fun getCount()=hits.size
        override fun getItem(position:Int)=hits[position]
        override fun getItemId(position:Int)=hits[position].line.index.toLong()
        override fun getView(position:Int,convertView:View?,parent:ViewGroup):View{
            val item=getItem(position)
            val line=item.line
            val stamp=String.format(Locale.ROOT,"%02d:%02d",line.start/60000,line.start/1000%60)
            return box().apply{
                pad(4,9)
                addView(row().apply{
                    cell(txt(Edits.name(doc,line.speaker),15,if(line.speaker<0)orange else accent,true).apply{trimTo()})
                    addView(txt(stamp,14,gray))
                })
                addView(txt("",16).apply{
                    text=emphasis(ReaderGuide.excerpt(item.quote,filter.needle),filter.needle)
                    trimTo(3)
                })
            }
        }
    }
    val list=ListView(this).apply{
        adapter=rows
        setOnItemClickListener{_,_,pos,_->
            val hit=hits.getOrNull(pos)?:return@setOnItemClickListener
            dialog.dismiss();choose(hit,filter)
        }
    }
    fun refresh(){
        filter=ReaderFilter(query.text.toString().trim(),speakers.getOrNull(pick.selectedItemPosition-1),leads.isChecked)
        hits=ReaderGuide.hits(all,filter)
        count.text=when{
            hits.isEmpty()&&filter.leads->"未找到明确线索，试试查看全部原话"
            hits.isEmpty()->"本篇没有匹配内容"
            filter.leads->"找到 "+hits.size+" 段线索 · 核对原话后手动保存"
            else->"共 "+hits.size+" 段 · 点一下定位原话"
        }
        rows.notifyDataSetChanged();list.setSelection(0)
    }
    val content=box().apply{
        background=bg(sheet,23);pad(17,9);isFocusableInTouchMode=true
        addView(row().apply{
            cell(txt("查找原话",21,ink,true))
            addView(icon("clear","关闭查找",gray){dialog.dismiss()})
        })
        addView(query)
        addView(row().apply{cell(pick);addView(leads)})
        addView(count);rule()
        addView(list,LinearLayout.LayoutParams(-1,0,1f))
    }
    query.addTextChangedListener(object:TextWatcher{
        override fun beforeTextChanged(s:CharSequence?,i:Int,a:Int,b:Int){}
        override fun afterTextChanged(s:Editable?){refresh()}
        override fun onTextChanged(s:CharSequence?,i:Int,a:Int,b:Int){}
    })
    leads.setOnCheckedChangeListener{_,_->refresh()}
    pick.onItemSelectedListener=object:AdapterView.OnItemSelectedListener{
        override fun onNothingSelected(v:AdapterView<*>?){}
        override fun onItemSelected(v:AdapterView<*>?,item:View?,pos:Int,id:Long){refresh()}
    }
    dialog.setContentView(content)
    dialog.window?.apply{
        setGravity(Gravity.BOTTOM);setBackgroundDrawable(bg(sheet,23))
        setLayout(minOf(dp(550),resources.displayMetrics.widthPixels-dp(12)),minOf(dp(665),resources.displayMetrics.heightPixels-dp(86)))
        @Suppress("DEPRECATION")
        setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
    }
    content.requestFocus();refresh()
    dialog.setCanceledOnTouchOutside(true);dialog.show()
}
