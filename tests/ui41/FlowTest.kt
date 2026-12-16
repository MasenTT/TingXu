package cn.tingxu.lab
object FlowTest {
    @JvmStatic fun main(args:Array<String>){
        val nav=Destinations()
        val home=nav.browse
        home.query="数字"; home.source=1;home.limit=120;home.y=1600
        nav.push(3)
        check(nav.browse.query=="")
        check(nav.back()&&nav.browse===home&&home.source==1&&home.limit==120&&home.y==1600)
        nav.select(0);nav.push(3);check(nav.back()&&nav.page==0)
        nav.select(2);nav.push(1);check(nav.back()&&nav.page==2)
        nav.select(5);nav.push(6,"样本客户");nav.push(3)
        check(nav.back()&&nav.browse.client=="样本客户"&&nav.page==6)
        check(nav.back()&&nav.page==5)
        nav.select(4);check(nav.browse.query=="数字"&&!nav.back())
        println("PASS retained filters, task, settings, group stack")
        home.clear();check(!home.filtered()&&home.query.isEmpty()&&home.limit==40&&home.y==0)
        home.state=1;check(!home.check(Stage.DONE,0,true)&&home.check(Stage.DONE,1,false))
        home.state=2;check(!home.check(Stage.DONE,1,false)&&home.check(Stage.DONE,0,true))
        home.state=3;check(home.check(Stage.FAILED,0,false)&&home.check(Stage.SKIPPED,0,false))
        home.state=4;check(home.check(Stage.DONE,0,false)&&!home.check(Stage.RUNNING,0,false))
        println("PASS filter state, clear")
        val turns=IntArray(203){it*5000}
        check(currentTurn(turns,-1)==-1&&currentTurn(IntArray(0),0)==-1)
        check(currentTurn(turns,0)==0&&currentTurn(turns,4999)==0&&currentTurn(turns,5000)==1)
        check(currentTurn(turns,1000000)==200&&currentTurn(turns,1800000)==202)
        println("PASS playback boundaries, 203 segments")
    }
}
