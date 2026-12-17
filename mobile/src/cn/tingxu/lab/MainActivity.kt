package cn.tingxu.lab

import android.content.Intent
import android.graphics.*
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.*
import android.widget.*
import java.util.Locale
import java.util.concurrent.Executors
import org.json.JSONObject

class MainActivity:Studio(){
    private val pages=Destinations()
    private val page get()=pages.page
    private val browse get()=pages.browse
    private val phrase get()=browse.query
    private var limit:Int get()=browse.limit
        set(value){browse.limit=value}
    private lateinit var readerNav:LinearLayout
    private var readerFilter=ReaderFilter()
    private var pinnedHit=0
    private var windowStart=0
    private fun cardAt(index:Int)=cards.getOrNull(index-windowStart)
    private fun focusCard(index:Int){
        val d=doc?:return
        val count=d.getJSONArray("turns").length()
        if(count==0)return
        val target=index.coerceIn(0,count-1)
        remember(target)
        if(cardAt(target)==null)display()
        else cardAt(target)?.let{v->v.post{if(v.isAttachedToWindow&&doc===d)scroll.scrollTo(0,results.top+v.top)}}
    }
    private fun findInReader(){
        val d=doc?:return
        if(page!=3||busy||raw)return
        readerSheet(d,readerFilter){hit,filter->
            if(doc!==d||page!=3||isDestroyed||isFinishing)return@readerSheet
            readerFilter=filter;pinnedHit=hit.line.index
            remember(pinnedHit);display()
        }
    }
    private fun readerStrip(d:JSONObject){
        if(!readerFilter.active||raw||busy)return
        val hits=ReaderGuide.hits(readerLines(d),readerFilter)
        val indexes=hits.map{it.line.index}
        val pos=indexes.indexOf(pinnedHit).let{if(it<0)0 else it}
        val hit=hits.getOrNull(pos)
        if(hit!=null)pinnedHit=hit.line.index
        fun step(forward:Boolean){
            val next=ReaderGuide.next(indexes,pinnedHit,forward)?:return
            pinnedHit=next;remember(next);display()
        }
        val label=when{
            hit==null->"无匹配，重新查找"
            readerFilter.leads->stamp(hit.line.start)
            readerFilter.needle.isNotEmpty()->readerFilter.needle
            else->readerFilter.speaker?.let{Edits.name(d,it)}?:"原话"
        }
        readerNav.visibility=View.VISIBLE
        readerNav.addView(row().apply{
            background=bg(soft,14)
            if(hits.size>1)addView(icon("back","上一处匹配"){step(false)})
            cell(txt(if(hit==null)label else (pos+1).toString()+"/"+hits.size+"  "+label,15,accent,true).apply{
                minHeight=dp(48);gravity=Gravity.CENTER_VERTICAL;pad(8,4);trimTo();tap{findInReader()}
            })
            if(hit!=null&&readerFilter.leads&&!originalView)addView(button("记跟进"){addFollowUp(hit)})
            if(hits.size>1)addView(icon("next","下一处匹配"){step(true)})
            addView(icon("clear","退出查找",gray){readerFilter=ReaderFilter();display()})
        })
    }
    private fun addFollowUp(hit:ReaderHit){
        val d=doc?:return
        val id=activeId
        if(id==null){tip("请先把这篇转写稿保存到录音页");return}
        val uid=watch.summaries[id]?.uid.orEmpty()
        val person=watch.customers[uid]
        if(person==null){
            val item=watch.state.snapshot.items.firstOrNull{it.id==id}?:return
            confirm("这条录音还没有关联客户。先选择客户，再回到原话记跟进？"){link(item)}
            return
        }
        if(originalView||busy||page!=3)return
        val key=TimelineKey(TimelineOrigin.RECORDING,id)
        val who=Edits.name(d,hit.line.speaker)
        val whenLabel=stamp(hit.line.start)
        watch.readTimeline(uid){timeline->runOnUiThread{
            if(isDestroyed||isFinishing||page!=3||doc!==d||id!=activeId)return@runOnUiThread
            if(timeline==null||watch.summaries[id]?.uid!=uid){tip("请重新确认客户关联");return@runOnUiThread}
            val before=timeline.followUps[key]
            val combined=ReaderGuide.note(before?.note.orEmpty(),who,whenLabel,hit.quote)
            if(before!=null&&combined==before.note){tip("这条原话已在跟进备注中");return@runOnUiThread}
            val note=field(combined,"填写待跟进事项").apply{minLines=2;maxLines=7}
            val content=panelBody().apply{
                addView(txt(mask(person.name)+"  ·  "+whenLabel+"  ·  "+who,15,accent,true))
                addView(txt(if(before==null)"核对后保存到客户时间线，不会发送给对方。" else
                    "保留原备注并追加，保存后标为待跟进。",14,gray));gap(8)
                addView(note)
            }
            val dialog=android.app.AlertDialog.Builder(this).setTitle("确认跟进事项")
                .setView(ScrollView(this).apply{addView(content)})
                .setNegativeButton("取消",null).setPositiveButton("保存跟进",null).show()
            val save=dialog.getButton(-1)
            save.setOnClickListener{
                val text=note.text.toString().trim()
                if(text.isBlank()||text.length>300){note.error="备注共 "+text.length+" 字，请保留 1 到 300 字";return@setOnClickListener}
                save.isEnabled=false
                watch.appendFollowUp(uid,key,before,text){ok->runOnUiThread saved@{
                    if(isDestroyed||isFinishing)return@saved
                    if(ok){dialog.dismiss();tip("已保存到客户时间线")}
                    else{save.isEnabled=true;note.error="保存失败，请重新核对客户与原备注"}
                }}
            }
        }}
    }
    private fun showReview(d:JSONObject){
        val alerts=d.getJSONArray("review")
        val overlap=d.getJSONArray("overlap")
        val lines=readerLines(d)
        val labels=(0 until alerts.length()).map{n->
            val r=alerts.getJSONArray(n)
            val a=r.getInt(0);val b=r.getInt(1);val who=r.optInt(2,-1)
            val simultaneous=(0 until overlap.length()).any{i->
                val ov=overlap.getJSONArray(i);ov.getInt(0)<b&&ov.getInt(1)>a
            }
            val title=when{
                simultaneous->"重叠讲话"
                who<0->"归属待确认"
                else->Edits.name(d,who)+" · 核对原声"
            }
            val segment=lines.firstOrNull{it.end>a&&it.start<b&&(who<0||it.speaker==who)}
                ?:lines.getOrNull(currentTurn(turnStarts,a).coerceAtLeast(0))
            val quote=segment?.let{
                val frac=((a-it.start).toDouble()/maxOf(1,it.end-it.start)).coerceIn(0.0,1.0)
                val ix=(frac*it.text.length).toInt().coerceIn(0,(it.text.length-1).coerceAtLeast(0))
                ReaderGuide.excerpt(it.text,it.text.getOrNull(ix)?.toString().orEmpty(),36)
            }
            stamp(a)+" – "+stamp(b)+"   "+title+(if(quote.isNullOrBlank())"" else "\n"+quote)
        }
        android.app.AlertDialog.Builder(this).setTitle("核对原声 · 提前半秒回听")
            .setItems(labels.toTypedArray()){_,n->
            if(page!=3||doc!==d)return@setItems
            val t=alerts.getJSONArray(n).getInt(0)
            focusCard(currentTurn(turnStarts,t).coerceAtLeast(0))
            jump((t-500).coerceAtLeast(0))
        }.setNegativeButton("关闭",null).show()
    }
    private var matches=emptyMap<String,String>()
    private var request=0
    private lateinit var header:LinearLayout
    private lateinit var controls:LinearLayout
    private lateinit var dock:LinearLayout
    private lateinit var setup:LinearLayout
    private lateinit var root:LinearLayout
    private lateinit var endTime:TextView
    private lateinit var rate:TextView
    private lateinit var audio:LinearLayout
    private lateinit var body:LinearLayout
    private lateinit var searchInput:EditText
    private var segmentBar:LinearLayout?=null
    private var pressedSave=false
    private var lastSummaries:Map<String,Summary>?=null
    private val phonePattern=Regex("(?<![0-9])(?:[+]?86|0086)?[ -]?([0-9]{3})[ -]?[0-9]{4}[ -]?([0-9]{4})(?![0-9])")
    private fun mask(s:String)=phonePattern.replace(s,"$1****$2")
    private fun headline(t:Item)=mask(watch.summaries[t.id]?.title?.ifBlank{null}?:t.file.name)
    private val dayFormat=java.text.SimpleDateFormat("yyyy-MM-dd",Locale.CHINA)
    private fun day(ms:Long)=dayFormat.format(java.util.Date(ms))
    private fun visible(t:Item):Boolean{
        val b=browse
        if(b.source>=0&&b.source!=t.origin.ordinal)return false
        if(t.file.modified !in b.from..b.until)return false
        val m=watch.summaries[t.id]
        val person=if(page==1)Identity.match(t,watch.customers.values) else watch.customers[m?.uid]
        if(b.client.isNotEmpty()&&person?.id!=b.client)return false
        if(phrase.isNotBlank() && person?.contains(phrase)!=true && t.id !in matches && listOf(t.file.name,m?.title,m?.client,day(t.file.modified)).none{it?.contains(phrase,true)==true})return false
        return b.check(t.stage,m?.review?:0,m?.star==true)
    }
    private fun hideKeys(){
        currentFocus?.let{
            getSystemService(android.view.inputmethod.InputMethodManager::class.java).hideSoftInputFromWindow(it.windowToken,0)
            it.clearFocus()
        }
    }
    private val lookup=Runnable{search()}
    private fun search(){
        val q=phrase;val seq=++request;val restore=browse.y
        if(q.isEmpty()){matches=emptyMap();render();return}
        watch.search(q){hits->runOnUiThread{if(!isDestroyed&&request==seq&&q==phrase&&page!=3){matches=hits;render();if(restore>0)scroll.post{if(seq==request)scroll.scrollTo(0,restore)}}}}
    }
    private fun filterDialog(){
        hideKeys()
        val b=browse
        val state=options("所有状态","待核对","已收藏","未完成","已转写").apply{setSelection(b.state);contentDescription="转写状态"}
        val source=options("全部来源","普通录音","电话录音","微信通话").apply{setSelection(b.source+1);contentDescription="录音来源"}
        var startAt=b.from;var stopAt=b.until
        fun dateField(first:Boolean):TextView{
            val name=if(first)"开始日期" else "结束日期"
            var whenMs=if(first)startAt else stopAt
            fun label()=name+"    "+if(whenMs==0L||whenMs==Long.MAX_VALUE)"不限" else day(whenMs)
            val target=button(label()){}
            target.setOnClickListener{
                val cal=java.util.Calendar.getInstance()
                if(whenMs>0&&whenMs<Long.MAX_VALUE)cal.timeInMillis=whenMs
                val picker=android.app.DatePickerDialog(this,{_,y,m,d->
                    cal.clear();cal.set(y,m,d)
                    if(first)startAt=cal.timeInMillis else {cal.add(5,1);stopAt=cal.timeInMillis-1}
                    whenMs=if(first)startAt else stopAt;target.text=label()
                },cal.get(1),cal.get(2),cal.get(5))
                picker.setButton(-3,"不限"){_,_->if(first)startAt=0 else stopAt=Long.MAX_VALUE;whenMs=if(first)startAt else stopAt;target.text=label()}
                picker.show()
            }
            return target
        }
        val fields=panelBody().apply{
            addView(source);if(page!=1)addView(state)
            addView(dateField(true));addView(dateField(false))
        }
        fun refresh(){b.y=0;limit=40;filters();render();scroll.scrollTo(0,0)}
        val dialog=android.app.AlertDialog.Builder(this).setTitle("筛选录音").setView(ScrollView(this).apply{addView(fields)})
            .setPositiveButton("应用",null).setNeutralButton("重置"){_,_->b.clear();matches=emptyMap();refresh()}
            .setNegativeButton("取消",null).show()
        dialog.getButton(-1).setOnClickListener{
            if(startAt>stopAt){tip("结束日期不能早于开始日期");return@setOnClickListener}
            b.from=startAt;b.until=stopAt;b.source=source.selectedItemPosition-1;b.state=state.selectedItemPosition
            dialog.dismiss();refresh()
        }
    }
    private fun segmented(labels:List<String>,sel:Int,choose:(Int)->Unit):LinearLayout{
        val strip=row().apply{background=bg(edge,14);pad(3,3)}
        labels.forEachIndexed{i,label->
            val chosen=i==sel
            strip.cell(txt(label,15,if(chosen)ink else gray,chosen).apply{
                gravity=Gravity.CENTER;minHeight=dp(48);isSelected=chosen
                tap(if(chosen)sheet else Color.TRANSPARENT,11){choose(i)}
            })
        }
        return strip
    }
    private fun updateSegments(){
        val container=segmentBar?:return
        container.removeAllViews()
        val sources=listOf(-1,1,2,0)
        container.addView(segmented(listOf("全部","电话","微信","普通"),sources.indexOf(browse.source)){i->
            hideKeys();browse.source=sources[i];limit=40;updateSegments();render();scroll.scrollTo(0,0)
        })
    }
    private fun filters(){
        controls.removeAllViews()
        val clear=icon("clear","清除搜索",gray){searchInput.text.clear()}
        clear.visibility=if(phrase.isBlank())View.GONE else View.VISIBLE
        searchInput=field(phrase,if(page==1)"搜索文件、客户或手机号" else if(large)"搜索录音" else "搜索原话、客户或文件").apply{
            background=null;isSingleLine=true;imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            minHeight=dp(48);pad(8,6);textSize=16f
            setOnEditorActionListener{_,_,_->controls.removeCallbacks(lookup);search();hideKeys();true}
            addTextChangedListener(object:android.text.TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){}
                override fun afterTextChanged(s:android.text.Editable?){}
                override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){
                    if(this@apply!==searchInput)return
                    browse.query=s.toString().trim();browse.y=0;request++;matches=emptyMap();limit=40
                    clear.visibility=if(phrase.isEmpty())View.GONE else View.VISIBLE
                    controls.removeCallbacks(lookup)
                    if(phrase.isEmpty())search() else controls.postDelayed(lookup,85)
                }
            })
        }
        controls.addView(row().apply{
            cell(row().apply{
                background=bg(sheet,15);gap(13);addView(glyph("search",gray,20));cell(searchInput);addView(clear)
            })
            gap(6);addView(icon("filter","筛选录音",if(browse.filtered())inverse else accent,if(browse.filtered())accent else sheet){filterDialog()})
        })
        if(page!=1){controls.gap(10);segmentBar=box();controls.addView(segmentBar);updateSegments()}
        if(browse.filtered()||page==1&&browse.source>=0){
            val parts=listOfNotNull(
                if(page==1&&browse.source>=0)Origin.values()[browse.source].title else null,
                listOf(null,"待核对","已收藏","未完成","已转写")[browse.state],
                if(browse.from>0)day(browse.from)+" 起" else null,if(browse.until<Long.MAX_VALUE)day(browse.until)+" 止" else null)
            controls.addView(row().apply{
                cell(txt(parts.joinToString(" · "),14,gray))
                addView(button("清除筛选"){browse.state=0;browse.source=-1;browse.from=0;browse.until=Long.MAX_VALUE;filters();render()})
            })
        }
    }
    private fun input(title:String,value:String,save:(String)->Unit){
        val f=field(value,title).apply{isSingleLine=true}
        val dialog=android.app.AlertDialog.Builder(this).setTitle(title).setView(panelBody().apply{addView(f)})
            .setNegativeButton("取消",null).setPositiveButton("保存",null).show()
        dialog.getButton(-1).setOnClickListener{
            if(f.text.isBlank()){f.error="请输入"+title;return@setOnClickListener}
            dialog.dismiss();save(f.text.toString().trim())
        }
    }
    private fun sourceIcon(o:Origin)=listOf("wave","phone","chat")[o.ordinal]
    private fun section(label:String){
        library.gap(14);library.addView(txt(label,15,gray,true).apply{pad(6,6)})
    }
    private fun group()=box().apply{background=bg(sheet,19);clipToOutline=true;library.addView(this)}
    private fun LinearLayout.entry(kind:String,title:String,detail:String="",trail:String="",action:()->Unit){
        if(childCount>0)rule(52)
        addView(row().apply{
            pad(14,12);minimumHeight=dp(60);addView(glyph(kind));gap(12)
            cell(box().apply{
                addView(txt(title,17,ink,true))
                if(detail.isNotEmpty())addView(txt(detail,14,gray))
            })
            if(trail.isNotBlank()){gap(4);addView(txt(trail,14,accent,true))}
            gap(4);addView(glyph("next",gray,16));tap{action()}
        })
    }
    private fun empty(kind:String,title:String,detail:String){
        library.gap(if(resources.configuration.screenHeightDp<640)18 else 54)
        library.addView(glyph(kind,accent,42).apply{(layoutParams as LinearLayout.LayoutParams).gravity=Gravity.CENTER})
        library.gap(12)
        library.addView(txt(title,21,ink,true).apply{gravity=Gravity.CENTER})
        library.addView(txt(detail,15,gray).apply{gravity=Gravity.CENTER;pad(18,6)})
        library.gap(18)
    }
    private fun suggested(t:Item):PhoneEntry?{
        if(!watch.contactsOn||t.origin!=Origin.PHONE||t.standalone)return null
        val n=Identity.number(t.file.name)?:return null
        return watch.directory.singleOrNull{n in it.phones}
    }
    private fun switchContacts(){
        if(watch.contactsOn){
            confirm("关闭后清除内存中的通讯录候选，保留你已确认的客户档案和归档规则。"){watch.contacts(false)}
        }else confirm("只在本机读取联系人姓名和手机号以匹配电话录音。不上传，不修改通讯录。只有确认后才写入客户档案。"){
            if(Directory.granted(this))watch.contacts(true)
            else requestPermissions(arrayOf(android.Manifest.permission.READ_CONTACTS),73)
        }
    }
    private fun contactPicker(){
        if(!watch.contactsOn){switchContacts();return}
        val all=watch.directory
        if(all.isEmpty()){tip("暂无可匹配的手机号");return}
        val query=field("","姓名或手机号").apply{isSingleLine=true}
        val rows=box()
        val dialog=android.app.AlertDialog.Builder(this).setTitle("选择联系人")
            .setView(panelBody().apply{
                addView(query)
                addView(ScrollView(this@MainActivity).apply{addView(rows)},LinearLayout.LayoutParams(-1,dp(250)))
            }).setNegativeButton("取消",null).show()
        fun showMatches(){
            rows.removeAllViews()
            val q=query.text.toString().trim()
            val matches=all.filter{it.name.contains(q,true)||it.phones.any{n->n.contains(q)}}.take(51)
            if(matches.isEmpty())rows.addView(txt("没有匹配的联系人",14,gray))
            for(c in matches.take(50))rows.addView(button(mask(c.name+" · "+c.phones.joinToString("、"))){
                dialog.dismiss();profileEditor(contact=c)
            })
            if(matches.size>50)rows.addView(txt("请继续输入以缩小范围",14,gray))
        }
        query.addTextChangedListener(object:android.text.TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){}
            override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){}
            override fun afterTextChanged(s:android.text.Editable?){showMatches()}
        })
        showMatches()
    }
    private fun profileEditor(customer:Customer?=null,t:Item?=null,contact:PhoneEntry?=null){
        val name=field(customer?.name?:contact?.name.orEmpty(),"客户姓名").apply{isSingleLine=true}
        val phone=field(customer?.phones?.joinToString("，")?:contact?.phones?.joinToString("，")
            ?:t?.takeIf{it.origin==Origin.PHONE}?.let{Identity.number(it.file.name)}.orEmpty(),"手机号，多个用逗号分开")
        val alias=field(customer?.aliases?.joinToString("，")?:t?.takeIf{it.origin==Origin.WECHAT}?.let{Identity.alias(it.file.name)}.orEmpty(),"微信标识，多个用逗号分开")
        val content=panelBody().apply{
            addView(name);gap(12);addView(phone);gap(12);addView(alias);gap(12)
            addView(txt("可只填姓名。同名客户分开保存。确认的手机号、微信文件名标识会用于后续归档。例：wechat_Lin_20261215.m4a 填 Lin。",14,gray))
            if(t!=null)addView(txt("同时关联本条录音",14,accent))
        }
        val dialog=android.app.AlertDialog.Builder(this).setTitle(if(customer==null)"新建客户" else "编辑客户")
            .setView(ScrollView(this).apply{addView(content)}).setNegativeButton("取消",null).setPositiveButton("保存",null).show()
        dialog.getButton(-1).setOnClickListener{
            val value=name.text.toString().trim()
            if(value.length !in 1..80){name.error="请输入 1 到 80 个字符";return@setOnClickListener}
            fun parts(f:EditText)=f.text.toString().split(',','，','、','\n').map{it.trim()}.filter{it.isNotBlank()}.distinct()
            val numbers=parts(phone).map{Identity.normal(it)?:run{phone.error="请填写完整的中国大陆手机号";return@setOnClickListener}}.distinct()
            val tags=parts(alias)
            if(tags.any{it.any(Char::isWhitespace)||'_' in it||it.all(Char::isDigit)}){alias.error="标识不能为纯数字或含空格、下划线";return@setOnClickListener}
            val others=watch.customers.values.filter{it.id!=customer?.id}
            if(others.any{p->p.phones.any{it in numbers}}){phone.error="号码已关联其他客户";return@setOnClickListener}
            if(others.any{p->p.aliases.any{it in tags}}){alias.error="标识已关联其他客户";return@setOnClickListener}
            val p=Customer(customer?.id?:java.util.UUID.randomUUID().toString(),value,numbers,tags)
            fun save(){watch.saveProfile(p,t?.id);dialog.dismiss()}
            if(others.any{it.name==value})confirm("已有同名客户，仍保留为独立档案？"){save()}else save()
        }
    }
    private fun clients(list:List<Item>){
        val groups=list.filter{it.stage==Stage.DONE}.groupBy{watch.summaries[it.id]?.uid.orEmpty()}
        val linked=watch.customers.values
        group().apply{
            entry("contacts","通讯录匹配",if(watch.contactsOn)"本机候选 "+watch.directory.size+" 位" else "可选，仅在本机提供候选",if(watch.contactsOn)"已开启" else "开启"){switchContacts()}
            if(watch.contactsOn)entry("plus","从通讯录选择"){contactPicker()}
        }
        if(linked.isNotEmpty()){
            section("客户档案   "+linked.size)
            val g=group()
            for(p in linked.take(limit)){
                val files=groups[p.id].orEmpty()
                g.entry("contacts",mask(p.name),mask(p.detail),files.size.toString()+" 条"){push(6,p.id)}
            }
        }
        val free=groups[""].orEmpty().sortedByDescending{it.file.modified}
        if(free.isNotEmpty()){
            section("未关联的录音   "+free.size)
            val g=group()
            for(t in free.take(limit)){
                val hint=suggested(t)?.let{" · 候选 "+mask(it.name)}?:""
                g.entry(sourceIcon(t.origin),headline(t),t.origin.title+hint,"关联"){link(t)}
            }
        }
        if(linked.isEmpty()&&free.isEmpty())empty("contacts","还没有客户","点右上角加号新建，或从通讯录选择。")
        if(maxOf(free.size,linked.size)>limit)library.addView(button("显示更多"){limit+=40;render()})
        library.addView(txt("只按已确认的完整手机号和微信标识自动归档。姓名相同不会合并。",14,gray).apply{pad(6,14)})
    }
    private fun showCustomerTimeline(uid:String,query:String=""){
        watch.readTimeline(uid){result->runOnUiThread{
            if(isDestroyed||isFinishing||page!=6||browse.client!=uid)return@runOnUiThread
            if(result==null){tip("无法读取此客户的时间线");return@runOnUiThread}
            val customer=watch.customers[uid]?:return@runOnUiThread
            val refs=watch.state.snapshot.items.filter{it.stage==Stage.DONE&&watch.summaries[it.id]?.uid==uid}.associateBy{it.id}
            val recordings=refs.values.map{item->
                TimelineEvent(TimelineKey(TimelineOrigin.RECORDING,item.id),item.file.modified.coerceAtLeast(0),
                    headline(item).take(120).ifBlank{"录音"},watch.summaries[item.id]?.preview.orEmpty().take(4000))
            }
            val panel=panelBody()
            val list=box()
            val search=field(query,"搜标题、摘要、来源或跟进").apply{isSingleLine=true}
            val dialog=android.app.AlertDialog.Builder(this).setTitle(mask(customer.name)+" · 时间线")
                .setView(ScrollView(this).apply{addView(panel)})
                .setNegativeButton("关闭",null).create()
            panel.addView(txt("仅当前客户。微信和邮件是手工导入的合成样例，未连接真实账号。SIWX 不是完整聊天归档。录音搜索仅覆盖标题和摘要。",14,gray))
            panel.addView(search)
            panel.addView(button("导入合成样例"){
                confirm("将两条合成样例导入当前客户「"+mask(customer.name)+"」？不会读取微信或邮件。"){
                    watch.importTimelineExample(uid){count->runOnUiThread afterImport@{
                        if(isDestroyed||isFinishing)return@afterImport
                        if(count==null){tip("导入失败");return@afterImport}
                        val q=search.text.toString()
                        dialog.dismiss()
                        tip(if(count==0)"样例已存在，无重复导入" else "已导入 "+count+" 条样例")
                        showCustomerTimeline(uid,q)
                    }}
                }
            })
            panel.addView(list)
            fun display(){
                list.removeAllViews()
                val found=result.rows(recordings,search.text.toString())
                if(found.isEmpty())list.addView(txt("没有匹配记录",14,gray))
                for(row in found.take(50)){
                    val e=row.event
                    val meta=(if(e.at>0)since(e.at) else "时间未知")+" · "+e.key.source.label
                    list.addView(button(meta+"\n"+e.title.take(85)){
                        showTimelineEvent(uid,row,refs[e.key.sourceId],updated={
                            val q=search.text.toString()
                            dialog.dismiss()
                            showCustomerTimeline(uid,q)
                        },open=open@{item,atMs->
                            if(watch.summaries[item.id]?.uid!=uid)return@open
                            dialog.dismiss()
                            openSaved(item,atMs)
                        })
                    })
                    row.followUp?.let{list.addView(txt((if(it.done)"已完成：" else "待跟进：")+it.note,14,gray))}
                }
                if(found.size>50)list.addView(txt("显示前 50 条，请缩小搜索范围。",14,gray))
            }
            search.addTextChangedListener(object:android.text.TextWatcher{
                override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int){}
                override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int){display()}
                override fun afterTextChanged(s:android.text.Editable?){}
            })
            display();dialog.show()
        }}
    }

    private fun showTimelineEvent(uid:String,row:TimelineRow,ref:Item?,updated:()->Unit,open:(Item,Int?)->Unit){
        val e=row.event
        val panel=panelBody()
        panel.addView(txt(e.key.source.label+" · "+(if(e.at>0)since(e.at) else "时间未知"),14,gray))
        panel.addView(txt("来源编号："+e.key.sourceId,13,gray))
        panel.addView(txt(e.body.ifBlank{"暂无摘要"},16,ink))
        val note=field(row.followUp?.note.orEmpty(),"填写或修订跟进备注")
        val complete=CheckBox(this).apply{text="标记完成";isChecked=row.followUp?.done==true}
        panel.addView(note);panel.addView(complete)
        val dialog=android.app.AlertDialog.Builder(this).setTitle(e.title)
            .setView(ScrollView(this).apply{addView(panel)})
            .setNegativeButton("关闭",null).setPositiveButton("保存备注",null).create()
        if(ref!=null){
            val marker=ReaderGuide.sourceTime(row.followUp?.note.orEmpty())
            panel.addView(button(if(marker==null)"打开转写稿" else "回到原话  "+stamp(marker)){dialog.dismiss();open(ref,marker)})
        }
        dialog.show()
        dialog.getButton(-1).setOnClickListener{
            val words=note.text.toString().trim()
            if(words.length>300){note.error="最多 300 字";return@setOnClickListener}
            watch.saveTimelineFollowUp(uid,e.key,words.takeIf{it.isNotBlank()}?.let{TimelineFollowUp(it,complete.isChecked)}){ok->runOnUiThread{
                if(isDestroyed||isFinishing)return@runOnUiThread
                if(ok){dialog.dismiss();updated()}else tip("保存失败，记录可能已解除关联")
            }}
        }
    }

    private fun manageProfile(p:Customer){
        menu(mask(p.name+" · "+p.detail),listOf("编辑客户","删除档案并解除关联")){i->
            if(i==0)profileEditor(p)else confirm("删除该客户档案、时间线样例及跟进备注，并解除录音关联？录音和文稿都会保留。"){
                watch.forgetProfile(p.id);leave()
            }
        }
    }
    private fun link(t:Item){
        val m=watch.summaries[t.id]
        val c=suggested(t)
        val known=watch.customers.values.toList()
        val actions=mutableListOf("新建客户并关联")
        if(c!=null)actions.add("确认通讯录候选 · "+mask(c.name))
        val offset=actions.size
        actions.addAll(known.map{mask(it.name+" · "+it.detail)})
        if(!m?.uid.isNullOrEmpty())actions.add("解除当前关联")
        menu("关联 "+headline(t),actions){i->when{
            i==0->profileEditor(t=t)
            i<offset->profileEditor(t=t,contact=c)
            i<offset+known.size->{
                val p=known[i-offset]
                confirm("仅将本条录音关联到 "+mask(p.name)+"（"+p.badge+"）？"){watch.link(t.id,p.id)}
            }
            else->confirm("解除本条关联？将保留原音和文字，并阻止本条再次自动归档。"){watch.link(t.id,"")}
        }}
    }
    private fun details(t:Item){
        watch.info(t.id){first,completed->runOnUiThread{
            if(isDestroyed||activeId!=t.id)return@runOnUiThread
            val path=runCatching{android.provider.DocumentsContract.getDocumentId(Uri.parse(t.file.uri)).removePrefix("primary:")}.getOrDefault(t.file.name)
            android.app.AlertDialog.Builder(this).setTitle("录音信息").setMessage(
                t.sourceLabel+" · 编号 "+t.id.take(8)+"\n\n"+mask(path)+
                "\n\n首次发现   "+since(first)+"\n原稿生成   "+since(completed)+"\n"+(if(t.shared)"导入时间" else "文件修改")+"   "+since(t.file.modified))
                .setPositiveButton("完成",null).show()
        }}
    }
    private val microphone by lazy{ForegroundMic(this)}
    private var micBanner:TextView?=null
    private var micSaving=false
    private fun micStart(){
        if(busy||pressedSave||micSaving||microphone.active||!hasWindowFocus())return
        if(checkSelfPermission(android.Manifest.permission.RECORD_AUDIO)!=android.content.pm.PackageManager.PERMISSION_GRANTED){
            requestPermissions(arrayOf(android.Manifest.permission.RECORD_AUDIO),74)
            return
        }
        pause()
        val result=runCatching{
            microphone.start(atLimit={micStop(true,atLimit=true)},onError={micBanner?.visibility=View.GONE;tip("录音设备中断，未保存这段录音")})
            micBanner?.apply{text="录音中 · 停止并保存";visibility=View.VISIBLE}
        }
        if(result.isFailure)tip(result.exceptionOrNull()?.message?:"无法打开麦克风")
    }
    private fun micStop(save:Boolean,atLimit:Boolean=false){
        if(!microphone.active)return
        val file=microphone.stop(save,atLimit)
        micBanner?.visibility=View.GONE
        if(!save)return
        if(file==null){tip("录音过短或未成功保存");return}
        micSaving=true
        micBanner?.apply{text="正在保存本机录音…";visibility=View.VISIBLE}
        watch.receiveMic(file){ok,message->runOnUiThread{
            micSaving=false
            if(isDestroyed||isFinishing)return@runOnUiThread
            micBanner?.visibility=View.GONE
            tip(message)
            if(ok&&page==4)tab(0)
        }}
    }
    override fun onWindowFocusChanged(hasFocus:Boolean){
        super.onWindowFocusChanged(hasFocus)
        if(!hasFocus)micStop(false)
    }
    private fun launchImport(){
        if(busy||pressedSave)return
        hideKeys();select.performClick()
    }
    private fun home(list:List<Item>){
        val rows=list.filter{it.stage!=Stage.HISTORY&&it.stage!=Stage.REMOVED&&visible(it)}.sortedByDescending{it.file.modified}
        val enabled=watch.state.snapshot.folders.values.any{it.enabled}
        val filtered=phrase.isNotBlank()||browse.source!=-1||browse.filtered()
        if(rows.isEmpty()){
            if(filtered){
                if(page==4&&browse.source==Origin.RECORDER.ordinal&&phrase.isBlank()&&!browse.filtered()){
                    empty("wave","暂时没有普通录音","新版小米录音机可能将录音保存在系统保护目录。选择文件夹看不到时，请从录音机分享。")
                    library.addView(button("如何分享录音",true){shareHelp()})
                }else empty("search","没有匹配的录音","试试其他关键词，或清除当前筛选条件。")
                library.addView(button("显示全部录音"){browse.clear();matches=emptyMap();filters();render();scroll.scrollTo(0,0)})
            }else if(page==6){
                empty("contacts","还没有关联录音","回到客户列表，选择一条录音进行关联。")
                library.addView(button("返回客户"){back()})
            }else{
                controls.visibility=View.GONE
                empty("wave","把录音变成文字","在手机上离线转写，点一句就能回听原声。")
                library.addView(button("导入录音",true){launchImport()})
                library.addView(button("从小米录音机分享"){shareHelp()})
                library.addView(button(if(enabled)"从历史录音中选择" else "设置自动转写"){if(enabled)push(1)else tab(2)})
            }
            return
        }
        val now=java.util.Calendar.getInstance()
        val today=day(now.timeInMillis);now.add(5,-1);val yesterday=day(now.timeInMillis)
        var prior="";var g:LinearLayout?=null
        for(t in rows.take(limit)){
            val key=if(t.file.modified>0)day(t.file.modified)else "日期未知"
            if(key!=prior){
                prior=key;section(when(key){today->"今天";yesterday->"昨天";else->key})
                g=group()
            }
            val m=watch.summaries[t.id]
            val done=t.stage==Stage.DONE
            val target=g!!
            if(target.childCount>0)target.rule(16)
            val meta=mutableListOf(t.sourceLabel)
            if(t.file.modified>0)meta.add(date.format(java.util.Date(t.file.modified)).takeLast(5))
            if(m!=null)meta.add(stamp(m.length))
            if(!done)meta.add(t.stage.label)
            if((m?.review?:0)>0)meta.add("待核对 "+m!!.review)
            target.addView(row().apply{
                setPadding(dp(16),dp(10),dp(2),dp(10))
                cell(box().apply{
                    addView(row().apply{
                        if(m?.star==true){addView(glyph("star",orange,17).apply{contentDescription="已收藏";importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_YES});gap(5)}
                        cell(txt(headline(t),18,ink,true).apply{trimTo(if(large)2 else 1)})
                    })
                    val preview=matches[t.id]?:m?.preview?:t.note
                    if(preview.isNotBlank())addView(txt("",15,gray).apply{
                        text=emphasis(mask(preview.replace('\n',' ')),phrase);trimTo(2)
                    })
                    addView(row().apply{
                        addView(glyph(sourceIcon(t.origin),gray,15));gap(5)
                        cell(txt(meta.joinToString("  ·  "),13,if(!done)accent else gray))
                    })
                    if(!m?.client.isNullOrBlank()&&page!=6)addView(txt(mask(m!!.client),14,accent))
                    else if(done&&page!=6)suggested(t)?.let{addView(txt("通讯录候选 · "+mask(it.name),14,gray))}
                })
                if(done)addView(icon("more","管理 "+headline(t),gray){manage(t)})else{gap(8);addView(glyph("next",gray,18));gap(12)}
                tap{if(done)openSaved(t)else tab(0)}
            })
        }
        if(rows.size>limit)library.addView(button("继续显示"){limit+=40;render()})
        else library.addView(txt("共 "+rows.size+" 条录音",13,gray).apply{gravity=Gravity.CENTER;pad(4,16)})
    }

    private fun manage(t:Item){
        val m=watch.summaries[t.id]
        val delete=if(t.shared)"删除导入副本与稿件" else "删除本机转写稿"
        menu(headline(t),listOf(if(m?.star==true)"取消收藏" else "收藏","修改标题","关联或解除客户",delete)){i->
            when(i){
                0->watch.tag(t.id,"star",if(m?.star==true)"0" else "1")
                1->input("录音标题",m?.title?.takeIf{it.isNotBlank()}?:t.file.name){watch.tag(t.id,"title",it)}
                2->link(t)
                3->confirm(if(t.shared)"删除听叙中的录音副本及文稿？小米录音机中的原录音不受影响。"
                    else "删除机器稿与修订稿？保留原音，不会自动重转。"){
                    watch.remove(t.id)
                    if(activeId==t.id){doc=null;activeId=null;results.removeAllViews();leave()}
                }
            }
        }
    }
    private var activeId:String?=null
    private var originalView=false
    private var focusIndex=0
    private var fileName="录音"
    private var singleOriginal:String?=null
    private var speed=1f
    private fun remember(i:Int){
        focusIndex=i
        activeId?.let{getSharedPreferences("queue",0).edit().putInt("pos$it",i).apply()}
    }
    private fun applyEdit(d:JSONObject){
        if(originalView){tip("请切换到当前稿再修改");return}
        d.put("edited",true);doc=d
        val id=activeId
        if(id!=null)watch.edit(id,d.toString())else tip("修改在本次会话保留，可保存到录音页")
        raw=false;display()
    }
    private fun editTurn(index:Int,proposals:List<Pair<String,String>> = emptyList()){
        val suggestion=proposals.firstOrNull()?.second
        val d=doc?:return
        if(busy){tip("请等待转写完成");return}
        if(originalView){tip("机器原稿只读");return}
        val copy=JSONObject(d.toString())
        val turns=copy.getJSONArray("turns")
        val t=turns.getJSONObject(index)
        val id=t.getInt("speaker")
        val max=maxOf(3,(0 until turns.length()).maxOf{turns.getJSONObject(it).getInt("speaker")})
        val person=options(*(-1..max).map{Edits.name(copy,it)}.toTypedArray()).apply{setSelection(id+1)}
        val words=field(suggestion?:t.getString("text"),"原话").apply{minLines=2;maxLines=7}
        val a=t.getInt("start");val b=t.getInt("end")
        fun update():Boolean{
            if(words.text.isBlank()){tip("请保留文字");return false}
            t.put("text",words.text.toString().trim());t.put("speaker",person.selectedItemPosition-1)
            return true
        }
        val panel=panelBody()
        if(suggestion!=null)panel.addView(txt("原句  "+t.getString("text"),14,gray))
        if(suggestion!=null){
            panel.addView(txt("局部重转候选 · 回听并确认后才替换原句",14,orange))
            if(proposals.size>1){
                val buttons=row()
                val options=mutableListOf<TextView>()
                fun choose(n:Int){
                    val value=proposals[n].second
                    words.setText(value);words.setSelection(value.length)
                    options.forEachIndexed{i,v->
                        v.isSelected=i==n;v.background=bg(if(i==n)soft else Color.TRANSPARENT,12)
                    }
                }
                proposals.forEachIndexed{i,p->
                    val b=button(p.first){choose(i)}
                    options.add(b);buttons.cell(b)
                }
                panel.addView(buttons);choose(0)
            }else panel.addView(txt("仅有一种不同结果",13,gray))
        }
        panel.addView(txt("说话人",14,gray));panel.addView(person);panel.addView(words);panel.gap(10)
        val dialog=android.app.AlertDialog.Builder(this).setTitle("核对原话   "+stamp(a)).setView(ScrollView(this).apply{addView(panel)})
            .setNegativeButton("关闭",null).create()
        fun accept(){dialog.dismiss();remember(index);applyEdit(copy)}
        panel.addView(button("保存本段",true){if(update())accept()})
        panel.addView(row().apply{
            cell(button("回听"){jump(a-400)})
            if(uri!=null)cell(button("局部重转"){dialog.dismiss();retryPart(index,a,b)})
        })
        panel.addView(row().apply{
            cell(button("光标处拆段"){
                if(update())try{
                    copy.put("turns",Edits.split(turns,index,words.selectionStart));accept()
                }catch(e:Exception){tip(e.message?:"无法拆段")}
            })
            if(index+1<turns.length()&&turns.getJSONObject(index+1).getInt("speaker")==id)cell(button("合并下段"){
                if(update())try{Edits.merge(turns,index);accept()}catch(e:Exception){tip(e.message?:"无法合并")}
            })
        })
        dialog.show()
    }
    private fun retryPart(index:Int,a:Int,b:Int){
        val source=uri?:run{tip("无法访问原音");return}
        if(busy)return
        val old=doc?:return
        val separate=old.optString("route")=="separate"
        val channel=if(separate){
            val sp=old.getJSONArray("turns").getJSONObject(index).getInt("speaker")
            old.optJSONArray("rawTracks")?.optJSONObject(sp)?.optInt("channel",-1)?:-1
        }else -1
        if(separate&&channel<0){tip("此段未定位到独立声道");return}
        busy=true;cancel=false;select.isEnabled=false;start.text="停止转写";pause();chrome();scroll.scrollTo(0,0)
        worker.submit{
            val proposals=linkedMapOf<String,String>()
            var failure:String?=null
            try{
                val candidate=LocalEngine.run(applicationContext,source,if(separate)2 else 1,if(separate)1 else 0,
                    maxOf(0,a-180) until (b+300)){p,label->
                    runOnUiThread{status.text="局部重转 · $label $p%"};!cancel
                }
                fun add(result:JSONObject,label:String){
                    val text=if(separate){
                        val tracks=result.getJSONArray("rawTracks")
                        (0 until tracks.length()).map{tracks.getJSONObject(it)}
                            .firstOrNull{it.getInt("channel")==channel}?.getString("text").orEmpty()
                    }else result.getString("raw")
                    if(text.isNotBlank()&&text !in proposals.values)proposals[label]=text
                }
                add(candidate,"原速")
                val extra=candidate.optJSONArray("localProposals")
                if(extra!=null)for(i in 0 until extra.length()){
                    val result=extra.getJSONObject(i)
                    add(result,if(result.getInt("inputRate")<16000)"稍慢" else "稍快")
                }
            }catch(e:Exception){failure=e.message?:"局部重转失败"}
            finally{runOnUiThread done@{
                if(isDestroyed||isFinishing)return@done
                // Clear busy *before* opening the editor; otherwise its guard
                // rejects the completed retry and silently loses the candidate.
                busy=false;select.isEnabled=true;start.text="开始转写"
                status.text="原稿保留，确认后才更新";chrome()
                if(cancel||doc!==old||page!=3)return@done
                if(proposals.isEmpty())tip(failure?:"没有可用候选")else editTurn(index,proposals.toList())
            }}
        }
    }
    private fun personMenu(id:Int){
        val d=doc?:return
        if(busy)return
        if(originalView||id<0){tip("请在当前稿中逐段指定说话人");return}
        val copy=JSONObject(d.toString())
        val turns=d.getJSONArray("turns")
        val others=(0 until turns.length()).map{turns.getJSONObject(it).getInt("speaker")}.distinct().filter{it>=0&&it!=id}
        menu(Edits.name(d,id),listOf("修改本条录音中的名称","交换两人归属","并入另一位说话人")){action->
            if(action==0)input("说话人名称",Edits.name(d,id)){Edits.rename(copy,id,it);applyEdit(copy)}
            else if(others.isEmpty())tip("没有其他说话人")
            else menu("选择另一位",others.map{Edits.name(d,it)}){i->
                confirm("修改整条录音的归属？机器原稿保留。"){Edits.move(copy,id,others[i],action==1);applyEdit(copy)}
            }
        }
    }
    private fun saveToHome(exit:Boolean=false){
        val u=uri?:return
        val d=doc?:return
        val name=fileName
        if(pressedSave||busy)return
        pressedSave=true
        watch.saveSingle(u,name,singleOriginal?:d.toString(),d.toString()){id->runOnUiThread{
            pressedSave=false
            if(id.isEmpty())return@runOnUiThread
            if(!isDestroyed&&doc===d){activeId=id;if(exit)leave()else display()}
        }}
    }
    private fun adjustSpeed(){
        val p=player?:return
        runCatching{p.playbackParams=p.playbackParams.setSpeed(speed)}
    }
    private fun acceptRerun(result:JSONObject){
        val old=doc
        if(old==null){if(activeId==null)singleOriginal=result.toString();doc=result;raw=false;originalView=false;display();return}
        fun preview(d:JSONObject)=Exporter.render(d,false).take(1200)
        val prompt=panelBody().apply{
            addView(txt("当前稿",15,accent,true));addView(txt(preview(old),14))
            addView(txt("新候选",15,accent,true));addView(txt(preview(result),14))
        }
        android.app.AlertDialog.Builder(this).setTitle("对比转写 · 各预览前 1200 字")
            .setView(ScrollView(this).apply{addView(prompt)}).setNegativeButton("保持原稿",null)
            .setPositiveButton("采用新稿"){_,_->originalView=false;focusIndex=0;applyEdit(result)}.show()
    }
    private val worker=Executors.newSingleThreadExecutor()
    @Volatile private var cancel=false
    private var busy=false
    private var uri:Uri?=null
    private var player:MediaPlayer?=null
    private var openingSaved=0L
    @Volatile private var playbackGeneration=0L
    private var preparingAudio=false
    private var doc:JSONObject?=null
    private var raw=false
    private var ready=false
    private var pendingExport:java.io.File?=null
    private var expectedBytes=0L
    private var preparingExport=false
    private val backupActions by lazy{BackupActions(this)}
    private var initialShareAnswered=false
    private var receivingShare=false
    private var shareStatus:String?=null
    private lateinit var shareBanner:TextView
    private var sharePrompt:android.app.AlertDialog?=null
    override fun onSaveInstanceState(outState:Bundle){
        super.onSaveInstanceState(outState)
        backupActions.saveState(outState)
        outState.putBoolean("initialShareAnswered",initialShareAnswered)
        pendingExport?.let{
            outState.putString("exportName",it.name)
            outState.putLong("exportSize",expectedBytes)
        }
    }
    private lateinit var status:TextView
    private lateinit var file:TextView
    private lateinit var play:ImageView
    private lateinit var start:TextView
    private lateinit var select:TextView
    private lateinit var progress:ProgressBar
    private lateinit var who:Spinner
    private lateinit var route:Spinner
    private lateinit var results:LinearLayout
    private lateinit var seek:DialogueSeek
    private lateinit var locate:ImageView
    private lateinit var time:TextView
    private fun stamp(ms:Int)=String.format(Locale.ROOT,"%02d:%02d",ms/60000,ms/1000%60)
    private fun speaker(i:Int)=if(i<0)"待确认" else "说话人 "+('A'+i)
    private fun setPlaying(on:Boolean){
        play.setImageDrawable(Glyph(if(on)"pause" else "play",inverse))
        play.contentDescription=if(on)"暂停" else "播放"
    }
    @Suppress("DEPRECATION")
    private fun setSurface(surface:Int){
        root.setBackgroundColor(surface)
        window.statusBarColor=surface
        window.navigationBarColor=sheet
        val flags=View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val decor=window.decorView
        decor.systemUiVisibility=if(dark)decor.systemUiVisibility and flags.inv() else decor.systemUiVisibility or flags
    }
    private fun buildUI(){
        root=box().apply{setBackgroundColor(paper);isFocusableInTouchMode=true}
        root.setOnApplyWindowInsetsListener{view,insets->
            @Suppress("DEPRECATION")
            view.setPadding(insets.systemWindowInsetLeft,insets.systemWindowInsetTop,insets.systemWindowInsetRight,insets.systemWindowInsetBottom)
            insets
        }
        header=row();root.addView(header)
        readerNav=box().apply{visibility=View.GONE;pad(12,3)};root.addView(readerNav)
        shareBanner=txt("",14,accent).apply{
            pad(18,8);accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
            setOnClickListener{if(!receivingShare)setShareStatus(null)}
        }
        root.addView(shareBanner);setShareStatus(shareStatus)
        micBanner=button("录音中 · 停止并保存",true){micStop(true)}.apply{
            if(micSaving)text="正在保存本机录音…"
            visibility=if(microphone.active||micSaving)View.VISIBLE else View.GONE
        }.also{root.addView(it)}
        scroll=ScrollView(this).apply{isVerticalScrollBarEnabled=false}
        root.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        body=box()
        scroll.addView(body)
        controls=box();body.addView(controls)
        library=box();body.addView(library)
        single=box();body.addView(single)
        dock=box();root.addView(dock)
        timeline=txt("",13,gray)
        file=txt("尚未选择录音",18,ink,true)
        select=button("重新选择"){startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply{
            type="*/*";addCategory(Intent.CATEGORY_OPENABLE)
            putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("audio/*","video/mp4","application/octet-stream"))
            putExtra(Intent.EXTRA_LOCAL_ONLY,true)
        },20)}
        start=button("开始转写",true){if(busy){cancel=true;start.text="正在停止…"}else launch()}
        who=options("自动估计人数","单人","双人电话","三人","四人","五人","六人").apply{contentDescription="说话人数"}
        route=options("自动判断声道","左右各一人","合并声道").apply{contentDescription="声道处理"}
        setup=box().apply{
            addView(row().apply{addView(glyph("wave",accent,28));gap(10);cell(file)})
            gap(18)
            addView(box().apply{
                background=bg(sheet);pad(14,10)
                addView(txt("说话人数",14,gray));addView(who);rule()
                addView(txt("声道处理",14,gray));addView(route)
            })
            gap(6);addView(txt("电话可选双人。只有两人分别录在左右声道时，才选择「左右各一人」。",14,gray))
        }
        single.addView(setup)
        progress=ProgressBar(this,null,android.R.attr.progressBarStyleHorizontal).apply{max=100}
        status=txt("",14,gray)
        single.addView(status);single.addView(progress)
        single.addView(start);single.addView(select)
        results=box();single.addView(results)
        seek=DialogueSeek(this).apply{contentDescription="播放进度";minimumHeight=dp(48)}
        seek.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener{
            override fun onProgressChanged(s:SeekBar,p:Int,from:Boolean){if(from&&ready){
                player?.seekTo(p.toLong(),MediaPlayer.SEEK_CLOSEST);time.text=stamp(p);highlight(p)
            }}
            override fun onStartTrackingTouch(s:SeekBar){}
            override fun onStopTrackingTouch(s:SeekBar){}
        })
        play=icon("play","播放",inverse,accent){
            if(!ready)tip("原录音不可用")
            else if(player?.isPlaying==true)pause() else {player?.start();adjustSpeed();setPlaying(true)}
        }
        time=txt("00:00",13,gray)
        endTime=txt("00:00",13,gray)
        rate=button(speedLabel()){speeds()}.apply{minWidth=dp(52);textSize=14f;contentDescription="播放速度"}
        audio=box().apply{
            setBackgroundColor(sheet);rule()
            addView(row().apply{
                pad(16,0);addView(time);cell(seek);addView(endTime)
            })
            addView(row().apply{
                setPadding(dp(12),0,dp(12),dp(10))
                cell(rate)
                addView(icon("rewind","后退 5 秒",ink){if(ready)jump((player?.currentPosition?:0)-5000)})
                gap(10);addView(play);gap(10)
                addView(icon("skip","前进 5 秒",ink){if(ready)jump((player?.currentPosition?:0)+5000)})
                locate=icon("locate","定位当前播放段",accent){
                    if(turnStarts.isNotEmpty()){
                        val i=currentTurn(turnStarts,seek.progress).coerceAtLeast(0)
                        focusCard(i)
                    }
                }
                cell(row().apply{gravity=Gravity.CENTER;addView(locate)})
            })
        }
        nav=row()
        scroll.setOnScrollChangeListener{_,_,y,_,_->
            if(page==3&&!raw&&activeId!=null&&y>results.top){
                val offset=y-results.top
                for(i in 0 until results.childCount){
                    val card=results.getChildAt(i)
                    val index=card.tag as? Int?:continue
                    if(card.bottom>offset){if(index!=focusIndex)remember(index);break}
                }
            }
        }
        setContentView(root);root.requestFocus();root.post(updateTime)
    }
    override fun onCreate(b:Bundle?){
        super.onCreate(b)
        backupActions.restore(b)
        b?.getString("exportName")?.takeIf{it.matches(Regex("export-[0-9]+[.]tmp"))}?.let{
            pendingExport=java.io.File(cacheDir,it)
            expectedBytes=b.getLong("exportSize")
        }
        cacheDir.listFiles()?.filter{it!=pendingExport && it.name.matches(Regex("export-[0-9]+[.]tmp")) &&
            System.currentTimeMillis()-it.lastModified()>86400000L}?.forEach{it.delete()}
        cacheDir.listFiles()?.filter{it.isDirectory && it.name.matches(Regex("run-[0-9]+")) && System.currentTimeMillis()-it.lastModified()>3600000}?.forEach{it.deleteRecursively()}
        buildUI()
        if(android.os.Build.VERSION.SDK_INT>=33)onBackInvokedDispatcher.registerOnBackInvokedCallback(0){back()}
        redraw()
        initialShareAnswered=b?.getBoolean("initialShareAnswered")==true
        if(!initialShareAnswered)offerShare(intent,true)
    }
    override fun onNewIntent(intent:Intent){
        super.onNewIntent(intent);offerShare(intent)
    }
    @Suppress("DEPRECATION")
    private fun offerShare(incoming:Intent,initial:Boolean=false){
        if(incoming.action!=Intent.ACTION_SEND)return
        if(receivingShare||sharePrompt!=null){tip("已有一条分享录音正在处理");return}
        fun answered(){if(initial)initialShareAnswered=true}
        val clip=incoming.clipData
        val explicit=runCatching{
            if(android.os.Build.VERSION.SDK_INT>=33)incoming.getParcelableExtra(Intent.EXTRA_STREAM,Uri::class.java)
            else incoming.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        }.getOrNull()
        val clipUri=clip?.takeIf{it.itemCount==1}?.getItemAt(0)?.uri
        val uri=explicit?:clipUri
        if(uri==null||uri.scheme!="content"||!incoming.type.orEmpty().startsWith("audio/")||
            (clip?.itemCount?:0)>1||(explicit!=null&&clipUri!=null&&explicit!=clipUri)||
            incoming.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION==0){
            answered();tip("请从录音机分享一条可读取的音频");return
        }
        val dialog=android.app.AlertDialog.Builder(this).setTitle("导入这一条录音？")
            .setMessage("保存一份副本到听叙，只在本机转写，之后也可以回听。不修改录音机里的原件。")
            .setNegativeButton("取消"){_,_->answered()}
            .setPositiveButton("保存并转写"){_,_->
                answered();receivingShare=true
                if(page==4&&!busy&&!pressedSave)tab(0)
                setShareStatus("正在保存分享的录音…")
                watch.receiveShare(uri,copied={runOnUiThread{
                    if(!isDestroyed&&!isFinishing&&receivingShare)setShareStatus("副本已保存，正在加入转写队列…")
                }}){ok,message->runOnUiThread{
                    receivingShare=false
                    if(isDestroyed||isFinishing)return@runOnUiThread
                    setShareStatus(if(ok)null else message)
                    if(ok){if(page==0)render();tip(message)}
                }}
            }
            .create()
        sharePrompt=dialog
        dialog.setOnCancelListener{answered()}
        dialog.setOnDismissListener{if(sharePrompt===dialog)sharePrompt=null}
        dialog.show()
    }
    private fun setShareStatus(message:String?){
        shareStatus=message
        shareBanner.text=message.orEmpty()
        shareBanner.visibility=if(message==null)View.GONE else View.VISIBLE
        shareBanner.isClickable=message!=null&&!receivingShare
    }
    private fun shareHelp(){
        android.app.AlertDialog.Builder(this).setTitle("从小米录音机分享")
            .setMessage("1. 打开小米录音机，选中一条普通录音。\n2. 点分享，选「听叙」，再点「保存并转写」。\n3. 在听叙的任务页看进度，完成后可回听。\n\nAndroid 不允许听叙扫描 Android/data。如果想自动处理新增，请先在录音机把文件导出到 Documents 等共享目录，再在下面选择该文件夹。")
            .setNegativeButton("知道了",null)
            .setPositiveButton("选择共享目录"){_,_->pick(Origin.RECORDER,true)}.show()
    }
    override fun onConfigurationChanged(newConfig:android.content.res.Configuration){
        micStop(false);super.onConfigurationChanged(newConfig)
        val n=who.selectedItemPosition;val m=route.selectedItemPosition
        val oldStatus=status.text;val oldFile=file.text;val oldProgress=progress.progress
        browse.y=scroll.scrollY
        root.removeCallbacks(poll);controls.removeCallbacks(lookup);root.removeCallbacks(updateTime)
        buildUI()
        who.setSelection(n);route.setSelection(m);file.text=oldFile;status.text=oldStatus;progress.progress=oldProgress
        if(ready){seek.max=player!!.duration;seek.progress=player!!.currentPosition;time.text=stamp(seek.progress);endTime.text=stamp(seek.max);setPlaying(player!!.isPlaying)}
        redraw();root.post(poll)
    }
    private fun importFile(u:Uri){
        if(page!=3)push(3)
        who.setSelection(0);route.setSelection(0);readerFilter=ReaderFilter();pinnedHit=0;load(u);display()
    }
    private var manualScanning=false
    private var manualScanResult:Pair<Boolean,String>?=null
    private fun scanFromTasks(){
        if(manualScanning)return
        manualScanning=true;manualScanResult=null;headerView();render()
        watch.refresh{needsSource,message->runOnUiThread{
            manualScanning=false
            if(isDestroyed||isFinishing)return@runOnUiThread
            manualScanResult=needsSource to message
            // Never open a result dialog from an asynchronous callback. The
            // share confirmation (or any other open decision) stays on top.
            if(page==0){headerView();render()}
        }}
    }
    private fun headerView(){
        header.removeAllViews()
        val name=when(page){4->"录音";0->"任务";5->"客户";2->"设置";1->"历史补转";6->mask(watch.customers[browse.client]?.name?:"客户档案")
            else->if(doc==null)"导入录音" else activeId?.let{key->watch.summaries[key]?.title?.takeIf{it.isNotBlank()}?.let{mask(it)}}?:mask(fileName)}
        header.apply{
            pad(if(pages.nested)6 else 18,if(pages.nested)4 else 10)
            if(pages.nested)addView(icon("back","返回"){back()})
            cell(txt(name,if(pages.nested)18 else 31,ink,true).apply{trimTo();isAccessibilityHeading=true})
            when(page){
                5->addView(icon("plus","新建客户",inverse,accent){profileEditor()})
                6->watch.customers[browse.client]?.let{p->addView(icon("more","管理客户"){manageProfile(p)})}
                4->{
                    addView(button("开始录音"){micStart()})
                    addView(icon("plus","导入录音",inverse,accent){launchImport()})
                }
                0->addView(button(if(manualScanning)"扫描中…" else "扫描录音"){scanFromTasks()}.apply{
                    isEnabled=!manualScanning
                })
                3->if(doc!=null&&!busy){
                    if(!raw)addView(icon("search","查找原话"){findInReader()})
                    addView(icon("share","导出转写稿"){exports()})
                    addView(icon("more","更多操作"){more()})
                }
            }
        }
    }
    private fun push(target:Int,client:String=""){
        browse.y=scroll.scrollY;hideKeys();pages.push(target,client)
        if(target==1)selectedIds.clear()
        redraw()
    }
    private fun tab(target:Int){
        browse.y=if(page==target)0 else scroll.scrollY
        hideKeys();pages.select(target);redraw()
    }
    private fun back(){
        if(pressedSave){tip("正在保存转写稿");return}
        if(page==3&&busy){confirm("停止当前转写？"){cancel=true;start.text="正在停止…"};return}
        if(page==3&&doc!=null&&activeId==null){
            menu("转写稿尚未保存",listOf("保存到录音页","放弃并返回")){if(it==0)saveToHome(true)else leave()};return
        }
        leave()
    }
    private fun leave(){
        if(page==3){
            pause();releasePlayer();doc=null;uri=null;activeId=null;readerFilter=ReaderFilter();pinnedHit=0
            raw=false;originalView=false;results.removeAllViews();cards.clear();turnStarts=IntArray(0)
        }
        hideKeys()
        if(pages.back())redraw()else if(page!=4)tab(4)else moveTaskToBack(true)
    }
    private fun redraw(){
        openingSaved++;request++;controls.removeCallbacks(lookup);matches=emptyMap()
        readerNav.visibility=View.GONE;readerNav.removeAllViews()
        controls.removeAllViews();segmentBar=null
        library.removeAllViews()
        val margin=maxOf(dp(16),(resources.displayMetrics.widthPixels-dp(690))/2)
        body.setPadding(margin,dp(4),margin,dp(16))
        setSurface(if(page==3&&doc!=null)sheet else paper)
        headerView()
        dock.removeAllViews()
        single.visibility=if(page==3)View.VISIBLE else View.GONE
        library.visibility=if(page==3)View.GONE else View.VISIBLE
        controls.visibility=if(page==3)View.GONE else View.VISIBLE
        if(page==3){display();scroll.scrollTo(0,0);return}
        if(page in listOf(1,4,6))filters()
        if(page!=1){
            nav=row().apply{setBackgroundColor(sheet);pad(6,5)}
            for((i,title,icon) in listOf(Triple(4,"录音","wave"),Triple(0,"任务","queue"),Triple(5,"客户","contacts"),Triple(2,"设置","gear"))){
                val chosen=page==i||page==6&&i==5
                val color=if(chosen)accent else gray
                nav.cell(box().apply{
                    gravity=Gravity.CENTER;minimumHeight=dp(58);contentDescription=title
                    isSelected=chosen
                    addView(glyph(icon,color,24));addView(txt(title,12,color,chosen).apply{gravity=Gravity.CENTER;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO})
                    tap{tab(i)}
                })
            }
            dock.rule();dock.addView(nav)
        }
        if(phrase.isNotBlank())search() else render()
        val owner=browse
        scroll.post{if(browse===owner)scroll.scrollTo(0,owner.y)}
    }
    @Deprecated("Legacy Android back")
    override fun onBackPressed(){back()}

    private val updateTime=object:Runnable{
        override fun run(){
            if(isDestroyed)return
            if(ready&&player?.isPlaying==true&&!seek.isPressed){
                seek.progress=player?.currentPosition?:0
                time.text=stamp(seek.progress);highlight(seek.progress)
            }
            root.postDelayed(this,400)
        }
    }
    private fun tip(s:String)=Toast.makeText(this,s,Toast.LENGTH_SHORT).show()
    private fun jump(ms:Int){
        if(!ready){tip(if(preparingAudio)"正在准备回听，请稍后再点" else "原录音不可用，请检查文件夹授权");return}
        highlight(ms);player?.apply{seekTo(ms.coerceIn(0,duration).toLong(),MediaPlayer.SEEK_CLOSEST);start();adjustSpeed()};setPlaying(true)
    }
    private fun pause(){if(ready&&player?.isPlaying==true)player?.pause();setPlaying(false)}
    private var channelMode=0
    private fun monitor(channel:Int){
        if(!ready||channel !in 0..2)return
        val audioPlayer=player?:return
        runCatching{
            audioPlayer.setVolume(if(channel==2)0f else 1f,if(channel==1)0f else 1f)
            channelMode=channel
        }.onFailure{tip("当前输出不支持切换声道")}
    }
    private fun releasePlayer(){
        channelMode=0
        playbackGeneration++;preparingAudio=false;ready=false
        player?.release();player=null
    }
    private fun load(u:Uri,savedName:String?=null){
        releasePlayer()
        seek.progress=0;time.text="00:00";setPlaying(false)
        activeId=null;originalView=false;focusIndex=0;uri=u;doc=null;results.removeAllViews();progress.progress=0
        val selected=savedName?:runCatching{contentResolver.query(u,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{
            if(it.moveToFirst())it.getString(0)else null
        }}.getOrNull()?:"已选择录音"
        singleOriginal=null;fileName=selected;file.text=mask(selected);status.text="准备就绪。电话可选双人，会议可指定人数。"
        val generation=playbackGeneration
        preparingAudio=true
        fun failed(){
            if(generation!=playbackGeneration||isDestroyed||isFinishing)return
            releasePlayer();tip("这个文件无法预听")
            if(page==3)chrome()
        }
        fun prepare(source:MediaPlayer.()->Unit){
            if(generation!=playbackGeneration||isDestroyed||isFinishing)return
            try{
                val p=MediaPlayer()
                player=p
                p.setOnPreparedListener{
                    if(p!==player)return@setOnPreparedListener
                    preparingAudio=false;ready=true;seek.max=p.duration.coerceAtLeast(1)
                    endTime.text=stamp(p.duration);if(page==3)chrome()
                }
                p.setOnCompletionListener{
                    if(p===player){setPlaying(false);seek.progress=0;time.text="00:00";highlight(-1)}
                }
                p.setOnErrorListener{_,_,_->failed();true}
                p.source();p.prepareAsync()
            }catch(_:Exception){failed()}
        }
        if(savedName==null){prepare{setDataSource(this@MainActivity,u)};return}
        // A saved text must not wait for the original audio provider. Open the
        // descriptor off the UI thread; keep all MediaPlayer calls on the UI thread.
        val resolver=applicationContext.contentResolver
        worker.execute{
            if(generation!=playbackGeneration)return@execute
            val fd=runCatching{resolver.openAssetFileDescriptor(u,"r")}.getOrNull()
            runOnUiThread{
                try{if(fd==null)failed() else prepare{setDataSource(fd)}}
                finally{runCatching{fd?.close()}}
            }
        }
    }
    private fun launch(){
        val source=uri?:run{tip("请先选择一条录音");return}
        val people=who.selectedItemPosition
        val mode=route.selectedItemPosition
        if(mode==1 && people!=0 && people!=2){tip("左右各一人模式请选双人或自动人数");return}
        cancel=false;busy=true;select.isEnabled=false;who.isEnabled=false;route.isEnabled=false
        start.text="停止转写";progress.progress=0;status.text="准备本机模型…"
        chrome();scroll.scrollTo(0,0);window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        worker.submit{
            val begin=System.nanoTime()
            try{
                val result=LocalEngine.run(applicationContext,source,people,mode){p,s->
                    runOnUiThread{progress.progress=p;status.text="$s   $p%"}
                    !cancel
                }
                val elapsed=(System.nanoTime()-begin)/1000000
                if(!cancel)runOnUiThread{
                    acceptRerun(result)
                    val path=when(result.getString("route")){
                        "mono"->"单声道";"separate"->"左右分别识别";"mix"->"双声道合并";else->"取有效声道"
                    }
                    status.text="$path    耗时 "+String.format(Locale.ROOT,"%.2f",elapsed/1000.0)+" 秒"
                }
            }catch(e:Throwable){
                runOnUiThread{if(!cancel)tip(e.localizedMessage?:"转写失败");status.text=if(cancel)"已停止" else "未完成 · "+(e.localizedMessage?:e.javaClass.simpleName)}
            }finally{
                runOnUiThread {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    busy=false;select.isEnabled=true;start.text="开始转写";who.isEnabled=true;route.isEnabled=true
                    if(cancel)status.text="已停止";chrome();if(doc!=null)display()
                }
            }
        }
    }
    private fun speedLabel()=speed.toString().removeSuffix(".0")+"×"
    private fun speeds(){
        menu("播放速度",listOf("0.75 倍","正常","1.25 倍","1.5 倍","2 倍")){n->
            speed=floatArrayOf(.75f,1f,1.25f,1.5f,2f)[n];rate.text=speedLabel()
            if(ready&&player?.isPlaying==true)adjustSpeed()
        }
    }
    private fun exports(){
        val d=doc?:return
        menu(if(originalView)"导出机器原稿" else "导出当前稿",listOf("TXT 文本","JSON 数据","SRT 字幕","复制对话")){i->
            when(i){
                0->save(false)
                1->save(true)
                2->save(false,true)
                else->{
                    getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(
                        android.content.ClipData.newPlainText("听叙",Exporter.render(d,false)))
                    tip("已复制")
                }
            }
        }
    }
    private fun more(){
        val d=doc?:return
        val id=activeId
        val actions=linkedMapOf<String,()->Unit>()
        if(id==null)actions["保存到录音页"]={saveToHome()}
        else{
            actions[if(originalView)"返回当前稿" else "查看机器原稿"]={
                watch.read(id,!originalView){x->runOnUiThread{
                    if(doc===d&&x!=null){doc=x;originalView=!originalView;raw=false;display()}
                }}
            }
            watch.state.snapshot.items.firstOrNull{it.id==id}?.let{item->actions["录音信息"]={details(item)};actions["管理录音"]={manage(item)}}
            if(!originalView&&d.optBoolean("edited"))actions["恢复机器原稿"]={
                confirm("放弃所有修订并恢复机器原稿？"){
                    watch.read(id,true){x->runOnUiThread{if(x!=null&&doc===d){
                        originalView=false;doc=x;raw=false;watch.edit(id,x.toString());display()
                    }}}
                }
            }
        }
        actions["导出加密备份"]={
            val item=watch.state.snapshot.items.firstOrNull{it.id==id}
            backupActions.export(d.toString(),fileName,item?.sourceLabel?:"手动导入",
                item?.file?.modified?.takeIf{it>0}?:System.currentTimeMillis(),uri,item?.file?.size?.takeIf{it>0})
        }
        actions[if(raw)"查看分人对话" else "查看未断句原文"]={raw=!raw;display();scroll.scrollTo(0,0)}
        if(uri!=null&&!originalView)actions["重新转写整条录音"]={
            val people=options("自动估计人数","单人","双人电话","三人","四人","五人","六人").apply{setSelection(who.selectedItemPosition)}
            val mode=options("自动判断声道","左右各一人","合并声道").apply{setSelection(route.selectedItemPosition)}
            val content=panelBody().apply{addView(people);addView(mode);addView(txt("完成后可对比新旧稿，再选择是否替换。",14,gray))}
            android.app.AlertDialog.Builder(this).setTitle("重新转写").setView(content).setNegativeButton("取消",null)
                .setPositiveButton("开始转写"){_,_->who.setSelection(people.selectedItemPosition);route.setSelection(mode.selectedItemPosition);launch()}.show()
            Unit
        }
        menu("录音操作",actions.keys.toList()){actions.values.elementAt(it)()}
    }
    private var turnStarts=IntArray(0)
    private var activeTurn=-1
    private val cards=mutableListOf<LinearLayout>()
    private fun highlight(ms:Int){
        val index=currentTurn(turnStarts,ms)
        if(index==activeTurn)return
        cardAt(activeTurn)?.apply{background=bg(Color.TRANSPARENT);isSelected=false}
        cardAt(index)?.apply{background=bg(soft);isSelected=true}
        activeTurn=index
    }
    private fun chrome(){
        headerView()
        val showSetup=doc==null
        locate.visibility=if(showSetup||raw||doc?.optJSONArray("turns")?.length()==0)View.INVISIBLE else View.VISIBLE
        setSurface(if(showSetup)paper else sheet)
        setup.visibility=if(showSetup)View.VISIBLE else View.GONE
        select.visibility=if(showSetup&&!busy)View.VISIBLE else View.GONE
        start.visibility=if(showSetup||busy)View.VISIBLE else View.GONE
        start.text=if(busy)"停止转写" else "开始转写"
        status.visibility=start.visibility;progress.visibility=if(busy)View.VISIBLE else View.GONE
        status.pad(0,12);who.isEnabled=!busy;route.isEnabled=!busy
        dock.removeAllViews()
        if(ready){
            if(doc?.optString("route")=="separate"){
                dock.addView(box().apply{
                    pad(16,4)
                    addView(segmented(listOf("双声道","只听左声道","只听右声道"),channelMode){mode->
                        monitor(mode);chrome()
                    })
                })
            }else if(channelMode!=0)monitor(0)
            dock.addView(audio)
        }
        else if(doc!=null)dock.addView(txt(if(preparingAudio)"正在准备回听…" else "原录音不可用，仍可阅读和导出文字。",14,gray).apply{pad(18,12)})
    }
    private fun display(){
        if(page!=3)return
        chrome()
        seek.bind(doc?.optJSONArray("turns"))
        cards.clear();activeTurn=-1;turnStarts=IntArray(0)
        readerNav.visibility=View.GONE;readerNav.removeAllViews()
        results.removeAllViews()
        val d=doc?:return
        val segments=d.getJSONArray("turns");val alerts=d.getJSONArray("review")
        val overlap=d.getJSONArray("overlap")
        readerStrip(d)
        if(activeId==null){
            results.addView(button("保存到录音页",true){saveToHome()});results.gap(10)
        }
        if(originalView)results.addView(button("机器原稿 · 只读    返回当前稿"){moreOriginal()})
        if(raw){
            results.addView(button("返回分人对话"){raw=false;display()})
            results.addView(txt("未断句原文保留识别时的文字，修订只显示在对话稿中。",14,gray))
            if(d.getString("route")=="separate"){
                val tracks=arrayOf(StringBuilder(),StringBuilder())
                val tokens=d.getJSONArray("tokens")
                for(i in 0 until tokens.length()){
                    val item=tokens.getJSONArray(i);tracks[item.getInt(1)].append(item.getString(2))
                }
                for(i in tracks.indices){
                    results.addView(txt(speaker(i)+" · 独立声道原文",14,accent,true))
                    results.addView(txt(tracks[i].toString().ifEmpty{"本路未识别到文字"},17).apply{setTextIsSelectable(true)})
                }
            }else results.addView(txt(d.getString("raw"),17).apply{setTextIsSelectable(true)})
            return
        }
        val summary=listOfNotNull(if(d.optBoolean("edited"))"已修订" else "对话稿",segments.length().toString()+" 段",
            if(overlap.length()>0)overlap.length().toString()+" 处重叠" else null).joinToString(" · ")
        results.addView(row().apply{
            cell(txt(summary,14,gray).apply{pad(6,8)})
            if(alerts.length()>0)addView(button("待核对 "+alerts.length()){
                showReview(d)
            }.apply{setTextColor(orange)})
        })
        if(segments.length()>0&&uri!=null&&!getSharedPreferences("queue",0).getBoolean("heardHint",false))
            results.addView(txt("点正文回听 · 底部色条表示说话区间",14,accent).apply{pad(6,8)})
        if(d.optBoolean("quietLaneRecovered"))results.addView(txt("另一侧声音较轻，已单独识别。建议核对该声道的原话。",14,orange))
        if(d.optBoolean("speakerImbalance"))results.addView(txt("一人占识别文字的 95% 以上，请核对简短回应。",14,orange))
        if(overlap.length()>0)results.addView(txt(if(d.getString("route")=="separate")"两人同时讲话，可在更多操作里核对独立声道。" else "同一声道有重叠讲话，可能遗漏部分内容。",14,orange))
        if(segments.length()==0)results.addView(txt("未识别到文字，请检查录音或切换声道模式。",15,orange))
        results.rule()
        turnStarts=IntArray(segments.length()){segments.getJSONObject(it).getInt("start")}
        val colors=intArrayOf(accent,tone(0x086957,0x7BE1C6),orange,tone(0x774899,0xD8ABFA))
        // Bind just one bounded range, including after restoring a late
        // reading position or opening the last global-search result.
        val size=segments.length()
        focusIndex=focusIndex.coerceIn(0,(size-1).coerceAtLeast(0))
        windowStart=ReaderGuide.first(size,focusIndex)
        val end=minOf(windowStart+ReaderGuide.pageSize,size)
        if(windowStart>0)results.addView(button("上一页 · 第 "+(windowStart-ReaderGuide.pageSize+1)+" 至 "+windowStart+" 段"){
            remember(windowStart-ReaderGuide.pageSize);display();scroll.scrollTo(0,0)
        })
        for(position in windowStart until end){
                val t=segments.getJSONObject(position)
                val a=t.getInt("start");val b=t.getInt("end");val id=t.getInt("speaker")
                val name=Edits.name(d,id)
                val text=t.getString("text")
                val card=box().apply{
                    setPadding(dp(8),dp(2),dp(8),dp(12))
                    addView(row().apply{
                        cell(txt(name,15,if(id<0)orange else colors[id%4],true).apply{
                            minHeight=dp(48);gravity=Gravity.CENTER_VERTICAL
                            if(!originalView&&!busy)tap{if(id<0)editTurn(position)else personMenu(id)}
                        })
                        addView(txt(if(large)stamp(a)else stamp(a)+" – "+stamp(b),13,gray))
                        if(!originalView&&!busy)addView(icon("edit","修订第 "+(position+1)+" 段",gray){remember(position);editTurn(position)})
                    })
                    addView(txt(text,18).apply{
                        setLineSpacing(dp(6).toFloat(),1f)
                        setText(emphasis(text,readerFilter.needle))
                    })
                    tap{if(ready)getSharedPreferences("queue",0).edit().putBoolean("heardHint",true).apply();remember(position);jump(a)}
                }
                if(readerFilter.active&&position==pinnedHit)card.background=bg(soft,14)
                card.tag=position;cards.add(card);results.addView(card)
                if(position==focusIndex&&(position>0||readerFilter.active))card.post{
                    if(page==3&&card.isAttachedToWindow&&doc===d)scroll.scrollTo(0,results.top+card.top)
                }
        }
        if(end<size)results.addView(button("下一页 · 第 "+(end+1)+" 至 "+minOf(size,end+ReaderGuide.pageSize)+" 段"){
            remember(end);display()
        })
        if(size>ReaderGuide.pageSize)results.addView(txt("第 "+(windowStart+1)+"–"+end+" 段 / 共 "+size+" 段",13,gray).apply{
            gravity=Gravity.CENTER;pad(4,12)
        })
        if(ready&&seek.progress>0)highlight(seek.progress)
    }
    private fun moreOriginal(){
        val id=activeId?:return
        watch.read(id){x->runOnUiThread{if(page==3&&id==activeId&&x!=null){
            doc=x;originalView=false;raw=false;display()
        }}}
    }

    private fun save(json:Boolean,srt:Boolean=false){
        val d=doc?:return
        if(preparingExport||pendingExport!=null)return
        preparingExport=true
        val intent=Intent(Intent.ACTION_CREATE_DOCUMENT).apply{
            addCategory(Intent.CATEGORY_OPENABLE);putExtra(Intent.EXTRA_LOCAL_ONLY,true)
            type=if(json)"application/json" else if(srt)"application/x-subrip" else "text/plain"
            putExtra(Intent.EXTRA_TITLE,if(json)"听叙-时间轴.json" else if(srt)"听叙-字幕.srt" else "听叙-对话.txt")
        }
        val text=if(srt)Edits.srt(d)else Exporter.render(d,json)
        worker.execute{
            var tmp:java.io.File?=null
            val file=runCatching{
                require(text.isNotBlank())
                java.io.File.createTempFile("export-",".tmp",cacheDir).also{
                    tmp=it
                    it.writeText(text)
                }
            }.getOrNull()
            runOnUiThread{
                preparingExport=false
                if(isFinishing||isDestroyed){tmp?.delete();return@runOnUiThread}
                if(file==null){tmp?.delete();tip("无法准备导出，请检查文稿和可用空间");return@runOnUiThread}
                pendingExport=file
                expectedBytes=file.length()
                try{startActivityForResult(intent,21)}catch(_:Exception){
                    file.delete();pendingExport=null;tip("无法打开系统保存页")
                }
            }
        }
    }
    private fun finishExport(uri:Uri?){
        val file=pendingExport
        val size=expectedBytes
        pendingExport=null
        expectedBytes=0
        if(uri==null){file?.delete();return}
        if(file==null||size<=0L||file.length()!=size){
            file?.delete();tip("导出内容已失效，请重新导出");return
        }
        val app=applicationContext
        kotlin.concurrent.thread(name="TingXu-export"){
            val ok=try{
                file.inputStream().use{input->
                    requireNotNull(app.contentResolver.openOutputStream(uri,"wt")).use{output->
                        check(input.copyTo(output)==size)
                    }
                }
                true
            }catch(_:Exception){false}finally{file.delete()}
            runOnUiThread{Toast.makeText(app,if(ok)"已导出" else "无法写入所选位置，请重新导出",Toast.LENGTH_SHORT).show()}
        }
    }
    override fun onActivityResult(code:Int,res:Int,data:Intent?){
        super.onActivityResult(code,res,data)
        if(backupActions.handle(code,res,data))return
        if(code==21){finishExport(if(res==RESULT_OK)data?.data else null);return}
        if(code in 40..43 && (res!=RESULT_OK||data?.data==null)){
            android.app.AlertDialog.Builder(this).setTitle("未接入，原设置保留")
                .setMessage("目录无法点选时，请从内部存储选择 MIUI 或 sound_recorder，再勾选来源。")
                .setPositiveButton("手动浏览"){_,_->pick(null,true)}.setNegativeButton("取消",null).show()
            return
        }
        val u=data?.data?:return
        if(res!=RESULT_OK)return
        when(code){
            in 40..43->reviewFolder(code,u)
            20->{
                runCatching{contentResolver.takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION)}
                importFile(u)
            }

        }
    }
    private val watch by lazy{Watch.get(this)}
    private val owner=Any()
    private lateinit var library:LinearLayout
    private lateinit var nav:LinearLayout
    private lateinit var single:LinearLayout
    private lateinit var scroll:ScrollView
    private lateinit var timeline:TextView
    private var activeProgress:TextView?=null
    private var bulk:TextView?=null
    private val selectedIds=linkedSetOf<String>()
    private var last:WatchState?=null
    private var lastInterruptionAt=0L
    private var lastPlanStatus:PlanState?=null
    private val date=java.text.SimpleDateFormat("MM-dd HH:mm",Locale.CHINA)
    private val clock=java.text.SimpleDateFormat("HH:mm:ss",Locale.CHINA)
    private val poll=object:Runnable{
        override fun run(){
            if(isDestroyed)return
            val s=watch.state
            val prev=last
            if(s!==prev){
                val queued=s.snapshot.items.count{it.stage==Stage.QUEUED||it.stage==Stage.RUNNING||it.stage==Stage.SETTLING}
                last=s
                if(s.message.isNotEmpty()&&prev?.message!=s.message)tip(s.message)
                timeline.text=if(s.scanTime==0L)"仅在本机处理" else "上次扫描 "+clock.format(java.util.Date(s.scanTime))+"  ·  待处理 "+queued
                val indexChanged=lastSummaries!==watch.summaries
                lastSummaries=watch.summaries
                if(indexChanged&&phrase.isNotBlank())search()
                if((page==3||page==6)&&indexChanged)headerView()
                val interruptionAt=watch.diary.interruption?.detected?:0L
                val newInterruption=lastInterruptionAt!=interruptionAt
                lastInterruptionAt=interruptionAt
                val planChanged=lastPlanStatus!=watch.plan.state
                lastPlanStatus=watch.plan.state
                if(page==2||page==5||page==4&&(newInterruption||planChanged)||
                    indexChanged||prev?.snapshot!=s.snapshot||prev.errors!=s.errors||prev.message!=s.message)render()
            }
            activeProgress?.text=watch.progress
            root.postDelayed(this,650)
        }
    }
    override fun onStart(){
        super.onStart();watch.attach(owner);root.post(poll)
    }
    override fun onStop(){
        openingSaved++;previewDialog?.dismiss();stopSample();watch.detach(owner);root.removeCallbacks(poll);super.onStop()
    }
    private fun confirm(question:String,action:()->Unit){
        android.app.AlertDialog.Builder(this).setMessage(question).setNegativeButton("取消",null)
            .setPositiveButton("确认"){_,_->action()}.show()
    }
    private var requestedMinutes=30
    private fun askFolder(o:Origin){
        android.app.AlertDialog.Builder(this).setTitle("接入"+o.title)
            .setMessage(if(o==Origin.RECORDER)
                "请选择录音所在的共享文件夹。旧版小米可能用 "+o.folder+"；新版录音若存于 Android/data，请回录音机分享，或在录音机导出到 Documents 等共享目录。"
                else "小米常用位置\n"+o.folder+"\n\n在系统页面选择文件夹即可，即使看不到音频也能授权。若子目录选不了，可选 sound_recorder 后勾选来源。\n\n返回后请核对实际路径和扫描数量。已有文件需要在「历史补转」中勾选，新增录音自动转写。")
            .setNegativeButton("取消",null).setPositiveButton("选文件夹"){_,_->pick(o)}.show()
    }
    private fun since(t:Long)=if(t<=0)"暂无记录" else java.text.SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA).format(java.util.Date(t))
    private fun actualPath(f:Folder)=mask(runCatching{
        Trees.id(Uri.parse(f.tree)).removePrefix("primary:")
    }.getOrDefault(f.name))
    private fun sessionStart(minutes:Int,ask:Boolean=true){
        if(watch.state.snapshot.folders.none{it.value.enabled}){tip("请先接入并开启录音来源");return}
        if(android.os.Build.VERSION.SDK_INT>=33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS")!=0 && ask){
            requestedMinutes=minutes
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"),72);return
        }
        if(!Listening.allowed(this)){
            confirm("持续扫描需要显示停止按钮。是否前往系统设置开启听叙通知？"){
                openSystem(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            };return
        }
        runCatching{startForegroundService(Intent(this,Listening::class.java).putExtra("minutes",minutes))}
            .onFailure{watch.failedSession()}
    }
    override fun onRequestPermissionsResult(code:Int,permissions:Array<out String>,results:IntArray){
        super.onRequestPermissionsResult(code,permissions,results)
        if(code==74){
            tip(if(results.firstOrNull()==0)"已授权；点「开始录音」才会使用麦克风" else "未授权麦克风；仍可导入或分享录音")
            return
        }
        if(code==73){
            if(results.firstOrNull()==0)watch.contacts(true)
            else tip("未授权，仍可手动添加客户")
            return
        }
        if(code==72){
            if(results.firstOrNull()==0)sessionStart(requestedMinutes,false)
            else tip("未开启持续扫描，仍可使用定期扫描")
        }
    }
    private fun openSystem(action:String){
        runCatching{
            startActivity(Intent(action).apply{
                if(action==android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)putExtra(android.provider.Settings.EXTRA_APP_PACKAGE,packageName)
                else data=Uri.parse("package:"+packageName)
            })
        }.onFailure{tip("请在系统设置中找到听叙")}
    }
    private fun diagnostics(){
        val pm=getSystemService(android.os.PowerManager::class.java)
        val am=getSystemService(android.app.ActivityManager::class.java)
        val plan=watch.plan.state
        val lines=listOf(
            "上次扫描   "+since(watch.diary.scanned),
            "最近转写完成   "+since(watch.diary.done),
            "持续模式锁屏完成   "+since(watch.diary.lockedContinuous),
            "定期模式锁屏完成   "+since(watch.diary.lockedPeriodic),
            "重开补转   "+since(watch.diary.recovered),
            "中断任务后台续转   "+since(watch.diary.recoveredBackground),
            "恢复已有稿件（未重转）   "+since(watch.diary.restoredResult),
            "上次持续扫描中断   "+(watch.diary.interruption?.let{since(it.detected)+" · "+it.reason}?:"暂无记录"),
            "系统计划   "+plan.status.label,
            "系统等待状态   "+watch.plan.pendingLabel(),
            "最近成功登记   "+since(plan.registeredAt),
            "最近系统派发定期扫描   "+since(watch.diary.periodicDispatch),
            "最近确认计划丢失   "+since(plan.lostAt)+(if(plan.lostAt>0)" · "+plan.lossTrigger.label else ""),
            "最近重新登记   "+since(plan.restoredAt),
            "同期系统进程记录   "+watch.plan.relatedExit.ifBlank{"未取得可对应的系统记录"}+"（不能据此识别 HyperOS 清理来源）",
            "上次系统停止本轮定期任务   "+since(watch.plan.stopAt)+" · "+watch.plan.lastStop.ifBlank{"暂无分类"},
            "最近后台扫描成功   "+since(watch.diary.background),
            "其中息屏扫描成功   "+since(watch.diary.locked),
            "最近返回前台补扫   "+since(watch.diary.catchup),
            "持续扫描通知   "+if(Listening.allowed(this))"允许" else "未允许",
            "系统后台限制   "+if(am.isBackgroundRestricted)"已限制" else "未报告限制",
            "电池优化   "+if(pm.isIgnoringBatteryOptimizations(packageName))"已豁免" else "未豁免",
            "省电模式   "+if(pm.isPowerSaveMode)"已开启" else "未开启",
            "小米还可能单独清理后台。可在应用信息中检查省电策略、自启动和通知。系统没有提供可靠的锁屏清理开关读数。",
            "扫描成功表示读完开启的目录，不代表已完成转写。锁屏完成要求发现、引擎开始、识别结束和稿件保存都在同一次后台锁屏期间。前台补转单列。系统强停后须用户正常打开。",
            "诊断心跳（系统深度空闲不能通过保活绕过）",watch.diary.pulse.ifBlank{"尚无持续扫描心跳"},
            "最近请求或进行中的查询",watch.diary.scanInFlight.ifBlank{"没有未结束查询"},
            "扫描请求、开始、结束及来源结果（最近 14 轮）",watch.diary.pipeline.ifBlank{"暂无记录"},
            "样本阶段证据（最多 12 条）",watch.diary.evidence.ifBlank{"暂无记录"},
            "最近记录（最多 40 条）",watch.diary.events.ifBlank{"暂无记录"})
        android.app.AlertDialog.Builder(this).setTitle("后台诊断").setMessage(lines.joinToString("\n\n"))
            .setPositiveButton("完成",null).setNegativeButton("应用信息"){_,_->openSystem(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS)}
            .setNeutralButton("复制记录"){_,_->
                getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText("听叙诊断",lines.joinToString("\n")))
                tip("已复制，不含文件名和正文")
            }.show()
    }
    private var sample:MediaPlayer?=null
    private var previewDialog:android.app.AlertDialog?=null
    private fun stopSample(){sample?.release();sample=null}
    private fun audition(t:Item){
        stopSample()
        val info=txt("正在读取录音…",16).apply{pad(18,16)}
        val dialog=android.app.AlertDialog.Builder(this).setTitle(headline(t)).setView(info)
            .setPositiveButton("关闭",null).setNeutralButton("暂停",null).create()
        previewDialog=dialog
        dialog.setOnDismissListener{if(previewDialog===dialog){stopSample();previewDialog=null}}
        dialog.show()
        val toggle=dialog.getButton(-3)
        toggle.isEnabled=false
        fun fail(){stopSample();toggle.isEnabled=false;info.text="无法试听，请检查录音和目录权限"}
        val mp=MediaPlayer()
        sample=mp
        mp.setOnErrorListener{_,_,_->if(sample===mp)fail();true}
        mp.setOnPreparedListener{
            if(sample===mp){
                info.text=t.origin.title+" · "+stamp(mp.duration)+"\n仅试听，不会加入转写队列"
                toggle.isEnabled=true
                runCatching{mp.start()}.onFailure{fail()}
            }
        }
        mp.setOnCompletionListener{toggle.text="重播"}
        toggle.setOnClickListener{
            if(sample===mp)runCatching{
                if(mp.isPlaying){mp.pause();toggle.text="继续"}else{mp.start();toggle.text="暂停"}
            }.onFailure{fail()}
        }
        runCatching{mp.setDataSource(this,Uri.parse(t.file.uri));mp.prepareAsync()}.onFailure{fail()}
    }
    private fun reviewFolder(code:Int,u:Uri){
        val path=runCatching{Trees.id(u).substringAfter(':')}.getOrNull()
        if(path.isNullOrBlank()){tip("请选择本机录音目录");return}
        val leaf=path.substringAfterLast('/')
        val group=u.authority=="com.android.externalstorage.documents"&&leaf in listOf("MIUI","sound_recorder")
        val options=Origin.values()
        val chosen=BooleanArray(3){if(code==43)group else it==code-40}
        if(!group&&code==43)when(leaf){"call_rec"->chosen[1]=true;"app_rec"->chosen[2]=true}
        val dialog=android.app.AlertDialog.Builder(this)
            .setTitle(mask(path)+"\n选择来源 · 历史仅登记")
            .setNegativeButton("取消",null)
        if(group)dialog.setMultiChoiceItems(options.map{it.title+" · "+it.folder.substringAfterLast('/')}.toTypedArray(),chosen){_,i,v->chosen[i]=v}
        else dialog.setSingleChoiceItems(options.map{it.title}.toTypedArray(),chosen.indexOf(true)){_,i->chosen.fill(false);chosen[i]=true}
        dialog.setPositiveButton("下一步"){_,_->
            val selected=options.filter{chosen[it.ordinal]}
            if(selected.isEmpty()){tip("未选择来源，未改变设置");return@setPositiveButton}
            val routes=runCatching{selected.joinToString("\n"){it.title+" → "+mask(Trees.id(Trees.target(u,it)).substringAfter(':'))}}
                .getOrElse{tip(it.message?:"请重新选择目录");return@setPositiveButton}
            confirm(routes+"\n\n只自动转写新增录音。更换路径将移除对应来源未完成任务，保留文稿。确认接入？"){
                watch.choose(selected,u){message->runOnUiThread{
                    if(!isDestroyed&&!isFinishing)android.app.AlertDialog.Builder(this)
                        .setTitle("接入结果").setMessage(mask(message)+"\n\n已有录音可在历史补转中选择。")
                        .setPositiveButton("完成",null).show()
                }}
            }
        }.show()
    }
    private fun pick(o:Origin?,manual:Boolean=false){
        try{
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply{
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION)
                if(!manual)putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI,
                    android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents","primary:"+(o?:Origin.RECORDER).folder))
            },40+(o?.ordinal?:3))
        }catch(e:Exception){if(!manual)pick(o,true) else tip("请启用系统文件选择器后重试")}
    }
    private fun openSaved(t:Item,atMs:Int?=null){
        if(busy){tip("请先等待单条转写结束");return}
        val origin=browse;val ticket=++openingSaved
        watch.read(t.id){result->runOnUiThread{
            if(isDestroyed||isFinishing||busy||origin!==browse||ticket!=openingSaved)return@runOnUiThread
            if(result==null){tip("无法读取保存的转写稿");return@runOnUiThread}
            val needle=phrase
            val source=watch.audioUri(t)
            if(source!=null)load(source,t.file.name)else{
                releasePlayer();uri=null;file.text=mask(t.file.name)
                seek.progress=0;setPlaying(false);time.text="00:00"
            }
            activeId=t.id;originalView=false;fileName=t.file.name
            val turns=result.getJSONArray("turns")
            val hit=if(needle.isNotEmpty()&&atMs==null)(0 until turns.length()).firstOrNull{turns.getJSONObject(it).getString("text").contains(needle,true)} else null
            readerFilter=if(hit==null)ReaderFilter()else ReaderFilter(needle)
            val linked=atMs?.let{time->(0 until turns.length()).firstOrNull{
                val turn=turns.getJSONObject(it)
                turn.getInt("start")/1000==time/1000
            }?:(0 until turns.length()).lastOrNull{turns.getJSONObject(it).getInt("start")<=time}}
            focusIndex=linked?:hit?:getSharedPreferences("queue",0).getInt("pos"+t.id,0)
            pinnedHit=focusIndex
            who.setSelection(t.origin.people);route.setSelection(0)
            progress.progress=100;doc=result;raw=false
            status.text=if(t.present)"已保存的转写稿 · 可点段落回听" else "已保存的转写稿 · 原录音已变化或不可访问"
            push(3)
        }}
    }
    private fun sources(s:WatchState){
        section("自动转写")
        group().entry("folder","接入小米录音目录","一次选择，分别开启普通、电话和微信录音","选择"){
            android.app.AlertDialog.Builder(this).setTitle("小米录音目录")
                .setMessage("打开内部存储 → MIUI → sound_recorder，点「使用此文件夹」。若无法选中，可选上一级 MIUI。随后勾选要开启的来源。\n\n系统会授予所选目录树的读取权限，听叙只扫描勾选的目录。共用授权在最后一个来源解除后释放。也可在下方逐项选择。")
                .setPositiveButton("定位录音目录"){_,_->pick(null)}
                .setNeutralButton("手动浏览"){_,_->pick(null,true)}.setNegativeButton("取消",null).show()
        }
        val list=group()
        for(o in Origin.values()){
            val f=s.snapshot.folders[o]
            val detail=when{
                s.checking==o->"正在检查所选目录…"
                f==null->"未接入"
                !f.enabled->actualPath(f)+"\n自动转写已关闭"
                s.errors[o]!=null->actualPath(f)+"\n"+s.errors[o]
                s.times[o]==null->actualPath(f)+"\n正在扫描…"
                else->actualPath(f)+"\n"+(s.sourceDetails[o]?:"已扫描")+" · "+clock.format(java.util.Date(s.times.getValue(o)))
            }
            list.entry(sourceIcon(o),o.title,detail,
                when{ s.checking==o->"检查中";f==null->"选文件夹";!f.enabled->"已关闭";o in s.errors->"需检查";else->"已开启"}){
                if(s.checking!=null)tip("正在检查目录，请稍候")
                else if(o in s.errors&&f!=null)menu(o.title,listOf("重新授权","解除目录授权")){i->if(i==0)confirm("请重新选择原目录。选择其他目录会移除未完成任务，保留文稿。"){askFolder(o)}else confirm("解除目录授权并保留文稿？"){watch.forget(o)}}
                else if(f==null)askFolder(o)
                else menu(o.title,listOf(if(f.enabled)"关闭自动转写" else "开启自动转写","更换文件夹","解除目录授权")){i->
                    when(i){
                        0->if(f.enabled)confirm("关闭后，等待中的录音会转为历史。重新开启时只转写之后的新增录音。"){watch.enable(o,false)}
                            else watch.enable(o,true)
                        1->confirm("更换目录将移除本来源未完成的任务，已存文字保留。"){askFolder(o)}
                        2->confirm("解除授权并移除未完成任务？已保存文字保留，原音回听可能不可用。"){watch.forget(o)}
                    }
                }
            }
        }
        library.addView(txt("自动扫描只处理所选共享文件夹的新增录音。微信共用目录中来源不明的文件，需在历史补转中确认。",14,gray).apply{pad(6,10)})
        group().entry("wave","普通录音找不到？","新版小米的 Android/data 无法授权。从录音机分享一条，或导出到共享文件夹。","查看"){shareHelp()}
        section("转写偏好")
        group().apply{
            addView(Switch(this@MainActivity).apply{
                text="仅充电时补转历史录音";textSize=16f;setTextColor(ink);pad(14,12);minHeight=dp(60)
                isChecked=watch.chargeOnly;switchPadding=dp(10)
                setOnCheckedChangeListener{_,v->watch.onlyCharging(v)}
            })
            entry("history","历史补转"){push(1)}
        }
        section("后台扫描")
        library.addView(txt("上次扫描　"+since(watch.diary.scanned)+"\n最近转写完成　"+since(watch.diary.done)+
            "\n持续模式锁屏完成　"+since(watch.diary.lockedContinuous)+"\n定期模式锁屏完成　"+since(watch.diary.lockedPeriodic)+
            "\n重开补转　"+since(watch.diary.recovered),14,ink).apply{pad(6,8)})
        val on=s.snapshot.folders.values.any{it.enabled}
        val running=watch.until>0
        group().apply{
            entry("refresh","持续扫描",if(running)"预计 "+clock.format(java.util.Date(watch.until))+" 结束"
                else if(on)"通过可见通知尝试锁屏时处理新增录音" else "请先开启录音来源",if(running)"停止" else "开启"){
                when{
                    running->stopService(Intent(this@MainActivity,Listening::class.java))
                    !on->tip("请先接入并开启录音来源")
                    else->menu("持续扫描会增加耗电，可随时从通知栏停止",listOf("5 分钟诊断","30 分钟","1 小时")){sessionStart(listOf(5,30,60)[it])}
                }
            }
            val plan=watch.plan.state
            if(on&&plan.status!=PlanStatus.REGISTERED)
                entry("refresh","定期扫描未就绪",plan.status.label+"。先保持听叙打开，可继续处理新增录音。","重新登记"){watch.repairPlan()}
            entry("gear","后台诊断","定期扫描："+plan.status.label+
                "\n最近后台扫描成功 · "+since(watch.diary.background)){diagnostics()}
        }
        library.addView(txt("定期扫描由系统安排，不保证锁屏时运行。需要时可主动开启带通知的持续扫描，也可能被系统停止。若系统强停，正常打开听叙即可补扫并恢复定期登记；不会自动开启持续扫描。",14,gray).apply{pad(6,8)})
        section("加密备份")
        group().entry("folder","验证并查看加密备份","仅本机验证。不连接网盘账号，也不写入录音库。","选文件"){backupActions.chooseVerify()}
        library.addView(txt("打开一篇转写稿，点「更多操作 → 导出加密备份」。可选择本地或系统支持的储存位置。",14,gray).apply{pad(6,8)})
        section("隐私")
        library.addView(txt("录音和文字仅在本机处理。通讯录匹配需单独授权，可随时在客户页关闭。导出后请妥善保管文件。",14,gray).apply{pad(6,4)})
        library.addView(txt("听叙  0.5.10",13,gray).apply{gravity=Gravity.CENTER;pad(0,22)})
    }
    private fun batch(){
        val ids=selectedIds.toSet()
        if(ids.isEmpty())return
        confirm("补转已选的 "+ids.size+" 条录音？\n\n确认后加入队列，原录音会保留。"){
            if(ids!=selectedIds){tip("所选录音已变化，请重新确认");return@confirm}
            watch.request(ids);selectedIds.clear();tab(0)
        }
    }
    private fun syncBulk(){
        bulk?.apply{
            isEnabled=selectedIds.isNotEmpty()
            text=if(isEnabled)"补转已选 "+selectedIds.size+" 条" else "请选择录音"
            if(!isEnabled){background=bg(edge);setTextColor(gray)}else{tap(accent,16){batch()};setTextColor(inverse)}
        }
    }
    private fun history(s:WatchState,old:List<Item>){
        selectedIds.retainAll(old.filter{s.snapshot.folders[it.origin]?.enabled==true}.map{it.id}.toSet())
        val list=old.filter{visible(it)}.sortedByDescending{it.file.modified}
        dock.removeAllViews();bulk=null
        if(old.isEmpty()){
            controls.visibility=View.GONE
            empty("history","暂无历史录音","关联录音来源后，已有文件会在这里列出，由你选择是否转写。")
            library.addView(button("设置录音来源",true){tab(2)});return
        }
        val matching=list.filter{s.snapshot.folders[it.origin]?.enabled==true}.map{it.id}
        if(matching.isNotEmpty()){
            val allSelected=selectedIds.containsAll(matching)
            library.addView(button(if(allSelected)"取消选择筛选结果" else "全选筛选结果（"+matching.size+"）"){
                if(allSelected)selectedIds.removeAll(matching.toSet())else selectedIds.addAll(matching)
                render()
            })
        }
        val hidden=selectedIds.size-matching.count{it in selectedIds}
        if(hidden>0)library.addView(button("清除筛选外已选的 "+hidden+" 条"){selectedIds.retainAll(matching.toSet());render()})
        section(if(list.isEmpty())"没有匹配的录音" else "可查看 "+list.size+" 条录音")
        val g=group()
        for(t in list.take(limit)){
            val enabled=s.snapshot.folders[t.origin]?.enabled==true
            if(g.childCount>0)g.rule(48)
            g.addView(row().apply{
                pad(8,8)
                val check=CheckBox(this@MainActivity).apply{
                    isChecked=t.id in selectedIds;isEnabled=enabled;isClickable=false;isFocusable=false
                    importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                addView(check);gap(6)
                cell(box().apply{
                    addView(txt(headline(t),16,ink,true))
                    addView(txt(t.origin.title+" · "+date.format(java.util.Date(t.file.modified)),13,gray))
                    Identity.match(t,watch.customers.values)?.let{addView(txt("匹配客户 · "+mask(it.name),13,accent))}
                    if(!enabled||t.note.isNotBlank())addView(txt(if(!enabled)"来源已关闭" else t.note,13,orange))
                })
                if(enabled)addView(icon("play","试听 "+headline(t)){audition(t)})
                fun describe(){contentDescription=headline(t)+"，"+if(!enabled)"来源已关闭" else if(check.isChecked)"已选" else "未选"}
                describe()
                if(enabled)tap{
                    check.toggle();if(check.isChecked)selectedIds.add(t.id)else selectedIds.remove(t.id)
                    describe();syncBulk();render()
                }
            })
        }
        if(list.size>limit)library.addView(button("继续显示"){limit+=40;render()})
        bulk=button("",true){batch()}
        dock.addView(panelBody().apply{addView(bulk)});syncBulk()
    }
    private fun tasks(s:WatchState,old:List<Item>){
        val all=s.snapshot.items.filter{it.stage!=Stage.HISTORY&&it.stage!=Stage.REMOVED}.reversed()
        val active=all.filter{it.stage in listOf(Stage.SETTLING,Stage.RUNNING,Stage.QUEUED)}.sortedBy{it.stage!=Stage.RUNNING}
        val failed=all.filter{it.stage==Stage.FAILED||it.stage==Stage.SKIPPED}
        val done=all.filter{it.stage==Stage.DONE}
        manualScanResult?.let{(needsSource,message)->
            group().apply{
                pad(12,6)
                addView(row().apply{
                    cell(txt("录音扫描结果",15,ink,true))
                    addView(button("收起"){manualScanResult=null;render()})
                })
                addView(txt(message,14,gray).apply{pad(4,6)})
                if(needsSource)addView(button("去设置"){tab(2)})
            }
            library.gap(10)
        }
        group().entry("history","历史补转","选择之前保存的录音",old.size.toString()+" 条"){push(1)}
        if(s.snapshot.folders.values.none{it.enabled}){
            library.gap(10);group().entry("folder","设置自动转写","为新录音选择文件夹"){tab(2)}
        }else{
            (timeline.parent as? ViewGroup)?.removeView(timeline)
            timeline.pad(6,10);library.addView(timeline)
        }
        if(watch.paused||active.any{it.manual}){
            library.addView(row().apply{
                cell(button(if(watch.paused)"继续补转" else "暂停补转"){watch.pauseBatch(!watch.paused)})
                if(active.any{it.manual})cell(button("取消补转"){confirm("取消全部历史补转？会保留原录音。"){watch.cancelBatch()}}.apply{setTextColor(danger)})
            })
        }
        val waitForHistory=watch.historyWait()
        if(waitForHistory=="等待充电"&&active.any{it.manual})
            library.addView(button("仅充电时补转 · 去设置"){tab(2)})
        if(all.isEmpty()){
            empty("check","暂无转写任务","新任务会显示在这里，完成后可在录音页阅读。")
            library.addView(button("导入录音"){launchImport()});return
        }
        for((label,items) in listOf("正在处理" to active,"未完成" to failed,"已完成" to done)){
            if(items.isEmpty())continue
            section(label+"   "+items.size)
            val g=group()
            for(t in items.take(limit)){
                val meta=t.sourceLabel+" · "+date.format(java.util.Date(t.file.modified))
                if(t.stage==Stage.DONE){g.entry(sourceIcon(t.origin),headline(t),meta){openSaved(t)};continue}
                if(g.childCount>0)g.rule(12)
                g.addView(row().apply{
                    pad(13,10)
                    cell(box().apply{
                        addView(txt(headline(t),17,ink,true).apply{trimTo(2)})
                        addView(txt(meta,13,gray))
                        if(t.stage==Stage.RUNNING){activeProgress=txt(watch.progress,14,accent,true);addView(activeProgress)}
                        else {
                            val wait=if(!t.shared&&t.stage in listOf(Stage.QUEUED,Stage.SETTLING))
                                s.errors[t.origin] ?: (if(t.manual)waitForHistory else null)
                            else null
                            addView(txt(listOfNotNull(t.stage.label,wait,t.note.takeIf{it.isNotBlank()}).distinct()
                                .joinToString(" · "),14,if(t.stage==Stage.FAILED||wait!=null)orange else accent))
                        }
                        if(t.retryAt>System.currentTimeMillis()&&t.stage!=Stage.FAILED)addView(txt("重试时间  "+clock.format(java.util.Date(t.retryAt)),13,orange))
                        if(t.file.size<=0)addView(txt("请等待录音保存，或单独导入。",13,orange))
                    })
                    if(t.stage in listOf(Stage.FAILED,Stage.SKIPPED)){
                        if(t.present)addView(button("重试"){watch.request(setOf(t.id))})
                        if(t.shared)addView(button("移除"){confirm("移除听叙中的导入副本？来源录音不变。"){watch.remove(t.id)}})
                    }
                    else addView(button("取消"){confirm("取消这条转写任务？原始录音会保留。"){watch.cancel(t.id)}})
                })
            }
            if(items.size>limit)library.addView(button("继续显示"){limit+=40;render()})
        }
    }
    private fun render(){
        if(page==3)return
        val s=watch.state
        library.removeAllViews();activeProgress=null
        controls.visibility=View.VISIBLE
        if(page==2){sources(s);return}
        if(s.errors.isNotEmpty())library.addView(button(s.errors.keys.joinToString("、"){it.title}+"不可用，检查设置"){tab(2)}.apply{setTextColor(orange)})
        val all=s.snapshot.items
        if(page==4||page==6){
            if(page==6)watch.customers[browse.client]?.let{p->
                group().entry("contacts","客户资料",mask(p.detail),"管理"){manageProfile(p)}
                group().entry("history","客户时间线","按来源查看录音与合成样例","查看"){showCustomerTimeline(p.id)}
            }
            val prior=if(page==4&&watch.until==0L)watch.diary.interruption else null
            val notice=getSharedPreferences("queue",0)
            if(prior!=null&&notice.getLong("seenContinuousInterruption",0)<prior.detected){
                group().entry("refresh","上次持续扫描未正常结束","已保存的任务会继续处理。持续扫描不会自动重开。","查看"){
                    notice.edit().putLong("seenContinuousInterruption",prior.detected).apply()
                    tab(2);diagnostics()
                }
            }else if(page==4&&watch.lostPlan>0&&watch.until==0L&&s.snapshot.folders.any{it.value.enabled}&&
                notice.getLong("seenPlan",0)<watch.lostPlan){
                val restored=watch.plan.state.status==PlanStatus.REGISTERED
                group().entry("refresh",if(restored)"定期计划已恢复登记" else "原定期扫描计划丢失",
                    if(restored)"开着听叙可补转漏项。登记成功不代表已锁屏运行。" else "系统尚未确认重新登记。保持听叙打开可继续处理新增录音。",
                    if(restored)"查看" else "处理"){
                    notice.edit().putLong("seenPlan",watch.lostPlan).apply();tab(2)
                }
            }
            home(all);return
        }
        if(page==5){clients(all);return}
        val old=all.filter{(it.stage==Stage.HISTORY||it.stage==Stage.REMOVED)&&it.present}
        if(page==1)history(s,old)else tasks(s,old)
    }

    override fun onTrimMemory(level:Int){
        super.onTrimMemory(level)
        @Suppress("DEPRECATION")
        if(level>=android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)LocalEngine.trim()
    }
    override fun onPause(){micStop(false);pause();super.onPause()}
    override fun onDestroy(){
        micStop(false);cancel=true;worker.shutdownNow()
        backupActions.destroy()
        sharePrompt?.dismiss();root.removeCallbacks(updateTime);releasePlayer();super.onDestroy()
    }
}
