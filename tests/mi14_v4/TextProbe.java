import cn.tingxu.lab.Transcript;
import java.io.*;
import java.nio.charset.StandardCharsets;
public class TextProbe {
    public static void main(String[] args)throws Exception{
        Transcript t=new Transcript();
        BufferedReader r=new BufferedReader(new InputStreamReader(System.in,StandardCharsets.UTF_8));
        String line;
        while((line=r.readLine())!=null){
            if(line.equals("imbalance")){t.imbalance();continue;}
            String[] p=line.split("\t",3);
            if(p.length==3)t.turn(Integer.parseInt(p[0]),Integer.parseInt(p[1]),p[2]);
            else t.review(Integer.parseInt(p[0]),Integer.parseInt(p[1]));
        }
        System.out.write(t.toString().getBytes(StandardCharsets.UTF_8));System.out.flush();
    }
}
